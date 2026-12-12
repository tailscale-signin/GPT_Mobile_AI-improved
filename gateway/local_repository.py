"""Local operator CLI for an explicitly enabled Gateway validation mirror.

Never expose this entry point as a remote task. The local operator chooses a
saved Gateway installation. No caller-supplied checkout, command or image is run.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
import threading
import time

from desktop.repository_validation import git_environment, git_prefix, mirror_path, run as git_run
from v14.validation_host import executable
from desktop.validation_policy import SETTING, active_policy_path
from v14.engineering_backend import safe_path
from v14.engineering_validation import load_policy
from v14.pull_change_review import fingerprint, summarize
from v14.pull_file_inventory import pinned_mirror_diff_with_cancel
from v14.scheduled_validation import admission, approved_mirror, approved_suite, signature


def pin(root, repository, cancel):
    if cancel.is_set():
        raise InterruptedError('Local workflow stopped')
    name, approval = admission(root, repository)
    policy, mirror, _, _, _ = load_policy(name)
    if (signature(policy) != approval or mirror_path(policy['mirror']) != mirror
            or not mirror.is_dir() or (mirror / 'objects/info/alternates').exists()
            or (mirror / 'info/grafts').exists() or (mirror / 'refs/replace').exists()):
        raise PermissionError('Use the original dedicated mirror and saved policy')
    # Inspect configuration without resolving HEAD first. A promisor remote
    # could otherwise try to fetch a missing object during the identity check.
    prefix = git_prefix(executable('git')) + ['-c', 'protocol.https.allow=never',
                                            '--no-replace-objects', '--git-dir=' + str(mirror)]
    config = git_run(prefix + ['config', '--no-includes', '--local', '--list', '--name-only'],
                     env=git_environment(), cancel=cancel)
    if (any(key.startswith(('include.', 'includeif.', 'extensions.partialclone')) or
            key.endswith(('.promisor', '.partialclonefilter')) for key in config.casefold().splitlines())
            or any((mirror / 'objects/pack').glob('*.promisor'))
            or git_run(prefix + ['for-each-ref', '--count=1', '--format=%(refname)', 'refs/replace/'],
                       env=git_environment(), cancel=cancel)):
        raise PermissionError('A complete mirror without replacement objects is required')
    head, count = approved_mirror(root, name, approval, cancel)
    return {'repository': name, 'head_sha': head, 'policy_sha256': approval, 'command_count': count}, mirror


def run(root, repository, workflow, *, head=None, policy_sha256=None, base=None, scope=None, cancel=None):
    """Bind all observations to the same local revision and enabled host policy."""
    if workflow not in ('pin', 'review', 'validate'):
        raise ValueError('Unsupported local workflow')
    if workflow != 'review' and (base is not None or scope is not None):
        raise ValueError('Only review takes path and base selectors')
    if workflow == 'pin' and (head is not None or policy_sha256 is not None):
        raise ValueError('Pin discovers the current source and policy')
    if workflow != 'pin' and (not re.fullmatch('[0-9a-f]{40}', head or '')
                              or not re.fullmatch('[0-9a-f]{64}', policy_sha256 or '')):
        raise ValueError('The local head and policy must be pinned')
    if scope is not None:
        if not 1 <= len(scope) <= 128:
            raise ValueError('Invalid scope size')
        for path in scope:
            safe_path(path.removesuffix('/'))
    cancel = cancel or threading.Event()
    identity, mirror = pin(root, repository, cancel)
    repository = identity['repository']
    result = dict(identity, schema='gateway.local-repository.v1', workflow=workflow,
                  provider='LOCAL_GIT', remote_readiness_verified=False, device_tested=False)
    if workflow == 'pin':
        return dict(result, status='PINNED')
    if identity['head_sha'] != head or identity['policy_sha256'] != policy_sha256:
        raise PermissionError('The approved source or policy changed')
    if workflow == 'review':
        changes = pinned_mirror_diff_with_cancel(repository, base, head, mirror, cancel, time.time() + 90)
        for path, previous in changes.items():
            safe_path(path)
            if previous is not None:
                safe_path(previous)
        renamed = {path: old for path, old in changes.items() if old is not None}
        coverage = {'base_sha': base, 'head_sha': head, 'source': 'LOCAL_GIT_MERGE_BASE',
                    'expected': len(changes), 'complete': True, 'renamed': renamed}
        summary = summarize(changes, coverage, None, scope)
        outside = summary['scope_review']['outside_count']
        result.update(status='OUTSIDE_SCOPE' if outside else 'REVIEWED', base_sha=base,
                      inventory_sha256=fingerprint(changes), rename_count=len(renamed), review=summary)
    else:
        evidence = approved_suite(root, repository, policy_sha256, head, cancel)
        if (evidence.get('status') == 'PASSED' and evidence.get('source_sha') == head
                and evidence.get('policy_sha256') == policy_sha256 and evidence.get('network') == 'disabled'
                and evidence.get('complete_validation') is True
                and len(evidence.get('commands', [])) == identity['command_count']
                and all(row['exit_code'] == 0 and row['elapsed_ms'] >= 0 for row in evidence['commands'])):
            result.update(status='PASSED', validation=evidence)
        else:
            result.update(status='FAILED' if evidence.get('status') == 'FAILED' else 'UNVERIFIED')
    if cancel.is_set() or pin(root, repository, cancel) != (identity, mirror):
        raise PermissionError('Local workflow lost its source or policy')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('workflow', choices=('pin', 'review', 'validate'))
    parser.add_argument('--gateway-root', required=True, type=Path)
    parser.add_argument('--repository', required=True)
    parser.add_argument('--head')
    parser.add_argument('--policy-sha256')
    parser.add_argument('--base')
    parser.add_argument('--scope', action='append')
    args = parser.parse_args()
    try:
        root = args.gateway_root.resolve(strict=True)
        # A separate operator process uses the desktop's active selection.
        os.environ[SETTING] = active_policy_path(root)
        result = run(root, args.repository, args.workflow, head=args.head, policy_sha256=args.policy_sha256,
                     base=args.base, scope=args.scope)
    except (OSError, ValueError, TypeError, KeyError, RuntimeError, subprocess.SubprocessError, tarfile.TarError):
        # Never echo raw git, Docker, policy or local filesystem diagnostics.
        result = {'workflow': args.workflow, 'status': 'BLOCKED',
                  'reason': 'Check the enabled policy, approved mirror, revisions and local prerequisites.'}
    print(json.dumps(result, sort_keys=True))
    return 0 if result['status'] in ('PINNED', 'REVIEWED', 'PASSED') else 2


if __name__ == '__main__':
    raise SystemExit(main())
