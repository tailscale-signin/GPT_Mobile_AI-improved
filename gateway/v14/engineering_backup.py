"""Password-encrypted offline backup, read-only verification and restore into a NEW directory."""
import argparse
import base64
from contextlib import closing
import getpass
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import tempfile

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.scrypt import Scrypt
from v14.engineering_crypto import EngineeringCipher

AAD = b'github-engineering-backup-v1'
LIMIT = 512 * 1024 * 1024


def derive(password, salt):
    if not isinstance(password, str) or len(password) < 12:
        raise ValueError('Use a backup password of at least 12 characters')
    return Scrypt(salt=salt, length=32, n=32768, r=8, p=1).derive(password.encode())


def backup(database, destination, password):
    database, destination = Path(database).absolute(), Path(destination)
    if not database.is_file() or database.is_symlink():
        raise ValueError('Select an existing gateway database')
    with closing(sqlite3.connect(database.as_uri() + '?mode=ro', uri=True)) as source, closing(sqlite3.connect(':memory:')) as snapshot:
        source.backup(snapshot)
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
    if archive.stat().st_size > LIMIT * 2:
        raise ValueError('Backup exceeds the restore bound')
    raw = archive.read_bytes()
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
    parser.add_argument('action', choices=('backup', 'verify', 'restore'))
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path, nargs='?')
    args = parser.parse_args()
    if (args.action == 'verify') != (args.destination is None):
        parser.error('verify takes only an archive; backup and restore require a destination')
    password = getpass.getpass('Backup password: ')
    if args.action == 'backup':
        if password != getpass.getpass('Confirm backup password: '):
            raise ValueError('Passwords did not match')
        backup(args.source.resolve(), args.destination, password)
    elif args.action == 'verify':
        print(json.dumps(verify(args.source, password), indent=2))
    else:
        restore(args.source, args.destination, password)


if __name__ == '__main__':
    main()
