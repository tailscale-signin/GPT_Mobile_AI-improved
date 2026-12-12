"""Bounded graph traversal, provenance, architecture analysis, and encrypted snapshots."""
import collections
import base64
import hashlib
import hmac
import json
import re
import time
import posixpath
import math
import zlib
from urllib.parse import quote

from v14.github_origins import GitHubOrigins

from v14.engineering_crypto import EngineeringCipher
from . import SCHEMA_VERSION, EXTRACTOR_VERSION
from .extract import identity
from . import fragments as fragment_storage
from .hierarchy import CODEOWNERS_FILES, summarize

MAX_GRAPH_BYTES = 128 * 1024 * 1024
MAX_PULL_INVENTORY_BYTES = 16 * 1024 * 1024
MAX_IMPACT_NODES = 10000


def encoded(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'))


def scope(principal, actor, repository, branch):
    return identity('graph-v1', principal, actor, repository.lower(), branch)


class GraphStore:
    def __init__(self, store):
        self.store = store
        self.last_storage_write = None

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_snapshots (scope TEXT NOT NULL, sha TEXT NOT NULL, updated REAL NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(scope,sha))')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_snapshot_summaries (scope TEXT NOT NULL, sha TEXT NOT NULL, updated REAL NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(scope,sha))')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_notes (scope TEXT NOT NULL, id TEXT NOT NULL, created REAL NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(scope,id))')
        # Derived lookup metadata contains only opaque note IDs, keyed terms and
        # bounded weights. Authenticated encrypted notes remain the source of truth.
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_note_index (scope TEXT NOT NULL, id TEXT NOT NULL, kind TEXT NOT NULL, supersedes TEXT, PRIMARY KEY(scope,id))')
        db.execute('CREATE INDEX IF NOT EXISTS code_graph_note_supersession ON code_graph_note_index(scope,supersedes)')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_note_terms (scope TEXT NOT NULL, id TEXT NOT NULL, term TEXT NOT NULL, weight INTEGER NOT NULL, PRIMARY KEY(scope,id,term))')
        db.execute('CREATE INDEX IF NOT EXISTS code_graph_note_term_lookup ON code_graph_note_terms(scope,term)')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_metrics (scope TEXT NOT NULL, operation TEXT NOT NULL, count INTEGER NOT NULL, total_ms REAL NOT NULL, output_bytes INTEGER NOT NULL, PRIMARY KEY(scope,operation))')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_pull_inventories (scope TEXT NOT NULL, id TEXT NOT NULL, updated REAL NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(scope,id))')
        fragment_storage.schema(db)

    def save_pull_inventory(self, namespace, inventory_id, value):
        raw = encoded(value)
        if len(raw.encode()) > MAX_PULL_INVENTORY_BYTES or value.get('inventory_id') != inventory_id:
            raise ValueError('Pull request inventory exceeds its storage boundary')
        def write(db):
            self.schema(db)
            payload = EngineeringCipher.encrypt(db, 'graph-pull-inventory:' + namespace + ':' + inventory_id, raw)
            db.execute('INSERT OR REPLACE INTO code_graph_pull_inventories VALUES(?,?,?,?)',
                       (namespace, inventory_id, time.time(), payload))
            db.execute('DELETE FROM code_graph_pull_inventories WHERE scope=? AND id NOT IN '
                       '(SELECT id FROM code_graph_pull_inventories WHERE scope=? ORDER BY updated DESC LIMIT 8)',
                       (namespace, namespace))
        self.store.tx(write)

    def pull_inventory(self, namespace, inventory_id):
        def read(db):
            self.schema(db)
            row = db.execute('SELECT payload FROM code_graph_pull_inventories WHERE scope=? AND id=?',
                             (namespace, inventory_id)).fetchone()
            if row is None:
                return None
            value = json.loads(EngineeringCipher.decrypt(
                db, 'graph-pull-inventory:' + namespace + ':' + inventory_id, row[0]))
            if value.get('inventory_id') != inventory_id:
                raise ValueError('Pull request inventory identity changed')
            return value
        return self.store.tx(read)

    @staticmethod
    def _decode_root(db, namespace, revision, payload):
        decoded = json.loads(EngineeringCipher.decrypt(db, 'graph:' + namespace + ':' + revision, payload))
        if decoded.get('compression') == 'zlib':
            decompressor = zlib.decompressobj()
            raw = decompressor.decompress(base64.b64decode(decoded['data'], validate=True), MAX_GRAPH_BYTES + 1)
            if len(raw) > MAX_GRAPH_BYTES or not decompressor.eof or decompressor.unused_data:
                raise ValueError('Compressed graph exceeds its storage boundary')
            value = json.loads(raw)
        else:
            value = decoded
        return value

    def manifest_entry(self, namespace, revision, path):
        """Read one pinned tree entry without restoring repository-wide source fragments."""
        def read(db):
            self.schema(db)
            row = db.execute('SELECT payload FROM code_graph_snapshots WHERE scope=? AND sha=?',
                             (namespace, revision)).fetchone()
            if not row:
                return None
            root = self._decode_root(db, namespace, revision, row[0])
            snapshot = root['snapshot'] if root.get('storage_version') == 2 else root
            if snapshot.get('sha') != revision or snapshot.get('schema_version') != SCHEMA_VERSION:
                raise ValueError('Invalid graph snapshot identity')
            return snapshot['manifest'].get(path)
        return self.store.tx(read)

    def load(self, namespace, sha=None, exclude_sha=None, *, refresh_summary=False, retained=None, rebuild_guard=None):
        def read(db):
            self.schema(db)
            selectors = ((' AND sha=?', sha) if sha else (' AND sha<>?', exclude_sha) if exclude_sha else ('', None))
            row = db.execute('SELECT sha,payload,updated FROM code_graph_snapshots WHERE scope=?' + selectors[0] + ' ORDER BY updated DESC LIMIT 1',
                             (namespace, selectors[1]) if selectors[0] else (namespace,)).fetchone()
            if not row:
                return None
            value = self._decode_root(db, namespace, row[0], row[1])
            metadata = value.get('snapshot') if value.get('storage_version') == 2 else value
            if rebuild_guard is not None and isinstance(metadata, dict) and metadata.get('derived_rebuild'):
                from .recovery import checkpoint
                rebuild_guard.update(checkpoint(db, namespace, row[0], MAX_GRAPH_BYTES))
            if value.get('storage_version') == 2:
                value = fragment_storage.load(db, namespace, row[0], value, MAX_GRAPH_BYTES, retained)
            if value.get('schema_version') != SCHEMA_VERSION:
                raise ValueError('Unsupported graph schema; rebuild required')
            # v5 expanded the manifest. v6 changes only Python syntax-error
            # handling, so keep validated blobs for all unaffected languages.
            compatible = {}
            for path, fragment in value['fragments'].items():
                version = fragment.get('version')
                if version == EXTRACTOR_VERSION:
                    compatible[path] = fragment
                elif EXTRACTOR_VERSION == 8 and version in (4, 5, 6, 7) and path not in CODEOWNERS_FILES:
                    if (version < 6 and path.lower().endswith('.py') and fragment.get('status') == 'failed' and
                            any(warning in {'SyntaxError: source could not be fully parsed',
                                            'IndentationError: source could not be fully parsed',
                                            'TabError: source could not be fully parsed'} for warning in fragment.get('warnings', []))):
                        continue
                    compatible[path] = dict(fragment, version=EXTRACTOR_VERSION)
            value['fragments'] = compatible
            # v8 admits CODEOWNERS at GitHub-recognized paths. Refresh the tree even
            # when all existing file fragments can be reused.
            if refresh_summary:
                self._save_summary(db, namespace, value, row[2])
            return value
        return self.store.tx(read)

    def prior_revisions(self, namespace, sha):
        def read(db):
            self.schema(db)
            return [row[0] for row in db.execute(
                'SELECT sha FROM code_graph_snapshots WHERE scope=? AND sha<>? ORDER BY updated DESC LIMIT 4',
                (namespace, sha))]
        return self.store.tx(read)

    @staticmethod
    def _save_summary(db, namespace, snapshot, updated):
        snapshot = dict(snapshot, fragments={p: f for p, f in snapshot['fragments'].items() if f.get('version') == EXTRACTOR_VERSION})
        cursor = index_cursor(namespace, snapshot)
        value = {'extractor_version': EXTRACTOR_VERSION, 'snapshot_fingerprint': snapshot_fingerprint(snapshot), 'graph': snapshot_metadata(snapshot),
                 'has_more': bool(cursor) or snapshot.get('manifest_extractor', EXTRACTOR_VERSION) != EXTRACTOR_VERSION,
                 'index_cursor': cursor,
                 'sync_index_receipts': snapshot.get('sync_index_receipts', []),
                 'issues': [{'path': p, 'status': f['status'], 'warnings': f['warnings']} for p, f in snapshot['fragments'].items() if f['status'] != 'indexed'][:50]}
        payload = EngineeringCipher.encrypt(db, 'graph-summary:' + namespace + ':' + snapshot['sha'], encoded(value))
        db.execute('INSERT OR REPLACE INTO code_graph_snapshot_summaries VALUES(?,?,?,?)', (namespace, snapshot['sha'], updated, payload))

    def _summary(self, db, namespace, sha):
        self.schema(db)
        row = db.execute('SELECT s.payload FROM code_graph_snapshot_summaries s JOIN code_graph_snapshots g '
                         'ON g.scope=s.scope AND g.sha=s.sha AND g.updated=s.updated WHERE s.scope=? AND s.sha=?', (namespace, sha)).fetchone()
        if row:
            value = json.loads(EngineeringCipher.decrypt(db, 'graph-summary:' + namespace + ':' + sha, row[0]))
            if value.get('extractor_version') == EXTRACTOR_VERSION:
                return value
        return None

    def summary(self, namespace, sha):
        value = self.store.tx(lambda db: self._summary(db, namespace, sha))
        if value is None and self.load(namespace, sha, refresh_summary=True) is not None:
            value = self.store.tx(lambda db: self._summary(db, namespace, sha))
        return value

    def completed_index(self, namespace, sha, receipt):
        def read(db):
            saved = self._summary(db, namespace, sha)
            if (not saved or saved.get('has_more') is not False or saved['graph'].get('processing_complete') is not True
                    or receipt and receipt not in saved.get('sync_index_receipts', [])):
                return None
            # Legacy roots, missing payloads, or extra reference rows require
            # normal reconstruction. Check ownership without reading ciphertext.
            refs, payloads = db.execute('SELECT count(r.digest),count(f.digest) FROM code_graph_fragment_refs r '
                                        'LEFT JOIN code_graph_fragments f ON r.scope=f.scope AND r.digest=f.digest '
                                        'WHERE r.scope=? AND r.sha=?', (namespace, sha)).fetchone()
            if refs == payloads == saved['graph']['processed_files']:
                return saved['graph']
            return None
        return self.store.tx(read)

    def save(self, namespace, snapshot, *, retained=None, rebuild_guard=None):
        def write(db):
            self.schema(db)
            if rebuild_guard is not None:
                from .recovery import require_unchanged
                require_unchanged(db, namespace, snapshot['sha'], rebuild_guard, MAX_GRAPH_BYTES)
            compressed, observation = fragment_storage.save(db, namespace, snapshot, MAX_GRAPH_BYTES, retained,
                                                           replace_existing=rebuild_guard is not None)
            payload = EngineeringCipher.encrypt(db, 'graph:' + namespace + ':' + snapshot['sha'], compressed)
            updated = time.time()
            db.execute('INSERT OR REPLACE INTO code_graph_snapshots VALUES(?,?,?,?)', (namespace, snapshot['sha'], updated, payload))
            self._save_summary(db, namespace, snapshot, updated)
            db.execute('DELETE FROM code_graph_snapshots WHERE scope=? AND sha NOT IN (SELECT sha FROM code_graph_snapshots WHERE scope=? ORDER BY updated DESC LIMIT 4)', (namespace, namespace))
            if namespace.startswith('public:'):
                db.execute("""DELETE FROM code_graph_snapshots WHERE scope GLOB 'public:*' AND (scope,sha) NOT IN (
                    SELECT scope,sha FROM code_graph_snapshots WHERE scope GLOB 'public:*' ORDER BY updated DESC LIMIT 4)""")
                db.execute("""DELETE FROM code_graph_metrics WHERE scope GLOB 'public:*' AND scope NOT IN (
                    SELECT scope FROM code_graph_snapshots WHERE scope GLOB 'public:*')""")
            db.execute('DELETE FROM code_graph_snapshot_summaries WHERE (scope,sha) NOT IN (SELECT scope,sha FROM code_graph_snapshots)')
            fragment_storage.collect(db)
            if rebuild_guard is not None:
                from .recovery import require_key
                require_key(db, rebuild_guard)
            return observation
        self.last_storage_write = self.store.tx(write)

    @staticmethod
    def _note_term(key, namespace, term):
        return hmac.new(key, ('graph-note-term-v1:' + namespace + ':' + term).encode(), hashlib.sha256).hexdigest()

    @staticmethod
    def _note_weight(term):
        return 4 if re.search(r'[0-9_]', term) else 1

    @staticmethod
    def _decode_note(db, namespace, identity_key, payload):
        raw = EngineeringCipher.decrypt(db, 'graph-note:' + namespace + ':' + identity_key, payload)
        if identity(raw) != identity_key:
            raise ValueError('Graph note identity mismatch')
        return json.loads(raw)

    @classmethod
    def _index_note(cls, db, namespace, identity_key, value, key):
        terms = history_terms(value.get('content', '') + ' ' + ' '.join(value.get('sources', {})))
        # Prefer distinctive error signatures before ordinary search words.
        words = sorted(terms, key=lambda term: (-cls._note_weight(term), term))[:512]
        db.execute('DELETE FROM code_graph_note_terms WHERE scope=? AND id=?', (namespace, identity_key))
        db.executemany('INSERT INTO code_graph_note_terms VALUES(?,?,?,?)',
                       [(namespace, identity_key, cls._note_term(key, namespace, term), cls._note_weight(term)) for term in words])
        db.execute('INSERT OR REPLACE INTO code_graph_note_index VALUES(?,?,?,?)',
                   (namespace, identity_key, value['kind'], value.get('supersedes')))

    def has_note(self, namespace, identity_key):
        def read(db):
            self.schema(db)
            row = db.execute('SELECT payload FROM code_graph_notes WHERE scope=? AND id=?',
                             (namespace, identity_key)).fetchone()
            if row is None:
                return False
            self._decode_note(db, namespace, identity_key, row[0])
            return True
        return self.store.tx(read)

    def note(self, namespace, value):
        raw = encoded(value)
        if len(raw.encode()) > 24000:
            raise ValueError('Graph note exceeds its bound')
        key = identity(raw)
        def write(db):
            self.schema(db)
            if db.execute('SELECT 1 FROM code_graph_notes WHERE scope=? AND id=?', (namespace, key)).fetchone():
                return
            if db.execute('SELECT COUNT(*) FROM code_graph_notes WHERE scope=?', (namespace,)).fetchone()[0] >= 4096:
                raise ValueError('Graph note capacity reached')
            payload = EngineeringCipher.encrypt(db, 'graph-note:' + namespace + ':' + key, raw)
            db.execute('INSERT INTO code_graph_notes VALUES(?,?,?,?)', (namespace, key, time.time(), payload))
            self._index_note(db, namespace, key, value, EngineeringCipher.key(db))
        self.store.tx(write)
        return key

    def notes(self, namespace, snapshot, query='', *, relevant_only=False, kind=None):
        # Only note contents and source paths supply search terms; IDs and
        # evidence envelopes never qualify a historical observation.
        terms = history_terms(query)

        def read(db):
            self.schema(db)
            count = db.execute('SELECT COUNT(*) FROM code_graph_notes WHERE scope=?', (namespace,)).fetchone()[0]
            if not count:
                return [], set(), 0
            key = EngineeringCipher.key(db)
            # Upgrade legacy records incrementally without dropping ciphertext.
            unindexed = ('FROM code_graph_notes n LEFT JOIN code_graph_note_index i '
                         'ON n.scope=i.scope AND n.id=i.id WHERE n.scope=? AND i.id IS NULL')
            deadline = time.monotonic() + .1
            for note_id, payload in db.execute('SELECT n.id,n.payload ' + unindexed +
                                                ' ORDER BY n.created,n.id LIMIT 16', (namespace,)).fetchall():
                value = self._decode_note(db, namespace, note_id, payload)
                self._index_note(db, namespace, note_id, value, key)
                if time.monotonic() >= deadline:
                    break
            pending = db.execute('SELECT COUNT(*) ' + unindexed, (namespace,)).fetchone()[0]
            words = sorted(terms, key=lambda term: (-self._note_weight(term), term))[:64]
            hashes = [self._note_term(key, namespace, term) for term in words]
            ranked = []
            if hashes:
                marks = ','.join('?' for _ in hashes)
                ranked = db.execute(
                    'SELECT n.id,n.payload FROM code_graph_notes n '
                    'JOIN (SELECT id,SUM(weight) score FROM code_graph_note_terms WHERE scope=? AND term IN (' + marks + ') GROUP BY id) t ON n.id=t.id '
                    'JOIN code_graph_note_index i ON i.scope=n.scope AND i.id=n.id '
                    'WHERE n.scope=? AND (? IS NULL OR i.kind=?) ORDER BY t.score DESC,n.created DESC,n.id LIMIT 64',
                    (namespace, *hashes, namespace, kind, kind)).fetchall()
            recent = db.execute(
                'SELECT n.id,n.payload FROM code_graph_notes n LEFT JOIN code_graph_note_index i ON n.scope=i.scope AND n.id=i.id '
                'WHERE n.scope=? AND (? IS NULL OR i.kind=? OR i.id IS NULL) ORDER BY n.created DESC,n.id LIMIT 64',
                (namespace, kind, kind)).fetchall()
            rows = [dict(self._decode_note(db, namespace, note_id, payload), id=note_id)
                    for note_id, payload in dict(ranked + recent).items()]
            superseded = {row.get('supersedes') for row in rows}
            # Resolve supersession outside the returned search window. Reopen
            # the encrypted successor before using a derived index link.
            for row in rows:
                if row['id'] in superseded:
                    continue
                successor = db.execute(
                    'SELECT n.id,n.payload FROM code_graph_note_index i JOIN code_graph_notes n ON n.scope=i.scope AND n.id=i.id '
                    'WHERE i.scope=? AND i.supersedes=? ORDER BY n.created DESC,n.id LIMIT 1',
                    (namespace, row['id'])).fetchone()
                if successor and self._decode_note(db, namespace, *successor).get('supersedes') == row['id']:
                    superseded.add(row['id'])
            return rows, superseded, pending

        rows, superseded, pending = self.store.tx(read)
        selected = []
        for row in rows:
            row['superseded'] = row['id'] in superseded
            row['supersession_verified'] = row['superseded'] or pending == 0
            row['history_index_pending'] = pending
            row['historical'] = True
            row['review_required'] = not row['supersession_verified'] or any(
                snapshot['manifest'].get(path, {}).get('sha') != blob for path, blob in row.get('sources', {}).items())
            row['same_commit'] = row.get('sha') == snapshot['sha']
            if kind and row['kind'] != kind:
                continue
            matched = terms & history_terms(row.get('content', '') + ' ' + ' '.join(row.get('sources', {})))
            if relevant_only and (row['superseded'] or not matched):
                continue
            row['retrieval_score'] = sum(self._note_weight(term) for term in matched)
            selected.append(row)
        return sorted(selected, key=lambda row: (not row['superseded'], row['retrieval_score']), reverse=True)[:32]

    def measure(self, namespace, operation, duration_ms, output_bytes):
        def write(db):
            self.schema(db)
            db.execute('INSERT INTO code_graph_metrics VALUES(?,?,1,?,?) ON CONFLICT(scope,operation) DO UPDATE SET count=count+1,total_ms=total_ms+excluded.total_ms,output_bytes=output_bytes+excluded.output_bytes',
                       (namespace, operation, duration_ms, output_bytes))
        self.store.tx(write)

    def metrics(self, namespace):
        def read(db):
            self.schema(db)
            return [{'operation': row[0], 'requests': row[1], 'mean_latency_ms': round(row[2] / row[1], 2), 'output_bytes': row[3]}
                    for row in db.execute('SELECT operation,count,total_ms,output_bytes FROM code_graph_metrics WHERE scope=?', (namespace,))]
        return self.store.tx(read)


