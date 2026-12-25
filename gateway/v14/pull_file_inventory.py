"""Changed-file coverage for a specific PR base/head, including GitHub's 3,000-file REST ceiling."""
from v14.github_origins import job_token, GitHubOrigins, PUBLIC_GITHUB, require_policy_origin

import io
import re
import threading
import time

import requests

from desktop.repository_validation import check_mirror, git_prefix, repository_name
from v14.github_collection import digest
from v14.engineering_source import preparation_lock, prepare_source
from v14.engineering_validation import cancellation_scope, load_policy, run_bounded
from v14.validation_host import executable


REST_FILE_LIMIT = 3000


def mirror_inventory(backend, job, base, head):
    """Diff the exact Git objects in this repository's host-approved mirror, including renames."""
    if not all(re.fullmatch(r'[0-9a-f]{40}', sha) for sha in (base, head)):
        raise ValueError('Cannot compare unpinned revisions')
    _, mirror, _, _, _ = load_policy(job['request']['repository'])
    cancel = backend.cancellation(job)
    for sha in (base, head):
        commit = backend.api(backend.root(job) + '/git/commits/' + sha, job=job)
        if commit.get('sha') != sha:
            raise ValueError('Commit does not match the pinned revision')
        prepare_source(dict(job, data=dict(job['data'], head_sha=sha)), job_token(backend, job), commit['tree']['sha'], cancel)
    return pinned_mirror_diff(backend, job, base, head, mirror)


def pinned_mirror_diff(backend, job, base, head, mirror):
    """Read only existing exact objects, with no network or mutable-ref fallback."""
    return pinned_mirror_diff_with_cancel(
        job['request']['repository'], base, head, mirror, backend.cancellation(job), job['deadline'],
        origins=GitHubOrigins.from_endpoint(job['request'].get('github_host')))


def pinned_mirror_diff_with_cancel(repository, base, head, mirror, cancel, deadline, *, origins=PUBLIC_GITHUB):
    """Compare exact approved objects without requiring an engineering-job adapter."""
    if not all(isinstance(sha, str) and re.fullmatch(r'[0-9a-f]{40}', sha) for sha in (base, head)):
        raise ValueError('Cannot compare unpinned revisions')
    git = executable('git')
    output = io.BytesIO()
    with preparation_lock(mirror, cancel), cancellation_scope(cancel, deadline):
        check_mirror(git, repository_name(repository), mirror, cancel=cancel, **({'origins': origins} if origins.enterprise else {}))
        prefix = git_prefix(git) + ['-c', 'protocol.https.allow=never', '--no-replace-objects',
                                   '--git-dir=' + str(mirror)]
        shallow = run_bounded(prefix + ['rev-parse', '--is-shallow-repository'], mirror.parent, 10, maximum=4096)
        if shallow['exit_code'] != 0 or shallow['output_tail'].strip() != 'false':
            raise ValueError('The approved mirror lacks complete history')
        for sha in (base, head):
            commit = run_bounded(prefix + ['rev-parse', '--verify', sha + '^{commit}'], mirror.parent, 10, maximum=4096)
            if commit['exit_code'] != 0 or commit['output_tail'].strip() != sha:
                raise ValueError('The approved mirror lacks the exact pinned commit')
        # Three-dot uses the PR merge base. Do not invoke external diff drivers,
        # text conversion, hooks, a working tree, or a network fetch.
        status = run_bounded(prefix + ['diff', '--no-ext-diff', '--no-textconv', '--find-renames',
                                      '--name-status', '-z', base + '...' + head, '--'],
                             mirror.parent, 60, maximum=16 * 1024 * 1024, destination=output)
    if status['exit_code'] != 0:
        raise ValueError('The approved mirror could not compare these commits')
    raw = output.getvalue()
    if raw and not raw.endswith(b'\0'):
        raise ValueError('Incomplete local diff')
    fields = iter(raw[:-1].split(b'\0') if raw else [])
    paths = {}
    for code in fields:
        if not re.fullmatch(rb'[ADMT]|R[0-9]+', code):
            raise ValueError('Unsupported local diff record')
        first = next(fields, b'').decode('utf-8')
        path = next(fields, b'').decode('utf-8') if code.startswith(b'R') else first
        if not first or not path or path in paths:
            raise ValueError('Incomplete or duplicate local filename')
        paths[path] = first if code.startswith(b'R') else None
    return paths


