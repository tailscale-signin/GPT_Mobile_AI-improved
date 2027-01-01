"""Explicit PC-owned loopback integrations for Image Studio. No proxy or URL results."""
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import hashlib
import json
import re
import time

import httpx

from v14.image_comfy import MAX_REQUEST, MIB, ImageError, png_pixels, require


NAMES = {'rembg': 'rembg', 'withoutbg': 'withoutBG', 'automatic1111': 'AUTOMATIC1111',
         'localai': 'Local image API', 'diffusers': 'Diffusers'}
CUTOUTS = {'rembg', 'withoutbg'}
MAX_LOCAL_MODELS = 16
# One metadata task per selected pipeline and per other explicitly enabled tool.
# A complete valid configuration must not queue a second discovery wave.
MAX_DISCOVERY_WORKERS = MAX_LOCAL_MODELS + len(NAMES) - 1


def local_model_ids(tools):
    """Only the PC's explicit selection can authorize an image-capable model."""
    selected = tools.get('models') if 'models' in tools else [tools.get('model')]
    if (not isinstance(selected, list) or not 1 <= len(selected) <= MAX_LOCAL_MODELS
            or any(not isinstance(value, str) or not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}', value)
                   or '..' in value or value.lower().endswith('-cloud') for value in selected)
            or len(set(selected)) != len(selected)):
        raise ValueError('Enter up to 16 distinct local image model IDs without paths or addresses.')
    return tuple(selected)


def pipeline_ids(tools):
    """Explicit GMS pipeline IDs may contain one owner/model separator, never a URL."""
    selected = tools.get('pipelines') if 'pipelines' in tools else [tools.get('pipeline')]
    if (not isinstance(selected, list) or not 1 <= len(selected) <= MAX_LOCAL_MODELS
            or any(not isinstance(value, str) or len(value) > 128 or '..' in value
                   or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]*(?:/[A-Za-z0-9][A-Za-z0-9_.-]*)?', value)
                   for value in selected) or len(set(selected)) != len(selected)):
        raise ValueError('Enter up to 16 distinct local Diffusers pipeline IDs, such as owner/model.')
    return tuple(selected)


