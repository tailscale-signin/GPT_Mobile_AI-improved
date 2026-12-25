#!/usr/bin/env python3
"""Operator-only administration of private GitHub packages linked to one repository.

The default is inspection. A destructive request needs an interactive confirmation
of the fresh plan. The shared Gateway transport binds identity and honors suspension.
Never register this command as a model tool or read confirmation from a task.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import time
from types import SimpleNamespace
from urllib.parse import quote

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'gateway'))
from github_conformance_core import atomic_json, exclusive_journal
from v14.engineering_backend import GitHubEngineeringBackend


TYPES = ('container', 'npm', 'nuget', 'maven', 'rubygems')
ACTIONS = ('inspect', 'delete-version', 'restore-version', 'delete-package', 'restore-package')


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def identifier(value):
    if type(value) is not int or value < 1:
        raise ValueError('Expected a positive GitHub identity')
    return value


def target(backend, repository, kind, name):
    backend.origins.repository_url(repository)
    if (kind not in TYPES or not isinstance(name, str) or not 1 <= len(name) <= 214
            or not all(re.fullmatch(r'@?[A-Za-z0-9_-][A-Za-z0-9_.-]*', part) for part in name.split('/'))):
        raise ValueError('Invalid package type or name')
    return dict(host=backend.origins.host, repository=repository, package_type=kind, name=name)


def binding(backend, selection):
    actor = identifier(backend.api('/user')['id'])
    repository = selection['repository']
    repo = backend.api('/repos/' + repository, expected_actor=actor)
    owner = repo['owner']
    login = repository.split('/')[0]
    if (repo['full_name'] != repository or owner['login'] != login or repo['private'] is not True
            or repo.get('archived') is not False or repo.get('disabled') is not False
            or repo['permissions'].get('admin') is not True):
        raise PermissionError('An active private repository with explicit admin access is required')
    if owner['type'] == 'Organization':
        prefix = '/orgs/' + login
    elif owner['type'] == 'User' and actor == identifier(owner['id']):
        prefix = '/user'
    else:
        raise PermissionError('Unsupported package ownership')
    path = prefix + '/packages/' + selection['package_type'] + '/' + quote(selection['name'], safe='')
    return dict(selection, actor=actor, repository_id=identifier(repo['id']), owner_id=identifier(owner['id']), path=path)


def package(backend, bound):
    row = backend.api(bound['path'], expected_actor=bound['actor'])
    if (row['name'] != bound['name'] or row['package_type'] != bound['package_type']
            or row['visibility'] != 'private' or identifier(row['owner']['id']) != bound['owner_id']
            or identifier(row['repository']['id']) != bound['repository_id']
            or row['repository']['full_name'] != bound['repository']):
        raise PermissionError('The private package does not match this repository')
    return identifier(row['id'])


def versions(backend, bound, state):
    # Construct the next request locally. Do not follow remote links or accept a partial inventory.
    items = {}
    for page in range(1, 101):
        path = bound['path'] + f'/versions?state={state}&per_page=100&page={page}'
        info = {}
        rows = backend.api(path, expected_actor=bound['actor'], page_info=info)
        if not isinstance(rows, list) or len(rows) > 100:
            raise ValueError('Invalid package inventory')
        for row in rows:
            key = identifier(row['id'])
            if key in items or not isinstance(row['name'], str) or not row['name']:
                raise ValueError('Unstable package inventory')
            items[key] = row['name']
        link = info.get('link') or ''
        if link and 'rel="next"' not in link and 'rel="prev"' not in link:
            raise ValueError('Unverified package continuation')
        if 'rel="next"' not in link and len(rows) < 100:
            return items
        if not rows:
            raise ValueError('Empty package continuation')
    raise ValueError('Package inventory exceeds the operator limit')


def observe(backend, selection, action, version, previous):
    bound = binding(backend, selection)
    if action == 'restore-package':
        # A generic 404 is never proof of a deletion. Only the immediately preceding
        # acknowledged delete by this operator against this exact package is eligible.
        old = previous.get('plan', {})
        if (previous.get('state') != 'DELETE_ACKNOWLEDGED' or old.get('action') != 'delete-package'
                or old.get('binding') != bound):
            raise PermissionError('This operator has no matching acknowledged package deletion')
        try:
            package(backend, bound)
        except requests.HTTPError as error:
            if error.response is None or error.response.status_code != 404:
                raise
        else:
            raise PermissionError('A package already occupies this name')
        return dict(binding=bound, package_id=identifier(old['package_id']), action=action,
                    deletion=digest(previous))
    package_id = package(backend, bound)
    active = versions(backend, bound, 'active')
    if package(backend, bound) != package_id:
        raise ValueError('Package changed during observation')
    plan = dict(binding=bound, package_id=package_id, action=action, active_count=len(active),
                inventory_digest=digest(active))
    if action == 'inspect':
        plan['active_versions'] = active
    if action.endswith('-version'):
        candidates = active if action == 'delete-version' else versions(backend, bound, 'deleted')
        if identifier(version) not in candidates or (action == 'restore-version' and version in active):
            raise ValueError('Selected version is absent or in the wrong state')
        if action == 'delete-version' and len(active) <= 1:
            raise PermissionError('Deleting the last version would remove the whole package')
        plan.update(version_id=version, version_name=candidates[version])
    return plan


def execute(backend, directory, repository, kind, name, action='inspect', version=None, *, confirm=None, clock=time.monotonic):
    if action not in ACTIONS or (version is not None) != action.endswith('-version'):
        raise ValueError('Choose an exact package or version operation')
    selection = target(backend, repository, kind, name)
    journal = Path(directory) / (digest([selection['host'], repository.split('/')[0].casefold(),
                                         kind, name.casefold()]) + '.json')
    with exclusive_journal(journal):
        previous = json.loads(journal.read_text()) if journal.exists() else {}
        if previous and previous.get('state') not in ('VERIFIED', 'DELETE_ACKNOWLEDGED', 'DISPATCHED'):
            raise ValueError('Unknown package journal state')
        if previous.get('state') == 'DISPATCHED':
            saved = previous['plan']
            bound = binding(backend, selection)
            if bound != saved['binding']:
                raise PermissionError('The unresolved request belongs to another target or actor')
            if action != 'inspect' and (action != saved['action'] or version != saved.get('version_id')):
                raise PermissionError('Reconcile the original package operation before selecting a new action')
            if saved['action'] == 'delete-package':
                raise PermissionError('Unconfirmed package deletion. Inspect the provider before any further action.')
            return reconcile(backend, journal, saved)
        plan = observe(backend, selection, action, version, previous)
        if action == 'inspect':
            return plan
        started = clock()
        phrase = action + ' ' + digest(plan)
        if not confirm or confirm(json.dumps(plan, sort_keys=True, indent=2), phrase) != phrase:
            raise PermissionError('Exact operator approval required')
        if observe(backend, selection, action, version, previous) != plan:
            raise PermissionError('The package or account changed after review')
        bound, restoring = plan['binding'], action.startswith('restore-')
        path = bound['path'] + ('/versions/' + str(version) if version is not None else '')
        if restoring:
            path += '/restore'
        def reserve():
            if not 0 <= clock() - started < 120:
                raise PermissionError('Package review expired')
            atomic_json(journal, dict(state='DISPATCHED', plan=plan))
        status = []
        observer = SimpleNamespace(started=lambda *args, **kw: None,
                                   finished=lambda *args, **kw: status.append(kw.get('status')))
        result = backend.api(path, 'POST' if restoring else 'DELETE', expected_actor=bound['actor'],
                             before_dispatch=reserve, physical_observer=observer)
        if result is not None or status != [204]:
            raise ValueError('Unexpected mutation response. Inspect before continuing.')
        if action == 'delete-package':
            receipt = dict(state='DELETE_ACKNOWLEDGED', plan=plan)
            atomic_json(journal, receipt)
            return receipt
        return reconcile(backend, journal, plan)


def reconcile(backend, journal, plan):
    bound = plan['binding']
    if package(backend, bound) != plan['package_id']:
        raise PermissionError('Unexpected package identity after dispatch')
    if 'version_id' in plan:
        state = 'active' if plan['action'] == 'restore-version' else 'deleted'
        opposite = 'active' if state == 'deleted' else 'deleted'
        if (versions(backend, bound, state).get(plan['version_id']) != plan['version_name']
                or plan['version_id'] in versions(backend, bound, opposite)):
            raise PermissionError('Version state is uncertain. Further writes remain blocked.')
    receipt = dict(state='VERIFIED', plan=plan)
    atomic_json(journal, receipt)
    return receipt


def review(display, phrase):
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        raise PermissionError('A local interactive operator is required')
    print(display)
    return input('Review the exact target. Type ' + phrase + ' to proceed, or Enter to cancel.\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('repository')
    parser.add_argument('kind', choices=TYPES)
    parser.add_argument('name')
    parser.add_argument('--action', choices=ACTIONS, default='inspect')
    parser.add_argument('--version-id', type=int)
    args = parser.parse_args()
    try:
        response = execute(GitHubEngineeringBackend(SimpleNamespace()), Path.home() / '.gateway-package-receipts',
                           args.repository, args.kind, args.name, args.action, args.version_id, confirm=review)
        print(json.dumps(response, sort_keys=True, indent=2))
    except (KeyError, ValueError, TypeError, RuntimeError, OSError) as failure:
        raise SystemExit('Package operation stopped (' + type(failure).__name__ +
                         '). Check the local receipt and provider before retrying.') from None
