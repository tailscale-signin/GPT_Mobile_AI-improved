"""Opt-in job-scoped inspection of existing Git objects. No checkout or credential reaches Git."""
from contextlib import closing
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sqlite3
import tempfile
import threading
import time

import requests

from desktop.repository_validation import check_mirror, git_prefix, repository_name
from v14.engineering_source import preparation_lock
from v14.engineering_validation import cancellation_scope, check_cancellation, load_policy, run_bounded
from v14.github_collection import digest
from v14.github_origins import GitHubOrigins, require_policy_origin
from v14.repository_provider_access import ProviderAccessError
from v14.validation_host import executable


SLOTS = threading.BoundedSemaphore(2)
SHA = re.compile('[0-9a-f]{40}')
STATUS = re.compile(r'[ADMT]|[RC](?:0[0-9]{2}|100)')
RAW = re.compile(r':([0-7]{6}) ([0-7]{6}) ([0-9a-f]{40}) ([0-9a-f]{40}) (\S+)')
MODES = {'000000': 'absent', '100644': 'file', '100755': 'executable', '120000': 'symlink', '160000': 'submodule'}
MAX_FILES = 100_000
MAX_BYTES = 64 * 1024 * 1024
MAX_DETAIL = 64 * 1024
MAX_PAGE_PROBE = 1024 * 1024
MAX_PAGE_BYTES = 128 * 1024
GENERATED_DIRS = frozenset({'build', 'dist', 'generated', 'node_modules', '.gradle', 'out', '__pycache__'})
GENERATED_SUFFIX = re.compile(r'(?:\.generated\.[a-z0-9]+|\.g\.cs|\.min\.(?:js|css)|\.pb\.go|_pb2\.py|\.pyc)$')
LFS_POINTER = re.compile(
    rb'version https://(?:git-lfs|hawser)\.github\.com/spec/v1\r?\n'
    rb'(?:ext-[0-9]+-[A-Za-z0-9_.-]+ [^\r\n]+\r?\n)*'
    rb'oid sha256:([0-9a-f]{64})\r?\nsize ([0-9]{1,19})(?:\r?\n)?')


def generated_path(path):
    parts = path.casefold().split('/')
    return bool(GENERATED_DIRS.intersection(parts[:-1]) or GENERATED_SUFFIX.search(parts[-1]))


def inspect_blob(entry, data):
    """Classify only local Git bytes. Never evaluate .gitattributes, filters or LFS URLs."""
    pointer = LFS_POINTER.fullmatch(data) if len(data) <= 1024 and entry['kind'] != 'symlink' else None
    if pointer:
        entry.update(kind='lfs_pointer', lfs_sha256=pointer[1].decode(), lfs_bytes=int(pointer[2]), downloaded=False)
        return
    entry['binary'] = b'\0' in data
    if not entry['binary']:
        try:
            data.decode('utf-8')
        except UnicodeDecodeError:
            entry.update(binary=None, inspection='non_utf8')


def enabled():
    return os.environ.get('GATEWAY_READ_ONLY_COMPARE') == '1'


def path_name(value):
    if (not isinstance(value, str) or not value or len(value.encode()) > 4096 or '\x00' in value
            or '\\' in value or ':' in value or any(part.casefold() in {'', '.', '..', '.git'} for part in value.split('/'))):
        raise ValueError('Unsupported repository path')
    return value


class Fields:
    """Frame NUL-separated fields across arbitrary stdout chunk boundaries."""
    def __init__(self, consume, delimiter=b'\0'):
        self.consume = consume
        self.delimiter = delimiter
        self.tail = b''

    def write(self, block):
        chunks = (self.tail + block).split(self.delimiter)
        self.tail = chunks.pop()
        if len(self.tail) > 4096:
            raise ValueError('Oversize inventory field')
        for chunk in chunks:
            if not chunk or len(chunk) > 4096:
                raise ValueError('Malformed inventory field')
            self.consume(chunk.decode('utf-8'))

    def finish(self):
        if self.tail:
            raise ValueError('Truncated inventory')


