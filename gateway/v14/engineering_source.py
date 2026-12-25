"""Prepare a pinned source revision before entering network-isolated validation."""
from contextlib import contextmanager
import base64
import hashlib
import json
import re
import time

import requests

from desktop.repository_validation import check_mirror, git_environment, git_prefix, repository_name, run
from v14.engineering_validation import load_policy
from v14.state_lock import StateDirectoryLock, StateDirectoryAlreadyOwned
from v14.validation_host import executable
from v14.github_origins import GitHubOrigins, require_policy_origin


@contextmanager
def preparation_lock(mirror, cancel):
    lock = StateDirectoryLock(mirror.parent / (mirror.name + '.prepare') / 'lock')
    while True:
        if cancel.is_set():
            raise InterruptedError('Source preparation stopped')
        try:
            lock.acquire()
            break
        except StateDirectoryAlreadyOwned:
            cancel.wait(.2)
    try:
        yield
    finally:
        lock.release()


def prepare_source(job, token, expected_tree, cancel):
    from v14.github_credential_use import require_managed_github_credential_use
    policy, mirror, _, _, _ = load_policy(job['request']['repository'])
    origins = GitHubOrigins.from_endpoint(job['request'].get('github_host'))
    require_policy_origin(policy, job['request'])
    repository = repository_name(job['request']['repository'])
    head = job['data']['head_sha']
    git = executable('git')
    # The same mirror can serve independent jobs; serialize only preparation.
    with preparation_lock(mirror, cancel):
        check_mirror(git, repository, mirror, cancel=cancel, **({'origins': origins} if origins.enterprise else {}))
        prefix = git_prefix(git) + ['--git-dir=' + str(mirror)]
        try:
            observed = run(prefix + ['rev-parse', '--verify', head + '^{commit}'],
                           env=git_environment(), cancel=cancel, label='Inspect pinned source')
        except ValueError:
            remaining = max(1, min(900, job['deadline'] - time.time()))
            run(prefix + ['fetch', '--quiet', '--no-tags', origins.repository_url(repository), head],
                env=git_environment(token, **({'origins': origins} if origins.enterprise else {})), cancel=cancel, timeout=remaining, label='Prepare pinned source',
                credential_admission=require_managed_github_credential_use)
            observed = run(prefix + ['rev-parse', '--verify', head + '^{commit}'],
                           env=git_environment(), cancel=cancel, label='Verify pinned source')
        tree = run(prefix + ['rev-parse', '--verify', head + '^{tree}'],
                   env=git_environment(), cancel=cancel, label='Verify source tree')
        if observed != head or tree != expected_tree:
            raise ValueError('Prepared source differs from the observed GitHub revision')
    return {'head_sha': head, 'tree_sha': tree, 'status': 'VERIFIED'}


def transient_source_failure(error):
    """Never replace authentication, access, quota, TLS or local-policy rejection."""
    if isinstance(error, requests.HTTPError):
        return error.response is not None and error.response.status_code in {500, 502, 503, 504}
    if isinstance(error, (requests.exceptions.SSLError, requests.exceptions.ProxyError)):
        return False
    return isinstance(error, (requests.ConnectionError, requests.Timeout, requests.exceptions.ChunkedEncodingError))


