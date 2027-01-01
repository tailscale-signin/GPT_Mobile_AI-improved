"""Bounded per-model installation observations; never hash GBs during catalogue reads."""
import hashlib
import json
import stat
from pathlib import Path

from desktop.configuration import atomic_json


def state_path(root):
    return Path(root) / 'image-studio' / 'catalog-state.json'


def read_state(root):
    path = state_path(root)
    try:
        if path.is_symlink() or path.stat().st_size > 131072:
            return {}
        state = json.loads(path.read_text(encoding='utf-8'))
        if not isinstance(state, dict):
            return {}
        if state.get('schemaVersion') == 2:
            models = state.get('models')
            return {k: v for k, v in models.items() if isinstance(k, str) and isinstance(v, dict)} if isinstance(models, dict) else {}
        # The original installer retained only the most recent model. Preserve it.
        key = state.get('model')
        return {key: state} if isinstance(key, str) else {}
    except (OSError, ValueError, RecursionError):
        return {}


def write_state(root, models):
    path = state_path(root)
    if path.is_symlink() or path.parent.is_symlink():
        raise ValueError('Check the Image Studio storage directory on the PC.')
    atomic_json(path, dict(schemaVersion=2, models=models), retry_windows_sharing=True)


def model_directory(root):
    return Path(root) / 'image-studio' / 'ComfyUI_windows_portable' / 'ComfyUI' / 'models'


def asset_target(root, asset):
    base = (Path(root) / 'mesh-studio/models' if getattr(asset, 'mesh_asset', False) else model_directory(root))
    return checked_target(root, base, asset.destination)


def checked_target(root, base, relative):
    target = base / relative
    # Curated paths are relative. Also reject redirected ancestors and hard links.
    if not target.resolve().is_relative_to(base.resolve()) or '..' in Path(relative).parts or Path(relative).is_absolute():
        raise ValueError('Check the Image Studio model directory on the PC.')
    for parent in (target, *target.parents):
        if parent.is_symlink() or getattr(parent, 'is_junction', lambda: False)():
            raise ValueError('Model storage cannot use redirected directories.')
        if parent == Path(root):
            break
    return target


def observation_from_stat(value, digest):
    if not stat.S_ISREG(value.st_mode) or value.st_nlink != 1:
        return None
    return dict(sha256=digest, size=value.st_size, mtimeNs=value.st_mtime_ns,
                ctimeNs=value.st_ctime_ns, device=value.st_dev, inode=value.st_ino)


def file_observation(path, digest):
    try:
        observed = observation_from_stat(path.lstat(), digest)
        # Small components can be overwritten within a single Windows timestamp tick.
        # Recheck their bytes when comparing receipts, never read large weights here.
        if observed and digest and observed['size'] <= 65536:
            with path.open('rb') as stream:
                data = stream.read(observed['size'] + 1)
            if len(data) != observed['size'] or hashlib.sha256(data).hexdigest() != digest:
                return None
            if observation_from_stat(path.lstat(), digest) != observed:
                return None
        return observed
    except FileNotFoundError:
        return None


def verified_files(root, spec, state):
    """True only for unchanged files whose complete bytes the installer verified."""
    receipt = state.get('verifiedFiles')
    if not isinstance(receipt, dict) or len(receipt) != len(spec['assets']):
        return False
    try:
        return all(receipt.get(a.destination) is not None and
                   file_observation(asset_target(root, a), a.sha256) == receipt[a.destination]
                   for a in spec['assets'])
    except (OSError, ValueError):
        return False


def files_present(root, spec):
    try:
        return all(file_observation(asset_target(root, a), '') is not None for a in spec['assets'])
    except (OSError, ValueError):
        return False


def public_progress(state):
    value = state.get('progress')
    if not isinstance(value, dict):
        return None
    result = {key: value[key] for key in ('downloadedBytes', 'totalBytes', 'fileIndex', 'fileCount')
              if type(value.get(key)) is int and 0 <= value[key] <= 64_000_000_000}
    if value.get('phase') in ('checking', 'downloading', 'verifying', 'complete'):
        result['phase'] = value['phase']
    return result or None
