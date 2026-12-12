"""Journaled local Git transformations within an accepted engineering task.

An admitted implementation owner may use the host-enabled local workspace;
explicit authenticated workspace commands use the same fences. The source mirror
and remote refs are read-only. A resulting
commit is a private candidate: importing it still requires the ordinary review,
validation and publication owners. An interrupted command is observed, never
silently dispatched again.
"""
from contextlib import contextmanager
from copy import deepcopy
import hashlib
import io
import json
import os
from pathlib import Path
import re
import tempfile
import time

from desktop.repository_validation import check_mirror, mirror_path, repository_name
from v14.engineering_scope import accepted_scope
from v14.engineering_validation import _checkout_relative_parts, cancellation_scope, load_policy, patch_identity, run_bounded
from v14.execution_binding import canonical, fingerprint
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock
from v14.validation_host import executable
from v14.workspace_checkpoint import save
from v14.engineering_workspace_checks import catalog

ACTIONS = frozenset({'git_merge', 'git_rebase', 'git_status', 'git_conflict', 'git_resolve', 'git_continue', 'git_abort', 'git_import'})
MUTATING = ACTIONS - {'git_status', 'git_conflict'}
SHA = re.compile('[a-f0-9]{40}')
IDENTIFIER = re.compile('[A-Za-z0-9_-]{1,64}')
MAX_FILES = 100000
MAX_SOURCE_BYTES = 256 * 1024 * 1024


def _sha(value):
    if not isinstance(value, str) or not SHA.fullmatch(value):
        raise ValueError('Native Git requires an exact immutable commit identity')
    return value


def _git(root, args, *, maximum=4 * 1024 * 1024, destination=None, stdin=None, timeout=60):
    """Only host-constructed Git argv; no repository command, hook or network."""
    import subprocess
    flags = ['git', '--no-replace-objects', '--literal-pathspecs', '-c', 'core.hooksPath=' + os.devnull,
             '-c', 'core.fsmonitor=false', '-c', 'core.attributesFile=' + os.devnull,
             '-c', 'core.autocrlf=false', '-c', 'core.safecrlf=false',
             '-c', 'core.protectNTFS=true', '-c', 'core.protectHFS=true',
             '-c', 'credential.helper=', '-c', 'protocol.allow=never',
             '-c', 'gc.auto=0', '-c', 'maintenance.auto=false',
             '-c', 'commit.gpgSign=false', '-c', 'merge.conflictStyle=merge', '-c', 'rebase.autoStash=false',
             '-c', 'rebase.updateRefs=false', '-c', 'rebase.rescheduleFailedExec=false',
             '-c', 'core.editor=true', '-c', 'sequence.editor=true',
             '-c', 'user.name=Gateway Engineering', '-c', 'user.email=gateway@localhost']
    output = destination if destination is not None else io.BytesIO()
    result = run_bounded(flags + list(args), root, timeout, maximum=maximum, destination=output,
                         stdin=stdin if stdin is not None else subprocess.DEVNULL, isolate_git_config=True)
    return result['exit_code'], output.getvalue() if destination is None else b''


def _read(root, args, **options):
    code, raw = _git(root, args, **options)
    if code:
        raise ValueError('The isolated Git source could not be verified')
    return raw


def _text(root, args):
    return _read(root, args).decode('utf-8').strip()


def _safe_tree(root, commit):
    from v14.engineering_backend import safe_path
    rows, total, folded = {}, 0, set()
    raw = _read(root, ['ls-tree', '-r', '-l', '-z', '--full-tree', _sha(commit)], maximum=16 * 1024 * 1024)
    if raw and not raw.endswith(b'\0'):
        raise ValueError('The native Git tree is incomplete')
    for record in raw.split(b'\0')[:-1]:
        header, name = record.split(b'\t', 1)
        mode, kind, oid, size = header.decode('ascii').split()
        path = safe_path(name.decode('utf-8'))
        if _checkout_relative_parts(path) is None:
            raise ValueError('Native transformations require portable source paths outside Git administration')
        if mode not in {'100644', '100755'} or kind != 'blob' or not SHA.fullmatch(oid):
            raise ValueError('Native transformations require regular-file source trees')
        if path.casefold() in folded:
            raise ValueError('Native transformations reject case-ambiguous source trees')
        total += int(size)
        if len(rows) >= MAX_FILES or total > MAX_SOURCE_BYTES:
            raise ValueError('The native Git source exceeds its bounded checkout allowance')
        folded.add(path.casefold())
        rows[path] = {'sha': oid, 'mode': mode, 'size': int(size)}
    return rows


