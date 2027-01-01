"""Exercise actual admission, queue, encrypted store, workflow encoding and response decoding."""
import base64
from contextlib import closing, contextmanager
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
from pathlib import Path
import sqlite3
import struct
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zlib

from fastapi import FastAPI
from fastapi.testclient import TestClient
import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.control_server import ControlError, proxy_permission
from desktop.image_setup import ImageWorker, configure, usage, verified_download
from desktop.native_bridge import dispatch
from gateway_security import DeviceStore
from v14.config import Config
from v14.identity import Admission
from v14.image_comfy import Comfy, ENCODER, FLUX, ImageError, MIB, PNG, UPSCALE, VAE, frame_update, png_pixels
from v14.image_jobs import ImageJobs, memory_wait_seconds, settings, sampler_eta
from v14.image_tools import LocalTools, tool_settings
from v14.image_routes import install_image_routes
from v14.inference_scheduler import FairInferenceScheduler

BASE = '/gateway/images'
ID = '8fe31bd2-391a-4944-8875-023f051adc82'
PATH = BASE + '/jobs/' + ID
RAW = dict(id=ID, prompt='a test rendering of an arctic lighthouse', seed=15, width=256, height=256,
           model='checkpoint/example.safetensors', count=1)
OWNER = {'Tailscale-User-Login': 'owner@example.com'}


def png(side=256, note=False, alpha=False):
    def chunk(name, body):
        return struct.pack('>I', len(body)) + name + body + struct.pack('>I', zlib.crc32(name + body))
    return (PNG + chunk(b'IHDR', struct.pack('>IIBBBBB', side, side, 8, 6 if alpha else 2, 0, 0, 0)) +
            (chunk(b'tEXt', b'prompt\0private') if note else b'') +
            chunk(b'IDAT', zlib.compress((b'\0' + (b'\xaa\x85\x04\x80' if alpha else b'\xaa\x85\x04') * side) * side)) + chunk(b'IEND', b''))


def preview(prompt):
    metadata = json.dumps(dict(prompt_id=prompt, image_type='image/png')).encode()
    return struct.pack('>II', 4, len(metadata)) + metadata + png()


class Backend:
    """Only replace the ComfyUI endpoint and CUDA observations."""
    def __init__(self):
        self.hold = self.disconnect = self.failed = False
        self.posts, self.uploads, self.cancelled = [], [], []
        self.entered = threading.Event()

    def request(self, req):
        path = req.url.path
        if path == '/object_info':
            return httpx.Response(404)  # This legacy fixture has no node schema endpoint.
        if path == '/system_stats':
            return httpx.Response(200, json=dict(system=dict(argv=['--offline', '--disable-metadata', str(Path('managed/input'))]),
                devices=[dict(type='cuda', name='Fixture GPU', vram_free=9000 * MIB, vram_total=16000 * MIB)]))
        if path.startswith('/models/'):
            return httpx.Response(200, json={'checkpoints': getattr(self, 'checkpoints', ['example.safetensors', '../bad.safetensors', 'bad.pkl']),
                'diffusion_models': [FLUX], 'text_encoders': [ENCODER], 'vae': [VAE],
                'upscale_models': getattr(self, 'upscalers', [])}[path.split('/')[-1]])
        if path == '/upload/image':
            data = req.read()
            self.uploads.append(data)
            name = data.split(b'filename="')[1].split(b'"')[0].decode()
            return httpx.Response(200, json=dict(name=name, type='input', subfolder=''))
        if path == '/prompt':
            body = json.loads(req.read())
            self.posts.append(body)
            self.entered.set()
            if self.disconnect:
                raise httpx.ReadTimeout('lost receipt')
            return httpx.Response(200, json=dict(prompt_id=body['prompt_id']))
        if path.startswith('/api/jobs/'):
            self.cancelled.append(path)
            return httpx.Response(200, json={'cancelled': True})
        if path.startswith('/history/'):
            if self.hold:
                return httpx.Response(200, json={})
            uid = path.split('/')[-1]
            graph = next(x['prompt'] for x in self.posts if x['prompt_id'] == uid)
            output = next(key for key, node in graph.items() if node['class_type'] == 'PreviewImage')
            entry = dict(type='temp', filename='ComfyUI_temp_sample_00001_.png', subfolder='')
            return httpx.Response(200, json={uid: dict(status=dict(status_str='error' if self.failed else 'success'),
                                                     outputs={output: dict(images=[entry])})})
        if path == '/view':
            return httpx.Response(200, content=png(note=True, alpha=getattr(self, 'alpha', False)))
        if path == '/queue':
            return httpx.Response(200, json=dict(queue_running=[], queue_pending=[]))
        if path in ('/history', '/free'):
            return httpx.Response(200, json={})
        raise AssertionError(path)

    def client(self, port, managed):
        service = self

        class FixtureComfy(Comfy):
            @contextmanager
            def observe(self, _):
                frames = iter((1, 2))
                def read(seconds):
                    step = next(frames, None)
                    if step is None:
                        return None
                    uid = service.posts[-1]['prompt_id']
                    if step == 1:
                        return json.dumps(dict(type='progress', data=dict(prompt_id=uid, value=1, max=4)))
                    return preview(uid)
                yield read
        result = FixtureComfy(port, managed)
        result.client.close()
        result.client = httpx.Client(transport=httpx.MockTransport(self.request), base_url='http://127.0.0.1:8198')
        return result


class StudioTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=self.root / 'data' / 'jobs.sqlite',
            gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gateway-1'),
            selected_model_scheduler=FairInferenceScheduler())
        self.host, self.allowed = Backend(), True
        self.renderer = (8198, Path('managed'))

    def client(self, shared=False):
        app = FastAPI()
        config = Config(mode='open_network') if shared else Config(mode='trusted_proxy', trusted_users={
            'owner@example.com': dict(principalId='owner', scopes=['chat', 'tools']),
            'second@example.com': dict(principalId='second', scopes=['chat', 'tools']),
            'reader@example.com': dict(principalId='reader', scopes=['chat'])}).validate()
        app.add_middleware(Admission, config=config, store=DeviceStore(self.root / 'auth.db'))

        def factory(runtime, check):
            return ImageJobs(runtime, check, configuration=lambda: self.renderer, adapter=self.host.client)
        install_image_routes(app, self.runtime, lambda principal: self.allowed, factory)
        return TestClient(app, base_url='http://127.0.0.1:8090', client=('127.0.0.1', 1234), headers=OWNER)

    def wait(self, client, status='completed'):
        for _ in range(150):
            result = client.get(PATH).json()
            if result.get('status') == status:
                return result
            time.sleep(.025)
        self.fail(str(result))

    def test_gateway_reference_can_select_a_nested_checkpoint_beyond_the_first_200(self):
        chosen = r'Art\XL\Lake [v2].safetensors'
        self.host.checkpoints = [f'pack/{i}.safetensors' for i in range(205)] + [
            chosen, chosen, r'..\bad.safetensors', r'C:\bad.safetensors', '/bad.safetensors', 'bad.ckpt']
        with self.client() as c:
            catalog = c.get('/v1' + BASE + '/models').json()['models']
            self.assertEqual(len(catalog), 207)  # 206 distinct checkpoints plus FLUX.
            key = 'checkpoint/' + chosen
            self.assertIn(key, [offer['id'] for offer in catalog])
            c.post(BASE + '/jobs', json=dict(RAW, model=key)).raise_for_status()
            self.assertEqual(self.wait(c)['model'], key)
            graph = self.host.posts[-1]['prompt']
            loaders = [n['inputs']['ckpt_name'] for n in graph.values() if n['class_type'] == 'CheckpointLoaderSimple']
            self.assertEqual(loaders, [chosen])

    def test_nested_flux_checkpoints_and_split_models_remain_independently_selectable(self):
        root = 'flux1-schnell-fp8.safetensors'
        self.host.checkpoints = [root, 'Photo\\' + root, 'Art/' + root]
        original = self.host.request
        def nested(req):
            for kind, name in [('diffusion_models', FLUX), ('text_encoders', ENCODER), ('vae', VAE)]:
                if req.url.path == '/models/' + kind:
                    return httpx.Response(200, json=[name, 'Photo\\' + name, '../' + name, 'C:\\' + name])
            return original(req)
        self.host.request = nested
        with self.client() as client:
            catalog = client.get(BASE + '/models').json()['models']
            self.assertEqual({'flux1/' + name for name in self.host.checkpoints} |
                             {'flux2/' + FLUX, 'flux2/Photo\\' + FLUX}, {m['id'] for m in catalog})
            client.post(BASE + '/jobs', json=dict(RAW, model='flux2/Photo\\' + FLUX)).raise_for_status()
            self.wait(client)
            graph = self.host.posts[-1]['prompt']
            for field, name in [('unet_name', FLUX), ('clip_name', ENCODER), ('vae_name', VAE)]:
                self.assertEqual(['Photo\\' + name], [node['inputs'][field] for node in graph.values()
                                                      if field in node['inputs']])

    def test_model_discovery_owner_and_immutable_receipt(self):
        self.host.disconnect = True
        with self.client() as c:
            models = c.get('/v1' + BASE + '/models').json()
            self.assertEqual([m['family'] for m in models['models']], ['flux2', 'checkpoint'])
            self.assertEqual(models['freeVramMiB'], 9000)
            self.assertNotIn('weights', models['models'][0])
            self.assertEqual(c.post(BASE + '/jobs', json=RAW).status_code, 200)
            state = self.wait(c)
            self.assertEqual(state['progress'], 100)
            self.assertEqual(state['vramUsedMiB'], 7000)
            self.assertEqual(state['device'], 'Fixture GPU')
            self.assertEqual(c.get(PATH + '/results/0').content, png())
            self.assertEqual(c.get(PATH + '/results/1').status_code, 404)
            self.assertEqual(c.post(PATH + '/cancel').json()['status'], 'completed')
            self.assertEqual(c.post(BASE + '/jobs', json=dict(RAW, seed=3)).status_code, 409)
            for suffix in ('', '/results/0', '/preview'):
                self.assertEqual(c.get(PATH + suffix, headers={'Tailscale-User-Login': 'second@example.com'}).status_code, 404)
        self.assertIn('1 recent images', usage(self.root))
        self.assertNotIn(RAW['prompt'], usage(self.root))
        stored = ImageJobs.path(self.runtime).read_bytes()
        self.assertNotIn(RAW['prompt'].encode(), stored)
        self.assertNotIn(PNG, stored)
        with self.client() as c:
            self.assertEqual(c.post(BASE + '/jobs', json=RAW).json()['status'], 'completed')
            self.assertEqual(c.get(PATH + '/results/0').content, png())
            self.assertEqual(c.post(PATH + '/forget').json(), {'forgotten': True})
            self.assertEqual(c.get(PATH).status_code, 404)
        self.assertEqual(len(self.host.posts), 1)

    def test_disk_full_preserves_result_releases_gpu_and_resumes_without_resubmission(self):
        blocked, restored = threading.Event(), threading.Event()
        save = ImageJobs._save

        def disk_full(queue, state, *args, **kwargs):
            if state['status'] == 'completed' and not restored.is_set():
                blocked.set()
                raise sqlite3.OperationalError('private journal path')
            save(queue, state, *args, **kwargs)

        with patch.object(ImageJobs, '_save', disk_full), self.client() as c:
            c.post(BASE + '/jobs', json=RAW).raise_for_status()
            self.assertTrue(blocked.wait(4))
            paused = c.get(PATH).json()
            self.assertIn('queue paused', paused['message'])
            self.assertEqual('running', paused['status'])
            self.assertEqual(paused, c.post(BASE + '/jobs', json=RAW).json())
            self.assertEqual(404, c.get(PATH + '/results/0').status_code)
            self.assertEqual(0, self.runtime.selected_model_scheduler.snapshot()['active'])
            other = dict(RAW, id=ID + '-next')
            denied = c.post(BASE + '/jobs', json=other)
            self.assertEqual(503, denied.status_code)
            self.assertEqual('IMAGE_STORAGE_UNAVAILABLE', denied.json()['error']['code'])
            self.assertNotIn('private journal path', denied.text)
            restored.set()
            self.wait(c)
            self.assertEqual(png(), c.get(PATH + '/results/0').content)
            c.post(BASE + '/jobs', json=other).raise_for_status()
            for _ in range(120):
                if c.get(PATH + '-next').json()['status'] == 'completed':
                    break
                time.sleep(.025)
            self.assertEqual(png(), c.get(PATH + '-next/results/0').content)
        self.assertEqual(2, len(self.host.posts))

    def test_cancel_during_storage_pause_cannot_publish_late_pixels(self):
        blocked, restored = threading.Event(), threading.Event()
        save = ImageJobs._save

        def disk_full(queue, state, *args, **kwargs):
            if state['status'] in ('completed', 'cancelled') and not restored.is_set():
                blocked.set()
                raise sqlite3.OperationalError('full')
            save(queue, state, *args, **kwargs)

        with patch.object(ImageJobs, '_save', disk_full), self.client() as c:
            c.post(BASE + '/jobs', json=RAW).raise_for_status()
            self.assertTrue(blocked.wait(4))
            c.post(PATH + '/cancel').raise_for_status()
            restored.set()
            self.wait(c, 'cancelled')
            self.assertEqual(404, c.get(PATH + '/results/0').status_code)
        self.assertEqual(1, len(self.host.posts))

    def test_mid_render_restart_only_observes_the_original_prompt(self):
        self.host.hold = True
        with self.client() as c:
            c.post(BASE + '/jobs', json=RAW)
            self.assertTrue(self.host.entered.wait(15))
        self.host.hold = False
        with self.client() as c:
            self.wait(c)
        self.assertEqual(len(self.host.posts), 1)

    def test_progress_preview_and_targeted_cancellation(self):
        self.host.hold = True
        with self.client() as c:
            c.post(BASE + '/jobs', json=RAW)
            self.assertTrue(self.host.entered.wait(15))
            for _ in range(80):
                if c.get(PATH + '/preview').status_code == 200:
                    break
                time.sleep(.02)
            self.assertEqual(c.get(PATH).json()['progress'], 25)
            self.assertEqual(c.get(PATH + '/preview').content, png())
            self.assertFalse(frame_update(preview('other'), 'original'))
            self.assertEqual(c.post(PATH + '/forget').status_code, 409)
            c.post(PATH + '/cancel')
            self.wait(c, 'cancelled')
            self.assertEqual(c.get(PATH + '/preview').status_code, 204)
            self.assertEqual(c.get(PATH + '/results/0').status_code, 404)
        self.assertEqual(self.host.cancelled, ['/api/jobs/' + self.host.posts[0]['prompt_id'] + '/cancel'])

    def test_busy_llama_slot_and_grant_revocation(self):
        scheduler = self.runtime.selected_model_scheduler
        lease = scheduler.acquire('interactive')
        with self.client() as c:
            try:
                self.assertEqual(c.post(BASE + '/jobs', json=RAW).json()['status'], 'queued')
                self.assertFalse(self.host.entered.wait(.1))
                self.allowed = False
            finally:
                scheduler.release(lease)
            self.assertEqual(c.get(PATH).status_code, 403)
            time.sleep(.15)
            self.allowed = True
            self.wait(c, 'failed')
        self.assertFalse(self.host.posts)

    def test_masked_checkpoint_and_private_cleanup(self):
        data = base64.b64encode(png(note=True)).decode()
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, private=True, references=[data], mask=data))
            self.wait(c)
            self.assertEqual(len(self.host.uploads), 2)
            self.assertNotIn(b'prompt\x00private', self.host.uploads[0])
            nodes = {x['class_type'] for x in self.host.posts[0]['prompt'].values()}
            self.assertTrue({'ImageCompositeMasked', 'SetLatentNoiseMask', 'KSampler'} <= nodes)
            self.assertEqual(c.get(PATH + '/results/0').content, png())
        with self.client() as c:
            self.assertEqual(c.get(PATH).status_code, 404)

    def test_flux_reference_workflow_and_model_error(self):
        self.host.failed = True
        with self.client() as c:
            refs = [base64.b64encode(png()).decode()] * 2
            c.post(BASE + '/jobs', json=dict(RAW, references=refs, model='flux2/' + FLUX))
            self.wait(c, 'failed')
            nodes = [x['class_type'] for x in self.host.posts[0]['prompt'].values()]
            self.assertEqual(nodes.count('ReferenceLatent'), 4)
            self.assertIn('Flux2Scheduler', nodes)
            self.assertNotIn('SaveImage', nodes)

    def test_comfy_upscale_keeps_alpha_and_requires_exact_size(self):
        self.host.upscalers = ['../bad.pth', UPSCALE]
        self.host.alpha = True
        src = base64.b64encode(png(128, note=True, alpha=True)).decode()
        with self.client() as c:
            entry = c.get(BASE + '/models').json()['models'][-1]
            self.assertEqual(entry['family'], 'realesrgan')
            self.assertEqual((1, 1), (entry['maxReferences'], entry['maxCount']))
            job = dict(id=ID, model=entry['id'])
            for invalid in ({}, dict(references=[src, src]), dict(references=[src], count=2),
                            dict(references=[src], seed=12), dict(references=[src], mask=src)):
                self.assertEqual(c.post(BASE + '/jobs', json=dict(job, **invalid)).status_code, 400)
            c.post(BASE + '/jobs', json=dict(job, references=[src])).raise_for_status()
            state = self.wait(c)
            self.assertEqual((256, 256, None), (state['width'], state['height'], state['seed']))
            self.assertEqual(c.get(PATH + '/results/0').content, png(alpha=True))
            self.assertNotIn(b'prompt\0private', self.host.uploads[0])
            graph = self.host.posts[0]['prompt']
            self.assertEqual([item['class_type'] for item in graph.values()],
                             ['LoadImage', 'UpscaleModelLoader', 'ImageUpscaleWithModel', 'JoinImageWithAlpha', 'PreviewImage'])
            self.assertEqual(graph['4']['inputs']['alpha'], ['1', 1])
            self.assertEqual(graph['2']['inputs']['model_name'], UPSCALE)
            c.post(PATH + '/forget').raise_for_status()
            c.post(BASE + '/jobs', json=dict(job, references=[base64.b64encode(png()).decode()])).raise_for_status()
            self.assertIn('double', self.wait(c, 'failed')['message'])
            self.host.alpha = False
            c.post(PATH + '/forget').raise_for_status()
            c.post(BASE + '/jobs', json=dict(job, references=[src])).raise_for_status()
            self.assertIn('alpha', self.wait(c, 'failed')['message'])

    def test_managed_cleanup_does_not_evict_a_pending_or_running_prompt(self):
        original = self.host.request
        for queue in (dict(queue_running=[['other']], queue_pending=[]),
                      dict(queue_running=[], queue_pending=[['other']]), {}):
            mutations = []
            def busy(req):
                if req.url.path == '/queue':
                    return httpx.Response(200, json=queue)
                if req.url.path == '/free':
                    mutations.append(req.url.path)
                return original(req)
            self.host.request = busy
            with closing(self.host.client(*self.renderer)) as client:
                client.free_if_idle()
            self.assertEqual([], mutations)

    def test_low_vram_wait_yields_slot_and_rechecks_before_upload(self):
        original = self.host.request
        released = threading.Event()
        allow = threading.Event()

        def low(req):
            if req.url.path == '/system_stats' and not allow.is_set():
                return httpx.Response(200, json=dict(devices=[dict(type='cuda', vram_free=64 * MIB, vram_total=8000 * MIB)],
                    system=dict(argv=['--offline', '--disable-metadata', str(Path('managed/input'))])))
            if req.url.path == '/free':
                released.set()
            return original(req)

        self.host.request = low
        with self.client() as c:
            c.post(BASE + '/jobs', json=RAW).raise_for_status()
            self.assertTrue(released.wait(3))
            scheduler = self.runtime.selected_model_scheduler
            chat = scheduler.acquire('interactive', timeout=2)
            try:
                self.assertIn('memory', c.get(PATH).json()['message'])
                self.assertFalse(self.host.posts)
                allow.set()
            finally:
                scheduler.release(chat)
            self.wait(c)
            self.assertEqual(len(self.host.posts), 1)

    def test_phone_requests_idle_release_on_cold_gateway_then_dispatches_selected_model_once(self):
        self.renderer = (8188, None)
        original = self.host.request
        events = []
        def pressure(req):
            path = req.url.path
            if path == '/system_stats' and '/free' not in events:
                return httpx.Response(200, json=dict(devices=[dict(type='cuda', vram_free=32 * MIB, vram_total=16000 * MIB)]))
            if path in ('/queue', '/free', '/prompt'):
                events.append(path)
            if path == '/queue' and events.count(path) == 1:
                return httpx.Response(200, json=dict(queue_running=[], queue_pending=[['other']]))
            if path == '/free':
                self.assertEqual(dict(unload_models=True, free_memory=True), json.loads(req.content))
                raise httpx.ReadTimeout('release acknowledged by renderer, response lost')
            return original(req)

        self.host.request = pressure
        with self.client() as c:
            self.assertIs(c.get(BASE + '/models').json()['supportsIdleModelSwitch'], True)
            for invalid in ('true', 1, ['other']):
                self.assertEqual(400, c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=invalid)).status_code)
            body = dict(RAW, unloadIdle=True)
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertEqual(RAW['model'], self.wait(c)['model'])
            self.assertEqual('completed', c.post(BASE + '/jobs', json=body).json()['status'])
            self.assertEqual(409, c.post(BASE + '/jobs', json=RAW).status_code)
        self.assertEqual(['/queue', '/queue', '/free', '/prompt'], events)
        graph = self.host.posts[0]['prompt']
        self.assertEqual([RAW['model'].split('/', 1)[1]], [
            n['inputs']['ckpt_name'] for n in graph.values() if n['class_type'] == 'CheckpointLoaderSimple'])

    def test_supervised_router_surviving_restart_releases_exact_model_after_renderer_cleanup(self):
        import os
        from v14.inference_capabilities import InferenceCapabilities
        from v14.model_lifecycle import TransientPreparation
        self.runtime.LLAMA_BASE = 'http://127.0.0.1:8080'
        capabilities = InferenceCapabilities(self.runtime)
        self.runtime.gateway_model_preparation = TransientPreparation(capabilities)
        weights = self.root / 'models' / 'selected.gguf'
        weights.parent.mkdir()
        weights.touch()
        executable = self.root / ('llama-server.exe' if os.name == 'nt' else 'llama-server')
        executable.touch()
        profile = self.root / 'data' / 'llama-server.json'
        profile.parent.mkdir(exist_ok=True)
        profile.write_text(json.dumps(dict(supervise_backend=True, models_dir=str(weights.parent),
                                           executable=str(executable))), encoding='utf-8')
        original = self.host.request
        order = []
        def pressure(req):
            if req.url.path == '/system_stats' and '/models/unload' not in order:
                info = original(req).json()
                info['devices'][0]['vram_free'] = 16 * MIB
                return httpx.Response(200, json=info)
            if req.url.path in ('/free', '/prompt'):
                order.append(req.url.path)
            return original(req)

        def backend(method, url, **kwargs):
            if method == 'POST':
                self.assertEqual('http://127.0.0.1:8080/models/unload', url)
                self.assertEqual({'model': 'selected'}, kwargs['body'])
                order.append('/models/unload')
                return {'success': True}
            self.assertEqual('false', kwargs['params']['autoload'])
            if url.endswith('/props'):
                return dict(model_alias='selected', model_path=str(weights))
            if url.endswith('/slots'):
                return [{'is_processing': False}]
            state = 'unloaded' if '/models/unload' in order else 'loaded'
            return {'data': [dict(id='selected', status=dict(value=state))]}

        capabilities._json = backend
        self.host.request = pressure
        with patch.dict(os.environ, GATEWAY_DESKTOP_ROOT=str(self.root)), self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.wait(c)
        # Managed Image Studio also frees its own cache after collecting the result.
        self.assertEqual(['/free', '/models/unload', '/prompt', '/free'], order)

    def test_restart_after_unload_waits_for_real_memory_before_one_dispatch(self):
        original = self.host.request
        released = threading.Event()
        uncertain = threading.Event()
        available = threading.Event()
        commands = []

        def pressure(req):
            if req.url.path == '/system_stats' and not available.is_set():
                info = original(req).json()
                if released.is_set():
                    info['devices'] = []
                    uncertain.set()
                else:
                    info['devices'][0]['vram_free'] = 64 * MIB
                return httpx.Response(200, json=info)
            if req.url.path == '/free':
                commands.append(req.url.path)
                released.set()
            return original(req)

        self.renderer = (8188, None)
        self.host.request = pressure
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertTrue(released.wait(3))
        self.assertFalse(self.host.posts)
        uncertain.clear()
        with self.client() as c:
            self.assertTrue(uncertain.wait(3))
            self.assertEqual('queued', c.get(PATH).json()['status'])
            self.assertFalse(self.host.posts)
            available.set()
            self.wait(c)
        self.assertEqual(['/free'], commands)
        self.assertEqual(1, len(self.host.posts))

    def test_restart_after_switch_from_3d_does_not_repeat_ambiguous_free(self):
        from v14.model_lifecycle import WorkloadResidency
        self.renderer = (8188, None)
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        with gate.hold(('comfy', 8188, 'trellis2'), time.monotonic() + 2):
            pass
        sent, rebooted, observed, available = (threading.Event() for _ in range(4))
        original, changes = self.host.request, []

        def backend(req):
            if req.method == 'POST':
                changes.append(req.url.path)
            if req.url.path == '/free':
                sent.set()
                raise httpx.ReadTimeout('lost acknowledgement')
            if req.url.path == '/system_stats' and not available.is_set():
                if rebooted.is_set():
                    observed.set()
                free = 64 if not sent.is_set() else 96
                return httpx.Response(200, json=dict(devices=[dict(vram_free=free * MIB, vram_total=16000 * MIB)]))
            return original(req)

        self.host.request = backend
        with patch('v14.image_comfy.Comfy', side_effect=self.host.client), self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertTrue(sent.wait(3))
        self.assertFalse(self.host.posts)
        self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        rebooted.set()
        with self.client() as c:
            self.assertTrue(observed.wait(3))
            for _ in range(100):
                progress = c.get(PATH).json()
                if '96' in progress['message'] or len(changes) > 1:
                    break
                time.sleep(.01)
            self.assertEqual(['/free'], changes)
            self.assertIn('96', progress['message'])
            self.assertIn('768', progress['message'])
            available.set()
            self.assertEqual(RAW['model'], self.wait(c)['model'])
        self.assertEqual(['/free', '/prompt', '/history'], changes)

    def test_temporary_loss_of_vram_readback_after_release_recovers_without_reposting(self):
        self.renderer = (8188, None)
        original, changes = self.host.request, []
        recovered = threading.Event()
        def backend(req):
            if req.method == 'POST':
                changes.append(req.url.path)
            if req.url.path == '/system_stats' and not changes:
                return httpx.Response(200, json=dict(devices=[dict(vram_free=16 * MIB, vram_total=16000 * MIB)]))
            if req.url.path == '/system_stats' and not recovered.is_set():
                recovered.set()
                raise httpx.ReadError('renderer temporarily resetting its statistics')
            return original(req)
        self.host.request = backend
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertTrue(recovered.wait(3))
            self.assertEqual(RAW['model'], self.wait(c)['model'])
        self.assertEqual(['/free', '/prompt', '/history'], changes)

    def test_busy_queue_does_not_consume_the_memory_release_grace_period(self):
        original, changes = self.host.request, []
        self.renderer = (8188, None)
        def backend(req):
            path = req.url.path
            if path in ('/queue', '/free', '/prompt'):
                changes.append(path)
            if path == '/system_stats' and '/free' not in changes:
                return httpx.Response(200, json=dict(devices=[dict(vram_free=64 * MIB, vram_total=16000 * MIB)]))
            if path == '/queue' and len(changes) == 1:
                return httpx.Response(200, json=dict(queue_running=[['other']], queue_pending=[]))
            return original(req)
        self.host.request = backend
        with self.client() as c, patch('v14.image_jobs.memory_wait_seconds', return_value=.4):
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertEqual(RAW['model'], self.wait(c)['model'])
        self.assertEqual(['/queue', '/queue', '/free', '/prompt'], changes)

    def test_paused_gateway_keeps_accepted_image_and_resumes_original_model_once(self):
        self.runtime.gateway_draining = True
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            for _ in range(100):
                state = c.get(PATH).json()
                if state['status'] != 'queued' or 'resume' in state['message']:
                    break
                time.sleep(.01)
            self.assertEqual('queued', state['status'], state)
            self.assertIn('resume', state['message'])
            self.assertFalse(self.runtime.selected_model_scheduler.active)
            self.assertFalse(self.host.posts)
            self.runtime.gateway_draining = False
            self.assertEqual(RAW['model'], self.wait(c)['model'])
            self.assertEqual(1, len(self.host.posts))

    def test_expired_gpu_admission_reports_failure_and_never_claims_user_cancelled(self):
        from v14.model_lifecycle import WorkloadResidency
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        hold = gate.hold
        def expired(key, deadline, *args, **kwargs):
            return hold(key, time.monotonic() - 1, *args, **kwargs)
        with self.client() as c, patch.object(gate, 'hold', side_effect=expired):
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertIn('busy', self.wait(c, 'failed')['message'])
        self.assertFalse(self.host.posts)
        self.assertFalse(gate.waiters)

    def test_phone_sees_idle_sleep_progress_and_original_job_starts_automatically(self):
        from v14.inference_capabilities import InferenceCapabilities
        from v14.model_lifecycle import TransientPreparation, WorkloadResidency, text_workload
        self.runtime.LLAMA_BASE = 'http://127.0.0.1:8080'
        capabilities = InferenceCapabilities(self.runtime)
        self.runtime.gateway_model_preparation = TransientPreparation(capabilities)
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        ready = threading.Event()
        reads = []

        def backend(method, url, **kwargs):
            reads.append((method, kwargs['params']['autoload']))
            if url.endswith('/models'):
                return {'data': [{'id': 'selected'}]}
            return dict(model_alias='selected', is_sleeping=ready.is_set())

        capabilities._json = backend
        with gate.hold(text_workload(self.runtime, 'selected'), time.monotonic() + 5):
            pass
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            for _ in range(80):
                pending = c.get(PATH).json()
                if 'sleep' in pending['message'] or pending['status'] != 'queued':
                    break
                time.sleep(.02)
            self.assertRegex(pending['message'], r'chat model to sleep.*[0-9]+ seconds')
            self.assertEqual('queued', pending['status'])
            self.assertFalse(self.host.posts or self.runtime.selected_model_scheduler.active)
            ready.set()
            self.assertEqual(ID, self.wait(c)['id'])
        self.assertEqual({('GET', 'false')}, set(reads))
        self.assertEqual(1, len(self.host.posts))

    def _memory_renderer(self, *, free=9000, failures=0, modify=None, schema_change=None):
        from test_image_workflow_contracts import pinned_schema
        schema = pinned_schema(dict(weights='example.safetensors'))
        if schema_change:
            schema_change(schema)
        self.renderer = (8188, None)
        original = self.host.request

        def backend(req):
            path = req.url.path
            if path == '/object_info':
                return httpx.Response(200, json=schema)
            if path == '/system_stats':
                info = original(req).json()
                info['devices'][0]['vram_free'] = free * MIB
                return httpx.Response(200, json=info)
            if path.startswith('/history/') and not self.host.hold and len(self.host.posts) <= failures:
                uid = path.split('/')[-1]
                graph = next(p['prompt'] for p in self.host.posts if p['prompt_id'] == uid)
                node = next(key for key, n in graph.items() if n['class_type'].startswith('VAEDecode'))
                error = dict(prompt_id=uid, node_id=node, node_type=graph[node]['class_type'],
                             exception_type='torch.OutOfMemoryError', exception_message='sensitive fixture detail')
                messages = [['execution_start', dict(prompt_id=uid)], ['execution_error', error]]
                record = dict(prompt=[1, uid, graph, {}, []], outputs={},
                              status=dict(status_str='error', completed=False, messages=messages))
                if modify:
                    modify(record, error)
                return httpx.Response(200, json={uid: record})
            if path == '/view':
                return httpx.Response(200, content=png(side=1024))
            return original(req)
        self.host.request = backend
        return dict(RAW, width=1024, height=1024, unloadIdle=True)

    def test_low_headroom_uses_one_tiled_render_with_original_quality_and_seed(self):
        body = self._memory_renderer(free=1050)
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            result = self.wait(c)
            self.assertEqual((result['width'], result['height'], result['seed']), (1024, 1024, 15))
            self.assertEqual(c.get(PATH + '/results/0').content, png(side=1024))
        self.assertEqual(1, len(self.host.posts))
        nodes = {n['class_type']: n['inputs'] for n in self.host.posts[0]['prompt'].values()}
        self.assertIn('VAEDecodeTiled', nodes)
        self.assertEqual((256, 64), (nodes['VAEDecodeTiled']['tile_size'], nodes['VAEDecodeTiled']['overlap']))
        self.assertEqual(dict(width=1024, height=1024, batch_size=1), nodes['EmptyLatentImage'])
        self.assertEqual(15, nodes['KSampler']['seed'])
        self.assertEqual('example.safetensors', nodes['CheckpointLoaderSimple']['ckpt_name'])

    def test_confirmed_decode_oom_uses_one_changed_workflow_and_one_phone_job(self):
        body = self._memory_renderer(failures=1)
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            state = self.wait(c)
            self.assertEqual((ID, RAW['model'], RAW['seed']), (state['id'], state['model'], state['seed']))
            self.assertNotIn('sensitive', json.dumps(state))
            self.assertEqual(png(side=1024), c.get(PATH + '/results/0').content)
            self.assertEqual(404, c.get(PATH, headers={'Tailscale-User-Login': 'second@example.com'}).status_code)
        with self.client() as c:
            self.assertEqual('completed', c.post(BASE + '/jobs', json=body).json()['status'])
        first, second = self.host.posts
        self.assertNotEqual(first['prompt_id'], second['prompt_id'])
        self.assertNotEqual(first['client_id'], second['client_id'])
        changed = [key for key in first['prompt'] if first['prompt'][key] != second['prompt'][key]]
        self.assertEqual(1, len(changed))
        before, after = (p['prompt'][changed[0]] for p in self.host.posts)
        self.assertEqual(('VAEDecode', 'VAEDecodeTiled'), (before['class_type'], after['class_type']))
        self.assertTrue(all(after['inputs'][k] == v for k, v in before['inputs'].items()))
        self.assertFalse(self.host.cancelled)

    def test_tiled_failure_is_terminal_and_redacts_backend_messages(self):
        body = self._memory_renderer(failures=9)
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            state = self.wait(c, 'failed')
            self.assertIn('GPU memory', state['message'])
            self.assertNotIn('sensitive', json.dumps(state))
            self.assertEqual(404, c.get(PATH + '/results/0').status_code)
        self.assertEqual(2, len(self.host.posts))
        self.assertFalse(self.host.cancelled)

    def test_private_failure_never_queues_a_second_render(self):
        body = self._memory_renderer(failures=1)
        self.renderer = (8198, Path('managed'))
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(body, private=True)).raise_for_status()
            self.assertIn('GPU memory', self.wait(c, 'failed')['message'])
        self.assertEqual(1, len(self.host.posts))
        with self.client() as c:
            self.assertEqual(404, c.get(PATH).status_code)

    def test_uncertain_non_vae_and_legacy_failures_never_repeat(self):
        def failed_sampler(record, error):
            graph = record['prompt'][2]
            key = next(k for k, n in graph.items() if n['class_type'] == 'KSampler')
            error.update(node_id=key, node_type='KSampler')

        for case, modify in [
                ('sampler', failed_sampler),
                ('partial', lambda r, e: r.update(outputs={'7': dict(images=[{}])})),
                ('untyped', lambda r, e: e.update(exception_type='RuntimeError')),
                ('foreign', lambda r, e: e.update(prompt_id='unknown')),
                ('already_tiled', None), ('legacy', None)]:
            with self.subTest(case=case):
                self.host = Backend()
                body = self._memory_renderer(free=1050 if case == 'already_tiled' else 9000,
                                             failures=1, modify=modify)
                if case == 'legacy':
                    body.pop('unloadIdle')
                with self.client() as c:
                    c.post(BASE + '/jobs', json=body).raise_for_status()
                    self.assertNotIn('sensitive', json.dumps(self.wait(c, 'failed')))
                    self.assertEqual('failed', c.post(BASE + '/jobs', json=body).json()['status'])
                    c.post(PATH + '/forget').raise_for_status()
                self.assertEqual(1, len(self.host.posts))

    def test_recovered_original_with_lost_receipt_cannot_start_another_render(self):
        body = self._memory_renderer(failures=1)
        self.host.hold = self.host.disconnect = True
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertTrue(self.host.entered.wait(5))
        self.host.hold = False
        with self.client() as c:
            self.wait(c, 'failed')
        self.assertEqual(1, len(self.host.posts))

    def test_restart_after_tiled_dispatch_observes_only_the_new_id(self):
        def hold_second(record, error):
            self.host.hold = self.host.disconnect = True

        body = self._memory_renderer(failures=1, modify=hold_second)
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            for _ in range(150):
                if len(self.host.posts) == 2:
                    break
                time.sleep(.025)
            self.assertEqual(2, len(self.host.posts))
            self.assertIn('smaller sections', c.get(PATH).json()['message'])
        self.host.hold = False
        with self.client() as c:
            self.wait(c)
            self.assertEqual(png(side=1024), c.get(PATH + '/results/0').content)
        self.assertEqual(2, len(self.host.posts))
        self.assertFalse(self.host.cancelled)

    def test_new_attempt_waits_for_fresh_memory_even_after_queued_restart(self):
        body = self._memory_renderer(failures=1)
        backend = self.host.request
        missing, available = threading.Event(), threading.Event()

        def intermittent(req):
            if req.url.path == '/system_stats' and self.host.posts and not available.is_set():
                missing.set()
                return httpx.Response(200, json=dict(devices=[]))
            return backend(req)

        self.host.request = intermittent
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertTrue(missing.wait(5))
        self.assertEqual(1, len(self.host.posts))
        missing.clear()
        with self.client() as c:
            self.assertTrue(missing.wait(5))
            self.assertEqual('queued', c.post(BASE + '/jobs', json=body).json()['status'])
            self.assertEqual(1, len(self.host.posts))
            available.set()
            self.wait(c)
        self.assertEqual(2, len(self.host.posts))
        self.assertIn('VAEDecodeTiled', [n['class_type'] for n in self.host.posts[-1]['prompt'].values()])

    def test_cancel_during_failure_read_prevents_tiled_dispatch(self):
        reading, proceed = threading.Event(), threading.Event()

        def block(record, error):
            reading.set()
            proceed.wait(5)

        body = self._memory_renderer(failures=1, modify=block)
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            try:
                self.assertTrue(reading.wait(4))
                c.post(PATH + '/cancel').raise_for_status()
            finally:
                proceed.set()
            self.wait(c, 'cancelled')
        self.assertEqual(1, len(self.host.posts))
        self.assertFalse(self.host.cancelled)

    def test_retry_revalidates_tiled_node_before_dispatch(self):
        schemas = []
        body = self._memory_renderer(failures=1, schema_change=schemas.append,
                                     modify=lambda r, e: schemas[0].pop('VAEDecodeTiled'))
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertIn('no longer supports', self.wait(c, 'failed')['message'])
        self.assertEqual(1, len(self.host.posts))

    def test_failed_retry_journal_write_prevents_tiled_dispatch(self):
        save = ImageJobs._save

        def fail(queue, state, *args, **kwargs):
            if state.get('tiledRetry'):
                raise sqlite3.OperationalError('private journal path')
            save(queue, state, *args, **kwargs)

        body = self._memory_renderer(failures=1)
        with patch.object(ImageJobs, '_save', fail), self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertIn('storage', self.wait(c, 'failed')['message'])
        with self.client() as c:
            self.assertEqual('failed', c.post(BASE + '/jobs', json=body).json()['status'])
        self.assertEqual(1, len(self.host.posts))

    def test_memory_drop_during_discovery_waits_before_one_reference_upload(self):
        self.renderer = (8188, None)
        original = self.host.request
        released, ready = threading.Event(), threading.Event()
        posts, probes = [], []

        def pressure(req):
            path = req.url.path
            if path == '/system_stats':
                probes.append(path)
                if len(probes) > 1 and not ready.is_set():
                    info = original(req).json()
                    info['devices'][0]['vram_free'] = 64 * MIB
                    return httpx.Response(200, json=info)
            if req.method == 'POST':
                posts.append(path)
                if path == '/free':
                    released.set()
                    raise httpx.ReadTimeout('lost release reply')
            return original(req)

        self.host.request = pressure
        body = dict(RAW, unloadIdle=True, references=[base64.b64encode(png()).decode()])
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertTrue(released.wait(3))
            self.assertEqual(['/free'], posts)
            self.assertEqual('queued', c.post(BASE + '/jobs', json=body).json()['status'])
            ready.set()
            self.assertEqual(15, self.wait(c)['seed'])
        self.assertEqual(['/free', '/upload/image', '/prompt', '/history'], posts)
        self.assertFalse(self.host.cancelled)

    def test_pre_upload_read_changes_tiling_without_eviction(self):
        body = self._memory_renderer()
        backend = self.host.request
        probes = []

        def pressure(req):
            if req.url.path == '/system_stats':
                probes.append(True)
                if len(probes) > 1:
                    info = backend(req).json()
                    info['devices'][0]['vram_free'] = 1024 * MIB
                    return httpx.Response(200, json=info)
            return backend(req)

        self.host.request = pressure
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.wait(c)
        self.assertEqual(1, len(self.host.posts))
        self.assertIn('VAEDecodeTiled', [n['class_type'] for n in self.host.posts[0]['prompt'].values()])

    def test_recovered_memory_before_eviction_spares_the_idle_model(self):
        self.renderer = (8188, None)
        backend = self.host.request
        events = []

        def short_dip(req):
            if req.url.path == '/system_stats' and not events:
                events.append('low')
                info = backend(req).json()
                info['devices'][0]['vram_free'] = 64 * MIB
                return httpx.Response(200, json=info)
            if req.method == 'POST':
                events.append(req.url.path)
            return backend(req)

        self.host.request = short_dip
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.wait(c)
        self.assertEqual(['low', '/prompt', '/history'], events)

    def test_disappearing_gpu_requires_a_fresh_read_and_cancellation_stops_the_wait(self):
        self.renderer = (8188, None)
        original = self.host.request
        missing = threading.Event()
        reads, writes = [], []

        def disappear(req):
            if req.url.path == '/system_stats':
                reads.append(True)
                if len(reads) == 2:
                    raise httpx.ReadError('interrupted before upload')
                if len(reads) > 2:
                    missing.set()
                    return httpx.Response(200, json=dict(devices=[]))
            if req.method == 'POST':
                writes.append(req.url.path)
            return original(req)

        self.host.request = disappear
        body = dict(RAW, unloadIdle=True, references=[base64.b64encode(png()).decode()])
        with self.client() as c:
            c.post(BASE + '/jobs', json=body).raise_for_status()
            self.assertTrue(missing.wait(4))
            self.assertEqual('queued', c.get(PATH).json()['status'])
        missing.clear()
        with self.client() as c:
            self.assertTrue(missing.wait(4))
            self.assertEqual('queued', c.post(BASE + '/jobs', json=body).json()['status'])
            c.post(PATH + '/cancel').raise_for_status()
            self.wait(c, 'cancelled')
        self.assertEqual([], writes)
        self.assertFalse(self.runtime.selected_model_scheduler.active)

    def test_repeated_last_moment_dips_are_bounded_and_never_submit(self):
        self.renderer = (8188, None)
        original = self.host.request
        reads, writes = [], []

        def fluctuating(req):
            if req.url.path == '/system_stats':
                reads.append(True)
                info = original(req).json()
                if len(reads) % 2 == 0:
                    info['devices'][0]['vram_free'] = 12 * MIB
                return httpx.Response(200, json=info)
            if req.method == 'POST':
                writes.append(req.url.path)
            return original(req)

        self.host.request = fluctuating
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertIn('memory keeps changing', self.wait(c, 'failed')['message'])
        self.assertEqual(6, len(reads))
        self.assertEqual([], writes)

    def test_gpu_index_change_during_release_check_blocks_eviction_and_upload(self):
        self.renderer = (8188, None)
        original = self.host.request
        reads, writes = [], []

        def replaced(req):
            if req.url.path == '/system_stats':
                info = original(req).json()
                info['devices'][0].update(vram_free=32 * MIB, index=len(reads))
                reads.append(True)
                return httpx.Response(200, json=info)
            if req.method == 'POST':
                writes.append(req.url.path)
            return original(req)

        self.host.request = replaced
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertIn('GPU changed', self.wait(c, 'failed')['message'])
        self.assertEqual(2, len(reads))
        self.assertEqual([], writes)

    def test_known_cpu_renderer_does_not_wait_for_gpu_readback(self):
        self.renderer = (8188, None)
        original = self.host.request
        writes = []

        def cpu(req):
            if req.url.path == '/system_stats':
                return httpx.Response(200, json=dict(devices=[dict(type='cpu', name='CPU')]))
            if req.method == 'POST':
                writes.append(req.url.path)
            return original(req)

        self.host.request = cpu
        with self.client() as c:
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.wait(c)
        self.assertEqual(['/prompt', '/history'], writes)

    def test_permanent_pressure_expires_without_submitting_or_repeating_release(self):
        original = self.host.request
        mutations = []
        def low(req):
            if req.url.path == '/system_stats':
                info = original(req).json()
                info['devices'][0]['vram_free'] = 32 * MIB
                return httpx.Response(200, json=info)
            if req.method == 'POST':
                mutations.append(req.url.path)
            return original(req)

        self.host.request = low
        with self.client() as c, patch('v14.image_jobs.memory_wait_seconds', return_value=.5):
            c.post(BASE + '/jobs', json=dict(RAW, unloadIdle=True)).raise_for_status()
            self.assertIn('more GPU memory', self.wait(c, 'failed')['message'])
        self.assertEqual(['/free'], mutations)
        self.assertFalse(self.runtime.selected_model_scheduler.active)

    def test_revocation_during_idle_probe_prevents_unload(self):
        original = self.host.request
        mutations = []
        def revoke(req):
            if req.url.path == '/system_stats':
                info = original(req).json()
                info['devices'][0]['vram_free'] = 32 * MIB
                return httpx.Response(200, json=info)
            if req.url.path == '/queue':
                self.allowed = False
            if req.method == 'POST':
                mutations.append(req.url.path)
            return original(req)

        self.host.request = revoke
        jobs = ImageJobs(self.runtime, lambda _: self.allowed, configuration=lambda: self.renderer, adapter=self.host.client)
        self.addCleanup(jobs.stop)
        jobs.submit('owner', RAW)
        for _ in range(100):
            job = jobs.read('owner', RAW['id'])
            if job['status'] == 'failed':
                break
            time.sleep(.025)
        self.assertIn('permission', job['message'])
        self.assertEqual([], mutations)

    def test_idle_timer_grace_is_operator_controlled_and_bounded(self):
        path = self.root / 'data' / 'llama-server.json'
        path.parent.mkdir(exist_ok=True)
        with patch.dict('os.environ', {'GATEWAY_DESKTOP_ROOT': str(self.root)}):
            self.assertEqual(memory_wait_seconds(), 12)
            for delay, expected in [(300, 310), (86400, 320), (False, 12), ('30', 12)]:
                path.write_text(json.dumps(dict(sleep_idle_seconds=delay)))
                self.assertEqual(memory_wait_seconds(), expected)

    def test_tools_require_opt_in_and_fixed_local_identity(self):
        for tools in ({}, {'url': 'https://example.invalid'}, {'rembg': True}, {'withoutbg': 99},
                      {'diffusers': 8000}, {'pipeline': 'a/b'}, {'diffusers': 8000, 'pipeline': '../test'},
                      {'diffusers': 8000, 'pipeline': 'a/b/extra'}, {'diffusers': 8000, 'pipeline': 'a/b?x=1'},
                      {'rembg': 7000, 'localai': 7000, 'model': 'z-image'}, {'model': 'wrong'},
                      {'localai': 8000, 'model': '../escape'}, {'localai': 8000}, {'rembg': 65536}):
            with self.assertRaises(ValueError):
                configure(self.root, dict(operation='tools', confirmed=True, tools=tools), print)
        with self.assertRaises(ValueError):
            configure(self.root, dict(operation='tools', tools={'rembg': 7000}), print)
        self.assertIsNone(settings(self.root))
        first = tool_settings(dict(localai=8081, model='a'))
        second = tool_settings(dict(localai=8081, model='b'))
        self.assertNotEqual(first[0], second[0])

    def test_loopback_tools_through_owner_routes(self):
        # Real HTTP on an ephemeral port, including status, discovery, submit and result download.
        calls = []
        encoded = base64.b64encode(png(note=True)).decode()
        alpha = png(alpha=True, note=True)
        manifest = {'spec': 'gms/0.1', 'manifest': {'id': 'lab/demo', 'tasks': {'text_to_image': {
            'inputs': {'prompt': {'type': 'text'}}, 'outputs': {'image': {'type': 'image'}},
            'parameters': {'width': {'type': 'integer'}, 'height': {'type': 'integer'}}}}}}

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, body, code=200):
                data = body if isinstance(body, bytes) else json.dumps(body).encode()
                self.send_response(code)
                self.send_header('Content-Length', str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                self.reply({'/openapi.json': {'paths': {'/api/remove': {'post': {}}}},
                            '/health': {'status': 'ok', 'model': 'withoutbg-demo'}, '/ready': {},
                            '/v1/models': {'data': [{'id': 'test-image'}, {'id': 'sd-cpp-local'}]},
                            '/sdapi/v1/sd-models': [{'title': 'dir/example.safetensors'}],
                            '/v1/models/lab/demo': manifest,
                            '/v1/generations/gen_1234': dict(id='gen_1234', model='lab/demo', status='complete',
                                outputs={'image': [dict(media_type='image/png', base64=encoded)]}),
                            '/sdapi/v1/options': {'sd_model_checkpoint': 'dir/example.safetensors', 'samples_format': 'png'}
                            }[self.path])

            def do_POST(self):
                calls.append((self.path, self.rfile.read(int(self.headers['Content-Length']))))
                if self.path == '/v1/generations':
                    return self.reply(dict(id='gen_1234', model='lab/demo', status='queued'),
                                      202 if self.headers.get('Prefer') == 'wait=120' else 400)
                self.reply({'/api/remove': alpha, '/v1/remove-background': alpha,
                            '/sdapi/v1/txt2img': {'images': [encoded]},
                            '/v1/images/generations': {'data': [{'b64_json': encoded}]}}[self.path])

        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.addCleanup(server.server_close)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        for family, path, extra in [('rembg', '/api/remove', {}), ('withoutbg', '/v1/remove-background', {}),
                                    ('localai', '/v1/images/generations', {'model': 'test-image'}),
                                    ('localai', '/v1/images/generations', {'model': 'sd-cpp-local'}),
                                    ('diffusers', '/v1/generations', {'pipeline': 'lab/demo'}),
                                    ('automatic1111', '/sdapi/v1/txt2img', {})]:
            tools = {family: server.server_port, **extra}
            receipt = configure(self.root, dict(operation='tools', confirmed=True, tools=tools), print)
            self.assertEqual(receipt['state'], 'ready')
            self.renderer = settings(self.root)
            with self.client() as c:
                models = c.get(BASE + '/models').json()['models']
                self.assertEqual([family], [item['family'] for item in models])
                self.assertNotIn('dir/', str(models))
                cutout = family in ('rembg', 'withoutbg')
                job = dict(id=ID, model=models[0]['id'], prompt='paint a prop', width=256, height=256,
                           references=[encoded] if cutout else [])
                self.assertEqual(c.post(BASE + '/jobs', json=dict(job, private=True)).status_code, 409)
                self.assertEqual(c.post(BASE + '/jobs', json=dict(job, count=2)).status_code, 400)
                self.assertEqual(c.post(BASE + '/jobs', json=dict(job, url='https://invalid')).status_code, 400)
                c.post(BASE + '/jobs', json=job).raise_for_status()
                result = self.wait(c)
                if family != 'automatic1111':
                    self.assertIsNone(result['seed'])
                self.assertEqual(c.post(BASE + '/jobs', json=job).json()['status'], 'completed')
                self.assertEqual(c.get(PATH + '/results/0').content, png(alpha=cutout))
                self.assertEqual(path, calls[-1][0])
                body = calls[-1][1]
                if cutout:
                    self.assertIn(png(), body)
                    self.assertNotIn(b'prompt\0private', body)
                    self.assertNotIn(b'paint a prop', body)
                elif family == 'diffusers':
                    self.assertEqual(json.loads(body), dict(model='lab/demo', task='text_to_image',
                        inputs={'prompt': 'paint a prop'}, output_format='image/png',
                        parameters={'width': 256, 'height': 256}, response_format='b64_json'))
                elif extra.get('model') == 'sd-cpp-local':
                    self.assertEqual(models[0]['name'], 'stable-diffusion.cpp')
                    self.assertEqual(json.loads(body), dict(prompt='paint a prop', n=1, size='256x256', output_format='png'))
                elif family == 'localai':
                    self.assertEqual(json.loads(body), dict(model='test-image', prompt='paint a prop', n=1,
                                                           size='256x256', response_format='b64_json'))
                else:
                    self.assertIs(json.loads(body)['save_images'], False)
                c.post(PATH + '/forget').raise_for_status()
        self.assertEqual(len(calls), 6)
        self.assertEqual(configure(self.root, dict(operation='off', confirmed=True), print)['state'], 'off')

    def test_diffusers_never_follows_urls_or_untrusted_generation_ids(self):
        calls = []
        response = dict(id='gen_123', model='demo', status='complete',
                        outputs={'image': [dict(media_type='image/png', url='https://invalid/image.png')]})
        def send(req):
            calls.append((req.method, req.url.path))
            return httpx.Response(200, json=response)
        with closing(LocalTools(*tool_settings(dict(diffusers=8000, pipeline='demo')))) as tool:
            tool.client.close()
            tool.client = httpx.Client(transport=httpx.MockTransport(send))
            for values in ({}, dict(model='other'), dict(id='gen_../test', status='queued')):
                response.update(values)
                with self.assertRaises(ImageError):
                    tool.render(dict(family='diffusers', weights='demo'), dict(prompt='test', width=256, height=256))
        self.assertEqual([('POST', '/v1/generations')] * 3, calls)

    def test_sd_server_blocks_embedded_arguments_before_dispatch(self):
        with closing(LocalTools(*tool_settings(dict(localai=1234, model='sd-cpp-local')))) as tool:
            with patch.object(tool, '_call') as send, self.assertRaisesRegex(ImageError, 'embedded'):
                tool.render(dict(family='localai'), dict(prompt='test <sd_cpp_extra_args>{}</sd_cpp_extra_args>'))
            send.assert_not_called()

    def test_no_download_redirect_cookie_or_uncertain_resubmission(self):
        calls = []
        def reply(req):
            self.assertNotIn('cookie', req.headers)
            calls.append(req.url.path)
            if req.url.path == '/v1/models':
                return httpx.Response(200, json={'data': [{'id': 'foo'}]}, headers={'Set-Cookie': 'key=test; Path=/'})
            return httpx.Response(200, json={'data': [{'url': 'https://invalid/result.png'}]})

        with closing(LocalTools(*tool_settings(dict(localai=8081, model='foo')))) as tool:
            tool.client.close()
            tool.client = httpx.Client(transport=httpx.MockTransport(reply))
            model = next(tool.models())
            with self.assertRaises(ImageError):
                tool.render(model, dict(prompt='test', width=256, height=256))
            self.assertEqual(['/v1/models', '/v1/images/generations'], calls)
            with patch.object(tool, 'render') as send, self.assertRaisesRegex(ImageError, 'interrupted'):
                with ImageJobs._render(None, dict(status='running'), {}, tool, lambda: None):
                    pass
            send.assert_not_called()
            tool.client.close()
            tool.client = httpx.Client(transport=httpx.MockTransport(lambda req: httpx.Response(
                302, headers={'Location': 'https://invalid/result.png'})))
            self.assertEqual([], list(tool.models()))

    @patch.dict('os.environ', {'GATEWAY_TOSHIV_ENABLED': '1', 'GATEWAY_TOSHIV_API_KEY': 'tsk_example'})
    def test_cloud_key_owner_consent_and_single_charge(self):
        route = BASE + '/cloud'
        job = dict(id=ID, provider='toshiv', consent=True, private=False, prompt='a kite', width=256, height=256)
        url = 'https://abcdefghijklmnopqrst.supabase.co/storage/v1/object/sign/generations/test.png?token=a.b.c'
        reply = dict(status='succeeded', model='toshiv-v1', width=256, height=256, credits_used=1, url=url)
        with self.client() as c, patch('v14.image_cloud._transfer') as send:
            catalog = c.get(BASE + '/models').json()
            self.assertIn('toshiv', catalog['cloudProfiles'])
            self.assertNotIn('toshiv', str(catalog['models']))
            self.assertNotIn('tsk_example', str(catalog))
            for invalid in (dict(private=True), dict(consent=False), dict(prompt=''), dict(width=1536),
                            dict(seed=True), dict(image='foo'), dict(url=url), dict(id='bad')):
                self.assertGreaterEqual(c.post(route, json=dict(job, **invalid)).status_code, 400)
            for header in ({'x-gateway-conversation-retention': 'none'}, {'x-nexus-local-only': '1'},
                           {'Tailscale-User-Login': 'reader@example.com'}):
                self.assertEqual(c.post(route, json=job, headers=header).status_code, 403)
            self.allowed = False
            self.assertEqual(c.post(route, json=job).status_code, 403)
            self.allowed = True
            with patch.dict('os.environ', {'GATEWAY_TOSHIV_ENABLED': '0'}):
                self.assertNotIn('toshiv', c.get(BASE + '/models').json().get('cloudProfiles', []))
                self.assertEqual(c.post(route, json=job).status_code, 409)
            send.assert_not_called()
            send.side_effect = [json.dumps(reply).encode(), png(note=True)]
            response = c.post('/v1' + route, json=job)
            self.assertEqual(response.content, png())
            self.assertEqual(response.headers['cache-control'], 'no-store')
            self.assertEqual(send.call_args_list[0].args[0], 'POST')
            self.assertEqual(send.call_args_list[0].kwargs['headers']['Authorization'], 'Bearer tsk_example')
            self.assertEqual(send.call_args_list[1].args[:2], ('GET', url))
            self.assertFalse(send.call_args_list[1].kwargs)
            self.assertEqual(c.post(route, json=job).status_code, 409)
            self.assertEqual(c.post(route, json=dict(job, id=ID + '2')).status_code, 429)
            self.assertEqual(send.call_count, 2)

    @patch.dict('os.environ', {'GATEWAY_REMOVALAI_ENABLED': '1', 'GATEWAY_REMOVALAI_API_KEY': 'test_secret'})
    def test_cloud_cutout_preview_is_metadata_free(self):
        job = dict(id=ID, provider='removalai', consent=True, private=False, image=base64.b64encode(png(note=True)).decode())
        with self.client() as c, patch('v14.image_cloud._transfer') as send:
            send.return_value = json.dumps(dict(base64=base64.b64encode(png(alpha=True, note=True)).decode())).encode()
            self.assertEqual(c.post(BASE + '/cloud', json=dict(job, image='bad')).status_code, 400)
            self.assertEqual(c.post(BASE + '/cloud', json=job).content, png(alpha=True))
            send.assert_called_once()
            self.assertEqual(send.call_args.kwargs['headers'], {'Rm-Token': 'test_secret'})
            self.assertEqual(send.call_args.kwargs['files']['image_file'][1], png())
            self.assertEqual(send.call_args.kwargs['data'], {'get_base64': '1'})

    @patch.dict('os.environ', {'GATEWAY_TOSHIV_ENABLED': '1', 'GATEWAY_TOSHIV_API_KEY': 'tsk_example'})
    def test_cloud_unsafe_signed_link_is_rejected_without_retry(self):
        job = dict(id=ID, provider='toshiv', consent=True, private=False, prompt='test', width=256, height=256)
        with self.client() as c, patch('v14.image_cloud._transfer') as send:
            send.return_value = json.dumps(dict(status='succeeded', model='toshiv-v1', width=256, height=256,
                credits_used=1, url='https://abcdefghijklmnopqrst.supabase.co@invalid/storage/v1/object/sign/generations/x?token=a')).encode()
            self.assertEqual(c.post(BASE + '/cloud', json=job).status_code, 502)
            self.assertEqual(c.post(BASE + '/cloud', json=job).status_code, 409)
            send.assert_called_once()

    def test_invalid_payloads_and_disabled_plugin(self):
        with self.client() as c:
            for bad in (dict(references=['https://invalid']), dict(width=255), dict(steps=True),
                        dict(count=10), dict(workflow={}), dict(mask='no source'), dict(negative=0)):
                self.assertEqual(c.post(BASE + '/jobs', json=dict(RAW, **bad)).status_code, 400, str(bad))
            self.assertEqual(c.post(BASE + '/jobs', json=dict(RAW, model='../bad')).status_code, 409)
            self.renderer = (8188, None)
            self.assertEqual(c.post(BASE + '/jobs', json=dict(RAW, private=True)).status_code, 409)
            self.renderer = None
            self.assertEqual(c.get(BASE + '/models').status_code, 409)
            self.assertEqual(c.post(BASE + '/jobs', json=RAW).status_code, 409)
        self.assertFalse(self.host.posts)
        with self.assertRaises(ImageError):
            png_pixels(png()[:-1])

    def test_no_shared_network_reader_or_cross_installation_mutations(self):
        with self.client(shared=True) as c:
            self.assertEqual(c.get(BASE + '/models').status_code, 403)
        with self.client() as c:
            self.assertEqual(c.get(BASE + '/models', headers={'Tailscale-User-Login': 'reader@example.com'}).status_code, 403)
            self.assertEqual(c.post(BASE + '/jobs', json=RAW, headers={
                'X-Gateway-Installation-ID': 'other', 'X-Gateway-Principal-ID': 'tailnet:owner'}).status_code, 409)
        grant = {'role': 'owner', 'repositories': '[]'}
        proxy_permission(PATH + '/results/0', 'GET', {}, grant)
        proxy_permission(BASE + '/jobs', 'POST', RAW, grant)
        proxy_permission(BASE + '/cloud', 'POST', RAW, grant)
        with self.assertRaises(ControlError):
            proxy_permission(BASE + '/cloud', 'POST', RAW, dict(grant, role='reader'))
        with self.assertRaises(ControlError):
            proxy_permission(PATH + '/preview', 'GET', {}, dict(grant, role='reader'))
        with self.assertRaises(ControlError):
            proxy_permission(BASE + '/setup', 'POST', {}, grant)

    def test_eta_needs_distinct_observed_samples(self):
        self.assertIsNone(sampler_eta(None, (0, 2)))
        self.assertIsNone(sampler_eta((0, 2), (1, 2)))
        self.assertIsNone(sampler_eta((0, 2), (0.01, 70)))
        self.assertEqual(sampler_eta((3, 10), (5, 40)), 4)

    def test_supervised_process_is_local_and_receives_no_gateway_tokens(self):
        folder = self.root / 'image-studio'
        (folder / 'ComfyUI_windows_portable' / 'ComfyUI').mkdir(parents=True)
        (folder / 'ComfyUI_windows_portable' / 'ComfyUI' / 'main.py').touch()
        supervisor = ImageWorker(self.root, None)
        with (patch('desktop.image_setup.sys.platform', 'win32'),
              patch('desktop.image_setup.subprocess.CREATE_NO_WINDOW', 0, create=True),
              patch('desktop.image_setup.subprocess.Popen') as run,
              patch('desktop.image_setup.socket.socket'), patch('desktop.image_setup.probe'),
              patch.dict('os.environ', {'GATEWAY_MANAGEMENT_TOKEN': 'diagnostic-sentinel'})):
            supervisor.update()
            run.assert_not_called()
            configure(self.root, dict(operation='managed', confirmed=True), print)
            supervisor.update()
            run.assert_called_once()
            command = run.call_args.args[0]
            self.assertEqual(command[command.index('--listen') + 1], '127.0.0.1')
            self.assertIn('--disable-all-custom-nodes', command)
            self.assertIn('--offline', command)
            self.assertNotIn('GATEWAY_MANAGEMENT_TOKEN', run.call_args.kwargs['env'])
            run.return_value.poll.return_value = None
            supervisor.update()
            run.assert_called_once()
            configure(self.root, dict(operation='off', confirmed=True), print)
            supervisor.update()
            run.return_value.terminate.assert_called_once()

    def test_renderer_resets_crash_budget_after_ten_minutes_and_ignores_port_collision(self):
        supervisor = ImageWorker(self.root, None)
        with (patch('desktop.image_setup.sys.platform', 'win32'),
              patch('desktop.image_setup.subprocess.CREATE_NO_WINDOW', 0, create=True),
              patch('desktop.image_setup.subprocess.Popen') as run,
              patch('desktop.image_setup.settings', return_value=(8198, self.root)),
              patch('desktop.image_setup.socket.socket') as socket,
              patch('desktop.image_setup.time.monotonic', return_value=10) as clock):
            bind = socket.return_value.__enter__.return_value.bind
            bind.side_effect = OSError('busy')
            supervisor.update()
            self.assertEqual(0, supervisor.attempts)
            run.assert_not_called()
            bind.side_effect = None
            run.return_value.poll.return_value = 1
            for step in (40, 70, 100):
                clock.return_value = step
                supervisor.update()
            self.assertEqual(3, supervisor.attempts)
            run.return_value.poll.return_value = None
            clock.return_value = 699
            supervisor.update()
            self.assertEqual(3, supervisor.attempts)
            clock.return_value = 700
            supervisor.update()
            self.assertEqual(0, supervisor.attempts)
            run.return_value.poll.return_value = 1
            supervisor.update()
            self.assertEqual(4, run.call_count)

    def test_interrupted_download_resumes_and_rechecks_the_entire_file(self):
        target = self.root / 'renderer.7z'
        partial = target.with_suffix('.partial')
        prefix = b'a' * MIB
        digest = hashlib.sha256(prefix + b'b').hexdigest()
        url = 'https://example.org/runtime'
        calls = []

        def interrupted():
            yield prefix
            raise httpx.ReadError('connection dropped')

        def fetch(request):
            calls.append(request.headers.get('range'))
            if len(calls) == 1:
                return httpx.Response(200, content=interrupted())
            return httpx.Response(206, content=b'b', headers={'Content-Range': f'bytes {MIB}-{MIB}/{MIB + 1}'})

        client = httpx.Client(transport=httpx.MockTransport(fetch))
        with patch('desktop.image_setup.httpx.Client', return_value=client), self.assertRaisesRegex(ValueError, 'resume'):
            verified_download(url, digest, target, lambda _: None)
        self.assertEqual(prefix, partial.read_bytes())
        self.assertFalse(target.exists())
        client = httpx.Client(transport=httpx.MockTransport(fetch))
        with patch('desktop.image_setup.httpx.Client', return_value=client):
            verified_download(url, digest, target, lambda _: None)
        self.assertEqual([None, f'bytes={MIB}-'], calls)
        self.assertEqual(prefix + b'b', target.read_bytes())
        self.assertFalse(partial.exists())

    def test_invalid_range_wrong_checksum_and_full_response_to_resume(self):
        target = self.root / 'renderer.7z'
        partial = target.with_suffix('.partial')
        digest = hashlib.sha256(b'package').hexdigest()
        partial.write_bytes(b'pack')

        def fetch(response):
            client = httpx.Client(transport=httpx.MockTransport(lambda req: response))
            with patch('desktop.image_setup.httpx.Client', return_value=client):
                verified_download('https://example.org/runtime', digest, target, lambda _: None)

        with self.assertRaisesRegex(ValueError, 'Invalid range'):
            fetch(httpx.Response(206, headers={'Content-Range': 'bytes 3-6/7'}, content=b'kage'))
        self.assertEqual(b'pack', partial.read_bytes())
        with self.assertRaisesRegex(ValueError, 'verification failed'):
            fetch(httpx.Response(206, headers={'Content-Range': 'bytes 4-6/7'}, content=b'bad'))
        self.assertFalse(target.exists())
        self.assertFalse(partial.exists())
        partial.write_bytes(b'obsolete')
        fetch(httpx.Response(200, content=b'package'))
        self.assertEqual(b'package', target.read_bytes())

    def test_setup_requires_local_confirmation_and_digest(self):
        self.assertIsNone(settings(self.root))
        self.assertEqual(dispatch(self.root, 'gateway-image-studio', dict(operation='status'), io.StringIO())['state'], 'off')
        for invalid in (dict(operation='install'), dict(operation='external', confirmed=True, url='https://example.org')):
            with self.assertRaises(ValueError):
                configure(self.root, invalid, print)
        with patch('desktop.image_setup.probe', return_value={}):
            configure(self.root, dict(operation='external', confirmed=True), print)
            self.assertEqual(settings(self.root), (8188, None))
            configure(self.root, dict(operation='off', confirmed=True), print)
        file = self.root / 'test.safetensors'
        file.write_bytes(b'prior')
        verified_download('https://unused', hashlib.sha256(b'prior').hexdigest(), file, print)
        with self.assertRaises(ValueError):
            verified_download('https://unused', '0' * 64, file, print)
        self.assertEqual(file.read_bytes(), b'prior')
