"""Password-encrypted offline backup, read-only verification and restore into a NEW directory."""
import argparse
import base64
from contextlib import closing
import getpass
import hashlib
import hmac
import json
import os
from pathlib import Path
import sqlite3
import stat
import tempfile
import time

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.scrypt import Scrypt
from v14.engineering_crypto import EngineeringCipher
from v14.state_lock import StateDirectoryLock

AAD = b'github-engineering-backup-v1'
LIMIT = 512 * 1024 * 1024
ENGINEERING_RETAINED_HISTORY_LIMIT = 16384


def history_schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_history_archives ('
               'job_id TEXT PRIMARY KEY, principal TEXT NOT NULL, request_digest TEXT NOT NULL, '
               'state TEXT NOT NULL, revision INTEGER NOT NULL, archive_sha256 TEXT NOT NULL, '
               'registered_at REAL NOT NULL)')
    # Even same-revision edits invalidate the credit. A no-op recovery lease
    # clear must not discard previously registered terminal snapshots.
    db.execute("CREATE TRIGGER IF NOT EXISTS engineering_history_archive_changed "
               "AFTER UPDATE ON engineering_jobs WHEN EXISTS "
               "(SELECT 1 FROM engineering_history_archives WHERE job_id=OLD.id) AND "
               "(OLD.id IS NOT NEW.id OR OLD.principal IS NOT NEW.principal OR "
               "OLD.request_id IS NOT NEW.request_id OR OLD.request_digest IS NOT NEW.request_digest OR "
               "OLD.state IS NOT NEW.state OR OLD.revision IS NOT NEW.revision OR "
               "OLD.next_at IS NOT NEW.next_at OR OLD.lease IS NOT NEW.lease OR OLD.data IS NOT NEW.data) "
               "BEGIN DELETE FROM engineering_history_archives WHERE job_id=OLD.id; END")
    db.execute("CREATE TRIGGER IF NOT EXISTS engineering_history_archive_removed "
               "AFTER DELETE ON engineering_jobs BEGIN "
               "DELETE FROM engineering_history_archives WHERE job_id=OLD.id; END")


# A historical marker never hides an active, leased or subsequently revised job.
_CREDITED = ("j.state IN ('COMPLETED','CANCELLED','FAILED') AND j.lease IS NULL AND "
             "EXISTS (SELECT 1 FROM engineering_history_archives a WHERE a.job_id=j.id "
             "AND a.principal=j.principal AND a.request_digest=j.request_digest "
             "AND a.state=j.state AND a.revision=j.revision)")


def history_capacity(db):
    total, credited = db.execute(
        'SELECT COUNT(*),COALESCE(SUM(CASE WHEN ' + _CREDITED +
        ' THEN 1 ELSE 0 END),0) FROM engineering_jobs j').fetchone()
    return {'retained': total, 'credited': credited, 'uncredited': total - credited}


def derive(password, salt):
    if not isinstance(password, str) or len(password) < 12:
        raise ValueError('Use a backup password of at least 12 characters')
    return Scrypt(salt=salt, length=32, n=32768, r=8, p=1).derive(password.encode())


def backup(database, destination, password):
    database, destination = Path(database).absolute(), Path(destination)
    if not database.is_file() or database.is_symlink():
        raise ValueError('Select an existing gateway database')
    with closing(sqlite3.connect(database.as_uri() + '?mode=ro', uri=True)) as source, closing(sqlite3.connect(':memory:')) as snapshot:
        page_size = source.execute('PRAGMA page_size').fetchone()[0]

        def check_size(pages):
            if pages * page_size > LIMIT:
                raise ValueError('Backup exceeds the in-memory bound')

        # Refuse an oversized source before copying it into memory. SQLite
        # can restart a live backup as the source grows, so recheck each step.
        check_size(source.execute('PRAGMA page_count').fetchone()[0])
        source.backup(snapshot, pages=64,
                      progress=lambda _status, _remaining, total: check_size(total))
        if snapshot.execute('PRAGMA quick_check').fetchone()[0] != 'ok':
            raise ValueError('Database integrity check failed')
        binary = snapshot.serialize()
        if len(binary) > LIMIT:
            raise ValueError('Backup exceeds the in-memory bound')
        key = EngineeringCipher.key(source)
        payload = json.dumps({'schema_version': 1, 'database': base64.b64encode(binary).decode(),
                              'engineering_key': base64.b64encode(key).decode(), 'encryption_version': 1}).encode()
    salt, nonce = os.urandom(16), os.urandom(12)
    encrypted = AESGCM(derive(password, salt)).encrypt(nonce, payload, AAD)
    # O_EXCL avoids silently replacing a known-good backup. Password and key never enter arguments or logs.
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as stream:
            stream.write(AAD + salt + nonce + encrypted)
            stream.flush()
            os.fsync(stream.fileno())
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


