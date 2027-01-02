"""Resumable, SHA-256 verified downloads for curated image assets."""
import hashlib
import os
import re
import shutil
import time

import httpx

from desktop import image_access
from v14.mesh_catalog import _DINO
from v14.image_catalog import FLUX3_REPO, FLUX3_REVISION
from v14.image_market_state import file_observation, observation_from_stat

_WINDOWS = os.name == 'nt'
_MAX_DOWNLOAD = 64_000_000_000
_DISK_RESERVE = 256 * 1024 * 1024


class DownloadError(ValueError):
    def __init__(self, code, message):
        self.code = code
        super().__init__(message)


def retry_transfer(transfer, report, label, *, stop=None):
    """Retry a resumable file read only. Never repeat a setup command or a GPU submission."""
    for attempt in range(3):
        try:
            return transfer()
        except DownloadError as error:
            if error.code != 'IMAGE_DOWNLOAD_INTERRUPTED' or attempt == 2:
                raise
            message = f'Download interrupted. Reconnecting for {label}…'
            report(message)
            if stop is None:
                time.sleep(2 ** attempt)
            elif stop.wait(2 ** attempt):
                raise InterruptedError() from None
            report(message)  # Recheck permission and pause before opening a new connection.


class DownloadProgress(str):
    """String-compatible progress for the existing desktop and structured phone UI."""
    def __new__(cls, message, *, downloaded=0, total=None, phase='downloading'):
        value = super().__new__(cls, message)
        value.progress = dict(downloadedBytes=downloaded, phase=phase)
        if total is not None:
            value.progress['totalBytes'] = total
        return value


def _verify_handle(stream, expected):
    # Windows path stat can report birth time as ctime while fstat reports change
    # time (CPython #157671). Bind the same file to both clocks independently.
    value = os.fstat(stream.fileno())
    actual = observation_from_stat(value, expected['sha256'])
    _unchanged(actual is not None)
    if _WINDOWS and actual['ctimeNs'] != expected['ctimeNs']:
        _unchanged(getattr(value, 'st_birthtime_ns', None) == expected['ctimeNs'])
        actual['ctimeNs'] = expected['ctimeNs']
    _unchanged(actual == expected)
    return value.st_ctime_ns


def _digest(path, report):
    # Checking before/after hashing also makes pause effective for cached files.
    before = file_observation(path, '')
    _unchanged(before is not None)
    total, done, last = before['size'], 0, time.monotonic()
    def progress():
        report(DownloadProgress(f'Verifying {path.name}', downloaded=total, total=total, phase='verifying'))
    progress()
    checksum = hashlib.sha256()
    with path.open('rb') as stream:
        change_time = _verify_handle(stream, before)
        while block := stream.read(4 * 1024 * 1024):
            checksum.update(block)
            done += len(block)
            if time.monotonic() - last >= 1:
                progress()
                last = time.monotonic()
        progress()
        _unchanged(done == total and _verify_handle(stream, before) == change_time and
                   file_observation(path, '') == before)
    digest = checksum.hexdigest()
    # A same-length overwrite can occur within one Windows timestamp tick.
    # Re-read small files against the computed digest after hashing so a
    # mutation after the final progress callback can never be accepted.
    after = file_observation(path, digest)
    _unchanged(after is not None and all(after[key] == before[key]
                                         for key in ('size', 'mtimeNs', 'ctimeNs', 'device', 'inode')))
    return digest, dict(before, sha256=digest), change_time


def _unchanged(condition):
    if not condition:
        raise DownloadError('IMAGE_DOWNLOAD_CHANGED', 'The model file changed during verification. Retry installation.')


def _storage(target, remaining):
    if shutil.disk_usage(target.parent).free < max(0, remaining) + _DISK_RESERVE:
        raise DownloadError('IMAGE_STORAGE_LOW', 'Not enough free storage for this model. Free space on the PC and resume.')


def _activate(partial, target, report, observation, change_time):
    # This final callback checks permission/cancellation before exposing the file.
    size, digest = observation['size'], observation['sha256']
    report(DownloadProgress(f'Verified {target.name}', downloaded=size, total=size, phase='complete'))
    _unchanged(file_observation(partial, digest) == observation)
    if target.exists() or target.is_symlink():
        raise DownloadError('IMAGE_DOWNLOAD_CHANGED', 'The model destination changed. Check its files on the PC.')
    with partial.open('rb') as stream:
        _unchanged(_verify_handle(stream, observation) == change_time)
    # Close the source before rename: ordinary Windows file handles do not share deletion.
    os.replace(partial, target)
    with target.open('rb') as stream:
        activated = file_observation(target, digest)
        # Rename can update ctime. Size, modification time and file identity must remain bound to the verified bytes.
        _unchanged(activated is not None and all(activated[key] == observation[key] for key in
                   ('sha256', 'size', 'mtimeNs', 'device', 'inode')))
        _verify_handle(stream, activated)
        return activated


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


DINO_HELP = 'On Windows, open 3D Studio and save a read token after Meta approves your DINOv3 access. Then retry.'
_FLUX3_PREFIX = f'https://huggingface.co/{FLUX3_REPO}/resolve/{FLUX3_REVISION}/'
_ACCESS_HELP = ('In Windows Image Studio, open FLUX 3 access. Accept the model terms on Hugging Face '
                'and save a read token for that account. Then retry.')