def snapshot_metadata(snapshot):
    counts = collections.Counter(f['status'] for f in snapshot['fragments'].values())
    pending = max(0, len(snapshot['manifest']) - len(snapshot['fragments']))
    manifest_refresh = snapshot.get('manifest_extractor', EXTRACTOR_VERSION) != EXTRACTOR_VERSION
    discovered = not manifest_refresh and not snapshot.get('tree_frontier') and not snapshot.get('session_subset')
    complete = discovered and not pending and not any(counts[k] for k in ('partial', 'failed', 'unsupported'))
    languages, directories = {}, {}
    for path in snapshot['manifest']:
        for groups, key in ((languages, path.rsplit('.', 1)[-1].lower()), (directories, path.split('/', 1)[0] if '/' in path else '.')):
            values = groups.setdefault(key, [0, 0])
            values[0] += 1
            values[1] += int(path in snapshot['fragments'])
    return {'schema_version': SCHEMA_VERSION, 'repository': snapshot['repository'], 'branch': snapshot['branch'],
            **({'github_host': snapshot['github_host']} if 'github_host' in snapshot else {}),
            'commit_sha': snapshot['sha'], 'expected_files': len(snapshot['manifest']),
            'processed_files': len(snapshot['fragments']), 'file_statuses': dict(counts), 'pending_files': pending,
            'complete': complete, 'processing_complete': discovered and not pending, 'coverage_complete': complete,
            'tree_complete': discovered, 'manifest_refresh_required': manifest_refresh,
            'pending_directories': len(snapshot.get('tree_frontier', [])),
            'coverage_groups': {'columns': ['discovered', 'processed'], 'extension': dict(sorted(languages.items())[:32]),
                                'directory': dict(sorted(directories.items())[:16]), 'directory_groups': len(directories)},
            'retryable_files': sum(f['status'] == 'failed' or f.get('retryable') is True for f in snapshot['fragments'].values()),
            'retryable_unsupported_files': sum(f['status'] == 'unsupported' and f.get('retryable') is True for f in snapshot['fragments'].values()),
            'excluded_files': snapshot.get('excluded_files', 0), 'nodes': None, 'edges': None,
            'unresolved_references': None, 'relationship_status': 'NOT_MEASURED',
            'source_level_only': True, 'runtime_verified': False,
            'limitations': ['Dynamic dispatch and reflection may be unresolved', 'An empty result is not proof of absence',
                            'Processed files are not proof of complete relationship coverage',
                            'Graph links and suggested tests do not establish runtime correctness'],
            'index_metrics': snapshot.get('index_metrics', {}),
            **({'derived_rebuild': snapshot['derived_rebuild']} if snapshot.get('derived_rebuild') else {})}


