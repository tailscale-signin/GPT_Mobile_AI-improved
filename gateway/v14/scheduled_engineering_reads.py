"""Typed, read-only inspections for explicitly approved operator schedules.

Repository prose is never a prompt or command. Each occurrence captures the
currently selected credential, verifies its original account and repository,
and uses the existing governed GitHub transport for every bounded read.
"""
from contextlib import closing
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import threading
import time
from types import SimpleNamespace
from urllib.parse import parse_qsl, quote, urlencode, urlsplit

import requests

from desktop import configuration
from desktop.github_setup import configured_connection, durable_github_governor
from desktop.repository_validation import repository_name
from v14.engineering_backend import GitHubEngineeringBackend
from v14.github_collection import next_query
from v14.workspace_github_surface import record as security_record

PR_KIND = 'Watch pull request commits'
HEALTH_KIND = 'Inspect repository health'
ISSUE_KIND = 'Triage open repository issues'
SECURITY_KIND = 'Monitor dependency and security updates'
SUITE_KIND = 'Run approved tests and benchmarks'
KINDS = (PR_KIND, HEALTH_KIND, ISSUE_KIND, SECURITY_KIND, SUITE_KIND)
PAGE_SIZE = 50
MAX_PAGES = 10
MAX_RESULT_BYTES = 768 * 1024
SHA = re.compile('[a-f0-9]{40}')


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False)


def fingerprint(value):
    return hashlib.sha256(canonical(value).encode()).hexdigest()


def installation(root):
    path = Path(root).resolve() / 'data' / 'jobs.sqlite3'
    try:
        with closing(sqlite3.connect(path.as_uri() + '?mode=ro', uri=True, timeout=2)) as db:
            row = db.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
    except sqlite3.Error:
        raise ValueError('Start this Gateway before creating or reading an engineering schedule.') from None
    if not row or not isinstance(row[0], str) or not 1 <= len(row[0]) <= 256:
        raise ValueError('The Gateway installation identity is unavailable.')
    return row[0]


def branch_name(value):
    if (not isinstance(value, str) or not 1 <= len(value) <= 200 or value.startswith(('/', '-', '.'))
            or value.endswith(('/', '.', '.lock')) or any(part in value for part in ('..', '@{', '//'))
            or any(ord(char) <= 32 or ord(char) == 127 or char in '~^:?*[\\' for char in value)):
        raise ValueError('Choose a bounded GitHub branch name.')
    return value


def target(kind, value):
    if kind not in KINDS or not isinstance(value, dict):
        raise ValueError('Choose a supported engineering schedule and repository.')
    allowed = {'repository'} | ({'pull_number'} if kind == PR_KIND else {'suite'} if kind == SUITE_KIND else {'branch'})
    if set(value) - allowed:
        raise ValueError('Engineering schedules accept only the displayed repository and target fields.')
    result = {'repository': repository_name(value.get('repository'))}
    if kind == PR_KIND:
        number = value.get('pull_number')
        if type(number) is not int or not 1 <= number < 2 ** 31:
            raise ValueError('Enter the pull request number to watch.')
        result['pull_number'] = number
    elif kind == SUITE_KIND:
        suite = value.get('suite', 'TESTS')
        if suite not in {'TESTS', 'BENCHMARKS'}:
            raise ValueError('Choose tests or benchmarks from the saved validation policy.')
        result['suite'] = suite
    elif value.get('branch') not in (None, ''):
        result['branch'] = branch_name(value['branch'])
    return result


class _Transport(GitHubEngineeringBackend):
    def __init__(self, reader):
        super().__init__(SimpleNamespace())
        self.reader = reader
        self.stopping = reader.cancel
        self.github_governor = durable_github_governor(reader.root)

    def token(self, *, read_only=False):
        if read_only is not True:
            raise PermissionError('Engineering schedules do not authorize GitHub mutations.')
        return self.reader.current_credential()