def _read_archive(archive, password):
    archive = Path(archive)
    if not archive.is_file() or archive.is_symlink():
        raise ValueError('Select an existing regular backup file')
    # Bound the actual read, not just a pathname stat made before opening.
    # An archive replaced, truncated or grown during reading must not result
    # in an unbounded allocation or be treated as the observed file.
    with archive.open('rb') as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode):
            raise ValueError('Select an existing regular backup file')
        if info.st_size > LIMIT * 2:
            raise ValueError('Backup exceeds the restore bound')
        raw = stream.read(info.st_size + 1)
        if len(raw) != info.st_size:
            raise ValueError('Backup size changed during reading')
    if not raw.startswith(AAD) or len(raw) < len(AAD) + 44:
        raise ValueError('Unsupported backup format')
    offset = len(AAD)
    salt, nonce = raw[offset:offset + 16], raw[offset + 16:offset + 28]
    payload = json.loads(AESGCM(derive(password, salt)).decrypt(nonce, raw[offset + 28:], AAD))
    if payload.get('schema_version') != 1 or payload.get('encryption_version') != 1:
        raise ValueError('Unsupported engineering schema or encryption metadata')
    binary, key = base64.b64decode(payload['database'], validate=True), base64.b64decode(payload['engineering_key'], validate=True)
    if len(binary) > LIMIT or len(key) != 32:
        raise ValueError('Invalid backup contents')
    return binary, key


def _snapshot_receipt(binary):
    """Authenticate storage structure, not job outcomes or remote mutations."""
    with closing(sqlite3.connect(':memory:')) as snapshot:
        snapshot.deserialize(binary)
        if snapshot.execute('PRAGMA quick_check').fetchone()[0] != 'ok':
            raise ValueError('Restored database integrity check failed')
        tables = {row[0] for row in snapshot.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        counts = {}
        for table in ('engineering_jobs', 'engineering_receipts', 'engineering_events',
                      'engineering_evidence', 'engineering_model_attempts', 'engineering_recoveries',
                      'engineering_artifact_chunks', 'gateway_messages'):
            counts[table] = snapshot.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0] if table in tables else 0
        terminal = unsettled = 0
        if 'engineering_jobs' in tables:
            terminal = snapshot.execute("SELECT COUNT(*) FROM engineering_jobs WHERE state IN ('COMPLETED','CANCELLED','FAILED')").fetchone()[0]
            unsettled = snapshot.execute("SELECT COUNT(*) FROM engineering_jobs WHERE lease IS NOT NULL").fetchone()[0]
    return {'schema': 'gateway.engineering-backup-verification.v1',
            'archive_authenticated': True, 'sqlite_integrity_verified': True,
            'database_sha256': hashlib.sha256(binary).hexdigest(),
            'database_bytes': len(binary), 'record_counts': counts,
            'terminal_job_count': terminal, 'nonterminal_job_count': counts['engineering_jobs'] - terminal,
            'leased_job_count': unsettled, 'record_payloads_exported': False,
            'remote_outcomes_verified': False, 'live_storage_reclaimed': False,
            'scope': 'AUTHENTICATED_OFFLINE_SNAPSHOT_ONLY'}


def verify(archive, password):
    """Read-only verification; never restore, execute, or prune live history."""
    binary, _key = _read_archive(archive, password)
    return _snapshot_receipt(binary)


