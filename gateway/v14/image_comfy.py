"""Gateway-owned core ComfyUI workflows and a strictly local transport."""
import base64
from contextlib import contextmanager
import json
import re
import struct
import uuid
import zlib

import httpx

from v14.image_catalog import comfy_models, component, component_index, relative_parts

MIB = 1024 * 1024
MAX_REQUEST = 12 * MIB
JOB_ID = r'[a-zA-Z0-9_-]{8,100}'
FLUX = 'flux-2-klein-4b.safetensors'
ENCODER = 'qwen_3_4b_fp4_flux2.safetensors'
VAE = 'flux2-vae.safetensors'
UPSCALE = 'RealESRGAN_x2plus.pth'
PNG = b'\x89PNG\r\n\x1a\n'


class ImageError(Exception):
    def __init__(self, message, status=400, code='IMAGE_REQUEST_INVALID'):
        self.status, self.code = status, code
        super().__init__(message)


def require(ok, message, status=400, code='IMAGE_REQUEST_INVALID'):
    if not ok:
        raise ImageError(message, status, code)


def image_path(path, method):
    """Exact methods and routes for the engine and the signed Windows proxy."""
    if not path.startswith('/gateway/images/'):
        return False
    tail = path.removeprefix('/gateway/images/')
    if method == 'GET':
        return tail in ('models', 'marketplace') or bool(re.fullmatch('jobs/' + JOB_ID + r'(?:/results/[0-3]|/preview)?', tail))
    return method == 'POST' and (tail in ('jobs', 'cloud', 'marketplace/install', 'marketplace/pause') or bool(re.fullmatch('jobs/' + JOB_ID + '/(?:cancel|forget)', tail)))


def png_pixels(data):
    """Bound dimensions and strip metadata, including EXIF and embedded ComfyUI prompts."""
    error = 'Use a single PNG image up to 4096 pixels per side and 16 megapixels.'
    require(data.startswith(PNG), error)
    result = bytearray(PNG)
    i, dimensions, pixels = 8, None, False
    while i + 12 <= len(data):
        length, kind = struct.unpack_from('>I4s', data, i)
        end = i + 12 + length
        require(end <= len(data) and kind != b'acTL' and
                zlib.crc32(data[i + 4:end - 4]) == struct.unpack_from('>I', data, end - 4)[0], error)
        if kind == b'IHDR':
            require(i == 8 and length == 13, error)
            width, height = dimensions = struct.unpack_from('>II', data, i + 8)
            require(1 <= width <= 4096 and 1 <= height <= 4096 and width * height <= 16000000, error)
        require(dimensions, error)
        if kind in {b'IHDR', b'IDAT', b'PLTE', b'tRNS', b'IEND'}:
            result.extend(data[i:end])
        if kind == b'IDAT':
            pixels = True
        if kind == b'IEND':
            require(length == 0 and pixels and end == len(data), error)
            return bytes(result), dimensions
        i = end
    raise ImageError(error)


