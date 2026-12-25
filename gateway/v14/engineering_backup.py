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
            # Compacted evidence can be much larger than its live tombstones.
            # Apply the same disk/time budget while expanding it, not only
            # after the entire private snapshot has already been written.
            snapshot.execute('PRAGMA max_page_count=' + str(MAX_DATABASE_BYTES // page_size))
            def check_snapshot():
                progress(0, 0, snapshot.execute('PRAGMA page_count').fetchone()[0])
            materialize_snapshot(snapshot, database.parent, key, checkpoint=check_snapshot)
            check_snapshot()
            if snapshot.execute('PRAGMA quick_check').fetchone()[0] != 'ok':
                raise ValueError('Database integrity check failed')
            check_snapshot()
            snapshot.commit()
        yield snapshot_path, key


def backup(database, destination, password, *, parents=()):
    """Stream a full snapshot or changes from an ordered verified archive chain."""
    from v14.engineering_archive_stream import write_archive
    from v14.engineering_incremental_backup import validate_parents, write_incremental
    validate_parents(parents)
    if parents:
        with _incremental_snapshots(database, password, parents) as (snapshot, key, parent, _receipt):
            write_incremental(snapshot, Path(destination), parent, key, password, derive)
    else:
        with _database_snapshot(database) as (snapshot_path, key):
            write_archive(snapshot_path, Path(destination), key, password, derive)


def _installation_identity(database):
    with closing(sqlite3.connect(Path(database).as_uri() + '?mode=ro', uri=True)) as db:
        if 'gateway_installation' not in {
                row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}:
            return None
        row = db.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
        return row[0] if row else None


@contextmanager
def _incremental_snapshots(database, password, parents):
    """One source/key/installation contract for both committed incremental codecs."""
    with verified_snapshot(parents[-1], password, parents=parents[:-1]) as (base_path, base_key, base_receipt):
        with _database_snapshot(database) as (target_path, target_key):
            if not hmac.compare_digest(base_key, target_key):
                raise ValueError('Incremental parent belongs to another Gateway encryption identity')
            base_identity, target_identity = (_installation_identity(path) for path in (base_path, target_path))
            if not base_identity or base_identity != target_identity:
                raise ValueError('Incremental backup installation identity does not match this Gateway')
            yield target_path, target_key, base_path, base_receipt


def incremental_backup(database, base_archive, destination, password):
    """Compatibility writer for the committed full-base DELTA_V1 byte format."""
    from v14.engineering_archive_stream import write_incremental_archive
    with _incremental_snapshots(database, password, (base_archive,)) as (target, key, base, base_receipt):
        delta = write_incremental_archive(base, target, Path(destination), key, password, derive)
    return {
        'schema': 'gateway.engineering-incremental-backup.v1',
        'archive_authenticated': True, 'encrypted': True, 'archive_format': 'DELTA_V1',
        'base_format_version': base_receipt['format_version'], **delta,
        'remote_outcomes_verified': False,
        'scope': 'AUTHENTICATED_OFFLINE_INCREMENTAL_SNAPSHOT_ONLY'
    }


@contextmanager
def verified_snapshot(archive, password, *, parents=()):
    """Yield one private verified snapshot; chain order and each parent identity are mandatory."""
    from v14.engineering_archive_stream import MAGIC, DELTA_MAGIC, decrypt_archive, apply_incremental_archive
    from v14.engineering_incremental_backup import MAGIC as INCREMENTAL_MAGIC, decrypt_incremental, validate_parents
    validate_parents(parents)
    archives = [Path(item) for item in (*parents, archive)]
    if len({item.resolve() for item in archives}) != len(archives):
        raise ValueError('Incremental archive chain contains a repeated archive')
    with tempfile.TemporaryDirectory(prefix='.engineering-verified-') as staging:
        previous, key, metadata, version = None, None, {}, None
        for index, selected in enumerate(archives):
            if not selected.is_file() or selected.is_symlink():
                raise ValueError('Select an existing regular backup file')
            path = Path(staging) / f'snapshot-{index % 2}.db'
            with selected.open('rb') as stream:
                info = os.fstat(stream.fileno())
                if not stat.S_ISREG(info.st_mode):
                    raise ValueError('Select an existing regular backup file')
                magic = stream.read(max(len(MAGIC), len(INCREMENTAL_MAGIC), len(DELTA_MAGIC)))
                stream.seek(0)
                if magic.startswith((INCREMENTAL_MAGIC, DELTA_MAGIC)):
                    if previous is None:
                        raise ValueError('Incremental backup requires its ordered parent archives')
                    parent_key, parent_version = key, version
                    if magic.startswith(INCREMENTAL_MAGIC):
                        key, metadata = decrypt_incremental(stream, path, previous, parent_key, password, derive)
                        archive_format = 'CHANGED_BLOCKS_V3'
                    else:
                        key, metadata = apply_incremental_archive(previous, stream, path, password, derive)
                        archive_format = 'DELTA_V1'
                    if not hmac.compare_digest(parent_key, key):
                        raise ValueError('Incremental backup key does not match its authenticated base')
                    metadata.update(incremental=True, base_format_version=parent_version)
                    version = 3
                elif previous is not None:
                    raise ValueError('Only the first archive in a chain may be a full backup')
                elif magic.startswith(MAGIC):
                    key = decrypt_archive(stream, path, password, derive)
                    version, archive_format = 2, 'FULL_V2'
                else:
                    binary, key = _read_archive(selected, password)
                    descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
                    with os.fdopen(descriptor, 'wb') as target:
                        target.write(binary)
                    version, archive_format = 1, 'FULL_V1'
            if previous is not None:
                previous.unlink()
            previous = path
        receipt = _snapshot_receipt_path(path)
        receipt.update(metadata, format_version=version, archive_format=archive_format, archive_count=len(archives))
        yield path, key, receipt


@contextmanager
def verified_incremental_snapshot(base_archive, delta_archive, password):
    """Compatibility alias using the single ordered-chain verification owner."""
    with verified_snapshot(delta_archive, password, parents=(base_archive,)) as value:
        yield value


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
                      'engineering_state_history', 'engineering_state_history_usage',
                      'engineering_evidence', 'engineering_model_attempts', 'engineering_recoveries',
                      'engineering_artifact_chunks', 'engineering_operations',
                      'engineering_ownership_history', 'gateway_messages'):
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


def verify(archive, password, *, parents=()):
    """Read-only verification; never restore, execute, or prune live history."""
    with verified_snapshot(archive, password, parents=parents) as (_path, _key, receipt):
        return receipt


def verify_incremental(base_archive, delta_archive, password):
    """Read-only verification of an exact full-base plus incremental target."""
    return verify(delta_archive, password, parents=(base_archive,))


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
        from v14.engineering_crypto import storage_key
        stored = storage_key(key, restore=True)
        descriptor = os.open(Path(staging) / 'jobs.engineering.key', os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(descriptor, 'wb') as output:
            output.write(stored)
            output.flush()
            os.fsync(output.fileno())
        sync_directory(staging)
        os.rename(staging, directory)
        sync_directory(directory.parent)
    return directory / 'jobs.db'


def restore(archive, directory, password, *, parents=()):
    directory = Path(directory)
    if directory.exists() or directory.is_symlink():
        raise ValueError('Restore requires a new destination directory and a stopped gateway')
    with verified_snapshot(archive, password, parents=parents) as (snapshot_path, key, _receipt):
        return _install_snapshot(snapshot_path, key, directory)


def restore_incremental(base_archive, delta_archive, directory, password):
    return restore(delta_archive, directory, password, parents=(base_archive,))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('backup', 'incremental-backup', 'verify',
                                           'verify-incremental', 'register', 'compact',
                                           'restore', 'restore-incremental'))
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path, nargs='?')
    parser.add_argument('--base', type=Path,
                        help='Compatibility full-base alias for incremental actions')
    parser.add_argument('--parent', type=Path, action='append', default=[],
                        help='Parent archive, repeated in order from the full backup to the immediate parent')
    args = parser.parse_args()
    verify_action = args.action in ('verify', 'verify-incremental')
    incremental_action = args.action in ('incremental-backup', 'verify-incremental', 'restore-incremental')
    if verify_action != (args.destination is None):
        parser.error('verify actions take only an archive; other actions require a destination')
    if incremental_action != (args.base is not None):
        parser.error('incremental actions require --base; other actions do not accept it')
    if args.base is not None and args.parent:
        parser.error('--base and --parent cannot be combined')
    if args.parent and args.action in {'register', 'compact'}:
        parser.error('History registration and compaction require a standalone full backup')
    from v14.engineering_incremental_backup import validate_parents
    try:
        validate_parents(args.parent)
    except ValueError as error:
        parser.error(str(error))
    parents = (args.base,) if incremental_action else args.parent
    password = getpass.getpass('Backup password: ')
    if args.action in ('backup', 'incremental-backup'):
        if password != getpass.getpass('Confirm backup password: '):
            raise ValueError('Passwords did not match')
        if args.action == 'backup':
            backup(args.source, args.destination, password, parents=parents)
        else:
            print(json.dumps(incremental_backup(args.source, args.base, args.destination, password), indent=2))
    elif verify_action:
        print(json.dumps(verify(args.source, password, parents=parents), indent=2))
    elif args.action == 'compact':
        from v14.engineering_cold_history import compact
        print(json.dumps(compact(args.source, args.destination, password), indent=2))
    elif args.action == 'register':
        print(json.dumps(register_history_archive(args.source, args.destination, password), indent=2))
    else:
        restore(args.source, args.destination, password, parents=parents)


if __name__ == '__main__':
    main()
