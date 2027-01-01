"""Explicit local setup and supervision of the optional Windows NVIDIA renderer."""
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time

from cryptography.exceptions import InvalidTag
import httpx

from desktop import image_access, windows_job
from desktop.configuration import atomic_json
from v14.engineering_crypto import EngineeringCipher
from v14.image_comfy import Comfy, ENCODER, FLUX, VAE, ImageError
from v14.image_jobs import settings
from v14.image_tools import LocalTools, NAMES, local_model_ids, pipeline_ids, tool_settings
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


_MAX_DOWNLOAD = 9_000_000_000


def _saved_bytes(path):
    if path.is_symlink() or path.exists() and (not path.is_file() or path.stat().st_nlink != 1):
        raise ValueError('Move the unexpected download entry out before retrying.')
    return path.stat().st_size if path.exists() else 0


def _resume_size(response, offset):
    if response.headers.get('content-encoding', 'identity').lower() != 'identity':
        raise ValueError('Unexpected download encoding.')
    if response.status_code == 206 and offset:
        match = re.fullmatch(r'bytes ([0-9]+)-([0-9]+)/([0-9]+)', response.headers.get('content-range', ''))
        if match:
            start, end, size = map(int, match.groups())
            if start == offset and start <= end and end + 1 == size <= _MAX_DOWNLOAD:
                return size
        raise ValueError('Invalid range for the saved download.')
    if response.status_code != 200:
        raise ValueError('Unexpected download response.')
    length = response.headers.get('content-length')
    if length is None:
        return None
    if not length.isdigit() or not 0 < int(length) <= _MAX_DOWNLOAD:
        raise ValueError('Unexpected download size.')
    return int(length)


def verified_download(url, digest, target, report):
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_symlink():
        raise ValueError('Download targets cannot be symbolic links.')
    if target.is_file():
        with target.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() == digest:
                return
        raise ValueError('An installed file differs from the verified package. Move it out before retrying.')
    partial = target.with_suffix('.partial')
    offset = _saved_bytes(partial)
    if offset > _MAX_DOWNLOAD:
        raise ValueError('Unexpected saved download size.')
    if offset:
        with partial.open('rb') as stream:
            already_verified = hashlib.file_digest(stream, 'sha256').hexdigest() == digest
        if already_verified:
            os.replace(partial, target)
            return
    try:
        with httpx.Client(follow_redirects=False, timeout=90, trust_env=False) as client:
            for _ in range(8):
                if httpx.URL(url).scheme != 'https':
                    raise ValueError('A download did not use HTTPS.')
                headers = {'Accept-Encoding': 'identity'}
                if offset:
                    headers['Range'] = f'bytes={offset}-'
                with client.stream('GET', url, headers=headers) as response:
                    if response.is_redirect:
                        url = response.url.join(response.headers['location'])
                        continue
                    if response.status_code == 416 and offset:
                        # An obsolete prefix cannot be resumed. Require a fresh full response.
                        offset = 0
                        continue
                    response.raise_for_status()
                    total = _resume_size(response, offset)
                    if response.status_code == 200:
                        # Range ignored, or the artifact changed. Never append a full response.
                        partial.unlink(missing_ok=True)
                        offset = 0
                    size, last, start = offset, 0, time.monotonic()
                    with partial.open('ab' if offset else 'xb') as file:
                        if file.tell() != offset:
                            raise ValueError('The partial download changed. Retry setup.')
                        for chunk in response.iter_bytes():
                            size += len(chunk)
                            if size > (total or _MAX_DOWNLOAD):
                                raise ValueError('Unexpected download size.')
                            file.write(chunk)
                            now = time.monotonic()
                            if now - last > 1:
                                eta = ''
                                if total and now - start > 1 and size > offset:
                                    remaining = (total - size) * (now - start) / (size - offset)
                                    eta = f' · about {remaining:.0f} s left'
                                report(f'Downloading {target.name} · {size / 1e9:.2f} GB{eta}')
                                last = now
                    if total is not None and size != total:
                        raise ValueError('Download incomplete. Retry setup to resume.')
                    with partial.open('rb') as stream:
                        checksum = hashlib.file_digest(stream, 'sha256')
                    if checksum.hexdigest() != digest:
                        partial.unlink(missing_ok=True)
                        raise ValueError('Package verification failed. No component was activated.')
                    os.replace(partial, target)
                    return
        raise ValueError('Download redirected too many times.')
    except httpx.HTTPError:
        raise ValueError('Download interrupted. Check access to GitHub and Hugging Face and retry setup to resume.') from None


