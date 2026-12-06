"""Chunk-authenticated, bounded-memory snapshots. A complete final frame is mandatory."""
import base64
import hashlib
import json
import os
from pathlib import Path
import struct

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAGIC = b'github-engineering-backup-v2\n'
CHUNK_BYTES = 1024 * 1024
MAX_DATABASE_BYTES = 64 * 1024 * 1024 * 1024
MAX_HEADER_BYTES = 4096


def file_digest(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(CHUNK_BYTES), b''):
            digest.update(block)
    return digest.hexdigest()


def sync_directory(path):
    if os.name != 'nt':
        descriptor = os.open(path, os.O_RDONLY | getattr(os, 'O_DIRECTORY', 0))
        try:
            os.fsync(descriptor)
        finally:
            os.close(descriptor)


def write_archive(snapshot, destination, engineering_key, password, derive):
    size = snapshot.stat().st_size
    if not 0 < size <= MAX_DATABASE_BYTES:
        raise ValueError('Backup exceeds the streaming disk bound')
    salt, prefix = os.urandom(16), os.urandom(4)
    header = json.dumps({'schema_version': 2, 'chunk_bytes': CHUNK_BYTES, 'database_bytes': size,
                         'salt': base64.b64encode(salt).decode(), 'nonce_prefix': base64.b64encode(prefix).decode()},
                        sort_keys=True, separators=(',', ':')).encode()
    cipher = AESGCM(derive(password, salt))
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as target, snapshot.open('rb') as source:
            target.write(MAGIC + struct.pack('>I', len(header)) + header)
            digest, total, sequence = hashlib.sha256(), 0, 0
            def frame(plaintext):
                nonlocal sequence
                ordinal = sequence.to_bytes(8, 'big')
                encrypted = cipher.encrypt(prefix + ordinal, plaintext, MAGIC + header + ordinal)
                target.write(struct.pack('>I', len(encrypted)))
                target.write(encrypted)
                sequence += 1
            for block in iter(lambda: source.read(CHUNK_BYTES), b''):
                digest.update(block)
                total += len(block)
                frame(block)
            if total != size:
                raise ValueError('Snapshot changed while archiving')
            frame(json.dumps({'complete': True, 'database_bytes': total, 'database_sha256': digest.hexdigest(),
                              'engineering_key': base64.b64encode(engineering_key).decode()},
                             sort_keys=True, separators=(',', ':')).encode())
            target.flush()
            os.fsync(target.fileno())
        sync_directory(destination.parent)
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


def decrypt_archive(stream, destination, password, derive):
    def exact(length):
        value = stream.read(length)
        if len(value) != length:
            raise ValueError('Truncated authenticated backup')
        return value
    if exact(len(MAGIC)) != MAGIC:
        raise ValueError('Unsupported backup format')
    length = struct.unpack('>I', exact(4))[0]
    if not 1 <= length <= MAX_HEADER_BYTES:
        raise ValueError('Invalid backup header size')
    raw_header = exact(length)
    header = json.loads(raw_header)
    if not isinstance(header, dict):
        raise ValueError('Invalid backup header')
    size = header.get('database_bytes')
    if (header.get('schema_version') != 2 or header.get('chunk_bytes') != CHUNK_BYTES
            or type(size) is not int or not 0 < size <= MAX_DATABASE_BYTES):
        raise ValueError('Backup exceeds the streaming disk bound')
    salt = base64.b64decode(header['salt'], validate=True)
    prefix = base64.b64decode(header['nonce_prefix'], validate=True)
    if len(salt) != 16 or len(prefix) != 4:
        raise ValueError('Invalid backup encryption metadata')
    cipher = AESGCM(derive(password, salt))
    sequence = 0
    def frame(maximum):
        nonlocal sequence
        length = struct.unpack('>I', exact(4))[0]
        if not 16 <= length <= maximum + 16:
            raise ValueError('Invalid backup frame size')
        ordinal = sequence.to_bytes(8, 'big')
        value = cipher.decrypt(prefix + ordinal, exact(length), MAGIC + raw_header + ordinal)
        sequence += 1
        return value
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        digest, total = hashlib.sha256(), 0
        with os.fdopen(descriptor, 'wb') as target:
            while total < size:
                expected = min(CHUNK_BYTES, size - total)
                block = frame(expected)
                if len(block) != expected:
                    raise ValueError('Backup chunk length does not match its authenticated position')
                target.write(block)
                total += len(block)
                digest.update(block)
            manifest = json.loads(frame(MAX_HEADER_BYTES))
            if not isinstance(manifest, dict):
                raise ValueError('Invalid backup final manifest')
            key = base64.b64decode(manifest.get('engineering_key', ''), validate=True)
            if (manifest.get('complete') is not True or manifest.get('database_bytes') != total
                    or manifest.get('database_sha256') != digest.hexdigest() or len(key) != 32 or stream.read(1)):
                raise ValueError('Backup final manifest is incomplete or inconsistent')
            target.flush()
            os.fsync(target.fileno())
        return key
    except BaseException:
        destination.unlink(missing_ok=True)
        raise