def _owner(backend, job):
    if accepted_scope(job['request']) != 'implement':
        raise PermissionError('Local source transformations require implementation scope')
    operations = getattr(backend, 'operations', None)
    service = getattr(operations, 'service', None)
    if service is None or '_execution_lease' not in job:
        raise PermissionError('Local Git requires its durable engineering execution owner')
    service.validate_execution(job)
    if backend.cancellation(job).is_set() or time.time() >= job['deadline']:
        raise InterruptedError('Local Git operation stopped')
    return service


def worker_enabled(job):
    try:
        policy, _, _, _, _ = load_policy(job['request']['repository'])
        digest = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        current = digest == job['data'].get('admission', {}).get('policy_sha256')
        return current and policy.get('workspace_terminal') is True and not job.get('_workspace_scoped_worker')
    except (KeyError, TypeError, ValueError, OSError):
        return False


def _command(job, action):
    request = action.get('request_id')
    if job.get('_workspace_scoped_worker'):
        raise PermissionError('A source-scoped child cannot transform the parent repository')
    if isinstance(request, str) and request == job.get('_workspace_user_command_id'):
        return request
    if worker_enabled(job):
        # The same admitted action has a deterministic command identity through
        # model retries and owner restart. Text cannot grant host workspace access.
        return 'worker-' + fingerprint([job['id'], action])[:40]
    raise PermissionError('Enable this repository local workspace or use an authenticated workspace command')


def _checkpoint(backend, job, record):
    save(backend, job, 'workspace_git_operations', record, member=record['operation_id'])
    job['data'].setdefault('workspace_git_operations', {})[record['operation_id']] = deepcopy(record)


def _public(record):
    return {key: deepcopy(record[key]) for key in ('operation_id', 'kind', 'source_sha', 'source_tree',
            'target_branch', 'target_sha', 'target_tree', 'upstream_sha', 'state', 'result_sha', 'result_tree',
            'observation', 'last_command', 'candidate_check_id', 'reason') if key in record} | {
        'remote_mutation': False, 'publication_authority': False, 'validation_status': 'NOT_VALIDATED'}


def _root(mirror, job, identity):
    from v14.workspace_git_retention import root_path
    root = root_path(mirror, job, identity)
    mirror_path(str(root))
    root.mkdir(parents=True, exist_ok=True, mode=0o700)
    return root


@contextmanager
def _locked(root):
    mirror_path(str(root / 'lock'))
    mirror_path(str(root / '.gateway-v14.lock'))
    lock = StateDirectoryLock(root / 'lock')
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned as error:
        raise ValueError('The isolated Git operation still has a physical owner') from error
    try:
        yield
    finally:
        lock.release()


@contextmanager
def _workspace(store, job, identity, mirror, policy_sha, *, legacy):
    from v14.workspace_git_retention import NativeWorkspaceOwner
    with NativeWorkspaceOwner(store, job, identity, mirror, policy_sha, legacy=legacy) as owner:
        root = _root(mirror, job, identity)
        owner.created(root)
        with _locked(root):
            yield root, root / 'checkout'


def _configuration(checkout, record):
    admin = checkout / '.git'
    mirror_path(str(admin))
    for name, expected in record['configuration'].items():
        path = admin / name
        mirror_path(str(path))
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError('The isolated Git configuration changed')
    if (admin / 'objects' / 'info' / 'alternates').exists():
        raise ValueError('The isolated Git repository cannot share an external object store')