class Index:
    """Check the independent name/status and raw-mode streams, including their order."""
    def __init__(self, db, scope):
        self.db = db
        self.scope = scope
        db.executescript('''
            PRAGMA cache_size=-2048;
            PRAGMA temp_store=FILE;
            CREATE TABLE paths(seq INTEGER PRIMARY KEY, status TEXT, name TEXT UNIQUE, previous TEXT,
                               generated INTEGER, selected INTEGER UNIQUE, old_mode TEXT, new_mode TEXT,
                               old_sha TEXT, new_sha TEXT);
            CREATE INDEX pairs ON paths(old_sha,new_sha);
            CREATE TABLE blobs(sha TEXT PRIMARY KEY, size INTEGER);
        ''')
        self.total = self.selected = self.checked = self.generated = 0

    def stream(self, git, args, raw):
        status = None
        fields = []
        modes = None

        def accept(field):
            nonlocal status, fields, modes
            if status is None:
                if raw:
                    record = RAW.fullmatch(field)
                    if not record:
                        raise ValueError('Invalid raw diff metadata')
                    *modes, status = record.groups()
                else:
                    status = field
                if not STATUS.fullmatch(status):
                    raise ValueError('Unknown diff status')
                return
            fields.append(path_name(field))
            if len(fields) < (2 if status[0] in 'RC' else 1):
                return
            name = fields[-1]
            previous = fields[0] if len(fields) == 2 else None
            if not raw:
                self.total += 1
                if self.total > MAX_FILES:
                    raise ValueError('Inventory file limit exceeded')
                generated = any(map(generated_path, fields))
                self.generated += int(generated)
                include = self.scope == 'all' or generated == (self.scope == 'generated')
                self.selected += int(include)
                self.db.execute('INSERT INTO paths VALUES(?,?,?,?,?,?,NULL,NULL,NULL,NULL)',
                                (self.total, status, name, previous, generated, self.selected if include else None))
            else:
                self.checked += 1
                old_mode, new_mode, old_sha, new_sha = modes
                for mode, sha in ((old_mode, old_sha), (new_mode, new_sha)):
                    if mode not in MODES or (mode == '000000') != (sha == '0' * 40):
                        raise ValueError('Unsupported entry mode or identity')
                    if mode not in {'000000', '160000'}:
                        self.db.execute('INSERT OR IGNORE INTO blobs(sha) VALUES(?)', (sha,))
                updated = self.db.execute('''UPDATE paths SET old_mode=?,new_mode=?,old_sha=?,new_sha=?
                    WHERE seq=? AND status=? AND name=? AND previous IS ?''',
                                          (*modes, self.checked, status, name, previous))
                if updated.rowcount != 1:
                    raise ValueError('Conflicting Git inventories')
            status, fields = None, []

        sink = Fields(accept)
        receipt = git(args, destination=sink, maximum=MAX_BYTES)
        sink.finish()
        if status is not None or raw and self.checked != self.total:
            raise ValueError('Truncated Git record sequence')
        return receipt['output_sha256']

    def verify_blobs(self, git):
        # Check every changed object, even when the requested page is smaller.
        # Gitlinks refer to another repository and must never trigger a fetch.
        with tempfile.TemporaryFile() as inputs:
            for sha, in self.db.execute('SELECT sha FROM blobs'):
                inputs.write(sha.encode('ascii') + b'\n')
            inputs.seek(0)

            def observe(line):
                sha, kind, size = line.split(' ')
                if (kind != 'blob' or not size.isdecimal() or self.db.execute(
                        'UPDATE blobs SET size=? WHERE sha=? AND size IS NULL', (int(size), sha)).rowcount != 1):
                    raise ValueError('Missing or unexpected Git blob')

            sink = Fields(observe, b'\n')
            git(['cat-file', '--batch-check'], stdin=inputs, destination=sink, maximum=MAX_BYTES)
            sink.finish()
        if self.db.execute('SELECT 1 FROM blobs WHERE size IS NULL LIMIT 1').fetchone():
            raise ValueError('Incomplete object verification')

    def directories(self):
        """Roll up the selected inventory, never just this response page.

        Count each rename/copy once at its destination. The empty directory is
        the repository root. SQLite can spill grouping and sorting to disk.
        """
        if self.checked != self.total:
            raise ValueError('Directory counts require both inventories')
        self.db.create_function('parent_dir', 1, lambda path: path.rpartition('/')[0])
        rows = self.db.execute("""
            SELECT parent_dir(name) AS parent, count(*) AS n,
                   sum(status='A'), sum(status='M'), sum(status='D'),
                   sum(substr(status,1,1)='R'), sum(substr(status,1,1)='C'), sum(status='T')
            FROM paths WHERE selected IS NOT NULL GROUP BY parent ORDER BY n DESC, parent
        """)
        top, total, directories, omitted, budget = [], 0, 0, 0, 8192
        for parent, count, added, modified, deleted, renamed, copied, changed_type in rows:
            total += count
            directories += 1
            if count != added + modified + deleted + renamed + copied + changed_type:
                raise ValueError('Unclassified inventory status')
            row = dict(directory=parent, files=count, added=added, modified=modified,
                       deleted=deleted, renamed=renamed, copied=copied, type_changed=changed_type)
            size = len(json.dumps(row))
            if len(top) >= 24 or size > budget:
                omitted += count
                continue
            budget -= size
            top.append(row)
        if total != self.selected:
            raise ValueError('Directory inventory mismatch')
        return dict(group_by='destination_parent', directories=directories, entries=top,
                    omitted_directories=directories - len(top), omitted_files=omitted)

    def page(self, git, offset, limit):
        if offset > self.selected:
            raise ValueError('Invalid offset')
        rows, candidates, used, probe = [], {}, 0, 0
        for status, name, previous, generated, old_mode, new_mode, old_sha, new_sha in self.db.execute(
                '''SELECT status,name,previous,generated,old_mode,new_mode,old_sha,new_sha FROM paths
                   WHERE selected>? ORDER BY selected LIMIT ?''', (offset, limit)):
            row = dict(filename=name, status=status[0], generated=bool(generated))
            if previous:
                row.update(previous_filename=previous, similarity=int(status[1:]))
            for key, mode, sha in (('before', old_mode, old_sha), ('after', new_mode, new_sha)):
                if mode == '000000':
                    continue
                entry = row[key] = dict(mode=mode, sha=sha, kind=MODES[mode])
                if mode != '160000':
                    entry['bytes'] = self.db.execute('SELECT size FROM blobs WHERE sha=?', (sha,)).fetchone()[0]
                    if entry['bytes'] > MAX_DETAIL:
                        entry.update(binary=None, inspection='size_limit')
            # Cap bytes read across distinct blobs before starting a batch. Stop at
            # a row boundary so the next offset never skips an uninspected file.
            entries = [row[key] for key in ('before', 'after') if key in row
                       and row[key].get('bytes', MAX_DETAIL + 1) <= MAX_DETAIL]
            extra = sum({entry['sha']: entry['bytes'] + 64 for entry in entries
                         if entry['sha'] not in candidates}.values())
            size = len(json.dumps(row)) + 512  # Reserve space for both pointer records.
            if rows and (used + size > MAX_PAGE_BYTES or probe + extra > MAX_PAGE_PROBE):
                break
            used += size
            probe += extra
            for entry in entries:
                candidates.setdefault(entry['sha'], []).append(entry)
            rows.append(row)
        if candidates:
            with tempfile.TemporaryFile() as inputs:
                inputs.write(''.join(sha + '\n' for sha in candidates).encode('ascii'))
                inputs.seek(0)
                data = io.BytesIO()
                git(['cat-file', '--batch'], stdin=inputs, destination=data, maximum=probe)
            data.seek(0)
            for sha, entries in candidates.items():
                size = entries[0]['bytes']
                if data.readline() != f'{sha} blob {size}\n'.encode():
                    raise ValueError('Incomplete blob inspection')
                content = data.read(size)
                if len(content) != size or data.read(1) != b'\n':
                    raise ValueError('Incomplete blob')
                for entry in entries:
                    inspect_blob(entry, content)
            if data.read(1):
                raise ValueError('Unexpected blob inspection result')
        return rows


