"""Repository-authorized graph operations using the existing GitHub connection."""
import base64
import concurrent.futures
import collections
import hashlib
import json
import os
import re
import subprocess
import threading
import time
import requests
from pathlib import Path
from urllib.parse import quote
from contextlib import nullcontext

from . import EXTRACTOR_VERSION, SCHEMA_VERSION, jvm_origin, unreachable
from .engine import Graph, GraphStore, bounded, encoded, scope, import_matches, snapshot_metadata, snapshot_fingerprint, index_cursor
from .extract import extract, identity, permitted, MAX_SOURCE_BYTES, metadata_fragment
from .paging import graph_page
from .index_errors import IndexFailure
from .index_priority import batch_paths
from .jvm_impact import CompilerEvidence
from v14.engineering_backend import blob_sha
from v14.github_api_governor import GitHubApiGovernor
from v14.github_origins import GitHubOrigins, PUBLIC_GITHUB
from v14.memory import local_model_destination

ACTIONS = frozenset({'index', 'status', 'query', 'node', 'callers', 'callees', 'path', 'impact', 'architecture',
                     'diff', 'diagnose', 'contracts', 'prs', 'note', 'notes', 'requirements', 'wiki', 'metrics',
                     'federated', 'provider', 'sync', 'unreachable', 'pull_inventory', 'hierarchy', 'runtime_origin', 'build_origin', 'static_reachability'})
PUBLIC_ACTIONS = ACTIONS - {'note', 'federated', 'provider', 'runtime_origin', 'build_origin', 'static_reachability'}


def validate(request):
    if not isinstance(request, dict) or request.get('action') not in ACTIONS:
        raise ValueError('Unknown graph operation')
    if len(encoded(request).encode()) > 64000:
        raise ValueError('Graph request exceeds its bound')
    if 'github_host' in request:
        GitHubOrigins.from_endpoint(request['github_host'])
    repository = request.get('repository', '')
    if not re.fullmatch(r'[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}', repository) or {'.', '..'} & set(repository.split('/')):
        raise ValueError('Select an explicit repository')
    if not isinstance(request.get('branch'), str) or not 1 <= len(request['branch']) <= 200 or any(ord(c) < 32 for c in request['branch']):
        raise ValueError('Select an explicit branch')
    if not re.fullmatch('[a-f0-9]{40}', request.get('commit_sha', '')):
        raise ValueError('An observed full commit SHA is required')
    for name, default, low, high in [('limit', 30, 1, 500 if request.get('action') == 'pull_inventory' else 100),
                                     ('depth', 2, 0, 6), ('budget_bytes', 16000, 2048, 64000)]:
        value = request.get(name, default)
        if type(value) is not int or not low <= value <= high:
            raise ValueError('Invalid graph result bound')
    for name in ('query', 'symbol', 'source', 'target', 'producer', 'consumer', 'base_sha'):
        if name in request and (not isinstance(request[name], str) or len(request[name]) > 2000):
            raise ValueError('Invalid graph selector')
    for name in ('index_cursor', 'result_cursor'):
        if name in request and (not isinstance(request[name], str) or len(request[name]) > 512):
            raise ValueError('Invalid graph cursor')
    if request['action'] == 'pull_inventory':
        if (type(request.get('pull_number')) is not int or not 1 <= request['pull_number'] <= 2 ** 31 - 1 or
                not re.fullmatch('[a-f0-9]{40}', request.get('base_sha', '')) or
                not isinstance(request.get('base_branch'), str) or not 1 <= len(request['base_branch']) <= 200 or
                any(ord(c) < 32 for c in request['base_branch'])):
            raise ValueError('Select an exact pull request base and head')
        offset = request.get('result_offset', 0)
        if type(offset) is not int or not 0 <= offset <= 100000:
            raise ValueError('Invalid pull inventory offset')
    for key, action in [('sync_index_request_id', 'index'), ('confirm_sync_index_request_id', 'status')]:
        if key in request and (request['action'] != action or not isinstance(request[key], str)
                               or not re.fullmatch(r'[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}', request[key])):
            raise ValueError('Invalid synchronous index request identity')
    for name in ('retry_failed', 'background', 'auto_refresh', 'rebuild_corrupt'):
        if name in request and type(request[name]) is not bool:
            raise ValueError('Invalid graph option')
    if 'rebuild_corrupt' in request and request['action'] != 'index':
        raise ValueError('Derived graph rebuild requires an explicit index request')
    if request.get('rebuild_corrupt') and any(request.get(key) for key in ('index_cursor', 'background', 'job_action', 'retry_failed')):
        raise ValueError('Start a synchronous corrupt-index rebuild without an old cursor or job control')
    receipt_fields = {'request_receipt_after', 'request_receipt_limit'} & set(request)
    if receipt_fields:
        if request['action'] != 'status' or 'request_receipt_limit' not in request:
            raise ValueError('Physical request receipts are available only through graph status')
        after, limit = request.get('request_receipt_after', 0), request['request_receipt_limit']
        if type(after) is not int or not 0 <= after < 2 ** 63 or type(limit) is not int or not 1 <= limit <= 100:
            raise ValueError('Invalid physical request receipt page')
    sync_receipt_fields = {'sync_request_receipt_after', 'sync_request_receipt_limit'} & set(request)
    if sync_receipt_fields:
        if (request['action'] != 'status' or 'sync_request_receipt_limit' not in request
                or 'confirm_sync_index_request_id' not in request):
            raise ValueError('Synchronous request receipts require exact status confirmation')
        after, limit = request.get('sync_request_receipt_after', 0), request['sync_request_receipt_limit']
        if type(after) is not int or not 0 <= after < 2 ** 63 or type(limit) is not int or not 1 <= limit <= 100:
            raise ValueError('Invalid synchronous request receipt page')
    if 'paths' in request and (not isinstance(request['paths'], list) or len(request['paths']) > 100 or any(not isinstance(p, str) or len(p) > 400 for p in request['paths'])):
        raise ValueError('Invalid impact paths')
    if request['action'] in {'runtime_origin', 'build_origin', 'static_reachability'}:
        jvm_origin.validate(request)
    if request['action'] == 'unreachable':
        paths = request.get('paths', [])
        if len(paths) != 1 or not paths[0].lower().endswith('.py') or not permitted(paths[0]):
            raise ValueError('Select one indexed Python source path')
    return request


def reusable_fragment(previous, current, fragment):
    if (previous['sha'] != current['sha'] or fragment.get('version') != EXTRACTOR_VERSION
            or fragment.get('retryable') or fragment['status'] == 'failed'):
        return False
    if fragment['status'] != 'unsupported':
        return True
    # The file-size cutoff is deterministic for an immutable blob. Reuse
    # only that metadata, retaining its unsupported status and zero bytes.
    # Missing parsers, failed decoding and unknown sizes need a fresh check.
    size = current.get('size')
    return (fragment.get('parser') == 'file.metadata' and fragment.get('retryable') is False
            and fragment.get('source_bytes') == 0 and type(size) is int and size > MAX_SOURCE_BYTES
            and previous.get('size') == size == fragment.get('declared_bytes'))


