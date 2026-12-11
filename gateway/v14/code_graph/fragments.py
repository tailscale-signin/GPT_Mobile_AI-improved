"""Atomic encrypted fragment storage behind the existing revision snapshot API.

The encrypted root owns path/blob/parser identities and the exact fragment
digests. SQLite rows contain opaque keys only. Legacy roots remain readable;
their next successful save migrates them in the same checkpoint transaction.
"""
import base64
import hashlib
import json
import zlib

from v14.engineering_crypto import EngineeringCipher
from .extract import identity, compact_fragment
from .index_errors import IndexFailure


def encoded(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'))


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS code_graph_fragments ('
               'scope TEXT NOT NULL, digest TEXT NOT NULL, byte_length INTEGER NOT NULL, payload TEXT NOT NULL, '
               'PRIMARY KEY(scope,digest))')
    db.execute('CREATE TABLE IF NOT EXISTS code_graph_fragment_refs ('
               'scope TEXT NOT NULL, sha TEXT NOT NULL, digest TEXT NOT NULL, PRIMARY KEY(scope,sha,digest))')
    db.execute('CREATE INDEX IF NOT EXISTS code_graph_fragment_owners ON code_graph_fragment_refs(scope,digest)')


def packed(raw):
    return encoded({'compression': 'zlib', 'data': base64.b64encode(zlib.compress(raw)).decode()})


def unpack(value, maximum):
    if value.get('compression') != 'zlib':
        raise IndexFailure('INDEX_STORAGE_INTEGRITY')
    try:
        decoder = zlib.decompressobj()
        raw = decoder.decompress(base64.b64decode(value['data'], validate=True), maximum + 1)
        if len(raw) > maximum or not decoder.eof or decoder.unused_data:
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        return raw
    except (ValueError, KeyError, TypeError, zlib.error) as error:
        raise IndexFailure('INDEX_STORAGE_INTEGRITY') from error


def save(db, namespace, snapshot, maximum):
    """Insert only new immutable fragments; caller commits root and summary too."""
    schema(db)
    existing = dict(db.execute('SELECT digest,byte_length FROM code_graph_fragments WHERE scope=?', (namespace,)))
    metadata = {key: value for key, value in snapshot.items() if key != 'fragments'}
    descriptors = {}
    total = len(encoded(metadata).encode()) + len(',"fragments":{}')
    inserted, written = 0, 0
    writer = None
    for path, fragment in snapshot['fragments'].items():
        if path not in snapshot['manifest']:
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        compact_fragment(fragment)
        raw = encoded(fragment).encode()
        total += len(raw) + len(encoded(path).encode()) + 2
        if total > maximum:
            raise IndexFailure('INDEX_STORAGE_CAPACITY')
        sha256 = hashlib.sha256(raw).hexdigest()
        key = identity('graph-fragment-v2', path, snapshot['manifest'][path]['sha'], fragment.get('version'), sha256)
        descriptors[path] = {'digest': key, 'sha256': sha256, 'bytes': len(raw)}
        if key in existing:
            if existing[key] != len(raw):
                raise IndexFailure('INDEX_STORAGE_INTEGRITY')
            continue
        if writer is None:
            writer = EngineeringCipher.records(db, create=True)
        payload = writer.encrypt('graph-fragment:' + namespace + ':' + key, packed(raw))
        db.execute('INSERT INTO code_graph_fragments VALUES(?,?,?,?)', (namespace, key, len(raw), payload))
        existing[key] = len(raw)
        inserted += 1
        written += len(payload.encode())
    root = {'storage_version': 2, 'snapshot': metadata, 'fragment_refs': descriptors}
    raw_root = encoded(root).encode()
    if len(raw_root) > maximum:
        raise IndexFailure('INDEX_STORAGE_CAPACITY')
    prior = {row[0] for row in db.execute('SELECT digest FROM code_graph_fragment_refs WHERE scope=? AND sha=?',
                                        (namespace, snapshot['sha']))}
    current = {row['digest'] for row in descriptors.values()}
    db.executemany('DELETE FROM code_graph_fragment_refs WHERE scope=? AND sha=? AND digest=?',
                   [(namespace, snapshot['sha'], key) for key in prior - current])
    db.executemany('INSERT INTO code_graph_fragment_refs VALUES(?,?,?)',
                   [(namespace, snapshot['sha'], key) for key in current - prior])
    return packed(raw_root), {'format': 'ENCRYPTED_FRAGMENTS_V2', 'inserted_fragments': inserted,
                              'reused_fragments': len(descriptors) - inserted, 'fragment_write_bytes': written,
                              'root_bytes': len(raw_root), 'logical_bytes': total}


def load(db, namespace, revision, root, maximum):
    metadata, descriptors = root.get('snapshot'), root.get('fragment_refs')
    if (root.get('storage_version') != 2 or not isinstance(metadata, dict) or metadata.get('sha') != revision
            or not isinstance(descriptors, dict) or not isinstance(metadata.get('manifest'), dict)):
        raise IndexFailure('INDEX_STORAGE_INTEGRITY')
    total = len(encoded(metadata).encode()) + len(',"fragments":{}')
    paths = {}
    for path, descriptor in descriptors.items():
        if (path not in metadata['manifest'] or not isinstance(descriptor, dict)
                or type(descriptor.get('bytes')) is not int or not 0 <= descriptor['bytes'] <= maximum):
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        total += descriptor['bytes'] + len(encoded(path).encode()) + 2
        if total > maximum:
            raise IndexFailure('INDEX_STORAGE_CAPACITY')
        key = descriptor.get('digest')
        if not isinstance(key, str) or key in paths:
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        paths[key] = path
    # The encrypted root owns the expected digest set. Iterate the single
    # indexed join one row at a time so encrypted payloads stay bounded.
    fragments = {}
    reader = EngineeringCipher.records(db) if paths else None
    rows = db.execute('SELECT r.digest,f.byte_length,f.payload FROM code_graph_fragment_refs r '
                      'JOIN code_graph_fragments f ON f.scope=r.scope AND f.digest=r.digest '
                      'WHERE r.scope=? AND r.sha=?', (namespace, revision))
    for key, size, payload in rows:
        path = paths.pop(key, None)
        if path is None or size != descriptors[path]['bytes']:
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        descriptor = descriptors[path]
        envelope = json.loads(reader.decrypt('graph-fragment:' + namespace + ':' + key, payload))
        raw = unpack(envelope, descriptor['bytes'])
        if len(raw) != descriptor['bytes'] or hashlib.sha256(raw).hexdigest() != descriptor.get('sha256'):
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        fragment = json.loads(raw)
        if (not isinstance(fragment, dict) or
                identity('graph-fragment-v2', path, metadata['manifest'][path]['sha'], fragment.get('version'), descriptor['sha256']) != key):
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        fragments[path] = fragment
    if paths:
        raise IndexFailure('INDEX_STORAGE_INTEGRITY')
    # Keep the root's source order independent of the SQLite query plan.
    return dict(metadata, fragments={path: fragments[path] for path in descriptors})


def collect(db):
    # The same transaction removed old roots. A fragment survives while any
    # retained revision owns it, including a file deleted and later restored.
    db.execute('DELETE FROM code_graph_fragment_refs WHERE (scope,sha) NOT IN (SELECT scope,sha FROM code_graph_snapshots)')
    db.execute('DELETE FROM code_graph_fragments WHERE NOT EXISTS ('
               'SELECT 1 FROM code_graph_fragment_refs r WHERE r.scope=code_graph_fragments.scope AND r.digest=code_graph_fragments.digest)')
