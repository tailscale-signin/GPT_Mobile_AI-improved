"""One verified installation worker; durable per-model state and safe storage management."""
import threading
import time
from pathlib import Path

from v14.image_catalog import CATALOG, DOWNLOAD_GB
from v14.image_comfy import require
from v14.image_download import DownloadError, retry_transfer, verified_download
from v14.image_market_state import (asset_target, file_observation, files_present, model_directory,
                                   public_progress, read_state, verified_files, write_state)
from v14.mesh_catalog import MANAGED, PACKS
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock

_guard = threading.RLock()
_active = {}


def _root(root):
    return Path(root).resolve()


def _save(root, key, state, *, recover_pending=False, following=None):
    models = {k: v for k, v in read_state(root).items() if k in CATALOG or k in PACKS or k in MANAGED}
    if recover_pending:
        # The caller has acquired exclusive installer ownership. Any other
        # pending record belongs to an interrupted worker, not this new one.
        for previous, saved in models.items():
            if previous != key and saved.get('state') in ('installing', 'pausing'):
                models[previous] = dict(saved, state='paused', updatedAt=time.time(),
                                        message='Installation interrupted. Resume to verify and continue.')
    models[key] = dict(state, updatedAt=time.time())
    if following:
        models[following['model']] = dict(following, updatedAt=time.time())
    write_state(root, models)


def _installation_alive(root):
    with _guard:
        if str(root) in _active:
            return True
        lock = StateDirectoryLock(root / 'image-studio' / 'catalog-install')
        try:
            lock.acquire()
        except StateDirectoryAlreadyOwned:
            return True
        finally:
            lock.release()
    return False


def catalog(root, models=None, *, mesh=False, bundles=False):
    """Files, verified bytes, backend compatibility and render success are separate facts."""
    root = _root(root) if root else None
    states = read_state(root) if root else {}
    pending = any(x.get('state') in ('installing', 'pausing') for x in states.values())
    running = root is not None and pending and _installation_alive(root)
    if pending and not running:
        # The worker may have published completion between the snapshot and
        # lock probe. A false pause stops Android polling before selection.
        states = read_state(root)
        running = any(x.get('state') in ('installing', 'pausing') for x in states.values()) and _installation_alive(root)
    rows = []
    for key, spec in (MANAGED if bundles else PACKS if mesh else CATALOG).items():
        state = states.get(key, {})
        matches = [m for m in (models or []) if m.get('catalogId') == key]
        curated_present = bool(root and files_present(root, spec))
        present = curated_present or bool(matches)
        verified = bool(root and verified_files(root, spec, state))
        status = 'installed' if present else 'available'
        message = state.get('message', '')
        message = message[:200] if isinstance(message, str) else ''
        if state.get('state') in ('installing', 'pausing'):
            status = state['state'] if running else 'paused'
            if not running:
                message = 'Installation interrupted. Resume to verify and continue.'
        elif state.get('state') in ('paused', 'failed'):
            status = state['state']
        elif status == 'installed' and not verified:
            message = ('Model files found. Use Verify to check the curated installation.' if curated_present else
                       'Local variant found. Select the installed model; manage its files on the PC.')
        usable = [m for m in matches if m.get('compatibility') not in ('unsupported', 'unavailable')]
        compatibility = 'unverified'
        compatibility_message = 'Renderer compatibility has not been checked.'
        if matches:
            best = next((m for m in usable if m.get('compatibility') == 'compatible'), (usable or matches)[0])
            compatibility = best.get('compatibility', 'unverified')
            compatibility_message = best.get('compatibilityMessage', '')
        elif present and models is not None:
            compatibility = 'unavailable'
            compatibility_message = 'Files are installed but the renderer has not discovered this model. Refresh or restart the renderer.'
        row = dict(id=key, name=spec['name'], family=spec['family'], speed=spec['speed'],
                   memory=spec['memory'], license=spec['license'], downloadGB=spec.get('downloadGB', DOWNLOAD_GB.get(key)),
                   state=status, message=message, verified=verified, filesInstalled=present,
                   verifiable=curated_present and not verified,
                   generationVerified=False, compatibility=compatibility, compatibilityMessage=compatibility_message,
                   modelIds=[m['id'] for m in usable if isinstance(m.get('id'), str)],
                   removable=not mesh and verified and status == 'installed')
        progress = public_progress(state)
        if progress is not None:
            row['progress'] = progress
        if isinstance(state.get('failureCode'), str):
            row['failureCode'] = state['failureCode'][:80]
        if bundles:
            row.update(id=key.removeprefix('auto-'), removable=False, oneClick=True, verified=False)
            index, count = state.get('batchIndex'), state.get('batchCount')
            if (status == 'installing' and type(index) is int and type(count) is int and
                    1 <= index <= count <= len(MANAGED)):
                row['message'] = f'Model {index} of {count} · {message}'[:200]
        rows.append(row)
    return rows