def _prepare(backend, job, action, root, mirror, policy_sha):
    from v14.engineering_source import preparation_lock, prepare_source
    source, target = _sha(job['data']['head_sha']), _sha(action.get('target_sha'))
    branch = action.get('target_branch')
    if (not isinstance(branch, str) or not 1 <= len(branch) <= 240 or branch.startswith('-')
            or _git(root, ['check-ref-format', 'refs/heads/' + branch])[0]):
        raise ValueError('Choose an exact repository branch and its observed commit')
    if backend.ref(job, job['request']['branch']) != source or backend.ref(job, branch) != target:
        raise ValueError('The approved source or target branch changed')
    trees = {}
    for head in dict.fromkeys([source, target]):
        commit = backend.api(backend.root(job) + '/git/commits/' + head, job=job)
        if commit.get('sha') != head:
            raise ValueError('GitHub returned a different source commit')
        trees[head] = _sha(commit.get('tree', {}).get('sha'))
        selected = dict(job, data=dict(job['data'], head_sha=head))
        prepare_source(selected, backend.token(), trees[head], backend.cancellation(job))
    checkout = root / 'checkout'
    if checkout.exists():
        raise ValueError('An unjournaled native Git checkout already exists; inspect it before retrying')
    _read(root, ['init', '--quiet', '--template=', str(checkout)])
    admin = checkout / '.git'
    attributes = admin / 'info' / 'attributes'
    attributes.parent.mkdir(exist_ok=True)
    attributes.write_text('* -filter -ident -text -working-tree-encoding merge conflict-marker-size=7\n', encoding='ascii')
    # Copy bounded Git objects, never refs, repository config, hooks or alternates.
    with preparation_lock(mirror, backend.cancellation(job)):
        check_mirror(executable('git'), repository_name(job['request']['repository']), mirror,
                     cancel=backend.cancellation(job))
        if _text(root, ['--git-dir=' + str(mirror), 'rev-parse', '--is-shallow-repository']) != 'false':
            raise ValueError('Native merge and rebase require complete local ancestry')
        with tempfile.TemporaryFile(dir=root) as objects, tempfile.TemporaryFile(dir=root) as pack:
            _read(root, ['--git-dir=' + str(mirror), 'rev-list', '--objects', '--no-object-names', source, target],
                  destination=objects, maximum=8 * 1024 * 1024)
            objects.seek(0)
            _read(root, ['--git-dir=' + str(mirror), 'pack-objects', '--quiet', '--stdout'], stdin=objects,
                  destination=pack, maximum=MAX_SOURCE_BYTES)
            pack.seek(0)
            _read(checkout, ['index-pack', '--stdin'], stdin=pack)
    for head in trees:
        if _text(checkout, ['rev-parse', '--verify', head + '^{tree}']) != trees[head]:
            raise ValueError('Copied Git objects differ from the observed source')
        _safe_tree(checkout, head)
    upstream = _text(checkout, ['merge-base', '--all', source, target])
    _sha(upstream)
    if action['action'] == 'git_rebase':
        if action.get('upstream_sha') != upstream:
            raise ValueError('Rebase must retain the observed common ancestor as upstream_sha')
        commits = _text(checkout, ['rev-list', '--parents', upstream + '..' + source]).splitlines()
        if len(commits) > 128 or any(len(row.split()) != 2 for row in commits):
            raise ValueError('This native rebase supports at most 128 linear source commits')
        for row in commits:
            _safe_tree(checkout, row.split()[0])
    _read(checkout, ['checkout', '--quiet', '--detach', source])
    if _read(checkout, ['status', '--porcelain=v1', '-z', '--untracked-files=all']):
        raise ValueError('Native Git requires a clean source checkout')
    return dict(operation_id=action['operation_id'], kind=action['action'].removeprefix('git_'),
                source_sha=source, source_tree=trees[source], target_branch=branch, target_sha=target,
                target_tree=trees[target], upstream_sha=upstream, policy_sha256=policy_sha,
                binding=fingerprint([job['principal'], job['id'], job['request'].get('execution_binding_id'),
                                     job['request']['repository'], job['request']['branch'], source]),
                configuration={name: hashlib.sha256((admin / name).read_bytes()).hexdigest()
                               for name in ('config', 'info/attributes')}, state='PREPARED', commands={})