def file_detail(git, flags, left, head, row, scope, detail):
    paths = [row['filename']]
    status = row['status']
    if 'previous_filename' in row:
        paths.append(row['previous_filename'])
        status += f"{row['similarity']:03d}"
    info = dict(detail=detail, detail_paths=paths)

    def omitted(reason):
        return dict(info, detail_omitted=reason, detail_complete=False)

    entries = [row[key] for key in ('before', 'after') if key in row]
    for entry in entries:
        if entry.get('inspection') == 'size_limit':
            return omitted('size_limit')
        if detail == 'patch':
            if entry['kind'] in {'lfs_pointer', 'submodule'}:
                return omitted(entry['kind'])
            if entry.get('binary') is not False:
                return omitted(entry.get('inspection', 'binary'))
    if detail == 'patch' and row['generated'] and scope != 'generated':
        return omitted('generated_requires_explicit_scope')

    # A copy source can also be modified, and a file can be replaced by a
    # directory. Reject a pathspec that would expand to any other inventory row.
    selectors = [left, head, '--', *paths]
    expected = ('\0'.join([status, *reversed(paths)]) + '\0').encode()
    receipt = git(['diff', *flags, '--name-status', '-z', *selectors], maximum=MAX_BYTES)
    if receipt['output_sha256'] != hashlib.sha256(expected).hexdigest():
        return omitted('ambiguous_paths')
    body = io.BytesIO()
    git(['diff', *flags, '--submodule=short', '--' + detail, *selectors],
        destination=body, maximum=MAX_DETAIL * 5)
    data = body.getvalue()
    if len(data) > MAX_DETAIL:
        return omitted('detail_limit')
    return dict(info, detail_complete=True, content=data.decode('utf-8'),
                detail_sha256=hashlib.sha256(data).hexdigest())