class ScheduleReader:
    def __init__(self, root, cancel=None, observer=None):
        self.root = Path(root)
        self.cancel = cancel or threading.Event()
        self.installation = installation(root)
        self.connection, token = configured_connection(root, configuration.load(root))
        self.credential_sha256 = hashlib.sha256(token.encode()).hexdigest()
        self.actor = None
        self.repository = None
        self.repository_id = None
        self.observer = observer
        self.backend = _Transport(self)

    def current_credential(self):
        if self.cancel.is_set():
            raise InterruptedError('Scheduled inspection stopped.')
        if installation(self.root) != self.installation:
            raise PermissionError('The scheduled Gateway installation changed.')
        connection, token = configured_connection(self.root, configuration.load(self.root))
        if connection != self.connection or hashlib.sha256(token.encode()).hexdigest() != self.credential_sha256:
            raise PermissionError('The selected GitHub credential changed during this occurrence.')
        return token

    def api(self, path, *, projection=None, page_info=None):
        if self.cancel.is_set():
            raise InterruptedError('Scheduled inspection stopped.')
        root = '/repos/' + self.repository if self.repository else None
        if path != '/user' and (root is None or not (path == root or path.startswith(root + '/') or path.startswith(root + '?'))):
            raise PermissionError('Scheduled reads cannot leave the selected repository.')
        return self.backend.api(path, read_only=True, expected_actor=self.actor,
                                expected_credential_digest=self.credential_sha256,
                                capacity_reserve=100, result_projection=projection,
                                page_info=page_info, physical_observer=self.observer)

    def authorize(self, selected, expected=None):
        self.repository = selected['repository']
        if expected is not None:
            if (expected.get('installation_id') != self.installation or expected.get('connection') != self.connection
                    or expected.get('repository') != self.repository):
                raise PermissionError('The schedule belongs to another installation, account connection or repository.')
            self.actor = positive(expected.get('actor_id'), 'account')
        actor = self.api('/user', projection=lambda value: {'id': positive(object_record(value).get('id'), 'account')})
        if self.actor is not None and actor['id'] != self.actor:
            raise PermissionError('The schedule belongs to another GitHub account.')
        self.actor = actor['id']
        metadata = self.api('/repos/' + self.repository, projection=repository_record)
        if metadata['full_name'].casefold() != self.repository.casefold() or metadata['pull'] is not True:
            raise PermissionError('Current read access to the approved repository is required.')
        self.repository_id = metadata['id']
        if expected is not None and self.repository_id != expected.get('repository_id'):
            raise PermissionError('The scheduled repository identity changed.')
        return metadata

    def source(self, branch):
        root = '/repos/' + self.repository
        value = self.api(root + '/git/ref/heads/' + quote(branch, safe=''), projection=lambda row: {
            'ref': object_record(row).get('ref'), 'sha': revision(object_record(row.get('object')).get('sha'))})
        if value['ref'] != 'refs/heads/' + branch:
            raise ValueError('GitHub returned a different branch.')
        self.verify_commit(value['sha'])
        return value['sha']

    def verify_commit(self, head):
        value = self.api('/repos/' + self.repository + '/commits/' + revision(head),
                         projection=lambda row: {'sha': revision(object_record(row).get('sha'))})
        if value['sha'] != head:
            raise ValueError('GitHub did not confirm the selected source revision.')

    def reauthorize(self, binding):
        return self.authorize(binding, binding)


def positive(value, label):
    if type(value) is not int or not 0 < value < 2 ** 63:
        raise ValueError('GitHub returned an invalid ' + label + ' identity.')
    return value


def revision(value):
    if not isinstance(value, str) or SHA.fullmatch(value) is None:
        raise ValueError('GitHub did not return an exact source revision.')
    return value


def bounded_text(value, size=256):
    return value[:size] if isinstance(value, str) else None


def object_record(value):
    if not isinstance(value, dict):
        raise ValueError('GitHub returned an invalid object.')
    return value


def repository_record(value):
    if not isinstance(value, dict) or not isinstance(value.get('full_name'), str):
        raise ValueError('GitHub returned an invalid repository.')
    return {'id': positive(value.get('id'), 'repository'), 'full_name': value['full_name'][:300],
            'pull': object_record(value.get('permissions') or {}).get('pull'), 'archived': value.get('archived') is True,
            'disabled': value.get('disabled') is True, 'default_branch': bounded_text(value.get('default_branch'), 200)}


