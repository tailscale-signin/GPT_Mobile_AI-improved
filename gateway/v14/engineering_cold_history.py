"""Verified terminal compaction with authenticated read-through and live replay tombstones.

Only an explicit offline command moves bytes. Job/request identities, operation
receipts, artifact manifests and pins remain in SQLite; no execution is restored.
"""
import base64
from contextlib import closing
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import stat
import time
import uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from v14.engineering_archive_stream import sync_directory
from v14.engineering_crypto import EngineeringCipher
from v14.state_lock import StateDirectoryLock

MAX_RECORD_BYTES = 8 * 1024 * 1024
MAX_CHUNK_RECORD_BYTES = 256 * 1024
MAX_COLD_RECORDS = 1_000_000
COLD_MATCH = ("EXISTS (SELECT 1 FROM engineering_cold_jobs c WHERE c.job_id=j.id "
              "AND c.principal=j.principal AND c.state=j.state AND c.revision=j.revision "
              "AND c.marker_json=j.data AND j.lease IS NULL)")


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_cold_jobs ('
               'job_id TEXT PRIMARY KEY,principal TEXT NOT NULL,state TEXT NOT NULL,revision INTEGER NOT NULL,'
               'marker_json TEXT NOT NULL,descriptor TEXT NOT NULL,archive_sha256 TEXT NOT NULL)')
    db.execute('CREATE TABLE IF NOT EXISTS engineering_cold_artifacts ('
               'artifact_id TEXT PRIMARY KEY,job_id TEXT NOT NULL,principal TEXT NOT NULL,descriptor TEXT NOT NULL)')
    db.execute("CREATE TRIGGER IF NOT EXISTS engineering_cold_job_rehydrated AFTER UPDATE OF data ON engineering_jobs "
               "WHEN EXISTS(SELECT 1 FROM engineering_cold_jobs WHERE job_id=NEW.id AND marker_json<>NEW.data) "
               "BEGIN DELETE FROM engineering_cold_jobs WHERE job_id=NEW.id; END")


def exists(db, table):
    return bool(db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)).fetchone())


def root_for(db):
    path = next((row[2] for row in db.execute('PRAGMA database_list') if row[1] == 'main'), '')
    if not path:
        raise ValueError('Cold history requires a persistent journal')
    return Path(path).parent


def decrypt(key, identity, envelope):
    value = json.loads(envelope)
    if value.get('encryption_version') != 1 or value.get('algorithm') != 'AES-256-GCM':
        raise ValueError('Unsupported cold history encryption')
    return AESGCM(key).decrypt(base64.b64decode(value['nonce'], validate=True),
        base64.b64decode(value['ciphertext'], validate=True), ('engineering-v1:' + identity).encode()).decode()


def safe_path(root, relative):
    if not isinstance(relative, str) or not re.fullmatch(r'cold-history/[a-f0-9]{32}\.bin', relative):
        raise ValueError('Invalid cold history address')
    root = Path(root).absolute()
    path = root / relative
    if path.is_symlink() or path.parent.is_symlink() or not path.resolve().is_relative_to(root.resolve()):
        raise ValueError('Cold history cannot traverse a link')
    return path


def open_record(root, descriptor):
    path = safe_path(root, descriptor['path'])
    handle = os.open(path, os.O_RDONLY | getattr(os, 'O_NOFOLLOW', 0))
    try:
        info = os.fstat(handle)
        if not stat.S_ISREG(info.st_mode) or info.st_size != descriptor['size']:
            raise ValueError('Cold history record changed or is incomplete')
        return os.fdopen(handle, 'rb')
    except BaseException:
        os.close(handle)
        raise


def write_record(root, blocks):
    directory = Path(root) / 'cold-history'
    if directory.is_symlink():
        raise ValueError('Cold history directory cannot be a link')
    directory.mkdir(mode=0o700, exist_ok=True)
    relative = 'cold-history/' + uuid.uuid4().hex + '.bin'
    path = safe_path(root, relative)
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    size, digest, entries = 0, hashlib.sha256(), []
    # An interruption leaves at most an unreferenced encrypted file. It can
    # never remove live source bytes or invalidate a previously committed file.
    with os.fdopen(descriptor, 'wb') as target:
        for sequence, block in blocks:
            if len(block) > MAX_RECORD_BYTES:
                raise ValueError('Cold history record exceeds its bounded reader')
            entries.append({'sequence': sequence, 'offset': size, 'size': len(block),
                            'sha256': hashlib.sha256(block).hexdigest()})
            target.write(block)
            digest.update(block)
            size += len(block)
        target.flush()
        os.fsync(target.fileno())
    sync_directory(directory)
    sync_directory(directory.parent)
    result = {'path': relative, 'size': size, 'sha256': digest.hexdigest(), 'entries': entries}
    # Verify the actual published ciphertext before a SQLite transaction can
    # replace any hot representation with this descriptor.
    with open_record(root, result) as source:
        observed = hashlib.sha256()
        for block in iter(lambda: source.read(1024 * 1024), b''):
            observed.update(block)
        if observed.hexdigest() != result['sha256']:
            raise ValueError('Cold history publication verification failed')
    return result


