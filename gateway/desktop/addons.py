"""Keep Gateway-owned MCP documents sealed across reads and enablement edits."""
import base64
import hashlib
import json
import os
import stat
from pathlib import Path
import secrets
import sys

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from desktop.configuration import atomic_json

FORMAT = 'gateway.windows-mcp.v1'
POSIX_FORMAT = 'gateway.posix-mcp.v1'
LIMIT = 2 * 1024 * 1024


def _protect(data, encrypt):
    from desktop.control_security import _dpapi
    return _dpapi(data, encrypt)


def _posix_key(path, *, create):
    """Read a separate account-private key. Never regenerate on decryption."""
    if os.name != 'posix' or not hasattr(os, 'O_NOFOLLOW'):
        raise ValueError('This account cannot open POSIX add-on credentials')
    directory = path.parent / '.gateway-credentials'
    if create:
        directory.mkdir(mode=0o700, exist_ok=True)
    fd = os.open(directory, os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY)
    try:
        owner = os.fstat(fd)
        if owner.st_uid != os.geteuid() or owner.st_mode & 0o077:
            raise ValueError('Add-on key directory must be private to this account')
        name = 'addons.aes256'
        if create:
            try:
                new = os.open(name, os.O_EXCL | os.O_CREAT | os.O_NOFOLLOW | os.O_WRONLY, 0o600, dir_fd=fd)
            except FileExistsError:
                pass
            else:
                with os.fdopen(new, 'wb') as stream:
                    stream.write(secrets.token_bytes(32))
                    stream.flush()
                    os.fsync(stream.fileno())
                os.fsync(fd)
        keyfd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
        with os.fdopen(keyfd, 'rb') as stream:
            info = os.fstat(stream.fileno())
            if (not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid()
                    or info.st_mode & 0o077 or info.st_nlink != 1 or info.st_size != 32):
                raise ValueError('Invalid or shared add-on key')
            key = stream.read(33)
            if len(key) != 32:
                raise ValueError('Invalid add-on key')
            return key
    finally:
        os.close(fd)


def _context(path, kind):
    location = str(path.resolve())
    return (kind + ':' + (location.casefold() if kind == FORMAT else location)).encode()


def _seal(path, config, kind, *, create=False):
    plain = json.dumps(config, ensure_ascii=False, separators=(',', ':')).encode()
    if len(plain) > LIMIT:
        raise ValueError('Add-on configuration exceeds 2 MiB')
    key = _posix_key(path, create=create) if kind == POSIX_FORMAT else secrets.token_bytes(32)
    nonce = secrets.token_bytes(12)
    payload = nonce + AESGCM(key).encrypt(nonce, plain, _context(path, kind))
    if kind == POSIX_FORMAT:
        checked = AESGCM(_posix_key(path, create=False)).decrypt(nonce, payload[12:], _context(path, kind))
        if not secrets.compare_digest(checked, plain):
            raise ValueError('The account could not verify the add-on key')
        return {'format': kind, 'payload': base64.b64encode(payload).decode()}
    wrapped = _protect(key, True)
    if not wrapped or not secrets.compare_digest(key, _protect(wrapped, False)):
        raise ValueError('The account could not verify the protected add-on key')
    return {'format': FORMAT, 'wrapped': base64.b64encode(wrapped).decode(),
            'payload': base64.b64encode(payload).decode()}


def _open(path):
    path = Path(path)
    if path.stat().st_size > 3 * 1024 * 1024:
        raise ValueError('Add-on configuration exceeds its storage limit')
    raw = path.read_bytes()
    config = json.loads(raw)
    kind = config.get('format') if isinstance(config, dict) else None
    protected = kind if kind in (FORMAT, POSIX_FORMAT) else None
    if protected:
        try:
            if kind == POSIX_FORMAT:
                if set(config) != {'format', 'payload'}:
                    raise ValueError()
                key = _posix_key(path, create=False)
            else:
                if set(config) != {'format', 'wrapped', 'payload'}:
                    raise ValueError()
                key = _protect(base64.b64decode(config['wrapped'], validate=True), False)
            payload = base64.b64decode(config['payload'], validate=True)
            if len(key) != 32 or not 28 <= len(payload) <= LIMIT + 28:
                raise ValueError()
            config = json.loads(AESGCM(key).decrypt(payload[:12], payload[12:], _context(path, kind)))
        except (InvalidTag, OSError, ValueError, TypeError, AttributeError):
            raise ValueError('Restore the protected add-on configuration with its original account and key.') from None
    elif len(raw) > LIMIT:
        raise ValueError('Add-on configuration exceeds 2 MiB')
    servers = config.get('mcpServers') if isinstance(config, dict) else None
    if not isinstance(servers, dict) or len(servers) > 128 or any(not isinstance(v, dict) for v in servers.values()):
        raise ValueError('Choose a JSON configuration containing an mcpServers object')
    return config, hashlib.sha256(raw).hexdigest(), protected


def managed_config(path):
    """Upgrade only the Gateway-owned file. Never rewrite an external MCP client's configuration."""
    if path.is_symlink():
        raise ValueError('The managed configuration must be a regular file')
    if path.exists():
        config, original, protected = _open(path)
        if protected:
            return
    else:
        config, original = {'mcpServers': {}}, None
    sealed = _seal(path, config, FORMAT if sys.platform == 'win32' else POSIX_FORMAT, create=True)
    if path.is_symlink() or (hashlib.sha256(path.read_bytes()).hexdigest() if path.exists() else None) != original:
        raise ValueError('Add-on configuration changed during protection')
    atomic_json(path, sealed)


def load_addons(path):
    return _open(path)[:2]


def save_addons(path, expected, enabled):
    path = Path(path)
    config, current, protected = _open(path)
    if current != expected:
        raise ValueError('The add-on file changed. Reload it before saving your changes.')
    if set(enabled) - config['mcpServers'].keys() or any(type(value) is not bool for value in enabled.values()):
        raise ValueError('Invalid add-on selection')
    for name, value in enabled.items():
        config['mcpServers'][name]['disabled'] = not value
    document = _seal(path, config, protected) if protected else config
    if path.is_symlink() or hashlib.sha256(path.read_bytes()).hexdigest() != current:
        raise ValueError('The add-on file changed during the edit')
    atomic_json(path, document)
    return load_addons(path)[1]