def snapshot_fingerprint(snapshot):
    fingerprint = identity(snapshot['sha'], EXTRACTOR_VERSION, snapshot.get('manifest_extractor'), snapshot.get('tree_frontier', []),
                    [(p, snapshot['manifest'][p]['sha'], f.get('version'), f['status'], len(f['nodes']), len(f['references']))
                     for p, f in sorted(snapshot['fragments'].items())])
    if 'github_host' in snapshot:
        fingerprint = identity(fingerprint, GitHubOrigins.from_endpoint(snapshot['github_host']).host)
    return identity(fingerprint, snapshot['derived_rebuild']['generation']) if snapshot.get('derived_rebuild') else fingerprint


def index_cursor(namespace, snapshot):
    if snapshot.get('manifest_extractor', EXTRACTOR_VERSION) != EXTRACTOR_VERSION:
        return None
    remaining = sorted(snapshot['manifest'].keys() - snapshot['fragments'].keys())
    frontier = snapshot.get('tree_frontier', [])
    return identity(namespace, snapshot['sha'], *remaining, frontier) if frontier else (
        identity(namespace, snapshot['sha'], *remaining) if remaining else None)


def search_terms(text):
    split = re.sub(r'([a-z0-9])([A-Z])', r'\1 \2', text).replace('_', ' ')
    stop = {'the', 'and', 'for', 'all', 'are', 'this', 'that', 'with', 'from', 'then', 'them', 'its',
            'please', 'fix', 'find', 'examine', 'issues', 'issue', 'problem', 'problems', 'working', 'make', 'can', 'our'}
    return {word for word in re.findall(r'[A-Za-z][A-Za-z0-9]{2,}', split.lower()) if word not in stop}


