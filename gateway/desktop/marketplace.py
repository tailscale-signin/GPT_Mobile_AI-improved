"""Curated Gateway downloads. No request may supply a command, URL, image or Dockerfile."""
import json
import threading
import time
import uuid
from pathlib import Path

from desktop.configuration import atomic_json
from desktop.control_store import ControlError
from v14 import crawler_worker
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock

PACKAGES = ('core', 'browser', 'documents')


def _authorize(store, principal, capability='marketplace.v1'):
    snapshot = store.snapshot(principal)
    if (snapshot['role'] != 'owner' or 'update_mode' not in snapshot['writable_fields'] or
            not snapshot['capabilities'].get(capability)):
        raise ControlError('marketplace_owner_required', 403)
    return snapshot['installation_id']


RUNNING = ('installing', 'testing')
FAILED = ('failed', 'interrupted', 'verification_failed', 'build_failed', 'unavailable', 'access_revoked')


def _read(path):
    try:
        if path.is_symlink() or not path.is_file() or path.stat().st_size > 4096:
            return {}
        item = json.loads(path.read_text(encoding='utf-8'))
        if (item.get('profile') in PACKAGES and item.get('state') in (*RUNNING, *FAILED, 'ready')
                and isinstance(item['id'], str) and uuid.UUID(hex=item['id']).hex == item['id']):
            return item
    except (OSError, ValueError, TypeError, AttributeError, KeyError, RecursionError):
        pass
    return {}


def _record(path, job, state, image=None):
    item = dict(job, state=state, observed_at=int(time.time()))
    if image and crawler_worker.IMAGE.fullmatch(image):
        item['image'] = image
    atomic_json(path, item, retry_windows_sharing=True)
    if state not in RUNNING:
        atomic_json(path.with_name(job['profile'] + '.json'), item, retry_windows_sharing=True)


def _states(root, path):
    # Every WPF bridge request lives in a different process. Share a short-lived
    # observation only when it still refers to the exact selected image.
    report = crawler_worker.readiness(root=root)['profiles']
    states = {}
    for profile, current in report.items():
        state = current['state']
        saved = _read(path.with_name(profile + '.json'))
        stamp = saved.get('observed_at')
        if (state != 'not_prepared' and saved.get('image') and saved['image'] == current.get('imageId')
                and saved.get('profile') == profile and type(stamp) is int and 0 <= time.time() - stamp < 120):
            if saved['state'] == 'unavailable' or (saved['state'] == 'ready' and state == 'installed'):
                state = saved['state']
        elif state == 'not_prepared' and saved.get('state') in FAILED:
            state = saved['state']
        states[profile] = state
    return states


def _new_job(path, profile, testing):
    job = {'profile': profile, 'id': uuid.uuid4().hex, 'state': 'testing' if testing else 'installing',
           'action': 'test' if testing else 'install', 'started_at': int(time.time())}
    _record(path, job, job['state'])
    return job


def _busy_outcome(job, profile, action):
    # A verification phase can belong to an installation. Reuse only the exact
    # action and tool, never a different request that happens to hold the lock.
    same = (job.get('state') in RUNNING and job.get('profile') == profile
            and job.get('action') == action)
    return 'already_running' if same else 'busy'


def _finish(path, job, result):
    state = result.get('state')
    if not (state == 'ready' and result.get('ok') is True) and state not in FAILED:
        state = 'failed'
    _record(path, job, state, result.get('imageId'))


def _install(store, principal, installation, lock, path, job):
    def authorize():
        if _authorize(store, principal) != installation:
            raise ControlError('installation_changed', 409)

    result = {'state': 'failed'}
    try:
        authorize()
        if job['state'] == 'testing':
            result = crawler_worker.test_selected(job['profile'], root=store.root)
        else:
            result = crawler_worker.prepare(confirmed=True, profile=job['profile'], root=store.root,
                                            before_activate=authorize, on_testing=lambda: _record(path, job, 'testing'))
    except ControlError:
        result = {'state': 'access_revoked'}
    except Exception:
        # Only bounded categories can cross the device boundary.
        pass
    finally:
        try:
            _finish(path, job, result)
        finally:
            lock.release()


