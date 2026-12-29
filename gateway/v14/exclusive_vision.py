"""Gateway photo turns use one explicitly selected, verified loopback model."""
import base64
import hashlib
import math
from contextlib import contextmanager
from urllib.parse import urlencode

import httpx

from v14.execution_binding import ExecutionBindingError
from v14.image_comfy import ImageError, png_pixels
from v14.retrieval_local import (_json, bound_local_scope, bound_local_session, local_target,
                                 local_llama_weights, local_ollama_digest, local_ollama_weights)

CAPABILITY = 'gptmobile.gateway.exclusive-vision.v4'
MAX_BYTES = 8 * 1024 * 1024
MAX_IMAGES = 10


def invalid():
    raise ExecutionBindingError('GATEWAY_PHOTO_INVALID',
        'Attach up to 10 JPEG or PNG photos in one message, up to 8 MiB total, or choose Read text only.', 422)


def jpeg_dimensions(data):
    """Read only the frame header. Android sends orientation-corrected pixels."""
    if not data.startswith(b'\xff\xd8') or not data.endswith(b'\xff\xd9'):
        invalid()
    offset = 2
    while offset + 4 <= len(data):
        if data[offset] != 255:
            invalid()
        code = data[offset + 1]
        length = int.from_bytes(data[offset + 2:offset + 4], 'big')
        if length < 2 or offset + 2 + length > len(data) or code == 0xda:
            invalid()
        if code in (0xc0, 0xc1, 0xc2):
            if length < 11:
                invalid()
            return (int.from_bytes(data[offset + 7:offset + 9], 'big'),
                    int.from_bytes(data[offset + 5:offset + 7], 'big'))
        offset += 2 + length
    invalid()


def media_fingerprint(messages):
    """Preserve the exact ordered bytes and their role across queueing and compaction."""
    if not isinstance(messages, list) or not messages:
        invalid()
    total, count = 0, 0
    digest = hashlib.sha256()
    for index, message in enumerate(messages):
        if not isinstance(message, dict) or message.get('role') not in ('system', 'developer', 'user', 'assistant'):
            invalid()
        parts = message.get('content')
        if isinstance(parts, str):
            continue
        if not isinstance(parts, list) or not parts:
            invalid()
        for part in parts:
            if not isinstance(part, dict):
                invalid()
            if part.get('type') == 'text' and set(part) == {'type', 'text'} and isinstance(part['text'], str):
                continue
            if (index != len(messages) - 1 or message['role'] != 'user' or set(part) != {'type', 'image_url'}
                    or part['type'] != 'image_url' or count >= MAX_IMAGES):
                invalid()
            item = part['image_url']
            if not isinstance(item, dict) or set(item) - {'url', 'detail'} or item.get('detail') not in (None, 'auto', 'low', 'high'):
                invalid()
            url = item.get('url')
            if not isinstance(url, str) or len(url) > 32 + math.ceil((MAX_BYTES - total) / 3) * 4:
                invalid()
            media, _, encoded = url.partition(',')
            if media not in ('data:image/jpeg;base64', 'data:image/png;base64'):
                invalid()
            try:
                raw = base64.b64decode(encoded, validate=True)
                width, height = png_pixels(raw)[1] if media == 'data:image/png;base64' else jpeg_dimensions(raw)
            except (ValueError, ImageError):
                invalid()
            total += len(raw)
            if total > MAX_BYTES or not 1 <= width <= 4096 or not 1 <= height <= 4096 or width * height > 16_000_000:
                invalid()
            digest.update(hashlib.sha256(raw).digest())
            count += 1
    if not count:
        invalid()
    return {'image_count': count, 'digest': digest.hexdigest()}


def local_route(runtime, model):
    from v14.execution_telemetry import route
    kind, root = route(runtime)
    if not root or kind not in ('LLAMA', 'OLLAMA') or model.lower().endswith((':cloud', '-cloud')):
        raise ExecutionBindingError('GATEWAY_VISION_ROUTE_UNAVAILABLE',
            'Select a vision model running locally on this Gateway. No cloud fallback was attempted.')
    return kind, root


def check_model(kind, root, model):
    """Never infer image support from a model name, catalog label or backend family."""
    try:
        with httpx.Client(follow_redirects=False, trust_env=False, timeout=3) as client:
            if kind == 'LLAMA':
                query = urlencode({'model': model, 'autoload': 'false'})
                props = _json(client, 'GET', root + '/props?' + query)
                models = _json(client, 'GET', root + '/v1/models')['data']
                if local_llama_weights(models, model, props) and props['modalities']['vision'] is True:
                    return
            elif kind == 'OLLAMA':
                rows = _json(client, 'GET', root + '/api/tags')['models']
                if local_ollama_digest(rows, model):
                    show = _json(client, 'POST', root + '/api/show', {'model': model})
                    caps = show.get('capabilities')
                    if local_ollama_weights(show) and isinstance(caps, list) and 'vision' in caps:
                        return
    except (ValueError, KeyError, TypeError, IndexError, AttributeError, RecursionError, httpx.HTTPError):
        pass
    raise ExecutionBindingError('GATEWAY_VISION_UNAVAILABLE',
        'The selected Gateway model did not confirm image support. Load a local vision model or choose Read text only.')


@contextmanager
def photo_session(runtime, contract):
    model = contract['model']
    kind, root = local_route(runtime, model)
    if kind != contract['photo_provider']:
        raise ExecutionBindingError('GATEWAY_VISION_ROUTE_CHANGED', 'The Gateway photo provider changed.')
    check_model(kind, root, model)
    with bound_local_scope({'endpoint': root}, {'required_capability_policy': ['LOCAL_ONLY'], 'requested_model_id': model}):
        yield


def verify_photos(contract, url, payload):
    session = bound_local_session()
    if (not session or local_target(url).geturl() != session.root + '/v1/chat/completions'
            or media_fingerprint(payload.get('messages')) != contract.get('photos')):
        raise ExecutionBindingError('GATEWAY_VISION_ROUTE_CHANGED', 'The original Gateway or attached photos changed.')
    check_model(contract['photo_provider'], session.root, contract['model'])


def estimated_prompt(payload):
    """Bound vision input separately. Base64 transport bytes are not prompt tokens."""
    messages, count = [], 0
    for message in payload.get('messages', []):
        parts = message.get('content')
        if isinstance(parts, list):
            text = [p for p in parts if p.get('type') != 'image_url']
            count += len(parts) - len(text)
            message = dict(message, content=text)
        messages.append(message)
    return dict(payload, messages=messages), count * 2560
