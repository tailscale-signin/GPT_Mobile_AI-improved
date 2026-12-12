"""Explicit replacement guards for corrupt, disposable graph checkpoints.

The encrypted engineering journal, notes and execution evidence are not repair
inputs. A recovery uses freshly authorized Git source and never creates a key.
"""
import hashlib
import json
import re
import zlib

from cryptography.exceptions import InvalidTag

from v14.engineering_crypto import EngineeringCipher
from . import SCHEMA_VERSION, EXTRACTOR_VERSION
from . import fragments
from .index_errors import IndexFailure


INTEGRITY_ERRORS = (InvalidTag, ValueError, TypeError, KeyError, AttributeError, zlib.error)


def source_entries(entries, *, recursive):
    """Accept only unambiguous Git tree identities from an exact-tree read."""
    if not isinstance(entries, list):
        raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
    paths = set()
    modes = {('blob', '100644'), ('blob', '100755'), ('blob', '120000'), ('tree', '040000'), ('commit', '160000')}
    for item in entries:
        if not isinstance(item, dict):
            raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
        path, kind, mode, sha = (item.get(key) for key in ('path', 'type', 'mode', 'sha'))
        if (not isinstance(path, str) or not path or path.startswith('/') or '\\' in path or
                any(part in {'', '.', '..'} for part in path.split('/')) or
                any(ord(ch) < 32 or ord(ch) == 127 for ch in path) or path in paths or
                not recursive and '/' in path or
                not isinstance(sha, str) or not re.fullmatch('[a-f0-9]{40}', sha) or
                not isinstance(kind, str) or not isinstance(mode, str) or (kind, mode) not in modes):
            raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
        if item['type'] == 'blob' and (type(item.get('size')) is not int or item['size'] < 0):
            raise IndexFailure('INDEX_REBUILD_SOURCE_INVALID')
        paths.add(path)
    return entries


def _row(db, table, namespace, revision, maximum):
    # Bound ciphertext before fetching it. A damaged oversized record needs
    # offline inspection, not an unbounded in-process recovery allocation.
    size = db.execute('SELECT length(CAST(payload AS BLOB)) FROM ' + table + ' WHERE scope=? AND sha=?',
                      (namespace, revision)).fetchone()
    if size is None:
        return None
    if type(size[0]) is not int or not 0 <= size[0] <= maximum * 2:
        raise IndexFailure('INDEX_STORAGE_CAPACITY')
    row = db.execute('SELECT updated,payload FROM ' + table + ' WHERE scope=? AND sha=?',
                     (namespace, revision)).fetchone()
    if not isinstance(row[1], str):
        raise IndexFailure('INDEX_STORAGE_INTEGRITY')
    return row[0], row[1]


def _state(db, namespace, revision, maximum):
    root = _row(db, 'code_graph_snapshots', namespace, revision, maximum)
    summary = _row(db, 'code_graph_snapshot_summaries', namespace, revision, maximum)
    digest = hashlib.sha256()
    for row in (root, summary):
        if row is None:
            digest.update(b'absent\0')
        else:
            stamp = json.dumps(row[0], allow_nan=False).encode()
            digest.update(len(stamp).to_bytes(8, 'big') + stamp)
            digest.update(hashlib.sha256(row[1].encode()).digest())
    # A second revision can own the same fragment. Bind its exact observed
    # bytes too, so even a fragment-only writer cannot race the replacement.
    # Inspect total stored lengths before loading any fragment ciphertext.
    join = (' FROM code_graph_fragment_refs r LEFT JOIN code_graph_fragments f '
            'ON f.scope=r.scope AND f.digest=r.digest WHERE r.scope=? AND r.sha=?')
    count, size = db.execute('SELECT count(*),coalesce(sum(length(CAST(r.digest AS BLOB)) + '
                            'coalesce(length(CAST(f.byte_length AS BLOB)),0) + '
                            'coalesce(length(CAST(f.payload AS BLOB)),0)),0)' + join,
                            (namespace, revision)).fetchone()
    if count > maximum // 32 or size > maximum * 2:
        raise IndexFailure('INDEX_STORAGE_CAPACITY')
    for key, length, payload in db.execute('SELECT r.digest,f.byte_length,f.payload' + join + ' ORDER BY r.digest',
                                          (namespace, revision)):
        for value in (key, length, payload):
            raw = value.encode() if isinstance(value, str) else value if isinstance(value, bytes) else json.dumps(value).encode()
            digest.update(type(value).__name__.encode() + b'\0' + len(raw).to_bytes(8, 'big') + hashlib.sha256(raw).digest())
    return root, summary, digest.hexdigest()


def _authenticates(reader, identity, payload):
    try:
        reader.decrypt(identity, payload)
        return True
    except INTEGRITY_ERRORS:
        return False


def checkpoint(db, namespace, revision, maximum):
    """Capture a loaded repair checkpoint inside its original read transaction."""
    _, _, generation = _state(db, namespace, revision, maximum)
    return {'generation': generation, 'key_digest': hashlib.sha256(EngineeringCipher.key(db)).hexdigest()}