def register_history_archive(archive, database, password):
    """Credit exact terminal snapshots without deleting or relocating any records.

    This is local, explicit maintenance, not an execution or remote-outcome proof.
    The hard total record ceiling still applies after crediting terminal history.
    """
    database = Path(database).absolute()
    if not database.is_file() or database.is_symlink():
        raise ValueError('Select an existing regular Gateway database')
    binary, key = _read_archive(archive, password)
    receipt = _snapshot_receipt(binary)
    lock = StateDirectoryLock(database)
    lock.acquire()
    try:
        with closing(sqlite3.connect(':memory:')) as snapshot, closing(sqlite3.connect(database.as_uri() + '?mode=rw', uri=True)) as db:
            snapshot.deserialize(binary)
            with db:
                db.execute('BEGIN IMMEDIATE')
                if not hmac.compare_digest(key, EngineeringCipher.key(db)):
                    raise ValueError('Backup encryption key does not belong to this Gateway')
                def identity(connection):
                    row = connection.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
                    return row[0] if row else None
                archive_identity = identity(snapshot)
                if not archive_identity or archive_identity != identity(db):
                    raise ValueError('Backup installation identity does not match this Gateway')
                history_schema(db)
                before = history_capacity(db)
                if before['retained'] > ENGINEERING_RETAINED_HISTORY_LIMIT:
                    raise ValueError('Retained history exceeds the supported registration bound')
                columns = 'id,principal,request_id,request_digest,state,revision,next_at,lease,data'
                candidates = db.execute('SELECT ' + columns + " FROM engineering_jobs j WHERE "
                    "j.state IN ('COMPLETED','CANCELLED','FAILED') AND j.lease IS NULL AND NOT (" + _CREDITED + ') ORDER BY j.id')
                credited = skipped = 0
                for row in candidates:
                    saved = snapshot.execute('SELECT ' + columns + ' FROM engineering_jobs WHERE id=?', (row[0],)).fetchone()
                    if saved != row:
                        skipped += 1
                        continue
                    db.execute('INSERT INTO engineering_history_archives VALUES(?,?,?,?,?,?,?) '
                               'ON CONFLICT(job_id) DO UPDATE SET principal=excluded.principal, '
                               'request_digest=excluded.request_digest,state=excluded.state,revision=excluded.revision, '
                               'archive_sha256=excluded.archive_sha256,registered_at=excluded.registered_at',
                               (row[0], row[1], row[3], row[4], row[5], receipt['database_sha256'], time.time()))
                    credited += 1
                after = history_capacity(db)
                if after['retained'] != before['retained'] or after['credited'] - before['credited'] != credited:
                    raise ValueError('Archive registration accounting changed')
                return {'schema': 'gateway.engineering-history-registration.v1',
                        'archive_authenticated': True, 'sqlite_integrity_verified': True,
                        'database_sha256': receipt['database_sha256'],
                        'registered_terminal_jobs': credited, 'skipped_unmatched_terminal_jobs': skipped,
                        'history_before': before, 'history_after': after,
                        'retained_record_ceiling': ENGINEERING_RETAINED_HISTORY_LIMIT,
                        'source_records_preserved': True, 'live_storage_reclaimed': False,
                        'remote_outcomes_verified': False}
    finally:
        lock.release()


def restore(archive, directory, password):
    directory = Path(directory)
    if directory.exists() or directory.is_symlink():
        raise ValueError('Restore requires a new destination directory and a stopped gateway')
    binary, key = _read_archive(archive, password)
    _snapshot_receipt(binary)
    # Complete DB/key pairing is exposed only after both private files have been written.
    with tempfile.TemporaryDirectory(prefix='.engineering-restore-', dir=directory.parent) as staging:
        for name, value in (('jobs.db', binary), ('jobs.engineering.key', key)):
            descriptor = os.open(Path(staging) / name, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            with os.fdopen(descriptor, 'wb') as stream:
                stream.write(value)
                stream.flush()
                os.fsync(stream.fileno())
        os.rename(staging, directory)
    return directory / 'jobs.db'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('backup', 'verify', 'register', 'restore'))
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path, nargs='?')
    args = parser.parse_args()
    if (args.action == 'verify') != (args.destination is None):
        parser.error('verify takes only an archive; backup, register and restore require a destination')
    password = getpass.getpass('Backup password: ')
    if args.action == 'backup':
        if password != getpass.getpass('Confirm backup password: '):
            raise ValueError('Passwords did not match')
        backup(args.source, args.destination, password)
    elif args.action == 'verify':
        print(json.dumps(verify(args.source, password), indent=2))
    elif args.action == 'register':
        print(json.dumps(register_history_archive(args.source, args.destination, password), indent=2))
    else:
        restore(args.source, args.destination, password)


if __name__ == '__main__':
    main()