def public_inventory_revision(backend, request, root, expected=None):
    """Observe the exact public PR identity and optionally its retained file count."""
    pull = request['pull_number']
    endpoint = root + '/pulls/' + str(pull)
    base, head = request['base_sha'], request['commit_sha']
    pr = backend.api(endpoint)
    if (pr.get('head', {}).get('sha') != head or pr.get('base', {}).get('sha') != base or
            pr.get('head', {}).get('ref') != request['branch'] or
            pr.get('base', {}).get('ref') != request['base_branch'] or pr.get('state') != 'open'):
        raise ValueError('PR changed while collecting its changed files')
    count = pr.get('changed_files')
    if type(count) is not int or not 0 <= count <= 100000 or expected is not None and count != expected:
        raise ValueError('GitHub did not report the retained PR changed-file count')
    return count


def collect_public_inventory(backend, request, root):
    """Collect one public PR at exact base/head and cross GitHub's REST file ceiling."""
    pull = request['pull_number']
    endpoint = root + '/pulls/' + str(pull)
    base, head = request['base_sha'], request['commit_sha']
    expected = public_inventory_revision(backend, request, root)
    # Once metadata proves the REST ceiling is exceeded, one live page is
    # sufficient to bind a sample before the approved exact-object comparison.
    # Reading all 30 capped pages adds latency without making the capped REST
    # response complete.
    limit = min(expected, 100 if expected > REST_FILE_LIMIT else REST_FILE_LIMIT)
    paths = {}
    remote_pages = 0
    reason = None
    for start in range(0, max(1, limit), 100):
        rows = backend.api(endpoint + '/files?per_page=100&page=' + str(1 + start // 100))
        remote_pages += 1
        if not isinstance(rows, list) or len(rows) != min(100, limit - start):
            reason = 'INCOMPLETE_REMOTE_PAGE'
            break
        for row in rows:
            path = row.get('filename') if isinstance(row, dict) else None
            previous = row.get('previous_filename') if path and row.get('status') == 'renamed' else None
            if (not isinstance(path, str) or not path or path in paths or
                    row.get('status') == 'renamed' and (not isinstance(previous, str) or not previous)):
                reason = 'DUPLICATE_OR_INVALID_FILENAME'
                continue
            paths[path] = previous
    if expected > REST_FILE_LIMIT and reason is None:
        reason = 'GITHUB_PR_FILE_LIMIT'
    source = 'GITHUB_PR_FILES'
    if reason:
        try:
            policy, mirror, _, _, _ = load_policy(request['repository'])
            require_policy_origin(policy, request)
            origins = GitHubOrigins.from_endpoint(request.get('github_host'))
            exact = pinned_mirror_diff_with_cancel(
                request['repository'], base, head, mirror, threading.Event(), time.time() + 180,
                **({'origins': origins} if origins.enterprise else {}))
        except (ValueError, FileNotFoundError, TimeoutError):
            exact = None
        if exact is not None and len(exact) == expected and all(
                path in exact and exact[path] == previous for path, previous in paths.items()):
            paths, source, reason = exact, 'APPROVED_GIT_MIRROR', None
        elif exact is not None:
            reason = 'LOCAL_DIFF_DISAGREES_WITH_GITHUB'
    public_inventory_revision(backend, request, root, expected)
    coverage = {'source': source, 'base_sha': base, 'head_sha': head, 'expected': expected,
                'observed_unique': len(paths), 'missing': max(0, expected - len(paths)),
                'complete': reason is None, 'remote_pages_read': remote_pages,
                'remote_revision_revalidated': True}
    if reason:
        coverage['reason'] = reason
    return [{'path': path, **({'previous_path': previous} if previous is not None else {})}
            for path, previous in paths.items()], coverage


def temporary_api_failure(error):
    # TLS failures and explicit permission/rate-limit failures must not be
    # converted into local access. Only transient transport or server failures.
    if isinstance(error, requests.exceptions.SSLError):
        return False
    if isinstance(error, (requests.ConnectionError, requests.Timeout)):
        return True
    return isinstance(error, requests.HTTPError) and getattr(error.response, 'status_code', None) in {500, 502, 503, 504}


def offline_inventory(backend, job, base, head):
    _, mirror, _, _, _ = load_policy(job['request']['repository'])
    return pinned_mirror_diff(backend, job, base, head, mirror)


def inventory_binding(job, pull, base, head, expected):
    return digest(['pr-files:v2', job.get('id'), job.get('principal'), job['request']['repository'],
                      pull, base, head, job['request']['base'], expected, min(expected, REST_FILE_LIMIT), 100,
                      job['data'].get('actor_id'), job['data'].get('permission_scope'), job['data'].get('permission_revision'), job['request'].get('execution_binding_id')])


def collect(backend, job, pull, base, head, *, artifacts=None):
    endpoint = backend.root(job) + '/pulls/' + str(pull)

    def revision():
        pr = backend.api(endpoint, job=job)
        if (pr['head']['sha'] != head or pr['base']['sha'] != base or
                pr['base']['ref'] != job['request']['base'] or pr['state'] != 'open'):
            raise ValueError('PR changed while collecting its changed files')
        count = pr.get('changed_files')
        if type(count) is not int or count < 0:
            raise ValueError('GitHub did not report a valid PR changed-file count')
        return count

    expected = revision()
    limit = min(expected, REST_FILE_LIMIT)
    paths = {}
    reason = None
    interrupted = False
    # Only immutable filenames and rename pairs are resumable. Always perform the
    # first live file read before touching retained private pages. Current policy,
    # CI conclusions and final PR identity still require fresh observations.
    resumed_pages = 0
    remote_pages = 0
    scope = job['data'].get('permission_scope')
    actor = job['data'].get('actor_id')
    if not scope or type(actor) is not int or actor <= 0 or not job.get('principal') or limit <= 500:
        artifacts = None
    binding = inventory_binding(job, pull, base, head, expected)
    chain = binding
    resume_page = None
    for start in range(0, max(1, limit), 100):
        page = 1 + start // 100
        # Each lookup depends on the freshly authorized first page and the
        # preceding validated filename/rename projection, never a naked offset.
        purpose = 'pr-files-v2-' + chain
        saved = artifacts.pinned_json(job, purpose) if artifacts is not None and page > 1 and reason is None else None
        restored = saved is not None
        if restored and (not isinstance(saved, dict) or saved.get('scope_sha256') != binding
                         or saved.get('previous_sha256') != chain or saved.get('page') != page
                         or saved.get('next_page') != (page + 1 if start + 100 < limit else None)
                         or not isinstance(saved.get('rows'), list)
                         or saved.get('sha256') != digest([chain, page, saved['rows']])):
            raise ValueError('Invalid retained PR file continuation')
        try:
            if restored:
                rows = saved['rows']
                resumed_pages += 1
            else:
                rows = backend.api(endpoint + '/files?per_page=100&page=' + str(page), job=job)
                remote_pages += 1
        except requests.RequestException as error:
            if not temporary_api_failure(error):
                raise
            reason, interrupted = 'GITHUB_API_UNAVAILABLE_DURING_FILE_READ', True
            break
        if not isinstance(rows, list):
            raise ValueError('Invalid PR file collection')
        compact = []
        for row in rows:
            path = row.get('filename') if isinstance(row, dict) else None
            previous = row.get('previous_filename') if path and row.get('status') == 'renamed' else None
            if (not isinstance(path, str) or not path or path in paths or
                    row.get('status') == 'renamed' and (not isinstance(previous, str) or not previous)):
                reason = 'DUPLICATE_OR_INVALID_FILENAME'
                continue
            paths[path] = previous
            if artifacts is not None:
                item = {'filename': path}
                if previous:
                    item.update(status='renamed', previous_filename=previous)
                compact.append(item)
        if len(rows) != min(100, limit - start):
            reason = 'INCOMPLETE_REMOTE_PAGE'
            break
        if artifacts is not None and reason is None:
            previous = chain
            chain = digest([previous, page, compact])
            next_page = page + 1 if start + 100 < limit else None
            if page > 1 and not restored:
                try:
                    if revision() != expected:
                        raise ValueError('PR changed before file page checkpoint')
                except requests.RequestException as error:
                    if not temporary_api_failure(error):
                        raise
                    reason, interrupted = 'GITHUB_API_UNAVAILABLE_DURING_REVALIDATION', True
                    break
                artifacts.put_json(job, dict(scope_sha256=binding, previous_sha256=previous, page=page,
                                             next_page=next_page, rows=compact, sha256=chain), purpose)
            resume_page = next_page

    source = 'GITHUB_PR_FILES'
    if reason is None and expected > REST_FILE_LIMIT:
        reason = 'GITHUB_PR_FILE_LIMIT'
    if reason and not interrupted:
        try:
            exact = mirror_inventory(backend, job, base, head)
        except (InterruptedError, PermissionError):
            raise
        except requests.RequestException as error:
            if not temporary_api_failure(error):
                raise
            exact, interrupted, reason = None, True, 'GITHUB_API_UNAVAILABLE_DURING_MIRROR_PREPARATION'
        except (ValueError, FileNotFoundError, TimeoutError):
            exact = None
        if exact is not None:
            if len(exact) == expected and all(path in exact and exact[path] == old for path, old in paths.items()):
                paths, source, reason = exact, 'APPROVED_GIT_MIRROR', None
            else:
                reason = 'LOCAL_DIFF_DISAGREES_WITH_GITHUB'
    if not interrupted:
        try:
            if revision() != expected:
                raise ValueError('PR file count changed while collecting its changed files')
        except requests.RequestException as error:
            if not temporary_api_failure(error):
                raise
            reason, interrupted = 'GITHUB_API_UNAVAILABLE_DURING_REVALIDATION', True
    local_inventory_complete = False
    if interrupted:
        # revision() succeeded at entry, binding this invocation to authorized
        # exact base/head and count. Never start offline from an unverified target.
        try:
            exact = offline_inventory(backend, job, base, head)
        except (InterruptedError, PermissionError):
            raise
        except (ValueError, FileNotFoundError, TimeoutError):
            exact = None
        if exact is not None:
            if len(exact) == expected and all(path in exact and exact[path] == old for path, old in paths.items()):
                paths, source = exact, 'APPROVED_GIT_MIRROR_OFFLINE'
                local_inventory_complete = True
            else:
                reason = 'LOCAL_DIFF_DISAGREES_WITH_GITHUB'
    coverage = {'source': source, 'base_sha': base, 'head_sha': head, 'expected': expected,
                'observed_unique': len(paths), 'missing': max(0, expected - len(paths)), 'complete': reason is None and not interrupted,
                'renamed': {path: old for path, old in paths.items() if old is not None},
                'remote_pages_read': remote_pages, 'retained_pages_read': resumed_pages,
                'remote_revision_revalidated': not interrupted, 'local_inventory_complete': local_inventory_complete}
    coverage['inventory_sha256'] = digest([binding, sorted(paths.items())])
    if artifacts is not None:
        coverage['page_scope_sha256'] = binding
        coverage['checkpoint_sha256'] = chain
        coverage['next_page'] = resume_page
    if interrupted:
        coverage['recovery_action'] = 'REVALIDATE_EXACT_PR_WHEN_GITHUB_RETURNS'
    if reason:
        coverage['reason'] = reason
    return list(paths), coverage
