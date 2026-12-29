"""Opt-in server-key profiles. Never route a local renderer request to a cloud service."""
import base64
from contextlib import closing
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import time

import httpx

from v14.execution_binding import ExecutionBindingError
from v14.image_comfy import ImageError, JOB_ID, MIB, PNG, png_pixels, require


# A key alone does not grant permission. Expose only provider names to the paired owner.
PROVIDERS = ('toshiv', 'removalai')
FAILED = 'No valid image was received. Check the provider account before trying again.'


def _key(provider):
    prefix = 'GATEWAY_' + provider.upper()
    key = os.getenv(prefix + '_API_KEY', '')
    if os.getenv(prefix + '_ENABLED') == '1' and re.fullmatch(r'[!-~]{8,1024}', key):
        return key


def profiles():
    return [name for name in PROVIDERS if _key(name)]


def _reserve(path, owner, uid, provider):
    """A failed or interrupted call consumes its local allowance. Never replay an ambiguous charge."""
    path = Path(path).with_name('gateway-image-cloud.sqlite')
    path.parent.mkdir(exist_ok=True, parents=True)
    require(not path.is_symlink(), 'Check the Gateway storage location.', 503)
    fingerprint = hashlib.sha256(json.dumps([owner, uid]).encode()).hexdigest()
    now = datetime.now(timezone.utc)
    period, cap = ('all', 50) if provider == 'toshiv' else (now.strftime('%Y-%m'), 10)
    with closing(sqlite3.connect(path)) as db, db:
        db.execute('BEGIN IMMEDIATE')
        db.execute('CREATE TABLE IF NOT EXISTS uses (id TEXT PRIMARY KEY, provider TEXT, period TEXT, started INTEGER)')
        require(not db.execute('SELECT 1 FROM uses WHERE id=?', (fingerprint,)).fetchone(),
                'This image request was already attempted. Check the provider account.', 409, 'CLOUD_IMAGE_DUPLICATE')
        count, last = db.execute('SELECT COUNT(*), MAX(started) FROM uses WHERE provider=? AND period=?',
                                 (provider, period)).fetchone()
        require(count < cap, 'The local allowance for this provider is exhausted.', 429, 'CLOUD_IMAGE_LIMIT')
        require(not last or now.timestamp() - last >= 7, 'Wait before requesting another image.', 429)
        db.execute('INSERT INTO uses VALUES (?,?,?,?)', (fingerprint, provider, period, int(now.timestamp())))


def _transfer(method, url, cap, **options):
    # Fresh transport per hop. No auth headers, cookies, redirects or environment proxies carried to storage.
    deadline = time.monotonic() + 65
    with httpx.Client(trust_env=False, follow_redirects=False, timeout=httpx.Timeout(60, connect=5),
                      headers={'Accept-Encoding': 'identity'}) as client:
        with client.stream(method, url, **options) as response:
            require(response.status_code == 200 and response.headers.get('content-encoding', 'identity') == 'identity',
                    FAILED, 502)
            data = bytearray()
            for chunk in response.iter_bytes():
                require(len(data) + len(chunk) <= cap and time.monotonic() <= deadline, FAILED, 502)
                data.extend(chunk)
            return bytes(data)


def _toshiv(key, options):
    result = json.loads(_transfer('POST', 'https://toshiv.com/v1/images/generate', 64 * 1024,
                                 headers={'Authorization': 'Bearer ' + key}, json={'model': 'toshiv-v1', **options}))
    size = options['width'], options['height']
    require(result['status'] == 'succeeded' and result['model'] == 'toshiv-v1' and
            (result['width'], result['height']) == size and result['credits_used'] == 1, FAILED, 502)
    # The provider returns a signed Supabase object, never a user-selected destination.
    url = result['url']
    require(isinstance(url, str) and len(url) <= 4096 and '..' not in url and re.fullmatch(
        r'https://[a-z0-9]{20}\.supabase\.co/storage/v1/object/sign/generations/'
        r'[a-zA-Z0-9_./-]+\?token=[a-zA-Z0-9_.-]+', url), FAILED, 502)
    result = _transfer('GET', url, 8 * MIB)
    if result.startswith(PNG):
        result, dimensions = png_pixels(result)
        mime = 'image/png'
    else:
        from v14.exclusive_vision import jpeg_dimensions
        dimensions = jpeg_dimensions(result)
        mime = 'image/jpeg'
    require(dimensions == size, FAILED, 502)
    return result, mime


