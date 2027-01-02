"""Reproducible Windows 3D environments, separate from user and Image Studio nodes."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import socket
import stat
import subprocess
import tempfile
import time
import zipfile

import httpx

from v14 import mesh_catalog as mc
from v14.image_comfy import ImageError, require
from v14.image_download import DownloadError, verified_download
from v14.image_market_state import checked_target, read_state, verified_files
from v14.voice_process import external_dll_search

PORTABLE = ('https://github.com/Comfy-Org/ComfyUI/releases/download/v0.50.0/ComfyUI_windows_portable_nvidia.7z',
            'ee186ed7678eba4ce4afde6c1d4c0ff8eff708043fa7bf926c2bdb28e7b59f1d')
HI = ('https://codeload.github.com/Aero-Ex/ComfyUI-Hi3D/zip/d1ad696c461893e55e1069bcf956e488c80d2463',
      'c0fd903b0825ee04660c01d2b8c0c0d7eb4b7d6ef507f8d34af49a939a3cfe42')


def checked(root, relative):
    # Apply the model installer's link checks to staging, runtime and cache paths too.
    return checked_target(root, root / 'mesh-studio/managed', relative)


def source(root, package, report, suffix='.zip'):
    url, digest = package
    path = checked(root, 'cache/' + digest + suffix)
    verified_download(url, digest, path, report)
    return path


def unpack(archive, destination, *, single=None):
    """All sources have a common top-level folder. Only extract uv.exe from the tools archive."""
    with zipfile.ZipFile(archive) as bundle:
        files = bundle.infolist()
        if len(files) > 16000 or sum(f.file_size for f in files) > 512 * 1024**2:
            raise ValueError('Unexpected archive size.')
        folder = None
        for entry in files:
            # zipfile normalizes Windows separators and trims NUL suffixes.
            # Validate the actual member name before using any rewritten path.
            if entry.orig_filename != entry.filename:
                raise ValueError('Invalid source path.')
            path = PurePosixPath(entry.filename)
            if (path.is_absolute() or '..' in path.parts or not path.parts or '\\' in entry.filename
                    or ':' in entry.filename or stat.S_ISLNK(entry.external_attr >> 16)):
                raise ValueError('Invalid source path.')
            if entry.is_dir() or (single and path.name != single):
                continue
            folder = folder or path.parts[0]
            if not single and (len(path.parts) < 2 or folder != path.parts[0]):
                raise ValueError('Unexpected archive structure.')
            target = destination / single if single else destination.joinpath(*path.parts[1:])
            target.parent.mkdir(exist_ok=True, parents=True)
            with bundle.open(entry) as src, target.open('xb') as dst:
                shutil.copyfileobj(src, dst)


def environment():
    # Do not pass Gateway credentials, Python paths, package mirrors or Hub tokens to children.
    allowed = {'SYSTEMROOT', 'WINDIR', 'SYSTEMDRIVE', 'COMSPEC', 'PATHEXT', 'PROCESSOR_ARCHITECTURE',
               'PROGRAMFILES', 'PROGRAMFILES(X86)', 'PROGRAMW6432', 'PROGRAMDATA', 'TMP', 'TEMP',
               'USERPROFILE', 'LOCALAPPDATA', 'APPDATA', 'NUMBER_OF_PROCESSORS', 'COMPUTERNAME'}
    env = {k: v for k, v in os.environ.items() if k.upper() in allowed}
    env.update(PATH=str(Path(os.environ['SystemRoot']) / 'System32'), PYTHONNOUSERSITE='1',
               HF_HUB_OFFLINE='1', TRANSFORMERS_OFFLINE='1', HF_HUB_DISABLE_TELEMETRY='1')
    return env


@contextmanager
def child(args, cwd, env):
    # Gateway startup and bundle discovery are portable. Only a managed child
    # needs the Windows process supervisor.
    from desktop import windows_job
    job = windows_job.create()
    try:
        with external_dll_search():
            proc = subprocess.Popen(args, cwd=cwd, env=env, creationflags=subprocess.CREATE_NO_WINDOW,
                                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        with proc:
            try:
                windows_job.attach(job, proc)
                yield proc
            finally:
                if proc.poll() is None:
                    proc.kill()
    finally:
        windows_job.close(job)


def run(args, cwd, env, report, message, timeout=1800):
    report(message)
    until = time.monotonic() + timeout
    with child(args, cwd, env) as proc:
        while proc.poll() is None and time.monotonic() < until:
            time.sleep(2)
            report(message)
        if proc.poll() != 0:
            raise DownloadError('MESH_BUILD', message + ' failed. Check disk space, drivers and Windows prerequisites, then retry.')


def runtime(root, model):
    if model == mc.KANDI:
        from desktop.mesh_kandinsky import layout
        return layout(root)
    base = checked(root, 'portable-' + PORTABLE[1][:12])
    return base / 'python_embeded/python.exe', base / 'ComfyUI', 'GatewayHi3D' if model == mc.HI3D else None


def signature(root, model):
    """Bind qualification to installed components. No cold-start hashing of multi-GB weights."""
    python, comfy, node = runtime(root, model)
    files = [python, comfy / 'main.py', comfy / 'comfy/cli_args.py']
    if node:
        folder = comfy / 'custom_nodes' / node
        files.append(folder / '__init__.py')
        if model == mc.HI3D:
            files.append(folder / 'nodes_hi3d.py')
    if model == mc.KANDI:
        files.extend([comfy.parent / 'complete', mc_path(root, 'dino/config.json')])
    digest = hashlib.sha256(b'gateway-mesh-setup-1')
    for path in files:
        checked_target(root, root, path.relative_to(root))
        if not path.is_file() or path.stat().st_size > 16 * 1024**2:
            return None
        digest.update(str(path).encode())
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def mc_path(root, name):
    return checked_target(root, root / 'mesh-studio/models', name)


def installed(root, model, state=None):
    if not root or model not in mc.BUNDLES:
        return None
    if state is None:
        state = read_state(root).get('auto-' + model, {})
    try:
        stamp = state.get('runtime')
        if stamp and verified_files(root, mc.BUNDLES[model], state) and stamp == signature(root, model):
            return 'managed-' + stamp + '-'
    except (ValueError, OSError):
        pass
    return None


def preflight(root, model, report):
    if os.name != 'nt' or os.environ.get('PROCESSOR_ARCHITECTURE', '').upper() != 'AMD64':
        raise DownloadError('MESH_WINDOWS', 'Use Windows x64 Gateway with an NVIDIA GPU.')
    checked(root, 'cache').mkdir(parents=True, exist_ok=True)
    if model == mc.KANDI:
        from desktop.mesh_kandinsky import preflight as prerequisites
        prerequisites(root, report)


def prepare(root, model, report):
    python, comfy, node = runtime(root, model)
    base = comfy.parent
    if model == mc.KANDI:
        from desktop.mesh_kandinsky import build
        build(root, report)
    elif not base.exists():
        archive = source(root, PORTABLE, report, '.7z')
        with tempfile.TemporaryDirectory(dir=base.parent) as tmp:
            seven = Path(os.environ['ProgramFiles']) / '7-Zip/7z.exe'
            tar = Path(os.environ['SystemRoot']) / 'System32/tar.exe'
            args = [seven, 'x', '-y', archive] if seven.is_file() else [tar, '-xf', archive]
            run(args, tmp, environment(), report, 'Extracting ComfyUI for Windows')
            staging = Path(tmp) / 'ComfyUI_windows_portable'
            if not (staging / 'ComfyUI/main.py').is_file() or not (staging / 'python_embeded/python.exe').is_file():
                raise DownloadError('MESH_EXTRACT', 'Windows could not extract ComfyUI. Install 7-Zip and retry.')
            staging.rename(base)
        archive.unlink(missing_ok=True)
    if model == mc.HI3D:
        target = checked_target(root, root, (comfy / 'custom_nodes' / node).relative_to(root))
        if not target.exists():
            archive = source(root, HI, report)
            report('Installing Hi3D refinement nodes')
            with tempfile.TemporaryDirectory(dir=base.parent) as tmp:
                package = Path(tmp) / 'nodes'
                unpack(archive, package)
                if not (package / '__init__.py').is_file():
                    raise DownloadError('MESH_NODE', 'The Hi3D extension is incomplete.')
                package.rename(target)
    stamp = signature(root, model)
    if not stamp:
        raise DownloadError('MESH_RUNTIME', 'The Windows 3D runtime is incomplete. Check storage and retry.')
    return stamp


def launch(root, model, work, port):
    python, comfy, node = runtime(root, model)
    config = work / 'models.yaml'
    paths = {folder: folder for folder in ('diffusion_models', 'vae', 'background_removal', 'clip_vision')}
    if model == mc.HI3D:
        paths.update(checkpoints='hi3d/checkpoints', clip_vision='clip_vision\nhi3d/clip_vision')
    config.write_text(json.dumps({'gateway': dict(paths, base_path=str(root / 'mesh-studio/models'))}), encoding='utf-8')
    env = environment()
    args = [python, '-s', comfy / 'main.py', '--listen', '127.0.0.1', '--port', str(port),
            '--offline', '--disable-metadata', '--disable-auto-launch', '--disable-assets',
            '--disable-all-custom-nodes', '--extra-model-paths-config', config]
    for name in ('input', 'output', 'user', 'temp'):
        (work / name).mkdir()
        args += ['--' + name + '-directory', work / name]
    if node:
        args += ['--whitelist-custom-nodes', node]
    if model == mc.KANDI:
        args += ['--disable-cuda-malloc', '--cache-classic', '--disable-dynamic-vram']
        env.update(PYTORCH_CUDA_ALLOC_CONF='backend:cudaMallocAsync', OMP_NUM_THREADS='4',
                   HOME=str(comfy.parent / 'profile'), USERPROFILE=str(comfy.parent / 'profile'))
    else:
        args += ['--cache-none']
    return args, comfy, env


@contextmanager
def renderer(job, verify, adapter):
    """One job, one loopback process. The GPU lease encloses startup and teardown."""
    root, model = mc.desktop_root(), job['model']
    stamp = installed(root, model)
    require(stamp and job['setup'].startswith(stamp), '3D components changed. Run setup again.', 409)
    require(job['status'] == 'queued', 'Gateway restarted during 3D processing. Start a new job.', 409)
    with tempfile.TemporaryDirectory(dir=checked(root, 'cache'), ignore_cleanup_errors=True) as temp:
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
        work = Path(temp)
        verify()
        with child(*launch(root, model, work, port)) as proc:
            client = adapter(port)
            client.managed_root, client.bundle = work, stamp
            try:
                until = time.monotonic() + 180
                while True:
                    verify()
                    require(proc.poll() is None and time.monotonic() < until,
                            '3D Studio could not start ComfyUI. Check your NVIDIA driver and storage.', 409)
                    try:
                        client.stats()
                        break
                    except httpx.TransportError:
                        time.sleep(0.5)
                yield client
            finally:
                client.close()
