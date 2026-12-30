"""Local-only backend ownership; never replace an existing live listener or replay inference."""
import http.client
import socket
import time
from urllib.parse import urlsplit

from v14.llama_launch import supervised_profile


def local_address(backend):
    origin = urlsplit(backend)
    if (origin.scheme != 'http' or origin.hostname not in ('localhost', '127.0.0.1', '::1')
            or not origin.port or origin.username or origin.password or origin.query or origin.fragment
            or origin.path not in ('', '/')):
        raise ValueError('Managed backend must be a loopback HTTP origin with an explicit port.')
    return ('127.0.0.1' if origin.hostname == 'localhost' else origin.hostname, origin.port)


def port_available(backend):
    """An occupied or unprovable port never authorizes a new process."""
    host, port = local_address(backend)
    try:
        with socket.socket(socket.AF_INET6 if ':' in host else socket.AF_INET, socket.SOCK_STREAM) as listener:
            if hasattr(socket, 'SO_EXCLUSIVEADDRUSE'):
                listener.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            listener.bind((host, port))
            return True
    except OSError:
        return False


def observe_health(backend):
    """Bounded, direct loopback health only; does not certify exact-model readiness."""
    host, port = local_address(backend)
    conn = http.client.HTTPConnection(host, port, timeout=.75)
    try:
        conn.request('GET', '/health?autoload=false', headers={'Connection': 'close'})
        response = conn.getresponse()
        return {200: 'health_ready', 503: 'not_ready'}.get(response.status, 'reachable')
    except (OSError, http.client.HTTPException):
        return 'unreachable'
    finally:
        conn.close()


class ManagedLlamaBackend:
    """Called by the single desktop supervisor; owns only its own child handle."""

    def __init__(self, root, spawn, *, clock=time.monotonic, profile=supervised_profile,
                 available=port_available, health=observe_health):
        self.root, self.spawn, self.clock = root, spawn, clock
        self.profile, self.available, self.health = profile, available, health
        self.child = None
        self.bound_backend = None
        self.retry_at = 0
        self.failures = 0
        self.healthy_since = None

    def defer(self, now):
        self.failures = min(5, self.failures + 1)
        self.retry_at = now + min(30, 2 ** self.failures)
        self.healthy_since = None

    def status(self, state, health='unknown'):
        return {'state': state, 'health': health, 'recoveryAttempt': self.failures}

    def tick(self, backend):
        now = self.clock()
        # A running child is never terminated on a failed health check, profile
        # edit, or sleep/resume. The runtime may still own active inference.
        if self.child is not None:
            if self.child.poll() is None:
                if backend != self.bound_backend:
                    return self.status('retained_configuration_changed')
                health = self.health(backend)
                if health == 'health_ready':
                    if self.healthy_since is None:
                        self.healthy_since = now
                    elif now - self.healthy_since >= 30:
                        self.failures = 0
                else:
                    self.healthy_since = None
                return self.status('managed_running', health)
            self.child = None
            self.bound_backend = None
            self.defer(now)

        try:
            allowed = self.profile(self.root, backend)
        except (OSError, ValueError, RecursionError):
            return self.status('configuration_required')
        if allowed is None:
            self.failures = 0
            self.retry_at = 0
            return self.status('external_or_disabled')
        if not self.available(backend):
            # A manually started server (or unknown process) owns the port.
            # Observe it, but never adopt, stop, or compete with it.
            return self.status('existing_listener', self.health(backend))
        if now < self.retry_at:
            return self.status('recovering', 'unreachable')
        try:
            self.child = self.spawn(backend)
            self.bound_backend = backend
            self.healthy_since = None
            return self.status('starting', 'unreachable')
        except (OSError, ValueError, RuntimeError):
            self.defer(now)
            return self.status('recovering', 'unreachable')