def install(folder, report, *, starter_model=True):
    if sys.platform != 'win32':
        raise ValueError('Automatic setup requires Windows x64 with an NVIDIA GPU.')
    runtime = folder / 'ComfyUI_windows_portable'
    if not runtime.exists():
        archive = folder.resolve() / 'ComfyUI.7z'
        retained = _saved_bytes(archive if archive.exists() else archive.with_suffix('.partial'))
        if shutil.disk_usage(folder).free + min(retained, _MAX_DOWNLOAD) < 26_000_000_000:
            raise ValueError('Free at least 26 GB for the renderer, local model and working files.')
        # Keep the verified archive and partial outside the disposable extraction tree.
        verified_download(PORTABLE, ARCHIVE_DIGEST, archive, report)
        with tempfile.TemporaryDirectory(dir=folder) as temporary:
            staging = Path(temporary)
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
            archive.unlink()
    if not starter_model:
        return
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


def _profile_warning_summary(stats):
    warnings = stats.get('catalogWarnings')
    if not isinstance(warnings, list):
        return ''
    notes = [' '.join(''.join(c if c.isprintable() else ' ' for c in value[:1000]).split())[:180]
             for value in warnings[:3] if isinstance(value, str)]
    notes = [value for value in notes if value]
    if not notes:
        return ''
    suffix = f' {len(warnings) - 3} more profile warnings.' if len(warnings) > 3 else ''
    return 'Model profiles: ' + ' '.join(notes) + suffix


def probe(root):
    config = settings(root)
    result = {'installed': (root / 'image-studio' / 'ComfyUI_windows_portable' / 'ComfyUI' / 'main.py').is_file()}
    if not config:
        return dict(result, state='off', message='Image rendering is off.')
    if len(config) == 3:
        with closing(LocalTools(*config)) as client:
            available = list(client.models())
        ready = {item['family'] for item in available}
        missing = [label for key, label in NAMES.items() if key in config[2] and key not in ready]
        if 'localai' in ready:
            present = {item.get('weights') for item in available if item['family'] == 'localai'}
            missing.extend('Local image model ' + model for model in local_model_ids(config[2]) if model not in present)
        if 'diffusers' in ready:
            present = {item.get('weights') for item in available if item['family'] == 'diffusers'}
            missing.extend('Diffusers pipeline ' + model for model in pipeline_ids(config[2]) if model not in present)
        note = 'Check selected tools on this PC. Offline or incompatible: ' + ', '.join(missing) if missing else 'Local tools ready.'
        return dict(result, mode='tools', tools=config[2], state='ready' if ready else 'waiting',
                    message=' · '.join(filter(None, [note, usage(root)])), models=[item['name'] for item in available])
    result.update(mode='managed' if config[1] else 'external')
    client = Comfy(*config)
    try:
        discovered = list(client.models())
        stats = client.stats()  # Include profile warnings collected during model discovery.
        profile_warnings = _profile_warning_summary(stats)
        available = [model for model in discovered if model.get('compatibility') not in ('unsupported', 'unavailable')]
        models = [model['name'] for model in available]
        if models:
            note = ('Models available; workflow compatibility has not been checked for every model.'
                    if any(model.get('compatibility') != 'compatible' for model in available)
                    else 'Renderer workflows supported. Image generation and GPU memory use remain unverified.')
            if len(available) < len(discovered):
                note += f' Update the renderer to use {len(discovered) - len(available)} additional model(s).'
            return dict(result, **stats, models=models, state='ready',
                        message=' · '.join(filter(None, [note, profile_warnings, usage(root)])))
        note = ('Update ComfyUI: installed models need workflow features this renderer does not provide.'
                if discovered else 'Add a compatible checkpoint or install FLUX.2 Klein.')
        return dict(result, **stats, models=[], state='incompatible' if discovered else 'empty',
                    message=' · '.join(filter(None, [note, profile_warnings])))
    except (ImageError, httpx.HTTPError, ValueError, KeyError, TypeError):
        return dict(result, state='waiting', message='Waiting for ComfyUI. Check the NVIDIA driver and Gateway on this PC.'
                    if config[1] else 'Start ComfyUI locally on port 8188.')
    finally:
        client.close()


