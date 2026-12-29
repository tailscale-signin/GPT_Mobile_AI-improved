"""Short-lived, peer-bound requests to ask the PC owner for access.

An offer is public and grants nothing. The device signs a claim over pinned
TLS, and the Windows owner compares the display code before granting access.
"""
from contextlib import contextmanager
import hashlib
import hmac
import json
import os
import re
import secrets
import stat
import time
from urllib.parse import urlsplit

from desktop.account_address import tag
from desktop.configuration import atomic_json, gateway_automation, private_lan_ip
from desktop.control_store import ControlError
from v14.account_connection import overlay

LIFETIME = 180


def popup_available(root):
    """The native window refreshes a marker every five seconds, including in the tray."""
    marker = root / 'data' / 'phone-approval-listening.json'
    try:
        # Read the timestamp before sampling the clock. A concurrent refresh
        # must not briefly look like a heartbeat from the future.
        info = marker.lstat()
        return stat.S_ISREG(info.st_mode) and 0 <= time.time() - info.st_mtime <= 15
    except OSError:
        return False


def signal_request_change(root, *, required=False):
    # The desktop retrieves the list via IPC and the same serialized store.
    # The wake-up file carries no identity or approval authority.
    try:
        atomic_json(root / 'data' / 'phone-approval-ready.json', {'signal': secrets.token_hex(16)},
                    retry_windows_sharing=True)
    except OSError:
        if required:
            raise ControlError('pairing_popup_unavailable', 409) from None
        # Devices can still refresh the list for a code claim or cancellation.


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
    if (not secret or not private_lan_ip(peer) or not private_lan_ip(host) or overlay(peer) or overlay(host)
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
    host = urlsplit(controller.endpoint).hostname
    if (not parts or not secret or not port or not private_lan_ip(peer) or overlay(peer)
            or not private_lan_ip(host) or overlay(host)
            or not now < int(parts[1]) <= now + LIFETIME
            or not gateway_automation(controller.store.root)['automatic']):
        raise ControlError('approval_unavailable', 401)
    expected = _proof(secret, installation, controller.endpoint, controller.fingerprint,
                      port, peer, parts[1], parts[2])
    if not hmac.compare_digest(parts[3], expected):
        raise ControlError('approval_unverified', 403)
    return int(parts[1])


class PairingCode:
    """One pending local challenge. The signed ticket and owner approval remain mandatory."""

    ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
    ATTEMPTS = 5

    def __init__(self, clock=time.monotonic):
        import threading
        self._clock = clock
        self._lock = threading.Lock()
        self._value = ''
        self._deadline = 0
        self._remaining = 0

    def show(self, rotate=False):
        import math
        with self._lock:
            now = self._clock()
            if rotate or not self._remaining or now >= self._deadline:
                value = ''.join(secrets.choice(self.ALPHABET) for _ in range(4))
                if value == self._value:
                    value = value[:3] + secrets.choice(self.ALPHABET.replace(value[-1], ''))
                self._value = value
                self._deadline = now + LIFETIME
                self._remaining = self.ATTEMPTS
            seconds = math.ceil(self._deadline - now)
            return dict(code=self._value, expires_at=int(time.time()) + seconds, seconds_left=seconds)

    def clear(self):
        with self._lock:
            self._deadline = 0
            self._value = ''

    def consume(self, supplied):
        with self.reserve(supplied):
            pass

    @contextmanager
    def reserve(self, supplied):
        """Keep a valid code available if the pairing transaction is rejected."""
        # Count across all LAN peers and all discovery tickets, after checking
        # device signatures. Discovery alone cannot open or reset this window.
        with self._lock:
            if supplied is None:
                raise ControlError('pairing_code_required', 401)
            if self._clock() >= self._deadline:
                raise ControlError('pairing_code_invalid', 401)
            if self._remaining and isinstance(supplied, str) and len(supplied) == 4 and supplied.isascii():
                if hmac.compare_digest(self._value, supplied.upper()):
                    yield
                    self._deadline = 0
                    return
            self._remaining = max(0, self._remaining - 1)
            if not self._remaining:
                raise ControlError('pairing_code_locked', 429)
            raise ControlError('pairing_code_invalid', 401)
