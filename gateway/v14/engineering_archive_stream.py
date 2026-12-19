"""Chunk-authenticated, bounded-memory snapshots. A complete final frame is mandatory."""
import base64
import hashlib
import json
import os
from pathlib import Path
import struct

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAGIC = b'github-engineering-backup-v2\n'
DELTA_MAGIC = b'github-engineering-backup-delta-v1\n'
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


def write_incremental_archive(base_snapshot, target_snapshot, destination, engineering_key, password, derive):
    """Encrypt only changed fixed-size regions while binding exact base and target bytes."""
    base_snapshot, target_snapshot, destination = map(Path, (base_snapshot, target_snapshot, destination))
    if not isinstance(engineering_key, bytes) or len(engineering_key) != 32:
        raise ValueError('Invalid engineering encryption key')
    base_size, target_size = base_snapshot.stat().st_size, target_snapshot.stat().st_size
    if not 0 < base_size <= MAX_DATABASE_BYTES or not 0 < target_size <= MAX_DATABASE_BYTES:
        raise ValueError('Incremental backup exceeds the streaming disk bound')
    base_digest, target_digest = file_digest(base_snapshot), file_digest(target_snapshot)
    target_chunks = (target_size + CHUNK_BYTES - 1) // CHUNK_BYTES
    changed = 0
    with base_snapshot.open('rb') as base, target_snapshot.open('rb') as target:
        for _ in range(target_chunks):
            if target.read(CHUNK_BYTES) != base.read(CHUNK_BYTES):
                changed += 1
    salt, prefix = os.urandom(16), os.urandom(4)
    header = json.dumps({
        'schema_version': 1, 'chunk_bytes': CHUNK_BYTES,
        'base_database_bytes': base_size, 'base_database_sha256': base_digest,
        'target_database_bytes': target_size, 'target_database_sha256': target_digest,
        'changed_chunks': changed, 'salt': base64.b64encode(salt).decode(),
        'nonce_prefix': base64.b64encode(prefix).decode()
    }, sort_keys=True, separators=(',', ':')).encode()
    if len(header) > MAX_HEADER_BYTES:
        raise ValueError('Invalid incremental backup header size')
    cipher = AESGCM(derive(password, salt))
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as output, base_snapshot.open('rb') as base, target_snapshot.open('rb') as target:
            output.write(DELTA_MAGIC + struct.pack('>I', len(header)) + header)
            sequence = 0

            def frame(plaintext):
                nonlocal sequence
                ordinal = sequence.to_bytes(8, 'big')
                encrypted = cipher.encrypt(prefix + ordinal, plaintext, DELTA_MAGIC + header + ordinal)
                output.write(struct.pack('>I', len(encrypted)))
                output.write(encrypted)
                sequence += 1

            observed = 0
            for index in range(target_chunks):
                target_block, base_block = target.read(CHUNK_BYTES), base.read(CHUNK_BYTES)
                if target_block != base_block:
                    frame(index.to_bytes(8, 'big') + target_block)
                    observed += 1
            if (observed != changed or file_digest(base_snapshot) != base_digest
                    or file_digest(target_snapshot) != target_digest):
                raise ValueError('Snapshot changed while creating incremental backup')
            frame(json.dumps({
                'complete': True, 'base_database_bytes': base_size,
                'base_database_sha256': base_digest, 'target_database_bytes': target_size,
                'target_database_sha256': target_digest, 'changed_chunks': changed,
                'engineering_key': base64.b64encode(engineering_key).decode()
            }, sort_keys=True, separators=(',', ':')).encode())
            output.flush()
            os.fsync(output.fileno())
        sync_directory(destination.parent)
        return {
            'base_database_sha256': base_digest, 'target_database_sha256': target_digest,
            'base_database_bytes': base_size, 'target_database_bytes': target_size,
            'changed_chunks': changed, 'total_chunks': target_chunks
        }
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