def history_terms(text):
    generic = {'error', 'failed', 'exception', 'failure', 'errors', 'warnings', 'was', 'when',
               'during', 'line', 'file', 'request', 'src', 'test', 'tests', 'python', 'java'}
    signatures = re.findall(r'(?<!\w)(?:[A-Z][A-Z0-9]+(?:_[A-Z0-9]+)+|[45]\d{2})(?!\w)', text)
    return (search_terms(text) - generic) | {value.lower() for value in signatures}


def near_identifier(query, candidate):
    """A single edit (including an adjacent transposition), bounded by the query length."""
    short, long = sorted((query.casefold(), candidate.casefold()), key=len)
    if len(long) - len(short) > 1:
        return False
    offset = next((i for i, letter in enumerate(short) if letter != long[i]), len(short))
    if offset == len(short):
        return True
    if len(short) != len(long):
        return short[offset:] == long[offset + 1:]
    return (short[offset + 1:] == long[offset + 1:] or
            short[offset:offset + 2] == long[offset:offset + 2][::-1] and short[offset + 2:] == long[offset + 2:])


class Graph:
    def __init__(self, snapshot):
        self.snapshot = snapshot
        self.nodes, self.edges, self.unresolved = {}, [], []
        by_name = collections.defaultdict(list)
        file_nodes = {}
        self._symbols = collections.defaultdict(list)
        python_files = collections.defaultdict(set)
        python_modules = collections.defaultdict(set)
        modules = collections.defaultdict(set)
        declarations = collections.defaultdict(list)
        packages = collections.defaultdict(set)
        for path, fragment in sorted(snapshot['fragments'].items()):
            for original in fragment['nodes']:
                node = dict(original, path=path, repository=snapshot['repository'], commit_sha=snapshot['sha'],
                            blob_sha=snapshot['manifest'][path]['sha'], parser=fragment.get('parser', 'unknown'))
                node['url'] = GitHubOrigins.from_endpoint(snapshot.get('github_host')).web + '/' + snapshot['repository'] + '/blob/' + snapshot['sha'] + '/' + quote(path, safe='/') + '#L' + str(node['line'])
                self.nodes[node['id']] = node
                by_name[node['name']].append(node)
                for label in {node['name'], node['qualified'], path}:
                    if label != path or node['kind'] == 'file':
                        self._symbols[label].append(node)
                package = fragment.get('package', '')
                if package and node['kind'] != 'file':
                    declarations[package + '.' + node['qualified']].append(node)
                    packages[package].add(path)
                if node['kind'] == 'file':
                    file_nodes[path] = node
                    parts = path.rsplit('.', 1)[0].split('/')
                    if path.endswith(('.py', '.pyi')):
                        python_files['/'.join(parts)].add(path)
                        package_parts = parts[:-1] if parts[-1] == '__init__' else parts
                        if parts[-1] == '__init__' and package_parts:
                            python_files['/'.join(package_parts)].add(path)
                        for offset in range(len(package_parts)):
                            python_modules['.'.join(package_parts[offset:])].add(path)
                    for offset in range(len(parts)):
                        modules['.'.join(parts[offset:])].add(path)
            self.edges.extend(edge if 'path' in edge else dict(edge, path=path) for edge in fragment['edges'])
        import_targets = {}
        for path, fragment in snapshot['fragments'].items():
            for imported in fragment['imports']:
                name = imported['name']
                if fragment.get('language') == 'python':
                    # A relative reference must stay in its package. Never fall
                    # back to a similarly named source in a second source root.
                    if name.startswith('.'):
                        target = python_import_target(path, name)
                        targets = python_files.get(target, set())
                        if not targets and target and imported.get('symbol'):
                            targets = python_files.get(target.rpartition('/')[0], set())
                    else:
                        targets = python_modules.get(name, set())
                        if not targets and imported.get('symbol'):
                            targets = python_modules.get(imported['module'], set())
                elif name.startswith('./') or name.startswith('../'):
                    targets = {candidate for candidate in relative_module_paths(path, name) if candidate in file_nodes}
                else:
                    targets = ({n['path'] for n in declarations.get(name, [])} or
                               (packages.get(name[:-2], set()) if name.endswith('.*') else set()) or
                               modules.get(name, set()) or modules.get(name.rpartition('.')[0], set()))
                    if not targets and ('/' in name or name.endswith(('.h', '.hpp'))):
                        candidates = {posixpath.normpath(posixpath.join(posixpath.dirname(path), name)), name}
                        targets = candidates.intersection(file_nodes.keys())
                import_targets[(path, name)] = targets
        imported_paths = {path: set().union(*(import_targets[(path, i['name'])] for i in f['imports'])) if f['imports'] else set()
                          for path, f in snapshot['fragments'].items()}
        # Always resolve against the full current snapshot, including unchanged callers.
        # A changed declaration therefore invalidates old inferred edges automatically.
        for path, fragment in sorted(snapshot['fragments'].items()):
            for original_ref in fragment['references']:
                ref = dict(original_ref, path=path)
                source = self.nodes.get(ref['source'])
                if not source:
                    continue
                target_name = ref['name'].rsplit('.', 1)[-1]
                if ref['relation'].startswith('cmake_'):
                    if ref['relation'] in {'cmake_build_source', 'cmake_includes_build'}:
                        candidate = file_nodes.get(ref['name'])
                        candidates = [candidate] if candidate else []
                    else:
                        # Do not join equally named targets from unrelated native
                        # projects. Included files in the same directory may
                        # augment a single literal declaration.
                        candidates = [n for n in by_name.get(ref['name'], []) if n['kind'] == 'build_target'
                                      and posixpath.dirname(n['path']) == posixpath.dirname(path)]
                    if len(candidates) == 1:
                        self.edges.append(dict(source=ref['source'], target=candidates[0]['id'], relation=ref['relation'],
                                               confidence='INFERRED', path=path, line=ref['line'], method='literal_build_candidate'))
                    else:
                        self.unresolved.append(dict(ref, confidence='AMBIGUOUS' if candidates else 'UNRESOLVED',
                                                    candidates=[n['id'] for n in candidates[:12]]))
                    continue
                if ref['relation'] in {'invokes_bridge', 'binds_handler'}:
                    if ref['relation'] == 'invokes_bridge':
                        candidates = [n for n in by_name.get(target_name, []) if n['kind'] == 'bridge_command'
                                      and n['path'].endswith('/native_bridge.py')]
                        if not candidates:
                            candidates = [n for n in self.nodes.values() if n['kind'] == 'bridge_prefix'
                                          and n['path'].endswith('/native_bridge.py') and target_name.startswith(n['name'])]
                    else:
                        candidates = [n for n in by_name.get(target_name, []) if n['kind'] == 'function'
                                      and n['path'].endswith('.cs') and
                                      (snapshot['fragments'][n['path']].get('package', '') + '.' +
                                       n['qualified'].rpartition('.')[0]).strip('.') == fragment.get('code_behind')]
                    if len(candidates) == 1:
                        self.edges.append(dict(source=ref['source'], target=candidates[0]['id'], relation=ref['relation'],
                                               confidence='INFERRED', path=path, line=ref['line'], method='unique_literal_binding'))
                    else:
                        self.unresolved.append(dict(ref, confidence='AMBIGUOUS' if candidates else 'UNRESOLVED',
                                                    candidates=[n['id'] for n in candidates[:12]]))
                    continue
                aliases = [i for i in fragment['imports'] if i.get('alias') == target_name and i.get('symbol') not in {None, '*'}]
                names = {i['symbol'] for i in aliases} or {target_name}
                candidates = [n for name in names for n in by_name.get(name, []) if n['kind'] in {'function', 'class', 'interface'}]
                if 'default' in names:
                    candidates.extend(n for n in self.nodes.values() if n.get('default_export'))
                receiver = ref.get('receiver')
                if receiver in {'self', 'this', 'cls'}:
                    parent = source['qualified'].rsplit('.', 1)[0]
                    candidates = [n for n in candidates if n['path'] == path and n['qualified'].rsplit('.', 1)[0] == parent]
                elif receiver:
                    namespace_imports = [i for i in fragment['imports'] if i.get('namespace') and receiver in {i.get('alias'), i.get('module'), i['name']}]
                    if fragment.get('language') == 'python':
                        # In 'from . import service as api', api is a module
                        # only when the imported child itself resolves to one.
                        for entry in fragment['imports']:
                            if entry.get('namespace') or entry.get('alias') != receiver:
                                continue
                            name = entry['name']
                            exact = (python_files.get(python_import_target(path, name)) if name.startswith('.')
                                     else python_modules.get(name))
                            if exact:
                                namespace_imports.append(entry)
                    if namespace_imports:
                        allowed = set().union(*(import_targets[(path, i['name'])] for i in namespace_imports))
                        candidates = [n for n in candidates if n['path'] in allowed and '.' not in n['qualified']]
                    else:
                        receiver_names = {i.get('symbol', receiver) for i in fragment['imports'] if i.get('alias') == receiver} or {receiver}
                        classes = [n for name in receiver_names for n in by_name.get(name, []) if n['kind'] in {'class', 'interface'}]
                        classes = [n for n in classes if n['path'] == path or n['path'] in imported_paths[path] or
                                   fragment.get('package') and snapshot['fragments'][n['path']].get('package') == fragment['package']]
                        candidates = [n for n in candidates if any(n['path'] == c['path'] and n['qualified'].startswith(c['qualified'] + '.') for c in classes)]
                else:
                    owners = {'.'.join(source['qualified'].split('.')[:i]) for i in range(1, len(source['qualified'].split('.')) + 1)} | {''}
                    local = [n for n in candidates if n['path'] == path and n['qualified'].rpartition('.')[0] in owners]
                    if local:
                        candidates = local
                    else:
                        candidates = [n for n in candidates if (
                            fragment.get('language') in {'kotlin', 'java'} and fragment.get('package') and
                            snapshot['fragments'][n['path']].get('package') == fragment['package'] and '.' not in n['qualified']) or
                            any(n['path'] in import_targets[(path, i['name'])] and
                                (i.get('alias') == target_name and i.get('symbol') in {n['name'], 'default'} or
                                 i.get('wildcard') or fragment.get('language') not in {'javascript', 'typescript', 'tsx'}
                                 and import_matches(path, i['name'], n['path'], n['name'])) for i in fragment['imports'])]
                if len(candidates) == 1:
                    self.edges.append({'source': ref['source'], 'target': candidates[0]['id'], 'relation': ref['relation'],
                                       'confidence': 'INFERRED', 'path': path, 'line': ref['line'], 'method': 'unique_static_candidate'})
                else:
                    self.unresolved.append(dict(ref, confidence='AMBIGUOUS' if candidates else 'UNRESOLVED',
                                                candidates=[n['id'] for n in candidates[:12]]))
            for imported in fragment['imports']:
                candidates = [file_nodes[p] for p in sorted(import_targets[(path, imported['name'])])]
                if not candidates or len(candidates) > 1:
                    self.unresolved.append({'source': imported['source'], 'name': imported['name'],
                        'path': path, 'line': imported['line'], 'relation': 'imports',
                        'confidence': 'AMBIGUOUS' if candidates else 'UNRESOLVED',
                        'candidate_count': len(candidates), 'candidates': [node['id'] for node in candidates[:12]]})
                if len(candidates) == 1 and candidates[0]['path'] != path:
                    self.edges.append({'source': imported['source'], 'target': candidates[0]['id'], 'relation': 'imports',
                                       'confidence': 'INFERRED', 'path': path, 'line': imported['line'], 'method': 'unique_module_path'})
        self.edges = list({identity(e['source'], e['target'], e['relation'], e.get('line')): e for e in self.edges}.values())
        self._unresolved_by_source = collections.defaultdict(list)
        for reference in self.unresolved:
            self._unresolved_by_source[reference['source']].append(reference)
        self.out, self.incoming = collections.defaultdict(list), collections.defaultdict(list)
        for edge in self.edges:
            if edge['source'] in self.nodes and edge['target'] in self.nodes:
                self.out[edge['source']].append(edge)
                self.incoming[edge['target']].append(edge)

    def metadata(self):
        return dict(snapshot_metadata(self.snapshot), nodes=len(self.nodes), edges=len(self.edges),
                    unresolved_references=len(self.unresolved), relationship_status='MEASURED_SOURCE_RELATIONSHIPS')

    def resolve(self, label):
        if label in self.nodes:
            return [self.nodes[label]]
        return list(self._symbols.get(label, ()))

    def select(self, label):
        matches = self.resolve(label)
        if len(matches) != 1:
            return None, {'status': 'AMBIGUOUS' if matches else 'NOT_FOUND_IN_INDEX', 'candidates': matches[:20]}
        return matches[0], None

    def ranked(self, question, paths=None):
        return self.search_candidates(question, paths)[0]

    def search_candidates(self, question, paths=None):
        terms = search_terms(question)
        aliases = {'pronunciation': {'speech', 'tts', 'lexicon'}, 'speaking': {'speech', 'tts'},
                   'microphone': {'capture', 'recorder'}, 'scrolling': {'scroll', 'anchor'},
                   'repository': {'repo'}, 'map': {'graph'}}
        expanded = set().union(*(aliases.get(term, set()) for term in terms)) if terms else set()
        expanded -= terms
        frequencies = collections.defaultdict(set)
        matches = []
        identifier = question.strip()
        try_symbol = not paths and re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]{4,79}', identifier)
        exact = identifier.lower()
        literal_found = False
        for node in self.nodes.values():
            haystack = (node['qualified'] + ' ' + node['path'] + ' ' + node['excerpt']).lower()
            if try_symbol and not literal_found and exact in haystack:
                literal_found = True
            matched = {term for term in terms | expanded if term in haystack}
            for term in matched:
                frequencies[term].add(node['path'])
            matches.append((node, matched))
        if try_symbol and not literal_found:
            nearby = [node for node in self.nodes.values() if node['kind'] in {'class', 'function', 'interface'}
                      and near_identifier(identifier, node['name'])]
            if nearby:
                return nearby, 'APPROXIMATE_SYMBOL'
        total_files = max(1, len(self.snapshot['fragments']))
        weights = {term: (1 + math.log((total_files + 1) / (len(paths) + 1))) * (0.75 if term in expanded else 1)
                   for term, paths in frequencies.items()}
        requested_paths = set(paths or [])
        scored = []
        prefer_docs = bool(terms & {'documentation', 'document', 'design', 'requirements', 'decision', 'architecture'})
        for node, matched in matches:
            name_terms = search_terms(node['name'] if node['kind'] != 'file' else node['path'].rsplit('/', 1)[-1])
            score = sum(weights[term] * (8 if term in name_terms else 3 if term in node['path'].lower() else 1) for term in matched)
            if (exact in {node['id'].lower(), node['name'].lower(), node['qualified'].lower(), node['path'].lower()} and
                    (node['kind'] != 'documentation' or prefer_docs)):
                score += 1000
            if node['path'] in requested_paths:
                score += 80
            if score:
                if node['path'].endswith(('.md', '.mdx', '.json')) and not prefer_docs:
                    score *= 0.25
                if is_test(node['path']) and 'test' not in terms and 'tests' not in terms:
                    score *= 0.55
                scored.append((score, node))
        ranked = sorted(scored, key=lambda row: (-row[0], row[1]['path'], row[1]['line']))
        # A file with many same-scoring methods must not consume the whole retrieval window.
        counts, first, remainder = collections.Counter(), [], []
        for _, node in ranked:
            counts[node['path']] += 1
            (first if counts[node['path']] <= 3 else remainder).append(node)
        return first + remainder, 'LEXICAL_SYMBOL_AND_PATH' if ranked else 'NO_MATCH'

    def query(self, question, limit=30, depth=1, paths=None):
        ranked, strategy = self.search_candidates(question, paths)
        seeds = [n['id'] for n in ranked[:limit]]
        selected = set(seeds)
        frontier = set(seeds)
        expanded_all = True
        for _ in range(min(depth, 3)):
            if not frontier:
                break
            following = set()
            for key in sorted(frontier):
                for edge in self.out[key] + self.incoming[key]:
                    if edge['relation'] != 'contains':
                        following.update([edge['source'], edge['target']])
            candidates = sorted(following - selected)
            frontier = set(candidates[:max(0, limit * 2 - len(selected))])
            expanded_all &= len(frontier) == len(candidates)
            selected.update(frontier)
        ids = seeds + sorted(selected - set(seeds))
        return {'status': 'FOUND' if ids else 'NOT_FOUND_IN_INDEX', 'nodes': [self.nodes[key] for key in ids], 'total_matches': len(ranked),
                'search_strategy': strategy, 'neighborhood_limited': not expanded_all, 'seeds_limited': len(ranked) > limit,
                'edges': [self.relationship(e) for e in self.edges if e['source'] in selected and e['target'] in selected]}

    def relationship(self, edge):
        # Keep fragment caches revision-independent. Attach origin only for
        # the selected result, against this exact pair of endpoint blobs.
        source, target = self.nodes[edge['source']], self.nodes[edge['target']]
        if source['path'] == target['path']:
            return edge
        return dict(edge, provenance={'commit_sha': self.snapshot['sha'],
            'source_blob_sha': source['blob_sha'], 'target_blob_sha': target['blob_sha'],
            'source_parser': source['parser'], 'target_parser': target['parser'],
            'target_line': target['line'], 'runtime_verified': False})

    def neighbors(self, label, direction='both', relation=None):
        node, error = self.select(label)
        if error:
            return error
        edges = (self.out[node['id']] if direction != 'incoming' else []) + (self.incoming[node['id']] if direction != 'outgoing' else [])
        edges = [e for e in edges if not relation or e['relation'] == relation]
        ids = {node['id']} | {e['source'] for e in edges} | {e['target'] for e in edges}
        unknown = [r for r in self._unresolved_by_source.get(node['id'], ())
                   if not relation or r['relation'] == relation]
        return {'status': 'FOUND', 'nodes': [self.nodes[key] for key in sorted(ids)],
                'edges': [self.relationship(edge) for edge in edges],
                'unresolved': unknown[:20], 'unresolved_count': len(unknown),
                'unresolved_omitted': max(0, len(unknown) - 20)}

    def path(self, source, target, max_hops=6):
        start, error = self.select(source)
        if error:
            return dict(error, endpoint='source')
        finish, error = self.select(target)
        if error:
            return dict(error, endpoint='target')
        queue = collections.deque([(start['id'], [])])
        seen = {start['id']}
        while queue and len(seen) <= 10000:
            current, path = queue.popleft()
            if current == finish['id']:
                return {'status': 'FOUND', 'nodes': [self.nodes[key] for key in [start['id']] + [e['target'] for e in path]],
                        'edges': [self.relationship(edge) for edge in path], 'confidence': 'INFERRED' if any(e['confidence'] != 'EXTRACTED' for e in path) else 'EXTRACTED'}
            if len(path) < max_hops:
                for edge in self.out[current]:
                    if edge['target'] not in seen:
                        seen.add(edge['target'])
                        queue.append((edge['target'], path + [edge]))
        return {'status': 'NO_PATH_IN_INDEX', 'visited_nodes': len(seen), 'hop_limit': max_hops}

    def impact(self, paths, depth=2):
        requested = set(paths)
        seeds = sorted((key for key, n in self.nodes.items() if n['path'] in requested),
                       key=lambda key: (self.nodes[key]['path'], self.nodes[key]['line'], key))
        distances = {key: 0 for key in seeds[:MAX_IMPACT_NODES]}
        frontier = list(distances)
        truncated = len(seeds) > len(frontier)
        # Expand only nodes actually admitted under the cap. An omitted frontier
        # must never become a new traversal root or silently disappear from coverage.
        for step in range(1, min(depth, 6) + 1):
            if truncated or not frontier:
                break
            following = []
            for key in frontier:
                # Reverse dependencies first: callers and affected tests are more
                # useful for impact inspection than unrelated outgoing branches.
                for edges in (self.incoming[key], self.out[key]):
                    for edge in edges:
                        if edge['relation'] == 'contains':
                            continue
                        other = edge['source'] if edge['target'] == key else edge['target']
                        if other in distances or other not in self.nodes:
                            continue
                        if len(distances) >= MAX_IMPACT_NODES:
                            truncated = True
                            break
                        distances[other] = step
                        following.append(other)
                    if truncated:
                        break
                if truncated:
                    break
            frontier = following
        files = {}
        for key, distance in distances.items():
            path = self.nodes[key]['path']
            files[path] = min(distance, files.get(path, distance))
        tests = [{'path': path, 'distance': distance, 'reason': 'Indexed dependency path', 'execution_status': 'NOT_RUN'}
                 for path, distance in sorted(files.items(), key=lambda pair: (pair[1], pair[0])) if is_test(path)]
        return {'paths': [{'path': p, 'distance': d} for p, d in sorted(files.items(), key=lambda pair: (pair[1], pair[0]))],
                'tests': tests, 'unindexed_paths': sorted(requested - {n['path'] for n in self.nodes.values()}),
                'max_depth': depth, 'visited_nodes': len(distances), 'seed_nodes': len(seeds),
                'truncated': truncated, 'confidence': 'SOURCE_CANDIDATES',
                'required_ci_unchanged': True, 'runtime_verified': False}

    def hierarchy(self):
        if not hasattr(self, '_hierarchy'):
            self._hierarchy = summarize(self)
        return self._hierarchy

    def architecture(self):
        dependencies = collections.defaultdict(set)
        for edge in self.edges:
            a, b = self.nodes[edge['source']]['path'], self.nodes[edge['target']]['path']
            if a != b and edge['relation'] != 'contains':
                dependencies[a].add(b)
        undirected = collections.defaultdict(set)
        for a, targets in dependencies.items():
            for b in targets:
                undirected[a].add(b)
                undirected[b].add(a)
        unseen = {n['path'] for n in self.nodes.values()}
        communities = []
        while unseen:
            seed = min(unseen)
            group, pending = set(), [seed]
            while pending:
                item = pending.pop()
                if item not in group:
                    group.add(item)
                    unseen.discard(item)
                    pending.extend(undirected[item] - group)
            communities.append({'id': identity(*sorted(group)), 'name': seed.split('/')[0], 'files': sorted(group), 'method': 'weakly_connected_component'})
        # Iterative DFS avoids recursion on large repositories; cycles are bounded review signals.
        cycles, colors = [], {}
        for start in sorted(dependencies):
            if colors.get(start):
                continue
            stack, trail = [(start, iter(sorted(dependencies[start])))], [start]
            positions = {start: 0}
            colors[start] = 1
            while stack:
                current, neighbors = stack[-1]
                target = next(neighbors, None)
                if target is None:
                    colors[current] = 2
                    stack.pop()
                    positions.pop(trail.pop(), None)
                elif colors.get(target) == 1 and len(cycles) < 100:
                    cycles.append(trail[positions[target]:] + [target])
                elif not colors.get(target):
                    colors[target] = 1
                    positions[target] = len(trail)
                    trail.append(target)
                    stack.append((target, iter(sorted(dependencies[target]))))
        hubs = sorted(({'path': p, 'connections': len(neighbors)} for p, neighbors in undirected.items()), key=lambda n: (-n['connections'], n['path']))[:30]
        return {'communities': sorted(communities, key=lambda n: (-len(n['files']), n['name'])), 'dependency_cycles': cycles,
                'hubs': hubs, 'signals_only': True, 'dependencies': {p: sorted(v) for p, v in sorted(dependencies.items())}}

    def compare(self, previous):
        def nodes(graph):
            return {(n['path'], n['qualified'], n['kind'], n['signature']): n for n in graph.nodes.values()}
        before, after = nodes(previous), nodes(self)
        def edges(graph):
            return {(graph.nodes[e['source']]['path'], graph.nodes[e['source']]['qualified'], e['relation'],
                     graph.nodes[e['target']]['path'], graph.nodes[e['target']]['qualified']) for e in graph.edges}
        old, new = edges(previous), edges(self)
        return {'base_sha': previous.snapshot['sha'], 'head_sha': self.snapshot['sha'],
                'added_symbols': [after[k] for k in sorted(after.keys() - before.keys())][:100],
                'removed_symbols': [before[k] for k in sorted(before.keys() - after.keys())][:100],
                'added_relationships': sorted(new - old)[:100], 'removed_relationships': sorted(old - new)[:100],
                'total_changes': len(after.keys() - before.keys()) + len(before.keys() - after.keys()) + len(new - old) + len(old - new)}

    def diagnose(self, log):
        locations = [(match.group(1).replace('\\', '/'), int(match.group(2))) for pattern in
                     (r'([\w./\\-]+\.(?:py|kt|kts|java|jsx?|tsx?|[cm][jt]s)):(\d+)', r'File "([^"]+)", line (\d+)')
                     for match in list(re.finditer(pattern, log))[:100]]
        rows = []
        for node in self.nodes.values():
            filename = node['path'].split('/')[-1]
            source_locations = [(path, line) for path, line in locations if path == node['path'] or
                                path.endswith('/' + node['path']) or path.split('/')[-1] == filename]
            containing = [(path, line) for path, line in source_locations if node['line'] <= line <= node['end_line']]
            if source_locations:
                if containing:
                    rows.append(dict(node, diagnostic_locations=[{'path': p, 'line': n} for p, n in containing], match_reason='source_line'))
            elif node['path'] in log or filename in log or (len(node['name']) >= 5 and re.search(r'\b' + re.escape(node['name']) + r'\b', log)):
                rows.append(dict(node, diagnostic_locations=[], match_reason='name_candidate'))
        rows.sort(key=lambda n: (n['match_reason'] != 'source_line', n['path'] not in log, n['kind'] == 'file', n['end_line'] - n['line'], n['path'], n['line']))
        return {'status': 'CANDIDATES' if rows else 'NO_MATCH_IN_INDEX', 'nodes': rows[:30],
                'impact': self.impact({n['path'] for n in rows[:10]}, 1), 'root_cause_proven': False}

    def contracts(self, producer, consumer):
        if producer not in self.snapshot['fragments'] or consumer not in self.snapshot['fragments']:
            raise ValueError('Index both explicitly selected contract files first')
        writes = [dict(f, path=producer) for f in self.snapshot['fragments'][producer]['fields'] if f['direction'] in {'writes', 'declares'}]
        reads = [dict(f, path=consumer) for f in self.snapshot['fragments'][consumer]['fields'] if f['direction'] == 'reads']
        available = {f['name'] for f in writes}
        return {'producer': producer, 'consumer': consumer, 'matched_fields': sorted(available & {f['name'] for f in reads}),
                'consumer_fields_without_producer': [f for f in reads if f['name'] not in available],
                'producer_fields': writes, 'consumer_fields': reads, 'confidence': 'CANDIDATE',
                'limitations': ['Literal field comparison; dynamic builders, types and protocol direction require source review']}

    def pr_overlap(self, prs):
        scopes = {row['number']: {item['path'] for item in self.impact(row['files'], 1)['paths']} for row in prs}
        collisions = []
        for i, left in enumerate(prs):
            for right in prs[i + 1:]:
                overlap = scopes[left['number']] & scopes[right['number']]
                if overlap:
                    collisions.append({'left': left['number'], 'right': right['number'], 'related_paths': sorted(overlap)[:30],
                                       'textual_conflict_proven': False})
        ranked = sorted(prs, key=lambda row: (len(scopes[row['number']]), row['number']))
        return {'pull_requests': [dict(row, impacted_files=len(scopes[row['number']])) for row in prs], 'overlaps': collisions,
                'suggested_review_order': [row['number'] for row in ranked], 'order_reason': 'Smaller indexed impact first; inspect overlapping changes together',
                'merge_authorized': False, 'revalidate_after_each_merge': True}

    def wiki(self, limit=30, budget_bytes=16000, *, envelope=None):
        """Render a bounded Docs preview of the canonical paged hierarchy."""
        if type(limit) is not int or not 1 <= limit <= 100 or type(budget_bytes) is not int or not 2048 <= budget_bytes <= 64000:
            raise ValueError('Invalid repository summary bound')
        summary = self.hierarchy()
        metadata = summary['coverage']
        records, total = summary['records'], len(summary['records'])
        dependencies = collections.defaultdict(set)
        for edge in self.edges:
            source, target = self.nodes[edge['source']]['path'], self.nodes[edge['target']]['path']
            if source != target and edge['relation'] != 'contains':
                dependencies[source].add(target)

        def label(value):
            text = re.sub(r'[\x00-\x1f\x7f]', ' ', str(value))
            return re.sub(r'([\\`*_[\]<>])', r'\\\1', text)

        def document(rows, reason):
            omitted = total - len(rows)
            omitted_files = summary['totals'].get('file', 0) - sum(row['kind'] == 'file' for row in rows)
            hierarchy = {'schema': 'repository.hierarchy.v1', 'repository': self.snapshot['repository'],
                         'commit_sha': self.snapshot['sha'], 'extractor_version': EXTRACTOR_VERSION,
                         'entries': rows, 'total_entries': total, 'repository_totals': summary['totals'],
                         'omitted_entries': omitted, 'display_complete': not omitted,
                         'tree_complete': metadata['tree_complete'], 'coverage_complete': metadata['coverage_complete'],
                         'source_level_only': True, 'runtime_verified': False, 'grants_authority': False}
            lines = ['# Repository summary', '', label(self.snapshot['repository']) + ' at `' + self.snapshot['sha'] + '`', '',
                     f"{metadata['expected_files']} known files; {metadata['processed_files']} processed; {metadata['pending_files']} pending.",
                     'Tree discovery: ' + ('complete.' if metadata['tree_complete'] else 'incomplete; undiscovered paths may remain.'),
                     'Source coverage: ' + ('complete for the permitted index.' if metadata['coverage_complete'] else 'incomplete; partial, failed or unread source remains.'),
                     'Summaries describe indexed source, not executed behavior or test results.', '', '## Hierarchy', '']
            # Canonical records already contain counts, memberships and source
            # identities. Reorder their displayed directory tree without
            # inventing another package or build-boundary interpretation.
            children = collections.defaultdict(list)
            for row in rows:
                if row['kind'] in {'directory', 'file'}:
                    children[row['parent_id']].append(row)
            pending = [(row, 0) for row in reversed(children[None])]
            while pending:
                row, depth = pending.pop()
                pending.extend((child, depth + 1) for child in reversed(children[row['id']]))
                if row['kind'] == 'directory':
                    lines += ['', '#' * min(depth + 2, 6) + ' ' + label(row['path']), '',
                              f"{row['file_count']} files; {row['symbol_count']} observed symbols; " +
                              ', '.join(f'{count} {status}' for status, count in sorted(row['file_statuses'].items())) + '.']
                else:
                    provenance = row['source']
                    lines.append('- [' + label(row['path'].rsplit('/', 1)[-1]) + '](' + provenance['url'] + '): ' +
                                 row['status'] + '; blob `' + provenance['blob_sha'] + '`; ' +
                                 str(row['symbol_count']) + ' observed symbols')
            containers = [row for row in rows if row['kind'] in {'module', 'package'}]
            if containers:
                lines += ['', '## Build and package summaries', '',
                          'Build boundaries are source candidates. Package membership retains its recorded basis; neither grants execution authority.']
                for row in containers:
                    name = row['path'] if row['kind'] == 'module' else row['name']
                    basis = row['confidence'] if row['kind'] == 'module' else row['basis']
                    lines += ['', '### ' + row['kind'].title() + ' ' + label(name), '',
                              f"{row['file_count']} files; {row['symbol_count']} observed symbols; " + basis + '.']
                    sources = row.get('boundary_sources', row.get('source_samples', []))
                    for item in sources:
                        lines.append('- [' + label(item['path']) + '](' + item['url'] + '), blob `' + item['blob_sha'] + '`')
            if omitted:
                lines += ['', f'{omitted} hierarchy entries omitted ({reason}), including {omitted_files} file entries. '
                          'Counts cover the known manifest; use the hierarchy action for complete bounded pages.']
            sampled = any(row.get('omitted_symbols', 0) or row.get('omitted_sources', 0) or row.get('omitted_evidence', 0) for row in rows)
            if sampled:
                lines += ['', 'Symbol, package-source or relationship samples are bounded; their exact omission counts remain in the hierarchy records.']
            selected = {row['path'] for row in rows if row['kind'] == 'file'}
            links = [(source, target) for source in sorted(selected)
                     for target in sorted(dependencies[source] & selected)][:12]
            omitted_links = sum(len(targets) for targets in dependencies.values()) - len(links)
            if links:
                names = sorted({path for pair in links for path in pair})
                lines += ['', '## Selected indexed dependencies', '', 'Up to 12 source relationships among displayed files.', '', '```mermaid', 'flowchart TD']
                for index, path in enumerate(names):
                    safe = path.replace('"', '').replace('\n', '').replace('\r', '').replace('`', '')
                    lines.append(f'  n{index}["{safe}"]')
                lines.extend(f'  n{names.index(source)} --> n{names.index(target)}' for source, target in links)
                lines.append('```')
            return dict(envelope or {}, hierarchy=hierarchy, markdown='\n'.join(lines) + '\n',
                        partial_document=bool(omitted or omitted_links) or sampled or not metadata['coverage_complete'],
                        omitted_file_entries=omitted_files, hierarchy_action='hierarchy',
                        omitted_dependency_paths=omitted_links,
                        summary_limit_reason=reason if omitted else None)

        rows, reason = [], 'entry limit'
        result = document(rows, reason)
        if len(encoded(result).encode()) > budget_bytes:
            return dict(envelope or {}, status='SUMMARY_BUDGET_TOO_SMALL', partial_document=True,
                        minimum_budget_bytes=len(encoded(result).encode()), next_action='wiki', hierarchy_action='hierarchy')
        for row in records:
            if len(rows) >= limit:
                break
            candidate = document(rows + [row], reason)
            if len(encoded(candidate).encode()) > budget_bytes:
                result = document(rows, 'byte limit')
                break
            rows.append(row)
            result = candidate
        return result