def pull_record(value):
    if not isinstance(value, dict):
        raise ValueError('GitHub returned an invalid pull request.')
    head, base = object_record(value.get('head')), object_record(value.get('base'))
    return {'id': positive(value.get('id'), 'pull request'), 'number': positive(value.get('number'), 'pull request'),
            'state': value.get('state') if value.get('state') in {'open', 'closed'} else 'unknown',
            'draft': value.get('draft') is True, 'merged': value.get('merged') is True,
            'head_sha': revision(head.get('sha')), 'base_sha': revision(base.get('sha')),
            'base_repository': bounded_text(object_record(base.get('repo') or {}).get('full_name'), 300),
            'author': bounded_text(object_record(value.get('user') or {}).get('login'), 100),
            'title': bounded_text(value.get('title')), 'updated_at': bounded_text(value.get('updated_at'), 40)}


def pull(reader, number):
    value = reader.api('/repos/' + reader.repository + '/pulls/' + str(number), projection=pull_record)
    if value['number'] != number or (value.get('base_repository') or '').casefold() != reader.repository.casefold():
        raise PermissionError('The observed pull request belongs to another repository.')
    return value


def collection(reader, path, project, *, key=None, cursor=False):
    """Finite pages with complete/partial state; a preview never claims full inventory."""
    original = urlsplit(path)
    query = parse_qsl(original.query, keep_blank_values=True)
    position = ('after', '') if cursor else ('page', '1')
    positions, identities, result, total = set(), set(), [], None
    for page in range(1, MAX_PAGES + 1):
        if position in positions:
            raise ValueError('GitHub repeated a collection continuation.')
        positions.add(position)
        controls = [position] if position[1] else []
        info = {}
        def projection(document):
            rows = document.get(key) if key and isinstance(document, dict) else document if key is None else None
            if not isinstance(rows, list) or len(rows) > PAGE_SIZE:
                raise ValueError('GitHub returned an invalid schedule collection page.')
            value = {'items': [project(row) for row in rows]}
            if key and 'total_count' in document:
                count = document['total_count']
                if type(count) is not int or count < 0:
                    raise ValueError('GitHub returned an invalid collection total.')
                value['total_count'] = count
            return value
        value = reader.api(original.path + '?' + urlencode(query + [('per_page', PAGE_SIZE)] + controls),
                           projection=projection, page_info=info)
        if 'link' not in info:
            raise ValueError('Scheduled collections require observed pagination metadata.')
        count = value.get('total_count')
        if count is not None and total is not None and count != total:
            raise ValueError('GitHub collection counts changed while reading.')
        total = count if count is not None else total
        for row in value['items']:
            identity = positive(row.get('id', row.get('number')), 'collection record')
            if identity in identities:
                raise ValueError('GitHub returned overlapping collection pages.')
            identities.add(identity)
            result.append(row)
        position = next_query(info['link'], original, query, PAGE_SIZE, page,
                              pagination_parameters={'after', 'before'} if cursor else {'page', 'after', 'before'})
        if total is not None and (len(result) > total or position is None and len(result) != total):
            raise ValueError('GitHub collection did not match its observed total.')
        if position is None:
            return {'items': result, 'complete': True, 'observed_count': len(result), 'pages': page}
        if not value['items']:
            raise ValueError('GitHub returned an empty continuation page.')
    return {'items': result, 'complete': False, 'observed_count': len(result), 'pages': MAX_PAGES,
            'reason': 'PAGE_BOUND_REACHED'}


def check_record(value):
    if not isinstance(value, dict):
        raise ValueError('GitHub returned an invalid check.')
    return {'id': positive(value.get('id'), 'check'), 'name': bounded_text(value.get('name')),
            'head_sha': revision(value.get('head_sha')), 'status': bounded_text(value.get('status'), 40),
            'conclusion': bounded_text(value.get('conclusion'), 40)}