def _observe(checkout, record):
    from v14.engineering_backend import safe_path
    _configuration(checkout, record)
    head = _sha(_text(checkout, ['rev-parse', '--verify', 'HEAD']))
    status = _read(checkout, ['status', '--porcelain=v1', '-z', '--untracked-files=all'])
    raw = _read(checkout, ['ls-files', '--unmerged', '-z'])
    conflicts = {}
    for entry in raw.split(b'\0')[:-1]:
        metadata, name = entry.split(b'\t', 1)
        mode, blob, stage = metadata.decode('ascii').split()
        path = safe_path(name.decode('utf-8'))
        if mode not in {'100644', '100755'} or not SHA.fullmatch(blob) or stage not in {'1', '2', '3'}:
            raise ValueError('The Git conflict has an unsupported source object')
        conflicts.setdefault(path, {})[stage] = {'blob_sha': blob, 'mode': mode}
    if len(conflicts) > 20:
        raise ValueError('The Git conflict exceeds the coordinated file allowance')
    rows = []
    for path, stages in sorted(conflicts.items()):
        selected = checkout / path
        mirror_path(str(selected))
        if selected.exists() and (not selected.is_file() or selected.stat().st_size > 512 * 1024):
            raise ValueError('The Git conflict exceeds the supported regular-file boundary')
        raw_file = selected.read_bytes() if selected.exists() else None
        rows.append({'path': path, 'stages': stages, 'working_sha256': hashlib.sha256(raw_file).hexdigest() if raw_file is not None else None})
    diff = _read(checkout, ['diff', '--no-ext-diff', '--no-textconv', '--binary', 'HEAD', '--'], maximum=4 * 1024 * 1024)
    index = _read(checkout, ['ls-files', '--stage', '-z'], maximum=16 * 1024 * 1024)
    observation = {'head_sha': head, 'conflicts': rows, 'clean': not status,
                   'snapshot_sha256': fingerprint([head, status.hex(), hashlib.sha256(diff).hexdigest(),
                                                   hashlib.sha256(index).hexdigest(), rows])}
    merge_head = checkout / '.git' / 'MERGE_HEAD'
    rebase = checkout / '.git' / 'rebase-merge'
    if merge_head.exists():
        if record['kind'] != 'merge' or merge_head.read_text().strip() != record['target_sha'] or head != record['source_sha']:
            raise ValueError('The pending merge does not match its retained intent')
        observation['pending'] = 'merge'
    elif rebase.is_dir():
        mirror_path(str(rebase))
        if (record['kind'] != 'rebase' or (rebase / 'orig-head').read_text().strip() != record['source_sha']
                or (rebase / 'onto').read_text().strip() != record['target_sha']):
            raise ValueError('The pending rebase does not match its retained intent')
        observation['pending'] = 'rebase'
    else:
        observation['pending'] = None
    return observation


def _reconcile(backend, job, checkout, record):
    observed = _observe(checkout, record)
    record['observation'] = observed
    if observed['pending']:
        record['state'] = 'CONFLICTED' if observed['conflicts'] else 'AWAITING_CONTINUE'
    elif observed['clean']:
        head = observed['head_sha']
        if record.get('last_command') == 'git_abort' and head == record['source_sha']:
            record['state'] = 'ABORTED'
        elif (_git(checkout, ['merge-base', '--is-ancestor', record['target_sha'], head])[0] == 0
              and (record['kind'] == 'merge' or record.get('last_exit_code') == 0
                   and record.get('last_command') in {'git_rebase', 'git_continue'})):
            if record['kind'] == 'merge' and _git(checkout, ['merge-base', '--is-ancestor', record['source_sha'], head])[0]:
                raise ValueError('The merge result lost its original source ancestry')
            _safe_tree(checkout, head)
            record.update(state='COMPLETED', result_sha=head,
                          result_tree=_sha(_text(checkout, ['rev-parse', '--verify', 'HEAD^{tree}'])))
        else:
            record.update(state='UNKNOWN', reason='DISPATCH_RESULT_NOT_PROVEN')
    else:
        record.update(state='UNKNOWN', reason='UNEXPECTED_WORKTREE_STATE')
    _checkpoint(backend, job, record)
    return _public(record)


def _restrictions(job, paths, *, deleting=()):
    from v14.engineering_intent import require_operation
    require_operation(job, 'COMMIT')
    for path in paths:
        selected = {'kind': 'PATH', 'values': [path]}
        require_operation(job, 'SOURCE_CHANGE', selected)
        if path in deleting:
            require_operation(job, 'DELETE', selected)


