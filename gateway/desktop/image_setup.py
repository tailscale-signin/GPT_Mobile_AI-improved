"""Explicit local setup and supervision of the optional Windows NVIDIA renderer."""
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time

from cryptography.exceptions import InvalidTag
import httpx

from desktop import windows_job
from desktop.configuration import atomic_json
from v14.engineering_crypto import EngineeringCipher
from v14.image_comfy import Comfy, ENCODER, FLUX, VAE, ImageError
from v14.image_jobs import settings
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock


# Official portable distribution and the Comfy-Org 4B model card's split_files.
PORTABLE = 'https://github.com/Comfy-Org/ComfyUI/releases/download/v0.43.0/ComfyUI_windows_portable_nvidia.7z'
ARCHIVE_DIGEST = '4928f88e6a8407c4574d4f7d92cfeba020d782edba4a076b7d107ecc98955e50'
WEIGHTS = 'https://huggingface.co/Comfy-Org/Flux-2-Klein-4B/resolve/main/split_files/'
ASSETS = (
    ('diffusion_models/' + FLUX, 'ec3d4e733a771f61c052fb4856c48b336c55eaf2c65487c2a1faeb9bbda7a343'),
    ('text_encoders/' + ENCODER, '3eab03a77adb0ee5304a4e677d5c10ac22f9049c1d7c894adca4f8bb39206ca8'),
    ('vae/' + VAE, '868fe7b343cc8f3a19dbcfcafbc3d5f888802be3f89bd81b65b3621a066ce8f3'),
)


def verified_download(url, digest, target, report):
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_file() and not target.is_symlink():
        with target.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() == digest:
                return
        raise ValueError('An installed file differs from the verified package. Move it out before retrying.')
    partial = target.with_suffix('.partial')
    partial.unlink(missing_ok=True)
    try:
        with httpx.Client(follow_redirects=False, timeout=90, trust_env=False) as client:
            for _ in range(8):
                if httpx.URL(url).scheme != 'https':
                    raise ValueError('A download did not use HTTPS.')
                with client.stream('GET', url) as response:
                    if response.is_redirect:
                        url = response.url.join(response.headers['location'])
                        continue
                    response.raise_for_status()
                    checksum, size, last = hashlib.sha256(), 0, 0
                    with partial.open('xb') as file:
                        for chunk in response.iter_bytes(1024 * 1024):
                            size += len(chunk)
                            if size > 9_000_000_000:
                                raise ValueError('Unexpected download size.')
                            checksum.update(chunk)
                            file.write(chunk)
                            if time.monotonic() - last > 1:
                                report(f'Downloading {target.name} · {size / 1e9:.2f} GB')
                                last = time.monotonic()
                    if checksum.hexdigest() != digest:
                        raise ValueError('Package verification failed. No component was activated.')
                    os.replace(partial, target)
                    return
        raise ValueError('Download redirected too many times.')
    except httpx.HTTPError:
        raise ValueError('Could not download the package. Check access to GitHub and Hugging Face.') from None
    finally:
        partial.unlink(missing_ok=True)


def install(folder, report):
    if sys.platform != 'win32':
        raise ValueError('Automatic setup requires Windows x64 with an NVIDIA GPU.')
    runtime = folder / 'ComfyUI_windows_portable'
    if not runtime.exists():
        if shutil.disk_usage(folder).free < 26_000_000_000:
            raise ValueError('Free at least 26 GB for the renderer, local model and working files.')
        with tempfile.TemporaryDirectory(dir=folder) as temporary:
            staging = Path(temporary)
            archive = staging / 'ComfyUI.7z'
            verified_download(PORTABLE, ARCHIVE_DIGEST, archive, report)
            report('Extracting the verified Windows runtime…')
            seven = Path(os.environ['ProgramFiles']) / '7-Zip' / '7z.exe'
            tar = Path(os.environ['SystemRoot']) / 'System32' / 'tar.exe'
            command = ([str(seven), 'x', '-y', str(archive)] if seven.is_file()
                       else [str(tar), '-xf', str(archive)])
            result = subprocess.run(command, cwd=staging, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                    stderr=subprocess.DEVNULL, timeout=900, creationflags=subprocess.CREATE_NO_WINDOW)
            source = staging / runtime.name
            if result.returncode or not (source / 'python_embeded' / 'python.exe').is_file() or not (source / 'ComfyUI' / 'main.py').is_file():
                raise ValueError('Windows could not extract the portable package. Install 7-Zip and retry.')
            source.rename(runtime)
    for name, digest in ASSETS:
        verified_download(WEIGHTS + name, digest, runtime / 'ComfyUI' / 'models' / name, report)