def read_entry(stream, entry, maximum):
    if (type(entry.get('offset')) is not int or entry['offset'] < 0
            or type(entry.get('size')) is not int or not 0 < entry['size'] <= maximum):
        raise ValueError('Invalid cold history range')
    stream.seek(entry['offset'])
    raw = stream.read(entry['size'])
    if len(raw) != entry['size'] or hashlib.sha256(raw).hexdigest() != entry['sha256']:
        raise ValueError('Cold history range failed authentication')
    return raw


def job_payload(db, marker_json, root=None, key=None):
    marker = json.loads(marker_json)
    if not marker.get('cold_history_ref'):
        return marker
    row = db.execute('SELECT c.principal,c.state,c.revision,c.marker_json,c.descriptor FROM engineering_cold_jobs c '
                     'JOIN engineering_jobs j ON j.id=c.job_id WHERE c.job_id=? AND j.principal=c.principal '
                     'AND j.state=c.state AND j.revision=c.revision AND j.data=c.marker_json AND j.lease IS NULL', (marker['id'],)).fetchone()
    if row is None or row[3] != marker_json or (row[0], row[1], row[2]) != (marker.get('principal'), marker.get('state'), marker.get('revision')):
        raise ValueError('Cold job identity no longer matches its retained tombstone')
    key = key or EngineeringCipher.key(db)
    identity = 'cold-job:' + marker['id'] + ':' + marker['cold_history_ref']
    descriptor = json.loads(decrypt(key, identity + ':index', row[4]))
    with open_record(root or root_for(db), descriptor) as source:
        raw = read_entry(source, descriptor['entries'][0], MAX_RECORD_BYTES)
    value = json.loads(decrypt(key, identity, raw.decode()))
    if value.get('id') != marker['id'] or value.get('principal') != marker['principal']:
        raise ValueError('Cold job payload belongs to another owner')
    for name in ('request', 'recovery_of', 'diagnostic_capture'):
        expected = value.get(name)
        if name == 'diagnostic_capture' and isinstance(marker.get(name), dict) and set(marker[name]) == {'session_id'}:
            # New markers retain only the lookup identity; older full capture
            # markers still compare against the complete authenticated value.
            expected = {'session_id': expected.get('session_id')} if isinstance(expected, dict) else None
        if name in marker and marker[name] != expected:
            raise ValueError('Cold job query metadata differs from its authenticated payload')
    return value


def iter_artifact_chunks(db, artifact_id, job_id, principal, first, last, *, root=None, key=None):
    if not exists(db, 'engineering_cold_artifacts'):
        return []
    row = db.execute('SELECT descriptor FROM engineering_cold_artifacts WHERE artifact_id=? AND job_id=? AND principal=?',
                     (artifact_id, job_id, principal)).fetchone()
    if row is None:
        return []
    key = key or EngineeringCipher.key(db)
    descriptor = json.loads(decrypt(key, 'cold-artifact:' + artifact_id, row[0]))
    with open_record(root or root_for(db), descriptor) as source:
        for entry in descriptor['entries']:
            if first <= entry['sequence'] <= last:
                value = json.loads(read_entry(source, entry, MAX_CHUNK_RECORD_BYTES))
                if len(value) != 5 or value[0] != entry['sequence']:
                    raise ValueError('Cold artifact sequence changed')
                # The caller still authenticates original per-chunk AAD, plaintext
                # size and digest using the retained artifact's existing contract.
                yield tuple(value)


def artifact_chunks(db, artifact_id, job_id, principal, first, last, *, root=None, key=None):
    return list(iter_artifact_chunks(db, artifact_id, job_id, principal, first, last, root=root, key=key))


