"""Curated Gateway downloads. No request may supply a command, URL, image or Dockerfile."""
import json
import threading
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


def _read(path):
    try:
        item = json.loads(path.read_text(encoding='utf-8'))
        if (item.get('profile') in PACKAGES and item.get('state') in
                ('installing', 'ready', 'failed', 'interrupted', 'verification_failed', 'build_failed', 'unavailable')):
            return item
    except (OSError, ValueError, AttributeError):
        pass
    return {}


def _install(store, principal, lock, path, job):
    state = 'failed'
    try:
        _authorize(store, principal)
        result = crawler_worker.prepare(confirmed=True, profile=job['profile'], root=store.root)
        if result.get('ok') and result.get('state') == 'ready':
            state = 'ready'
        elif result.get('state') in ('verification_failed', 'build_failed', 'unavailable'):
            state = result['state']
    except Exception:
        # Only a bounded error category is safe to show on a second device.
        state = 'failed'
    finally:
        try:
            atomic_json(path, dict(job, state=state))
        finally:
            lock.release()


def marketplace(store, principal, command=None):
    _authorize(store, principal)
    folder = Path(store.root) / 'native-crawler-setup'
    path = folder / 'installation.json'
    lock = StateDirectoryLock(folder / 'owner')
    if command is not None and (not isinstance(command, dict) or set(command) != {'profile', 'confirmed'} or
                                command['confirmed'] is not True or command['profile'] not in PACKAGES):
        raise ControlError('invalid_marketplace_package', 400)
    busy = False
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        busy = True
    try:
        job = _read(path)
        if job.get('state') == 'installing' and not busy:
            job['state'] = 'interrupted'
            atomic_json(path, job)
        report = crawler_worker.readiness(root=store.root)['profiles']
        # A timeout can be reconciled by GET. Repeating the tap never builds an installed package.
        if command and not busy:
            profile = command['profile']
            if report[profile]['state'] not in ('installed', 'ready'):
                job = {'profile': profile, 'state': 'installing', 'id': uuid.uuid4().hex}
                atomic_json(path, job)
                worker = threading.Thread(target=_install, args=(store, principal, lock, path, job),
                                          name='gateway-marketplace', daemon=True)
                worker.start()
                lock = None  # the worker releases this same cross-process lock after verification
                busy = True
        states = {name: report[name]['state'] for name in PACKAGES}
        if job and states[job['profile']] not in ('installed', 'ready') and job['state'] != 'ready':
            states[job['profile']] = job['state']
        return {'version': 1, 'busy': busy, 'packages': states, 'receipt': job.get('id', '')}
    finally:
        if lock is not None and not busy:
            lock.release()


def plugin_marketplace(store, principal, raw=None):
    """Separate versioned owner surface. GET is the only list operation."""
    from desktop.gateway_plugins import plugins
    _authorize(store, principal, 'marketplace.plugins.v1')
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
    return plugins(store.root, command)