def install(root, key, authorized, *, desktop_progress=None, mesh=False, setup=None, already_tested=None):
    offers = MANAGED if setup else PACKS if mesh else CATALOG
    request = key
    batch = bool(setup and request == 'auto-all')
    require(root is not None and (batch or key in offers), 'Choose a managed model.', 400)
    root = _root(root)
    require(mesh or (root / 'image-studio/ComfyUI_windows_portable/ComfyUI/main.py').is_file(),
            'Install the managed image renderer on the PC first.', 409)
    require(authorized(), 'Gateway permission changed. Reconnect before installing.', 403)
    with _guard:
        active = _active.get(str(root))
        if active:
            require(desktop_progress is None, 'An image installation is already running on this PC.', 409)
            require(active['request'] == request, 'Another image model is being installed.', 409)
            return catalog(root, mesh=mesh, bundles=bool(setup))
        lock = StateDirectoryLock(root / 'image-studio' / 'catalog-install')
        try:
            lock.acquire()
        except StateDirectoryAlreadyOwned:
            prior = read_state(root)
            duplicate = any(state.get('request', name) == request and state.get('state') in ('installing', 'pausing')
                            for name, state in prior.items())
            require(desktop_progress is None and duplicate,
                    'Another image installation is running on this PC.', 409)
            return catalog(root, mesh=mesh, bundles=bool(setup))
        try:
            queue = list(MANAGED) if batch else [key]
            if batch and already_tested:
                queue = [name for name in queue if not already_tested(name.removeprefix('auto-'))]
            require(authorized(), 'Gateway permission changed. Reconnect before installing.', 403)
        except BaseException:
            lock.release()
            raise
        if not queue:
            lock.release()
            return catalog(root, mesh=mesh, bundles=True)
        key = queue[0]
        stop = threading.Event()
        active = dict(model=key, request=request, stop=stop, thread=None)
        _active[str(root)] = active

        def initial(key):
            prior = read_state(root).get(key, {})
            receipts = prior.get('verifiedFiles') if isinstance(prior.get('verifiedFiles'), dict) else {}
            batch_info = dict(batchIndex=queue.index(key) + 1, batchCount=len(queue)) if batch else {}
            return dict(model=key, request=request, state='installing', message='Checking model files and storage', **batch_info,
                        verifiedFiles={k: v for k, v in receipts.items() if k in {a.destination for a in offers[key]['assets']}})

        state = initial(key)
        shared = {}
        try:
            _save(root, key, state, recover_pending=True)
        except BaseException:
            _active.pop(str(root), None)
            lock.release()
            raise

        def stage(message, stamp=None):
            with _guard:
                if not authorized() or stop.is_set():
                    raise InterruptedError()
                previous = state.pop('progress', None)
                progress = getattr(message, 'progress', None)
                if isinstance(progress, dict):
                    state['progress'] = progress
                if stamp:
                    state['runtime'] = stamp
                if stamp or state['message'] != str(message) or previous != progress:
                    state['message'] = str(message)[:200]
                    _save(root, key, state)

        def install_one():
            try:
                if setup:
                    from desktop import mesh_setup
                    model = key.removeprefix('auto-')
                    mesh_setup.preflight(root, model, stage)
                assets = offers[key]['assets']
                for index, asset in enumerate(assets, 1):
                    if not authorized() or stop.is_set():
                        raise InterruptedError()
                    target = asset_target(root, asset)
                    def report(message):
                        with _guard:
                            if not authorized() or stop.is_set():
                                raise InterruptedError()
                            state.update(message=str(message)[:200])
                            progress = getattr(message, 'progress', None)
                            if isinstance(progress, dict):
                                state['progress'] = dict(progress, fileIndex=index, fileCount=len(assets))
                            _save(root, key, state)
                        if desktop_progress is not None:
                            desktop_progress(f'File {index} of {len(assets)} · {message}')
                    options = dict(access_root=root) if setup or offers[key]['family'] == 'flux3' else {}
                    observation = shared.get((target, asset.sha256))
                    if not observation or file_observation(target, asset.sha256) != observation:
                        def transfer():
                            return verified_download(asset.url, asset.sha256, target, report, **options)
                        observation = (retry_transfer(transfer, stage, f'file {index} of {len(assets)}', stop=stop)
                                       if setup else transfer())
                        shared[(target, asset.sha256)] = observation
                    with _guard:
                        if not authorized() or stop.is_set():
                            raise InterruptedError()
                        require(isinstance(observation, dict) and observation.get('sha256') == asset.sha256 and
                                file_observation(target, asset.sha256) == observation,
                                'The installed file changed. Check Image Studio storage.', 409)
                        state['verifiedFiles'][asset.destination] = observation
                        _save(root, key, state)
                if setup:
                    stamp = mesh_setup.prepare(root, model, stage)
                    stage('Starting the local GPU test', stamp)
                    result = setup(model, stage)
                with _guard:
                    if not authorized() or stop.is_set():
                        raise InterruptedError()
                    require(verified_files(root, offers[key], state), 'Model files changed during installation.', 409)
                    state.update(state='ready', message=result if setup else 'Files verified. Refresh 3D Studio and run the local GPU test.'
                                 if mesh else 'Model files verified. Choose the model to generate an image.')
            except InterruptedError:
                state.update(state='paused', message='Installation paused. Resume to continue.')
            except DownloadError as error:
                state.update(state='paused' if error.code == 'IMAGE_DOWNLOAD_INTERRUPTED' else 'failed',
                             failureCode=error.code, message=str(error))
            except Exception:
                state.update(state='failed', failureCode='IMAGE_INSTALL_FAILED',
                             message='Installation could not finish. Check model files, storage and the PC connection, then retry.')

        def worker():
            nonlocal key, state
            try:
                for following in queue[1:] + [None]:
                    install_one()
                    with _guard:
                        if not following or state['state'] == 'paused' or stop.is_set() or not authorized():
                            _save(root, key, state)
                            break
                        next_state = initial(following)
                        # A restart must never expose two active models or an idle gap between them.
                        _save(root, key, state, following=next_state)
                        key, state = following, next_state
                        active['model'] = key
            finally:
                lock.release()
                with _guard:
                    _active.pop(str(root), None)

        try:
            active['thread'] = threading.Thread(target=worker, name='image-model-install', daemon=True)
            active['thread'].start()
        except Exception:
            state.update(state='failed', message='The installer could not start. Try again.')
            try:
                _save(root, key, state)
            finally:
                _active.pop(str(root), None)
                lock.release()
            raise
    if desktop_progress is not None:
        # The native bridge exits after its result. Wait outside the guard so the
        # worker can publish durable progress and release its installer lock.
        active['thread'].join()
    return catalog(root, mesh=mesh, bundles=bool(setup))