def verified_download(url, digest, target, report, *, access_root=None):
    if not re.fullmatch('[a-f0-9]{64}', digest):
        raise ValueError('A pinned model checksum is required.')
    target.parent.mkdir(parents=True, exist_ok=True)
    _saved_bytes(target)
    if target.is_file():
        actual, observation, _ = _digest(target, report)
        if actual == digest:
            return observation
        raise DownloadError('IMAGE_DOWNLOAD_CONFLICT',
                            f'{target.name} differs from the verified package. Move this file out of the model folder and retry.')
    partial = target.with_suffix('.partial')
    offset = _saved_bytes(partial)
    if offset > _MAX_DOWNLOAD:
        raise ValueError('Unexpected saved download size.')
    if offset:
        actual, observation, change_time = _digest(partial, report)
        if actual == digest:
            return _activate(partial, target, report, observation, change_time)
    try:
        with httpx.Client(follow_redirects=False, timeout=90, trust_env=False) as client:
            # Only the exact pinned publisher request can receive a credential.
            # A redirect (including a signed CDN URL) is a new, anonymous request.
            dino = url == _DINO.url and digest == _DINO.sha256
            help_text = DINO_HELP if dino else _ACCESS_HELP
            authenticated = access_root is not None and (dino or url.startswith(_FLUX3_PREFIX))
            redirected = False
            for _ in range(8):
                report(DownloadProgress(f'Connecting to download {target.name}', downloaded=offset, phase='checking'))
                if httpx.URL(url).scheme != 'https':
                    raise ValueError('A download did not use HTTPS.')
                headers = {'Accept-Encoding': 'identity'}
                if authenticated and not redirected:
                    token = image_access.read(access_root, dino=True) if dino else image_access.read(access_root)
                    if not token:
                        raise DownloadError('IMAGE_DOWNLOAD_PERMISSION', help_text)
                    headers['Authorization'] = 'Bearer ' + token
                if offset:
                    headers['Range'] = f'bytes={offset}-'
                with client.stream('GET', url, headers=headers) as response:
                    if response.is_redirect:
                        redirected = True
                        url = response.url.join(response.headers['location'])
                        continue
                    if response.status_code == 416 and offset:
                        # An obsolete prefix cannot be resumed. Require a fresh full response.
                        offset = 0
                        continue
                    if response.status_code in (401, 403):
                        raise DownloadError('IMAGE_DOWNLOAD_PERMISSION',
                            help_text if authenticated else 'The publisher requires download permission. Check the model license and access on its website.')
                    if response.status_code in (404, 410):
                        raise DownloadError('IMAGE_DOWNLOAD_MISSING',
                            'The publisher no longer offers this file. Update Gateway and check the model again.')
                    if response.status_code == 429:
                        raise DownloadError('IMAGE_DOWNLOAD_RATE_LIMIT', 'The publisher is limiting downloads. Wait a few minutes and resume.')
                    response.raise_for_status()
                    total = _resume_size(response, offset)
                    # Keep the saved prefix until a full restart can fit. A server
                    # may ignore Range even though the interrupted bytes are valid.
                    remaining = total if response.status_code == 200 else total - offset
                    _storage(target, remaining if remaining is not None else 0)
                    if response.status_code == 200:
                        # Range ignored, or the artifact changed. Never append a full response.
                        partial.unlink(missing_ok=True)
                        offset = 0
                    size, last, start = offset, 0, time.monotonic()
                    with partial.open('ab' if offset else 'xb') as file:
                        if file.tell() != offset:
                            raise ValueError('The partial download changed. Retry setup.')
                        for chunk in response.iter_bytes(chunk_size=1024 * 1024):
                            size += len(chunk)
                            if size > (total or _MAX_DOWNLOAD):
                                raise ValueError('Unexpected download size.')
                            file.write(chunk)
                            now = time.monotonic()
                            if now - last > 1:
                                _storage(target, 0)
                                eta = ''
                                if total and now - start > 1 and size > offset:
                                    remaining = (total - size) * (now - start) / (size - offset)
                                    eta = f' · about {remaining:.0f} s left'
                                report(DownloadProgress(f'Downloading {target.name} · {size / 1e9:.2f} GB{eta}',
                                                        downloaded=size, total=total))
                                last = now
                        file.flush()
                        os.fsync(file.fileno())
                    if total is not None and size != total:
                        raise DownloadError('IMAGE_DOWNLOAD_INTERRUPTED', 'Download incomplete. Resume to continue.')
                    actual, observation, change_time = _digest(partial, report)
                    if actual != digest:
                        partial.unlink(missing_ok=True)
                        raise DownloadError('IMAGE_DOWNLOAD_VERIFICATION_FAILED',
                                            'The model download failed verification. Retry the download.')
                    return _activate(partial, target, report, observation, change_time)
        raise ValueError('Download redirected too many times.')
    except httpx.HTTPError:
        raise DownloadError('IMAGE_DOWNLOAD_INTERRUPTED',
                            'Download interrupted. Check the PC internet connection and resume.') from None
