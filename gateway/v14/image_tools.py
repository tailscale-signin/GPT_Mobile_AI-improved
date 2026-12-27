"""Explicit PC-owned loopback integrations for Image Studio. No proxy or URL results."""
import base64
import hashlib
import json
import re
import time

import httpx

from v14.image_comfy import MAX_REQUEST, MIB, ImageError, png_pixels, require


NAMES = {'rembg': 'rembg', 'withoutbg': 'withoutBG', 'automatic1111': 'AUTOMATIC1111',
         'localai': 'Local image API', 'diffusers': 'Diffusers'}
CUTOUTS = {'rembg', 'withoutbg'}


def tool_settings(tools):
    """The desktop operator selects ports. No request, URL or server response can override them."""
    if not isinstance(tools, dict) or not tools or tools.keys() - NAMES.keys() - {'model', 'pipeline'}:
        raise ValueError('Choose a local tool and its port on this PC.')
    ports = [tools[name] for name in NAMES if name in tools]
    if any(type(p) is not int or not 1024 <= p <= 65535 for p in ports) or len(ports) != len(set(ports)):
        raise ValueError('Use a different local port from 1024 to 65535 for each tool.')
    model = tools.get('model')
    if ('model' in tools) != ('localai' in tools) or 'localai' in tools and (
            not isinstance(model, str) or not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}', model)
            or '..' in model or model.lower().endswith('-cloud')):
        raise ValueError('Enter one local image model ID without a path or address.')
    pipeline = tools.get('pipeline')
    if ('pipeline' in tools) != ('diffusers' in tools) or 'diffusers' in tools and (
            not isinstance(pipeline, str) or len(pipeline) > 128 or '..' in pipeline or
            not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]*(?:/[A-Za-z0-9][A-Za-z0-9_.-]*)?', pipeline)):
        raise ValueError('Enter the exact local Diffusers pipeline ID, such as owner/model.')
    revision = hashlib.sha256(json.dumps(tools, sort_keys=True).encode()).hexdigest()
    return 'tools-' + revision, None, tools.copy()


