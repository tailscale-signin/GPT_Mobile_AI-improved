"""Gateway-owned installation of curated image assets in the managed renderer."""
import json
import os
from pathlib import Path
import shutil
import threading
import time

from v14.image_catalog import CATALOG, DOWNLOAD_GB, installed
from v14.image_comfy import require
from v14.image_download import verified_download
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock

_guard = threading.Lock()
_active = {}


def _state_path(root):
    return root / 'image-studio' / 'catalog-state.json'


def _read(root):
    path = _state_path(root)
    try:
        if path.is_symlink() or path.stat().st_size > 8192:
            return {}
        return json.loads(path.read_text(encoding='utf-8'))
    except (OSError, ValueError):
        return {}


def _write(root, state):
    path = _state_path(root)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix('.' + str(os.getpid()) + '.tmp')
    temporary.write_text(json.dumps(state), encoding='utf-8')
    os.replace(temporary, path)


def catalog(root):
    state = _read(root) if root else {}
    if state.get('state') == 'installing' and root:
        try:
            age = time.time() - _state_path(root).stat().st_mtime
            if age > 180:
                state = dict(state, state='paused', message='Installation interrupted. Install again to resume.')
        except OSError:
            pass
    rows = []
    for key, spec in CATALOG.items():
        status = 'installed' if root and installed(root / 'image-studio', spec) else 'available'
        if state.get('model') == key and state.get('state') in ('installing', 'paused', 'failed'):
            status = state['state'] if status != 'installed' else status
        rows.append(dict(id=key, name=spec['name'], family=spec['family'], speed=spec['speed'],
                         memory=spec['memory'], license=spec['license'], downloadGB=DOWNLOAD_GB.get(key), state=status,
                         message=state.get('message', '') if state.get('model') == key else ''))
    return rows


def install(root, key, authorized):
    require(root is not None and key in CATALOG, 'Choose a managed image model.', 400)
    root = Path(root)
    require((root / 'image-studio/ComfyUI_windows_portable/ComfyUI/main.py').is_file(),
            'Install the managed image renderer on the PC first.', 409)
    with _guard:
        if str(root) in _active:
            require(_active[str(root)][0] == key, 'Another image model is being installed.', 409)
            return catalog(root)
        lock = StateDirectoryLock(root / 'image-studio' / 'catalog-install')
        try:
            lock.acquire()
        except StateDirectoryAlreadyOwned:
            return catalog(root)
        stop = threading.Event()
        _active[str(root)] = (key, stop)
        state = dict(model=key, state='installing', message='Checking storage')
        try:
            _write(root, state)
        except BaseException:
            _active.pop(str(root), None)
            lock.release()
            raise

        def worker():
            try:
                base = root / 'image-studio/ComfyUI_windows_portable/ComfyUI/models'
                # The downloader also checks each target for links and verifies existing files.
                for asset in CATALOG[key]['assets']:
                    if not authorized() or stop.is_set():
                        raise InterruptedError()
                    require(shutil.disk_usage(base).free > 1024**3, 'Free disk space before installing.', 409)
                    target = base / asset.destination
                    require(target.resolve().is_relative_to(base.resolve()) and not target.parent.is_symlink(),
                            'Invalid model storage directory.', 409)
                    def report(message):
                        if not authorized() or stop.is_set():
                            raise InterruptedError()
                        state.update(message=message[:200])
                        _write(root, state)
                    verified_download(asset.url, asset.sha256, target, report)
                state.update(state='ready', message='Verified model files installed')
            except InterruptedError:
                state.update(state='paused', message='Installation paused. Install again to resume.')
            except Exception:
                state.update(state='failed', message='Installation failed. Check storage and network, then retry.')
            finally:
                try:
                    _write(root, state)
                finally:
                    lock.release()
                    with _guard:
                        _active.pop(str(root), None)

        try:
            threading.Thread(target=worker, name='image-model-install', daemon=True).start()
        except Exception:
            _active.pop(str(root), None)
            lock.release()
            raise
    return catalog(root)


def pause(root, key):
    require(root is not None and key in CATALOG, 'Choose a managed image model.', 400)
    with _guard:
        active = _active.get(str(root))
        if active and active[0] == key:
            active[1].set()
    return catalog(Path(root))