def compare(mirror, repository, origins, base, head, trees, cancel, deadline, *, mode='merge_base',
            prefix='', scope='all', offset=0, limit=100, detail='inventory', expected_manifest=None):
    """Inspect a validated pair. Keep private paths in a temporary per-read disk index."""
    if (not all(isinstance(value, str) and SHA.fullmatch(value) for value in (base, head))
            or mode not in {'merge_base', 'direct'} or scope not in {'all', 'generated', 'exclude_generated'}
            or detail not in {'inventory', 'stat', 'patch', 'tree'} or type(offset) is not int or offset < 0
            or type(limit) is not int or not 1 <= limit <= 100 or offset and not expected_manifest):
        raise ValueError('Invalid comparison selectors or continuation')
    if detail == 'tree' and scope != 'all':
        raise ValueError('Tree inspection requires an unfiltered generated scope')
    if prefix:
        path_name(prefix)
    git_exe = executable('git')
    command = git_prefix(git_exe) + ['-c', 'protocol.https.allow=never', '-c', 'gc.auto=0',
                                    '-c', 'diff.ignoreSubmodules=none', '--no-replace-objects',
                                    '--git-dir=' + str(mirror), '--literal-pathspecs']

    def git(args, **kwargs):
        status = run_bounded(command + args, mirror.parent, min(60, max(.01, deadline - time.time())),
                             isolate_git_config=True, **kwargs)
        if status['exit_code']:
            raise ValueError('Required mirror data unavailable')
        return status

    def single(args):
        return git(args, maximum=4096)['output_tail'].strip()

    with cancellation_scope(cancel, deadline), preparation_lock(mirror, cancel):
        check_cancellation()
        if any((mirror / path).exists() for path in ('objects/info/alternates', 'objects/info/http-alternates',
                                                       'info/grafts', 'commondir')):
            raise ValueError('Mirror requires an external object store or rewritten ancestry')
        check_mirror(git_exe, repository, mirror, cancel=cancel, origins=origins, offline=True)
        if single(['rev-parse', '--is-shallow-repository']) != 'false':
            raise ValueError('Incomplete mirror history')
        for sha in (base, head):
            tree = trees.get(sha)
            if (not isinstance(tree, str) or not SHA.fullmatch(tree)
                    or single(['rev-parse', '--verify', sha + '^{commit}']) != sha
                    or single(['rev-parse', '--verify', sha + '^{tree}']) != tree):
                raise PermissionError('Mirror does not match the authorized GitHub objects')
        left = single(['merge-base', '--all', base, head]) if mode == 'merge_base' else base
        if not SHA.fullmatch(left):
            raise ValueError('A unique merge base is required')
        left_tree = single(['rev-parse', '--verify', left + '^{tree}'])
        if not SHA.fullmatch(left_tree):
            raise ValueError('Invalid comparison tree')
        # Native tree comparison prunes matching subtree OIDs. Literal pathspecs
        # restrict traversal at source, before collecting or retaining names.
        flags = ['--no-ext-diff', '--no-textconv', '--ignore-submodules=none', '--find-renames',
                 '--find-copies', '--find-copies-harder', '-l1000', '--no-color']
        selectors = [left, head, '--'] + ([prefix] if prefix else [])
        with tempfile.TemporaryDirectory(prefix='gateway-compare-') as directory, closing(
                sqlite3.connect(Path(directory) / 'index.sqlite3')) as db:
            index = Index(db, scope)
            names = raw = hashlib.sha256(b'').hexdigest()
            if left_tree != trees[head]:
                names = index.stream(git, ['diff', *flags, '--name-status', '-z', *selectors], False)
                raw = index.stream(git, ['diff', *flags, '--raw', '--no-abbrev', '-z', *selectors], True)
                index.verify_blobs(git)
            manifest = dict(schema='gateway.local-comparison.v1', repository=repository, github_host=origins.host,
                            base_sha=base, head_sha=head, base_tree_sha=trees[base], head_tree_sha=trees[head],
                            mode=mode, compared_from_sha=left, merge_base_sha=left if mode == 'merge_base' else None,
                            compared_from_tree_sha=left_tree, prefix=prefix, scope=scope, generated_rule='directory-suffix-v2',
                            scope_record=dict(generated_count=index.generated, excluded_count=index.total - index.selected,
                                              generated_excluded=index.generated if scope == 'exclude_generated' else 0,
                                              generated_patch_scope='generated', detail_byte_limit=MAX_DETAIL),
                            directory_summary=index.directories(),
                            name_status_sha256=names, raw_sha256=raw, files_total=index.selected,
                            observed_before_scope=index.total, inventory_complete=True,
                            full_pr_scope=not prefix and scope == 'all' and mode == 'merge_base',
                            remote_mutation=False, fetched=False, source_transport='LOCAL_GIT_MIRROR')
            checksum = digest(manifest)
            if expected_manifest is not None and expected_manifest != checksum:
                raise ValueError('Comparison identity changed')
            rows = index.page(git, offset, limit)
            end = offset + len(rows)
            result = dict(manifest, manifest_sha256=checksum, files=rows, offset=offset,
                          files_complete=offset == 0 and end == index.selected,
                          next_offset=end if end < index.selected else None, page_sha256=digest([checksum, offset, rows]))
            if detail == 'tree':
                # Nonrecursive, bounded inspection. No recursive tree downloads.
                items = []
                def add_tree(field):
                    header, name = field.split('\t', 1)
                    mode, kind, oid = header.split(' ')
                    if not SHA.fullmatch(oid) or kind not in {'tree', 'blob', 'commit'}:
                        raise ValueError('Malformed directory entry')
                    if len(items) >= 200:
                        raise ValueError('Directory exceeds the bounded tree view')
                    items.append(dict(path=path_name(name), mode=mode, kind=kind, sha=oid))
                sink = Fields(add_tree)
                git(['ls-tree', '-z', '--full-tree', head, '--'] + ([prefix + '/'] if prefix else []),
                    destination=sink, maximum=128 * 1024)
                sink.finish()
                result.update(tree=items, recursive=False, tree_complete=True)
            elif detail in {'stat', 'patch'}:
                if not rows:
                    raise ValueError('Select an inventory row for file detail')
                result.update(file_detail(git, flags, left, head, rows[0], scope, detail))
            check_cancellation()
            reconcile_count(result, None)
            return result


