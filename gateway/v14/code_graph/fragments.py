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
from v14.inference_resources import host_memory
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


# The original bound still applies to each root, fragment and the encrypted
# footprint of an expanded revision. Large repositories may decode more
# independently authenticated rows when the host can actually hold them.
LARGE_MANIFEST = 4096
MAX_EXPANDED_BYTES = 384 * 1024 * 1024
DECODE_HEADROOM_FACTOR = 10


def expanded_budget(maximum, files, required):
    if files < LARGE_MANIFEST or required > min(maximum * 3, MAX_EXPANDED_BYTES):
        raise IndexFailure('INDEX_STORAGE_CAPACITY')
    measured = host_memory()
    available = max(0, measured['available_bytes'] - measured['reserve_bytes']) if measured else 0
    limit = min(maximum * 3, MAX_EXPANDED_BYTES, available // DECODE_HEADROOM_FACTOR)
    if required > limit:
        raise IndexFailure('INDEX_MEMORY_PRESSURE', needed_bytes=required * DECODE_HEADROOM_FACTOR)
    return limit


def save(db, namespace, snapshot, maximum, retained=None, *, replace_existing=False):
    """Reuse authenticated fragments; explicit repair can replace fresh matches."""
    schema(db)
    existing = {key: (size, stored) for key, size, stored in db.execute(
        'SELECT digest,byte_length,length(CAST(payload AS BLOB)) FROM code_graph_fragments WHERE scope=?', (namespace,))}
    metadata = {key: value for key, value in snapshot.items() if key != 'fragments'}
    descriptors = {}
    total = len(encoded(metadata).encode()) + len(',"fragments":{}')
    limit = maximum
    stored_bytes = 0
    inserted, replaced, written = 0, 0, 0
    writer = None
    for path, fragment in snapshot['fragments'].items():
        if path not in snapshot['manifest']:
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        blob = snapshot['manifest'][path]['sha']
        authenticated = retained.get(path) if retained else None
        reusable = (authenticated is not None and authenticated[0] is fragment and authenticated[1] == blob
                    and authenticated[2]['digest'] in existing)
        if reusable:
            descriptor = authenticated[2]
        else:
            compact_fragment(fragment)
            raw = encoded(fragment).encode()
            sha256 = hashlib.sha256(raw).hexdigest()
            key = identity('graph-fragment-v2', path, blob, fragment.get('version'), sha256)
            descriptor = {'digest': key, 'sha256': sha256, 'bytes': len(raw)}
        key, length = descriptor['digest'], descriptor['bytes']
        descriptors[path] = descriptor
        total += length + len(encoded(path).encode()) + 2
        if length > maximum:
            raise IndexFailure('INDEX_STORAGE_CAPACITY')
        if total > limit:
            limit = expanded_budget(maximum, len(snapshot['manifest']), total)
        if key in existing and (not replace_existing or reusable):
            size, stored = existing[key]
            if size != length:
                raise IndexFailure('INDEX_STORAGE_INTEGRITY')
            stored_bytes += stored
            continue
        if writer is None:
            writer = EngineeringCipher.records(db, create=True)
        payload = writer.encrypt('graph-fragment:' + namespace + ':' + key, packed(raw))
        db.execute('INSERT INTO code_graph_fragments VALUES(?,?,?,?) '
                   'ON CONFLICT(scope,digest) DO UPDATE SET byte_length=excluded.byte_length,payload=excluded.payload',
                   (namespace, key, len(raw), payload))
        replaced += int(key in existing)
        inserted += int(key not in existing)
        existing[key] = len(raw), len(payload)
        stored_bytes += len(payload)
        written += len(payload.encode())
    root = {'storage_version': 2, 'snapshot': metadata, 'fragment_refs': descriptors}
    raw_root = encoded(root).encode()
    if len(raw_root) > maximum or (total > maximum and stored_bytes + len(raw_root) > maximum):
        raise IndexFailure('INDEX_STORAGE_CAPACITY')
    prior = {row[0] for row in db.execute('SELECT digest FROM code_graph_fragment_refs WHERE scope=? AND sha=?',
                                        (namespace, snapshot['sha']))}
    current = {row['digest'] for row in descriptors.values()}
    db.executemany('DELETE FROM code_graph_fragment_refs WHERE scope=? AND sha=? AND digest=?',
                   [(namespace, snapshot['sha'], key) for key in prior - current])
    db.executemany('INSERT INTO code_graph_fragment_refs VALUES(?,?,?)',
                   [(namespace, snapshot['sha'], key) for key in current - prior])
    return packed(raw_root), {'format': 'ENCRYPTED_FRAGMENTS_V2', 'inserted_fragments': inserted,
                              'replaced_fragments': replaced, 'reused_fragments': len(descriptors) - inserted - replaced, 'fragment_write_bytes': written,
                              'root_bytes': len(raw_root), 'logical_bytes': total, 'encrypted_fragment_bytes': stored_bytes}


def load(db, namespace, revision, root, maximum, retained=None):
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
        key = descriptor.get('digest')
        if not isinstance(key, str) or key in paths:
            raise IndexFailure('INDEX_STORAGE_INTEGRITY')
        paths[key] = path
    if total > maximum:
        expanded_budget(maximum, len(metadata['manifest']), total)
    # The encrypted root owns the expected digest set. Iterate the single
    # indexed join one row at a time so encrypted payloads stay bounded.
    fragments = {}
    reader = EngineeringCipher.records(db) if paths else None
    rows = db.execute('SELECT r.digest,f.byte_length,f.payload FROM code_graph_fragment_refs r '
                      'JOIN code_graph_fragments f ON f.scope=r.scope AND f.digest=r.digest '
                      'WHERE r.scope=? AND r.sha=?', (namespace, revision))
    stored_bytes = len(encoded(root).encode()) if total > maximum else 0
    for key, size, payload in rows:
        if total > maximum:
            stored_bytes += len(payload)
            if stored_bytes > maximum:
                raise IndexFailure('INDEX_STORAGE_CAPACITY')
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
        if retained is not None:
            retained[path] = (fragment, metadata['manifest'][path]['sha'], descriptor)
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