def is_test(path):
    return bool(re.search(r'(^|/)(tests?|androidTest|testHost)/|(^|/)(test_|Test)|(?:Test|Tests|Spec)\.|\.(?:test|spec)\.|_test\.(?:c|cc|cpp|cxx)$', path))


def python_import_target(source_path, imported):
    levels = len(imported) - len(imported.lstrip('.'))
    package = source_path.split('/')[:-1]
    if levels > len(package):
        return None
    return '/'.join(package[:len(package) - levels + 1] + imported.lstrip('.').split('.'))


def relative_module_paths(source_path, imported):
    target = posixpath.normpath(posixpath.join(posixpath.dirname(source_path), imported))
    if target == '..' or target.startswith(('../', '/')):
        return ()
    extensions = ('.js', '.jsx', '.mjs', '.cjs', '.ts', '.tsx', '.mts', '.cts')
    if target.endswith(extensions):
        if source_path.endswith(('.ts', '.tsx', '.mts', '.cts')) and target.endswith(('.mjs', '.cjs')):
            return (target, target[:-2] + 'ts')
        if source_path.endswith(('.ts', '.tsx', '.mts', '.cts')) and target.endswith(('.js', '.jsx')):
            stem = target.rsplit('.', 1)[0]
            return (target, stem + '.ts', stem + '.tsx')
        return (target,)
    return tuple(base + extension for base in (target, target + '/index') for extension in extensions)