def pause(root, key, *, mesh=False, setup=None):
    offers = MANAGED if setup else PACKS if mesh else CATALOG
    require(root is not None and key in offers, 'Choose a managed model.', 400)
    root = _root(root)
    with _guard:
        active = _active.get(str(root))
        if active and active['model'] == key:
            active['stop'].set()
            state = read_state(root).get(key, {})
            _save(root, key, dict(state, state='pausing', message='Pausing the download. Saved files will be kept.'))
        elif read_state(root).get(key, {}).get('state') in ('installing', 'pausing'):
            require(not _installation_alive(root), 'This installation is owned by another Gateway process. Pause it on that PC.', 409)
    return catalog(root, mesh=mesh, bundles=bool(setup))


def remove(root, key, authorized=lambda: True):
    """Caller holds the inference scheduler idle; imported/changed/shared files are retained."""
    require(root is not None and key in CATALOG, 'Choose a managed image model.', 400)
    root = _root(root)
    with _guard:
        require(authorized(), 'Gateway permission changed. Reconnect before removing a model.', 403)
        require(str(root) not in _active, 'Wait for the active installation to finish or pause.', 409)
        lock = StateDirectoryLock(root / 'image-studio' / 'catalog-install')
        try:
            lock.acquire()
        except StateDirectoryAlreadyOwned:
            require(False, 'Another image installation is running on this PC.', 409)
        try:
            require(authorized(), 'Gateway permission changed. Reconnect before removing a model.', 403)
            states = read_state(root)
            state = states.get(key, {})
            if state.get('state') == 'removed':
                return catalog(root)
            receipt = state.get('verifiedFiles', {})
            require(isinstance(receipt, dict) and receipt,
                    'This model was imported manually. Manage its files on the PC.', 409)
            shared = {a.destination for other, spec in CATALOG.items() if other != key and files_present(root, spec)
                      for a in spec['assets']}
            targets = []
            for asset in CATALOG[key]['assets']:
                # Encoders/VAEs can also serve local profiles and alternative precision variants.
                # Keep reusable components even when no other curated bundle is complete.
                if asset.destination in shared or asset.destination.split('/', 1)[0] not in ('checkpoints', 'diffusion_models'):
                    continue
                target = asset_target(root, asset)
                if not target.exists():
                    continue  # An interrupted removal is safe to resume.
                require(receipt.get(asset.destination) is not None and
                        file_observation(target, asset.sha256) == receipt[asset.destination],
                        'A model file changed on the PC. Manage that file on the PC to protect your changes.', 409)
                targets.append((asset, receipt[asset.destination]))
            for asset, observation in targets:
                require(authorized(), 'Gateway permission changed. Reconnect before removing a model.', 403)
                target = asset_target(root, asset)
                require(file_observation(target, asset.sha256) == observation,
                        'A model file changed on the PC. Manage that file on the PC to protect your changes.', 409)
                target.unlink()
            _save(root, key, dict(model=key, state='removed', message='Model weights removed. Reusable components were kept.'))
        finally:
            lock.release()
    return catalog(root)


def stop(root, timeout=5):
    if not root:
        return
    with _guard:
        active = _active.get(str(_root(root)))
        if active:
            active['stop'].set()
    if active and active['thread']:
        active['thread'].join(timeout)