def probe_local(root):
    """Publish the native bridge's explicit tests to the authorized phone and future bridge reads."""
    path = Path(root) / 'native-crawler-setup' / 'installation.json'
    lock = StateDirectoryLock(path)
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        return {'state': 'busy', 'ok': False, 'outcome': 'busy'}
    try:
        report = crawler_worker.probe(root=root)
        for profile, result in report.get('profiles', {}).items():
            if profile in PACKAGES and result.get('imageId'):
                job = _new_job(path, profile, True)
                _finish(path, job, result)
        return report
    finally:
        lock.release()


def prepare_local(root, profile):
    """The native bridge process owns this synchronous operation, even if its window closes."""
    if profile not in PACKAGES:
        raise ValueError('Select an available package')
    path = Path(root) / 'native-crawler-setup' / 'installation.json'
    lock = StateDirectoryLock(path)
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        return {'state': 'busy', 'ok': False, 'outcome': _busy_outcome(_read(path), profile, 'install')}
    try:
        # A stale click after a phone install must not repeat the download.
        selected = crawler_worker.readiness(root=root).get('profiles', {}).get(profile, {})
        if selected.get('ok'):
            return selected
        if selected.get('state') == 'installed':
            check = crawler_worker.test_selected(profile, root)
            if check.get('ok'):
                job = _new_job(path, profile, True)
                _finish(path, job, check)
                return check
        job = _new_job(path, profile, False)
        result = {'state': 'failed'}
        try:
            result = crawler_worker.prepare(root=root, confirmed=True, profile=profile)
            return result
        finally:
            _finish(path, job, result)
    finally:
        lock.release()


def marketplace(store, principal, command=None):
    installation = _authorize(store, principal)
    if command is not None and (not isinstance(command, dict) or
                                set(command) not in ({'profile', 'confirmed'}, {'profile', 'confirmed', 'action'}) or
                                command.get('action', 'install') not in ('install', 'test') or
                                command['confirmed'] is not True or command['profile'] not in PACKAGES):
        raise ControlError('invalid_marketplace_package', 400)
    return _catalog(store.root, command, store, principal, installation)


def local_status(root):
    return _catalog(root)


def _catalog(root, command=None, store=None, principal=None, installation=None):
    path = Path(root) / 'native-crawler-setup' / 'installation.json'
    lock = StateDirectoryLock(path)
    busy = False
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        busy = True
    try:
        job = _read(path)
        if job.get('state') in RUNNING and not busy:
            job['state'] = 'interrupted'
            _record(path, job, 'interrupted')
        states = _states(root, path)
        outcome = None
        if command and busy:
            outcome = _busy_outcome(job, command['profile'], command.get('action', 'install'))
        elif command:
            profile = command['profile']
            testing = command.get('action') == 'test'
            if testing and states[profile] == 'not_prepared':
                raise ControlError('marketplace_package_missing', 409)
            if testing or states[profile] not in ('installed', 'ready'):
                job = _new_job(path, profile, testing)
                worker = threading.Thread(target=_install, args=(store, principal, installation, lock, path, job),
                                          name='gateway-marketplace', daemon=True)
                worker.start()
                lock = None
                busy = True
                outcome = 'accepted'
            else:
                outcome = 'already_installed'
        if job and busy and job['state'] in RUNNING:
            states[job['profile']] = job['state']
        report = {'version': 1, 'busy': busy, 'packages': states, 'receipt': job.get('id', ''),
                  'active': job.get('profile', '') if busy and job.get('state') in RUNNING else ''}
        if outcome:
            report['outcome'] = outcome
        return report
    finally:
        if lock is not None and not busy:
            lock.release()


def plugin_marketplace(store, principal, raw=None):
    """Separate versioned owner surface. GET is the only list operation."""
    from desktop.gateway_plugins import plugins
    installation = _authorize(store, principal, 'marketplace.plugins.v1')
    if raw is None:
        return plugins(store.root, {})

    def unique(pairs):
        if len(pairs) != len(dict(pairs)):
            raise ValueError
        return dict(pairs)

    try:
        command = json.loads(raw, object_pairs_hook=unique)
    except (ValueError, RecursionError):
        raise ControlError('invalid_plugin_command') from None
    if not command:
        raise ControlError('invalid_plugin_command')
    from v14.paired_plugins import owner_key

    def authorize():
        if _authorize(store, principal, 'marketplace.plugins.v1') != installation:
            raise ControlError('installation_changed', 409)

    return plugins(store.root, command, owner=owner_key(installation, principal), authorize=authorize)
