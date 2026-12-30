"""Per-user supervisor and transactional same-schema updates; never terminates active work."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import errno
import hashlib
import json
import logging
from logging.handlers import RotatingFileHandler
import os
import re
from pathlib import Path
import secrets
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import uuid
import zipfile

import requests
from desktop.configuration import (atomic_json, authority, control_host, environment, load,
                                   settings_write_lock, validate)
from desktop import releases, windows_job
from desktop.managed_backend import IdleRepairCooldown, ManagedLlamaBackend
from desktop.control_store import ControlError
from v14.state_lock import StateDirectoryLock, StateDirectoryAlreadyOwned
from v14.journal import backup_database

RESTART = 75
MAX_SETTINGS_BACKUP_BYTES = 2 * 1024 * 1024


class StartupConfirmationError(TimeoutError):
    def __init__(self, cause):
        super().__init__('Gateway startup confirmation timed out: ' + cause)
        self.cause = cause


def startup_failure(error):
    """Public repair causes are typed; host paths and transport errors stay in logs."""
    if isinstance(error, StartupConfirmationError):
        return error.cause
    if isinstance(error, OSError) and (error.errno == errno.EADDRINUSE or getattr(error, 'winerror', None) == 10048):
        return 'RUNTIME_PORT_IN_USE'
    if isinstance(error, (TimeoutError, requests.Timeout)):
        return 'RUNTIME_STARTUP_TIMEOUT'
    if isinstance(error, PermissionError):
        return 'RUNTIME_FILES_UNAVAILABLE'
    if isinstance(error, ValueError):
        return 'RUNTIME_PACKAGE_INVALID'
    return 'RUNTIME_START_FAILED'


def _settings_backup(root):
    """Read one validated, ordinary settings file without following a link."""
    path = Path(root) / 'settings.json'
    if path.is_symlink() or not path.is_file():
        raise ValueError('Gateway settings are not a regular file')
    size = path.stat().st_size
    if not 1 <= size <= MAX_SETTINGS_BACKUP_BYTES:
        raise ValueError('Gateway settings exceed the backup bound')
    raw = path.read_bytes()
    if len(raw) != size:
        raise OSError('Gateway settings changed while the update backup was read')
    validate(json.loads(raw.decode('utf-8')))
    return raw, {'path': 'settings.json', 'bytes': len(raw), 'sha256': hashlib.sha256(raw).hexdigest()}


def _complete_update_backup(path):
    """Verify a legacy database-only or current database-and-settings snapshot."""
    try:
        if not path.is_dir() or path.is_symlink():
            return False
        marker = path / 'backup-complete.json'
        if marker.is_symlink() or not marker.is_file() or marker.stat().st_size > 65536:
            return False
        value = json.loads(marker.read_text(encoding='utf-8'))
        current = isinstance(value, dict) and set(value) == {'version', 'databases', 'configuration'}
        if not isinstance(value, dict) or set(value) not in ({'version', 'databases'}, {'version', 'databases', 'configuration'}):
            return False
        releases.version(value['version'])
        names = value['databases']
        if (not isinstance(names, list) or any(not isinstance(name, str) or not name.endswith('.sqlite3')
                or '/' in name or '\\' in name or ':' in name for name in names) or len(set(names)) != len(names)):
            return False
        expected = set(names) | {'backup-complete.json'}
        if current:
            configuration = value['configuration']
            if (not isinstance(configuration, dict) or set(configuration) != {'path', 'bytes', 'sha256'}
                    or configuration['path'] != 'settings.json'
                    or type(configuration['bytes']) is not int
                    or not 1 <= configuration['bytes'] <= MAX_SETTINGS_BACKUP_BYTES
                    or not isinstance(configuration['sha256'], str)
                    or not re.fullmatch(r'[a-f0-9]{64}', configuration['sha256'])):
                return False
            settings = path / 'settings.json'
            if settings.is_symlink() or not settings.is_file() or settings.stat().st_size != configuration['bytes']:
                return False
            raw = settings.read_bytes()
            if hashlib.sha256(raw).hexdigest() != configuration['sha256']:
                return False
            validate(json.loads(raw.decode('utf-8')))
            expected.add('settings.json')
        elif not names:
            # Old snapshots had no configuration record. An empty legacy marker
            # was never a usable recovery point and stays invalid.
            return False
        files = list(path.iterdir())
        return ({file.name for file in files} == expected
                and all(file.is_file() and not file.is_symlink() for file in files))
    except (OSError, UnicodeError, ValueError, TypeError):
        return False


def retained_work_request(supervisor, action, payload):
    """Use only the independent local supervisor credential, never an old owner."""
    if not isinstance(payload, dict):
        raise ValueError('Choose an original retained job.')
    path, params, body = '/gateway/admin/retained-work', None, None
    if action == 'list-retained-work':
        if set(payload) - {'cursor'} or payload.get('cursor') is not None and (not isinstance(payload['cursor'], str) or len(payload['cursor']) > 4096):
            raise ValueError('Refresh the retained job list before continuing.')
        params = {'cursor': payload['cursor']} if payload.get('cursor') else None
    else:
        fields = {'job_id'} | ({'command_id', 'target'} if action == 'cancel-retained-work' else {'command_id'} if action == 'read-retained-work-cancel' else set())
        job_id = payload.get('job_id')
        if set(payload) != fields or not isinstance(job_id, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,100}', job_id):
            raise ValueError('Choose an original retained job.')
        path += '/' + job_id
        if action in {'cancel-retained-work', 'read-retained-work-cancel'}:
            command = payload['command_id']
            if not isinstance(command, str) or not re.fullmatch(r'[A-Za-z0-9_.:-]{1,128}', command):
                raise ValueError('Choose the original cancellation command.')
            path += '/cancel'
            if action == 'cancel-retained-work':
                target = payload['target']
                if not isinstance(target, dict) or set(target) != {'gateway_id', 'principal_id', 'job_kind', 'revision', 'generation'}:
                    raise ValueError('Read the exact retained job before stopping it.')
                body = dict(target, command_id=command)
            else:
                path += '/' + command
    url = 'http://' + authority(control_host(supervisor.cfg), supervisor.cfg['port']) + path
    kwargs = dict(headers={'X-Gateway-Management': supervisor.token}, timeout=(2, 8), allow_redirects=False)
    if body is not None:
        response = supervisor.http.post(url, json=body, **kwargs)
    else:
        response = supervisor.http.get(url, params=params, **kwargs)
    response.raise_for_status()
    return response.json()


class UpdateCycle:
    """One release lookup/download at a time. Only the supervisor may switch runtimes."""

    RETRY_DELAYS = (60, 300, 900)

    def __init__(self, supervisor, worker):
        self.host = supervisor
        self.worker = worker
        self.cancelled = threading.Event()
        self.future = None
        self.staging = False
        self.target = None
        self.install_digest = None
        self.retries = 0
        self.mode = None
        self.install = False
        self.candidate = None
        self.next_check = time.monotonic() + 30
        self.next_activate = 0
        self.ticket = self.host.root / 'pending-update.json'
        if self.ticket.exists():
            try:
                saved = json.loads(self.ticket.read_text(encoding='utf-8'))
                current = read_pointer(self.host.root)
                retries = saved.get('retries', 0) if isinstance(saved, dict) else None
                if type(retries) is not int or not 0 <= retries <= len(self.RETRY_DELAYS):
                    raise ValueError('Invalid update retry counter')
                digest = saved.get('sha256')
                if digest is not None and (not isinstance(digest, str) or not re.fullmatch('[a-f0-9]{64}', digest)):
                    raise ValueError('Invalid update ticket digest')
                if (saved['from'] == current['version'] and saved['target'] != current.get('failedVersion') and
                        releases.version(saved['target']) > releases.version(current['version'])):
                    retry_at = saved.get('retry_at', 0)
                    if type(retry_at) is not int or not 0 <= retry_at <= time.time() + 100000:
                        raise ValueError('Invalid update retry time')
                    self.retries, self.install_digest = retries, digest
                    self.target, self.install = saved['target'], True
                    self.next_check = time.monotonic() + max(0, retry_at - time.time()) if retry_at else 0
                    if retry_at:
                        self.host.publish(updateState='retrying', availableVersion=self.target, updateRetryAt=retry_at)
                else:
                    self.ticket.unlink(missing_ok=True)
            except (KeyError, TypeError, ValueError):
                self.ticket.unlink(missing_ok=True)

    def _save_install(self, retry_at=0):
        ticket = {'from': read_pointer(self.host.root)['version'], 'target': self.target,
                  'retries': self.retries, 'retry_at': retry_at, 'sha256': self.install_digest}
        atomic_json(self.ticket, ticket)

    def _retry_transfer(self, error):
        # Retry only the read/download path. Runtime activation, validation
        # failures and ambiguous supervisor writes never enter this path.
        if not self.install or not self.target or self.retries >= len(self.RETRY_DELAYS):
            return False
        if isinstance(error, requests.exceptions.SSLError):
            return False
        delay = self.RETRY_DELAYS[self.retries]
        if isinstance(error, requests.HTTPError):
            response = error.response
            if response is None or response.status_code not in {408, 429, 500, 502, 503, 504}:
                return False
            retry_after = response.headers.get('Retry-After')
            if retry_after is not None:
                if not re.fullmatch('[0-9]{1,5}', retry_after):
                    return False
                delay = max(delay, int(retry_after))
        elif not isinstance(error, (requests.Timeout, requests.ConnectionError, requests.exceptions.ChunkedEncodingError)):
            return False
        self.retries += 1
        retry_at = int(time.time()) + delay + 1
        self._save_install(retry_at)
        self.staging, self.candidate = False, None
        self.next_check = time.monotonic() + delay
        self.host.publish(updateState='retrying', updateError=None, availableVersion=self.target, updateRetryAt=retry_at)
        return True

    def tick(self, action, ident, cfg, recovering):
        now = time.monotonic()
        manual = action in {'check', 'install'}
        if self.mode is not None and cfg['update_mode'] != self.mode and not self.retries:
            self.next_check = now
        self.mode = cfg['update_mode']
        if action == 'install' and recovering:
            raise RuntimeError('Install is available when Gateway has recovered')
        if manual and self.retries:
            if action == 'install' and self.host._request_payload.get('target') != self.target:
                raise ValueError('A different Windows package is already queued for retry')
            if self.future is None and now < self.next_check:
                self.host.respond({'id': ident, 'accepted': True, 'updateState': 'retrying'})
                return False
        if action == 'install':
            target = self.host._request_payload.get('target')
            if target is not None and releases.version(target) <= releases.version(read_pointer(self.host.root)['version']):
                raise ValueError('Select a newer Gateway release')
            if self.staging and target != self.candidate['version']:
                raise ValueError('Another Gateway release is already being staged')
            # A duplicate request can arrive as a saved retry becomes due,
            # before a catalog refresh has restored the in-memory candidate.
            if not self.install or target != self.target:
                digest = self.candidate.get('sha256') if self.candidate and self.candidate['version'] == target else None
                if target:
                    atomic_json(self.ticket, {'from': read_pointer(self.host.root)['version'], 'target': target, 'sha256': digest})
                self.install_digest, self.retries, self.install, self.target = digest, 0, True, target
        if self.future is None and (manual or (self.install or cfg['update_mode'] != 'off') and now >= self.next_check):
            self.next_check = now + cfg['update_interval_hours'] * 3600
            self.candidate = None
            self.next_activate = 0
            self.host.publish(updateState='checking', updateError=None, availableVersion=None, updateRetryAt=None)
            self.future = self.worker.submit(releases.check, read_pointer(self.host.root)['version'], cancelled=self.cancelled)
        if manual:
            self.host.respond({'id': ident, 'accepted': True, 'updateState': self.host.status.get('updateState')})
        try:
            if self.future is not None:
                if not self.future.done():
                    return False
                completed, self.future = self.future, None
                try:
                    result = completed.result()
                except requests.RequestException as error:
                    if self._retry_transfer(error):
                        return False
                    raise
                if self.staging:
                    self.staging = False
                    self.retries = 0
                    if not self.should_install(cfg, recovering):
                        self.host.publish(updateState='available')
                else:
                    self.candidate = result
                    self.host.publish(updateState='available' if result else 'up-to-date',
                                      availableVersion=result['version'] if result else None, checkedAt=time.time())
                    if self.target and (not result or result['version'] != self.target):
                        self.install = False
                        self.target = None
                        self.install_digest, self.retries = None, 0
                    if result and self.install_digest and result.get('sha256') != self.install_digest:
                        raise ValueError('The selected Windows package changed. Review the release again before installation.')
                    if result and cfg['update_mode'] == 'notify' and not self.install:
                        self.host.notify(result['version'])
                    if not result:
                        self.install = False
                    if result and self.install:
                        self.target = result['version']
                        self.install_digest = result.get('sha256')
                        self._save_install()
                    else:
                        self.ticket.unlink(missing_ok=True)
                    if result and self.should_install(cfg, recovering):
                        self.host.publish(updateState='downloading')
                        self.staging = True
                        self.future = self.worker.submit(self.host.stage, result, cancelled=self.cancelled)
                    return False
            if self.host.status.get('updateState') == 'waiting-for-idle' and not self.install and cfg['update_mode'] != 'auto':
                self.host.publish(updateState='available')
            if self.candidate and now >= self.next_activate and self.should_install(cfg, recovering):
                # A staged candidate can wait through active jobs. Recheck the
                # disk manifest and the live maintenance fence on each attempt.
                if not release_path(self.host.root, self.candidate['version']).exists():
                    self.host.publish(updateState='downloading')
                    self.staging = True
                    self.future = self.worker.submit(self.host.stage, self.candidate, cancelled=self.cancelled)
                    return False
                self.next_activate = now + 60
                return self.host.activate(self.candidate['version'])
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError, requests.RequestException, zipfile.BadZipFile) as error:
            if isinstance(error, requests.RequestException):
                self.host.log.warning('Gateway update transfer failed: %s', type(error).__name__)
                message = 'Gateway could not retrieve the Windows update. Check the connection and try again.'
            else:
                self.host.log.exception('Gateway update failed')
                message = str(error)[:500]
            self.host.publish(updateState='error', updateError=message, updateRetryAt=None)
            self.next_check = now + 3600
            self.candidate = None
            self.install = self.staging = False
            self.target, self.install_digest, self.retries = None, None, 0
            self.ticket.unlink(missing_ok=True)
        return False

    def should_install(self, cfg, recovering):
        return not recovering and (self.install or cfg['update_mode'] == 'auto' and
                                   self.candidate['version'] != read_pointer(self.host.root).get('failedVersion'))


class ManagerRequestError(RuntimeError):
    """A matching supervisor reply, optionally carrying a public control error."""
    def __init__(self, response):
        super().__init__(str(response.get('error') or 'Request refused')[:512])
        code = response.get('error_code')
        status = response.get('http_status')
        self.code = code if isinstance(code, str) and re.fullmatch(r'[a-z][a-z0-9_]{0,95}', code) else None
        self.status = status if type(status) is int and 400 <= status <= 599 else None


def read_pointer(root):
    pointer = json.loads((Path(root) / 'current.json').read_text(encoding='utf-8'))
    releases.version(pointer['version'])
    if pointer.get('previous'):
        releases.version(pointer['previous'])
    return pointer


def release_path(root, number):
    releases.version(number)
    return Path(root) / 'releases' / number


def executable(root, number, command):
    return [str(release_path(root, number) / 'Gateway.exe'), command, '--root', str(root)]


def startup_registration(root, enabled):
    if os.name != 'nt':
        return
    import winreg
    with winreg.CreateKey(winreg.HKEY_CURRENT_USER, r'Software\Microsoft\Windows\CurrentVersion\Run') as key:
        if enabled:
            # Fixed interpreter + quoted argument, never interpreted by cmd.exe.
            powershell = str(Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe')
            command = subprocess.list2cmdline([powershell, '-NoProfile', '-WindowStyle', 'Hidden', '-ExecutionPolicy', 'Bypass', '-File', str(Path(root) / 'Start-Gateway.ps1')])
            winreg.SetValueEx(key, 'GPTMobileGateway', 0, winreg.REG_SZ, command)
        else:
            try:
                winreg.DeleteValue(key, 'GPTMobileGateway')
            except FileNotFoundError:
                pass


def request(root, action, timeout=50, *, payload=None, settings=None):
    """Local UI/installer control queue. A busy stop is refused, never forced."""
    root = Path(root)
    client = StateDirectoryLock(root / 'control-client' / 'owner')
    deadline = time.monotonic() + timeout
    while True:
        try:
            client.acquire()
            break
        except StateDirectoryAlreadyOwned:
            if time.monotonic() >= deadline:
                raise TimeoutError('Another Gateway control request is still in progress')
            time.sleep(.1)
    try:
        return _request(root, action, deadline, payload, settings)
    finally:
        client.release()


def _request(root, action, deadline, payload, settings):
    ident = uuid.uuid4().hex
    command = {'id': ident, 'action': action}
    if payload is not None:
        if not isinstance(payload, dict) or len(json.dumps(payload)) > 32768:
            raise ValueError('Manager command payload is invalid or oversized')
        command['payload'] = payload
    if settings is not None:
        if not isinstance(settings, dict) or len(json.dumps(settings)) > 32768:
            raise ValueError('Manager settings payload is invalid or oversized')
        command['settings'] = settings
    atomic_json(root / 'request.json', command, retry_windows_sharing=True)
    while time.monotonic() < deadline:
        try:
            result = json.loads((root / 'response.json').read_text(encoding='utf-8'))
            if result.get('id') == ident:
                if not result.get('accepted'):
                    raise ManagerRequestError(result)
                if action == 'control-pairing-code':
                    # Consume the local IPC reply before releasing the single-client lock.
                    (root / 'response.json').unlink(missing_ok=True)
                if action == 'stop':
                    stop_lock = StateDirectoryLock(root / 'manager.sqlite3')
                    try:
                        stop_lock.acquire()
                    except StateDirectoryAlreadyOwned:
                        time.sleep(.1)
                        continue
                    else:
                        stop_lock.release()
                return result
        # On Windows the writer's atomic replacement can briefly leave the
        # destination unreadable to another process. Treat that sharing
        # violation like the other incomplete-response states and retry until
        # the bounded control deadline instead of failing a valid stop.
        except (OSError, json.JSONDecodeError):
            pass
        # No supervisor: remove our request so it cannot stop a future launch.
        lock = StateDirectoryLock(root / 'manager.sqlite3')
        try:
            lock.acquire()
        except StateDirectoryAlreadyOwned:
            pass
        else:
            try:
                # The launcher may have published the matching response between
                # our first read and acquiring its lock.
                try:
                    final = json.loads((root / 'response.json').read_text(encoding='utf-8'))
                except (OSError, ValueError):
                    final = {}
                if final.get('id') == ident:
                    if not final.get('accepted'):
                        raise ManagerRequestError(final)
                    if action == 'control-pairing-code':
                        (root / 'response.json').unlink(missing_ok=True)
                    return final
                try:
                    pending = root / 'request.json'
                    if json.loads(pending.read_text(encoding='utf-8')).get('id') == ident:
                        pending.unlink()
                except FileNotFoundError:
                    pass
                if action != 'stop':
                    raise RuntimeError('Start Gateway before requesting this action')
                return {'accepted': True, 'supervisorAbsent': True}
            finally:
                lock.release()
        time.sleep(.2)
    try:
        if json.loads((root / 'request.json').read_text(encoding='utf-8')).get('id') == ident:
            (root / 'request.json').unlink()
    except (OSError, ValueError):
        pass
    raise TimeoutError('Gateway did not acknowledge the request; inspect logs')


class Supervisor:
    def __init__(self, root, *, headless=False):
        self.headless = headless
        self.root = Path(root).resolve()
        self.cfg = load(self.root)
        self.token = secrets.token_urlsafe(48)
        self.http = requests.Session()
        self.http.trust_env = False
        self.child = None
        self._pending_resume = None
        self._resume_retry_at = 0
        self._recovery_failure = None
        self._request_claimed = self._request_busy = False
        self._request_payload = {}
        self._control_settings = None
        self.owner_controls = None
        self.observer_stop = threading.Event()
        self.observer_thread = None
        self.tray = None
        self.dashboard_child = None
        self.job = windows_job.create()
        self.managed_backend = ManagedLlamaBackend(self.root, self.spawn_managed_backend,
                                                   repair_budget=IdleRepairCooldown(self.root))
        from desktop.image_setup import ImageWorker
        self.image_worker = ImageWorker(self.root, self.job)
        self.log = logging.getLogger('desktop.' + str(self.root))
        self.log.setLevel(logging.INFO)
        (self.root / 'logs').mkdir(parents=True, exist_ok=True)
        handler = RotatingFileHandler(self.root / 'logs' / 'gateway.log', maxBytes=5*1024*1024, backupCount=4, encoding='utf-8')
        self.log.addHandler(handler)
        self.status = {'version': read_pointer(self.root)['version'], 'state': 'starting'}
        self.publish()

    def publish(self, **values):
        status = dict(self.status)
        status.update(values, updatedAt=time.time())
        atomic_json(self.root / 'status.json', status, retry_windows_sharing=True)
        self.status = status

    def respond(self, payload):
        # Windows readers can briefly deny a same-directory atomic replacement.
        # Retry the same fsynced response, preserving the exact request identity.
        atomic_json(self.root / 'response.json', payload, retry_windows_sharing=True)

    def control(self, action=None):
        # Startup admission must remain independent of backend, usage and
        # dashboard observations. Older installed releases use maintenance.
        base = 'http://' + authority(control_host(self.cfg), self.cfg['port']) + '/gateway/admin/'
        headers = {'X-Gateway-Management': self.token}
        if action is None:
            response = self.http.get(base + 'startup', headers=headers, timeout=(2, 3), allow_redirects=False)
            if response.status_code == 404:
                response.close()
                response = self.http.get(base + 'maintenance', headers=headers, timeout=(2, 8), allow_redirects=False)
        else:
            response = self.http.post(base + 'maintenance', headers=headers, json={'action': action},
                                      timeout=(2, 8), allow_redirects=False)
        try:
            response.raise_for_status()
            return response.json()
        finally:
            response.close()

    def export_diagnostics(self):
        """Fetch a consistent live snapshot with the existing local manager identity."""
        url = 'http://' + authority(control_host(self.cfg), self.cfg['port']) + '/gateway/admin/debug/export'
        destination = self.root / 'logs' / 'gateway-debug.zip'
        temporary = destination.with_suffix('.zip.tmp')
        try:
            with self.http.get(url, params={'format': 'zip'}, headers={'X-Gateway-Management': self.token},
                               timeout=(2, 60), stream=True, allow_redirects=False) as response:
                response.raise_for_status()
                if response.headers.get('content-type', '').split(';')[0] != 'application/zip':
                    raise ValueError('Gateway does not support the full diagnostic bundle. Update the complete gateway package.')
                size, deadline = 0, time.monotonic() + 60
                with temporary.open('wb') as out:
                    for chunk in response.iter_content(65536):
                        size += len(chunk)
                        # Sixteen retained captures can each contain 5000 bounded events.
                        if size > 192 * 1024 * 1024 or time.monotonic() > deadline:
                            raise ValueError('Diagnostic bundle exceeded its export bound')
                        out.write(chunk)
                    out.flush()
                    os.fsync(out.fileno())
            os.replace(temporary, destination)
            return destination
        finally:
            temporary.unlink(missing_ok=True)

    def spawn_managed_backend(self, backend):
        # The frozen launcher validates the opt-in and exact route again before
        # starting native inference. A Windows job owns all child descendants.
        if not self.job:
            raise RuntimeError('Managed llama-server requires Windows process ownership.')
        number = read_pointer(self.root)['version']
        child = subprocess.Popen(executable(self.root, number, 'llama-supervised') +
            ['--expected-backend', backend], stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        windows_job.attach(self.job, child)
        return child

    def spawn(self, number):
        releases.validate_release(release_path(self.root, number), number)
        # Do not adopt an unrelated listener or touch a live journal after a port conflict.
        with socket.socket(socket.AF_INET6 if ':' in self.cfg['bind_host'] else socket.AF_INET) as check:
            check.bind((self.cfg['bind_host'], self.cfg['port']))
        env = environment(self.root, self.cfg, self.token)
        env['GATEWAY_START_QUIESCED'] = '1'
        env['GATEWAY_STARTUP_REASON'] = getattr(self, 'startup_reason', 'supervisor_start')
        self.child = subprocess.Popen(executable(self.root, number, 'serve-engine'), env=env,
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        windows_job.attach(self.job, self.child)
        child = self.child
        def capture():
            # Bound individual lines as well as total retained logs.
            with child.stdout:
                while True:
                    chunk = child.stdout.readline(8192)
                    if not chunk:
                        break
                    self.log.info('%s', chunk.decode('utf-8', errors='replace').rstrip())
        threading.Thread(target=capture, name='gateway-log', daemon=True).start()
        deadline = time.monotonic() + 45
        cause = 'RUNTIME_CONTROL_UNREACHABLE'
        while time.monotonic() < deadline:
            if child.poll() is not None:
                raise RuntimeError('Gateway exited during startup; inspect logs/gateway.log')
            try:
                health = self.control()
                if isinstance(health, dict):
                    checks = health.get('checks')
                    journal = checks.get('journal') if isinstance(checks, dict) else None
                    if journal in {'busy', 'unavailable', 'write_failed'}:
                        cause = 'RUNTIME_JOURNAL_UNAVAILABLE'
                    elif health.get('version') != number or health.get('protocol') != 1:
                        cause = 'RUNTIME_PROTOCOL_MISMATCH'
                    else:
                        cause = 'RUNTIME_ADMISSION_UNCONFIRMED'
                if (isinstance(health, dict) and health.get('protocol') == 1
                        and health.get('version') == number and health.get('runtimeHealthy') is True
                        and isinstance(health.get('instanceId'), str) and health['instanceId']
                        and isinstance(health.get('service'), dict) and health['service'].get('draining') is True
                        and isinstance(health.get('checks'), dict) and isinstance(health['checks'].get('backend'), str)):
                    return health
            except (requests.RequestException, ValueError):
                pass
            time.sleep(.25)
        raise StartupConfirmationError(cause)

    def stop(self, *, still_needed=None):
        if self.child is None or self.child.poll() is not None:
            return True
        prepared = False
        try:
            self.control('prepare')
            prepared = True
            if still_needed is not None and not still_needed():
                # The repair is no longer necessary. Release the admission fence
                # before returning a definite refusal to the cooldown journal.
                self.control('resume')
                return False
            self.control('shutdown')
            self.child.wait(timeout=self.cfg['shutdown_seconds'] + 25)
            return True
        except requests.HTTPError as exc:
            if exc.response.status_code == 409 and not prepared:
                return False
            self.restore_admission()
            if exc.response.status_code == 409 and still_needed is None:
                return False
            # An unexpected post-prepare conflict does not prove the repair
            # outcome. Retain its cooldown rather than issuing another restart.
            raise
        except (requests.RequestException, subprocess.TimeoutExpired, ValueError):
            # A lost response cannot strand a healthy runtime in maintenance mode.
            # If shutdown already exited, reconcile that outcome without replaying it.
            if self.child.poll() is not None:
                return True
            self.restore_admission()
            raise

    def restore_admission(self):
        try:
            self.control('resume')
        except (requests.RequestException, ValueError):
            self.log.warning('Could not restore admission after an interrupted maintenance request')

    def discard_failed_start(self):
        # Only invoked before resume: this process has never admitted new work.
        if self.child is not None and self.child.poll() is None:
            try:
                self.control('shutdown')
                self.child.wait(timeout=self.cfg['shutdown_seconds'] + 25)
            except (requests.RequestException, subprocess.TimeoutExpired):
                self.child.terminate()
                self.child.wait(timeout=15)

    def backup(self):
        databases = sorted((self.root / 'data').glob('*.sqlite3'))
        with settings_write_lock(self.root):
            settings, configuration = _settings_backup(self.root)
        root = self.root / 'data' / 'backups'
        root.mkdir(parents=True, exist_ok=True)
        destination = root / ('before-update-' + uuid.uuid4().hex)
        # An interrupted snapshot must never occupy a completed retention slot.
        with tempfile.TemporaryDirectory(prefix='.before-update-', dir=root) as temporary:
            staging = Path(temporary)
            for path in databases:
                with closing(sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True)) as db:
                    backup_database(db, staging / path.name)
            settings_path = staging / 'settings.json'
            with settings_path.open('xb') as stream:
                stream.write(settings)
                stream.flush()
                os.fsync(stream.fileno())
            atomic_json(staging / 'backup-complete.json', {
                'version': read_pointer(self.root)['version'],
                'databases': [path.name for path in databases],
                'configuration': configuration,
            })
            os.replace(staging, destination)

        backups = sorted((path for path in root.glob('before-update-*') if _complete_update_backup(path)),
                         key=lambda path: (path.stat().st_mtime_ns, path.name), reverse=True)
        for old in backups[3:]:
            shutil.rmtree(old)

    def restore_update_configuration(self, version):
        """Restore the newest verified settings snapshot for a failed update."""
        releases.version(version)
        root = self.root / 'data' / 'backups'
        candidates = []
        for path in root.glob('before-update-*'):
            if not _complete_update_backup(path):
                continue
            marker = json.loads((path / 'backup-complete.json').read_text(encoding='utf-8'))
            if marker['version'] == version and 'configuration' in marker:
                candidates.append(path)
        if not candidates:
            return False
        selected = max(candidates, key=lambda path: (path.stat().st_mtime_ns, path.name))
        raw = (selected / 'settings.json').read_bytes()
        record = json.loads((selected / 'backup-complete.json').read_text(encoding='utf-8'))['configuration']
        if len(raw) != record['bytes'] or hashlib.sha256(raw).hexdigest() != record['sha256']:
            raise ValueError('Gateway settings backup changed before restore')
        value = validate(json.loads(raw.decode('utf-8')))
        with settings_write_lock(self.root):
            atomic_json(self.root / 'settings.json', value, retry_windows_sharing=True)
        return True

    def restore_update_configuration_safely(self, version):
        try:
            return self.restore_update_configuration(version)
        except (OSError, UnicodeError, ValueError, TypeError):
            self.log.warning('Could not restore the pre-update Gateway settings snapshot')
            return False

    def stage(self, candidate, *, cancelled=None):
        destination = release_path(self.root, candidate['version'])
        if destination.exists():
            releases.validate_release(destination, candidate['version'])
            return
        if shutil.disk_usage(self.root).free < releases.MAX_DOWNLOAD + releases.MAX_EXPANDED:
            raise OSError('At least 2 GiB of free space is required to stage an update')
        with tempfile.TemporaryDirectory(prefix='update-', dir=self.root) as temp:
            archive, unpacked = Path(temp) / 'release.zip', Path(temp) / 'runtime'
            releases.download(candidate, archive, cancelled=cancelled)
            releases.extract(archive, unpacked)
            releases.validate_release(unpacked, candidate['version'])
            if cancelled and cancelled.is_set():
                raise InterruptedError('Update staging stopped')
            # Validation cannot migrate or lock the live journal.
            isolated = Path(temp) / 'preflight'
            atomic_json(isolated / 'settings.json', self.cfg)
            result = subprocess.run([str(unpacked / 'Gateway.exe'), 'validate-engine', '--root', str(isolated), '--quiet'],
                env=environment(isolated, self.cfg), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, timeout=45, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            if result.returncode:
                raise ValueError('Candidate runtime preflight failed')
            destination.parent.mkdir(parents=True, exist_ok=True)
            os.replace(unpacked, destination)

    def activate(self, number):
        old = read_pointer(self.root)
        if releases.version(number) <= releases.version(old['version']):
            raise ValueError('Automatic downgrade refused')
        releases.validate_release(release_path(self.root, number), number)
        if not self.stop():
            self.publish(state='running', updateState='waiting-for-idle', availableVersion=number)
            return False
        try:
            self.backup()
            atomic_json(self.root / 'current.json', {'version': number, 'previous': old['version'], 'pending': True})
        except Exception:
            self.spawn(old['version'])
            self.control('resume')
            raise
        self.publish(state='restarting', updateState='validating', availableVersion=number)
        return True  # Stable launcher starts the NEW supervisor executable.

    def boot(self):
        pointer = read_pointer(self.root)
        if pointer.get('pending') and pointer.get('attempted'):
            # Power loss or supervisor crash during trial: return to the last good release.
            self.restore_update_configuration_safely(pointer['previous'])
            pointer = {'version': pointer['previous'], 'failedVersion': pointer['version']}
            atomic_json(self.root / 'current.json', pointer)
            return RESTART
        if pointer.get('pending'):
            atomic_json(self.root / 'current.json', dict(pointer, attempted=True))
        try:
            health = self.spawn(pointer['version'])
            # Commit the verified runtime while it still cannot admit work.
            # A response lost after resume must never trigger trial rollback or
            # the forceful cleanup reserved for an unadmitted failed startup.
            atomic_json(self.root / 'current.json', {'version': pointer['version'], 'previous': pointer.get('previous'), 'failedVersion': pointer.get('failedVersion')})
        except Exception:
            self.discard_failed_start()
            if pointer.get('pending') and pointer.get('previous'):
                self.restore_update_configuration_safely(pointer['previous'])
                atomic_json(self.root / 'current.json', {'version': pointer['previous'], 'failedVersion': pointer['version']})
                self.publish(state='rollback', updateState='startup-failed', failedVersion=pointer['version'])
                self.log.exception('Update startup failed; rolling back')
                return RESTART
            raise
        update = {}
        if pointer.get('failedVersion'):
            update = dict(updateState='rolled-back', failedVersion=pointer['failedVersion'])
        elif pointer.get('pending'):
            update = dict(updateState='installed')
        self._pending_resume = dict(version=pointer['version'], health=health, update=update)
        self._resume_retry_at = 0
        self.resume_verified_runtime(first=True)
        return 0

    def resume_verified_runtime(self, *, first=False):
        """Keep the same child alive while an ambiguous admission response settles."""
        pending = self._pending_resume
        if pending is None:
            return True
        now = time.monotonic()
        if not first and now < self._resume_retry_at:
            return False
        self._resume_retry_at = now + 2
        try:
            if not first:
                health = self.control()
                if (not isinstance(health, dict) or health.get('protocol') != 1 or health.get('version') != pending['version']
                        or health.get('runtimeHealthy') is not True
                        or health.get('instanceId') != pending['health'].get('instanceId')
                        or not isinstance(health.get('service'), dict)
                        or type(health['service'].get('draining')) is not bool):
                    raise ValueError('The original runtime admission state is not confirmed')
                admitted = health['service']['draining'] is False
            else:
                admitted = False
            if not admitted:
                response = self.control('resume')
                if (not isinstance(response, dict) or response.get('accepted') is not True
                        or not isinstance(response.get('service'), dict)
                        or response['service'].get('draining') is not False):
                    raise ValueError('Runtime admission was not confirmed')
        except (requests.RequestException, OSError, ValueError, TypeError):
            attempts = pending.get('attempts', 0) + 1
            pending['attempts'] = attempts
            delay = min(30, 2 ** min(5, attempts))
            self._resume_retry_at = time.monotonic() + delay
            try:
                self.publish(state='recovering', version=pending['version'],
                             recoveryCause='RUNTIME_ADMISSION_UNCONFIRMED',
                             recoveryAction='OBSERVE_ORIGINAL_RUNTIME', recoveryAttempt=attempts,
                             recoveryRetryAt=time.time() + delay)
            except OSError:
                self.log.warning('Runtime admission observation could not be published; retaining the original process')
            return False
        health = pending['health']
        try:
            self.publish(state='running', version=pending['version'], backend=health['checks']['backend'],
                         build=health.get('build', {}), recoveryCause=None, recoveryAction=None,
                         recoveryAttempt=None, recoveryRetryAt=None,
                         runtimeVerification=dict(protocol=1, version=pending['version'],
                             instanceId=health.get('instanceId'), verifiedAt=time.time(),
                             startupReason=getattr(self, 'startup_reason', 'supervisor_start')),
                         **pending['update'])
        except OSError:
            self.log.warning('Verified runtime status could not be published; retaining the original process')
            return False
        self._pending_resume = None
        self._recovery_failure = None
        return True

    def open_window(self, command):
        if command == 'dashboard' and self.dashboard_child and self.dashboard_child.poll() is None:
            # Reopen an existing dashboard without spawning duplicate windows.
            atomic_json(self.root / 'show-dashboard.json', {'requestedAt': time.time()})
            return
        child = subprocess.Popen(executable(self.root, read_pointer(self.root)['version'], command),
                                 creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        if command == 'dashboard':
            self.dashboard_child = child

    def start_desktop_observer(self):
        from desktop.dashboard_model import counters, read_snapshot
        if not self.headless:
            from desktop.tray import TrayIcon
            def tooltip():
                snapshot = read_snapshot(self.root)
                clients, active, _, _ = counters(snapshot)
                return f'Gateway {self.status.get("state", "starting")} | {clients if clients is not None else "—"} clients | {active if active is not None else "—"} open jobs'
            self.tray = TrayIcon(tooltip, {
                'dashboard': lambda: self.open_window('dashboard'), 'settings': lambda: self.open_window('settings'),
                # The normal stop command outlives this tray and closes the
                # hidden notification window only after a successful stop.
                'restart': lambda: request(self.root, 'restart'), 'stop': lambda: self.open_window('stop')}).start()
        def observe():
            from desktop.host_metrics import HostMetrics
            from desktop.native_launch import start_phone_notifications
            try:
                start_phone_notifications(self)
            except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
                self.log.warning('Open Gateway to receive phone pairing requests')
            metrics = HostMetrics()
            with requests.Session() as client:
                client.trust_env = False
                while not self.observer_stop.is_set():
                    try:
                        url = 'http://' + authority(control_host(self.cfg), self.cfg['port']) + '/gateway/admin/dashboard'
                        response = client.get(url, headers={'X-Gateway-Management': self.token}, timeout=(1, 3))
                        response.raise_for_status()
                        snapshot = response.json()
                        if not isinstance(snapshot, dict) or not isinstance(snapshot.get('capturedAt'), (int, float)):
                            raise ValueError('Invalid dashboard observation')
                        snapshot['measurements'] = metrics.observe(snapshot)
                        atomic_json(self.root / 'dashboard.json', snapshot)
                        atomic_json(self.root / 'data' / 'activity.json', {'activities': snapshot.get('activities', [])})
                    except (requests.RequestException, OSError, ValueError):
                        # UI marks older snapshots stale; metrics never block work/recovery.
                        pass
                    self.observer_stop.wait(5)
        self.observer_thread = threading.Thread(target=observe, name='gateway-dashboard-observer', daemon=True)
        self.observer_thread.start()

    def close_desktop_observer(self):
        self.observer_stop.set()
        if self.tray:
            self.tray.close()
        if self.observer_thread:
            self.observer_thread.join(timeout=5)

    def notify(self, number):
        if self.headless or os.name != 'nt':
            return
        marker = self.root / 'notified.json'
        try:
            if json.loads(marker.read_text(encoding='utf-8')).get('version') == number:
                return
        except (OSError, ValueError):
            pass
        atomic_json(marker, {'version': number})
        def show():
            import ctypes
            ctypes.windll.user32.MessageBoxW(None,
                'Gateway ' + number + ' is available. Open Gateway Settings from the Start menu and choose Install update when your work is complete.',
                'Gateway update available', 0x40)
        threading.Thread(target=show, name='update-notification', daemon=True).start()

    def take_control_request(self):
        # Claim before reading so a newer command cannot be unlinked with the
        # previous one. Only this live supervisor may act on its claimed file.
        claimed = self.root / 'request.claimed.json'
        try:
            if not self._request_claimed:
                (self.root / 'request.json').replace(claimed)
                self._request_claimed = True
            try:
                command = json.loads(claimed.read_text(encoding='utf-8'))
                action, ident = command['action'], command['id']
                payload = command.get('payload', {})
                if not isinstance(payload, dict) or len(json.dumps(payload)) > 32768:
                    raise ValueError('Invalid control payload')
                self._request_payload = payload
                self._control_settings = command.get('settings')
            except (ValueError, KeyError, TypeError):
                self.log.warning('Ignored malformed local control request')
                action, ident = None, None
                self._request_payload = {}
                self._control_settings = None
            claimed.unlink()
            self._request_claimed = False
            self._request_busy = False
            return action, ident
        except FileNotFoundError:
            self._request_claimed = False
            self._request_busy = False
        except PermissionError as error:
            if sys.platform != 'win32':
                raise
            if not self._request_busy:
                self.log.warning('Windows temporarily denied access to the control request; retrying on the next poll')
            self._request_busy = True
        return None, None

    def run(self):
        try:
            result = self.boot()
        except (OSError, ValueError, RuntimeError, requests.RequestException) as error:
            if self.child is not None and self.child.poll() is None:
                raise
            # Initial startup has the same bounded repair owner as a later
            # crash. A transient port conflict must not require a user login.
            self._recovery_failure = startup_failure(error)
            self.log.warning('Gateway initial boot failed: %s', self._recovery_failure)
            result = 0
        if result:
            return result
        from desktop.control_settings import Controller
        self.owner_controls = Controller(self)
        try:
            self.owner_controls.start_saved()
        except (OSError, ValueError, RuntimeError, ControlError):
            # Ordinary chat survives an unavailable optional management port.
            self.log.warning('Phone controls need attention on this PC')
        self.start_desktop_observer()
        with ThreadPoolExecutor(max_workers=1, thread_name_prefix='gateway-update') as worker:
            updates = UpdateCycle(self, worker)
            from desktop.gateway_discovery import start_discovery
            discovery = start_discovery(self)
            try:
                return self.run_loop(updates)
            finally:
                discovery.set()
                updates.cancelled.set()

    def run_loop(self, updates):
        next_settings = 0
        crashes, retry_at = [], None
        while True:
            # Recovery may back off for minutes. Keep the desktop's supervisor
            # observation current while preserving the original retry deadline.
            if self.status.get('state') == 'recovering' and time.time() - self.status.get('updatedAt', time.time()) >= 10:
                try:
                    self.publish()
                except OSError:
                    self.log.warning('Gateway recovery heartbeat could not be published')
            if self.child is None or self.child.poll() is not None:
                self._pending_resume = None
                now = time.monotonic()
                if retry_at is not None and now >= retry_at:
                    try:
                        # A user may repair the bind address or port while the
                        # engine is down. Never retry with the startup snapshot
                        # forever, and never change a live child's identity.
                        self.cfg = load(self.root)
                        result = self.boot()
                    except (OSError, ValueError, RuntimeError, requests.RequestException) as error:
                        # Restart failures only return to the watchdog when the
                        # process is gone. Never duplicate a live engine.
                        if self.child is not None and self.child.poll() is None:
                            raise
                        self._recovery_failure = startup_failure(error)
                        self.log.warning('Gateway recovery boot failed: %s', self._recovery_failure)
                        retry_at = None
                    else:
                        if result:
                            return result
                        retry_at = None
                        if not getattr(self, '_pending_resume', None):
                            self.publish(recoveryAttempt=None, recoveryRetryAt=None)
                if (self.child is None or self.child.poll() is not None) and retry_at is None:
                    crashes = [t for t in crashes if now - t < 600]
                    crashes.append(now)
                    delay = min(300, 2 ** min(9, len(crashes)))
                    retry_at = now + delay
                    self.publish(state='recovering', recoveryAttempt=len(crashes), recoveryRetryAt=time.time() + delay,
                                 recoveryCause=getattr(self, '_recovery_failure', None) or 'RUNTIME_EXITED',
                                 recoveryAction='RETRY_RETAINED_RUNTIME', runtimeVerification=None)
                    self.startup_reason = 'crash_recovery'
            elif getattr(self, '_pending_resume', None):
                self.resume_verified_runtime()
            service = getattr(self, 'service', None)
            if service:
                try:
                    if service.poll(self):
                        return 0
                except (OSError, ValueError, requests.RequestException, subprocess.TimeoutExpired):
                    self.log.warning('Service control is awaiting runtime confirmation')
                if service.stop.is_set():
                    time.sleep(2)
                    continue
            action, ident = self.take_control_request()
            try:
                if action and action.startswith('control-'):
                    result = self.owner_controls.local(action, self._request_payload)
                    self.respond({'id': ident, 'accepted': True, 'result': result})
                    action, ident = None, None
                if action == 'phone-update':
                    action = self.owner_controls.phone_update_action(self._request_payload)
                if action == 'retry-startup':
                    # A manual retry expedites observation or a dead engine's
                    # next boot. It must never replace a live, possibly admitted
                    # engine or replay a command with an unknown outcome.
                    if self.child is None or self.child.poll() is not None:
                        retry_at = time.monotonic()
                        self.respond({'id': ident, 'accepted': True, 'result': 'boot_scheduled'})
                    elif getattr(self, '_pending_resume', None):
                        self._resume_retry_at = 0
                        self.respond({'id': ident, 'accepted': True, 'result': 'admission_check_scheduled'})
                    else:
                        self.respond({'id': ident, 'accepted': True, 'result': 'already_running'})
                    action, ident = None, None
                current_cfg = load(self.root)
                if action in {'stop', 'restart'}:
                    accepted = self.stop()
                    self.respond({'id': ident, 'accepted': accepted, 'error': 'Active work must finish before restarting'})
                    if accepted:
                        self.publish(state='stopped')
                        return RESTART if action == 'restart' else 0
                elif action == 'gateway-3d-studio':
                    from desktop.mesh_studio import manager_request
                    try:
                        result = manager_request(self, self._request_payload)
                    except (OSError, ValueError, KeyError, TypeError, requests.RequestException):
                        # Keep host filenames and upstream errors out of logs and desktop state.
                        self.respond({'id': ident, 'accepted': False, 'error': 'Check Gateway and the selected 3D Studio file.',
                                      'error_code': 'studio_3d_unavailable'})
                    else:
                        self.respond({'id': ident, 'accepted': True, 'result': result})
                    ident = None
                elif action == 'desktop-search':
                    url = 'http://' + authority(control_host(self.cfg), self.cfg['port']) + '/gateway/admin/desktop-search'
                    response = self.http.post(url, headers={'X-Gateway-Management': self.token},
                                              json=self._request_payload, timeout=(2, 26), allow_redirects=False)
                    response.raise_for_status()
                    self.respond({'id': ident, 'accepted': True, 'result': response.json()})
                    ident = None
                elif action in {'read-retained-work', 'list-retained-work', 'cancel-retained-work', 'read-retained-work-cancel'}:
                    result = retained_work_request(self, action, self._request_payload)
                    self.respond({'id': ident, 'accepted': True, 'result': result})
                    ident = None
                elif action in {'read-admission', 'change-admission'}:
                    # Keep the compatibility account panel, but the local owner
                    # uses the same revision and command ledger as native Settings.
                    record = self._control_settings
                    if action == 'change-admission' and isinstance(record, dict) and record.get('principal_id') == 'local:single-user':
                        if set(record) != {'gateway_id', 'principal_id', 'revision', 'enabled'}:
                            raise ValueError('Read this installation before editing.')
                        result = self.owner_controls.local('control-settings-patch', {
                            'installation_id': record['gateway_id'], 'expected_revision': record['revision'],
                            'command_id': ident, 'changes': {'engineering_enabled': record['enabled']}})
                        if result['status'] == 'rejected':
                            raise ValueError(result['error']['message'])
                        snapshot = result['snapshot']
                        value = {'gateway_id': snapshot['installation_id'], 'principal_id': snapshot['principal_id'],
                                 'revision': snapshot['revision'], 'enabled': snapshot['desired']['engineering_enabled']}
                    else:
                        url = 'http://' + authority(control_host(self.cfg), self.cfg['port']) + '/gateway/admin/engineering-admission'
                        response = self.http.request('POST' if action == 'change-admission' else 'GET', url,
                            headers={'X-Gateway-Management': self.token}, json=record, timeout=(2, 8), allow_redirects=False)
                        if response.status_code == 409:
                            raise ValueError('The setting changed. Read the current value before editing again.')
                        response.raise_for_status()
                        value = response.json()
                        if action == 'read-admission':
                            snapshot = self.owner_controls.local('control-settings-read', {})
                            for account in value['accounts']:
                                if account['principal_id'] == 'local:single-user':
                                    account.update(revision=snapshot['revision'], enabled=snapshot['desired']['engineering_enabled'])
                    self.respond({'id': ident, 'accepted': True, 'settings': value})
                    ident = None
                elif action == 'export-debug':
                    self.export_diagnostics()
                    self.respond({'id': ident, 'accepted': True})
                    # Do not acknowledge this request again through update checks.
                    ident = None
                elif action not in {None, 'check', 'install'}:
                    raise ValueError('Unknown manager command')
                if (self.child is not None and self.child.poll() is None and not getattr(self, '_pending_resume', None)
                        and time.monotonic() >= next_settings):
                    # Optional phone controls must never consume a stop/restart
                    # request or prevent watchdog recovery if their journal or
                    # listener is temporarily unavailable.
                    next_settings = time.monotonic() + 3
                    try:
                        managed = getattr(self, 'managed_backend', None)
                        if managed is not None:
                            observation = managed.tick(self.cfg['backend'])
                            if self.status.get('managedBackend') != observation:
                                self.publish(managedBackend=observation)
                            if (observation.get('state') == 'listener_missing' and action is None and ident is None
                                    and getattr(updates, 'future', None) is None
                                    and self.status.get('updateState') not in {'downloading', 'validating', 'waiting-for-idle'}
                                    and managed.try_idle_repair(self.cfg['backend'], self.stop)):
                                self.publish(state='restarting', recoveryCause='MANAGED_BACKEND_LISTENER_LOST',
                                             recoveryAction='RESTART_DRAINED_OWNER')
                                return RESTART
                    except (OSError, ValueError, RuntimeError, requests.RequestException, subprocess.TimeoutExpired):
                        self.log.warning('Managed AI backend observation deferred; Gateway remains available')
                    try:
                        if getattr(self, 'image_worker', None):
                            self.image_worker.update()
                    except (OSError, ValueError, RuntimeError):
                        self.log.warning('Image Studio needs attention in Marketplace')
                    try:
                        self.owner_controls.reconcile()
                        self.publish(phoneControls=self.owner_controls.description())
                        if self.owner_controls.restart_requested and self.stop():
                            self.publish(state='stopped')
                            return RESTART
                    except (OSError, ValueError, RuntimeError, ControlError, requests.RequestException):
                        self.log.warning('Owner settings could not be reconciled; retrying while Gateway continues')
                if getattr(self, '_pending_resume', None) and action in {'check', 'install'}:
                    raise RuntimeError('Updates are available after runtime admission is confirmed')
                if not getattr(self, '_pending_resume', None) and updates.tick(action, ident, current_cfg, retry_at is not None):
                    return RESTART
            except Exception as exc:
                self.log.exception('Manager operation failed')
                self.publish(error=str(exc))
                if ident:
                    rejection = {'id': ident, 'accepted': False, 'error': str(exc)}
                    if isinstance(exc, ControlError):
                        code = exc.code if isinstance(exc.code, str) and re.fullmatch(r'[a-z][a-z0-9_]{0,95}', exc.code) else 'control_operation_failed'
                        status = exc.status if type(exc.status) is int and 400 <= exc.status <= 599 else 500
                        # Only a typed, bounded public code crosses this local
                        # recovery boundary; arbitrary exception text is not proof.
                        rejection.update(error=code, error_code=code, http_status=status)
                    self.respond(rejection)
            time.sleep(.5)


def supervise(root, *, headless=False, service=None):
    lock = StateDirectoryLock(Path(root) / 'manager.sqlite3')
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        return 1 if service else 0  # A service must own the supervisor it reports.
    manager = None
    try:
        manager = Supervisor(root, headless=headless)
        manager.service = service
        if service:
            manager.startup_reason = 'windows_service'
        return manager.run()
    except Exception as exc:
        if manager:
            manager.log.exception('Supervisor stopped')
            manager.publish(state='error', error=str(exc))
        return 1
    finally:
        if manager:
            if manager.owner_controls:
                manager.owner_controls.close()
            manager.close_desktop_observer()
            windows_job.close(manager.job)
        lock.release()
