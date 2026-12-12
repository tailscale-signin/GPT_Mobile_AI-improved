"""Password-encrypted offline backup, read-only verification and restore into a NEW directory."""
import argparse
import base64
from contextlib import closing, contextmanager
import getpass
import hashlib
import hmac
import json
import os
from pathlib import Path
import sqlite3
import shutil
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
    from v14.engineering_cold_history import COLD_MATCH, exists
    hot = ' WHERE NOT (' + COLD_MATCH + ')' if exists(db, 'engineering_cold_jobs') else ''
    total, credited = db.execute(
        'SELECT COUNT(*),COALESCE(SUM(CASE WHEN ' + _CREDITED +
        ' THEN 1 ELSE 0 END),0) FROM engineering_jobs j' + hot).fetchone()
    return {'retained': total, 'credited': credited, 'uncredited': total - credited}


def derive(password, salt):
    if not isinstance(password, str) or len(password) < 12:
        raise ValueError('Use a backup password of at least 12 characters')
    return Scrypt(salt=salt, length=32, n=32768, r=8, p=1).derive(password.encode())


@contextmanager
def _database_snapshot(database):
    """Yield an integrity-checked immutable snapshot and its Gateway key."""
    from v14.engineering_archive_stream import MAX_DATABASE_BYTES
    database = Path(database).absolute()
    if not database.is_file() or database.is_symlink():
        raise ValueError('Select an existing gateway database')
    with tempfile.TemporaryDirectory(prefix='.engineering-snapshot-', dir=database.parent) as staging:
        snapshot_path = Path(staging) / 'snapshot.db'
        with closing(sqlite3.connect(database.as_uri() + '?mode=ro', uri=True)) as source, closing(sqlite3.connect(snapshot_path)) as snapshot:
            snapshot_path.chmod(0o600)
            page_size = source.execute('PRAGMA page_size').fetchone()[0]
            deadline = time.monotonic() + 600
            def progress(status, remaining, total):
                if total * page_size > MAX_DATABASE_BYTES or time.monotonic() > deadline:
                    raise ValueError('Backup exceeds the streaming disk or time bound')
            progress(0, 0, source.execute('PRAGMA page_count').fetchone()[0])
            key = EngineeringCipher.key(source)
            source.backup(snapshot, pages=256, progress=progress, sleep=0.05)
            from v14.engineering_cold_history import materialize_snapshot
            materialize_snapshot(snapshot, database.parent, key)
            if snapshot.execute('PRAGMA quick_check').fetchone()[0] != 'ok':
                raise ValueError('Database integrity check failed')
            snapshot.commit()
        yield snapshot_path, key


def backup(database, destination, password):
    """Stream a complete snapshot to authenticated frames without serializing the DB in RAM."""
    from v14.engineering_archive_stream import write_archive
    with _database_snapshot(database) as (snapshot_path, key):
        write_archive(snapshot_path, Path(destination), key, password, derive)


def _installation_identity(database):
    with closing(sqlite3.connect(Path(database).as_uri() + '?mode=ro', uri=True)) as db:
        if 'gateway_installation' not in {
                row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}:
            return None
        row = db.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
        return row[0] if row else None


def incremental_backup(database, base_archive, destination, password):
    """Write an authenticated encrypted page delta against one exact full backup."""
    from v14.engineering_archive_stream import write_incremental_archive
    with verified_snapshot(base_archive, password) as (base_path, base_key, base_receipt):
        with _database_snapshot(database) as (target_path, target_key):
            if not hmac.compare_digest(base_key, target_key):
                raise ValueError('Incremental backup base does not belong to this Gateway')
            base_identity, target_identity = (_installation_identity(path) for path in (base_path, target_path))
            if not base_identity or base_identity != target_identity:
                raise ValueError('Incremental backup installation identity does not match this Gateway')
            delta = write_incremental_archive(base_path, target_path, Path(destination), target_key,
                                              password, derive)
    return {
        'schema': 'gateway.engineering-incremental-backup.v1',
        'archive_authenticated': True, 'encrypted': True,
        'base_format_version': base_receipt['format_version'], **delta,
        'remote_outcomes_verified': False,
        'scope': 'AUTHENTICATED_OFFLINE_INCREMENTAL_SNAPSHOT_ONLY'
    }


@contextmanager
def verified_snapshot(archive, password):
    """Yield a private verified SQLite file; legacy archives remain readable."""
    from v14.engineering_archive_stream import MAGIC, decrypt_archive
    archive = Path(archive)
    if not archive.is_file() or archive.is_symlink():
        raise ValueError('Select an existing regular backup file')
    with tempfile.TemporaryDirectory(prefix='.engineering-verified-') as staging:
        path = Path(staging) / 'snapshot.db'
        with archive.open('rb') as stream:
            info = os.fstat(stream.fileno())
            if not stat.S_ISREG(info.st_mode):
                raise ValueError('Select an existing regular backup file')
            magic = stream.read(len(MAGIC))
            stream.seek(0)
            if magic == MAGIC:
                key = decrypt_archive(stream, path, password, derive)
            else:
                binary, key = _read_archive(archive, password)
                descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
                with os.fdopen(descriptor, 'wb') as target:
                    target.write(binary)
        receipt = _snapshot_receipt_path(path)
        receipt['format_version'] = 2 if magic == MAGIC else 1
        yield path, key, receipt