def status_record(value):
    if not isinstance(value, dict) or value.get('state') not in {'success', 'failure', 'pending', 'error'}:
        raise ValueError('GitHub returned an invalid commit status.')
    return {'id': positive(value.get('id'), 'status'), 'context': bounded_text(value.get('context')),
            'state': bounded_text(value.get('state'), 40), 'created_at': bounded_text(value.get('created_at'), 40)}


def issue_record(value):
    if not isinstance(value, dict):
        raise ValueError('GitHub returned an invalid issue.')
    labels, assignees = value.get('labels', []), value.get('assignees', [])
    if not isinstance(labels, list) or not isinstance(assignees, list):
        raise ValueError('GitHub returned invalid issue labels or ownership.')
    names = [row.get('name') if isinstance(row, dict) else row for row in labels]
    if any(not isinstance(name, str) for name in names):
        raise ValueError('GitHub returned invalid issue labels.')
    return {'id': positive(value.get('id'), 'issue'), 'number': positive(value.get('number'), 'issue'),
            'state': value.get('state'), 'title': bounded_text(value.get('title')), 'pull_request': 'pull_request' in value,
            'created_at': bounded_text(value.get('created_at'), 40), 'updated_at': bounded_text(value.get('updated_at'), 40),
            'labels': sorted(name[:100] for name in names[:40]), 'labels_omitted': max(0, len(names) - 40),
            'assigned': bool(assignees), 'milestone': value.get('milestone') is not None,
            'comments': max(0, value['comments']) if type(value.get('comments')) is int else None}


def triage(record, now):
    labels = {name.casefold() for name in record['labels']}
    priority, reasons = 0, []
    for group, score, reason in [({'security', 'vulnerability', 'critical', 'p0', 'priority: critical'}, 100, 'SECURITY_OR_CRITICAL_LABEL'),
                                  ({'blocker', 'p1', 'priority: high'}, 60, 'HIGH_PRIORITY_LABEL'),
                                  ({'bug', 'regression'}, 30, 'BUG_OR_REGRESSION_LABEL')]:
        if labels & group:
            priority += score
            reasons.append(reason)
    if not record['assigned']:
        priority += 5
        reasons.append('UNASSIGNED')
    updated = record.get('updated_at')
    if updated:
        try:
            stamp = datetime.fromisoformat(updated.replace('Z', '+00:00'))
            if stamp.tzinfo is not None and now - stamp.timestamp() >= 30 * 86400:
                priority += 10
                reasons.append('NO_UPDATE_FOR_30_DAYS')
        except ValueError:
            pass
    return dict(record, priority_score=priority, reasons=reasons, assessment='OBSERVED_METADATA_ONLY')