def usage(root):
    # Private jobs never enter this journal. Expose counts and timings only to the local operator.
    db = root / 'data' / 'gateway-images.sqlite'
    if not db.is_file() or db.is_symlink():
        return ''
    try:
        with closing(sqlite3.connect(db.resolve().as_uri() + '?mode=ro', uri=True, timeout=.5)) as connection:
            cipher = EngineeringCipher.records(connection)
            records = [json.loads(cipher.decrypt('image-state:' + key, value)) for key, value in
                       connection.execute('SELECT key,state FROM images LIMIT 256')]
        complete = [job for job in records if job.get('status') == 'completed' and job.get('expires', 0) > time.time()]
        pending = sum(job['status'] in ('queued', 'running') for job in records)
        facts = []
        if pending:
            facts.append(f'{pending} pending')
        if complete:
            count = sum(job['count'] for job in complete)
            seconds = sum(job['durationMs'] for job in complete) / len(complete) / 1000
            facts.append(f'{count} recent images · {seconds:.1f} s average per job')
        return ' · '.join(facts)
    except (OSError, ValueError, InvalidTag, sqlite3.Error, KeyError):
        return ''


def probe(root):
    config = settings(root)
    result = {'installed': (root / 'image-studio' / 'ComfyUI_windows_portable' / 'ComfyUI' / 'main.py').is_file()}
    if not config:
        return dict(result, state='off', message='Image rendering is off.')
    result.update(mode='managed' if config[1] else 'external')
    client = Comfy(*config)
    try:
        stats = client.stats()
        models = [model['name'] for model in client.models()]
        return dict(result, **stats, models=models, state='ready' if models else 'empty',
                    message=' · '.join(filter(None, ['Ready for local rendering', usage(root)])) if models else 'Add a compatible checkpoint or install FLUX.2 Klein.')
    except (ImageError, httpx.HTTPError, ValueError, KeyError, TypeError):
        return dict(result, state='waiting', message='Waiting for ComfyUI. Check the NVIDIA driver and Gateway on this PC.'
                    if config[1] else 'Start ComfyUI locally on port 8188.')
    finally:
        client.close()


def configure(root, args, report):
    if args == {'operation': 'status'}:
        return probe(root)
    if set(args) != {'operation', 'confirmed'} or args['confirmed'] is not True or args['operation'] not in ('off', 'install', 'external', 'managed'):
        raise ValueError('Choose and confirm an Image Studio option on this PC.')
    folder = root / 'image-studio'
    guard = StateDirectoryLock(folder / 'install')
    try:
        guard.acquire()
    except StateDirectoryAlreadyOwned:
        raise ValueError('Image Studio setup is already running on this PC.') from None
    try:
        mode = args['operation']
        if mode == 'install':
            install(folder, report)
            mode = 'managed'
        if mode == 'managed' and not (folder / 'ComfyUI_windows_portable' / 'ComfyUI' / 'main.py').is_file():
            raise ValueError('Install the managed renderer first.')
        atomic_json(root / 'data' / 'image-studio.json', {'mode': mode}, retry_windows_sharing=True)
        return probe(root)
    finally:
        guard.release()


class ImageWorker:
    """The local supervisor owns the process. No phone operation can configure or launch software."""
    def __init__(self, root, job):
        self.root, self.job = root, job
        self.child, self.attempts, self.next_start = None, 0, 0

    def update(self):
        if sys.platform != 'win32':
            return
        selected = settings(self.root)
        if not selected or not selected[1]:
            if self.child is not None and self.child.poll() is None:
                self.child.terminate()
            self.child, self.attempts, self.next_start = None, 0, 0
            return
        if self.child is not None and self.child.poll() is None:
            return
        now = time.monotonic()
        if self.attempts >= 3 or now < self.next_start:
            return
        self.attempts += 1
        self.next_start = now + 30
        port, scratch = selected
        runtime = self.root / 'image-studio' / 'ComfyUI_windows_portable'
        with socket.socket() as probe_socket:
            probe_socket.bind(('127.0.0.1', port))
        inputs = scratch / 'input'
        inputs.mkdir(parents=True, exist_ok=True)
        for item in inputs.glob('nexus_*.png'):
            item.unlink(missing_ok=True)
        env = {key: value for key, value in os.environ.items() if key.upper() in
               {'SYSTEMROOT', 'WINDIR', 'PATH', 'PATHEXT', 'TEMP', 'TMP', 'APPDATA', 'LOCALAPPDATA',
                'PROGRAMDATA', 'PROGRAMFILES', 'USERPROFILE', 'HOMEDRIVE', 'HOMEPATH', 'COMSPEC', 'NUMBER_OF_PROCESSORS'}}
        env.update(HF_HUB_OFFLINE='1', TRANSFORMERS_OFFLINE='1')
        command = [str(runtime / 'python_embeded' / 'python.exe'), '-s', str(runtime / 'ComfyUI' / 'main.py'),
                   '--listen', '127.0.0.1', '--port', str(port), '--disable-auto-launch', '--offline',
                   '--disable-assets', '--disable-all-custom-nodes', '--disable-metadata', '--cache-none',
                   '--input-directory', str(inputs), '--temp-directory', str(scratch), '--preview-method', 'auto']
        self.child = subprocess.Popen(command, cwd=runtime, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                      stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
        windows_job.attach(self.job, self.child)