def parse_job(raw, model):
    allowed = {'id', 'model', 'prompt', 'negative', 'seed', 'width', 'height', 'steps', 'guidance',
               'strength', 'count', 'references', 'mask', 'private', 'lora', 'controlNet'}
    require(isinstance(raw, dict) and not set(raw) - allowed, 'Unsupported image setting.')
    require(isinstance(raw.get('id'), str) and re.fullmatch(JOB_ID, raw['id']), 'Use a unique image job identifier.')
    require(model and raw.get('model') == model['id'], 'Select an installed image model on the PC.', 409, 'IMAGE_MODEL_UNAVAILABLE')
    family = model['family']
    flux = family == 'flux2'
    split = family in ('zimage', 'qwen', 'qwen-edit', 'flux1', 'ming')
    transform = family in ('rembg', 'withoutbg', 'realesrgan')
    if transform or family in ('localai', 'diffusers'):
        require(not raw.keys() & {'seed', 'negative', 'guidance', 'steps'}, 'This tool does not support generation controls.')
    turbo = family == 'checkpoint' and relative_parts(model.get('weights', ''))[1].casefold() == 'sd_xl_turbo_1.0_fp16.safetensors'
    job = dict(prompt='', negative='', width=1024, height=1024, seed=uuid.uuid4().int % 2147483648,
               count=1, steps=12 if family == 'ming' else 4 if turbo or flux or family == 'zimage' or (family == 'flux1' and 'schnell' in relative_parts(model['weights'])[1].casefold()) else 20, guidance=1.0 if turbo or flux or family in ('zimage', 'ming') else 2.5 if family in ('qwen', 'qwen-edit') else 3.5 if family == 'flux1' else 7.0, strength=0.65,
               references=[], private=False)
    job.update(raw)
    if family == 'ming':
        job['guidance'] = 1.0  # Distilled BasicGuider workflow.
    for key in ('prompt', 'negative'):
        require(isinstance(job[key], str) and len(job[key]) <= 4000 and '\x00' not in job[key], 'Invalid image prompt.')
    require((transform or job['prompt'].strip()) and (not (flux or split) or not job['negative']), 'Check the prompt and model capabilities.')
    require(type(job['private']) is bool, 'Invalid private image setting.')
    for field, low, high in [('width', 256, 2048 if family == 'ming' else 1536), ('height', 256, 2048 if family == 'ming' else 1536), ('steps', 1, 50),
                             ('seed', 0, 2147483647), ('count', 1, 4)]:
        require(type(job[field]) is int and low <= job[field] <= high, 'Unsupported image ' + field + '.')
    require(job['count'] <= model.get('maxCount', 4), 'Too many images for this model.')
    for field, low, high in [('strength', 0.01, 1), ('guidance', 1, 15)]:
        require(type(job[field]) in (float, int) and low <= job[field] <= high, 'Unsupported image ' + field + '.')
    divisor = 16 if flux or (split and family != 'ming') else 8
    require(not (job['width'] % divisor or job['height'] % divisor), f'Use dimensions divisible by {divisor}.')
    refs = job['references']
    require(family != 'flux1' or not refs, 'This FLUX model supports text generation only.')
    require(isinstance(refs, list), 'Invalid reference images.')
    require(family != 'qwen-edit' or len(refs) == 1, 'Choose one reference image to edit.')
    for field, available in (('lora', 'loras'), ('controlNet', 'controlNets')):
        if field in job:
            require(family == 'checkpoint' and isinstance(job[field], str) and job[field] in model.get(available, []),
                    'Choose an installed compatible ' + field + '.')
    if 'controlNet' in job:
        require(len(refs) == 1 and 'mask' not in job, 'Choose one control map without a mask.')
    require(isinstance(refs, list) and len(refs) <= model['maxReferences'], 'Too many reference images.')
    require('mask' not in job or (refs and model['mask']), 'Choose a compatible checkpoint and source for a mask.')
    total, first = 0, None
    for source in refs + ([job['mask']] if 'mask' in job else []):
        require(isinstance(source, str), 'Use PNG image data.')
        try:
            data = base64.b64decode(source, validate=True)
        except ValueError:
            raise ImageError('Invalid base64 image.') from None
        total += len(data)
        require(total <= 8 * MIB, 'References must fit within 8 MiB.', 413)
        _, dimensions = png_pixels(data)
        first = first or dimensions
        if 'mask' in job:
            require(dimensions == first, 'Mask and source dimensions must match.')
    if transform:
        require(first and len(refs) == 1, 'Choose one source photo for this tool.')
        scale = 2 if family == 'realesrgan' else 1
        width, height = first
        require(max(first) * scale <= 4096 and width * height * scale**2 <= 16000000,
                'Use an image up to 2048 pixels per side and 4 megapixels for upscaling.')
        job.update(width=width * scale, height=height * scale)
    if transform or family in ('localai', 'diffusers'):
        job['seed'] = None
    return job


