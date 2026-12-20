"""Short-lived, peer-bound requests to ask the PC owner for access.

An offer is public and grants nothing. The device signs a claim over pinned
TLS, and the Windows owner compares the display code before granting access.
"""
import hashlib
import hmac
import json
import os
import re
import secrets
import time
from urllib.parse import urlsplit

from desktop.account_address import tag
from desktop.configuration import gateway_automation, private_lan_ip
from desktop.control_store import ControlError

LIFETIME = 180


def match_text(installation, fingerprint, ticket_hash, public_key):
    data = '\n'.join((installation, fingerprint, ticket_hash, public_key))
    code = hashlib.sha256(data.encode('utf-8')).hexdigest().upper()
    return ' '.join((code[:4], code[4:8], code[8:12]))


def _proof(secret, installation, endpoint, fingerprint, port, peer, expires, nonce):
    return tag(secret.encode('utf-8'), 'gateway approval v1', installation, endpoint, fingerprint,
               port, peer, expires, nonce)


def offer(root, peer, host, port, installation):
    from desktop.control_server import pairing_link
    secret = os.environ.get('GATEWAY_MANAGEMENT_TOKEN')
    if (not secret or not private_lan_ip(peer) or not private_lan_ip(host)
            or not port or not gateway_automation(root)['automatic']):
        return None
    try:
        listener = json.loads((root / 'data' / 'account-address-listener.json').read_text(encoding='utf-8'))
        endpoint, fingerprint = listener['endpoint'], listener['fingerprint']
        address = urlsplit(endpoint)
        if (address.scheme != 'https' or address.hostname != host or not address.port
                or not re.fullmatch('[0-9a-f]{64}', fingerprint)):
            return None
    except (OSError, ValueError, TypeError, KeyError):
        return None
    expires, nonce = int(time.time()) + LIFETIME, secrets.token_hex(12)
    mac = _proof(secret, installation, endpoint, fingerprint, port, peer, expires, nonce)
    code = f'ask_{expires}_{nonce}_{mac}'
    return pairing_link(dict(installation_id=installation, gateway_port=port, expires_at=expires,
                             code=code), endpoint, fingerprint)


def verify(controller, peer, installation, ticket):
    parts = re.fullmatch(r'ask_([0-9]{10})_([a-f0-9]{24})_([a-f0-9]{64})', ticket)
    secret = getattr(controller.supervisor, 'token', None)
    port = controller.connection_port()
    now = time.time()
    if (not parts or not secret or not port or not private_lan_ip(peer)
            or not private_lan_ip(urlsplit(controller.endpoint).hostname)
            or not now < int(parts[1]) <= now + LIFETIME
            or not gateway_automation(controller.store.root)['automatic']):
        raise ControlError('approval_unavailable', 401)
    expected = _proof(secret, installation, controller.endpoint, controller.fingerprint,
                      port, peer, parts[1], parts[2])
    if not hmac.compare_digest(parts[3], expected):
        raise ControlError('approval_unverified', 403)
    return int(parts[1])
