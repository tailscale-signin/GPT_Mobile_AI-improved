"""Authenticated changed-block archives bound to one exact verified parent snapshot."""
import base64
import hashlib
import hmac
import json
import os
from pathlib import Path
import struct

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from v14.engineering_archive_stream import MAX_DATABASE_BYTES, MAX_HEADER_BYTES, file_digest, sync_directory

MAGIC = b'github-engineering-backup-v3\n'
CHUNK_BYTES = 64 * 1024
MAX_CHAIN_ARCHIVES = 32


def validate_parents(parents):
    if not isinstance(parents, (list, tuple)) or len(parents) >= MAX_CHAIN_ARCHIVES:
        raise ValueError('Incremental archive chain exceeds the supported bound; create a new full backup')


def write_incremental(snapshot, destination, parent, engineering_key, password, derive):
    """Publish only changed blocks; the unchanged bytes remain in the selected parent."""
    snapshot, destination, parent = Path(snapshot), Path(destination), Path(parent)
    size, parent_size = snapshot.stat().st_size, parent.stat().st_size
    if not 0 < size <= MAX_DATABASE_BYTES or not 0 < parent_size <= MAX_DATABASE_BYTES:
        raise ValueError('Backup exceeds the incremental disk bound')
    if len(engineering_key) != 32:
        raise ValueError('Invalid engineering encryption key')
    salt, prefix = os.urandom(16), os.urandom(4)
    header = json.dumps({
        'schema_version': 3, 'chunk_bytes': CHUNK_BYTES, 'database_bytes': size,
        'parent_database_bytes': parent_size, 'parent_database_sha256': file_digest(parent),
        'salt': base64.b64encode(salt).decode(), 'nonce_prefix': base64.b64encode(prefix).decode()
    }, sort_keys=True, separators=(',', ':')).encode()
    cipher = AESGCM(derive(password, salt))
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as target, snapshot.open('rb') as source, parent.open('rb') as previous:
            target.write(MAGIC + struct.pack('>I', len(header)) + header)
            digest, total, sequence, changed_bytes = hashlib.sha256(), 0, 0, 0

            def frame(plaintext):
                nonlocal sequence
                ordinal = sequence.to_bytes(8, 'big')
                encrypted = cipher.encrypt(prefix + ordinal, plaintext, MAGIC + header + ordinal)
                target.write(struct.pack('>I', len(encrypted)))
                target.write(encrypted)
                sequence += 1

            for block in iter(lambda: source.read(CHUNK_BYTES), b''):
                digest.update(block)
                if previous.read(len(block)) != block:
                    frame(b'P' + struct.pack('>Q', total) + block)
                    changed_bytes += len(block)
                total += len(block)
            if total != size:
                raise ValueError('Snapshot changed while archiving')
            frame(b'C' + json.dumps({
                'complete': True, 'database_bytes': total, 'database_sha256': digest.hexdigest(),
                'changed_blocks': sequence, 'changed_bytes': changed_bytes,
                'engineering_key': base64.b64encode(engineering_key).decode()
            }, sort_keys=True, separators=(',', ':')).encode())
            target.flush()
            os.fsync(target.fileno())
        sync_directory(destination.parent)
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