def workflow(model, job, uploads):
    """Only core nodes. A temporary result avoids permanent files in ComfyUI/output."""
    graph = {}

    def add(name, **inputs):
        key = str(len(graph) + 1)
        graph[key] = {'class_type': name, 'inputs': inputs}
        return [key, 0]

    if model['family'] == 'ming':
        # Local Ming 0.2 graph, without the optional large prompt enhancer.
        size = dict(width=job['width'], height=job['height'])
        unet = add('UNETLoader', unet_name=model['weights'], weight_dtype='default')
        unet = add('ModelSamplingFlux', model=unet, base_shift=0.5, max_shift=1.15, **size)
        clip = add('CLIPLoader', clip_name=model['encoder'], type='qwen_image')
        vae = add('VAELoader', vae_name=model['vae'])
        positive = add('CLIPTextEncode', clip=clip, text=job['prompt'])
        latent = add('EmptyLatentImage', batch_size=1, **size)
        samples = add('SamplerCustomAdvanced',
                      noise=add('RandomNoise', noise_seed=job['seed']),
                      guider=add('BasicGuider', model=unet, conditioning=positive),
                      sampler=add('KSamplerSelect', sampler_name='euler'),
                      sigmas=add('BasicScheduler', model=unet, scheduler='simple', steps=job['steps'], denoise=1.0),
                      latent_image=latent)
        return graph, add('PreviewImage', images=add('VAEDecode', samples=samples, vae=vae))[0]

    if model['family'] == 'qwen-edit':
        unet = add('UNETLoader', unet_name=model['weights'], weight_dtype='default')
        unet = add('ModelSamplingAuraFlow', model=unet, shift=3.0)
        clip = add('CLIPLoader', clip_name=model['encoder'], type='qwen_image')
        vae = add('VAELoader', vae_name=model['vae'])
        image = add('LoadImage', image=uploads[0])
        positive = add('TextEncodeQwenImageEdit', clip=clip, vae=vae, image=image, prompt=job['prompt'])
        negative = add('ConditioningZeroOut', conditioning=positive)
        latent = add('EmptySD3LatentImage', width=job['width'], height=job['height'], batch_size=job['count'])
        samples = add('KSampler', model=unet, seed=job['seed'], steps=job['steps'], cfg=job['guidance'],
                      sampler_name='euler', scheduler='normal', positive=positive, negative=negative,
                      latent_image=latent, denoise=1.0)
        return graph, add('PreviewImage', images=add('VAEDecode', samples=samples, vae=vae))[0]

    if model['family'] == 'realesrgan':
        source = add('LoadImage', image=uploads[0])
        model_node = add('UpscaleModelLoader', model_name=UPSCALE)
        result = add('ImageUpscaleWithModel', upscale_model=model_node, image=source)
        # LoadImage's second output is the inverse alpha mask. Comfy resizes it to the output.
        rgba = add('JoinImageWithAlpha', image=result, alpha=[source[0], 1])
        return graph, add('PreviewImage', images=rgba)[0]
    flux = model['family'] == 'flux2'
    size = dict(width=job['width'], height=job['height'])
    if flux:
        unet = add('UNETLoader', unet_name=model['weights'], weight_dtype='default')
        clip = add('CLIPLoader', clip_name=model['encoder'], type='flux2')
        vae = add('VAELoader', vae_name=model.get('vae', VAE))
    elif model['family'] in ('zimage', 'qwen'):
        unet = add('UNETLoader', unet_name=model['weights'], weight_dtype='default')
        clip = add('CLIPLoader', clip_name=model['encoder'], type='lumina2' if model['family'] == 'zimage' else 'qwen_image')
        vae = add('VAELoader', vae_name=model['vae'])
        unet = add('ModelSamplingAuraFlow', model=unet, shift=3.0)
    else:
        unet = add('CheckpointLoaderSimple', ckpt_name=model['weights'])
        clip, vae = [unet[0], 1], [unet[0], 2]
    if 'lora' in job:
        adapted = add('LoraLoader', model=unet, clip=clip, lora_name=job['lora'], strength_model=1.0, strength_clip=1.0)
        unet, clip = adapted, [adapted[0], 1]
    positive = add('CLIPTextEncode', text=job['prompt'], clip=clip)
    if model['family'] == 'flux1':
        positive = add('FluxGuidance', conditioning=positive, guidance=job['guidance'])
    negative = (add('ConditioningZeroOut', conditioning=positive) if flux
                else add('CLIPTextEncode', text=job['negative'], clip=clip))
    latent = original = mask = None
    if 'controlNet' in job:
        control = add('ControlNetLoader', control_net_name=job['controlNet'])
        image = add('LoadImage', image=uploads[0])
        applied = add('ControlNetApplyAdvanced', positive=positive, negative=negative, control_net=control,
                      image=image, strength=0.8, start_percent=0.0, end_percent=1.0)
        positive, negative = applied, [applied[0], 1]
    for path in ([] if 'controlNet' in job else uploads[:len(job['references'])]):
        original = add('ImageScale', image=add('LoadImage', image=path), upscale_method='lanczos', crop='disabled', **size)
        source = add('VAEEncode', pixels=original, vae=vae)
        if flux:
            positive = add('ReferenceLatent', conditioning=positive, latent=source)
            negative = add('ReferenceLatent', conditioning=negative, latent=source)
        else:
            latent = source
            if 'mask' in job:
                resized = add('ImageScale', image=add('LoadImage', image=uploads[-1]), upscale_method='nearest-exact',
                              crop='disabled', **size)
                mask = add('ImageToMask', image=resized, channel='red')
                latent = add('SetLatentNoiseMask', samples=latent, mask=mask)
    if latent is None:
        latent = add('EmptyFlux2LatentImage' if flux else 'EmptySD3LatentImage' if model['family'] in ('zimage', 'qwen', 'flux1') else 'EmptyLatentImage', batch_size=job['count'], **size)
    elif job['count'] > 1:
        latent = add('RepeatLatentBatch', samples=latent, amount=job['count'])
    common = dict(model=unet, cfg=1.0 if model['family'] == 'flux1' else job['guidance'], positive=positive, negative=negative, latent_image=latent)
    if flux:
        samples = add('SamplerCustom', add_noise=True, noise_seed=job['seed'], **common,
                      sampler=add('KSamplerSelect', sampler_name='euler'),
                      sigmas=add('Flux2Scheduler', steps=job['steps'], **size))
    else:
        samples = add('KSampler', seed=job['seed'], steps=job['steps'], sampler_name='euler',
                      scheduler='simple' if model['family'] == 'flux1' else 'normal', denoise=job['strength'] if uploads else 1.0, **common)
    result = add('VAEDecode', samples=samples, vae=vae)
    if mask:
        if job['count'] > 1:
            original = add('RepeatImageBatch', image=original, amount=job['count'])
        result = add('ImageCompositeMasked', destination=original, source=result, x=0, y=0,
                     resize_source=False, mask=mask)
    output = add('PreviewImage', images=result)
    return graph, output[0]