def materialize_snapshot(db, root, key, *, checkpoint):
    """Make every new backup self-contained, including previously compacted bytes."""
    checkpoint()
    if not exists(db, 'engineering_cold_jobs'):
        return
    rows = db.execute('SELECT job_id,marker_json FROM engineering_cold_jobs')
    for job_id, marker in rows:
        checkpoint()
        current = db.execute('SELECT data FROM engineering_jobs WHERE id=?', (job_id,)).fetchone()
        if current is None or current[0] != marker:
            raise ValueError('Cold snapshot job no longer matches its source')
        value = job_payload(db, marker, root, key)
        checkpoint()
        db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(value), job_id))
        checkpoint()
    for artifact_id, job_id, principal in db.execute('SELECT artifact_id,job_id,principal FROM engineering_cold_artifacts'):
        checkpoint()
        reference = db.execute('SELECT digest,size FROM engineering_artifacts WHERE id=? AND job_id=? AND principal=?', (artifact_id, job_id, principal)).fetchone()
        if reference is None:
            raise ValueError('Cold snapshot artifact lost its retained manifest')
        total, count, digest = 0, 0, hashlib.sha256()
        for sequence, aad, checksum, size, envelope in iter_artifact_chunks(db, artifact_id, job_id, principal, 0, 2**31 - 1, root=root, key=key):
            checkpoint()
            raw = base64.b64decode(decrypt(key, aad, envelope), validate=True)
            if sequence != count or len(raw) != size or hashlib.sha256(raw).hexdigest() != checksum:
                raise ValueError('Cold snapshot artifact failed authentication')
            total += len(raw)
            count += 1
            digest.update(raw)
            db.execute('INSERT INTO engineering_artifact_chunks VALUES(?,?,?,?,?,?)',
                       (artifact_id, sequence, aad, checksum, size, envelope))
            checkpoint()
        if total != reference[1] or digest.hexdigest() != reference[0]:
            raise ValueError('Cold snapshot artifact is incomplete')
    db.execute('DELETE FROM engineering_cold_artifacts')
    db.execute('DELETE FROM engineering_cold_jobs')
    checkpoint()


