"""Keep owned Windows MCP documents sealed across reads and enablement edits."""
import base64
import hashlib
import json
from pathlib import Path
import secrets
import sys

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from desktop.configuration import atomic_json

FORMAT = 'gateway.windows-mcp.v1'
LIMIT = 2 * 1024 * 1024


def _protect(data, encrypt):
    from desktop.control_security import _dpapi
    return _dpapi(data, encrypt)


def _context(path):
    return (FORMAT + ':' + str(path.resolve()).casefold()).encode()


def _seal(path, config):
    plain = json.dumps(config, ensure_ascii=False, separators=(',', ':')).encode()
    if len(plain) > LIMIT:
        raise ValueError('Add-on configuration exceeds 2 MiB')
    key, nonce = secrets.token_bytes(32), secrets.token_bytes(12)
    payload = nonce + AESGCM(key).encrypt(nonce, plain, _context(path))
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
    protected = isinstance(config, dict) and config.get('format') == FORMAT
    if protected:
        try:
            if set(config) != {'format', 'wrapped', 'payload'}:
                raise ValueError()
            key = _protect(base64.b64decode(config['wrapped'], validate=True), False)
            payload = base64.b64decode(config['payload'], validate=True)
            if len(key) != 32 or not 28 <= len(payload) <= LIMIT + 28:
                raise ValueError()
            config = json.loads(AESGCM(key).decrypt(payload[:12], payload[12:], _context(path)))
        except (InvalidTag, OSError, ValueError, TypeError, AttributeError):
            raise ValueError('Restore the protected add-on configuration under its original Windows account.') from None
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
    if sys.platform != 'win32':
        if not path.exists():
            atomic_json(path, {'mcpServers': {}})
        return
    if path.exists():
        config, original, protected = _open(path)
        if protected:
            return
    else:
        config, original = {'mcpServers': {}}, None
    sealed = _seal(path, config)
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
    atomic_json(path, _seal(path, config) if protected else config)
    return load_addons(path)[1]