def frame_update(frame, prompt):
    # Reject anonymous broadcasts. Only this prompt's metadata identifies its previews.
    if isinstance(frame, bytes):
        if len(frame) < 10 or len(frame) > 2 * MIB:
            return {}
        event, size = struct.unpack_from('>II', frame)
        if event != 4 or not 0 < size <= 8192:
            return {}
        meta = json.loads(frame[8:8 + size])
        data = frame[8 + size:]
        if meta.get('prompt_id') == prompt and data.startswith((b'\xff\xd8\xff', PNG)):
            return {'preview': data}
    elif isinstance(frame, str):
        event = json.loads(frame)
        info = event.get('data') or {}
        if event.get('type') == 'progress' and info.get('prompt_id') == prompt:
            current, total = info.get('value'), info.get('max')
            if type(current) is int and type(total) is int and 0 <= current <= total and total > 0:
                return {'progress': min(99, int(100 * current / total))}
    return {}


class Comfy:
    def __init__(self, port, managed_root=None):
        self.port, self.managed_root = port, managed_root
        self.client = httpx.Client(base_url=f'http://127.0.0.1:{port}', timeout=8, trust_env=False,
                                   follow_redirects=False, headers={'Accept-Encoding': 'identity'})

    def close(self):
        self.client.close()

    def call(self, path, *, raw=False, **options):
        method = 'POST' if 'json' in options or 'files' in options else 'GET'
        with self.client.stream(method, path, **options) as response:
            require(response.status_code == 200, 'ComfyUI rejected this operation. Check the installed model and ComfyUI version.',
                    502, 'IMAGE_BACKEND_REJECTED')
            body = bytearray()
            for part in response.iter_bytes():
                body.extend(part)
                require(len(body) <= (MAX_REQUEST if raw else 4 * MIB), 'ComfyUI response is too large.', 502)
            return bytes(body) if raw else json.loads(body or b'{}')

    def verify_managed(self, data):
        if self.managed_root:
            argv = data.get('system', {}).get('argv', [])
            require(isinstance(argv, list) and str(self.managed_root / 'input') in argv
                    and '--disable-metadata' in argv and '--offline' in argv,
                    'Start the managed renderer on this PC.', 409)

    def free_if_idle(self):
        # Managed cleanup is best effort. An unrelated or still finishing
        # prompt owns the queue until ComfyUI reports both lists empty.
        if self.managed_root:
            self.stats()
            queue = self.call('/queue')
            if isinstance(queue, dict) and queue.get('queue_running') == [] and queue.get('queue_pending') == []:
                self.call('/free', json={'unload_models': True, 'free_memory': True})

    def stats(self):
        data = self.call('/system_stats')
        self.verify_managed(data)
        device = next(iter(data.get('devices') or []), {})
        total, free = device.get('vram_total'), device.get('vram_free')
        info = {'device': str(device.get('name') or device.get('type') or 'Unknown')[:160]}
        if device.get('type') != 'cpu' and type(total) is int and type(free) is int and 0 <= free <= total and total:
            info.update(freeVramMiB=free // MIB, vramUsedMiB=(total - free) // MIB)
        return info

    def models(self):
        def files(kind):
            names = self.call('/models/' + kind)
            require(isinstance(names, list), 'ComfyUI returned an invalid model list.', 502)
            if kind in ('checkpoints', 'diffusion_models', 'text_encoders', 'vae'):
                # UNETLoader and CheckpointLoaderSimple require the exact catalog string.
                # Check path components with both separators without rewriting that string.
                def valid_file(name):
                    if not isinstance(name, str) or len(name) > 220:
                        return False
                    path = name.replace('\\', '/')
                    return (bool(re.fullmatch(r'[\w .()+/\[\]-]+\.safetensors', path, re.IGNORECASE)) and
                            all(part and part == part.strip() and not part.endswith('.') for part in path.split('/')))
                return list(dict.fromkeys(name for name in names if valid_file(name)))
            return [name for name in names if isinstance(name, str) and
                    re.fullmatch(r'[\w .()+-]{1,168}\.safetensors', name) and '..' not in name]
        def optional_files(kind):
            try:
                return files(kind)[:16]
            except (ImageError, httpx.HTTPError, ValueError, KeyError):
                return []
        loras, controls = optional_files('loras'), optional_files('controlnet')
        all_checkpoints = files('checkpoints')
        checkpoints = [name for name in all_checkpoints if name.replace('\\', '/').split('/')[-1].lower() not in {'flux1-schnell-fp8.safetensors', 'flux1-dev-fp8.safetensors'}]
        models = [dict(id='checkpoint/' + name, name=name[:-12], weights=name, family='checkpoint', maxReferences=1,
                       mask=True, negative=True, loras=loras, controlNets=controls) for name in checkpoints]
        diffusion = files('diffusion_models')
        components = dict(diffusion_models=diffusion)
        if diffusion:
            components.update(text_encoders=files('text_encoders'), vae=files('vae'))
            encoders = component_index(components['text_encoders'])
            vaes = component_index(components['vae'])
            for weights in diffusion:
                folder, name = relative_parts(weights)
                if name.casefold() not in ('flux-2-klein-4b-fp8.safetensors', FLUX):
                    continue
                encoder = component(encoders, folder, ENCODER, 'qwen_3_4b.safetensors')
                vae = component(vaes, folder, VAE)
                if encoder and vae:
                    label = 'FLUX.2 Klein 4B' + (' FP8' if 'fp8' in name.casefold() else '')
                    entry = dict(id='flux2/' + weights, name=label + (' · ' + folder if folder else ''),
                                 weights=weights, encoder=encoder, family='flux2', maxReferences=3, mask=False, negative=False)
                    if vae != VAE:  # Preserve the identity of previously queued root-level jobs.
                        entry['vae'] = vae
                    models.insert(0, entry)
        components['checkpoints'] = all_checkpoints
        models.extend(comfy_models(components))
        result = [dict(model, maxCount=1 if model['family'] == 'ming' else 4,
                       maxSize=2048 if model['family'] == 'ming' else 1536, private=self.managed_root is not None) for model in models]
        try:
            upscalers = self.call('/models/upscale_models')
        except (ImageError, httpx.HTTPError, ValueError):
            upscalers = []  # Older ComfyUI installations can still generate images.
        if isinstance(upscalers, list) and UPSCALE in upscalers:
            result.append(dict(id='realesrgan/' + UPSCALE, name='Real-ESRGAN 2x', family='realesrgan',
                               maxCount=1, maxSize=1536, maxReferences=1, private=self.managed_root is not None,
                               mask=False, negative=False))
        return result

    def upload(self, data, name):
        pixels, _ = png_pixels(base64.b64decode(data, validate=True))
        response = self.call('/upload/image', files={'image': (name, pixels, 'image/png')})
        require(response.get('name') == name and not response.get('subfolder') and response.get('type') == 'input',
                'ComfyUI did not accept the exact reference image.', 502)

    def output(self, item):
        name = item.get('filename')
        require(item.get('type') == 'temp' and not item.get('subfolder') and isinstance(name, str)
                and re.fullmatch(r'[\w-]{1,160}\.png', name), 'ComfyUI returned an invalid output reference.', 502)
        return png_pixels(self.call('/view', raw=True, params={'filename': name, 'type': 'temp'}))[0]

    @contextmanager
    def observe(self, client_id):
        from websockets.sync.client import connect
        from websockets.exceptions import WebSocketException
        socket = None
        try:
            try:
                socket = connect(f'ws://127.0.0.1:{self.port}/ws?clientId={client_id}', proxy=None,
                                 max_size=2 * MIB, open_timeout=2, close_timeout=1)
                socket.send(json.dumps({'type': 'feature_flags', 'data': {'supports_preview_metadata': True}}))
            except (WebSocketException, OSError):
                pass  # History remains authoritative if the local backend lacks previews.

            def read(seconds):
                if socket is None:
                    return None
                try:
                    return socket.recv(timeout=seconds)
                except (WebSocketException, OSError):
                    return None
            yield read
        finally:
            if socket:
                socket.close()

    def cleanup(self, prompt, inputs, outputs):
        if self.managed_root:
            for folder, names in [('input', inputs), ('temp', outputs)]:
                for name in names:
                    if re.fullmatch(r'(?:nexus_[0-9a-f]{32}_[0-3]|ComfyUI_temp_\w+)\.png', name):
                        (self.managed_root / folder / name).unlink(missing_ok=True)
        self.call('/history', json={'delete': [prompt]})
