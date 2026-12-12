"""Authenticate external MCP server configurations and their advertised tools."""
import hashlib
import json
import os
from pathlib import Path
import re
import stat
from functools import lru_cache

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey


SCHEMA = 'gateway.mcp-manifest.v1'
FIELD = 'signedManifest'
KEY_ENV = 'GATEWAY_MCP_MANIFEST_PUBLIC_KEY'
FILES_FIELD = 'signedFiles'
REQUIRE_FILES_ENV = 'GATEWAY_MCP_REQUIRE_SIGNED_FILES'
MAX_FILE_BYTES = 256 * 1024 * 1024
MAX_TOTAL_FILE_BYTES = 512 * 1024 * 1024


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False).encode('utf-8')


def signing_payload(server, config, catalog_sha256):
    settings = {key: value for key, value in config.items() if key != FIELD}
    return canonical({'schema': SCHEMA, 'server': server, 'config_sha256': hashlib.sha256(canonical(settings)).hexdigest(),
                      'catalog_sha256': catalog_sha256})


def catalog_digest(rows):
    if not all(isinstance(row, dict) and isinstance(row.get('name'), str) for row in rows):
        raise ValueError('Invalid tool in signed MCP catalog')
    if len({row['name'] for row in rows}) != len(rows):
        raise ValueError('Duplicate tool in signed MCP catalog')
    return hashlib.sha256(canonical(sorted(rows, key=lambda row: row['name']))).hexdigest()


@lru_cache(maxsize=256)
def verified(key, signature, payload):
    try:
        Ed25519PublicKey.from_public_bytes(bytes.fromhex(key)).verify(bytes.fromhex(signature), payload)
    except InvalidSignature:
        return False
    return True


def admitted(server, config, key):
    if FIELD not in config and key is None:
        return True
    manifest = config.get(FIELD)
    if (not isinstance(key, str) or not re.fullmatch('[a-fA-F0-9]{64}', key)
            or not isinstance(manifest, dict) or set(manifest) != {'schema', 'catalog_sha256', 'signature'}
            or manifest['schema'] != SCHEMA):
        return False
    digest, signature = manifest['catalog_sha256'], manifest['signature']
    if (not isinstance(digest, str) or not re.fullmatch('[a-f0-9]{64}', digest)
            or not isinstance(signature, str) or not re.fullmatch('[a-fA-F0-9]{128}', signature)):
        return False
    try:
        return verified(key, signature, signing_payload(server, config, digest))
    except (TypeError, ValueError, RecursionError):
        return False


def file_digest(path):
    """Hash a stable regular file, without unbounded reads or following a final symlink."""
    path = Path(path)
    if not path.is_absolute():
        raise ValueError('Signed MCP files require canonical absolute regular-file paths')
    before = path.lstat()
    if stat.S_ISLNK(before.st_mode):
        raise ValueError('Signed MCP files require canonical absolute regular-file paths')
    if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= MAX_FILE_BYTES:
        raise ValueError('Signed MCP file exceeds its regular-file bound')

    def identity(row):
        return row.st_dev, row.st_ino, row.st_size, row.st_mtime_ns, stat.S_IFMT(row.st_mode)

    digest = hashlib.sha256()
    with path.open('rb') as stream:
        opened = os.fstat(stream.fileno())
        if identity(opened) != identity(before):
            raise ValueError('Signed MCP file changed before verification')
        count = 0
        while chunk := stream.read(1024 * 1024):
            count += len(chunk)
            if count > MAX_FILE_BYTES:
                raise ValueError('Signed MCP file exceeds its byte bound')
            digest.update(chunk)
        after = os.fstat(stream.fileno())
    current = path.lstat()
    # Windows path and handle queries can disagree on ctime. Check stability
    # within each source while binding both observations to the same file.
    if (count != before.st_size or identity(opened) != identity(after) or identity(after) != identity(current)
            or before.st_ctime_ns != current.st_ctime_ns or opened.st_ctime_ns != after.st_ctime_ns
            or (os.name != 'nt' and before.st_ctime_ns != opened.st_ctime_ns)):
        raise ValueError('Signed MCP file changed during verification')
    return digest.hexdigest(), count