@contextmanager
def verified_incremental_snapshot(base_archive, delta_archive, password):
    """Yield the authenticated target reconstructed from an exact full base and page delta."""
    from v14.engineering_archive_stream import apply_incremental_archive
    delta_archive = Path(delta_archive)
    if not delta_archive.is_file() or delta_archive.is_symlink():
        raise ValueError('Select an existing regular incremental backup file')
    with verified_snapshot(base_archive, password) as (base_path, base_key, base_receipt):
        with tempfile.TemporaryDirectory(prefix='.engineering-incremental-verified-') as staging:
            target = Path(staging) / 'snapshot.db'
            with delta_archive.open('rb') as stream:
                if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
                    raise ValueError('Select an existing regular incremental backup file')
                key, delta = apply_incremental_archive(base_path, stream, target, password, derive)
            if not hmac.compare_digest(base_key, key):
                raise ValueError('Incremental backup key does not match its authenticated base')
            receipt = _snapshot_receipt_path(target)
            receipt.update(format_version=3, incremental=True,
                           base_format_version=base_receipt['format_version'], **delta)
            yield target, key, receipt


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


def _snapshot_receipt_path(path):
    """Authenticate storage structure, not job outcomes or remote mutations."""
    from v14.engineering_archive_stream import file_digest
    with closing(sqlite3.connect(Path(path).as_uri() + '?mode=ro', uri=True)) as snapshot:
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
            'database_sha256': file_digest(path),
            'database_bytes': path.stat().st_size, 'record_counts': counts,
            'terminal_job_count': terminal, 'nonterminal_job_count': counts['engineering_jobs'] - terminal,
            'leased_job_count': unsettled, 'record_payloads_exported': False,
            'remote_outcomes_verified': False, 'live_storage_reclaimed': False,
            'scope': 'AUTHENTICATED_OFFLINE_SNAPSHOT_ONLY'}


def verify(archive, password):
    """Read-only verification; never restore, execute, or prune live history."""
    with verified_snapshot(archive, password) as (_path, _key, receipt):
        return receipt


def verify_incremental(base_archive, delta_archive, password):
    """Read-only verification of an exact full-base plus incremental target."""
    with verified_incremental_snapshot(base_archive, delta_archive, password) as (_path, _key, receipt):
        return receipt


def register_history_archive(archive, database, password):
    """Credit exact terminal snapshots without deleting or relocating any records.

    This is local, explicit maintenance, not an execution or remote-outcome proof.
    The hard total record ceiling still applies after crediting terminal history.
    """
    database = Path(database).absolute()
    if not database.is_file() or database.is_symlink():
        raise ValueError('Select an existing regular Gateway database')
    with verified_snapshot(archive, password) as (snapshot_path, key, receipt):
        lock = StateDirectoryLock(database)
        lock.acquire()
        try:
            with closing(sqlite3.connect(snapshot_path.as_uri() + '?mode=ro', uri=True)) as snapshot, closing(sqlite3.connect(database.as_uri() + '?mode=rw', uri=True)) as db:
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


def _install_snapshot(snapshot_path, key, directory):
    directory = Path(directory)
    if directory.exists() or directory.is_symlink():
        raise ValueError('Restore requires a new destination directory and a stopped gateway')
    from v14.engineering_archive_stream import sync_directory
    # DB and key become visible together only after authentication and both fsyncs.
    with tempfile.TemporaryDirectory(prefix='.engineering-restore-', dir=directory.parent) as staging:
        target = Path(staging) / 'jobs.db'
        descriptor = os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(descriptor, 'wb') as output, Path(snapshot_path).open('rb') as source:
            shutil.copyfileobj(source, output, 1024 * 1024)
            output.flush()
            os.fsync(output.fileno())
        descriptor = os.open(Path(staging) / 'jobs.engineering.key', os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(descriptor, 'wb') as output:
            output.write(key)
            output.flush()
            os.fsync(output.fileno())
        sync_directory(staging)
        os.rename(staging, directory)
        sync_directory(directory.parent)
    return directory / 'jobs.db'


def restore(archive, directory, password):
    with verified_snapshot(archive, password) as (snapshot_path, key, _receipt):
        return _install_snapshot(snapshot_path, key, directory)


def restore_incremental(base_archive, delta_archive, directory, password):
    with verified_incremental_snapshot(base_archive, delta_archive, password) as (snapshot_path, key, _receipt):
        return _install_snapshot(snapshot_path, key, directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('backup', 'incremental-backup', 'verify',
                                           'verify-incremental', 'register', 'compact',
                                           'restore', 'restore-incremental'))
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path, nargs='?')
    parser.add_argument('--base', type=Path,
                        help='Exact authenticated full backup used by an incremental action')
    args = parser.parse_args()
    verify_action = args.action in ('verify', 'verify-incremental')
    incremental_action = args.action in ('incremental-backup', 'verify-incremental', 'restore-incremental')
    if verify_action != (args.destination is None):
        parser.error('verify actions take only an archive; other actions require a destination')
    if incremental_action != (args.base is not None):
        parser.error('incremental actions require --base; other actions do not accept it')
    password = getpass.getpass('Backup password: ')
    if args.action in ('backup', 'incremental-backup'):
        if password != getpass.getpass('Confirm backup password: '):
            raise ValueError('Passwords did not match')
        if args.action == 'backup':
            backup(args.source, args.destination, password)
        else:
            print(json.dumps(incremental_backup(args.source, args.base, args.destination, password), indent=2))
    elif args.action == 'verify':
        print(json.dumps(verify(args.source, password), indent=2))
    elif args.action == 'verify-incremental':
        print(json.dumps(verify_incremental(args.base, args.source, password), indent=2))
    elif args.action == 'compact':
        from v14.engineering_cold_history import compact
        print(json.dumps(compact(args.source, args.destination, password), indent=2))
    elif args.action == 'register':
        print(json.dumps(register_history_archive(args.source, args.destination, password), indent=2))
    elif args.action == 'restore-incremental':
        restore_incremental(args.base, args.source, args.destination, password)
    else:
        restore(args.source, args.destination, password)


if __name__ == '__main__':
    main()