class GraphService:
    def __init__(self, store, backend, evidence=None, *, public=False):
        self.store, self.backend, self.evidence = GraphStore(store), backend, evidence
        self.public = public
        self.lock = threading.RLock()
        self.admission = threading.BoundedSemaphore(2)
        self.graph_cache = collections.OrderedDict()
        self.compiler_evidence = CompilerEvidence(backend)
        self.public_service = None
        self.cancelled = lambda job: False
        self.authorized = lambda principal: True
        self._index_jobs = None
        self._maintenance = None
        self._cancellation = threading.local()
        self._sync_receipts = None

    @property
    def sync_receipts(self):
        if self._sync_receipts is None:
            from .sync_receipts import SynchronousGraphReceipts
            self._sync_receipts = SynchronousGraphReceipts(self.store.store)
        return self._sync_receipts

    @property
    def index_jobs(self):
        if self._index_jobs is None:
            with self.lock:
                if self._index_jobs is None:
                    from .index_jobs import GraphIndexJobs
                    self._index_jobs = GraphIndexJobs(self)
        return self._index_jobs

    def start_jobs(self):
        self.maintenance
        self.index_jobs.start()

    @property
    def maintenance(self):
        if self._maintenance is None:
            with self.lock:
                if self._maintenance is None:
                    from .maintenance import GraphMaintenance
                    self._maintenance = GraphMaintenance(self)
        return self._maintenance

    def resolved(self, namespace, snapshot):
        key = (namespace, snapshot['sha'], snapshot_fingerprint(snapshot))
        with self.lock:
            graph = self.graph_cache.get(key)
            hit = graph is not None
            if graph is None:
                graph = Graph(snapshot)
                self.graph_cache[key] = graph
                while len(self.graph_cache) > 2:
                    self.graph_cache.popitem(last=False)
            else:
                self.graph_cache.move_to_end(key)
        return graph, hit

    def reuse_fragments(self, namespace, snapshot):
        # A repaired revision must finish from authenticated source reads. Its
        # old namespace can still contain other damaged historical revisions.
        if snapshot.get('derived_rebuild'):
            return snapshot
        missing = set(snapshot['manifest']).difference(snapshot['fragments'])
        if not missing:
            return snapshot
        reused = 0
        for sha in self.store.prior_revisions(namespace, snapshot['sha']):
            prior = self.store.load(namespace, sha)
            if not prior:
                continue
            for path in missing.intersection(prior['fragments']):
                fragment = prior['fragments'][path]
                if reusable_fragment(prior['manifest'][path], snapshot['manifest'][path], fragment):
                    snapshot['fragments'][path] = fragment
                    reused += 1
                    missing.remove(path)
            if not missing:
                break
        if reused and 'index_metrics' in snapshot:
            snapshot['index_metrics']['cache_hits'] = snapshot['index_metrics'].get('cache_hits', 0) + reused
        return snapshot

    @property
    def origins(self):
        value = getattr(self.backend, 'origins', PUBLIC_GITHUB)
        return value if isinstance(value, GitHubOrigins) else PUBLIC_GITHUB

    def namespace(self, principal, actor, repository, branch):
        legacy = scope(principal, actor, repository, branch)
        return identity('graph-host-v1', self.origins.rest, legacy) if self.origins.enterprise else legacy

    def authorize(self, principal, request):
        self.origins.require_request(request)
        qualify = getattr(self.backend, "require_host", None)
        if self.origins.enterprise and callable(qualify):
            qualify(request)
        root = '/repos/' + request['repository']
        if self.public:
            actor = 'anonymous-public'
            head = self.backend.authorize(root, request['repository'], request['branch'], request['commit_sha'])
            return 'public:' + self.namespace(principal, actor, request['repository'], request['branch']), root, head, actor
        # Recheck both identity and repository access before reading any private cache.
        actor = self.backend.api('/user')['id']
        metadata = self.backend.api(root)
        if metadata.get('full_name', '').lower() != request['repository'].lower():
            raise PermissionError('Repository identity changed')
        if metadata.get('permissions', {}).get('pull') is False:
            raise PermissionError('Repository read access is required')
        commit = self.backend.api(root + '/commits/' + quote(request['commit_sha'], safe=''))
        if commit.get('sha') != request['commit_sha']:
            raise ValueError('Graph source revision changed')
        head = self.backend.api(root + '/git/ref/heads/' + quote(request['branch'], safe=''))['object']['sha']
        return self.namespace(principal, actor, request['repository'], request['branch']), root, head, actor

    def reauthorize_rebuild(self, principal, namespace, request, actor):
        if not self.authorized(principal):
            raise PermissionError('Repository map access was revoked')
        current_scope, _, _, current_actor = self.authorize(principal, request)
        if current_scope != namespace or current_actor != actor:
            raise PermissionError('GitHub account changed before derived index replacement')

    @staticmethod
    def tree_entry(snapshot, path, item):
        if (item.get('type') == 'blob' and item.get('mode') in {'100644', '100755'} and permitted(path)
                and re.fullmatch(r'[a-f0-9]{40}', str(item.get('sha', '')))):
            snapshot['manifest'][path] = {'sha': item['sha'], 'size': item.get('size', 0)}
        elif item.get('type') == 'blob':
            snapshot['excluded_files'] += 1

    def discover(self, snapshot, request, root):
        frontier = snapshot['tree_frontier']
        preferred = request.get('paths', [])
        for _ in range(8):
            if not frontier:
                break
            frontier.sort(key=lambda row: not any(path.startswith(row[0] + '/') for path in preferred))
            prefix, tree_sha, offset = frontier[0]
            tree = self.backend.api(root + '/git/trees/' + tree_sha)
            if not isinstance(tree, dict) or tree.get('sha') != tree_sha or tree.get('truncated') is not False or not isinstance(tree.get('tree'), list):
                if snapshot.get('derived_rebuild'):
                    raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
                raise ValueError('Pinned directory tree is incomplete; resume requires a complete directory listing')
            frontier.pop(0)
            entries = tree['tree']
            if snapshot.get('derived_rebuild'):
                from .recovery import source_entries
                source_entries(entries, recursive=False)
            limit = min(len(entries), offset + 1024)
            for item in entries[offset:limit]:
                name = item.get('path')
                if not isinstance(name, str) or name in {'', '.', '..'} or '/' in name or chr(92) in name:
                    raise ValueError('Invalid Git tree component')
                path = prefix + '/' + name if prefix else name
                if item.get('type') == 'tree' and item.get('mode') == '040000':
                    if not re.fullmatch(r'[a-f0-9]{40}', str(item.get('sha', ''))):
                        raise ValueError('Invalid child tree identity')
                    if name not in {'.git', 'node_modules', 'build', 'dist', '.gradle', '__pycache__'}:
                        frontier.append([path, item['sha'], 0])
                else:
                    self.tree_entry(snapshot, path, item)
            if limit < len(entries):
                frontier.append([prefix, tree_sha, limit])
                break

    def snapshot(self, namespace, request, root, *, retained=None, rebuild_guard=None):
        """Load the selected revision before adding cross-revision cache entries."""
        previous = self.store.load(namespace, request['commit_sha'], retained=retained, rebuild_guard=rebuild_guard)
        if previous and previous.get('manifest_extractor') == EXTRACTOR_VERSION:
            return previous
        tree = self.backend.api(root + '/git/trees/' + request['commit_sha'] + '?recursive=1')
        snapshot = {'schema_version': SCHEMA_VERSION, 'repository': request['repository'], 'branch': request['branch'],
                    'sha': request['commit_sha'], 'manifest': {}, 'manifest_extractor': EXTRACTOR_VERSION, 'fragments': {},
                    'excluded_files': 0, 'tree_frontier': [],
                    **({'github_host': self.origins.host} if self.origins.enterprise else {}),
                    'index_metrics': {'cache_hits': 0, 'parsed_files': 0, 'read_bytes': 0, 'index_ms': 0.0}}
        if tree.get('truncated') is False and isinstance(tree.get('tree'), list):
            for item in tree['tree']:
                self.tree_entry(snapshot, item['path'], item)
        elif tree.get('truncated') is True and re.fullmatch(r'[a-f0-9]{40}', str(tree.get('sha', ''))):
            snapshot['tree_frontier'].append(['', tree['sha'], 0])
        else:
            raise ValueError('Repository tree is incomplete; a pinned root tree is required')
        if previous:
            # Refresh the admitted manifest for newly supported build files,
            # without downloading compatible source fragments again.
            for path, fragment in previous['fragments'].items():
                if path in snapshot['manifest'] and reusable_fragment(
                        previous['manifest'][path], snapshot['manifest'][path], fragment):
                    snapshot['fragments'][path] = fragment
            snapshot['index_metrics']['cache_hits'] += len(snapshot['fragments'])
        return snapshot

    def rebuild_snapshot(self, namespace, request, root):
        from .engine import MAX_GRAPH_BYTES
        from .recovery import prepare, source_entries
        guard = prepare(self.store, namespace, request['commit_sha'], MAX_GRAPH_BYTES)
        # Resolve the commit's actual tree, then require that exact tree in the
        # response. No old manifest, fragment, archive cache or summary is input.
        commit = self.backend.api(root + '/git/commits/' + request['commit_sha'])
        tree_identity = commit.get('tree') if isinstance(commit, dict) else None
        tree_sha = tree_identity.get('sha') if isinstance(tree_identity, dict) else None
        if (not isinstance(commit, dict) or commit.get('sha') != request['commit_sha'] or
                not isinstance(tree_sha, str) or not re.fullmatch('[a-f0-9]{40}', tree_sha)):
            raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
        tree = self.backend.api(root + '/git/trees/' + tree_sha + '?recursive=1')
        if (not isinstance(tree, dict) or tree.get('sha') != tree_sha or
                type(tree.get('truncated')) is not bool or not isinstance(tree.get('tree'), list)):
            raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
        snapshot = {'schema_version': SCHEMA_VERSION, 'repository': request['repository'], 'branch': request['branch'],
                    'sha': request['commit_sha'], 'manifest': {}, 'manifest_extractor': EXTRACTOR_VERSION, 'fragments': {},
                    'excluded_files': 0, 'tree_frontier': [],
                    **({'github_host': self.origins.host} if self.origins.enterprise else {}),
                    'index_metrics': {'cache_hits': 0, 'parsed_files': 0, 'read_bytes': 0, 'index_ms': 0.0},
                    'derived_rebuild': {'schema_version': 1, 'generation': guard['generation'], 'tree_sha': tree_sha,
                                        'scope': 'DERIVED_GRAPH_FROM_VERIFIED_GIT_SOURCE', 'prior_fragments_reused': False,
                                        'engineering_state_modified': False, 'authorizes_execution': False}}
        if tree['truncated']:
            snapshot['tree_frontier'] = [['', tree_sha, 0]]
        else:
            for item in source_entries(tree['tree'], recursive=True):
                self.tree_entry(snapshot, item['path'], item)
        return snapshot, guard

    def source_blob(self, request, root, path, entry, *, fresh=False):
        if self.public and not fresh:
            raw = self.backend.source(request['repository'], request['commit_sha'], path, entry['sha'])
        else:
            blob = self.backend.api(root + '/git/blobs/' + entry['sha'])
            if (not isinstance(blob, dict) or blob.get('encoding') != 'base64' or not isinstance(blob.get('content'), str)
                    or type(blob.get('size')) is not int or not 0 <= blob['size'] <= MAX_SOURCE_BYTES):
                raise ValueError('Invalid graph source blob')
            raw = base64.b64decode(blob['content'].replace('\n', ''), validate=True)
            if len(raw) != blob['size']:
                raise ValueError('Graph source blob size mismatch')
        if len(raw) > MAX_SOURCE_BYTES:
            raise ValueError('Graph source blob exceeds its bound')
        if blob_sha(raw) != entry['sha']:
            raise ValueError('Graph source blob digest mismatch')
        return raw

    def index(self, namespace, request, root, *, before_rebuild_save=None):
        # Index batches replace whole fragments. Only this path may reuse the
        # descriptors of authenticated, unchanged objects from the same read.
        retained = {}
        rebuild = request.get('rebuild_corrupt') is True
        if rebuild:
            snapshot, guard = self.rebuild_snapshot(namespace, request, root)
        else:
            guard = {}
            snapshot = self.snapshot(namespace, request, root, retained=retained, rebuild_guard=guard)
        snapshot.setdefault('index_metrics', {'cache_hits': len(snapshot['fragments']), 'parsed_files': 0, 'read_bytes': 0, 'index_ms': 0.0})
        # Admit the issued cursor against the persisted selected revision before
        # reuse adds matching blobs from another revision to this checkpoint.
        expected_cursor = index_cursor(namespace, snapshot)
        if request.get('index_cursor') and request['index_cursor'] != expected_cursor:
            raise IndexFailure('INDEX_CURSOR_CHANGED', cursor=request['index_cursor'])
        if snapshot.get('tree_frontier'):
            try:
                self.discover(snapshot, request, root)
            except (requests.RequestException, TimeoutError) as failure:
                # Keep only validated directory pages. The failed directory is
                # still first in the frontier. Never publish a partial repair.
                response = getattr(failure, 'response', None)
                transient = (isinstance(failure, (requests.Timeout, requests.ConnectionError, TimeoutError))
                             and not isinstance(failure, requests.exceptions.SSLError))
                if response is not None:
                    transient = (response.status_code in {500, 502, 503, 504} or
                                 GitHubApiGovernor.retry_delay(response.status_code, response.headers, time.time()) is not None)
                if transient and not snapshot.get('derived_rebuild') and not rebuild:
                    self.store.save(namespace, snapshot, retained=retained)
                raise
        # Directory pages can reveal unchanged blobs omitted by a truncated
        # recursive tree. Reuse them before choosing a source download batch.
        snapshot = self.reuse_fragments(namespace, snapshot)
        if request.get('retry_failed') is True and not request.get('index_cursor'):
            snapshot['fragments'] = {p: f for p, f in snapshot['fragments'].items() if f['status'] != 'failed' and not f.get('retryable')}
        started = time.perf_counter()
        deadline = time.monotonic() + 75
        batch_size = 24
        if self.public and not snapshot.get('derived_rebuild') and len(snapshot['manifest']) > len(snapshot['fragments']) and self.backend.prepare_sources(request['repository'], snapshot['sha']):
            batch_size = 1024
        batch = batch_paths(snapshot['manifest'], snapshot['fragments'], request.get('paths', []), batch_size)
        cancelled = getattr(self._cancellation, 'check', lambda: False)

        def read(path):
            if cancelled():
                raise InterruptedError('Graph preparation cancelled')
            entry = snapshot['manifest'][path]
            if entry.get('size', 0) > MAX_SOURCE_BYTES:
                return path, metadata_fragment(path, 'File exceeds the 2 MiB structural parsing limit; file identity retained', entry['size'])
            raw = self.source_blob(request, root, path, entry, fresh=bool(snapshot.get('derived_rebuild')))
            try:
                content = raw.decode('utf-8')
            except UnicodeDecodeError:
                return path, metadata_fragment(path, 'Source is not UTF-8; file identity retained', len(raw))
            fragment = extract(path, content)
            if self.public:
                # The manifest already supplies the file path for every node
                # and edge. Bound previews so large public maps fit the journal.
                for node in fragment['nodes']:
                    node.pop('path', None)
                    node['excerpt'] = node['excerpt'][:180]
                for edge in fragment['edges']:
                    edge.pop('path', None)
            return path, fragment

        def read_isolated_owned(path):
            if time.monotonic() >= deadline:
                return path, None
            try:
                return read(path)
            except (PermissionError, InterruptedError, requests.ConnectionError, requests.Timeout, TimeoutError):
                # Revocation and cancellation stop the operation, not just one file.
                raise
            except requests.HTTPError as error:
                if error.response is not None and (error.response.status_code in {401, 403, 500, 502, 503, 504} or
                        GitHubApiGovernor.retry_delay(error.response.status_code, error.response.headers, time.time()) is not None):
                    raise
                if rebuild:
                    raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID') from error
            except (requests.RequestException, ValueError, OSError) as error:
                if rebuild:
                    raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID') from error
            # Keep successful siblings and a bounded failure marker, never exception
            # bodies (which can contain source, credentials or signed URLs).
            fragment = metadata_fragment(path, 'Source read or integrity validation failed; retry_failed is required')
            fragment.update(status='failed', retryable=True)
            return path, fragment

        # physical_owner is deliberately thread-local so unrelated callers can
        # never inherit an owner. Capture the already admitted graph operation
        # once, then rebind that same observer inside each bounded source worker.
        observe = getattr(self.backend, 'physical_observer', None)
        bind = getattr(self.backend, 'physical_owner', None)
        source_observer = observe() if callable(observe) else None

        def read_isolated(path):
            context = bind(source_observer) if source_observer is not None and callable(bind) else nullcontext()
            with context:
                return read_isolated_owned(path)

        rate_wait = None
        rate_wait_until = 0
        interruption = None
        transport_error = None
        remaining = iter(batch)
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            active = set()
            while True:
                while (len(active) < 4 and interruption is None and rate_wait is None and transport_error is None
                       and time.monotonic() < deadline and not cancelled()):
                    path = next(remaining, None)
                    if path is None:
                        break
                    active.add(pool.submit(read_isolated, path))
                if not active:
                    break
                finished, active = concurrent.futures.wait(active, return_when=concurrent.futures.FIRST_COMPLETED)
                for future in finished:
                    try:
                        path, fragment = future.result()
                    except InterruptedError as error:
                        interruption = error
                        continue
                    except requests.HTTPError as error:
                        response = error.response
                        observed_at = time.time()
                        wait = GitHubApiGovernor.retry_delay(response.status_code, response.headers, observed_at) if response is not None else None
                        if wait is None:
                            if response is None or response.status_code not in {500, 502, 503, 504}:
                                raise
                            transport_error = error
                        elif observed_at + wait > rate_wait_until:
                            rate_wait, rate_wait_until = error, observed_at + wait
                        continue
                    except requests.exceptions.SSLError:
                        raise
                    except (requests.ConnectionError, requests.Timeout, TimeoutError) as error:
                        transport_error = error
                        continue
                    if fragment is not None:
                        snapshot['fragments'][path] = fragment
                        snapshot['index_metrics']['parsed_files'] += 1
                        snapshot['index_metrics']['read_bytes'] += fragment['source_bytes']
        snapshot['index_metrics']['index_ms'] += round((time.perf_counter() - started) * 1000, 2)
        if interruption is not None or cancelled():
            raise (interruption or InterruptedError('Graph preparation cancelled')) from rate_wait
        if rebuild:
            # A failed repair never replaces the last observed corrupt state or
            # publishes a subset of a failed batch. Ordinary continuation still
            # uses the normal durable partial-progress policy afterward.
            if rate_wait is not None or transport_error is not None:
                raise (rate_wait or transport_error)
            if len(snapshot['fragments']) != len(batch):
                raise IndexFailure('INDEX_REBUILD_INCOMPLETE')
        if snapshot.get('derived_rebuild'):
            if not callable(before_rebuild_save):
                raise PermissionError('Derived graph rebuild requires current source authorization')
            before_rebuild_save()
        if rate_wait is None and transport_error is None and request.get('sync_index_request_id'):
            # Commit the acknowledgement in the same scoped snapshot as the completed batch.
            receipt = request['sync_index_request_id']
            prior = [item for item in snapshot.get('sync_index_receipts', []) if item != receipt]
            snapshot['sync_index_receipts'] = (prior + [receipt])[-64:]
        if snapshot.get('derived_rebuild'):
            self.store.save(namespace, snapshot, retained=retained, rebuild_guard=guard)
            for key in list(self.graph_cache):
                if key[:2] == (namespace, snapshot['sha']):
                    del self.graph_cache[key]
        else:
            self.store.save(namespace, snapshot, retained=retained)
        if rate_wait is not None:
            # Successful siblings are durable; throttled files remain pending,
            # never failed parser entries that require a manual retry/reset.
            raise rate_wait
        if transport_error is not None:
            raise transport_error
        cursor = index_cursor(namespace, snapshot)
        return snapshot, {'has_more': bool(cursor), 'index_cursor': cursor,
                          'processed_files': len(snapshot['fragments']), 'expected_files': len(snapshot['manifest'])}

    def inspect_public_source(self, principal, request):
        from v14.repository_providers import inspect_directory, inspect_file, physical_owner
        if not self.public or not principal or principal == 'unowned' or not self.authorized(principal):
            raise PermissionError('Public repository reads are unavailable')
        if (not isinstance(request.get('public_request_id'), str)
                or not re.fullmatch(r'[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}',
                                    request['public_request_id'])):
            raise ValueError('Public repository reads require a caller-supplied request UUID')
        if not self.admission.acquire(blocking=False):
            raise TimeoutError('Graph analysis capacity is occupied')
        try:
            owner = self.sync_receipts.begin_public(principal, request)
            try:
                with physical_owner(owner):
                    result = (inspect_directory(request) if request['action'] == 'public_tree'
                              else inspect_file(request))
            finally:
                owner.end()
            if not self.authorized(principal):
                raise PermissionError('Public repository access was revoked')
            result['public_request_receipts'] = self.sync_receipts.page(owner.identity, 0, 100)
            return result
        finally:
            self.admission.release()

    def execute(self, principal, request, *, expected_scope=None):
        request = validate(request)
        self.origins.require_request(request)
        if self.public and request['action'] not in PUBLIC_ACTIONS:
            raise PermissionError('This operation requires a connected GitHub account')
        if not isinstance(principal, str) or not principal or principal == 'unowned':
            raise PermissionError('A scoped gateway principal is required')
        if not self.authorized(principal):
            raise PermissionError('Repository map access was revoked')
        if request['action'] == 'index' and (request.get('background') or request.get('job_action')):
            result = self.index_jobs.handle(principal, request)
            return dict(result, github_host=self.origins.host) if self.origins.enterprise else result
        if not self.admission.acquire(blocking=False):
            raise TimeoutError('Graph analysis capacity is occupied')
        try:
            sync_owner = None
            context = nullcontext()
            if request['action'] == 'index' and request.get('sync_index_request_id'):
                sync_owner = self.sync_receipts.begin(principal, request)
                bind = getattr(self.backend, 'physical_owner', None)
                context = bind(sync_owner) if callable(bind) else nullcontext()
            try:
                with context:
                    result = self._execute(principal, request, expected_scope=expected_scope)
                    return dict(result, github_host=self.origins.host) if self.origins.enterprise else result
            finally:
                if sync_owner is not None:
                    sync_owner.end()
        finally:
            self.admission.release()

    def _execute(self, principal, request, *, expected_scope=None):
        self.origins.require_request(request)
        started = time.perf_counter()
        action = request['action']
        if self.public and action == 'pull_inventory' and request.get('result_cursor'):
            namespace = 'public:' + scope(principal, 'anonymous-public', request['repository'], request['branch'])
            if expected_scope is not None and namespace != expected_scope:
                raise PermissionError('Repository graph scope changed during the operation')
            root = '/repos/' + request['repository']
            result = self.pull_inventory(namespace, request, root, None)
            if not result['has_more']:
                from v14.pull_file_inventory import public_inventory_revision
                _, _, head, _ = self.authorize(principal, request)
                public_inventory_revision(self.backend, request, root, result['coverage']['expected'])
                result.update(observed_branch_head=head, stale=head != request['commit_sha'], terminal_revalidated=True)
            if not self.authorized(principal):
                raise PermissionError('Public repository inventory access was revoked')
            self.store.measure(namespace, action, round((time.perf_counter() - started) * 1000, 2), len(encoded(result).encode()))
            return result
        namespace, root, head, actor = self.authorize(principal, request)
        if expected_scope is not None and namespace != expected_scope:
            raise PermissionError('Repository graph scope changed during the operation')
        if action == 'pull_inventory':
            result = self.pull_inventory(namespace, request, root, head)
            if not self.authorized(principal) or (not self.public and self.backend.api('/user')['id'] != actor):
                raise PermissionError('Repository access changed during pull inventory retrieval')
            self.store.measure(namespace, action, round((time.perf_counter() - started) * 1000, 2), len(encoded(result).encode()))
            return result
        if expected_scope is None and action in {'index', 'status', 'sync'} and not request.get('rebuild_corrupt'):
            self.maintenance.observe(principal, namespace, request, head)
        if action == 'sync':
            from .sync import synchronize
            result = synchronize(self.store, namespace, request, head)
            if not self.public and self.backend.api('/user')['id'] != actor:
                raise PermissionError('GitHub account changed during graph synchronization')
            if not self.authorized(principal):
                raise PermissionError('Repository map access was revoked')
            return dict(result, maintenance=self.maintenance.status(namespace))
        if action in {'status', 'metrics'}:
            saved = self.store.summary(namespace, request['commit_sha'])
            if saved is None:
                result = {'status': 'NOT_INDEXED', 'next_action': 'index', 'repository': request['repository'], 'commit_sha': request['commit_sha']}
                metadata = {'repository': request['repository'], 'branch': request['branch'], 'commit_sha': request['commit_sha'],
                            'processing_complete': False, 'coverage_complete': False, 'complete': False}
            else:
                metadata = saved['graph']
                result = {key: value for key, value in saved.items() if key not in {'graph', 'extractor_version', 'snapshot_fingerprint', 'sync_index_receipts'}}
                if metadata.get('manifest_refresh_required'):
                    result['next_action'] = 'index'
                target = request.get('confirm_sync_index_request_id')
                if action == 'status' and target and target in saved.get('sync_index_receipts', []):
                    result['confirmed_sync_request_id'] = target
                    if 'sync_request_receipt_limit' in request:
                        from .sync_receipts import owner_identity
                        receipt_request = dict(request, sync_index_request_id=target)
                        result['sync_request_receipts'] = self.sync_receipts.page(
                            owner_identity(principal, receipt_request),
                            request.get('sync_request_receipt_after', 0), request['sync_request_receipt_limit'])
            if action == 'metrics':
                result = {'measurements': self.store.metrics(namespace), 'accuracy': 'Not measured', 'token_savings': 'Not measured',
                          'actual_token_counts': 'Not available', 'measurement_scope': 'This principal, account, repository and branch'}
            elif self._index_jobs is not None:
                result['index_job'] = self.index_jobs.status_in_scope(
                    namespace, request['commit_sha'], receipt_after=request.get('request_receipt_after'),
                    receipt_limit=request.get('request_receipt_limit'))
            result = bounded(dict(result, graph=metadata, stale=head != request['commit_sha'], observed_branch_head=head, access_scope=namespace,
                                  maintenance=self.maintenance.status(namespace)), request.get('budget_bytes', 16000))
            if not self.authorized(principal) or (not self.public and self.backend.api('/user')['id'] != actor):
                raise PermissionError('Repository graph authorization changed during retrieval')
            self.store.measure(namespace, action, round((time.perf_counter() - started) * 1000, 2), len(encoded(result).encode()))
            return result
        if action == 'unreachable':
            path = request['paths'][0]
            entry = self.store.manifest_entry(namespace, request['commit_sha'], path)
            envelope = {'repository': request['repository'], 'branch': request['branch'], 'stale': head != request['commit_sha'],
                        'observed_branch_head': head, 'commit_sha': request['commit_sha'], 'path': path}
            if not entry:
                return dict(envelope, status='PATH_NOT_INDEXED', next_action='index')
            if (entry.get('size') or 0) > unreachable.MAX_ANALYSIS_BYTES:
                return dict(envelope, status='SOURCE_EXCEEDS_ANALYSIS_BOUND')
            raw = self.source_blob(request, root, path, entry)
            if len(raw) > unreachable.MAX_ANALYSIS_BYTES:
                return dict(envelope, status='SOURCE_EXCEEDS_ANALYSIS_BOUND')
            result = unreachable.inspect_source(request, namespace, path, entry['sha'], raw, envelope)
            if not self.authorized(principal) or (not self.public and self.backend.api('/user')['id'] != actor):
                raise PermissionError('Repository access changed during source inspection')
            self.store.measure(namespace, action, round((time.perf_counter() - started) * 1000, 2), len(encoded(result).encode()))
            return result
        if action == 'index':
            with self.lock:
                metadata = None
                if not request.get('rebuild_corrupt') and not request.get('retry_failed') and not request.get('index_cursor'):
                    metadata = self.store.completed_index(namespace, request['commit_sha'], request.get('sync_index_request_id'))
                if metadata is None:
                    snapshot, result = self.index(namespace, request, root,
                        before_rebuild_save=lambda: self.reauthorize_rebuild(principal, namespace, request, actor))
                    metadata = snapshot_metadata(snapshot)
                else:
                    result = {'has_more': False, 'index_cursor': None, 'processed_files': metadata['processed_files'],
                              'expected_files': metadata['expected_files']}
        else:
            snapshot = self.store.load(namespace, request['commit_sha'])
            if not snapshot:
                result = {'status': 'NOT_INDEXED', 'repository': request['repository'], 'commit_sha': request['commit_sha'],
                        'next_action': 'index', 'stale': head != request['commit_sha'],
                        'graph': {'repository': request['repository'], 'branch': request['branch'], 'commit_sha': request['commit_sha'],
                                  'processing_complete': False, 'coverage_complete': False, 'complete': False}}
                if action == 'status' and self._index_jobs is not None:
                    result['index_job'] = self.index_jobs.status_in_scope(
                        namespace, request['commit_sha'], receipt_after=request.get('request_receipt_after'),
                        receipt_limit=request.get('request_receipt_limit'))
                return result
            graph = None if action in {'status', 'metrics'} else self.resolved(namespace, snapshot)[0]
            notes = lambda: self.store.notes(namespace, snapshot, request.get('query', ''))
            symbol = request.get('symbol', '')
            if action == 'status':
                cursor = index_cursor(namespace, snapshot)
                result = {'has_more': bool(cursor), 'index_cursor': cursor,
                          'issues': [{'path': p, 'status': f['status'], 'warnings': f['warnings']} for p, f in snapshot['fragments'].items() if f['status'] != 'indexed'][:50]}
                if self._index_jobs is not None:
                    result['index_job'] = self.index_jobs.status_in_scope(
                        namespace, request['commit_sha'], receipt_after=request.get('request_receipt_after'),
                        receipt_limit=request.get('request_receipt_limit'))
            elif action == 'query':
                related = [{**{key: note[key] for key in ('id', 'kind', 'sha', 'review_required', 'historical', 'same_commit') if key in note},
                            'content_preview': note.get('content', '')[:200], 'full_content_action': 'notes'} for note in self.store.notes(namespace, snapshot, request.get('query', ''), relevant_only=True)[:4]]
                result = graph_page(graph, namespace, request, {'graph': graph.metadata(), 'stale': head != snapshot['sha'],
                                                                 'observed_branch_head': head, 'related_memory': related})
            elif action in {'node', 'callers', 'callees'}:
                result = graph.neighbors(symbol, {'node': 'both', 'callers': 'incoming', 'callees': 'outgoing'}[action], None if action == 'node' else 'calls')
            elif action == 'path':
                result = graph.path(request.get('source', ''), request.get('target', ''), request.get('depth', 6))
            elif action in {'runtime_origin', 'build_origin', 'static_reachability'}:
                result = jvm_origin.resolve(self.compiler_evidence, namespace, snapshot, request)
            elif action == 'impact':
                paths = request.get('paths', [])
                descriptor = symbol if '(' in symbol and ')' in symbol and '.' in symbol else None
                selected, error = graph.select(symbol) if symbol and not descriptor else (None, None)
                if error:
                    result = error
                else:
                    all_paths = set(paths)
                    if selected:
                        all_paths.add(selected['path'])
                    depth = request.get('depth', 2)
                    result = graph.impact(all_paths, depth)
                    if descriptor or any(path.endswith(('.kt', '.java')) for path in all_paths):
                        result['compiler_impact'] = self.compiler_evidence.impact(
                            namespace, snapshot, paths, selected, depth, request.get('limit', 30), descriptor=descriptor)
            elif action in {'architecture', 'hierarchy'}:
                page_envelope = {'graph': graph.metadata(), 'stale': head != snapshot['sha'], 'observed_branch_head': head}
                if action == 'hierarchy' and any(path.endswith(('.kt', '.java')) for path in snapshot['manifest']):
                    selected, error = graph.select(symbol) if symbol else (None, None)
                    compiled = self.compiler_evidence.hierarchy(
                        namespace, snapshot, request.get('paths', []), selected if not error else None,
                        request.get('depth', 2), request.get('limit', 30), descriptor=symbol if error else None)
                    # Reserve the compiler projection before paging source rows:
                    # trimming an already paged row would skip it at the cursor.
                    projection = bounded({'compiler_hierarchy': compiled}, max(1200, request.get('budget_bytes', 16000) // 2))
                    if 'compiler_hierarchy' in projection:
                        compiled = projection['compiler_hierarchy']
                    else:
                        compiled = {key: compiled[key] for key in ('status', 'confidence', 'reason', 'source_sha', 'artifact_id',
                                    'artifact_sha256', 'analyzed_sha', 'tree_sha', 'index_schema', 'run_id', 'run_attempt') if key in compiled}
                        compiled.update(runtime_receiver='UNOBSERVED', test_execution='NOT_RUN')
                    if projection.get('truncated'):
                        compiled.update(truncated=True, omitted_by_output_budget=True)
                    page_envelope['compiler_hierarchy'] = compiled
                result = graph_page(graph, namespace, request, page_envelope)
            elif action == 'diff':
                base_sha = request.get('base_sha', '')
                if not re.fullmatch('[a-f0-9]{40}', base_sha):
                    raise ValueError('Comparison requires an exact base commit SHA')
                previous = self.store.load(namespace, base_sha)
                if not previous:
                    raise ValueError('Index the requested comparison commit first')
                result = graph.compare(self.resolved(namespace, previous)[0])
                changed_jvm = any(path.endswith(('.kt', '.java')) and previous['manifest'].get(path) != snapshot['manifest'].get(path)
                                  for path in previous['manifest'].keys() | snapshot['manifest'].keys())
                if changed_jvm:
                    result['compiler_impact'] = self.compiler_evidence.impact(
                        namespace, snapshot, (), None, request.get('depth', 2), request.get('limit', 30), previous=previous)
            elif action == 'diagnose':
                log = request.get('log', '')
                if not isinstance(log, str) or len(log) > 24000:
                    raise ValueError('Diagnostic excerpt exceeds its bound')
                result = graph.diagnose(log)
                if re.search(r'(?m)^\s*at\s+[^\n]+\.(?:kt|java):\d+\)', log):
                    result['compiler_runtime'] = self.compiler_evidence.diagnose(
                        namespace, snapshot, log, request.get('limit', 30))
                result['previous_repairs'] = self.store.notes(namespace, snapshot, log, relevant_only=True, kind='repair')[:8]
            elif action == 'contracts':
                result = graph.contracts(request.get('producer', ''), request.get('consumer', ''))
            elif action == 'prs':
                rows = self.backend.paged(root + '/pulls?state=open&base=' + quote(request['branch'], safe=''), maximum=100)
                prs = []
                for row in rows[:20]:
                    files = self.backend.paged(root + '/pulls/' + str(row['number']) + '/files', maximum=1000)
                    prs.append({'number': row['number'], 'head_sha': row['head']['sha'], 'base_sha': row['base']['sha'],
                                'title': row['title'], 'draft': row['draft'], 'files': [f['filename'] for f in files]})
                result = graph.pr_overlap(prs)
                result['queue_truncated'] = len(rows) > 20
            elif action == 'note':
                result = self.remember(principal, namespace, snapshot, request)
            elif action == 'notes':
                result = {'notes': notes(), 'limit': 32}
            elif action == 'requirements':
                all_notes = self.store.notes(namespace, snapshot, kind='requirement')
                requirements = [n for n in all_notes if not n['superseded']]
                result = {'requirements': [dict(n, implementation_paths=list(n.get('sources', {})),
                                                test_candidates=graph.impact(list(n.get('sources', {})), 2)['tests'],
                                                validation=self.requirement_evidence(n, snapshot)) for n in requirements],
                          'complete': False, 'instruction': 'Linked implementation and tests are inspection. Only exact-commit execution receipts establish passed checks.'}
            elif action == 'wiki':
                result = graph.wiki(request.get('limit', 30), request.get('budget_bytes', 16000), envelope={
                    'graph': graph.metadata(), 'stale': head != snapshot['sha'], 'observed_branch_head': head})
            elif action == 'metrics':
                result = {'measurements': self.store.metrics(namespace), 'accuracy': 'Not measured', 'token_savings': 'Not measured',
                          'actual_token_counts': 'Not available', 'measurement_scope': 'This principal, account, repository and branch'}
            elif action == 'federated':
                result = self.federated(principal, request, actor)
            elif action == 'provider':
                result = self.provider(request)
            else:
                raise ValueError('Unsupported graph action')
            metadata = graph.metadata()
        result = bounded(dict(result, graph=metadata, stale=head != request['commit_sha'], observed_branch_head=head), request.get('budget_bytes', 16000))
        if action == 'static_reachability' and result.get('truncated'):
            # Never detach a negative conclusion from its artifact or source identity.
            result = dict(status='RESULT_EXCEEDS_BUDGET', commit_sha=request['commit_sha'], truncated=True)
        if action in {'hierarchy', 'impact', 'diff', 'diagnose', 'runtime_origin', 'build_origin', 'static_reachability'} and not self.authorized(principal):
            raise PermissionError('Repository map access changed during compiler retrieval')
        # Do not publish cached source if the host switches accounts during the read.
        if not self.public and self.backend.api('/user')['id'] != actor:
            raise PermissionError('GitHub account changed during graph retrieval')
        self.store.measure(namespace, action, round((time.perf_counter() - started) * 1000, 2), len(encoded(result).encode()))
        return result

    def pull_inventory(self, namespace, request, root, observed_head):
        from v14.pull_file_inventory import collect_public_inventory
        inventory_id = identity(namespace, request['repository'].lower(), request['pull_number'],
                                request['base_sha'], request['commit_sha'])
        offset = request.get('result_offset', 0)
        cursor = request.get('result_cursor')
        if (offset == 0 and cursor is not None) or (offset and cursor != identity(inventory_id, offset)):
            raise ValueError('Pull inventory cursor does not match its revision and offset')
        inventory = self.store.pull_inventory(namespace, inventory_id) if cursor else None
        if inventory is None:
            if cursor:
                raise ValueError('Pull inventory cursor expired')
            files, coverage = collect_public_inventory(self.backend, request, root)
            raw = encoded(files).encode()
            inventory = {'inventory_id': inventory_id, 'repository': request['repository'],
                         'pull_number': request['pull_number'], 'branch': request['branch'],
                         'base_branch': request['base_branch'], 'base_sha': request['base_sha'],
                         'head_sha': request['commit_sha'], 'observed_branch_head': observed_head,
                         'inventory_sha256': hashlib.sha256(raw).hexdigest(), 'coverage': coverage,
                         'files': files}
            self.store.save_pull_inventory(namespace, inventory_id, inventory)
        limit = request.get('limit', 30)
        page = inventory['files'][offset:offset + limit]
        next_offset = offset + len(page)
        has_more = next_offset < len(inventory['files'])
        return {key: value for key, value in inventory.items() if key != 'files'} | {
            'files': page, 'result_offset': offset, 'next_offset': next_offset if has_more else None,
            'next_cursor': identity(inventory_id, next_offset) if has_more else None,
            'has_more': has_more,
            'stale': inventory['observed_branch_head'] != request['commit_sha'] if observed_head is None else observed_head != request['commit_sha']}

    def remember(self, principal, namespace, snapshot, request):
        kind, content = request.get('kind'), request.get('content')
        if kind not in {'decision', 'repair', 'requirement'} or not isinstance(content, str) or not 1 <= len(content) <= 8000:
            raise ValueError('A bounded decision, repair or requirement is required')
        paths = request.get('paths', [])
        if any(path not in snapshot['manifest'] for path in paths):
            raise ValueError('Link notes to paths in the selected source revision')
        supersedes = request.get('supersedes')
        if supersedes and not self.store.has_note(namespace, supersedes):
            raise ValueError('Superseded note is outside the selected memory scope')
        value = {'kind': kind, 'content': content, 'sha': snapshot['sha'], 'supersedes': supersedes,
                 'sources': {path: snapshot['manifest'][path]['sha'] for path in paths}, 'confidence': 'RECORDED_NOTE_NOT_CURRENT_PROOF'}
        if request.get('receipt_id'):
            job_id = request.get('job_id', '')
            job = self.store.store.get(job_id, principal)
            if (not job or job['request']['repository'].lower() != snapshot['repository'].lower()
                    or job['request']['branch'] != snapshot['branch']
                    or GitHubOrigins.from_endpoint(job['request'].get('github_host')) != self.origins):
                raise PermissionError('Receipt belongs to another repository scope')
            receipt = self.evidence.read(job_id, request['receipt_id']) if self.evidence else None
            if not receipt:
                raise ValueError('Execution receipt is unavailable')
            value['receipt'] = {'job_id': job_id, 'receipt_id': request['receipt_id'], 'payload': receipt['payload']}
        return {'note_id': self.store.note(namespace, value), 'persisted': True, 'execution_authority': False}

    @staticmethod
    def requirement_evidence(note, snapshot):
        payload = note.get('receipt', {}).get('payload', {})
        # A successful API read is never a passed test. Keep the original payload inspectable.
        status = 'RECEIPT_LINKED_REVIEW_REQUIRED' if payload else 'UNTESTED'
        run = payload.get('result', {})
        if (isinstance(run, dict) and payload.get('source') == 'github_api' and payload.get('trusted') is True and
                payload.get('success') is True and payload.get('method') == 'GET' and
                GitHubOrigins.from_endpoint(payload.get('github_host')) == GitHubOrigins.from_endpoint(snapshot.get('github_host')) and
                re.fullmatch('/repos/' + re.escape(snapshot['repository']) + r'/actions/runs/\d+', payload.get('path', '')) and
                run.get('head_sha') == snapshot['sha'] and run.get('status') == 'completed'):
            status = 'LINKED_WORKFLOW_PASSED' if run.get('conclusion') == 'success' else 'LINKED_WORKFLOW_FAILED'
        return {'status': status, 'feature_completeness_proven': False,
                'same_commit': isinstance(run, dict) and run.get('head_sha') == snapshot['sha'], 'receipt_id': note.get('receipt', {}).get('receipt_id')}

    def federated(self, principal, request, actor):
        targets = request.get('targets', [])
        if not isinstance(targets, list) or not 1 <= len(targets) <= 5:
            raise ValueError('Select one to five explicit repository revisions')
        results, signatures, graphs = [], {}, []
        for target in targets:
            item = validate(dict(target, action='query', query=request.get('query', ''),
                                 **({'github_host': request['github_host']} if 'github_host' in request and 'github_host' not in target else {})))
            namespace, _, head, current_actor = self.authorize(principal, item)
            if actor != current_actor:
                raise PermissionError('GitHub account changed')
            snapshot = self.store.load(namespace, item['commit_sha'])
            if not snapshot:
                results.append({'repository': item['repository'], 'status': 'NOT_INDEXED'})
                continue
            graph = Graph(snapshot)
            graphs.append(graph)
            found = graph.query(item['query'], 10, 1)
            results.append(dict(found, repository=item['repository'], sha=item['commit_sha'], stale=head != item['commit_sha']))
            for node in found['nodes']:
                if node['kind'] in {'class', 'interface', 'function'}:
                    signatures.setdefault(node['name'], []).append({'repository': item['repository'], 'node': node['id'], 'url': node['url']})
        links = [{'symbol': name, 'locations': values, 'confidence': 'AMBIGUOUS_SHARED_NAME', 'dependency_proven': False}
                 for name, values in signatures.items() if len({v['repository'] for v in values}) > 1]
        dependencies, declarations = [], {}
        for graph in graphs:
            for node in graph.nodes.values():
                if node['kind'] in {'class', 'interface', 'function'}:
                    declarations.setdefault(node['name'], []).append((graph, node))
        comparisons, truncated = 0, False
        for source in graphs:
            for path, fragment in source.snapshot['fragments'].items():
                for imported in fragment['imports']:
                    if imported['name'].startswith('.'):
                        continue
                    # Qualified declaration imports only. Package/module imports do not prove a cross-repository symbol dependency.
                    choices = declarations.get(imported['name'].rsplit('.', 1)[-1], [])
                    comparisons += len(choices)
                    if comparisons > 100000:
                        truncated = True
                        break
                    candidates = [(other, node) for other, node in choices if other.snapshot['repository'] != source.snapshot['repository'] and
                                  import_matches(path, imported['name'], node['path'], node['name'])]
                    if len(candidates) == 1:
                        other, node = candidates[0]
                        dependencies.append({'source_repository': source.snapshot['repository'], 'source_commit': source.snapshot['sha'],
                            'source_path': path, 'source_line': imported['line'], 'target_repository': other.snapshot['repository'],
                            'target_commit': other.snapshot['sha'], 'target_node': node['id'], 'target_url': node['url'],
                            'relation': 'imports_candidate', 'confidence': 'INFERRED', 'runtime_verified': False})
                    if len(dependencies) >= 100:
                        truncated = True
                        break
                if truncated:
                    break
            if truncated:
                break
        return {'repositories': results, 'cross_repository_candidates': links, 'cross_repository_dependencies': dependencies[:100],
                'cross_repository_scan_truncated': truncated, 'dependency_coverage': 'Explicit qualified declaration imports only',
                'scope': 'Explicitly selected and independently authorized repositories only'}

    def provider(self, request):
        runtime = self.store.store.runtime
        server = os.getenv('GATEWAY_GRAPHIFY_SERVER', '')
        projects = json.loads(os.getenv('GATEWAY_GRAPHIFY_PROJECTS', '{}'))
        project = projects.get(request['repository'])
        if not server or not project or server not in runtime.load_mcp_config():
            raise ValueError('Configure an existing local Graphify MCP server and repository path mapping on the host')
        directory = Path(project).resolve(strict=True)
        def git(*args):
            return subprocess.check_output(['git', '-C', str(directory), *args], timeout=10, text=True, stderr=subprocess.DEVNULL).strip()
        remote = git('remote', 'get-url', 'origin')
        normalized = remote.removesuffix('.git').removeprefix(self.origins.web + '/').removeprefix('git@' + self.origins.host + ':')
        if normalized.lower() != request['repository'].lower() or git('rev-parse', 'HEAD') != request['commit_sha'] or git('status', '--porcelain'):
            raise ValueError('Graphify checkout must be clean and match the selected repository and commit')
        answer = runtime.mcp_call(server, 'tools/call', {'name': 'query_graph', 'arguments': {
            'question': request.get('query', ''), 'project_path': str(directory), 'depth': max(1, request.get('depth', 2)), 'token_budget': 2000}})
        if git('rev-parse', 'HEAD') != request['commit_sha'] or git('status', '--porcelain'):
            raise ValueError('Graphify checkout changed during retrieval')
        return {'provider': 'Graphify', 'result': answer, 'confidence': 'EXTERNAL_INDEX_REQUIRES_SOURCE_VERIFICATION',
                'index_freshness': 'Not independently verified', 'runtime_verified': False}

    def capture(self, job, phase, output):
        if job['request'].get('memory_mode') == 'SESSION_ONLY' or not job['data'].get('actor_id'):
            return
        self.origins.require_request(job['request'], job.get('data'))
        namespace = self.namespace(job['principal'], job['data']['actor_id'], job['request']['repository'], job['request']['branch'])
        if phase == 'READ' and output.get('files'):
            sha = job['data']['head_sha']
            with self.lock:
                snapshot = self.store.load(namespace, sha) or {'schema_version': SCHEMA_VERSION, 'repository': job['request']['repository'],
                    'branch': job['request']['branch'], 'sha': sha, 'manifest_extractor': EXTRACTOR_VERSION,
                    **({'github_host': self.origins.host} if self.origins.enterprise else {}),
                    'manifest': {p: v for p, v in output['tree'].items() if permitted(p) and v.get('mode', '100644') in {'100644', '100755'}}, 'fragments': {}}
                if snapshot.get('derived_rebuild'):
                    # Repair checkpoints accept only their guarded fresh-Git
                    # continuation, never optional captured source fragments.
                    return
                self.reuse_fragments(namespace, snapshot)
                for path, value in output['files'].items():
                    if path in snapshot['manifest'] and blob_sha(value['content']) == snapshot['manifest'][path]['sha']:
                        size = len(value['content'].encode())
                        snapshot['fragments'][path] = (extract(path, value['content']) if size <= MAX_SOURCE_BYTES else
                                                       metadata_fragment(path, 'File exceeds structural parsing bound; file identity retained', size))
                self.store.save(namespace, snapshot)
        elif phase in {'PLAN', 'CI', 'REVIEW'}:
            if phase == 'CI' and output.get('checks_failed') is not True:
                return
            kind = {'PLAN': 'requirement', 'CI': 'repair', 'REVIEW': 'decision'}[phase]
            paths = [p for p in job['data'].get('files', {}) if permitted(p)]
            self.store.note(namespace, {'kind': kind, 'sha': job['data'].get('head_sha'),
                'content': (job['request']['objective'] if phase == 'PLAN' else encoded(output))[:8000],
                'sources': {p: job['data']['files'][p]['sha'] for p in paths}, 'source_job': job['id'],
                'source_receipt': job['data'].get('latest_evidence'), 'confidence': 'HISTORICAL_OBSERVATION'})

    def ensure_recall_index(self, job, paths=None):
        """Prepare one bounded batch; retain exact revision and actor isolation."""
        if self.cancelled(job):
            raise InterruptedError('Repository context preparation cancelled')
        request = {'action': 'index', 'repository': job['request']['repository'], 'branch': job['request']['branch'],
                   'commit_sha': job['data']['head_sha'], 'paths': list(paths or [])[:100],
                   **({'github_host': job['request']['github_host']} if 'github_host' in job['request'] else {})}
        validate(request)
        principal = job['principal']
        if not self.authorized(principal):
            raise PermissionError('Repository map access was revoked')
        namespace, root, _, actor = self.authorize(principal, request)
        if actor != job['data']['actor_id']:
            raise PermissionError('GitHub account changed before graph retrieval')
        provider = 'authenticated'
        with self.lock:
            saved = self.store.summary(namespace, request['commit_sha'])
            cached = self.graph_cache.get((namespace, request['commit_sha'], saved.get('snapshot_fingerprint'))) if saved else None
            if cached:
                pending = set(cached.snapshot['manifest']) - cached.snapshot['fragments'].keys()
                requested = set(request['paths']) & cached.snapshot['manifest'].keys()
                if (cached.snapshot.get('manifest_extractor') == EXTRACTOR_VERSION and
                        not cached.snapshot.get('tree_frontier') and (not pending or requested and not requested.intersection(pending))):
                    return namespace, cached.snapshot, provider, 0
            snapshot = self.snapshot(namespace, request, root)
            snapshot = self.reuse_fragments(namespace, snapshot)
            before = len(snapshot['fragments'])
            if self.public_service and not self.origins.enterprise and not snapshot.get('derived_rebuild'):
                metadata = self.backend.api(root)
                if metadata.get('private') is False and metadata.get('visibility', 'public') == 'public':
                    public_namespace = 'public:' + scope(principal, 'anonymous-public', request['repository'], request['branch'])
                    public_snapshot = self.public_service.store.load(public_namespace, request['commit_sha'])
                    if public_snapshot:
                        for path, fragment in public_snapshot['fragments'].items():
                            if (path not in snapshot['fragments'] and path in snapshot['manifest'] and
                                    public_snapshot['manifest'][path]['sha'] == snapshot['manifest'][path]['sha'] and
                                    fragment.get('version') == EXTRACTOR_VERSION and
                                    fragment['status'] not in {'failed', 'unsupported'}):
                                snapshot['fragments'][path] = fragment
                                provider = 'public_cache'
            snapshot.setdefault('index_metrics', {'cache_hits': len(snapshot['fragments']), 'parsed_files': 0, 'read_bytes': 0, 'index_ms': 0.0})
            if self.cancelled(job):
                raise InterruptedError('Repository context preparation cancelled')
            if not snapshot.get('derived_rebuild') and (saved is None or saved['graph'].get('manifest_refresh_required') or
                                                        len(snapshot['fragments']) != saved['graph']['processed_files']):
                self.store.save(namespace, snapshot)
            pending = set(snapshot['manifest']) - snapshot['fragments'].keys()
            requested = set(request['paths']) & snapshot['manifest'].keys()
            if snapshot.get('tree_frontier') or pending and (not snapshot['fragments'] or not requested or requested.intersection(pending)):
                self._cancellation.check = lambda: self.cancelled(job)
                try:
                    snapshot, _ = self.index(namespace, request, root,
                        before_rebuild_save=lambda: self.reauthorize_rebuild(principal, namespace, request, actor))
                finally:
                    self._cancellation.check = lambda: False
        return namespace, snapshot, provider, max(0, len(snapshot['fragments']) - before)

    def session_snapshot(self, job, paths):
        data, request = job['data'], job['request']
        principal = job['principal']
        binding = {'action': 'query', 'repository': request['repository'], 'branch': request['branch'],
                   'commit_sha': data['head_sha'], **({'github_host': request['github_host']} if 'github_host' in request else {})}
        validate(binding)
        if not self.authorized(principal):
            raise PermissionError('Repository map access was revoked')
        _, root, _, actor = self.authorize(principal, binding)
        if actor != data['actor_id']:
            raise PermissionError('GitHub account changed before session graph retrieval')
        tree, files = data['tree'], data.get('files', {})
        snapshot = {'repository': request['repository'], 'branch': request['branch'], 'sha': data['head_sha'],
                    'manifest': {}, 'fragments': {}, 'session_subset': True,
                    **({'github_host': self.origins.host} if self.origins.enterprise else {})}
        from v14.task_context import regular
        budget = MAX_SOURCE_BYTES
        requested = list(paths or [])[:100]
        ordered = list(dict.fromkeys(requested + list(files)))
        reads = 0
        for path in ordered:
            if self.cancelled(job):
                raise InterruptedError('Session graph retrieval cancelled')
            if not regular(tree, path) or not permitted(path):
                continue
            item = files.get(path)
            if item is None and path in requested and reads < 3 and 0 < tree[path].get('size', 0) <= min(budget, 262144):
                reads += 1
                blob = self.backend.api(root + '/git/blobs/' + tree[path]['sha'], job=job)
                if blob.get('encoding') != 'base64' or not 0 <= blob.get('size', budget + 1) <= min(budget, 262144):
                    continue
                raw = base64.b64decode(blob['content'].replace('\n', ''), validate=True)
                if len(raw) != blob['size'] or blob_sha(raw) != tree[path]['sha']:
                    raise ValueError('Session source differs from its pinned blob')
                try:
                    item = {'content': raw.decode('utf-8'), 'sha': tree[path]['sha']}
                except UnicodeDecodeError:
                    continue
            if not isinstance(item, dict):
                continue
            content = item.get('content')
            if not isinstance(content, str) or item.get('sha') != tree[path]['sha'] or len(content) > budget:
                continue
            raw = content.encode()
            if len(raw) > budget or blob_sha(raw) != item['sha'] or chr(0) in content:
                continue
            snapshot['manifest'][path] = {'sha': item['sha'], 'size': len(raw)}
            snapshot['fragments'][path] = extract(path, content)
            budget -= len(raw)
            if len(snapshot['fragments']) >= 24:
                break
        return snapshot

    def recall(self, job, query, *, role=None, paths=None, include_test_impact=False):
        started = time.perf_counter()
        session = job['request'].get('memory_mode') == 'SESSION_ONLY'
        disabled = ('SESSION_ONLY' if session and not (job['data'].get('actor_id') and job['data'].get('tree') and job['data'].get('head_sha') and job.get('principal')) else
                    'IDENTITY_UNAVAILABLE' if not job['data'].get('actor_id') else
                    'LOCAL_MODEL_REQUIRED' if not local_model_destination(getattr(self.store.store.runtime, 'LLAMA_BASE', '')) else None)
        if disabled:
            return {'status': 'DISABLED', 'retrieval': {'status': 'DISABLED', 'reason': disabled, 'selected_nodes': 0, 'selected_paths': 0}}
        if session:
            snapshot = self.session_snapshot(job, paths)
            graph, hit, provider, prepared = Graph(snapshot), False, 'local', len(snapshot['fragments'])
        else:
            namespace, snapshot, provider, prepared = self.ensure_recall_index(job, paths)
            graph, hit = self.resolved(namespace, snapshot)
        if self.cancelled(job):
            raise InterruptedError('Repository context retrieval cancelled')
        if self.backend.api('/user')['id'] != job['data']['actor_id']:
            raise PermissionError('GitHub account changed during graph retrieval')
        from v14.graph_context import rank_graph
        focus = list(paths or [])
        if include_test_impact:
            # A specialist's tree is narrower than the repository index. Apply
            # that boundary before traversing either source or compiler evidence.
            visible = {path: row for path, row in snapshot['manifest'].items()
                       if job['data'].get('tree', {}).get(path, {}).get('sha') == row['sha']}
            if len(visible) == len(snapshot['manifest']):
                selected, selected_graph = snapshot, graph
            else:
                selected = dict(snapshot, manifest=visible,
                                fragments={path: row for path, row in snapshot['fragments'].items() if path in visible},
                                session_subset=True)
                selected_graph = Graph(selected)
            impact = selected_graph.impact(focus, 3)
            tests = impact['tests'][:100]
            result = {'status': 'FOUND', 'source_sha': snapshot['sha'], 'tests': tests,
                      'unindexed_paths': impact['unindexed_paths'],
                      'truncated': impact['truncated'] or len(impact['tests']) > len(tests),
                      'omitted_tests': len(impact['tests']) - len(tests), 'max_depth': 3,
                      'graph': selected_graph.metadata(), 'required_ci_unchanged': True, 'test_execution': 'NOT_RUN'}
            if not session and any(path.endswith(('.kt', '.java')) for path in focus):
                result['compiler_impact'] = self.compiler_evidence.impact(namespace, selected, focus, None, 3, 6)
            if self.cancelled(job):
                raise InterruptedError('Affected-test retrieval cancelled')
            if not self.authorized(job['principal']) or self.backend.api('/user')['id'] != job['data']['actor_id']:
                raise PermissionError('GitHub account changed during affected-test retrieval')
            return result
        history = []
        if not session and (role == 'repair planner' or role == 'planner' and job['data'].get('ci')):
            # Repair history suggests where to look. Only unchanged source blobs
            # become current search seeds, even when the incident signature matches.
            for note in self.store.notes(namespace, snapshot, query, relevant_only=True, kind='repair')[:4]:
                current = [path for path, sha in note['sources'].items() if snapshot['manifest'].get(path, {}).get('sha') == sha]
                focus.extend(current[:4])
                history.append({'id': note['id'], 'source_commit': note['sha'], 'review_required': note['review_required'],
                                'historical': True, 'current_evidence': False,
                                'history_index_pending': note.get('history_index_pending', 0)})
        result = rank_graph(dict(graph.query(query, 36, 1, focus), graph=graph.metadata()), query, focus)
        if history:
            result['previous_repairs'] = history
        result['retrieval'] = {'status': result['status'], 'reason': 'MATCHES_FOUND' if result['nodes'] else 'NO_MATCH_IN_INDEX',
                               'provider': provider, 'commit_sha': snapshot['sha'], 'indexed_sha': snapshot['sha'],
                               'role': (role or 'unspecified')[:64], 'coverage_complete': result['graph']['coverage_complete'],
                               'processing_complete': result['graph']['processing_complete'], 'prepared_files': prepared,
                               'selected_nodes': 0, 'selected_paths': 0, 'byte_budget': 10000, 'returned_bytes': 0,
                               'cache_hit': hit, 'elapsed_ms': round((time.perf_counter() - started) * 1000, 2)}
        result = bounded(result, 9900)
        if 'retrieval' in result:
            result['retrieval']['selected_nodes'] = len(result.get('nodes', []))
            result['retrieval']['selected_paths'] = len({n['path'] for n in result.get('nodes', [])})
            for _ in range(2):
                result['retrieval']['returned_bytes'] = len(encoded(result).encode())
        return result
