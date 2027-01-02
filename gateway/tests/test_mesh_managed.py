"""Managed setup and batch tests. GPU telemetry and ComfyUI responses are fixtures."""
from contextlib import contextmanager
import base64
import hashlib
import json
import os
from pathlib import Path
import tempfile
import threading
import time
import unittest
import uuid
from unittest.mock import Mock, patch
import zipfile

import httpx

from desktop import image_access, mesh_kandinsky as kandinsky, mesh_setup, mesh_studio
from v14 import image_market, mesh_catalog as mc, mesh_routes
from v14.image_comfy import ImageError
from v14.image_download import DownloadError
from v14.image_market_state import file_observation, read_state
from v14.mesh_comfy import mesh_path, workflow


class ManagedMeshTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve(strict=True)
        self.enterContext(patch.dict(os.environ, GATEWAY_DESKTOP_ROOT=str(self.root)))

    def test_pinned_sources_and_complete_models(self):
        self.assertEqual(set(mc.BUNDLES), {mc.TRELLIS, *mc.PACKS})
        files = set()
        for key, count in ((mc.TRELLIS, 5), (mc.HI3D, 8), (mc.DIRECT, 8), (mc.KANDI, 15)):
            data = mc.BUNDLES[key]['assets']
            self.assertEqual(len(data), count)
            for asset in data:
                self.assertRegex(asset.revision, '^[0-9a-f]{40}$')
                self.assertRegex(asset.sha256, '^[0-9a-f]{64}$')
                files.add(asset.destination)
        self.assertEqual(len(files), 25)
        for url, digest in (mesh_setup.HI, mesh_setup.PORTABLE, kandinsky.UV, kandinsky.COMFY,
                            kandinsky.KANDI, kandinsky.FLEX):
            self.assertRegex(digest, '^[0-9a-f]{64}$')
            self.assertTrue(url.startswith('https://'))
        wheels = json.loads(kandinsky.LOCK.read_bytes())
        self.assertEqual(len(wheels), 88)
        for requirement in wheels:
            self.assertRegex(requirement, r'^[a-z0-9_.-]+(==[\w.+-]+| @ https://download.pytorch.org/whl/cu128/[^ ]+\.whl) --hash=sha256:[0-9a-f]{64}$')

    def test_isolation_and_native_graph(self):
        for key in mc.BUNDLES:
            with tempfile.TemporaryDirectory() as folder, patch.object(mesh_setup, 'environment', return_value={}):
                work = Path(folder)
                argv, cwd, env = mesh_setup.launch(self.root, key, work, 51342)
                self.assertTrue(cwd.is_relative_to(self.root / 'mesh-studio'))
                for flag in ('--disable-all-custom-nodes', '--offline', '--disable-metadata', '127.0.0.1'):
                    self.assertIn(flag, argv)
                self.assertEqual('--whitelist-custom-nodes' in argv, key in (mc.HI3D, mc.KANDI))
                paths = json.loads((work / 'models.yaml').read_bytes())['gateway']
                self.assertEqual(paths['base_path'], str(self.root / 'mesh-studio/models'))
                if key == mc.HI3D:
                    self.assertIn('hi3d/clip_vision', paths['clip_vision'].splitlines())
                graph = workflow('x', 'encoder', model=key, managed=True)
                if key == mc.DIRECT:
                    self.assertEqual(graph['refine']['class_type'], 'Direct3DV3Decode')
                    self.assertEqual(graph['direct_up']['inputs']['samples'], ['sample_512', 0])
                    self.assertEqual(graph['sample_1024']['inputs']['latent_image'], ['direct_up', 2])
                    self.assertEqual(graph['reduce']['inputs']['mesh'], ['refine', 0])
                if key == mc.KANDI:
                    self.assertEqual(graph['model']['inputs']['dino'], str(self.root / 'mesh-studio/models/dino'))

    def test_no_unreviewed_paths_or_secrets_in_ipc(self):
        for suffix in ('../install', 'unknown/install', 'all/pause', mc.DIRECT + '/install?url=x'):
            self.assertFalse(mesh_path('/gateway/3d/bundles/' + suffix, 'POST'))
        self.assertEqual(mesh_studio._package_path(dict(action='setup', model='all')), 'bundles/all/install')
        self.assertEqual(mesh_studio._package_path(dict(action='pause-setup', model=mc.HI3D)),
                         'bundles/' + mc.HI3D + '/pause')
        self.assertNotEqual(image_access._target(self.root), image_access._target(self.root, True))
        ipc = Mock()
        with patch.object(image_access, 'save') as save:
            result = mesh_studio.native_request(self.root, dict(action='save-dino', token='sample'), ipc)
            save.assert_called_once_with(self.root, 'sample', dino=True)
            self.assertEqual(result, {'saved': True})
        with self.assertRaises(ValueError):
            mesh_studio.native_request(self.root, dict(action='setup', model='all', token='sample'), ipc)
        ipc.assert_not_called()
        for name in ('folder/../x', 'folder/C:x', '/x', 'folder\\x'):
            archive = self.root / 'bad.zip'
            with zipfile.ZipFile(archive, 'w') as f:
                # ZipInfo sanitizes backslashes at construction on Windows.
                # Write the original archive spelling on every host.
                member = zipfile.ZipInfo(name)
                member.filename = name
                f.writestr(member, 'test')
            with self.assertRaises(ValueError, msg=name):
                mesh_setup.unpack(archive, self.root / 'out')
            self.assertFalse((self.root / 'out').exists())

    def test_normalized_member_is_rejected_before_extraction(self):
        archive = self.root / 'normalized.zip'
        with zipfile.ZipFile(archive, 'w') as bundle:
            member = zipfile.ZipInfo()
            member.filename = r'folder\model.bin'
            bundle.writestr(member, 'test')
        with zipfile.ZipFile(archive) as bundle:
            # Reproduce the Windows distinction between archive and native names.
            entry = bundle.infolist()[0]
            self.assertEqual(entry.orig_filename, r'folder\model.bin')
            entry.filename = 'folder/model.bin'
            with patch.object(zipfile, 'ZipFile', return_value=bundle), self.assertRaises(ValueError):
                mesh_setup.unpack(archive, self.root / 'stage')
        self.assertFalse((self.root / 'stage').exists())

    def test_access_gate_and_no_redirect_token(self):
        client = httpx.Client
        seen = []

        def reply(request):
            seen.append(request.headers.get('authorization'))
            if len(seen) == 1:
                return httpx.Response(302, headers={'location': 'https://test.invalid/data'})
            return httpx.Response(200, content=b'{}')

        with patch.object(image_access, 'read', return_value=None), self.assertRaises(DownloadError):
            kandinsky.configure_dino(self.root)
        with patch.object(image_access, 'read', return_value='token') as read, \
                patch.object(httpx, 'Client', side_effect=lambda **kw: client(transport=httpx.MockTransport(reply), **kw)):
            with self.assertRaises(DownloadError):
                kandinsky.configure_dino(self.root)
            read.assert_called_once_with(self.root, dino=True)
        self.assertEqual(seen, ['Bearer token', None])
        self.assertFalse((self.root / 'mesh-studio/models/dino/config.json').exists())

    def test_pause_cancels_only_this_sample_and_never_replays(self):
        jobs = Mock()
        jobs.read.return_value = dict(status='queued', progress=0, message='waiting')
        with self.assertRaises(InterruptedError):
            mesh_routes.qualify(jobs, 'owner', mc.TRELLIS, Mock(side_effect=InterruptedError))
        jobs.submit.assert_called_once()
        body = jobs.submit.call_args.args[1]
        self.assertEqual(body['model'], mc.TRELLIS)
        self.assertEqual(body['operation'], 'smoke')
        jobs.read.assert_called_with('owner', body['id'], 'cancel')

    def test_managed_process_is_bound_to_one_scratch_directory_and_torn_down(self):
        mesh_setup.checked(self.root, 'cache').mkdir(parents=True)
        job = dict(model=mc.TRELLIS, setup='managed-runtime-', status='queued')
        from unittest.mock import MagicMock
        process, instance = MagicMock(), Mock()
        process.poll.return_value = None
        instance.stats.side_effect = [httpx.ConnectError('starting'), {}]
        with patch.object(mesh_setup, 'installed', return_value=job['setup']), \
                patch.object(mesh_setup, 'environment', return_value={}), \
                patch.object(mesh_setup.subprocess, 'CREATE_NO_WINDOW', 0, create=True), \
                patch.object(mesh_setup.subprocess, 'Popen', return_value=process) as launch, \
                patch('desktop.windows_job.create') as create, \
                patch('desktop.windows_job.attach') as attach, \
                patch('desktop.windows_job.close') as close:
            with mesh_setup.renderer(job, lambda: None, lambda port: instance) as client:
                attach.assert_called_once_with(create.return_value, process)
                close.assert_not_called()
                self.assertEqual(client.stats.call_count, 2)
                self.assertIn(client.managed_root / 'input', launch.call_args.args[0])
                work = client.managed_root
                self.assertTrue(work.is_dir())
                self.assertEqual(client.bundle, job['setup'])
            self.assertFalse(work.exists())
            process.kill.assert_called_once()
            close.assert_called_once_with(create.return_value)
            instance.close.assert_called_once()
            job['status'] = 'running'
            with self.assertRaises(ImageError), mesh_setup.renderer(job, lambda: None, Mock()):
                self.fail('A restarted job cannot dispatch a second render.')
            launch.assert_called_once()
            create.assert_called_once_with()

    def test_model_with_failed_prerequisites_cannot_publish_a_gpu_pass(self):
        with patch.object(mesh_setup, 'preflight', side_effect=DownloadError('MESH_DINO_ACCESS', 'Needs approval')), \
                patch.object(image_market, 'verified_download') as download:
            setup = Mock()
            image_market.install(self.root, 'auto-' + mc.KANDI, lambda: True,
                                 desktop_progress=lambda _: None, mesh=True, setup=setup)
            state = read_state(self.root)['auto-' + mc.KANDI]
            self.assertEqual(state['state'], 'failed')
            self.assertEqual(state['failureCode'], 'MESH_DINO_ACCESS')
            self.assertFalse(mesh_setup.installed(self.root, mc.KANDI))
            setup.assert_not_called()
            download.assert_not_called()

    def test_insufficient_and_changed_gpu(self):
        from test_gateway_desktop_3d_studio import Backend
        fake = Backend()
        with self.enter_client(fake) as client:
            original = fake.dispatch

            def low(request):
                response = original(request)
                if request.url.path == '/system_stats':
                    data = response.json()
                    data['devices'][0].update(vram_total=8000 << 20, vram_free=7500 << 20)
                    return httpx.Response(200, json=data)
                return response
            client.client.close()
            client.client = httpx.Client(transport=httpx.MockTransport(low), base_url='http://127.0.0.1:8188')
            with self.assertRaises(ImageError):
                client.discover(mc.KANDI)
            self.assertFalse(fake.uploads)
        with self.enter_client(fake) as client:
            client.discover(mc.DIRECT)
            proof = client.setup
            fake.gpu = 'changed'
            client.discover(mc.DIRECT)
            self.assertNotEqual(proof, client.setup)

    @contextmanager
    def enter_client(self, fake):
        client = fake.client(8501)
        client.bundle = 'managed-runtime-'
        try:
            yield client
        finally:
            client.close()

    def test_desktop_setup_streams_bytes_and_phone_tracks_the_same_download(self):
        from dataclasses import replace
        from types import SimpleNamespace
        from test_gateway_desktop_3d_studio import StudioTest, ROOT
        from v14 import image_download
        case = StudioTest()
        case.setUp()
        self.addCleanup(case.doCleanups)
        # Keep the real installer, redirect handling, checksum, storage and IPC routes.
        # Only the network, Windows preflight and GPU are substituted.
        first = threading.Event()
        release = threading.Event()
        data = b'x' * (1024 * 1024) + b'end'
        asset = replace(mc.COMMON[0], sha256=hashlib.sha256(data).hexdigest())
        calls = []

        def stream():
            yield data[:-3]
            first.set()
            if release.wait(10):
                yield data[-3:]

        def serve(request):
            calls.append(str(request.url))
            if str(request.url) == asset.url:
                return httpx.Response(302, headers={'Location': 'https://files.example/model'})
            if len(calls) == 2:
                raise httpx.ConnectTimeout('Temporary interruption')
            return httpx.Response(200, headers={'Content-Length': str(len(data))}, content=stream())

        http = SimpleNamespace(Client=lambda **kw: httpx.Client(transport=httpx.MockTransport(serve), **kw),
                               URL=httpx.URL, HTTPError=httpx.HTTPError)
        self.enterContext(patch.object(image_download, 'httpx', http))
        self.enterContext(patch.dict(mc.BUNDLES[mc.TRELLIS], assets=(asset,)))
        self.enterContext(patch.object(mesh_setup, 'preflight'))
        self.enterContext(patch.object(mesh_setup, 'prepare', side_effect=DownloadError('MESH_BUILD', 'Check 7-Zip.')))
        with case.native_dispatch() as run, case.client(shared=True, peer='192.168.1.2') as phone:
            try:
                receipt = run('setup', model=mc.TRELLIS)
                self.assertEqual(receipt['catalog'][0]['state'], 'installing')
                self.assertTrue(first.wait(5))
                for _ in range(2):
                    item = phone.get('/v1' + ROOT + '/bundles').json()['catalog'][0]
                    self.assertEqual(item['id'], mc.TRELLIS)
                    self.assertEqual(item['progress']['downloadedBytes'], len(data) - 3)
                    self.assertEqual(item['progress']['totalBytes'], len(data))
            finally:
                release.set()
            deadline = time.monotonic() + 5
            while image_market._installation_alive(self.root) and time.monotonic() < deadline:
                time.sleep(.02)
            item = run('bundles')['catalog'][0]
            self.assertEqual((item['state'], item['message']), ('failed', 'Check 7-Zip.'))
            self.assertFalse(item['verified'])
            self.assertEqual((self.root / 'mesh-studio/models' / asset.destination).read_bytes(), data)
            self.assertEqual(calls, [asset.url, 'https://files.example/model'] * 2)

    def test_publisher_missing_is_not_a_paused_internet_connection(self):
        from v14 import image_download
        client = httpx.Client
        def missing(request):
            return httpx.Response(404, text='private upstream error')
        with patch.object(httpx, 'Client', side_effect=lambda **kw: client(transport=httpx.MockTransport(missing), **kw)):
            with self.assertRaises(DownloadError) as problem:
                asset = mc.COMMON[0]
                image_download.verified_download(asset.url, asset.sha256, self.root / 'model', lambda _: None)
            self.assertEqual(problem.exception.code, 'IMAGE_DOWNLOAD_MISSING')
            self.assertNotIn('private upstream', str(problem.exception))

    def test_batch_on_simulated_16_gib_routes_validates_glbs_and_reuses_shared_files(self):
        from test_gateway_desktop_3d_studio import StudioTest, ROOT, model, png
        case = StudioTest()
        case.setUp()
        self.addCleanup(case.doCleanups)
        dispatch = case.backend.dispatch
        downloaded = []
        cache = {}
        for key in mc.BUNDLES:
            assets = []
            for asset in mc.BUNDLES[key]['assets']:
                digest = hashlib.sha256(asset.destination.encode()).hexdigest()
                cache[asset.url] = asset.destination.encode()
                assets.append(mc.MeshAsset(asset.repo, asset.source, asset.destination, digest, asset.revision))
            self.enterContext(patch.dict(mc.BUNDLES[key], assets=tuple(assets)))

        def fake_download(url, digest, target, report, **kw):
            downloaded.append(url)
            target.parent.mkdir(exist_ok=True, parents=True)
            target.write_bytes(cache[url])
            return file_observation(target, digest)

        def backend(request):
            result = dispatch(request)
            if request.url.path == '/system_stats':
                data = result.json()
                data['devices'][0].update(vram_total=16384 << 20, vram_free=15500 << 20)
                return httpx.Response(200, json=data)
            return result

        def bare(doc):
            primitive = doc['meshes'][0]['primitives'][0]
            del primitive['material'], primitive['attributes']['TEXCOORD_0']
            for key in ('materials', 'textures', 'images'):
                doc.pop(key)

        @contextmanager
        def render(job, verify, adapter):
            self.assertEqual(job['status'], 'queued')
            case.backend.output = model(bare) if job['model'] == mc.KANDI else model()
            with self.enter_client(case.backend) as client:
                yield client

        case.backend.dispatch = backend
        self.enterContext(patch.object(image_market, 'verified_download', side_effect=fake_download))
        self.enterContext(patch.object(mesh_setup, 'preflight'))
        self.enterContext(patch.object(mesh_setup, 'prepare', return_value='runtime'))
        self.enterContext(patch.object(mesh_setup, 'signature', return_value='runtime'))
        self.enterContext(patch.object(mesh_setup, 'renderer', side_effect=render))
        with case.client(shared=True, peer='192.168.1.2') as client:
            path = ROOT + '/bundles'
            self.assertEqual(client.post(path + '/all/install', json={'url': 'x'}).status_code, 400)
            req = client.post(path + '/all/install', json={})
            self.assertEqual(req.status_code, 200, req.text)
            deadline = time.monotonic() + 25
            while time.monotonic() < deadline and image_market._installation_alive(self.root):
                time.sleep(.1)
            rows = client.get(path).json()['catalog']
            self.assertEqual(len(rows), 4)
            for row in rows:
                self.assertTrue(row['verified'] and row['generationVerified'], row)
                self.assertIn('16384 MiB', row['message'])
            self.assertEqual(len(downloaded), 25)
            self.assertEqual(len(case.backend.posts), 4)
            self.assertTrue(all(item['operation'] == 'smoke' for item in client.get(ROOT + '/jobs').json()['jobs']))
            self.assertTrue(all(x['ready'] for x in client.get(ROOT + '/models').json()['models'] if x['id'] in mc.BUNDLES))
            self.assertEqual(len([k for k in read_state(self.root) if k.startswith('auto-')]), 4)
            # A fresh cold start can generate with the same proof. A different GPU cannot receive the PNG.
            for changed in (False, True):
                if changed:
                    case.backend.gpu = 'Different GPU'
                uid = str(uuid.uuid4())
                payload = dict(id=uid, operation='generate', model=mc.DIRECT, input=base64.b64encode(png()).decode())
                response = client.post(ROOT + '/jobs', json=payload)
                self.assertEqual(response.status_code, 200, response.text)
                case.wait(client, status='failed' if changed else 'completed', path=ROOT + '/jobs/' + uid)
                self.assertEqual(len(case.backend.uploads), 5)
            rows = {row['id']: row for row in client.get(path).json()['catalog']}
            self.assertFalse(rows[mc.DIRECT]['generationVerified'])
            self.assertTrue(rows[mc.HI3D]['generationVerified'])
            self.assertEqual(client.post(ROOT + '/jobs', json=dict(payload, id=str(uuid.uuid4()))).status_code, 409)
            (self.root / 'mesh-studio/models' / mc._NATIVE[0].destination).unlink()
            rows = {row['id']: row for row in client.get(path).json()['catalog']}
            self.assertEqual(rows[mc.DIRECT]['state'], 'available')
            self.assertNotIn('passed', rows[mc.DIRECT]['message'])
            self.assertIsNone(mesh_setup.installed(self.root, mc.DIRECT))
            self.assertTrue(mesh_setup.installed(self.root, mc.HI3D))