def inspect(reader, binding, cancel):
    kind = binding['kind']
    metadata = reader.authorize(binding, binding)
    root = '/repos/' + binding['repository']
    if kind == PR_KIND:
        value = pull(reader, binding['pull_number'])
        reader.reauthorize(binding)
        return {'status': 'OBSERVED', 'complete': True, 'source_sha': value['head_sha'], 'pull_request': value,
                'evidence_scope': 'OBSERVED_PULL_REQUEST_HEAD', 'atomic_snapshot': False}
    if kind == SUITE_KIND:
        from v14.scheduled_validation import approved_mirror, approved_suite
        head, _ = approved_mirror(reader.root, binding['repository'], binding['policy_sha256'], cancel)
        reader.verify_commit(head)
        report = approved_suite(reader.root, binding['repository'], binding['policy_sha256'], head, cancel, resource_owner=reader.observer)
        reader.reauthorize(binding)
        reader.verify_commit(head)
        return dict(report, suite=binding['suite'], complete=True, source_sha=head)
    head = reader.source(binding['branch'])
    if kind == HEALTH_KIND:
        checks = collection(reader, root + '/commits/' + head + '/check-runs?filter=latest', check_record, key='check_runs')
        statuses = collection(reader, root + '/commits/' + head + '/status', status_record, key='statuses')
        if any(row['head_sha'] != head for row in checks['items']):
            raise ValueError('A scheduled check belongs to another source revision.')
        complete = checks['complete'] and statuses['complete']
        pending = any(row['status'] != 'completed' for row in checks['items']) or any(row['state'] == 'pending' for row in statuses['items'])
        failed = any(row['status'] == 'completed' and row['conclusion'] not in {'success', 'neutral', 'skipped'} for row in checks['items']) or any(row['state'] in {'failure', 'error'} for row in statuses['items'])
        observed = bool(checks['items'] or statuses['items'])
        skipped = any(row['conclusion'] in {'neutral', 'skipped'} for row in checks['items'])
        health = ('ATTENTION' if metadata['archived'] or metadata['disabled'] or failed else 'PENDING' if pending else
                  'COMPLETED_WITH_SKIPS' if skipped else 'CHECKS_SUCCEEDED' if observed and complete else 'UNKNOWN')
        result = {'status': 'OBSERVED' if complete else 'PARTIAL', 'complete': complete, 'source_sha': head,
                  'health': health, 'archived': metadata['archived'], 'disabled': metadata['disabled'],
                  'checks': checks, 'statuses': statuses, 'required_policy_verified': False, 'merge_authorized': False,
                  'evidence_scope': 'CHECKS_FOR_EXACT_OBSERVED_COMMIT'}
    elif kind == ISSUE_KIND:
        issues = collection(reader, root + '/issues?state=open&sort=created&direction=asc', issue_record)
        if any(row['state'] != 'open' for row in issues['items']):
            raise ValueError('The observed issue inventory did not match its open-state filter.')
        issues['items'] = [triage(row, time.time()) for row in issues['items'] if not row['pull_request']]
        issues['items'].sort(key=lambda row: (-row['priority_score'], row['number']))
        result = {'status': 'OBSERVED' if issues['complete'] else 'PARTIAL', 'complete': issues['complete'],
                  'source_sha': head, 'issues': issues, 'issue_count': len(issues['items']),
                  'mutations': False, 'closure_authorized': False, 'evidence_scope': 'MUTABLE_ISSUES_WITH_BRANCH_CONTEXT'}
    elif kind == SECURITY_KIND:
        sections = {}
        for name, path, cursor in [('dependabot_alerts', '/dependabot/alerts?state=open', True),
                                    ('code_scanning_alerts', '/code-scanning/alerts?state=open', False),
                                    ('secret_scanning_alerts', '/secret-scanning/alerts?state=open&hide_secret=true', False)]:
            try:
                sections[name] = collection(reader, root + path, lambda row, operation=name: security_record(operation, row), cursor=cursor)
            except requests.HTTPError as error:
                status = error.response.status_code if error.response is not None else None
                headers = error.response.headers if error.response is not None else {}
                if status not in {403, 404} or headers.get('X-RateLimit-Remaining') == '0' or 'Retry-After' in headers:
                    raise
                sections[name] = {'complete': False, 'available': False, 'reason': 'CAPABILITY_OR_PERMISSION_UNAVAILABLE', 'http_status': status}
        updates = collection(reader, root + '/pulls?state=open&sort=created&direction=asc', pull_record)
        if any((row.get('base_repository') or '').casefold() != binding['repository'].casefold() or row['state'] != 'open' for row in updates['items']):
            raise PermissionError('A dependency pull request belongs to another repository or state.')
        updates['items'] = [row for row in updates['items'] if row['author'] in {'dependabot[bot]', 'renovate[bot]'}]
        sections['dependency_pull_requests'] = updates
        complete = all(row['complete'] for row in sections.values())
        result = {'status': 'OBSERVED' if complete else 'PARTIAL', 'complete': complete, 'source_sha': head,
                  'collections': sections, 'secret_values_requested': False, 'mutations': False,
                  'evidence_scope': 'MUTABLE_SECURITY_METADATA_WITH_BRANCH_CONTEXT'}
    else:
        raise ValueError('Unsupported engineering schedule.')
    reader.reauthorize(binding)
    after = reader.source(binding['branch'])
    if after != head:
        result.update(status='PARTIAL', complete=False, reason='SOURCE_CHANGED_DURING_OBSERVATION', observed_later_head=after)
    result['atomic_snapshot'] = False
    if len(canonical(result).encode()) > MAX_RESULT_BYTES:
        raise ValueError('The bounded engineering observation exceeds its evidence allowance.')
    return result