def import_matches(source_path, imported, target_path, symbol=None):
    module = target_path.rsplit('.', 1)[0]
    if imported.startswith('.') and not imported.startswith(('./', '../')):
        target = python_import_target(source_path, imported)
        if not target:
            return False
        parent, _, name = target.rpartition('/')
        return module in {target, target + '/__init__'} or module in {parent, parent + '/__init__'} and (symbol is None or name == symbol)
    if imported.startswith('./') or imported.startswith('../'):
        return target_path in relative_module_paths(source_path, imported)
    dotted = module.replace('/', '.')
    if dotted == imported or dotted.endswith('.' + imported):
        return True
    # Python imports can name a symbol inside a module; Kotlin imports name the type/file.
    parent, separator, name = imported.rpartition('.')
    return bool(separator and (dotted == parent or dotted.endswith('.' + parent)) and (symbol is None or name == symbol))


def bounded(value, maximum=16000):
    """Retain valid JSON and explicit omission metadata; no truncated JSON strings."""
    original = len(encoded(value).encode())
    if original <= maximum:
        return value
    result = json.loads(encoded(value))
    result['truncated'] = True
    result['unbounded_bytes'] = original
    origin = value.get('execution_verified') is False and isinstance(value.get('build'), dict)
    origin_records = {'build', 'observation', 'declaration', 'generated_origin', 'runtime_coverage'} if origin else set()
    origin_identities = {'symbol', 'path', 'task', 'task_type'} if origin else set()
    # Drop from the largest list/text recursively, retaining identities and confidence.
    while len(encoded(result).encode()) > maximum:
        candidates = []
        def visit(item):
            if isinstance(item, dict):
                for key, child in item.items():
                    if isinstance(child, list) and child:
                        candidates.append((len(encoded(child)), item, key, 'list'))
                    elif isinstance(child, dict) and len(child) > 1 and key not in {'graph', 'retrieval', 'compiler_impact', 'compiler_hierarchy', 'compiler_runtime'} | origin_records:
                        candidates.append((len(encoded(child)), item, key, 'dict'))
                    elif isinstance(child, str) and len(child) > 400 and key not in {'id', 'url'} | origin_identities:
                        candidates.append((len(child), item, key, 'text'))
                    else:
                        visit(child)
            elif isinstance(item, list):
                for child in item:
                    visit(child)
        visit(result)
        if not candidates:
            metadata = value.get('graph', {})
            compact = {'status': 'RESULT_EXCEEDS_BUDGET', 'truncated': True, 'unbounded_bytes': original,
                       'graph': {k: metadata[k] for k in ('schema_version', 'repository', 'branch', 'commit_sha') if k in metadata}}
            if origin:
                compact.update({key: value[key] for key in ('build', 'observation', 'execution_verified',
                               'runtime_receiver', 'input_observation') if key in value})
                compact['origin_status'] = value['status']
                compact['omitted_by_output_budget'] = True
            for key in ('compiler_impact', 'compiler_hierarchy', 'compiler_runtime'):
                compiler = value.get(key)
                if isinstance(compiler, dict):
                    compact[key] = {field: compiler[field] for field in ('status', 'confidence', 'reason', 'source_sha',
                        'artifact_id', 'artifact_sha256', 'analyzed_sha', 'tree_sha', 'index_schema', 'run_id', 'run_attempt',
                        'runtime_receiver', 'test_execution', 'input_observation') if field in compiler}
                    compact[key].update(truncated=True, omitted_by_output_budget=True)
            return compact
        _, owner, key, kind = max(candidates, key=lambda row: row[0])
        if kind == 'list':
            owner[key] = owner[key][:len(owner[key]) // 2]
            if origin and key in {'inputs', 'lines'}:
                owner.update(truncated=True, omitted_by_output_budget=True)
        elif kind == 'dict':
            owner[key] = dict(list(owner[key].items())[:len(owner[key]) // 2])
        else:
            owner[key] = owner[key][:max(400, len(owner[key]) // 2)]
    # Edges without displayed endpoints cannot be rendered as an intact subgraph.
    if 'nodes' in result and 'edges' in result:
        ids = {n['id'] for n in result['nodes']}
        result['edges'] = [e for e in result['edges'] if e['source'] in ids and e['target'] in ids]
    return result