def reconcile_count(result, job):
    """A direct comparison, a filtered view or a stale PR has a different denominator."""
    data = job['data'] if job else {}
    retained = data.get('readiness') or {}
    coverage = retained.get('changed_file_coverage') or {}
    count = coverage.get('expected')
    compatible = (result['full_pr_scope'] and type(retained.get('pr')) is int
                  and retained['pr'] == data.get('pr')
                  and coverage.get('remote_revision_revalidated') is True
                  and type(count) is int and 0 <= count <= MAX_FILES
                  and all(retained.get(k) == coverage.get(k) == result[k] for k in ('head_sha', 'base_sha')))
    result.update(count_comparable=compatible, retained_pr_count=count if compatible else None,
                  retained_count_matches=(count == result['files_total']) if compatible else None,
                  live_pr_verified=False)


def page(service, principal, job_id, base, head, **selection):
    if not enabled():
        raise ProviderAccessError('READ_ONLY_COMPARE_UNSUPPORTED', 501)
    if not all(isinstance(value, str) and SHA.fullmatch(value) for value in (base, head)):
        raise ValueError('Full base and head SHAs required')
    if not SLOTS.acquire(blocking=False):
        raise ProviderAccessError('READ_ONLY_COMPARE_BUSY', 429)
    try:
        def authorize():
            row = service.store.get(job_id, principal)
            if (not row or row.get('principal') != principal or not service.authorized(row)
                    or row['data'].get('base_sha') != base or row['data'].get('head_sha') != head
                    or type(row['data'].get('actor_id')) is not int or row['data']['actor_id'] <= 0):
                raise PermissionError('Comparison scope unavailable')
            request = row['request']
            repository = repository_name(request['repository'])
            scope_paths = request.get('review_scope_paths') or []
            prefix = selection.get('prefix', '')
            if scope_paths and not any(prefix == path.rstrip('/') or prefix.startswith(path.rstrip('/') + '/')
                                       for path in scope_paths):
                raise PermissionError('Comparison is outside the approved review scope')
            policy, mirror, _, _, _ = load_policy(repository)
            require_policy_origin(policy, row['request'])
            fingerprint = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
            admitted = row['data'].get('admission', {}).get('policy_sha256')
            if admitted and admitted != fingerprint:
                raise PermissionError('Validation policy changed')
            return (repository, mirror, fingerprint, row['data']['actor_id'], row['request'].get('github_host'),
                    row['request'].get('execution_binding_id'), tuple(scope_paths))

        binding = authorize()
        repository, mirror, _, actor, host, _, _ = binding
        deadline = time.time() + 90
        backend = service.backend
        job = dict(service.evidence_access(principal, job_id), deadline=deadline, _evidence_inspection=True)
        if (job.get('principal') != principal or job['data'].get('actor_id') != actor
                or job['data'].get('head_sha') != head or job['data'].get('base_sha') != base
                or repository_name(job['request']['repository']) != repository or job['request'].get('github_host') != host):
            raise PermissionError('Inspection identity changed')

        def credential():
            return hashlib.sha256(backend.job_token(job, read_only=True).encode()).hexdigest()
        token_identity = credential()
        trees = backend.require_local_source_access(job, [base, head], actor, token_identity)
        if binding != authorize() or credential() != token_identity:
            raise PermissionError('Comparison authorization changed')
        cancel = backend.cancellation(job)
        result = compare(mirror, repository, GitHubOrigins.from_endpoint(host), base, head, trees, cancel, deadline, **selection)
        def still_permitted():
            return enabled() and not cancel.is_set() and binding == authorize() and credential() == token_identity

        if not still_permitted():
            raise PermissionError('Comparison authorization expired')
        confirmed = backend.require_local_source_access(job, [base, head], actor, token_identity)
        if confirmed != trees or not still_permitted():
            raise PermissionError('Comparison authorization expired')
        reconcile_count(result, job)
        return result
    except requests.HTTPError as error:
        if error.response is not None and error.response.status_code in {401, 403, 404}:
            raise ProviderAccessError('COMPARISON_ACCESS_DENIED', 403) from None
        raise
    except PermissionError:
        raise ProviderAccessError('COMPARISON_ACCESS_DENIED', 403) from None
    except (ValueError, KeyError, TypeError, OverflowError):
        raise ProviderAccessError('COMPARISON_UNVERIFIED', 409) from None
    except (OSError, sqlite3.Error):
        raise ProviderAccessError('COMPARISON_UNAVAILABLE', 503) from None
    finally:
        SLOTS.release()
