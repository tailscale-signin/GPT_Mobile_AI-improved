"""Gateway-owned core ComfyUI workflows and a strictly local transport."""
import base64
from contextlib import contextmanager, suppress
import json
import os
from pathlib import Path
import re
import struct
import uuid
import zlib

import httpx

from v14.image_catalog import discover_models
from v14.image_model_capabilities import annotate_model, workflow_issues
from v14.image_model_profiles import basename, generation_defaults, maximum_steps, model_files, read_profiles, relative_model_path, workflow_variant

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


class UploadMemoryChanged(Exception):
    """Observed before any input upload or prompt dispatch for this attempt."""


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
    return method == 'POST' and (tail in ('jobs', 'cloud', 'marketplace/install', 'marketplace/pause', 'marketplace/remove') or bool(re.fullmatch('jobs/' + JOB_ID + '/(?:cancel|forget)', tail)))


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
               'strength', 'count', 'references', 'mask', 'private', 'lora', 'controlNet', 'unloadIdle'}
    require(isinstance(raw, dict) and not set(raw) - allowed, 'Unsupported image setting.')
    require(type(raw.get('unloadIdle', False)) is bool, 'Invalid idle model switch.')
    require(isinstance(raw.get('id'), str) and re.fullmatch(JOB_ID, raw['id']), 'Use a unique image job identifier.')
    require(model and raw.get('model') == model['id'], 'Select an installed image model on the PC.', 409, 'IMAGE_MODEL_UNAVAILABLE')
    require(model.get('compatibility') != 'unsupported',
            'Update the local image renderer before using this model.', 409, 'IMAGE_WORKFLOW_UNSUPPORTED')
    family = model['family']
    flux = family in ('flux2', 'flux3')
    split = family in ('zimage', 'qwen', 'qwen-edit', 'flux1', 'ming')
    transform = family in ('rembg', 'withoutbg', 'realesrgan')
    if transform or family in ('localai', 'diffusers'):
        require(not raw.keys() & {'seed', 'negative', 'guidance', 'steps'}, 'This tool does not support generation controls.')
    max_size = min(model.get('maxSize', 2048 if family == 'ming' else 1536), 2048 if family == 'ming' else 1536)
    job = dict(prompt='', negative='', seed=uuid.uuid4().int % 2147483648, count=1,
               **generation_defaults(model), strength=0.65, references=[], private=False)
    job.update(raw)
    if family == 'flux3' and model['variant'] == 'distilled':
        require(job['guidance'] == 1.0, 'FLUX 3 Image Klein distilled uses a fixed guidance of 1.')
    if family == 'ming':
        job['guidance'] = 1.0  # Distilled BasicGuider workflow.
    for key in ('prompt', 'negative'):
        require(isinstance(job[key], str) and len(job[key]) <= 4000 and '\x00' not in job[key], 'Invalid image prompt.')
    require((transform or job['prompt'].strip()) and (not (flux or split) or not job['negative']), 'Check the prompt and model capabilities.')
    require(type(job['private']) is bool, 'Invalid private image setting.')
    for field, low, high in [('width', 256, max_size), ('height', 256, max_size), ('steps', 1, maximum_steps(model)),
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
        unet = add('CFGNorm', model=unet, strength=1.0)
        clip = add('CLIPLoader', clip_name=model['encoder'], type='qwen_image')
        vae = add('VAELoader', vae_name=model['vae'])
        image = add('ImageScale', image=add('LoadImage', image=uploads[0]), upscale_method='lanczos',
                    crop='disabled', width=job['width'], height=job['height'])
        plus = workflow_variant(model) == '2509'
        encoder = 'TextEncodeQwenImageEditPlus' if plus else 'TextEncodeQwenImageEdit'
        reference = {'image1' if plus else 'image': image}
        # The unconditional branch must still encode the source image. Zeroing
        # the positive text embedding discards the edit model's visual condition.
        positive = add(encoder, clip=clip, vae=vae, prompt=job['prompt'], **reference)
        negative = add(encoder, clip=clip, vae=vae, prompt='', **reference)
        latent = add('VAEEncode', pixels=image, vae=vae)
        samples = add('KSampler', model=unet, seed=job['seed'], steps=job['steps'], cfg=job['guidance'],
                      sampler_name='euler', scheduler='simple', positive=positive, negative=negative,
                      latent_image=latent, denoise=1.0)
        return graph, add('PreviewImage', images=add('VAEDecode', samples=samples, vae=vae))[0]

    if model['family'] == 'realesrgan':
        source = add('LoadImage', image=uploads[0])
        model_node = add('UpscaleModelLoader', model_name=model.get('weights', UPSCALE))
        result = add('ImageUpscaleWithModel', upscale_model=model_node, image=source)
        # LoadImage's second output is the inverse alpha mask. Comfy resizes it to the output.
        rgba = add('JoinImageWithAlpha', image=result, alpha=[source[0], 1])
        return graph, add('PreviewImage', images=rgba)[0]
    flux3 = model['family'] == 'flux3'
    flux = flux3 or model['family'] == 'flux2'
    size = dict(width=job['width'], height=job['height'])
    if flux:
        unet = add('UNETLoader', unet_name=model['weights'], weight_dtype='default')
        clip = add('CLIPLoader', clip_name=model['encoder'], type=model['family'])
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
    caption = job['prompt']
    reference = None
    if flux3:
        # Managed ComfyUI v0.43.0 provides TextGenerate (one optional visual input).
        # Run the local publisher upsampler before encoding the scene with Qwen3-VL.
        upsampler = add('CLIPLoader', clip_name=model['upsampler'], type='flux3')
        system = ('Write only a single detailed image caption. Preserve the requested subject, layout, '
                  'style and exact visible text. Describe framing, lighting and background.')
        if uploads:
            reference = add('LoadImage', image=uploads[0])
            system += (' Describe the final scene after the requested edit to <ref_image_0>. '
                       'Keep unrelated details unchanged.')
        caption = add('TextGenerate', clip=upsampler, prompt=job['prompt'], system_prompt=system,
                      max_length=1024, sampling_mode='off', thinking=False,
                      **({'image': reference} if reference else {}))
    positive = add('CLIPTextEncode', text=caption, clip=clip)
    if model['family'] == 'flux1':
        positive = add('FluxGuidance', conditioning=positive, guidance=job['guidance'])
    negative = (add('ConditioningZeroOut', conditioning=positive) if flux and not flux3
                else add('CLIPTextEncode', text=job['negative'], clip=clip))
    latent = original = mask = None
    if 'controlNet' in job:
        control = add('ControlNetLoader', control_net_name=job['controlNet'])
        image = add('LoadImage', image=uploads[0])
        applied = add('ControlNetApplyAdvanced', positive=positive, negative=negative, control_net=control,
                      image=image, strength=0.8, start_percent=0.0, end_percent=1.0)
        positive, negative = applied, [applied[0], 1]
    for path in ([] if 'controlNet' in job else uploads[:len(job['references'])]):
        original = add('ImageScale', image=reference or add('LoadImage', image=path), upscale_method='lanczos', crop='disabled', **size)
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
    denoise = job['strength'] if job['references'] and 'controlNet' not in job else 1.0
    if flux3:
        samples = add('KSampler', seed=job['seed'], steps=job['steps'], sampler_name='euler',
                      scheduler='simple', denoise=1.0, **common)
    elif flux:
        samples = add('SamplerCustom', add_noise=True, noise_seed=job['seed'], **common,
                      sampler=add('KSamplerSelect', sampler_name='euler'),
                      sigmas=add('Flux2Scheduler', steps=job['steps'], **size))
    elif model['family'] == 'checkpoint' and workflow_variant(model) == 'turbo':
        samples = add('SamplerCustom', add_noise=True, noise_seed=job['seed'], **common,
                      sampler=add('KSamplerSelect', sampler_name='euler_ancestral'),
                      sigmas=add('SDTurboScheduler', model=unet, steps=job['steps'], denoise=denoise))
    else:
        samples = add('KSampler', seed=job['seed'], steps=job['steps'], sampler_name='euler',
                      scheduler='simple' if model['family'] == 'flux1' else 'normal', denoise=denoise, **common)
    result = add('VAEDecode', samples=samples, vae=vae)
    if mask:
        if job['count'] > 1:
            original = add('RepeatImageBatch', image=original, amount=job['count'])
        result = add('ImageCompositeMasked', destination=original, source=result, x=0, y=0,
                     resize_source=False, mask=mask)
    output = add('PreviewImage', images=result)
    return graph, output[0]


def confirmed_memory_failure(history, uid, graph):
    """Identify a terminal, output-free failure of this exact local workflow."""
    if not isinstance(history, dict):
        return None
    status = history.get('status')
    prompt = history.get('prompt')
    if (not isinstance(status, dict) or status.get('status_str') != 'error'
            or status.get('completed') is not False or history.get('outputs') != {}
            or not isinstance(prompt, list) or len(prompt) < 3 or prompt[1] != uid or prompt[2] != graph):
        return None
    messages = status.get('messages')
    if not isinstance(messages, list) or len(messages) not in (2, 3):
        return None
    events = ('execution_start', 'execution_cached', 'execution_error') if len(messages) == 3 else (
        'execution_start', 'execution_error')
    for expected, event in zip(events, messages):
        if (not isinstance(event, list) or len(event) != 2 or not isinstance(event[1], dict)
                or event[0] != expected or event[1].get('prompt_id') != uid):
            return None
    detail = messages[-1][1]
    key = detail.get('node_id')
    if (not isinstance(key, str) or key not in graph
            or detail.get('node_type') != graph[key]['class_type']
            or detail.get('exception_type') not in ('torch.OutOfMemoryError', 'torch.cuda.OutOfMemoryError',
                                                     'torch._C.OutOfMemoryError')):
        return None
    return key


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
        self.catalog_warnings = []
        self.cpu_only = False
        self.gpu_identity = self.expected_gpu = None
        self._schema_loaded, self._schema = False, None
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
        require(isinstance(data, dict), 'ComfyUI returned invalid system information.', 502, 'IMAGE_BACKEND_REJECTED')
        if self.managed_root:
            system = data.get('system')
            argv = system.get('argv') if isinstance(system, dict) else None
            require(isinstance(argv, list) and all(isinstance(value, str) for value in argv)
                    and str(self.managed_root / 'input') in argv
                    and '--disable-metadata' in argv and '--offline' in argv,
                    'Start the managed renderer on this PC.', 409)

    def free_if_idle(self, *, requested=False, before_release=lambda: None, working_mib=None):
        """Report a busy queue only when the renderer confirms outstanding work."""
        # External loopback renderers require an explicit command on the job.
        if not self.managed_root and not requested:
            return
        try:
            stats = self.stats()
        except httpx.TransportError:
            if working_mib is None:
                raise
            return 'unknown'
        if working_mib is not None:
            free = stats.get('freeVramMiB')
            if free is None:
                return 'unknown'
            if free >= working_mib:
                return 'recovered'
        queue = self.call('/queue')
        if (not isinstance(queue, dict) or not isinstance(queue.get('queue_running'), list)
                or not isinstance(queue.get('queue_pending'), list)):
            return
        if queue['queue_running'] or queue['queue_pending']:
            return 'busy'
        before_release()
        # A lost acknowledgement is ambiguous. The worker rechecks VRAM.
        with suppress(httpx.HTTPError, ImageError, ValueError):
            self.call('/free', json={'unload_models': True, 'free_memory': True})

    def upload_stats(self, job, working_mib, verify):
        """Check again after discovery and WebSocket setup, before sending any input."""
        verify()
        try:
            stats = self.stats()
        except httpx.TransportError:
            raise UploadMemoryChanged() from None
        verify()
        if 'freeVramMiB' not in stats:
            raise UploadMemoryChanged()
        require(stats['device'] == job['device'], 'The GPU changed. Refresh the renderer and try again.', 409)
        if stats['freeVramMiB'] < working_mib:
            raise UploadMemoryChanged()
        return stats

    def stats(self):
        data = self.call('/system_stats')
        self.verify_managed(data)
        devices = data.get('devices', [])
        require(isinstance(devices, list) and all(isinstance(device, dict) for device in devices),
                'ComfyUI returned invalid device information.', 502, 'IMAGE_BACKEND_REJECTED')
        device = next(iter(devices), {})
        total, free = device.get('vram_total'), device.get('vram_free')
        info = {'device': str(device.get('name') or device.get('type') or 'Unknown')[:160]}
        self.cpu_only = bool(devices) and all(d.get('type') == 'cpu' for d in devices)
        self.gpu_identity = None
        if device.get('type') != 'cpu' and type(total) is int and type(free) is int and 0 <= free <= total and total:
            if isinstance(device.get('name'), str) and device['name']:
                self.gpu_identity = [info['device'], str(device.get('type'))[:32], str(device.get('index'))[:32], total]
            if self.expected_gpu is not None:
                require(self.gpu_identity == self.expected_gpu,
                        'The GPU changed. Refresh the renderer and try again.', 409)
            info.update(freeVramMiB=free // MIB, vramUsedMiB=(total - free) // MIB)
        if self.catalog_warnings:
            info['catalogWarnings'] = self.catalog_warnings[:20]
        return info

    def node_schema(self):
        if not self._schema_loaded:
            self._schema_loaded = True
            try:
                observed = self.call('/object_info')
                if isinstance(observed, dict) and observed:
                    self._schema = observed
            except (ImageError, httpx.HTTPError, ValueError, KeyError, TypeError):
                # Older or temporarily unavailable introspection keeps the established
                # rendering path, with an explicit unverified capability observation.
                pass
        return self._schema

    def validate_workflow(self, graph):
        missing, invalid, _ = workflow_issues(graph, self.node_schema())
        require(not missing and not invalid, 'Update the local image renderer or select a compatible model.',
                409, 'IMAGE_WORKFLOW_UNSUPPORTED')

    def models(self):
        def files(kind):
            names = self.call('/models/' + kind)
            require(isinstance(names, list), 'ComfyUI returned an invalid model list.', 502)
            return model_files(names)
        def optional_files(kind):
            try:
                return files(kind)
            except (ImageError, httpx.HTTPError, ValueError, KeyError, TypeError):
                return []
        components = dict(checkpoints=files('checkpoints'), diffusion_models=optional_files('diffusion_models'),
                          loras=optional_files('loras'), controlnet=optional_files('controlnet'),
                          text_encoders=optional_files('text_encoders'), vae=optional_files('vae'))
        root = os.getenv('GATEWAY_DESKTOP_ROOT')
        profile_path = (self.managed_root.parent / 'model-profiles.json' if self.managed_root else
                        Path(root) / 'image-studio' / 'model-profiles.json' if root else None)
        profiles, adapters, self.catalog_warnings = read_profiles(profile_path)
        models, warnings = discover_models(components, profiles, adapters)
        self.catalog_warnings.extend(warnings)
        try:
            upscalers = self.call('/models/upscale_models')
        except (ImageError, httpx.HTTPError, ValueError):
            upscalers = []  # Older ComfyUI installations can still generate images.
        if isinstance(upscalers, list):
            for name in dict.fromkeys(x for x in upscalers if relative_model_path(x, ('.pth',))):
                if basename(name).lower() == UPSCALE.lower():
                    models.append(dict(id='realesrgan/' + name, weights=name, name='Real-ESRGAN 2x', family='realesrgan',
                                       architecture='realesrgan', maxCount=1, maxSize=1536, maxReferences=1,
                                       mask=False, negative=False))
        schema = self.node_schema()
        return [dict(annotate_model(model, schema, workflow), private=self.managed_root is not None) for model in models]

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