def _conflict_page(backend, job, checkout, record, action):
    observed = _observe(checkout, record)
    if observed != record.get('observation') or record['state'] != 'CONFLICTED':
        raise ValueError('Read the current retained conflict before requesting its source')
    selected = next((row for row in observed['conflicts'] if row['path'] == action.get('path')), None)
    if selected is None:
        raise ValueError('Select a path from the retained conflict')
    start, count = action.get('start_line', 1), action.get('line_count', 80)
    if type(start) is not int or type(count) is not int or start < 1 or not 1 <= count <= 200:
        raise ValueError('Read one to 200 lines from a positive conflict line')
    path = checkout / selected['path']
    raw = path.read_bytes() if path.exists() else None
    digest = hashlib.sha256(raw).hexdigest() if raw is not None else None
    if digest != selected['working_sha256'] or raw is not None and b'\0' in raw:
        raise ValueError('The conflict bytes changed or are not supported text')
    lines = (raw or b'').decode('utf-8').splitlines(True)
    if start > len(lines) + 1:
        raise ValueError('Conflict read starts beyond its current source')
    shown, size = [], 0
    for line in lines[start - 1:start - 1 + count]:
        if size + len(line.encode()) > 16000:
            break
        shown.append(line)
        size += len(line.encode())
    if not shown and start <= len(lines):
        raise ValueError('One conflict line exceeds the bounded preview allowance')
    _owner(backend, job)
    if _observe(checkout, record) != observed:
        raise ValueError('The conflict changed while its source was being read')
    end = start + len(shown) - 1
    return dict(_public(record), path=selected['path'], working_sha256=selected['working_sha256'],
                snapshot_sha256=observed['snapshot_sha256'], content=''.join(shown), start_line=start,
                end_line=end, total_lines=len(lines), present=raw is not None,
                next_line=end + 1 if end < len(lines) else None,
                complete=start == 1 and end == len(lines))


def _import(backend, job, checkout, record):
    from v14.agent_candidates import verify_changes
    base, target = _safe_tree(checkout, record['source_sha']), _safe_tree(checkout, record['result_sha'])
    paths = sorted(path for path in base.keys() | target.keys()
                   if base.get(path) != target.get(path))
    if not paths:
        return dict(_public(record), candidate_status='NO_SOURCE_CHANGES')
    if len(paths) > 20:
        raise ValueError('Import at most 20 coordinated text changes through the normal candidate owner')
    _restrictions(job, paths, deleting=[path for path in paths if path not in target])
    changes = []
    for path in paths:
        before, after = base.get(path), target.get(path)
        if after and after['size'] > 512 * 1024:
            raise ValueError('Native candidate exceeds the text allowance')
        content = _read(checkout, ['cat-file', 'blob', after['sha']], maximum=512 * 1024).decode('utf-8') if after else None
        changes.append(dict(path=path, expected_blob_sha=before['sha'] if before else None, content=content,
                            mode=after['mode'] if after else before['mode']))
    changes = verify_changes(job, changes)
    patch = patch_identity(record['source_sha'], changes)
    check = fingerprint(['native-git', record['operation_id'], patch, record['policy_sha256']])
    checks = job['data'].setdefault('workspace_checks', {})
    if len(checks) >= 64 and check not in checks:
        raise ValueError('The job has reached its retained candidate allowance')
    reference = backend.private_artifacts.put_json(job, changes, 'native-git-candidate')
    candidate = dict(check_id=check, source_sha=record['source_sha'], patch_identity=patch,
                     policy_sha256=record['policy_sha256'], check_index=None, status='UNVERIFIED',
                     candidate_ref=reference, scope='exploratory', complete_validation=False,
                     native_git_operation_id=record['operation_id'], result_sha=record['result_sha'])
    save(backend, job, 'workspace_checks', candidate, member=check)
    checks[check] = candidate
    record['candidate_check_id'] = check
    _checkpoint(backend, job, record)
    return dict(_public(record), candidate=candidate)


