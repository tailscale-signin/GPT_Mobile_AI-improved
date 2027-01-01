"""3D package and workflow boundaries, with no network or CUDA dependency."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from v14 import image_market, mesh_catalog as mc
from v14.image_comfy import ImageError
from v14.image_market_state import asset_target, file_observation, read_state, write_state
from v14.mesh_comfy import WEIGHTS, generated_model, mesh_path, valid_mesh_model, workflow


class MeshDownloads(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        env = patch.dict(os.environ, GATEWAY_DESKTOP_ROOT=str(self.root))
        env.start()
        self.addCleanup(env.stop)

    def test_no_generic_downloader_or_cross_catalog_install(self):
        self.assertEqual(set(mc.PACKS), {mc.KANDI, mc.DIRECT, mc.HI3D})
        for key, spec in mc.PACKS.items():
            self.assertTrue(valid_mesh_model(key))
            self.assertTrue(mesh_path('/gateway/3d/marketplace/' + key + '/install', 'POST'))
            self.assertFalse(mesh_path('/gateway/3d/marketplace/' + key + '/install', 'GET'))
            with self.assertRaises(ImageError):
                image_market.install(self.root, key, lambda: True)
            self.assertNotIn(key, [r['id'] for r in image_market.catalog(self.root)])
            for asset in spec['assets']:
                self.assertRegex(asset.revision, '^[0-9a-f]{40}$')
                self.assertRegex(asset.sha256, '^[a-f0-9]{64}$')
                self.assertTrue(asset.destination.endswith(('.json', '.safetensors')))
                self.assertTrue(asset_target(self.root, asset).is_relative_to(self.root / 'mesh-studio/models'))
        for bad in ('../more', WEIGHTS, 'https://other', 'kandinsky3d-geo/other'):
            self.assertFalse(mesh_path('/gateway/3d/marketplace/' + bad + '/install', 'POST'))

    def test_install_verifies_files_and_preserves_image_state(self):
        key = mc.KANDI
        other = next(iter(image_market.CATALOG))
        write_state(self.root, {other: dict(state='ready')})
        def download(url, sha, target, report):
            self.assertTrue(url.startswith('https://huggingface.co/ai-forever/Kandinsky3D-geo/resolve/'))
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(b'sample')
            return file_observation(target, sha)
        asset = mc.PACKS[key]['assets'][0]
        import dataclasses
        mock_asset = dataclasses.replace(asset, sha256=hashlib.sha256(b'sample').hexdigest())
        with patch.dict(mc.PACKS[key], assets=[mock_asset]), patch.object(image_market, 'verified_download', download):
            with self.assertRaises(ImageError):
                image_market.install(self.root, key, lambda: False, mesh=True)
            rows = image_market.install(self.root, key, lambda: True, desktop_progress=lambda _: None, mesh=True)
            self.assertTrue(next(r for r in rows if r['id'] == key)['verified'])
            self.assertEqual(read_state(self.root)[other]['state'], 'ready')
            self.assertTrue(mc.installed(key))
            asset_target(self.root, asset).write_bytes(b'edited')
            self.assertFalse(mc.installed(key))

    def test_graphs_preserve_exact_selection(self):
        k = workflow('sample', None, model=mc.KANDI)
        self.assertEqual(k['save']['class_type'], 'SaveKandinsky3DMesh')
        self.assertEqual(k['generate']['inputs']['mask'], ['transparent', 0])
        self.assertNotIn('UNETLoader', [n['class_type'] for n in k.values()])
        d = workflow('sample', 'encoder', model=mc.DIRECT)
        self.assertEqual(d['model']['inputs']['unet_name'], WEIGHTS)
        self.assertEqual(d['direct']['inputs']['offload'], 'model')
        self.assertEqual(d['refine']['inputs']['resolution'], '1024')
        self.assertEqual(d['reduce']['inputs']['mesh'], ['refine', 0])
        self.assertEqual(d['save']['inputs']['mesh'], ['material', 0])
        h = workflow('sample', 'encoder', model=mc.HI3D)
        self.assertEqual(h['hi_stage_1024']['inputs']['mesh'], ['hi_decode_512', 0])
        self.assertEqual(h['reduce']['inputs']['mesh'], ['hi_decode_1536', 0])
        self.assertEqual(h['hi_decode_1536']['inputs']['vae'], ['hi3d', 1])
        self.assertNotIn('direct', workflow('sample', 'encoder'))

    def test_geometry_only_does_not_weaken_textured_validation(self):
        from test_gateway_desktop_3d_studio import model
        def untextured(doc):
            part = doc['meshes'][0]['primitives'][0]
            del part['material'], part['attributes']['TEXCOORD_0']
            for name in ('images', 'materials', 'textures'):
                del doc[name]
        data = model(untextured)
        self.assertEqual(generated_model(data, smoke=True, geometry=True)['baseColorMaps'], 0)
        with self.assertRaises(ImageError):
            generated_model(data, smoke=True)

    def test_pc_and_phone_share_only_reviewed_actions(self):
        from types import SimpleNamespace
        from desktop.mesh_studio import manager_request, native_request
        from test_gateway_desktop_3d_studio import StudioTest, ROOT
        stub = StudioTest()
        stub.setUp()
        self.addCleanup(stub.doCleanups)
        with stub.client() as client:
            api = ROOT + '/marketplace'
            result = client.get(api)
            self.assertEqual(result.status_code, 200, result.text)
            self.assertEqual({r['id'] for r in result.json()['catalog']}, set(mc.PACKS))
            with patch.object(image_market, 'install', return_value=[]) as install:
                path = api + '/' + mc.DIRECT + '/install'
                self.assertEqual(client.post(path, json={'url': 'other'}).status_code, 400)
                self.assertFalse(install.called)
                self.assertEqual(client.post(path, json={}).status_code, 200)
                self.assertTrue(install.call_args.kwargs['mesh'])
                stub.allowed = False
                self.assertEqual(client.post(path, json={}).status_code, 403)
                self.assertEqual(install.call_count, 1)
        with stub.client(shared=True, peer='192.168.1.2') as client:
            stub.allowed = True
            self.assertEqual(client.get(api).status_code, 200)
            self.assertEqual(client.post(api + '/' + mc.KANDI + '/pause', json={}).status_code, 200)
        with self.assertRaises(ValueError):
            native_request(self.root, dict(action='install', model=mc.KANDI, path='unsafe'), None)
        from unittest.mock import Mock
        manager = SimpleNamespace(cfg=dict(port=8090, host='127.0.0.1'), http=Mock(), token='owner')
        manager.http.request.return_value.status_code = 200
        manager.http.request.return_value.json.return_value = dict(schemaVersion=1, catalog=[])
        with patch('desktop.mesh_studio.control_host', return_value='127.0.0.1'):
            manager_request(manager, dict(action='install', model=mc.KANDI))
        self.assertEqual(manager.http.request.call_args.args,
                         ('POST', 'http://127.0.0.1:8090' + api + '/' + mc.KANDI + '/install'))

    def test_smoke_and_generation_stay_bound_to_each_pack(self):
        import base64
        import httpx
        import uuid
        from test_gateway_desktop_3d_studio import StudioTest, ROOT, JOBS, model, png
        case = StudioTest()
        case.setUp()
        self.addCleanup(case.doCleanups)
        dispatch = case.backend.dispatch

        def renderer(request):
            path = request.url.path
            if path == '/models/checkpoints':
                return httpx.Response(200, json=[mc.HI_CHECKPOINT])
            if path == '/models/clip_vision':
                return httpx.Response(200, json=dispatch(request).json() + list(mc.HI_VISION))
            if path == '/object_info/Direct3DV3ModelLoader':
                return httpx.Response(200, json={'Direct3DV3ModelLoader': {'input': {
                    'required': {'model': [[mc.DIRECT_FOLDER], {}]}}}})
            response = dispatch(request)
            if path == '/system_stats':
                value = response.json()
                value['devices'][0].update(vram_total=16384 << 20, vram_free=15500 << 20)
                return httpx.Response(200, json=value)
            return response

        def bare(doc):
            primitive = doc['meshes'][0]['primitives'][0]
            del primitive['material'], primitive['attributes']['TEXCOORD_0']
            for key in ('materials', 'textures', 'images'):
                doc.pop(key)

        case.backend.dispatch = renderer
        with patch.object(mc, 'installed', return_value=True), case.client() as client:
            for key in mc.PACKS:
                case.backend.output = model(bare) if key == mc.KANDI else model()
                status = client.get(ROOT + '/models').json()
                row = next(m for m in status['models'] if m['id'] == key)
                self.assertTrue(row['available'], row)
                self.assertFalse(row['ready'])
                request = dict(id=str(uuid.uuid4()), operation='generate', model=key,
                               input=base64.b64encode(png()).decode())
                self.assertEqual(client.post(JOBS, json=request).status_code, 409)
                smoke = dict(id=str(uuid.uuid4()), operation='smoke', model=key)
                self.assertEqual(client.post(JOBS, json=smoke).status_code, 200)
                case.wait(client, path=JOBS + '/' + smoke['id'])
                self.assertEqual(client.post(JOBS, json=request).status_code, 200)
                result = case.wait(client, path=JOBS + '/' + request['id'])
                self.assertEqual(result['metadata']['model'], key)
                self.assertEqual('texture_size' in result['metadata'], key != mc.KANDI)
                case.backend.version += '2'
                status = client.get(ROOT + '/models').json()
                self.assertFalse(any(m['ready'] for m in status['models'] if m['id'] in mc.PACKS), status)
            with patch.object(mc, 'installed', return_value=False):
                self.assertFalse(any(m['id'] in mc.PACKS for m in client.get(ROOT + '/models').json()['models']))

    def test_pause_across_clients_and_resume_without_switching_models(self):
        import dataclasses
        import threading
        key = mc.HI3D
        asset = dataclasses.replace(mc.PACKS[key]['assets'][0], sha256=hashlib.sha256(b'ok').hexdigest())
        entered, proceed = threading.Event(), threading.Event()
        def step(url, digest, target, report):
            entered.set()
            self.assertTrue(proceed.wait(8))
            report('Verifying file')
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(b'ok')
            return file_observation(target, digest)
        with patch.dict(mc.PACKS[key], assets=[asset]), patch.object(image_market, 'verified_download', step):
            image_market.install(self.root, key, lambda: True, mesh=True)
            try:
                self.assertTrue(entered.wait(4))
                with self.assertRaises(ImageError):
                    image_market.install(self.root, mc.KANDI, lambda: True, mesh=True)
                worker = image_market._active[str(self.root.resolve())]['thread']
                image_market.pause(self.root, key, mesh=True)
            finally:
                proceed.set()
            worker.join(5)
            self.assertFalse(worker.is_alive())
            self.assertEqual(read_state(self.root)[key]['state'], 'paused')
            self.assertFalse(mc.installed(key))
            image_market.install(self.root, key, lambda: True, desktop_progress=lambda _: None, mesh=True)
            self.assertTrue(mc.installed(key))
