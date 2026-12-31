"""Resumable, SHA-256 verified downloads for curated image assets."""
import hashlib
import os
import re
import time

import httpx

_MAX_DOWNLOAD = 64_000_000_000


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


