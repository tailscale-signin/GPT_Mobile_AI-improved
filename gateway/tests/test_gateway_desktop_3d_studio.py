"""3D Studio API, encrypted journal, dispatch, restart and signed proxy regression cases."""
import base64
from contextlib import contextmanager
import hashlib
import json
import os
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
import uuid
import zlib

from fastapi import FastAPI
from fastapi.testclient import TestClient
import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.control_server import ControlError, proxy_permission
from gateway_security import DeviceStore
from v14.config import Config
from v14.identity import Admission
from v14.image_comfy import ImageError, MIB, PNG
from v14.inference_scheduler import FairInferenceScheduler
from v14.mesh_comfy import SMOKE_PNG, ENCODERS, MASK, SHAPE, TEXTURE, WEIGHTS, MeshComfy, local_port, mesh_progress, valid_mesh_model, workflow
from v14.mesh_jobs import MeshJobs
from v14.mesh_routes import install_mesh_routes
from v14.service import LoadGuard, ServiceState

ROOT = '/gateway/3d'
JOBS = ROOT + '/jobs'
UID = '8fe31bd2-391a-4944-8875-023f051adc82'
JOB = JOBS + '/' + UID
FILE = JOB + '/artifacts/model.glb'
OWNER = {'Tailscale-User-Login': 'owner'}
OTHER = {'Tailscale-User-Login': 'second'}


def png():
    def chunk(key, data):
        return struct.pack('>I', len(data)) + key + data + struct.pack('>I', zlib.crc32(key + data))
    return (PNG + chunk(b'IHDR', struct.pack('>IIBBBBB', 2, 2, 8, 2, 0, 0, 0)) +
            chunk(b'IDAT', zlib.compress((b'\x00' + b'\x33\x44\x55' * 2) * 2)) + chunk(b'IEND', b''))


def model(edit=None):
    positions = struct.pack('<9f', 0, 0, 0, 1, 0, 0, 0, 1, 0)
    texcoords = struct.pack('<6f', 0, 0, 1, 0, 0, 1)
    body = positions + texcoords + png()
    body += bytes(-len(body) % 4)
    doc = dict(asset=dict(version='2.0'), buffers=[dict(byteLength=len(body))],
        bufferViews=[dict(buffer=0, byteLength=36), dict(buffer=0, byteOffset=36, byteLength=24),
                     dict(buffer=0, byteOffset=60, byteLength=len(png()))],
        accessors=[dict(bufferView=0, componentType=5126, count=3, type='VEC3'),
                   dict(bufferView=1, componentType=5126, count=3, type='VEC2')],
        meshes=[dict(primitives=[dict(attributes=dict(POSITION=0, TEXCOORD_0=1), material=0)])],
        nodes=[dict(mesh=0)], scenes=[dict(nodes=[0])], scene=0,
        materials=[dict(pbrMetallicRoughness=dict(baseColorTexture=dict(index=0)))],
        textures=[dict(source=0)], images=[dict(bufferView=2, mimeType='image/png')])
    if edit:
        edit(doc)
    header = json.dumps(doc).encode()
    header += b' ' * (-len(header) % 4)
    return struct.pack('<4sIII4s', b'glTF', 2, len(body) + len(header) + 28, len(header), b'JSON') + header + \
        struct.pack('<I4s', len(body), b'BIN\x00') + body


REQUEST = dict(id=UID, operation='generate', input=base64.b64encode(png()).decode('ascii'), faces=14000, seed=90)


class Backend:
    def __init__(self):
        self.weights = [WEIGHTS]
        self.ports = []
        self.argv = []
        self.gpu = 'Test GPU'
        self.version = 'test'
        self.uploads = []
        self.posts = []
        self.cancelled = []
        self.cancel_accepted = True
        self.lookup_status = 200
        self.lookups = []
        self.started = threading.Event()
        self.hold = self.lost = self.wrong_output = self.missing = False
        self.output = model()

    def dispatch(self, request):
        path = request.url.path
        self.ports.append(request.url.port)
        if path == '/system_stats':
            response = dict(system=dict(comfyui_version=self.version, argv=self.argv), devices=[dict(name=self.gpu, type='cuda', vram_free=9000 * MIB, vram_total=16000 * MIB)])
        elif path.startswith('/models/'):
            response = dict(diffusion_models=[] if self.missing else self.weights,
                            vae=[SHAPE, TEXTURE], background_removal=[MASK], clip_vision=[ENCODERS[0]])[path.split('/')[-1]]
        elif path.startswith('/object_info/'):
            response = {path.split('/')[-1]: {}}
        elif path == '/upload/image':
            self.uploads.append(request.read())
            name = request.read().split(b'filename="')[1].split(b'"')[0].decode()
            response = dict(type='input', subfolder='', name=name)
        elif path == '/prompt':
            payload = json.loads(request.read())
            self.posts.append(payload)
            self.started.set()
            if self.lost:
                raise httpx.ReadTimeout('test-only')
            response = dict(prompt_id=payload['prompt_id'])
        elif path.startswith('/history/'):
            uid = path.split('/')[-1]
            filename = ('nexus_' + uid + '_00001_.glb') if not self.wrong_output else 'nexus_other_00001_.glb'
            files = [dict(type='output', subfolder='', filename=filename)]
            response = {} if self.hold else {uid: dict(status=dict(status_str='success'), outputs={'save': {'3d': files}})}
        elif path.startswith('/api/jobs/') and path.endswith('/cancel'):
            self.cancelled.append(path)
            response = {} if self.cancel_accepted is None else {'cancelled': self.cancel_accepted}
        elif path.startswith('/api/jobs/') and request.method == 'GET':
            self.lookups.append(path)
            if self.lookup_status == 404:
                return httpx.Response(404, json={'error': 'Job not found'})
            response = {'status': 'running'}
        elif path == '/view':
            return httpx.Response(200, content=self.output)
        else:
            raise AssertionError(path)
        return httpx.Response(200, json=response)

    def client(self, port):
        class LocalMesh(MeshComfy):
            @contextmanager
            def observe(self, client_id):
                yield lambda _: None
        client = LocalMesh(port)
        client.client.close()
        client.client = httpx.Client(transport=httpx.MockTransport(self.dispatch), base_url=f'http://127.0.0.1:{port}')
        return client


class StudioTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=self.root / 'data' / 'jobs.sqlite',
            gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gateway-1'),
            selected_model_scheduler=FairInferenceScheduler())
        from v14.model_lifecycle import WorkloadResidency
        # The test backends do not own a GPU or a live ComfyUI process.
        self.released = []
        self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime, release_previous=self.released.append)
        self.backend = Backend()
        self.allowed = True
        self.rendered = []

    def render(self, source, operation, options, cancelled):
        self.rendered.append((source, operation, options))
        return png(), 'preview.png', 'image/png', dict(operation=operation, device='CPU', size=options['size'],
            samples=4, fallbackReason='No supported Cycles GPU found')

    def client(self, shared=False, peer='127.0.0.1'):
        app = FastAPI()
        config = Config(mode='open_network', management_token='local-control') if shared else Config(
            mode='trusted_proxy', trusted_users={name: dict(principalId=name, scopes=['chat', 'tools'] if
            name != 'limited' else ['chat']) for name in ('owner', 'second', 'limited')}).validate()
        app.add_middleware(LoadGuard, config=config, state=ServiceState())
        app.add_middleware(Admission, config=config, store=DeviceStore(self.root / 'auth.db'))
        def factory(runtime, check):
            return MeshJobs(runtime, check, adapter=self.backend.client, renderer=self.render)
        install_mesh_routes(app, self.runtime, lambda _: self.allowed, factory)
        return TestClient(app, base_url='http://127.0.0.1:8090', client=(peer, 1234),
                          headers={} if shared else OWNER)

    def wait(self, c, status='completed', path=JOB, headers=None, *, interval=.03):
        for _ in range(200):
            info = c.get(path, headers=headers).json()
            if info.get('status') == status:
                return info
            if info.get('status') in ('failed', 'completed', 'cancelled'):
                self.fail(str(info))
            time.sleep(interval)
        self.fail(str(info))

    def qualify(self, client):
        test = dict(id=str(uuid.uuid4()), operation='smoke')
        self.assertEqual(client.post(JOBS, json=test).status_code, 200)
        path = JOBS + '/' + test['id']
        self.wait(client, path=path)
        self.assertIn(SMOKE_PNG, self.backend.uploads[-1])
        self.assertEqual(self.backend.posts[-1]['prompt']['reduce']['inputs']['target_face_count'], 3000)
        self.assertEqual(self.backend.posts[-1]['prompt']['bake']['inputs']['texture_size'], 512)
        self.assertTrue(client.get(ROOT + '/models').json()['qualified'])
        self.assertEqual(client.post(path + '/forget').status_code, 200)
        self.backend.posts.clear()
        self.backend.uploads.clear()
        self.backend.started.clear()

    def test_managed_renderer_uses_image_studio_port_checks_identity_and_removes_only_own_inputs(self):
        config = self.root / 'data' / 'image-studio.json'
        config.parent.mkdir(exist_ok=True)
        config.write_text('{"mode":"managed"}')
        inputs = self.root / 'image-studio' / 'scratch' / 'input'
        inputs.mkdir(parents=True)
        other = inputs / f'nexus_{uuid.uuid4()}.png'
        other.write_bytes(b'other')
        upload = MeshComfy.upload
        def write_input(adapter, data, name):
            upload(adapter, data, name)
            (inputs / name).write_bytes(base64.b64decode(data))

        with patch.dict(os.environ, {'GATEWAY_DESKTOP_ROOT': str(self.root)}):
            os.environ.pop('NEXUS_COMFYUI_URL', None)
            self.assertEqual(8198, local_port())
            with self.client(shared=True, peer='192.168.1.19') as client, patch.object(MeshComfy, 'upload', write_input):
                self.assertFalse(client.get(ROOT + '/models').json()['comfyui'])
                self.assertEqual(409, client.post(JOBS, json=dict(id=UID, operation='smoke')).status_code)
                self.assertEqual([], self.backend.uploads)
                self.backend.argv = ['--offline', '--disable-metadata', '--input-directory', str(inputs)]
                self.qualify(client)
                client.post(JOBS, json=REQUEST).raise_for_status()
                self.assertEqual(WEIGHTS, self.wait(client)['model'])
                self.assertEqual({8198}, set(self.backend.ports))
                self.assertEqual([other], list(inputs.iterdir()))
                self.assertEqual(b'other', other.read_bytes())
                with patch.dict(os.environ, {'NEXUS_COMFYUI_URL': 'http://localhost:8188'}):
                    self.assertEqual(8188, local_port())
                    self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
                    self.assertEqual(409, client.post(JOBS, json=dict(REQUEST, id=str(uuid.uuid4()))).status_code)
                with patch.dict(os.environ, {'NEXUS_COMFYUI_URL': 'http://192.168.0.3:8198'}):
                    with self.assertRaises(ImageError):
                        local_port()
            config.write_text('{"mode":"external"}')
            self.assertEqual(8188, local_port())

    def test_image_then_3d_then_image_share_one_gpu_and_wait_for_memory(self):
        from test_gateway_desktop_image_studio import Backend as ImageBackend, RAW
        from v14.image_jobs import ImageJobs
        from v14.model_lifecycle import WorkloadResidency
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        host = ImageBackend()
        images = ImageJobs(self.runtime, lambda _: True, configuration=lambda: (8188, None), adapter=host.client)
        self.addCleanup(images.stop)
        def render():
            uid = str(uuid.uuid4())
            images.submit('owner', dict(RAW, id=uid))
            for _ in range(200):
                job = images.read('owner', uid)
                if job['status'] in ('completed', 'failed'):
                    break
                time.sleep(.025)
            self.assertEqual('completed', job['status'], job)
            self.assertEqual(('comfy', 8188, RAW['model']), gate.last)

        probes = []
        def backend(path, **kwargs):
            probes.append((path, gate.last, self.runtime.selected_model_scheduler.snapshot()['active']))
            if path == '/queue':
                return dict(queue_running=[], queue_pending=[])
            if path == '/free':
                self.assertEqual({'unload_models': True, 'free_memory': True}, kwargs['json'])
                return {}
            self.assertEqual('/system_stats', path)
            free = 15000 if probes[-2][0] == '/free' else 1000
            return dict(devices=[dict(vram_free=free, vram_total=16000)])

        with self.client() as client, patch('v14.image_comfy.Comfy') as comfy:
            comfy.return_value.call.side_effect = backend
            render()
            self.qualify(client)
            client.post(JOBS, json=REQUEST).raise_for_status()
            self.wait(client)
            render()
        self.assertEqual(['/queue', '/system_stats', '/free', '/system_stats'] * 2, [p[0] for p in probes])
        self.assertEqual([RAW['model'], WEIGHTS], [p[1][2] for p in probes if p[0] == '/free'])
        self.assertTrue(all(active == 0 for _, _, active in probes))
        self.assertEqual(2, len(host.posts))
        self.assertEqual(1, len(self.backend.posts))

    def test_image_shortcut_releases_idle_weights_before_upload_and_reconciles_same_id(self):
        from v14.model_lifecycle import WorkloadResidency
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        with self.client() as client, patch('v14.image_comfy.Comfy') as comfy:
            self.qualify(client)
            self.assertTrue(client.get(ROOT + '/models').json()['supportsIdleModelSwitch'])
            def memory(free):
                return dict(devices=[dict(vram_free=free, vram_total=16000)])
            def answer(path, **kwargs):
                self.assertFalse(self.backend.uploads)
                if path == '/queue':
                    return dict(queue_running=[], queue_pending=[])
                if path == '/free':
                    self.assertEqual({'unload_models': True, 'free_memory': True}, kwargs['json'])
                    return {}
                self.assertEqual('/system_stats', path)
                return memory(15000 if calls.call_args_list[-2].args[0] == '/free' else 1000)
            calls = comfy.return_value.call
            calls.side_effect = answer
            with gate.hold(('comfy', local_port(), 'image/checkpoint'), time.monotonic() + 5):
                pass
            calls.reset_mock()
            request = dict(REQUEST, unloadIdle=True, model=WEIGHTS, texture_size=2048)
            client.post(JOBS, json=request).raise_for_status()
            self.assertEqual(WEIGHTS, self.wait(client)['model'])
            client.post(JOBS, json=request).raise_for_status()
            self.assertEqual(['/queue', '/system_stats', '/free', '/system_stats'], [c.args[0] for c in calls.call_args_list])
            self.assertEqual(1, len(self.backend.uploads))
            self.assertEqual(1, len(self.backend.posts))
            graph = self.backend.posts[0]['prompt']
            self.assertEqual(WEIGHTS, graph['model']['inputs']['unet_name'])
            self.assertEqual(2048, graph['bake']['inputs']['texture_size'])

    def test_low_memory_smoke_waits_for_release_before_uploading(self):
        original = self.backend.dispatch
        calls = []
        def pressure(req):
            path = req.url.path
            if path == '/system_stats' and '/free' not in calls:
                info = original(req).json()
                info['devices'][0]['vram_free'] = 128 * MIB
                return httpx.Response(200, json=info)
            if req.method == 'POST':
                calls.append(path)
            if path == '/queue':
                return httpx.Response(200, json=dict(queue_running=[], queue_pending=[]))
            if path == '/free':
                return httpx.Response(200)
            return original(req)
        self.backend.dispatch = pressure
        with self.client() as client:
            self.assertTrue(client.get(ROOT + '/models').json()['supportsIdleModelSwitch'])
            request = dict(id=UID, operation='smoke', model=WEIGHTS, unloadIdle=True)
            client.post(JOBS, json=request).raise_for_status()
            self.assertEqual(WEIGHTS, self.wait(client)['model'])
            self.assertEqual(409, client.post(JOBS, json=dict(request, unloadIdle=False)).status_code)
        self.assertEqual(['/free', '/upload/image', '/prompt'], calls)

    def test_discovery_memory_drop_rechecks_before_sending_personal_png(self):
        with self.client() as client:
            self.qualify(client)
            original = self.backend.dispatch
            probes, posts = [], []

            def pressure(req):
                path = req.url.path
                if path == '/system_stats' and threading.current_thread().name == 'gateway-3d-studio':
                    probes.append(path)
                    if len(probes) > 1 and '/free' not in posts:
                        info = original(req).json()
                        info['devices'][0]['vram_free'] = 96 * MIB
                        return httpx.Response(200, json=info)
                if req.method == 'POST':
                    posts.append(path)
                if path == '/queue':
                    return httpx.Response(200, json=dict(queue_running=[], queue_pending=[]))
                if path == '/free':
                    return httpx.Response(200, json={})
                return original(req)

            self.backend.dispatch = pressure
            body = dict(REQUEST, unloadIdle=True, model=WEIGHTS)
            client.post(JOBS, json=body).raise_for_status()
            self.assertEqual(WEIGHTS, self.wait(client)['model'])
            self.assertEqual('completed', client.post(JOBS, json=body).json()['status'])
        self.assertEqual(['/free', '/upload/image', '/prompt'], posts)
        self.assertEqual(1, len(self.backend.posts))
        self.assertFalse(self.backend.cancelled)

    def test_cancelling_3d_while_chat_is_active_leaves_chat_resident(self):
        gate = self.runtime.gateway_workload_residency
        with self.client() as client, gate.hold(('text', 'running'), time.monotonic() + 3):
            self.released.clear()
            client.post(JOBS, json=dict(id=UID, operation='smoke', model=WEIGHTS, unloadIdle=True)).raise_for_status()
            for _ in range(100):
                if 'active model' in client.get(JOB).json()['message']:
                    break
                time.sleep(.01)
            self.assertIn('active model', client.get(JOB).json()['message'])
            client.post(JOB + '/cancel').raise_for_status()
            self.wait(client, 'cancelled')
            self.assertFalse(gate.waiters)
            self.assertEqual(('text', 'running'), gate.last)
        self.assertFalse(self.released)
        self.assertFalse(self.backend.uploads)
        self.assertFalse(self.backend.posts)

    def test_cancellation_while_gateway_paused_does_not_send_3d_work_on_resume(self):
        self.runtime.gateway_draining = True
        with self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke', model=WEIGHTS, unloadIdle=True)).raise_for_status()
            for _ in range(100):
                job = client.get(JOB).json()
                if job['status'] != 'queued' or 'resume' in job['message']:
                    break
                time.sleep(.01)
            self.assertEqual('queued', job['status'], job)
            self.assertIn('resume', job['message'])
            client.post(JOB + '/cancel').raise_for_status()
            self.wait(client, 'cancelled')
            self.runtime.gateway_draining = False
        self.assertFalse(self.backend.uploads)
        self.assertFalse(self.backend.posts)

    def test_renderer_change_in_gpu_queue_blocks_upload_and_eviction(self):
        gate = self.runtime.gateway_workload_residency
        with self.client() as client:
            self.qualify(client)
            with gate.hold(('text', 'running'), time.monotonic() + 2):
                self.released.clear()
                client.post(JOBS, json=REQUEST).raise_for_status()
                for _ in range(200):
                    if gate.waiters:
                        break
                    time.sleep(.005)
                self.assertTrue(gate.waiters)
                change = patch.dict(os.environ, {'NEXUS_COMFYUI_URL': 'http://localhost:8199'})
                change.start()
                self.addCleanup(change.stop)
            self.assertIn('server changed', self.wait(client, 'failed')['message'])
            self.assertFalse(self.backend.uploads)
            self.assertFalse(self.backend.posts)
            self.assertFalse(self.released)

    def test_open_network_nested_models_have_independent_proofs_and_exact_job_identity(self):
        chosen = r'Z\TRELLIS.2\FP8 [new].safetensors'
        others = [f'pack{i}/trellis_2.safetensors' for i in range(40)]
        self.backend.weights += others + [chosen, chosen, 'sdxl.safetensors', r'..\trellis_2.safetensors']
        def catalog(client):
            return {row['id']: row['ready'] for row in client.get(ROOT + '/models').json()['models']
                    if row['id'] != 'blender'}

        with self.client(shared=True, peer='192.168.1.15') as client:
            self.qualify(client)
            self.assertEqual(catalog(client), {WEIGHTS: True, chosen: False, **dict.fromkeys(others, False)})
            request = dict(REQUEST, model=chosen)
            self.assertEqual(client.post(JOBS, json=request).status_code, 409)
            self.assertFalse(self.backend.uploads)
            test = dict(id=str(uuid.uuid4()), operation='smoke', model=chosen)
            client.post(JOBS, json=test).raise_for_status()
            self.assertEqual(self.wait(client, path=JOBS + '/' + test['id'])['model'], chosen)
            self.assertEqual(self.backend.posts[-1]['prompt']['model']['inputs']['unet_name'], chosen)
            self.assertIn(SMOKE_PNG, self.backend.uploads[-1])
            self.assertEqual(self.released, [('comfy', local_port(), WEIGHTS)])
        with self.client(shared=True, peer='::ffff:192.168.1.15') as client:
            self.assertEqual({k for k, ready in catalog(client).items() if ready}, {WEIGHTS, chosen})
            client.post(JOBS, json=request).raise_for_status()
            self.assertEqual(self.wait(client)['model'], chosen)
            self.assertEqual(self.backend.posts[-1]['prompt']['model']['inputs']['unet_name'], chosen)
            self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 409)
            self.backend.weights = [WEIGHTS]
            self.assertEqual(catalog(client), {WEIGHTS: True})
            self.assertEqual(client.post(JOBS, json=dict(request, id=str(uuid.uuid4()))).status_code, 409)
            self.assertEqual(len(self.backend.uploads), 2)
        with self.client(shared=True, peer='192.168.1.16') as other:
            self.assertEqual(other.get(JOB).status_code, 404)
            self.assertEqual(other.get(FILE).status_code, 404)

    def test_gpu_test_required_before_upload_and_bound_to_setup(self):
        test = dict(id=UID, operation='smoke')
        with self.client() as client:
            models = client.get(ROOT + '/models').json()
            self.assertIn('smoke', models['operations'])
            self.assertNotIn('generate', models['operations'])
            self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 409)
            for bad in (dict(test, input=REQUEST['input']), dict(test, seed=2), dict(test, options={'faces': 8})):
                self.assertEqual(client.post(JOBS, json=bad).status_code, 400)
            self.assertFalse(self.backend.uploads)
            self.qualify(client)
        with self.client() as client:
            self.assertIn('generate', client.get(ROOT + '/models').json()['operations'])
            self.backend.gpu = 'New GPU'
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
            self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 409)
            self.backend.gpu = 'Test GPU'
            self.backend.version = 'changed'
            self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 409)
            self.assertFalse(self.backend.uploads)
            self.backend.version = 'test'
            self.backend.output = b'bad GLB'
            self.assertEqual(client.post(JOBS, json=test).status_code, 200)
            self.wait(client, 'failed')
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
            self.assertEqual(client.post(JOBS, json=test).json()['status'], 'failed')
            self.assertEqual(len(self.backend.posts), 1)

    def test_sample_needs_visible_textured_geometry_and_never_recancels_finished_prompt(self):
        self.backend.cancel_accepted = False
        broken = [
            lambda doc: doc['meshes'][0]['primitives'][0].pop('material'),
            lambda doc: doc['meshes'][0]['primitives'][0]['attributes'].pop('TEXCOORD_0'),
            lambda doc: doc['materials'][0]['pbrMetallicRoughness']['baseColorTexture'].update(index=-1),
            lambda doc: doc['textures'][0].update(source=5),
            lambda doc: doc['scenes'][0].update(nodes=[]),
        ]
        with self.client() as client:
            for mutate in broken:
                uid = str(uuid.uuid4())
                self.backend.output = model(mutate)
                client.post(JOBS, json=dict(id=uid, operation='smoke')).raise_for_status()
                failed = self.wait(client, 'failed', JOBS + '/' + uid)
                self.assertIn('base colour', failed['message'])
                self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
            self.assertEqual(self.backend.cancelled, [])
            self.backend.output = model()
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertEqual(self.wait(client)['metadata']['baseColorMaps'], 1)
            self.assertTrue(client.get(ROOT + '/models').json()['qualified'])

    def test_local_gpu_proof_requires_android_readable_maps_and_a_static_mesh(self):
        invalid = {
            'normal UV set': lambda d: d['materials'][0].update(normalTexture=dict(index=0, texCoord=1)),
            'missing AO': lambda d: d['materials'][0].update(occlusionTexture=dict(index=1)),
            'texture transform': lambda d: d['materials'][0]['pbrMetallicRoughness'].update(
                metallicRoughnessTexture=dict(index=0, extensions={'KHR_texture_transform': {}})),
            'wrong embedded MIME': lambda d: d['images'][0].update(mimeType='image/jpeg'),
            'unknown required extension': lambda d: d.update(extensionsRequired=['KHR_draco_mesh_compression']),
            'skin': lambda d: d.update(skins=[{}]),
            'morph target': lambda d: d['meshes'][0]['primitives'][0].update(targets=[{}]),
            'dangling sampler': lambda d: d['textures'][0].update(sampler=0),
            'dangling texture': lambda d: d['textures'].append(dict(source=2)),
            'excessive sample textures': lambda d: d.update(textures=d['textures'] * 17),
        }
        with self.client() as client:
            for reason, mutate in invalid.items():
                with self.subTest(reason=reason):
                    uid = str(uuid.uuid4())
                    self.backend.output = model(mutate)
                    client.post(JOBS, json=dict(id=uid, operation='smoke')).raise_for_status()
                    row = self.wait(client, 'failed', JOBS + '/' + uid)
                    self.assertEqual(row['artifacts'], [])
                    self.assertNotIn('generate', client.get(ROOT + '/models').json()['operations'])
                    self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 409)
            self.assertEqual(len(self.backend.uploads), len(invalid))
            self.assertTrue(all(SMOKE_PNG in entry for entry in self.backend.uploads))

            def mapped(doc):
                doc['materials'][0].update(normalTexture=dict(index=0), occlusionTexture=dict(index=0))
                doc['materials'][0]['pbrMetallicRoughness']['metallicRoughnessTexture'] = dict(index=0)
                doc['textures'][0].update(sampler=0)
                doc['samplers'] = [dict(wrapS=33071, wrapT=10497)]

            self.backend.output = model(mapped)
            self.qualify(client)

    def test_invalid_vertex_streams_cannot_qualify_the_gpu_or_publish_a_model(self):
        # Recreate a backend that returned a complete GLB with unreadable vertex data.
        # Android reads the last coordinate too, even while only inspecting the file.
        def replace_value(data, offset, value):
            glb = bytearray(data)
            binary = 28 + struct.unpack_from('<I', glb, 12)[0]
            struct.pack_into('<f', glb, binary + offset, value)
            return bytes(glb)

        bad_uv = replace_value(model(), 36 + 20, float('nan'))
        colours = model(lambda d: d['meshes'][0]['primitives'][0]['attributes'].update(COLOR_0=0))
        damaged = {
            'nonfinite UV': bad_uv,
            'VEC2 normal': model(lambda d: d['meshes'][0]['primitives'][0]['attributes'].update(NORMAL=1)),
            'VEC2 colour': model(lambda d: d['meshes'][0]['primitives'][0]['attributes'].update(COLOR_0=1)),
            'normalized position': model(lambda d: d['accessors'][0].update(normalized=True)),
            'out of range colour': replace_value(colours, 12, 1.5),
        }
        with self.client() as client:
            for name, content in damaged.items():
                with self.subTest(stream=name):
                    self.backend.output = content
                    uid = str(uuid.uuid4())
                    client.post(JOBS, json=dict(id=uid, operation='smoke')).raise_for_status()
                    path = JOBS + '/' + uid
                    self.assertEqual(self.wait(client, 'failed', path)['artifacts'], [])
                    self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
                    self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 409)
            # The unchanged fixture values lie in [0, 1] and remain valid as RGB.
            self.backend.output = colours
            self.qualify(client)
            self.backend.output = bad_uv
            client.post(JOBS, json=REQUEST).raise_for_status()
            self.assertEqual(self.wait(client, 'failed')['artifacts'], [])
            self.assertEqual(client.get(FILE).status_code, 404)
            self.assertEqual(self.backend.cancelled, [])

    def test_disconnected_gpu_during_discovery_leaves_blender_available(self):
        original = self.backend.dispatch
        calls = []
        def unplug(request):
            if request.url.path == '/system_stats':
                calls.append(True)
                if len(calls) == 2:
                    return httpx.Response(200, json=dict(devices=[]))
            return original(request)

        with self.client() as client, patch.object(self.backend, 'dispatch', unplug), \
                patch('v14.mesh_blender.blender_available', return_value=True):
            result = client.get(ROOT + '/models')
            self.assertEqual(result.status_code, 200)
            self.assertIn('render', result.json()['operations'])
            self.assertNotIn('generate', result.json()['operations'])
            self.assertNotIn('smoke', result.json()['operations'])
            self.assertIn('GPU changed', result.json()['models'][0]['message'])

    def test_owner_revocation_stops_active_prompt_and_does_not_expose_a_file(self):
        self.backend.hold = True
        with self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertTrue(self.backend.started.wait(5))
            self.allowed = False
            self.assertEqual(client.get(JOB).status_code, 403)
            for _ in range(150):
                if self.backend.cancelled:
                    break
                time.sleep(.03)
            self.assertEqual(self.backend.cancelled, ['/api/jobs/' + self.backend.posts[0]['prompt_id'] + '/cancel'])
            self.allowed = True
            self.assertEqual(self.wait(client, 'failed')['artifacts'], [])
            self.assertEqual(client.get(FILE).status_code, 404)
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])

    def test_cancel_declined_must_not_report_cancelled(self):
        self.backend.cancel_accepted = False
        self.backend.hold = True
        with self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertTrue(self.backend.started.wait(5))
            client.post(JOB + '/cancel').raise_for_status()
            self.assertIn('could not be confirmed', self.wait(client, 'failed')['message'])
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])

    def test_empty_cancellation_receipt_never_claims_success(self):
        self.backend.cancel_accepted = None
        self.backend.hold = True
        with self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertTrue(self.backend.started.wait(5))
            client.post(JOB + '/cancel').raise_for_status()
            self.assertIn('could not be confirmed', self.wait(client, 'failed')['message'])
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])

    def test_retest_during_worker_discovery_blocks_personal_upload(self):
        # Pause the worker after it has passed the gate, before any upload.
        paused, resume = threading.Event(), threading.Event()
        original = MeshComfy.discover
        def discover(adapter):
            result = original(adapter)
            if threading.current_thread().name == 'gateway-3d-studio' and not paused.is_set():
                paused.set()
                resume.wait(5)
            return result

        with self.client() as client:
            self.qualify(client)
            with patch.object(MeshComfy, 'discover', discover):
                try:
                    client.post(JOBS, json=REQUEST).raise_for_status()
                    self.assertTrue(paused.wait(5))
                    uid = str(uuid.uuid4())
                    client.post(JOBS, headers=OTHER, json=dict(id=uid, operation='smoke')).raise_for_status()
                    self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
                finally:
                    resume.set()
                self.assertIn('local GPU test', self.wait(client, 'failed')['message'])
                self.assertEqual(self.wait(client, path=JOBS + '/' + uid, headers=OTHER)['operation'], 'smoke')
            self.assertEqual(len(self.backend.uploads), 1)
            self.assertIn(SMOKE_PNG, self.backend.uploads[0])
            self.assertEqual(len(self.backend.posts), 1)

    def test_gpu_retest_cancellation_closes_gate_without_affecting_blender(self):
        with self.client() as client:
            self.qualify(client)
            self.backend.hold = True
            test = dict(id=UID, operation='smoke')
            self.assertEqual(client.post(JOBS, json=test).status_code, 200)
            self.assertTrue(self.backend.started.wait(5))
            self.assertEqual(client.post(JOBS, json=dict(test, id=str(uuid.uuid4()))).status_code, 409)
            self.assertEqual(client.post(JOB + '/cancel').status_code, 200)
            self.wait(client, 'cancelled')
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
            self.assertEqual(client.post(JOBS, json=dict(REQUEST, id=str(uuid.uuid4()))).status_code, 409)
            self.assertEqual(len(self.backend.uploads), 1)
            self.assertEqual(len(self.backend.cancelled), 1)
            render = dict(id=str(uuid.uuid4()), operation='render', input=base64.b64encode(model()).decode())
            self.assertEqual(client.post(JOBS, json=render).status_code, 200)
            self.wait(client, path=JOBS + '/' + render['id'])

    def test_gpu_change_while_waiting_does_not_upload_user_image(self):
        with self.client() as client:
            self.qualify(client)
            original = MeshComfy.generate
            def switch_gpu(adapter, *args):
                self.backend.gpu = 'Changed after admission'
                return original(adapter, *args)
            with patch.object(MeshComfy, 'generate', switch_gpu):
                self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 200)
                self.wait(client, 'failed')
            self.assertEqual(self.backend.uploads, [])

    def test_gpu_test_resumes_without_resubmitting(self):
        self.backend.hold = True
        test = dict(id=UID, operation='smoke')
        with self.client() as client:
            self.assertEqual(client.post(JOBS, json=test).status_code, 200)
            self.assertTrue(self.backend.started.wait(5))
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
        self.backend.hold = False
        with self.client() as client:
            self.wait(client)
            self.assertTrue(client.get(ROOT + '/models').json()['qualified'])
            self.assertEqual(client.get(FILE).content, model())
            self.assertEqual(len(self.backend.posts), 1)

    def test_restart_lost_prompt_releases_slot_without_repeat_or_false_gpu_pass(self):
        self.backend.hold = True
        with self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertTrue(self.backend.started.wait(5))
        self.backend.lookup_status = 404
        with self.client() as client:
            self.assertIn('no longer has this job', self.wait(client, 'failed')['message'])
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
            uid = str(uuid.uuid4())
            body = dict(id=uid, operation='render', input=base64.b64encode(model()).decode())
            client.post(JOBS, json=body).raise_for_status()
            self.wait(client, path=JOBS + '/' + uid)
        self.assertEqual(self.backend.lookups, ['/api/jobs/' + self.backend.posts[0]['prompt_id']] * 2)
        self.assertEqual(self.backend.cancelled, [])
        self.assertEqual(len(self.backend.posts), 1)
        self.assertEqual(len(self.backend.uploads), 1)

    def test_restart_unsupported_per_job_api_does_not_invalidate_history(self):
        adapter = self.backend.client(8188)
        try:
            @contextmanager
            def missing_endpoint(*args):
                yield httpx.Response(404, text='Not Found')
            with patch.object(adapter.client, 'stream', missing_endpoint):
                self.assertFalse(adapter.missing_prompt(UID))
        finally:
            adapter.close()

    def test_owned_generation_and_duplicate_receipt_after_restart(self):
        self.backend.lost = True
        with self.client() as client:
            self.qualify(client)
            self.assertTrue(client.get('/v1' + ROOT + '/models').json()['comfyui'])
            self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 200)
            status = self.wait(client)
            self.assertEqual(status['metadata']['triangles'], 1)
            self.assertEqual(status['device'], 'Test GPU')
            self.assertEqual(status['metadata']['device'], 'Test GPU')
            self.assertEqual(status['artifacts'][0]['sha256'], hashlib.sha256(model()).hexdigest())
            self.assertEqual(client.get(FILE).content, model())
            self.assertEqual(client.get(JOBS, headers=OTHER).json(), {'jobs': []})
            self.assertEqual(client.get(FILE, headers=OTHER).status_code, 404)
            self.assertEqual(client.post(JOB + '/cancel', headers=OTHER).status_code, 404)
            self.assertEqual(client.post(JOBS, json=dict(REQUEST, seed=20)).status_code, 409)
            graph = self.backend.posts[0]['prompt']
            self.assertEqual(graph['reduce']['inputs']['target_face_count'], 14000)
            self.assertEqual(graph['shape']['inputs']['seed'], 90)
            self.assertEqual(graph['save']['class_type'], 'SaveGLB')
            self.assertEqual(graph['shape_stage']['inputs']['voxel'], ['voxel', 0])
            self.assertEqual(graph['remesh']['inputs']['sign_mode.qef'], False)
            self.assertNotIn('Trellis2UpsampleStage', [v['class_type'] for v in graph.values()])
            self.assertNotIn('http:', json.dumps(graph))
        data = MeshJobs.path(self.runtime).read_bytes()
        self.assertNotIn(model(), data)
        self.assertNotIn(UID.encode(), data)
        with self.client() as client:
            self.assertEqual(client.post(JOBS, json=REQUEST).json()['status'], 'completed')
            self.assertEqual(client.get(FILE).content, model())
            self.assertEqual(client.post(JOB + '/forget').json(), {'forgotten': True})
            self.assertEqual(client.get(JOB).status_code, 404)
        self.assertEqual(len(self.backend.posts), 1)

    def test_reconnect_to_running_id_then_cancel_by_prompt(self):
        with self.client() as client:
            self.qualify(client)
            self.backend.hold = True
            self.assertEqual(client.post(JOBS, json=REQUEST).status_code, 200)
            self.assertTrue(self.backend.started.wait(5))
        self.assertEqual(self.backend.cancelled, [])
        with self.client() as client:
            self.assertEqual(client.get(JOB).json()['status'], 'running')
            client.post(JOB + '/cancel')
            self.wait(client, 'cancelled')
            self.assertEqual(client.get(FILE).status_code, 404)
        self.assertEqual(len(self.backend.posts), 1)
        self.assertEqual(self.backend.cancelled, ['/api/jobs/' + self.backend.posts[0]['prompt_id'] + '/cancel'])

    def test_disk_full_during_render_receipt_pauses_and_recovers_without_replay(self):
        started, release, blocked, restored = (threading.Event() for _ in range(4))
        render, save = self.render, MeshJobs._save
        body = dict(id=UID, operation='render', input=base64.b64encode(model()).decode())
        next_id = str(uuid.uuid4())

        def held_render(*args):
            started.set()
            self.assertTrue(release.wait(5))
            return render(*args)

        def disk_full(service, job, data=None):
            if job['id'] == UID and job['status'] in ('completed', 'failed') and not restored.is_set():
                if job['status'] == 'failed':
                    blocked.set()
                raise sqlite3.OperationalError('private database path')
            save(service, job, data)

        self.render = held_render
        with patch.object(MeshJobs, '_save', disk_full), self.client() as client:
            client.post(JOBS, json=body).raise_for_status()
            self.assertTrue(started.wait(5))
            client.post(JOBS, json=dict(body, id=next_id)).raise_for_status()
            release.set()
            self.assertTrue(blocked.wait(5))
            paused = client.get(JOB).json()
            self.assertIn('queue paused', paused['message'])
            self.assertEqual(paused['artifacts'], [])
            self.assertEqual(client.get(JOB + '/artifacts/preview.png').status_code, 404)
            self.assertEqual(client.post(JOBS, json=body).json(), paused)
            self.assertEqual(client.get(JOBS, headers=OTHER).json(), {'jobs': []})
            denied = client.post(JOBS, json=dict(body, id=str(uuid.uuid4())))
            self.assertEqual(denied.status_code, 503)
            self.assertEqual(denied.json()['error']['code'], 'MESH_STORAGE_UNAVAILABLE')
            self.assertEqual(len(self.rendered), 1)
            restored.set()
            failed = self.wait(client, 'failed')
            self.assertIn('Check free space', failed['message'])
            self.assertNotIn('private database path', str(failed))
            self.assertEqual(failed['artifacts'], [])
            self.wait(client, path=JOBS + '/' + next_id)
        with self.client() as client:
            self.assertEqual(client.post(JOBS, json=body).json(), failed)
            self.assertEqual(client.get(JOBS + '/' + next_id + '/artifacts/preview.png').content, png())
        self.assertEqual(len(self.rendered), 2)

    def test_disk_full_during_cancel_retries_only_the_receipt(self):
        self.backend.hold = True
        blocked, restored = threading.Event(), threading.Event()
        save = MeshJobs._save

        def disk_full(service, job, data=None):
            if job['status'] == 'cancelled' and not restored.is_set():
                blocked.set()
                raise sqlite3.OperationalError('database or disk is full')
            save(service, job, data)

        with patch.object(MeshJobs, '_save', disk_full), self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertTrue(self.backend.started.wait(5))
            client.post(JOB + '/cancel').raise_for_status()
            self.assertTrue(blocked.wait(5))
            self.assertIn('queue paused', client.get(JOB).json()['message'])
            restored.set()
            self.assertEqual(self.wait(client, 'cancelled')['artifacts'], [])
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
        self.assertEqual(len(self.backend.posts), 1)
        self.assertEqual(self.backend.cancelled, ['/api/jobs/' + self.backend.posts[0]['prompt_id'] + '/cancel'])

    def _restart_with_lost_stop_receipt(self, *, revoke):
        blocked = threading.Event()
        save = MeshJobs._save

        def disk_full(service, job, data=None):
            if job['status'] in ('cancelled', 'failed'):
                blocked.set()
                raise sqlite3.OperationalError('database or disk is full')
            save(service, job, data)

        self.backend.hold = True
        with patch.object(MeshJobs, '_save', disk_full), self.client() as client:
            client.post(JOBS, json=dict(id=UID, operation='smoke')).raise_for_status()
            self.assertTrue(self.backend.started.wait(5))
            if revoke:
                self.allowed = False
            else:
                client.post(JOB + '/cancel').raise_for_status()
            self.assertTrue(blocked.wait(5))
            self.assertEqual(len(self.backend.cancelled), 1)

        # The backend now exposes a late success. Neither a second cancellation
        # nor a new GPU qualification is valid without a confirmed receipt.
        self.allowed = True
        self.backend.hold = False
        with self.client() as client:
            failed = self.wait(client, 'failed')
            self.assertIn('restarted before confirming', failed['message'])
            self.assertEqual(failed['artifacts'], [])
            self.assertEqual(client.get(FILE).status_code, 404)
            self.assertFalse(client.get(ROOT + '/models').json()['qualified'])
            next_id = str(uuid.uuid4())
            body = dict(id=next_id, operation='render', input=base64.b64encode(model()).decode())
            client.post(JOBS, json=body).raise_for_status()
            self.wait(client, path=JOBS + '/' + next_id)
        self.assertEqual(len(self.backend.posts), 1)
        self.assertEqual(self.backend.cancelled, ['/api/jobs/' + self.backend.posts[0]['prompt_id'] + '/cancel'])

    def test_restart_during_disk_full_never_replays_user_cancellation(self):
        self._restart_with_lost_stop_receipt(revoke=False)

    def test_restart_during_disk_full_cannot_publish_after_revocation(self):
        self._restart_with_lost_stop_receipt(revoke=True)

    def test_cancel_turntable_with_packed_frames_never_releases_an_archive(self):
        from test_mesh_blender import tetrahedron
        from v14 import mesh_blender
        self.render = mesh_blender.process_glb
        packed, resume = threading.Event(), threading.Event()

        def rendering(executable, root, cancelled, *, poll_progress):
            (root / 'frames.done').write_bytes(bytes([3]))
            poll_progress()
            packed.set()
            resume.wait(5)
            return 0

        with patch.object(mesh_blender, '_executable', return_value='blender'), \
                patch.object(mesh_blender, '_run', side_effect=rendering) as run, self.client() as client:
            body = dict(id=UID, operation='turntable', input=base64.b64encode(tetrahedron()).decode(),
                        options=dict(size=128, samples=1, frames=8, device='cpu'))
            self.assertEqual(client.post(JOBS, json=body).status_code, 200)
            try:
                self.assertTrue(packed.wait(5))
                active = client.get(JOB).json()
                self.assertEqual(active['status'], 'running')
                self.assertIn('3 of 8 frames packed', active['message'])
                self.assertTrue(10 < active['progress'] < 100)
                self.assertEqual(client.post(JOB + '/cancel').status_code, 200)
            finally:
                resume.set()
            stopped = self.wait(client, 'cancelled')
            self.assertEqual(stopped['progress'], active['progress'])
            self.assertFalse(stopped['artifacts'])
            self.assertEqual(client.get(JOB + '/artifacts/turntable.zip').status_code, 404)
            run.assert_called_once()
            self.assertFalse(run.call_args.args[1].exists())

    def test_blender_job_and_queue_cancellation(self):
        with self.client() as client:
            self.qualify(client)
            self.backend.hold = True
            body = dict(id=UID, operation='render', input=base64.b64encode(model()).decode(), options=dict(size=128))
            self.assertEqual(client.post(JOBS, json=body).status_code, 200)
            completed = self.wait(client)
            self.assertIn('Cycles · CPU · 128 px', completed['message'])
            self.assertIn('No supported Cycles GPU found', completed['message'])
            self.assertEqual(client.get(JOB + '/artifacts/preview.png').content, png())
            self.assertEqual(self.rendered[0][2]['size'], 128)
            client.post(JOBS, json=dict(REQUEST, id=str(uuid.uuid4())))
            self.assertTrue(self.backend.started.wait(5))
            uid = str(uuid.uuid4())
            self.assertEqual(client.post(JOBS, json=dict(body, id=uid)).status_code, 200)
            self.assertEqual(client.post(JOBS + '/' + uid + '/cancel').json()['status'], 'cancelled')
            self.assertEqual(len(self.rendered), 1)

    def test_no_cloud_no_unknown_files_no_untrusted_operations(self):
        with self.client() as client:
            self.backend.missing = True
            self.assertFalse(client.get(ROOT + '/models').json()['comfyui'])
            for body in (dict(REQUEST, workflow={}), dict(REQUEST, texture_size=8192), dict(REQUEST, operation='shell'),
                         dict(REQUEST, faces=True), dict(REQUEST, input='incomplete'), dict(REQUEST, operation='render')):
                self.assertEqual(client.post(JOBS, json=body).status_code, 400)
            self.assertEqual(client.post(JOBS, json=REQUEST, headers={'X-Gateway-Conversation-Retention': 'none'}).status_code, 409)
            self.assertEqual(client.get(JOBS, headers={'Tailscale-User-Login': 'limited'}).status_code, 403)
            self.assertEqual(client.post(JOBS, json=REQUEST, headers={'X-Gateway-Installation-Id': 'mismatched',
                             'X-Gateway-Principal-Id': 'tailnet:owner'}).status_code, 409)
            self.assertEqual(self.backend.posts, [])
            self.backend.missing = False
            self.qualify(client)
            self.backend.wrong_output = True
            client.post(JOBS, json=REQUEST)
            self.wait(client, 'failed')
            self.assertEqual(client.get(FILE).status_code, 404)
        with patch.dict(os.environ, {'NEXUS_COMFYUI_URL': 'https://renderer.invalid:8188'}):
            with self.assertRaises(ImageError):
                local_port()

    def test_proxy_and_local_manager_are_scoped(self):
        for path, verb in ((JOBS, 'POST'), (FILE, 'GET'), (JOBS, 'GET'), (JOB + '/forget', 'POST')):
            proxy_permission(path, verb, {}, {'role': 'owner', 'repositories': '[]'})
            with self.assertRaises(ControlError):
                proxy_permission(path, verb, {}, {'role': 'guest', 'repositories': '[]'})
        for path in (JOB + '/artifacts/../name', JOB + '/artifacts/a%2Fb', JOB + '/other'):
            with self.assertRaises(ControlError):
                proxy_permission(path, 'GET', {}, {'role': 'owner', 'repositories': '[]'})
        with self.client(shared=True) as client:
            self.assertEqual(client.get(JOBS).status_code, 200)  # Explicit Open Network access
            self.assertEqual(client.get(JOBS, headers={'X-Gateway-Management': 'wrong'}).status_code, 401)
            self.assertEqual(client.get(JOBS, headers={'X-Gateway-Management': 'local-control'}).status_code, 200)

    def test_inline_progress_only_advances_from_owned_model_and_material_nodes(self):
        for node, expected in [('model', 'Loading the selected 3D model'), ('mask', 'Separating the subject'),
                               ('conditioning', 'Reading the image'), ('bake', 'Baking textures'),
                               ('save', 'Exporting GLB')]:
            frame = json.dumps(dict(type='executing', data=dict(prompt_id=UID, node=node)))
            self.assertIsNone(mesh_progress(frame, 'other'))
            self.assertEqual(expected, mesh_progress(frame, UID)[1])
        self.assertIsNone(mesh_progress(json.dumps(dict(type='executing', data=dict(prompt_id=UID, node='unknown'))), UID))

    def test_progress_uses_prompt_and_node_identity(self):
        frame = json.dumps(dict(type='progress', data=dict(prompt_id=UID, node='shape', value=10, max=20)))
        self.assertIsNone(mesh_progress(frame, 'other'))
        self.assertEqual(mesh_progress(frame, UID)[0], 37)

    @contextmanager
    def native_dispatch(self):
        from desktop.mesh_studio import manager_request
        from desktop.native_bridge import dispatch

        with self.client(shared=True) as client:
            class SupervisorHTTP:
                def request(self, method, url, **kw):
                    return client.request(method, url, headers=kw['headers'], json=kw['json'])

                @contextmanager
                def get(self, url, **kw):
                    response = client.get(url, headers=kw['headers'])
                    yield SimpleNamespace(status_code=response.status_code, iter_content=response.iter_bytes)

            supervisor = SimpleNamespace(http=SupervisorHTTP(), token='local-control', root=self.root,
                                         cfg={'bind_host': '127.0.0.1', 'port': 8090})

            def transport(root, action, payload):
                self.assertEqual(action, 'gateway-3d-studio')
                self.assertNotIn('path', payload)
                self.assertNotIn('input', payload)
                return {'result': manager_request(supervisor, payload)}

            def run(action, **kw):
                return dispatch(self.root, 'gateway-3d-studio', dict(action=action, **kw), None)

            with patch('desktop.native_bridge.request', transport), patch.object(Path, 'home', return_value=self.root):
                yield run

    def test_native_dispatch_preserves_the_selected_model(self):
        source = self.root / 'asset.png'
        source.write_bytes(png())
        chosen = r'art\trellis_2_special.safetensors'
        self.backend.weights.append(chosen)
        with self.native_dispatch() as run:
            with self.assertRaises(ValueError):
                run('submit', id=UID, operation='smoke', model='../trellis_2.safetensors')
            for operation in ('smoke', 'generate'):
                uid = str(uuid.uuid4())
                run('submit', id=uid, operation=operation, model=chosen,
                    **({'path': str(source)} if operation == 'generate' else {}))
                for _ in range(150):
                    if run('read', id=uid)['status'] == 'completed':
                        break
                    time.sleep(.05)
                self.assertEqual(run('read', id=uid)['status'], 'completed')
                self.assertEqual(self.backend.posts[-1]['prompt']['model']['inputs']['unet_name'], chosen)

    def test_native_dispatch_manager_and_save_only_verified_artifacts(self):
        source = self.root / 'asset.png'
        source.write_bytes(png())
        with self.native_dispatch() as run:
            self.assertTrue(run('models')['comfyui'])
            test_id = str(uuid.uuid4())
            with self.assertRaises(ValueError):
                run('submit', id=test_id, operation='smoke', path=str(source))
            run('submit', id=test_id, operation='smoke')
            for _ in range(150):
                if run('read', id=test_id)['status'] == 'completed':
                    break
                time.sleep(.05)
            self.assertTrue(run('models')['qualified'])
            with self.assertRaises(ValueError):
                run('submit', id=UID, operation='generate', path='relative.png')
            run('submit', id=UID, operation='generate', path=str(source), options={}, faces=10000)
            for _ in range(150):
                if run('read', id=UID)['status'] == 'completed':
                    break
                time.sleep(.05)
            self.assertEqual(run('jobs')['jobs'][0]['status'], 'completed')
            result = Path(run('save', id=UID)['path'])
            self.assertEqual(result.parent, self.root / 'Documents' / 'NexusAI-3D')
            self.assertEqual(result.read_bytes(), model())
            self.assertNotEqual(result, Path(run('save', id=UID)['path']))
            self.assertFalse(list(self.root.glob('studio-3d-*.bin')))

    @unittest.skipUnless(os.getenv('NEXUS_TEST_BLENDER') == '1', 'Set NEXUS_TEST_BLENDER=1 for real Blender.')
    def test_native_glb_to_verified_png_through_local_blender(self):
        from v14.mesh_blender import process_glb
        self.render = process_glb
        source = self.root / 'Imported model.GLB'
        source.write_bytes(model())
        with self.native_dispatch() as run:
            self.assertIn('render', run('models')['operations'])
            run('submit', id=UID, operation='render', path=str(source),
                options=dict(size=512, samples=4, device='cpu'))
            for _ in range(200):
                job = run('read', id=UID)
                if job['status'] not in ('queued', 'running'):
                    break
                time.sleep(.3)
            self.assertEqual(job['status'], 'completed', job['message'])
            self.assertEqual(job['metadata']['device'], 'CPU')
            receipt, = job['artifacts']
            result = Path(run('save', id=UID)['path'])
            self.assertEqual(result.parent, self.root / 'Documents' / 'NexusAI-3D')
            self.assertTrue(result.name.startswith(UID[:8] + '-') and result.name.endswith('-preview.png'))
            data = result.read_bytes()
            self.assertEqual(data[:8], PNG)
            self.assertEqual(struct.unpack_from('>II', data, 16), (512, 512))
            self.assertEqual(receipt['bytes'], len(data))
            self.assertEqual(receipt['sha256'], hashlib.sha256(data).hexdigest())
            self.assertFalse(list(self.root.glob('studio-3d-*.bin')))

    @unittest.skipUnless(os.getenv('NEXUS_TEST_BLENDER') == '1', 'Set NEXUS_TEST_BLENDER=1 for real Blender.')
    def test_android_photo_to_glb_to_real_blender_over_v1(self):
        """Simulated ComfyUI, real API, encrypted queue, material-bearing GLB and Blender Cycles."""
        from v14.mesh_blender import process_glb
        self.render = process_glb
        with self.client() as client:
            self.qualify(client)
            route = '/v1' + JOBS
            # Mirror MeshRecord.payload: generation is flat, render settings are nested.
            client.post(route, json=dict(REQUEST, texture_size=512)).raise_for_status()
            generated = self.wait(client, path=route + '/' + UID)
            self.assertEqual(generated['metadata']['texture_size'], 512)
            self.assertEqual(generated['operation'], 'generate')
            asset, = generated['artifacts']
            glb = client.get('/v1' + FILE)
            glb.raise_for_status()
            self.assertEqual(asset['name'], 'model.glb')
            self.assertEqual(asset['bytes'], len(glb.content))
            self.assertEqual(asset['sha256'], hashlib.sha256(glb.content).hexdigest())
            uid = str(uuid.uuid4())
            path = route + '/' + uid
            client.post(route, json=dict(id=uid, operation='render', input=base64.b64encode(glb.content).decode(),
                                         options=dict(size=512, samples=4, device='cpu'))).raise_for_status()
            row = self.wait(client, path=path, interval=.3)
            self.assertEqual((row['id'], row['operation']), (uid, 'render'))
            self.assertEqual(row['metadata']['sourceTriangles'], generated['metadata']['triangles'])
            self.assertEqual(row['metadata']['device'], 'CPU')
            result, = row['artifacts']
            output = path + '/artifacts/' + result['name']
            rendered = client.get(output)
            rendered.raise_for_status()
            self.assertEqual(rendered.headers['content-type'], 'image/png')
            self.assertEqual(rendered.content[:8], PNG)
            self.assertEqual(struct.unpack_from('>II', rendered.content, 16), (512, 512))
            self.assertEqual(result['bytes'], len(rendered.content))
            self.assertEqual(result['sha256'], hashlib.sha256(rendered.content).hexdigest())
            self.assertEqual(client.get(output, headers=OTHER).status_code, 404)
            self.assertEqual(client.get('/v1' + FILE).content, glb.content)
            self.assertEqual(len(self.backend.posts), 1)

    @unittest.skipUnless(os.getenv('NEXUS_TEST_BLENDER') == '1', 'Set NEXUS_TEST_BLENDER=1 for real Blender.')
    def test_real_turntable_reserves_completion_for_verified_zip(self):
        from test_mesh_blender import tetrahedron
        from v14 import mesh_blender
        self.render = mesh_blender.process_glb
        verifying, resume = threading.Event(), threading.Event()
        verify = mesh_blender._verify_render

        def inspect_archive(*args):
            verifying.set()
            resume.wait(5)
            verify(*args)

        with patch.object(mesh_blender, '_verify_render', inspect_archive), self.client() as client:
            body = dict(id=UID, operation='turntable', input=base64.b64encode(tetrahedron()).decode(),
                        options=dict(size=128, samples=1, frames=8, device='cpu'))
            self.assertEqual(client.post(JOBS, json=body).status_code, 200)
            try:
                self.assertTrue(verifying.wait(60))
                active = client.get(JOB).json()
                self.assertEqual(active['status'], 'running')
                self.assertIn('8 of 8 frames packed', active['message'])
                self.assertTrue(10 < active['progress'] < 100)
                self.assertFalse(active['artifacts'])
            finally:
                resume.set()
            completed = self.wait(client)
            self.assertEqual(completed['progress'], 100)
            self.assertEqual(completed['metadata']['device'], 'CPU')
            self.assertEqual(completed['metadata']['frames'], 8)
            result = client.get(JOB + '/artifacts/turntable.zip')
            self.assertEqual(result.status_code, 200)
            self.assertEqual(hashlib.sha256(result.content).hexdigest(), completed['artifacts'][0]['sha256'])

    @unittest.skipUnless(os.getenv('NEXUS_TEST_BLENDER') == '1', 'Set NEXUS_TEST_BLENDER=1 for real Blender.')
    def test_real_blender_over_gateway(self):
        from test_mesh_blender import tetrahedron
        from v14.mesh_blender import process_glb
        self.render = process_glb
        with self.client() as client:
            body = dict(id=UID, operation='render', input=base64.b64encode(tetrahedron()).decode('ascii'),
                        options=dict(size=128, samples=1, device='cpu'))
            self.assertEqual(client.post(JOBS, json=body).status_code, 200)
            status = self.wait(client, interval=.3)
            self.assertEqual(status['metadata']['device'], 'CPU')
            self.assertIn('Cycles · CPU · 128 px', status['message'])
            self.assertTrue(client.get(JOB + '/artifacts/preview.png').content.startswith(PNG))

class GatewayMeshModelSelectionTest(unittest.TestCase):
    def test_only_compatible_local_weights_are_selectable(self):
        self.assertTrue(valid_mesh_model('custom/trellis_2_fp8.safetensors'))
        for name in (r'C:\trellis_2.safetensors', r'\\pc\trellis_2.safetensors', r'a\..\trellis_2.safetensors',
                     'trellis2/.. /test.safetensors', '../trellis_2.safetensors', 'flux.safetensors', '/trellis_2.safetensors', 'https://host/trellis_2.safetensors'):
            self.assertFalse(valid_mesh_model(name))

    def test_workflow_uses_the_selected_weights(self):
        name = 'trellis_2_fp8.safetensors'
        graph = workflow('sample', ENCODERS[0], model=name)
        self.assertEqual(graph['model']['inputs']['unet_name'], name)