def read_pinned_mirror(job, token, revision, action, cancel, *, path=None, blob=None, base=None,
                       expected_tree=None, expected_base_tree=None):
    """Read only approved immutable Git objects; never resolve live remote refs."""
    from v14.engineering_backend import blob_sha, safe_path
    from v14.github_credential_use import require_managed_github_credential_use
    sha = re.compile(r'[a-f0-9]{40}')
    if not isinstance(revision, str) or not sha.fullmatch(revision):
        raise ValueError('Local source requires an exact commit')
    if action not in {'tree', 'blob', 'compare'}:
        raise ValueError('Unsupported local source operation')
    if action == 'compare' and (not isinstance(base, str) or not sha.fullmatch(base)):
        raise ValueError('Local comparison requires an exact base commit')
    if action == 'blob' and (not isinstance(blob, str) or not sha.fullmatch(blob)):
        raise ValueError('Local source requires an exact blob')
    if any(value is not None and (not isinstance(value, str) or not sha.fullmatch(value))
           for value in (expected_tree, expected_base_tree)):
        raise ValueError('Invalid expected Git tree')
    repository = repository_name(job['request']['repository'])
    policy, mirror, _, _, _ = load_policy(repository)
    origins = GitHubOrigins.from_endpoint(job['request'].get('github_host'))
    require_policy_origin(policy, job['request'])
    admitted = job['data'].get('admission', {}).get('policy_sha256')
    if admitted and admitted != hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest():
        raise ValueError('Approved source policy changed')
    git = executable('git')
    with preparation_lock(mirror, cancel):
        check_mirror(git, repository, mirror, cancel=cancel, **({'origins': origins} if origins.enterprise else {}))
        prefix = git_prefix(git) + ['--git-dir=' + str(mirror), '--literal-pathspecs']
        env = dict(git_environment(), GIT_NO_REPLACE_OBJECTS='1', GIT_NO_LAZY_FETCH='1', GIT_OPTIONAL_LOCKS='0')
        fetch_env = dict(git_environment(token, **({'origins': origins} if origins.enterprise else {})), GIT_NO_REPLACE_OBJECTS='1', GIT_NO_LAZY_FETCH='1')
        def git_read(args, *, maximum=1024 * 1024, raw=False):
            remaining = min(60, job['deadline'] - time.time())
            if remaining <= 0 or cancel.is_set():
                raise InterruptedError('Local source read stopped')
            return run(prefix + args, env=env, timeout=remaining, cancel=cancel, label='Read pinned Git source',
                       raw_output=raw, maximum=maximum)
        fetched = []
        def verify_commit(commit):
            try:
                actual = git_read(['rev-parse', '--verify', commit + '^{commit}'])
            except ValueError:
                remaining = min(120, job['deadline'] - time.time())
                if cancel.is_set() or remaining <= 0:
                    raise InterruptedError('Local source read stopped')
                run(prefix + ['fetch', '--quiet', '--no-tags', '--no-recurse-submodules',
                              origins.repository_url(repository), commit],
                    env=fetch_env, timeout=remaining, cancel=cancel, label='Fetch pinned Git revision',
                    credential_admission=require_managed_github_credential_use)
                fetched.append(commit)
                actual = git_read(['rev-parse', '--verify', commit + '^{commit}'])
            if actual != commit:
                raise ValueError('Local commit identity changed')
        verify_commit(revision)
        tree = git_read(['rev-parse', '--verify', revision + '^{tree}'])
        if not sha.fullmatch(tree) or expected_tree is not None and tree != expected_tree:
            raise ValueError('Local tree differs from the observed revision')
        def entries(raw):
            result = {}
            if raw and not raw.endswith(b'\0'):
                raise ValueError('Incomplete local tree')
            for record in raw.split(b'\0')[:-1]:
                header, name = record.split(b'\t', 1)
                mode, kind, oid = header.decode('ascii').split(' ')
                name = safe_path(name.decode('utf-8'))
                if not sha.fullmatch(oid) or name in result or (mode, kind) not in {
                        ('100644', 'blob'), ('100755', 'blob'), ('120000', 'blob'), ('160000', 'commit')}:
                    raise ValueError('Unsupported or duplicate Git tree entry')
                result[name] = {'sha': oid, 'mode': mode}
            return result
        if action == 'tree':
            payload = {'tree': entries(git_read(['ls-tree', '-r', '-z', '--full-tree', revision],
                                                raw=True, maximum=4 * 1024 * 1024))}
        elif action == 'blob':
            path = safe_path(path)
            selected = entries(git_read(['ls-tree', '-z', '--full-tree', revision, '--', path], raw=True))
            entry = selected.get(path)
            if len(selected) != 1 or not entry or entry['sha'] != blob or entry['mode'] not in {'100644', '100755'}:
                raise ValueError('The requested blob is not a regular file at the pinned revision')
            raw = git_read(['cat-file', 'blob', blob], raw=True, maximum=4 * 1024 * 1024)
            if blob_sha(raw) != blob:
                raise ValueError('Local blob identity mismatch')
            payload = {'encoding': 'base64', 'size': len(raw), 'content': base64.b64encode(raw).decode('ascii')}
        else:
            verify_commit(base)
            if git_read(['rev-parse', '--is-shallow-repository']) != 'false':
                raise ValueError('A shallow mirror cannot establish complete comparison ancestry')
            if expected_base_tree is not None and git_read(['rev-parse', '--verify', base + '^{tree}']) != expected_base_tree:
                raise ValueError('Local base tree differs from the observed revision')
            merge_base = git_read(['merge-base', '--all', base, revision])
            if not sha.fullmatch(merge_base):
                raise ValueError('Local comparison baseline unavailable')
            diff = ['diff', '--no-ext-diff', '--no-textconv', '--no-renames']
            selectors = [base + '...' + revision, '--']
            names = git_read(diff + ['--name-status', '-z'] + selectors, raw=True, maximum=4 * 1024 * 1024)
            if names and not names.endswith(b'\0'):
                raise ValueError('Incomplete local comparison')
            parts = names.split(b'\0')[:-1]
            if len(parts) % 2:
                raise ValueError('Invalid local comparison inventory')
            files = []
            for status, name in zip(parts[::2], parts[1::2]):
                if status not in {b'A', b'M', b'D', b'T'}:
                    raise ValueError('Unsupported local comparison status')
                files.append({'filename': safe_path(name.decode('utf-8')), 'status': status.decode('ascii')})
            payload = {'base_sha': base, 'head_sha': revision, 'merge_base_sha': merge_base,
                       'files': files[:200], 'files_total': len(files), 'files_complete': len(files) <= 200,
                       'patch_state': 'UNAVAILABLE'}
            try:
                patch = git_read(diff + ['--no-color'] + selectors, raw=True, maximum=64 * 1024)
                payload.update(patch=patch.decode('utf-8'), patch_state='COMPLETE', patch_format='UNIFIED_TEXT_NO_BINARY_PAYLOAD')
            except (ValueError, UnicodeError):
                if cancel.is_set():
                    raise InterruptedError('Local comparison stopped')
                # Path coverage remains useful when the bounded patch cannot be read.
        if cancel.is_set():
            raise InterruptedError('Local source read stopped')
    return payload, {'schema': 'gateway.local-git-source.v1', 'repository': repository, 'github_host': origins.host, 'head_sha': revision,
                     'tree_sha': tree, 'action': action, 'fetched_exact_commits': fetched,
                     'source_transport': 'LOCAL_GIT_MIRROR', 'live_github_verification': False,
                     'remote_mutation': False, **({'base_sha': base} if action == 'compare' else {}),
                     **({'path': path, 'blob_sha': blob} if action == 'blob' else {})}


def source_blob(backend, job, path, blob):
    endpoint = backend.root(job) + '/git/blobs/' + blob
    try:
        return backend.api(endpoint, job=job)
    except requests.RequestException as error:
        if not transient_source_failure(error):
            raise
        result, receipt = backend.local_source_fallback(job, error, endpoint, job['data']['head_sha'],
                                                       'blob', path=path, blob=blob)
        return dict(result, source_transport=receipt['source_transport'], source_receipt=receipt)