def decrypt_incremental(stream, destination, parent, parent_key, password, derive):
    """Reconstruct privately, then authenticate the entire result before exposing it."""
    destination, parent = Path(destination), Path(parent)

    def exact(length):
        value = stream.read(length)
        if len(value) != length:
            raise ValueError('Truncated authenticated incremental backup')
        return value

    if exact(len(MAGIC)) != MAGIC:
        raise ValueError('Unsupported incremental backup format')
    length = struct.unpack('>I', exact(4))[0]
    if not 1 <= length <= MAX_HEADER_BYTES:
        raise ValueError('Invalid incremental backup header size')
    raw_header = exact(length)
    header = json.loads(raw_header)
    if not isinstance(header, dict):
        raise ValueError('Invalid incremental backup header')
    size, parent_size = header.get('database_bytes'), header.get('parent_database_bytes')
    if (header.get('schema_version') != 3 or header.get('chunk_bytes') != CHUNK_BYTES
            or type(size) is not int or not 0 < size <= MAX_DATABASE_BYTES
            or type(parent_size) is not int or not 0 < parent_size <= MAX_DATABASE_BYTES
            or parent_size != parent.stat().st_size
            or header.get('parent_database_sha256') != file_digest(parent)):
        raise ValueError('Incremental backup requires its exact verified parent snapshot')
    salt = base64.b64decode(header['salt'], validate=True)
    prefix = base64.b64decode(header['nonce_prefix'], validate=True)
    if len(salt) != 16 or len(prefix) != 4:
        raise ValueError('Invalid incremental backup encryption metadata')
    cipher = AESGCM(derive(password, salt))
    sequence = 0

    def frame():
        nonlocal sequence
        length = struct.unpack('>I', exact(4))[0]
        if not 17 <= length <= CHUNK_BYTES + 9 + 16:
            raise ValueError('Invalid incremental backup frame size')
        ordinal = sequence.to_bytes(8, 'big')
        value = cipher.decrypt(prefix + ordinal, exact(length), MAGIC + raw_header + ordinal)
        sequence += 1
        return value

    # Authenticate the first frame before copying or extending a parent file.
    value = frame()
    descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_RDWR, 0o600)
    try:
        changed_blocks, changed_bytes, last_offset = 0, 0, -1
        with os.fdopen(descriptor, 'w+b') as target, parent.open('rb') as previous:
            # Copy only bytes retained by the target; shrinking does not require
            # a second full-size snapshot, and memory stays bounded by one block.
            remaining = min(parent_size, size)
            while remaining:
                block = previous.read(min(CHUNK_BYTES, remaining))
                if not block:
                    raise ValueError('Verified parent changed during reconstruction')
                target.write(block)
                remaining -= len(block)
            target.truncate(size)
            while value[:1] == b'P':
                if len(value) < 10:
                    raise ValueError('Invalid incremental block')
                offset = struct.unpack('>Q', value[1:9])[0]
                block = value[9:]
                if (offset <= last_offset or offset % CHUNK_BYTES or offset >= size
                        or len(block) != min(CHUNK_BYTES, size - offset)):
                    raise ValueError('Incremental block position or length is invalid')
                target.seek(offset)
                target.write(block)
                last_offset = offset
                changed_blocks += 1
                changed_bytes += len(block)
                value = frame()
            if value[:1] != b'C' or len(value) > MAX_HEADER_BYTES:
                raise ValueError('Missing incremental completion manifest')
            manifest = json.loads(value[1:])
            if not isinstance(manifest, dict):
                raise ValueError('Invalid incremental completion manifest')
            key = base64.b64decode(manifest.get('engineering_key', ''), validate=True)
            target.flush()
            target.seek(0)
            digest = hashlib.sha256()
            for block in iter(lambda: target.read(CHUNK_BYTES), b''):
                digest.update(block)
            if (manifest.get('complete') is not True or manifest.get('database_bytes') != size
                    or manifest.get('database_sha256') != digest.hexdigest()
                    or type(manifest.get('changed_blocks')) is not int or manifest['changed_blocks'] != changed_blocks
                    or type(manifest.get('changed_bytes')) is not int or manifest['changed_bytes'] != changed_bytes
                    or len(key) != 32 or not hmac.compare_digest(key, parent_key) or stream.read(1)):
                raise ValueError('Incremental final manifest is incomplete or inconsistent')
            os.fsync(target.fileno())
        return key, {'incremental': True, 'changed_blocks': changed_blocks, 'changed_bytes': changed_bytes,
                     'parent_database_sha256': header['parent_database_sha256']}
    except BaseException:
        destination.unlink(missing_ok=True)
        raise