def _summary(reader, namespace, revision, payload, snapshot):
    from .engine import index_cursor, snapshot_fingerprint, snapshot_metadata
    value = json.loads(reader.decrypt('graph-summary:' + namespace + ':' + revision, payload))
    if not isinstance(value, dict) or type(value.get('extractor_version')) is not int:
        raise IndexFailure('INDEX_STORAGE_INTEGRITY')
    if value['extractor_version'] > EXTRACTOR_VERSION:
        raise IndexFailure('INDEX_REBUILD_SCHEMA_UNSUPPORTED')
    if value['extractor_version'] != EXTRACTOR_VERSION:
        return  # Ordinary version migration owns older summaries.
    graph = value.get('graph')
    if (not isinstance(graph, dict) or graph.get('commit_sha') != revision or
            type(graph.get('schema_version')) is not int or type(value.get('has_more')) is not bool):
        raise IndexFailure('INDEX_STORAGE_INTEGRITY')
    if type(graph.get('schema_version')) is int and graph['schema_version'] > SCHEMA_VERSION:
        raise IndexFailure('INDEX_REBUILD_SCHEMA_UNSUPPORTED')
    if snapshot is not None:
        current = dict(snapshot, fragments={p: f for p, f in snapshot['fragments'].items()
                                            if f.get('version') == EXTRACTOR_VERSION})
        expected = snapshot_metadata(current)
        cursor = index_cursor(namespace, current)
        if (any(graph.get(key) != expected[key] for key in ('repository', 'branch', 'commit_sha', 'schema_version',
                                                           'expected_files', 'processed_files', 'processing_complete',
                                                           'coverage_complete', 'pending_files')) or
                value.get('snapshot_fingerprint') != snapshot_fingerprint(current) or
                value.get('index_cursor') != cursor or
                value['has_more'] != (bool(cursor) or current.get('manifest_extractor', EXTRACTOR_VERSION) != EXTRACTOR_VERSION)):
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')


def prepare(store, namespace, revision, maximum):
    """Observe actual corruption and a still-verifiable key in one transaction."""
    def inspect(db):
        store.schema(db)
        # Neither a missing key nor an empty graph permits key replacement.
        try:
            key = EngineeringCipher.key(db)
            reader = EngineeringCipher.records(db)
        except (ValueError, OSError) as error:
            raise IndexFailure('INDEX_REBUILD_KEY_UNVERIFIED') from error
        root, summary, generation = _state(db, namespace, revision, maximum)
        if root is None:
            raise IndexFailure('INDEX_REBUILD_NOT_REQUIRED')
        witnessed = _authenticates(reader, 'graph:' + namespace + ':' + revision, root[1])
        corrupt = False
        snapshot = None
        try:
            value = store._decode_root(db, namespace, revision, root[1])
            storage_version = value.get('storage_version')
            if storage_version not in (None, 2):
                raise IndexFailure('INDEX_REBUILD_SCHEMA_UNSUPPORTED')
            metadata = value.get('snapshot') if storage_version == 2 else value
            if not isinstance(metadata, dict) or metadata.get('sha') != revision:
                raise IndexFailure('INDEX_STORAGE_INTEGRITY')
            schema = metadata.get('schema_version')
            extractor = metadata.get('manifest_extractor', EXTRACTOR_VERSION)
            if ((type(schema) is int and schema != SCHEMA_VERSION) or
                    type(extractor) is int and extractor > EXTRACTOR_VERSION):
                raise IndexFailure('INDEX_REBUILD_SCHEMA_UNSUPPORTED')
            if type(schema) is not int or schema != SCHEMA_VERSION or type(extractor) is not int or extractor < 1:
                raise IndexFailure('INDEX_STORAGE_INTEGRITY')
            if storage_version == 2:
                snapshot = fragments.load(db, namespace, revision, value, maximum)
            elif not isinstance(metadata.get('manifest'), dict) or not isinstance(metadata.get('fragments'), dict):
                raise IndexFailure('INDEX_STORAGE_INTEGRITY')
            else:
                snapshot = metadata
        except IndexFailure as error:
            if error.code != 'INDEX_STORAGE_INTEGRITY':
                raise
            corrupt = True
        except INTEGRITY_ERRORS:
            corrupt = True
        if summary is not None:
            witnessed |= _authenticates(reader, 'graph-summary:' + namespace + ':' + revision, summary[1])
            try:
                _summary(reader, namespace, revision, summary[1], snapshot)
            except IndexFailure as error:
                if error.code != 'INDEX_STORAGE_INTEGRITY':
                    raise
                corrupt = True
            except INTEGRITY_ERRORS:
                corrupt = True
        if not corrupt:
            raise IndexFailure('INDEX_REBUILD_NOT_REQUIRED')
        if not witnessed:
            # A healthy sibling can distinguish an isolated corrupt root from
            # a replaced/wrong key. Never inspect private engineering evidence.
            candidates = db.execute('SELECT r.digest,f.payload FROM code_graph_fragment_refs r '
                                    'JOIN code_graph_fragments f ON f.scope=r.scope AND f.digest=r.digest '
                                    'WHERE r.scope=? AND r.sha=? AND length(CAST(f.payload AS BLOB))<=? '
                                    'ORDER BY r.digest LIMIT 4', (namespace, revision, maximum * 2))
            for identity, payload in candidates:
                if _authenticates(reader, 'graph-fragment:' + namespace + ':' + identity, payload):
                    witnessed = True
                    break
        if not witnessed:
            raise IndexFailure('INDEX_REBUILD_KEY_UNVERIFIED')
        return {'generation': generation, 'key_digest': hashlib.sha256(key).hexdigest()}
    return store.store.tx(inspect)


def require_unchanged(db, namespace, revision, expected, maximum):
    """The caller holds the same write transaction as the replacement."""
    _, _, generation = _state(db, namespace, revision, maximum)
    if generation != expected['generation']:
        raise IndexFailure('INDEX_REBUILD_CHANGED')
    require_key(db, expected)


def require_key(db, expected):
    try:
        current = hashlib.sha256(EngineeringCipher.key(db)).hexdigest()
    except (ValueError, OSError) as error:
        raise IndexFailure('INDEX_REBUILD_KEY_UNVERIFIED') from error
    if current != expected['key_digest']:
        raise IndexFailure('INDEX_REBUILD_KEY_UNVERIFIED')