def tool_settings(tools):
    """The desktop operator selects ports. No request, URL or server response can override them."""
    if not isinstance(tools, dict) or not tools or tools.keys() - NAMES.keys() - {'model', 'models', 'pipeline', 'pipelines'}:
        raise ValueError('Choose a local tool and its port on this PC.')
    ports = [tools[name] for name in NAMES if name in tools]
    if any(type(p) is not int or not 1024 <= p <= 65535 for p in ports) or len(ports) != len(set(ports)):
        raise ValueError('Use a different local port from 1024 to 65535 for each tool.')
    selected = tools.keys() & {'model', 'models'}
    if ('localai' in tools and len(selected) != 1) or ('localai' not in tools and selected):
        raise ValueError('Choose one local image model ID or an explicit list of local image models.')
    if 'localai' in tools:
        local_model_ids(tools)
    pipelines = tools.keys() & {'pipeline', 'pipelines'}
    if ('diffusers' in tools and len(pipelines) != 1) or ('diffusers' not in tools and pipelines):
        raise ValueError('Choose one local Diffusers pipeline ID or an explicit list of local pipelines.')
    if 'diffusers' in tools:
        pipeline_ids(tools)
    revision = hashlib.sha256(json.dumps(tools, sort_keys=True).encode()).hexdigest()
    # A caller must not be able to mutate a shared list after the revision is bound.
    return 'tools-' + revision, None, json.loads(json.dumps(tools))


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

    def _call(self, family, path, *, binary=False, response_type=dict, **options):
        url = f"http://127.0.0.1:{self.tools[family]}{path}"
        method = 'POST' if options else 'GET'
        timeout = 180 if options else 2
        generation = family == 'diffusers' and path.startswith('/v1/generations')
        cap = MAX_REQUEST if binary else 17 * MIB if options or generation else 2 * MIB
        deadline = time.monotonic() + timeout
        request = self.client.build_request(method, url, timeout=httpx.Timeout(timeout, connect=2), **options)
        # Discovery can share the thread-safe HTTP client. Remove any merged
        # cookie from this exact request instead of racing on the shared jar.
        request.headers.pop('cookie', None)
        with closing(self.client.send(request, stream=True, follow_redirects=False)) as reply:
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
            require(isinstance(obj, response_type), 'The local image tool returned an invalid response.', 502)
            return obj

    def _model(self, family, binding=None, *, discovered=False):
        name = NAMES[family]
        binding = binding or ''
        if family == 'rembg':
            require('post' in self._call(family, '/openapi.json')['paths']['/api/remove'], 'Start rembg server.')
        elif family == 'withoutbg':
            health = self._call(family, '/health')
            require(health.get('status') == 'ok' and str(health.get('model', '')).startswith('withoutbg-'),
                    'Start the withoutBG service.')
            self._call(family, '/ready', binary=True)
        elif family == 'localai':
            require(binding in local_model_ids(self.tools), 'Choose a configured local image model.')
            if not discovered:
                rows = self._call(family, '/v1/models')['data']
                require(isinstance(rows, list) and sum(1 for row in rows if isinstance(row, dict) and row.get('id') == binding) == 1,
                        'The selected local image model is unavailable.')
            name = 'stable-diffusion.cpp' if binding == 'sd-cpp-local' else name + ' · ' + binding
        elif family == 'diffusers':
            require(binding in pipeline_ids(self.tools), 'Choose a configured local Diffusers pipeline.')
            doc = self._call(family, '/v1/models/' + binding)
            manifest = doc['manifest']
            task = manifest['tasks']['text_to_image']
            require(doc['spec'] == 'gms/0.1' and manifest['id'] == binding and
                    task['inputs']['prompt']['type'] == 'text' and task['outputs']['image']['type'] == 'image' and
                    all(task['parameters'][side]['type'] == 'integer' for side in ('width', 'height')),
                    'Select a local Diffusers GMS image pipeline with size controls.')
            name += ' · ' + binding
        else:
            if not discovered:
                props = self._call(family, '/sdapi/v1/options')
                binding = props['sd_model_checkpoint']
                require(self._checkpoint_id(binding) and props.get('samples_format') == 'png',
                        'Load a checkpoint and choose PNG output in AUTOMATIC1111.')
            # Keep paths out of the phone catalog and receipts.
            name += ' · ' + re.split(r'[/\\]', binding)[-1][:110]
        key = hashlib.sha256((self.port + family + binding).encode()).hexdigest()[:32]
        result = dict(id=family + '/' + key, name=name, family=family, maxCount=1, maxSize=1536, private=False,
                      maxReferences=int(family in CUTOUTS), mask=False, negative=family == 'automatic1111')
        if family in ('localai', 'automatic1111', 'diffusers'):
            # Internal dispatch binding; ImageJobs excludes weights from public discovery.
            result['weights'] = binding
        return result

    @staticmethod
    def _checkpoint_id(value):
        return isinstance(value, str) and 0 < len(value) <= 512 and not any(ord(c) < 32 for c in value)

    def _models(self, family):
        if family == 'localai':
            rows = self._call(family, '/v1/models')['data']
            require(isinstance(rows, list) and len(rows) <= 4096, 'The local model catalog is unavailable.')
            names = [row.get('id') for row in rows if isinstance(row, dict)]
            for binding in local_model_ids(self.tools):
                if names.count(binding) == 1:
                    yield self._model(family, binding, discovered=True)
        elif family == 'diffusers':
            for binding in pipeline_ids(self.tools):
                try:
                    yield self._model(family, binding)
                except (httpx.HTTPError, ImageError, ValueError, TypeError, KeyError, AttributeError, RecursionError):
                    continue  # One unavailable pipeline must not hide other explicitly selected ones.
        elif family == 'automatic1111':
            props = self._call(family, '/sdapi/v1/options')
            require(props.get('samples_format') == 'png', 'Choose PNG output in AUTOMATIC1111.')
            try:
                rows = self._call(family, '/sdapi/v1/sd-models', response_type=list)
            except (httpx.HTTPError, ImageError):
                # Older compatible APIs may expose only the selected checkpoint.
                binding = props.get('sd_model_checkpoint')
                require(self._checkpoint_id(binding), 'Load a checkpoint in AUTOMATIC1111.')
                rows = [{'title': binding}]
            require(len(rows) <= 4096, 'The checkpoint catalog is too large.')
            names = [row.get('title') for row in rows if isinstance(row, dict) and self._checkpoint_id(row.get('title'))]
            for binding in dict.fromkeys(names):
                if names.count(binding) == 1:
                    yield self._model(family, binding, discovered=True)
        else:
            yield self._model(family)

    def models(self, selected=None):
        plans = []
        for family in NAMES:
            if family not in self.tools or selected is not None and selected != family:
                continue
            if family == 'diffusers':
                plans.extend((family, binding) for binding in pipeline_ids(self.tools))
            else:
                plans.append((family, None))

        def discover(plan):
            family, binding = plan
            try:
                return [self._model(family, binding)] if binding is not None else list(self._models(family))
            except (httpx.HTTPError, ImageError, ValueError, TypeError, KeyError, AttributeError, RecursionError):
                return []  # A stopped tool must not hide another explicitly selected model.

        if len(plans) <= 1:
            batches = [discover(plan) for plan in plans]
        else:
            # Sequential manifests can exceed the phone's catalog timeout even
            # when every selected pipeline responds within its own timeout.
            # Only metadata reads run here, never generation or model loading.
            with ThreadPoolExecutor(max_workers=min(MAX_DISCOVERY_WORKERS, len(plans)),
                                    thread_name_prefix='image-model-discovery') as pool:
                batches = list(pool.map(discover, plans))
        for batch in batches:
            yield from batch  # Keep the PC's configured order, not response timing.

    def _diffusers(self, pipeline, request):
        require(pipeline in pipeline_ids(self.tools), 'The selected Diffusers pipeline changed.', 409)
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
                    images = self._diffusers(model.get('weights'), request)
                elif family == 'localai':
                    binding = model.get('weights')
                    require(binding in local_model_ids(self.tools), 'The selected local image model changed.', 409)
                    body = {'prompt': request['prompt'], 'n': 1, 'size': f"{request['width']}x{request['height']}"}
                    if binding == 'sd-cpp-local':
                        body['output_format'] = 'png'
                    else:
                        body.update(model=binding, response_format='b64_json')
                    reply = self._call(family, '/v1/images/generations', json=body)
                    images = [row['b64_json'] for row in reply['data']]
                else:
                    binding = model.get('weights')
                    require(self._checkpoint_id(binding), 'The selected checkpoint changed. Select it again.', 409)
                    reply = self._call(family, '/sdapi/v1/txt2img', json={
                        'prompt': request['prompt'], 'negative_prompt': request['negative'],
                        'width': request['width'], 'height': request['height'], 'seed': request['seed'],
                        'steps': request['steps'], 'cfg_scale': request['guidance'], 'n_iter': 1, 'batch_size': 1,
                        'override_settings': {'sd_model_checkpoint': binding}, 'override_settings_restore_afterwards': True,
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