def apply_incremental_archive(base_snapshot, stream, destination, password, derive):
    """Authenticate a page delta and reconstruct its exact target in a new file."""
    base_snapshot, destination = Path(base_snapshot), Path(destination)

    def exact(length):
        value = stream.read(length)
        if len(value) != length:
            raise ValueError('Truncated authenticated incremental backup')
        return value

    if exact(len(DELTA_MAGIC)) != DELTA_MAGIC:
        raise ValueError('Unsupported incremental backup format')
    length = struct.unpack('>I', exact(4))[0]
    if not 1 <= length <= MAX_HEADER_BYTES:
        raise ValueError('Invalid incremental backup header size')
    raw_header = exact(length)
    header = json.loads(raw_header)
    if not isinstance(header, dict):
        raise ValueError('Invalid incremental backup header')
    base_size, target_size, changed = (header.get(name) for name in (
        'base_database_bytes', 'target_database_bytes', 'changed_chunks'))
    target_chunks = (target_size + CHUNK_BYTES - 1) // CHUNK_BYTES if type(target_size) is int and target_size > 0 else 0
    if (header.get('schema_version') != 1 or header.get('chunk_bytes') != CHUNK_BYTES
            or type(base_size) is not int or not 0 < base_size <= MAX_DATABASE_BYTES
            or type(target_size) is not int or not 0 < target_size <= MAX_DATABASE_BYTES
            or type(changed) is not int or not 0 <= changed <= target_chunks
            or base_snapshot.stat().st_size != base_size
            or file_digest(base_snapshot) != header.get('base_database_sha256')
            or not isinstance(header.get('target_database_sha256'), str)):
        raise ValueError('Incremental backup base or bounds do not match')
    salt = base64.b64decode(header['salt'], validate=True)
    prefix = base64.b64decode(header['nonce_prefix'], validate=True)
    if len(salt) != 16 or len(prefix) != 4:
        raise ValueError('Invalid incremental backup encryption metadata')
    cipher, sequence = AESGCM(derive(password, salt)), 0

    def frame(maximum):
        nonlocal sequence
        frame_length = struct.unpack('>I', exact(4))[0]
        if not 16 <= frame_length <= maximum + 16:
            raise ValueError('Invalid incremental backup frame size')
        ordinal = sequence.to_bytes(8, 'big')
        value = cipher.decrypt(prefix + ordinal, exact(frame_length), DELTA_MAGIC + raw_header + ordinal)
        sequence += 1
        return value

    # Authenticate before creating a target or copying a potentially large
    # parent. An unchanged delta starts with its completion manifest instead.
    first = frame(CHUNK_BYTES + 8 if changed else MAX_HEADER_BYTES)
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as output, base_snapshot.open('rb') as base:
            remaining = min(base_size, target_size)
            while remaining:
                block = base.read(min(CHUNK_BYTES, remaining))
                if not block:
                    raise ValueError('Verified parent changed during reconstruction')
                output.write(block)
                remaining -= len(block)
            previous = -1
            for ordinal in range(changed):
                payload = first if ordinal == 0 else frame(CHUNK_BYTES + 8)
                if len(payload) < 8:
                    raise ValueError('Invalid incremental backup chunk')
                index, block = int.from_bytes(payload[:8], 'big'), payload[8:]
                offset = index * CHUNK_BYTES
                expected = min(CHUNK_BYTES, target_size - offset) if offset < target_size else 0
                if index <= previous or expected <= 0 or len(block) != expected:
                    raise ValueError('Incremental backup chunk does not match its authenticated position')
                output.seek(offset)
                output.write(block)
                previous = index
            output.truncate(target_size)
            manifest = json.loads(frame(MAX_HEADER_BYTES) if changed else first)
            key = base64.b64decode(manifest.get('engineering_key', ''), validate=True) if isinstance(manifest, dict) else b''
            if (not isinstance(manifest, dict) or manifest.get('complete') is not True
                    or manifest.get('base_database_bytes') != base_size
                    or manifest.get('base_database_sha256') != header.get('base_database_sha256')
                    or manifest.get('target_database_bytes') != target_size
                    or manifest.get('target_database_sha256') != header.get('target_database_sha256')
                    or manifest.get('changed_chunks') != changed or len(key) != 32 or stream.read(1)):
                raise ValueError('Incremental backup final manifest is incomplete or inconsistent')
            output.flush()
            os.fsync(output.fileno())
        if file_digest(destination) != header['target_database_sha256']:
            raise ValueError('Incremental backup target digest does not match')
        return key, {
            'base_database_sha256': header['base_database_sha256'],
            'target_database_sha256': header['target_database_sha256'],
            'base_database_bytes': base_size, 'target_database_bytes': target_size,
            'changed_chunks': changed, 'total_chunks': target_chunks
        }
    except BaseException:
        destination.unlink(missing_ok=True)
        raise