def _preview(data):
    if not data.startswith(PNG):
        # The v3 API returns inline data when get_base64 is selected. Never accept links.
        doc = json.loads(data)
        require(isinstance(doc, dict), FAILED, 502)
        candidates = [value.removeprefix('data:image/png;base64,') for value in doc.values()
                      if isinstance(value, str) and value.startswith(('iVBORw0KGgo', 'data:image/png;base64,'))]
        require(len(candidates) == 1, FAILED, 502)
        data = base64.b64decode(candidates[0], validate=True)
    pixels, (width, height) = png_pixels(data)
    require(pixels[25] in (4, 6) and width * height <= 512 * 512, FAILED, 502)
    return pixels, 'image/png'


def _unique(pairs):
    require(len(dict(pairs)) == len(pairs), 'Duplicate cloud image request field.')
    return dict(pairs)


def render(runtime, owner, raw, authorized):
    try:
        body = json.loads(raw, object_pairs_hook=_unique)
    except (TypeError, ValueError, RecursionError):
        raise ImageError('Supply a valid image request.') from None
    require(isinstance(body, dict) and body.get('consent') is True and body.get('private') is False,
            'Review this cloud request outside private mode.', 403)
    provider, uid = body.get('provider'), body.get('id')
    require(provider in PROVIDERS and isinstance(uid, str) and re.fullmatch(JOB_ID, uid), 'Invalid provider or image ID.')
    key = _key(provider)
    require(key, 'The selected cloud profile is disabled on the PC.', 409, 'CLOUD_IMAGE_DISABLED')
    options = {name: value for name, value in body.items() if name not in ('id', 'consent', 'private', 'provider')}
    if provider == 'toshiv':
        prompt = options.get('prompt')
        require(set(options) <= {'prompt', 'width', 'height', 'seed'} and isinstance(prompt, str)
                and prompt.strip() and len(prompt) <= 2000 and '\x00' not in prompt,
                'Use a text prompt up to 2,000 characters.')
        require(all(type(n) is int and 256 <= n <= 1024 and n % 16 == 0
                    for n in (options.get('width'), options.get('height'))), 'Use sides 256–1024 in multiples of 16.')
        seed = options.get('seed', 0)
        require(type(seed) is int and 0 <= seed <= 2147483647, 'Invalid seed.')
    else:
        require(set(options) == {'image'} and isinstance(options['image'], str), 'Supply one PNG.')
        try:
            data = base64.b64decode(options['image'], validate=True)
        except ValueError:
            raise ImageError('Supply base64 PNG data.') from None
        require(len(data) <= 8 * MIB, 'Use a PNG up to 8 MiB.', 413)
        pixels, _ = png_pixels(data)
    require(authorized(owner), 'Owner permission is required.', 403)
    _reserve(runtime.GATEWAY_JOB_DB_PATH, owner, uid, provider)
    try:
        if provider == 'toshiv':
            result = _toshiv(key, options)
        else:
            result = _preview(_transfer('POST', 'https://api.removal.ai/3.0/remove', 4 * MIB,
                              headers={'Rm-Token': key}, data={'get_base64': '1'},
                              files={'image_file': ('source.png', pixels, 'image/png')}))
    except (httpx.HTTPError, ValueError, TypeError, KeyError, ImageError, ExecutionBindingError, RecursionError):
        raise ImageError(FAILED, 502, 'CLOUD_IMAGE_UNAVAILABLE') from None
    require(authorized(owner), 'Owner permission is required.', 403)
    return result