def configure(root, args, report):
    from v14 import image_market
    from v14.image_catalog import CATALOG

    operation = args.get('operation')
    if operation == 'save-flux-access':
        if set(args) != {'operation', 'confirmed', 'token'} or args['confirmed'] is not True:
            raise ValueError('Confirm the Hugging Face credential on this PC.')
        image_access.save(root, args['token'])
        return dict(message='Read token saved in Windows Credential Manager. Access is checked during download.')
    if operation == 'forget-flux-access':
        if set(args) != {'operation', 'confirmed'} or args['confirmed'] is not True:
            raise ValueError('Confirm removal on this PC.')
        image_access.forget(root)
        return dict(message='Download token removed from this PC.')
    if operation in ('install-flux', 'setup-flux'):
        key = args.get('model')
        if (set(args) != {'operation', 'confirmed', 'model'} or args['confirmed'] is not True
                or not isinstance(key, str) or CATALOG.get(key, {}).get('family') != 'flux3'):
            raise ValueError('Choose and confirm a listed FLUX 3 model on this PC.')
        if operation == 'setup-flux':
            if not image_access.read(root):
                raise ValueError('Open FLUX 3 access and save your Hugging Face read token before setup.')
            folder = root / 'image-studio'
            guard = StateDirectoryLock(folder / 'install')
            try:
                guard.acquire()
            except StateDirectoryAlreadyOwned:
                raise ValueError('Image Studio setup is already running on this PC.') from None
            try:
                # This explicit first-run action must not replace a configured renderer.
                if settings(root) or (folder / 'ComfyUI_windows_portable' / 'ComfyUI' / 'main.py').is_file():
                    raise ValueError('Renderer settings changed. Refresh Image Studio and choose Download.')
                install(folder, report, starter_model=False)
                atomic_json(root / 'data' / 'image-studio.json', {'mode': 'managed'}, retry_windows_sharing=True)
            finally:
                guard.release()
        try:
            rows = image_market.install(root, key, lambda: True, desktop_progress=report)
        except ImageError as error:
            raise ValueError(str(error)) from None
        row = next(row for row in rows if row['id'] == key)
        result = probe(root)
        if row['verified'] and row['state'] == 'installed':
            result['message'] = row['name'] + ' files verified. ' + result['message']
        else:
            result['message'] = row['message'] or 'Check the FLUX 3 installation and retry.'
            result['fluxInstallFailed'] = True
    else:
        result = _configure(root, args, report)
    if result.get('installed') or result.get('state') == 'off':
        result['fluxCatalog'] = [row for row in image_market.catalog(root) if row['family'] == 'flux3']
    return result


def _configure(root, args, report):
    if args == {'operation': 'status'}:
        return probe(root)
    if args.get('operation') == 'tools':
        if set(args) != {'operation', 'confirmed', 'tools'} or args['confirmed'] is not True:
            raise ValueError('Confirm local image tools on this PC.')
        tool_settings(args['tools'])
    elif set(args) != {'operation', 'confirmed'} or args['confirmed'] is not True or args['operation'] not in ('off', 'install', 'external', 'managed', 'install-ming'):
        raise ValueError('Choose and confirm an Image Studio option on this PC.')
    folder = root / 'image-studio'
    guard = StateDirectoryLock(folder / 'install')
    try:
        guard.acquire()
    except StateDirectoryAlreadyOwned:
        raise ValueError('Image Studio setup is already running on this PC.') from None
    try:
        mode = args['operation']
        if mode == 'install-ming':
            from v14.image_catalog import CATALOG
            from v14.image_download import verified_download as download_asset
            base = folder / 'ComfyUI_windows_portable' / 'ComfyUI' / 'models'
            if not (base.parent / 'main.py').is_file():
                raise ValueError('Install the managed renderer first.')
            # StateDirectoryLock owns the parent directory, so the outer setup
            # guard already excludes catalog installs and removals on this PC.
            for item in CATALOG['ming-02-design']['assets']:
                target = base / item.destination
                if not target.resolve().is_relative_to(base.resolve()) or target.parent.is_symlink():
                    raise ValueError('Invalid model storage directory.')
                download_asset(item.url, item.sha256, target, report)
            result = probe(root)
            result['message'] = 'Ming model files installed. Use a recent Ming-compatible ComfyUI before rendering.'
            return result
        if mode == 'install':
            install(folder, report)
            mode = 'managed'
        if mode == 'managed' and not (folder / 'ComfyUI_windows_portable' / 'ComfyUI' / 'main.py').is_file():
            raise ValueError('Install the managed renderer first.')
        selection = {'mode': mode}
        if mode == 'tools':
            selection['tools'] = args['tools']
        atomic_json(root / 'data' / 'image-studio.json', selection, retry_windows_sharing=True)
        return probe(root)
    finally:
        guard.release()


class ImageWorker:
    """The local supervisor owns the process. No phone operation can configure or launch software."""
    def __init__(self, root, job):
        self.root, self.job = root, job
        self.child, self.attempts, self.next_start, self.started = None, 0, 0, None

    def update(self):
        if sys.platform != 'win32':
            return
        selected = settings(self.root)
        if not selected or not selected[1]:
            if self.child is not None and self.child.poll() is None:
                self.child.terminate()
            self.child, self.attempts, self.next_start, self.started = None, 0, 0, None
            return
        now = time.monotonic()
        if self.child is not None and self.child.poll() is None:
            if self.started is not None and now - self.started >= 600:
                self.attempts = 0
            return
        if self.attempts >= 3 or now < self.next_start:
            return
        self.next_start = now + 30
        port, scratch = selected
        runtime = self.root / 'image-studio' / 'ComfyUI_windows_portable'
        with socket.socket() as probe_socket:
            try:
                probe_socket.bind(('127.0.0.1', port))
            except OSError:
                # Another process owns the port. Back off without counting a crash.
                return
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
        self.attempts += 1
        self.child = subprocess.Popen(command, cwd=runtime, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                      stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
        self.started = time.monotonic()
        windows_job.attach(self.job, self.child)
