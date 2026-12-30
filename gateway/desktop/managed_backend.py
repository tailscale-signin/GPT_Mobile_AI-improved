"""Local-only backend ownership; never replace an existing live listener or replay inference."""
import json
import re
import socket
import time
from pathlib import Path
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


def observe_health(backend, *, clock=time.monotonic):
    """Direct loopback health, with one deadline and a bounded header read."""
    host, port = local_address(backend)
    deadline = clock() + .75
    authority = f'[{host}]:{port}' if ':' in host else f'{host}:{port}'
    request = (f'GET /health?autoload=false HTTP/1.1\r\nHost: {authority}\r\n'
               'Connection: close\r\n\r\n').encode('ascii')

    def remaining():
        seconds = deadline - clock()
        if seconds <= 0:
            raise TimeoutError('Backend health deadline exceeded')
        return seconds

    try:
        # No DNS, redirects, proxy, body reads, or per-chunk timeout renewal.
        with socket.socket(socket.AF_INET6 if ':' in host else socket.AF_INET,
                           socket.SOCK_STREAM) as connection:
            connection.settimeout(remaining())
            connection.connect((host, port))
            connection.settimeout(remaining())
            connection.sendall(request)
            headers = bytearray()
            while len(headers) < 8192:
                connection.settimeout(remaining())
                chunk = connection.recv(min(2048, 8192 - len(headers)))
                remaining()
                if not chunk:
                    return 'unreachable'
                headers.extend(chunk)
                if b'\r\n\r\n' in headers:
                    line = bytes(headers).split(b'\r\n', 1)[0]
                    match = re.fullmatch(rb'HTTP/1\.[01] ([1-5][0-9]{2})(?: [^\r\n]*)?', line)
                    if match is None:
                        return 'unreachable'
                    return {200: 'health_ready', 503: 'not_ready'}.get(int(match[1]), 'reachable')
            return 'unreachable'
    except OSError:
        return 'unreachable'


class IdleRepairCooldown:
    """One local supervisor owns this journal; a restart cannot reset its budget."""

    def __init__(self, root, *, clock=time.time, seconds=600):
        self.path = Path(root) / 'data' / 'managed-backend-repair.json'
        self.clock, self.seconds = clock, seconds

    def reserve(self):
        from desktop.configuration import atomic_json
        now = int(self.clock())
        if now <= 0:
            return False
        try:
            if self.path.is_symlink():
                return False
            if self.path.exists():
                if not self.path.is_file() or self.path.stat().st_size > 1024:
                    return False
                previous = json.loads(self.path.read_text(encoding='utf-8'))
                if (not isinstance(previous, dict) or set(previous) != {'schema', 'attemptedAt'}
                        or previous['schema'] != 1 or type(previous['attemptedAt']) is not int
                        or not 0 < previous['attemptedAt'] <= now
                        or now - previous['attemptedAt'] < self.seconds):
                    return False
            atomic_json(self.path, {'schema': 1, 'attemptedAt': now}, retry_windows_sharing=True)
            return True
        except (OSError, ValueError, RecursionError):
            return False

    def release_refused(self):
        # Only a definite refusal can release the reservation. An exception or
        # lost response keeps the cooldown, since the runtime may have stopped.
        try:
            self.path.unlink(missing_ok=True)
        except OSError:
            pass


class ManagedLlamaBackend:
    """Called by the single desktop supervisor; owns only its own child handle."""

    def __init__(self, root, spawn, *, clock=time.monotonic, profile=supervised_profile,
                 available=port_available, health=observe_health, repair_budget=None):
        self.root, self.spawn, self.clock = root, spawn, clock
        self.profile, self.available, self.health = profile, available, health
        self.repair_budget = repair_budget
        self.child = None
        self.bound_backend = None
        self.retry_at = 0
        self.failures = 0
        self.healthy_since = None
        self.ever_healthy = False
        self.failure_since = None
        self.last_failure_sample = None
        self.failure_samples = 0
        self.missing_since = None
        self.repair_retry_at = 0

    def clear_health_failure(self):
        self.failure_since = self.last_failure_sample = None
        self.failure_samples = 0
        self.missing_since = None

    def observe_failure(self, now):
        # Sleep or a stalled supervisor cannot turn one failed probe into a
        # long continuous failure. Require several recent, consecutive samples.
        if self.last_failure_sample is None or now - self.last_failure_sample > 15:
            self.failure_since = now
            self.failure_samples = 0
            self.missing_since = None
        self.failure_samples += 1
        self.last_failure_sample = now
        return self.failure_samples >= 4 and now - self.failure_since >= 120

    def defer(self, now):
        self.failures = min(5, self.failures + 1)
        self.retry_at = now + min(30, 2 ** self.failures)
        self.healthy_since = None
        self.ever_healthy = False
        self.clear_health_failure()

    def status(self, state, health='unknown'):
        return {'state': state, 'health': health, 'recoveryAttempt': self.failures}

    def tick(self, backend):
        now = self.clock()
        # A running child is never terminated on a failed health check, profile
        # edit, or sleep/resume. The runtime may still own active inference.
        if self.child is not None:
            if self.child.poll() is None:
                if backend != self.bound_backend:
                    self.clear_health_failure()
                    return self.status('retained_configuration_changed')
                health = self.health(backend)
                if health == 'health_ready':
                    self.ever_healthy = True
                    if self.healthy_since is None:
                        self.healthy_since = now
                    elif now - self.healthy_since >= 30:
                        self.failures = 0
                else:
                    self.healthy_since = None
                if health != 'unreachable':
                    self.clear_health_failure()
                else:
                    sustained = self.observe_failure(now)
                    if self.ever_healthy and self.available(backend):
                        if self.missing_since is None:
                            self.missing_since = now
                        if sustained and now - self.missing_since >= 120:
                            return self.status('listener_missing', health)
                    else:
                        # An occupied listener resets the absence proof even
                        # when every HTTP probe during that period timed out.
                        self.missing_since = None
                    if sustained:
                        return self.status('managed_unresponsive', health)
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

    def try_idle_repair(self, backend, drain_and_stop):
        """Request a normal drained supervisor restart, never terminate a listener."""
        now = self.clock()
        if (now < self.repair_retry_at or not self.ever_healthy or self.child is None
                or self.child.poll() is not None or backend != self.bound_backend
                or self.failure_since is None or now - self.failure_since < 120
                or self.missing_since is None or now - self.missing_since < 120
                or self.failure_samples < 4 or self.last_failure_sample is None
                or now - self.last_failure_sample > 15):
            return False
        self.repair_retry_at = now + 30
        def still_needed():
            # Recheck after maintenance has drained admission, as well as before
            # requesting it. A listener or configuration may recover in between.
            try:
                if (self.child is not None and self.child.poll() is None
                        and backend == self.bound_backend
                        and self.profile(self.root, backend) is not None
                        and self.available(backend)
                        and self.health(backend) == 'unreachable'
                        and self.available(backend)):
                    return True
            except (OSError, ValueError, RecursionError):
                pass
            self.clear_health_failure()
            return False

        if not still_needed():
            return False
        # The runtime's authenticated maintenance fence refuses active requests,
        # durable jobs, benchmark jobs and indexing. A refusal keeps both owners.
        if self.repair_budget is not None and not self.repair_budget.reserve():
            return False
        stopped = drain_and_stop(still_needed=still_needed)
        if stopped is False and self.repair_budget is not None:
            self.repair_budget.release_refused()
        return stopped is True