def act(backend, job, action):
    kind, identity = action.get('action'), action.get('operation_id')
    if (kind not in ACTIONS or not isinstance(identity, str) or not IDENTIFIER.fullmatch(identity)
            or action.get('head_sha') != job['data'].get('head_sha')):
        raise ValueError('Select a native Git operation at the accepted source revision')
    allowed = {'action', 'head_sha', 'operation_id', 'request_id'} | {
        'git_merge': {'target_branch', 'target_sha'}, 'git_rebase': {'target_branch', 'target_sha', 'upstream_sha'},
        'git_conflict': {'path', 'start_line', 'line_count'},
        'git_resolve': {'snapshot_sha256', 'resolutions'}, 'git_continue': {'snapshot_sha256'},
        'git_abort': {'snapshot_sha256'}}.get(kind, set())
    if set(action) - allowed:
        raise ValueError('Unexpected native Git operation arguments')
    service = _owner(backend, job)
    command = _command(job, action) if kind in MUTATING else None
    policy_sha, _ = catalog(job)
    _, mirror, _, _, _ = load_policy(job['request']['repository'])
    binding = fingerprint([job['principal'], job['id'], job['request'].get('execution_binding_id'),
                           job['request']['repository'], job['request']['branch'], job['data']['head_sha']])
    records = job['data'].get('workspace_git_operations', {})
    record = deepcopy(records.get(identity))
    if record is None and (kind not in {'git_merge', 'git_rebase'} or len(records) >= 8):
        raise ValueError('Start at most eight retained native Git operations per job')
    with _workspace(service.store, job, identity, mirror, policy_sha, legacy=record is not None) as (root, checkout), \
            cancellation_scope(backend.cancellation(job), job['deadline']):
        if record is None:
            from v14.engineering_intent import require_operation
            require_operation(job, 'MERGE')
            require_operation(job, 'SOURCE_CHANGE')
            require_operation(job, 'COMMIT')
            # Retain the request before creating even the private checkout. A
            # crash during preparation never makes a partially created tree an
            # invitation to start this operation a second time.
            record = dict(operation_id=identity, kind=kind.removeprefix('git_'), source_sha=job['data']['head_sha'],
                          target_branch=action.get('target_branch'), target_sha=_sha(action.get('target_sha')),
                          upstream_sha=action.get('upstream_sha'), binding=binding, policy_sha256=policy_sha,
                          state='PREPARATION_INCOMPLETE', commands={}, preparation_command=command,
                          observation={'snapshot_sha256': fingerprint(['PREPARATION', action]), 'pending': 'preparation'})
            _checkpoint(backend, job, record)
            record = _prepare(backend, job, action, root, mirror, policy_sha)
            base, target = _safe_tree(checkout, record['source_sha']), _safe_tree(checkout, record['target_sha'])
            changed = {path for path in base.keys() | target.keys() if base.get(path) != target.get(path)}
            _restrictions(job, changed, deleting=base.keys() - target.keys())
            record['observation'] = _observe(checkout, record)
            _checkpoint(backend, job, record)
        if record['binding'] != binding or record['policy_sha256'] != policy_sha:
            raise ValueError('The native Git source, owner or validation policy changed')
        if kind in {'git_merge', 'git_rebase'} and (record['kind'] != kind.removeprefix('git_')
                or record['target_branch'] != action.get('target_branch') or record['target_sha'] != action.get('target_sha')
                or kind == 'git_rebase' and record['upstream_sha'] != action.get('upstream_sha')):
            raise ValueError('A retained Git operation identity cannot be reused for different source')
        if 'configuration' not in record:
            if kind == 'git_abort' and record['state'] == 'PREPARATION_INCOMPLETE':
                if action.get('snapshot_sha256') != record['observation']['snapshot_sha256']:
                    raise ValueError('Abort the exact retained preparation identity')
                record.update(state='ABORTED', last_command=kind)
                record['commands'][command] = fingerprint(action)
                _checkpoint(backend, job, record)
                return _public(record)
            if kind == 'git_status' or kind in {'git_merge', 'git_rebase'}:
                return _public(record)
            raise ValueError('The interrupted preparation must be inspected or aborted; it cannot be replayed')
        if kind == 'git_status':
            if record['state'] in {'DISPATCHED', 'UNKNOWN'}:
                return _reconcile(backend, job, checkout, record)
            if _observe(checkout, record) != record.get('observation'):
                raise ValueError('The retained Git observation no longer describes the isolated checkout')
            return _public(record)
        if kind == 'git_conflict':
            return _conflict_page(backend, job, checkout, record, action)
        digest = fingerprint(action)
        if command in record['commands']:
            if record['commands'][command] != digest:
                raise ValueError('A native Git command identity cannot change its payload')
            return _reconcile(backend, job, checkout, record) if record['state'] in {'DISPATCHED', 'UNKNOWN'} else _public(record)
        if kind in {'git_merge', 'git_rebase'} and record['state'] != 'PREPARED':
            return _reconcile(backend, job, checkout, record) if record['state'] in {'DISPATCHED', 'UNKNOWN'} else _public(record)
        if len(record['commands']) >= 32:
            raise ValueError('The native Git command allowance is exhausted')
        observed = _observe(checkout, record)
        if record.get('observation', {}).get('snapshot_sha256') != observed['snapshot_sha256']:
            raise ValueError('The isolated checkout changed outside its retained operation')
        if kind in {'git_resolve', 'git_continue', 'git_abort'} and action.get('snapshot_sha256') != observed['snapshot_sha256']:
            raise ValueError('Refresh the exact Git conflict snapshot before applying a command')
        if kind == 'git_import':
            if record['state'] != 'COMPLETED' or observed['head_sha'] != record['result_sha'] or not observed['clean']:
                raise ValueError('Import requires a complete unchanged native Git result')
            _owner(backend, job)
            result = _import(backend, job, checkout, record)
            record['commands'][command] = digest
            _checkpoint(backend, job, record)
            return result
        if kind == 'git_resolve':
            resolutions = action.get('resolutions')
            conflicts = {row['path']: row for row in observed['conflicts']}
            if (record['state'] != 'CONFLICTED' or not isinstance(resolutions, list) or not 1 <= len(resolutions) <= 20
                    or len({row.get('path') for row in resolutions if isinstance(row, dict)}) != len(resolutions)):
                raise ValueError('Resolve one to 20 distinct paths from the current conflict')
            total = 0
            for row in resolutions:
                if (not isinstance(row, dict) or set(row) != {'path', 'working_sha256', 'content'} or row.get('path') not in conflicts
                        or row['working_sha256'] != conflicts[row['path']]['working_sha256']
                        or row['content'] is not None and (not isinstance(row['content'], str) or '\0' in row['content']
                            or re.search(r'^(?:<<<<<<<|=======|>>>>>>>)', row['content'], re.M))):
                    raise ValueError('Each resolution must replace an exact conflict without unresolved markers')
                total += len((row['content'] or '').encode())
            if total > 512 * 1024:
                raise ValueError('Conflict resolutions exceed the coordinated text allowance')
            _restrictions(job, [row['path'] for row in resolutions], deleting=[row['path'] for row in resolutions if row['content'] is None])
        elif kind == 'git_continue':
            if record['state'] != 'AWAITING_CONTINUE' or not observed['pending'] or observed['conflicts']:
                raise ValueError('Resolve every conflict before continuing its retained Git operation')
        elif kind == 'git_abort':
            if record['state'] not in {'CONFLICTED', 'AWAITING_CONTINUE', 'UNKNOWN', 'PREPARED'}:
                raise ValueError('Only an unfinished isolated Git operation can be aborted')
        # Refresh authority and remote source before each physical transformation.
        _owner(backend, job)
        if kind != 'git_abort':
            from v14.engineering_intent import require_operation
            require_operation(job, 'MERGE')
            require_operation(job, 'COMMIT')
        if kind != 'git_abort' and (backend.ref(job, job['request']['branch']) != record['source_sha']
                                   or backend.ref(job, record['target_branch']) != record['target_sha']):
            raise ValueError('The source or target branch advanced before local dispatch')
        record['commands'][command] = digest
        record.update(state='DISPATCHED', last_command=kind, last_exit_code=None)
        _checkpoint(backend, job, record)
        # No caller retries this block after DISPATCHED. A lost response leaves
        # its Git state available to the separate read-only reconciliation path.
        if kind == 'git_merge':
            code, _ = _git(checkout, ['merge', '--no-ff', '--no-edit', '--no-gpg-sign', record['target_sha']])
        elif kind == 'git_rebase':
            code, _ = _git(checkout, ['rebase', '--merge', '--no-autostash', '--no-verify', '--onto',
                                    record['target_sha'], record['upstream_sha'], 'HEAD'])
        elif kind == 'git_resolve':
            code = 0
            for row in action['resolutions']:
                path = checkout / row['path']
                mirror_path(str(path))
                if row['content'] is None:
                    path.unlink(missing_ok=True)
                else:
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(row['content'].encode('utf-8'))
                _read(checkout, ['--literal-pathspecs', 'add', '--', row['path']])
        elif kind == 'git_continue':
            code, _ = _git(checkout, ['commit', '--no-edit', '--no-gpg-sign'] if record['kind'] == 'merge'
                          else ['rebase', '--continue'])
        elif kind == 'git_abort':
            if observed['pending']:
                code, _ = _git(checkout, [record['kind'], '--abort'])
            elif observed['clean']:
                # Explicit abort discards only this owned, observed, isolated
                # candidate, including a completed but unacknowledged rebase.
                code, _ = _git(checkout, ['reset', '--hard', record['source_sha']])
            else:
                raise ValueError('The interrupted checkout cannot be safely aborted automatically')
        service.validate_execution(job)
        record['last_exit_code'] = code
        _checkpoint(backend, job, record)
        return _reconcile(backend, job, checkout, record)