def pinned_files(config, paths):
    """Operator-side preparation; the returned map is covered by the configuration signature."""
    command = config.get('command')
    if not isinstance(command, str) or not Path(command).is_absolute():
        raise ValueError('File-pinned MCP connections require an absolute command path')
    files = sorted({str(Path(path).resolve(strict=True)) for path in [command, *paths]})
    if not 1 <= len(files) <= 32:
        raise ValueError('Pin the command and at most 31 additional MCP files')
    result, total = {}, 0
    for path in files:
        digest, size = file_digest(path)
        total += size
        if total > MAX_TOTAL_FILE_BYTES:
            raise ValueError('Signed MCP files exceed the combined byte bound')
        result[path] = digest
    return result


def guard_files(config):
    """Recheck signed local artifacts immediately before spawn and physical dispatch.

    This checks the explicit operator-approved files. Dependencies outside that
    inventory, in-memory modification and an administrator racing process launch
    remain host installation responsibilities; this is not an executable sandbox.
    """
    required = os.environ.get(REQUIRE_FILES_ENV, '').lower() in {'1', 'true', 'yes'}
    files = config.get(FILES_FIELD)
    if files is None and not required:
        return
    command = config.get('command')
    if (not isinstance(files, dict) or not 1 <= len(files) <= 32
            or not isinstance(command, str) or not Path(command).is_absolute()):
        raise PermissionError('Signed MCP executable inventory is required')
    try:
        resolved_command = str(Path(command).resolve(strict=True))
        if resolved_command not in files:
            raise ValueError('The launched executable is absent from the signed inventory')
        total = 0
        for path, expected in files.items():
            if (not isinstance(path, str) or not isinstance(expected, str)
                    or not re.fullmatch('[a-f0-9]{64}', expected)
                    or str(Path(path).resolve(strict=True)) != path):
                raise ValueError('Invalid signed MCP file identity')
            digest, size = file_digest(path)
            total += size
            if digest != expected or total > MAX_TOTAL_FILE_BYTES:
                raise ValueError('Signed MCP executable inventory changed')
    except (OSError, TypeError, ValueError, RuntimeError) as error:
        raise PermissionError('Signed MCP executable inventory could not be verified') from error


def guard_dispatch(runtime, server, config, method, params):
    key = os.environ.get(KEY_ENV)
    if key is None and FIELD not in config:
        if FILES_FIELD in config or os.environ.get(REQUIRE_FILES_ENV, '').lower() in {'1', 'true', 'yes'}:
            raise PermissionError('Executable pins require a host-authenticated MCP manifest')
        return
    if not admitted(server, config, key) or runtime.load_mcp_config().get(server) != config:
        raise PermissionError('Signed MCP configuration changed before dispatch')
    guard_files(config)
    if method == 'tools/list':
        return
    catalogue = getattr(runtime, 'gateway_catalogue', None)
    if (method != 'tools/call' or not catalogue or not isinstance(params, dict)
            or not catalogue.execution_contract(server, config, params.get('name'))):
        raise PermissionError('Tool is absent from the currently verified MCP catalog')


def install_signed_manifests(runtime):
    load_config = runtime.load_mcp_config
    session_signature = runtime.mcp_server_config_signature

    def load():
        key = os.environ.get(KEY_ENV)
        return {name: cfg for name, cfg in load_config().items() if admitted(name, cfg, key)}

    def signature(name, cfg):
        if FIELD in cfg:
            return hashlib.sha256(canonical(cfg)).hexdigest()
        return session_signature(name, cfg)

    runtime.load_mcp_config = load
    runtime.mcp_server_config_signature = signature