class LocalTools:
    def __init__(self, revision, managed_root, tools):
        self.port, self.managed_root, self.tools = tool_settings(tools)
        require(revision == self.port and managed_root is None, 'Check local tool settings.', 409)
        self.client = httpx.Client(trust_env=False, follow_redirects=False, timeout=2,
                                   headers={'Accept-Encoding': 'identity'})

    def close(self):
        self.client.close()

    def stats(self):
        return {'device': 'PC local tools'}

    def _call(self, family, path, *, binary=False, **options):
        url = f"http://127.0.0.1:{self.tools[family]}{path}"
        method = 'POST' if options else 'GET'
        timeout = 180 if options else 2
        generation = family == 'diffusers' and path.startswith('/v1/generations')
        cap = MAX_REQUEST if binary else 17 * MIB if options or generation else 2 * MIB
        deadline = time.monotonic() + timeout
        self.client.cookies.clear()  # Never transfer a cookie between local services.
        with self.client.stream(method, url, timeout=httpx.Timeout(timeout, connect=2), **options) as reply:
            accepted = (200, 201, 202) if generation and method == 'POST' else (200,)
            require(reply.status_code in accepted and reply.headers.get('content-encoding', 'identity') == 'identity',
                    'The local image tool rejected the request. Check its settings on this PC.', 502)
            body = bytearray()
            for part in reply.iter_bytes():
                require(len(body) + len(part) <= cap and time.monotonic() < deadline,
                        'The local image reply exceeded its time or size limit.', 502)
                body.extend(part)
            if binary:
                return bytes(body)
            obj = json.loads(body)
            require(isinstance(obj, dict), 'The local image tool returned an invalid response.', 502)
            return obj

    def _model(self, family):
        name = NAMES[family]
        binding = ''
        if family == 'rembg':
            require('post' in self._call(family, '/openapi.json')['paths']['/api/remove'], 'Start rembg server.')
        elif family == 'withoutbg':
            health = self._call(family, '/health')
            require(health.get('status') == 'ok' and str(health.get('model', '')).startswith('withoutbg-'),
                    'Start the withoutBG service.')
            self._call(family, '/ready', binary=True)
        elif family == 'localai':
            binding = self.tools['model']
            rows = self._call(family, '/v1/models')['data']
            require(isinstance(rows, list) and sum(1 for row in rows if row.get('id') == binding) == 1,
                    'The selected local image model is unavailable.')
            name = 'stable-diffusion.cpp' if binding == 'sd-cpp-local' else name + ' · ' + binding
        elif family == 'diffusers':
            binding = self.tools['pipeline']
            doc = self._call(family, '/v1/models/' + binding)
            manifest = doc['manifest']
            task = manifest['tasks']['text_to_image']
            require(doc['spec'] == 'gms/0.1' and manifest['id'] == binding and
                    task['inputs']['prompt']['type'] == 'text' and task['outputs']['image']['type'] == 'image' and
                    all(task['parameters'][side]['type'] == 'integer' for side in ('width', 'height')),
                    'Select a local Diffusers GMS image pipeline with size controls.')
            name += ' · ' + binding
        else:
            props = self._call(family, '/sdapi/v1/options')
            binding = props['sd_model_checkpoint']
            require(isinstance(binding, str) and 0 < len(binding) <= 512 and props.get('samples_format') == 'png',
                    'Load a checkpoint and choose PNG output in AUTOMATIC1111.')
            # Keep paths out of the phone catalog and receipts.
            name += ' · ' + re.split(r'[/\\]', binding)[-1][:110]
        key = hashlib.sha256((self.port + family + binding).encode()).hexdigest()[:32]
        return dict(id=family + '/' + key, name=name, family=family, maxCount=1, maxSize=1536, private=False,
                    maxReferences=int(family in CUTOUTS), mask=False, negative=family == 'automatic1111')

    def models(self, selected=None):
        for family in NAMES:
            if family not in self.tools or selected is not None and selected != family:
                continue
            try:
                yield self._model(family)
            except (httpx.HTTPError, ImageError, ValueError, TypeError, KeyError, AttributeError, RecursionError):
                continue  # A stopped tool must not hide another ready, explicitly enabled tool.

    def _diffusers(self, request):
        pipeline = self.tools['pipeline']
        deadline = time.monotonic() + 180
        job = self._call('diffusers', '/v1/generations', headers={'Prefer': 'wait=120'}, json={
            'model': pipeline, 'task': 'text_to_image', 'inputs': {'prompt': request['prompt']},
            'output_format': 'image/png', 'response_format': 'b64_json',
            'parameters': {'width': request['width'], 'height': request['height']}})
        uid = job['id']
        require(isinstance(uid, str) and re.fullmatch(r'gen_[a-zA-Z0-9_-]{1,100}', uid),
                'Diffusers returned an invalid generation identifier.', 502)
        while True:
            require(job['id'] == uid and job['model'] == pipeline,
                    'The Diffusers generation changed. Check the PC.', 502)
            if job['status'] == 'complete':
                outputs = job['outputs']['image']
                require(isinstance(outputs, list) and len(outputs) == 1 and outputs[0]['media_type'] == 'image/png',
                        'Diffusers must return one PNG.', 502)
                # Unlike OpenAI's wire format, GMS names the inline output field "base64".
                return [outputs[0]['base64']]
            require(job['status'] in ('queued', 'generating') and time.monotonic() < deadline,
                    'Diffusers stopped or timed out. Check the local pipeline.', 502)
            time.sleep(1)
            job = self._call('diffusers', '/v1/generations/' + uid)

    def render(self, model, request):
        family = model['family']
        try:
            if family in CUTOUTS:
                data, _ = png_pixels(base64.b64decode(request['references'][0], validate=True))
                if family == 'rembg':
                    png = self._call(family, '/api/remove', binary=True, files={'file': ('input.png', data, 'image/png')})
                else:
                    png = self._call(family, '/v1/remove-background', binary=True, content=data,
                                     headers={'Content-Type': 'image/png'})
            else:
                # sd-server parses embedded JSON overrides even on its compatibility routes.
                require('sd_cpp_extra_args' not in request['prompt'].casefold(), 'Remove embedded server arguments.')
                if family == 'diffusers':
                    images = self._diffusers(request)
                elif family == 'localai':
                    body = {'prompt': request['prompt'], 'n': 1, 'size': f"{request['width']}x{request['height']}"}
                    if self.tools['model'] == 'sd-cpp-local':
                        body['output_format'] = 'png'
                    else:
                        body.update(model=self.tools['model'], response_format='b64_json')
                    reply = self._call(family, '/v1/images/generations', json=body)
                    images = [row['b64_json'] for row in reply['data']]
                else:
                    reply = self._call(family, '/sdapi/v1/txt2img', json={
                        'prompt': request['prompt'], 'negative_prompt': request['negative'],
                        'width': request['width'], 'height': request['height'], 'seed': request['seed'],
                        'steps': request['steps'], 'cfg_scale': request['guidance'], 'n_iter': 1, 'batch_size': 1,
                        'send_images': True, 'save_images': False, 'do_not_save_samples': True, 'do_not_save_grid': True})
                    images = reply['images']
                require(isinstance(images, list) and len(images) == 1 and isinstance(images[0], str),
                        'The local generator must return one PNG image.', 502)
                png = base64.b64decode(images[0].removeprefix('data:image/png;base64,'), validate=True)
                require(len(png) <= MAX_REQUEST, 'Image exceeds the download limit.', 502)
            pixels, dimensions = png_pixels(png)
            require(dimensions == (request['width'], request['height']), 'The local image size did not match.', 502)
            if family in CUTOUTS:
                require(pixels[25] in (4, 6), 'The cutout service returned an image without alpha.', 502)
            return pixels
        except (httpx.HTTPError, KeyError, ValueError, TypeError, AttributeError, RecursionError):
            raise ImageError('No valid local PNG was received. Check the selected image tool on this PC.', 502) from None