def compact(archive, database, password):
    """Explicit offline maintenance; only exact, settled terminal jobs are eligible."""
    from v14.engineering_backup import verified_snapshot
    database = Path(database).absolute()
    if not database.is_file() or database.is_symlink():
        raise ValueError('Select an existing regular Gateway database')
    lock = StateDirectoryLock(database)
    lock.acquire()
    try:
        if shutil.disk_usage(database.parent).free < database.stat().st_size + 8 * 1024 * 1024:
            raise ValueError('Free disk space is required for verified history compaction')
        with verified_snapshot(archive, password) as (snapshot_path, key, receipt), closing(sqlite3.connect(snapshot_path)) as saved, closing(sqlite3.connect(database)) as db:
            db.execute('PRAGMA synchronous=FULL')
            if not hmac.compare_digest(key, EngineeringCipher.key(db)):
                raise ValueError('Archive belongs to another Gateway key')
            def installation(connection):
                row = connection.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
                return row[0] if row else None
            if not installation(db) or installation(db) != installation(saved):
                raise ValueError('Archive installation identity does not match this Gateway')
            before_bytes = database.stat().st_size
            moved = skipped = chunk_bytes = 0
            with db:
                db.execute('BEGIN IMMEDIATE')
                schema(db)
                remaining_capacity = MAX_COLD_RECORDS - db.execute('SELECT COUNT(*) FROM engineering_cold_jobs').fetchone()[0]
                if remaining_capacity <= 0:
                    raise ValueError('Cold history metadata capacity reached')
                columns = 'id,principal,request_id,request_digest,state,revision,next_at,lease,data'
                rows = db.execute('SELECT ' + columns + " FROM engineering_jobs WHERE state IN ('COMPLETED','CANCELLED','FAILED') AND lease IS NULL AND id NOT IN (SELECT job_id FROM engineering_cold_jobs) ORDER BY id")
                for row in rows:
                    archived = saved.execute('SELECT ' + columns + ' FROM engineering_jobs WHERE id=?', (row[0],)).fetchone()
                    uncertain = exists(db, 'engineering_operations') and db.execute("SELECT 1 FROM engineering_operations WHERE job_id=? AND state IN ('PREPARED','DISPATCHED','UNKNOWN_OUTCOME') LIMIT 1", (row[0],)).fetchone()
                    if archived != row or uncertain:
                        skipped += 1
                        continue
                    value = json.loads(row[8])
                    if value.get('id') != row[0] or value.get('principal') != row[1] or not isinstance(value.get('request'), dict):
                        skipped += 1
                        continue
                    # Never compact an unretained artifact, mutation tombstone,
                    # evidence pin or uncertain model dispatch.
                    if exists(db, 'engineering_model_attempts') and db.execute("SELECT 1 FROM engineering_model_attempts WHERE job_id=? AND state IN ('DISPATCHED','UNKNOWN_OUTCOME') LIMIT 1", (row[0],)).fetchone():
                        skipped += 1
                        continue
                    artifacts = db.execute('SELECT id,job_id,principal,digest,size,manifest FROM engineering_artifacts WHERE job_id=?', (row[0],)).fetchall() if exists(db, 'engineering_artifacts') else []
                    if any(saved.execute('SELECT id,job_id,principal,digest,size,manifest FROM engineering_artifacts WHERE id=?', (artifact[0],)).fetchone() != artifact for artifact in artifacts):
                        skipped += 1
                        continue
                    for artifact in artifacts:
                        artifact_id = artifact[0]
                        if db.execute('SELECT 1 FROM engineering_cold_artifacts WHERE artifact_id=?', (artifact_id,)).fetchone():
                            continue
                        artifact_hash, artifact_total, artifact_sequence = hashlib.sha256(), 0, 0
                        def blocks():
                            nonlocal artifact_total, artifact_sequence
                            rows = db.execute('SELECT sequence,aad,digest,size,payload FROM engineering_artifact_chunks WHERE artifact_id=? ORDER BY sequence', (artifact_id,))
                            for chunk in rows:
                                old = saved.execute('SELECT sequence,aad,digest,size,payload FROM engineering_artifact_chunks WHERE artifact_id=? AND sequence=?', (artifact_id, chunk[0])).fetchone()
                                if old != chunk or chunk[0] != artifact_sequence:
                                    raise ValueError('Archived artifact bytes no longer match live evidence')
                                raw = base64.b64decode(decrypt(key, chunk[1], chunk[4]), validate=True)
                                if len(raw) != chunk[3] or hashlib.sha256(raw).hexdigest() != chunk[2]:
                                    raise ValueError('Artifact bytes failed authentication before compaction')
                                artifact_hash.update(raw)
                                artifact_total += len(raw)
                                artifact_sequence += 1
                                yield chunk[0], json.dumps(chunk, separators=(',', ':')).encode()
                        descriptor = write_record(database.parent, blocks())
                        if artifact_total != artifact[4] or artifact_hash.hexdigest() != artifact[3]:
                            raise ValueError('Artifact chunks are incomplete before compaction')
                        db.execute('INSERT INTO engineering_cold_artifacts VALUES(?,?,?,?)',
                            (artifact_id, row[0], row[1], EngineeringCipher.encrypt(db, 'cold-artifact:' + artifact_id, json.dumps(descriptor))))
                        db.execute('DELETE FROM engineering_artifact_chunks WHERE artifact_id=?', (artifact_id,))
                        chunk_bytes += artifact[4]
                    archive_id = uuid.uuid4().hex
                    identity = 'cold-job:' + row[0] + ':' + archive_id
                    descriptor = write_record(database.parent, [(0, EngineeringCipher.encrypt(db, identity, row[8]).encode())])
                    capture = value.get('diagnostic_capture')
                    marker = json.dumps({'id': row[0], 'principal': row[1], 'state': row[4], 'revision': row[5],
                        'request': value['request'], 'cold_history_ref': archive_id, 'data': {},
                        # These nullable identities keep existing SQL lookups
                        # selective. Payloads and receipts still require verified
                        # cold reads; absent keys identify older compacted rows.
                        'recovery_of': value.get('recovery_of'),
                        'diagnostic_capture': {'session_id': capture.get('session_id')} if isinstance(capture, dict) else None},
                        sort_keys=True, separators=(',', ':'))
                    db.execute('INSERT INTO engineering_cold_jobs VALUES(?,?,?,?,?,?,?)',
                        (row[0], row[1], row[4], row[5], marker, EngineeringCipher.encrypt(db, identity + ':index', json.dumps(descriptor)), receipt['database_sha256']))
                    db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (marker, row[0]))
                    if exists(db, 'engineering_state_history'):
                        from v14.engineering_state_history import compact_to_baseline
                        compact_to_baseline(db, row[0])
                    moved += 1
                    if moved >= min(256, remaining_capacity):
                        break
            # Tombstones and pins stay live. Vacuum only reclaims free SQLite
            # pages after all authenticated descriptors have committed.
            db.execute('PRAGMA wal_checkpoint(TRUNCATE)')
            db.execute('VACUUM')
            after_bytes = database.stat().st_size
            return {'schema': 'gateway.engineering-cold-history.v1', 'compacted_terminal_jobs': moved,
                    'skipped_jobs': skipped, 'artifact_plaintext_bytes_moved': chunk_bytes,
                    'journal_bytes_before': before_bytes, 'journal_bytes_after': after_bytes,
                    'journal_bytes_reclaimed': max(0, before_bytes - after_bytes),
                    'operation_tombstones_preserved': True, 'artifact_pins_preserved': True,
                    'remote_outcomes_verified': False, 'automatic_replay': False}
    finally:
        lock.release()
