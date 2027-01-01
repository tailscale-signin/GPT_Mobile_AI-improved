"""Malformed renderer metadata must not hide local models or installer controls."""
from contextlib import contextmanager
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient
import httpx

from desktop.image_setup import probe
from gateway_security import DeviceStore
from v14.config import Config
from v14.identity import Admission
from v14.image_catalog import CATALOG
from v14.image_comfy import Comfy, ImageError, MIB
from v14.image_market_state import read_state, write_state
from v14.image_routes import install_image_routes
from v14.inference_scheduler import FairInferenceScheduler


class ImageBackendMetadataTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        (self.root / 'data').mkdir()
        (self.root / 'data' / 'image-studio.json').write_text(json.dumps({'mode': 'managed'}))
        self.scratch = self.root / 'image-studio' / 'scratch'
        self.payload = self.valid_stats()
        self.status = 200
        self.requests = []
        self.checkpoint = CATALOG['sd15']['assets'][0].destination
        models = self.root / 'image-studio' / 'ComfyUI_windows_portable' / 'ComfyUI' / 'models'
        target = models / self.checkpoint
        target.parent.mkdir(parents=True)
        target.write_bytes(b'local imported model fixture; not a verified catalog download')
        write_state(self.root, {'sdxl': dict(model='sdxl', state='installing', message='Interrupted download',
                                           progress=dict(phase='downloading', downloadedBytes=17, totalBytes=100))})
        environment = patch.dict('os.environ', {'GATEWAY_DESKTOP_ROOT': str(self.root)})
        environment.start()
        self.addCleanup(environment.stop)

    def valid_stats(self):
        return {'system': {'argv': ['--offline', '--disable-metadata', str(self.scratch / 'input')]},
                'devices': [{'type': 'cuda', 'name': 'Fixture GPU', 'vram_total': 16000 * MIB,
                             'vram_free': 9000 * MIB}]}

    def renderer(self, port=8198, managed=None):
        def response(request):
            self.requests.append((request.method, request.url.path))
            self.assertEqual(request.url.host, '127.0.0.1')
            self.assertEqual(request.method, 'GET')
            if request.url.path == '/system_stats':
                return httpx.Response(self.status, content=json.dumps(self.payload).encode())
            if request.url.path.startswith('/models/'):
                names = [self.checkpoint.split('/', 1)[1]] if request.url.path == '/models/checkpoints' else []
                return httpx.Response(200, json=names)
            if request.url.path == '/object_info':
                return httpx.Response(404)
            self.fail('Unexpected renderer operation: ' + request.url.path)

        client = Comfy(port, managed)
        client.client.close()
        client.client = httpx.Client(transport=httpx.MockTransport(response), base_url=f'http://127.0.0.1:{port}')
        return client

    @contextmanager
    def gateway(self):
        app = FastAPI()
        config = Config(mode='trusted_proxy', trusted_users={
            'owner@example.com': dict(principalId='owner', scopes=['chat', 'tools'])}).validate()
        app.add_middleware(Admission, config=config, store=DeviceStore(self.root / 'auth.db'))
        runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=self.root / 'data' / 'jobs.sqlite',
                                  gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gateway-1'),
                                  selected_model_scheduler=FairInferenceScheduler())
        install_image_routes(app, runtime, lambda _: True)
        with patch('v14.image_comfy.Comfy', side_effect=self.renderer), TestClient(
                app, base_url='http://127.0.0.1:8090', client=('127.0.0.1', 1234),
                headers={'Tailscale-User-Login': 'owner@example.com'}) as client:
            yield client

    def assert_local_management_available(self):
        with self.gateway() as client:
            result = client.get('/gateway/images/marketplace')
            self.assertEqual(result.status_code, 200, result.text)
            data = result.json()
            self.assertEqual(data['rendererState'], 'offline')
            self.assertTrue(data['managed'])
            self.assertEqual(set(data['actions']), {'install', 'pause', 'remove'})
            self.assertEqual({row['id'] for row in data['catalog']}, set(CATALOG))
            installed = next(row for row in data['catalog'] if row['id'] == 'sd15')
            self.assertEqual(installed['state'], 'installed')
            self.assertTrue(installed['filesInstalled'])
            self.assertTrue(installed['verifiable'])
            self.assertFalse(installed['verified'])
            pending = next(row for row in data['catalog'] if row['id'] == 'sdxl')
            self.assertEqual(pending['state'], 'paused')
            self.assertEqual(pending['progress']['downloadedBytes'], 17)
            # Renderer status is unnecessary for this local installer operation.
            paused = client.post('/gateway/images/marketplace/pause', json={'model': 'sdxl'})
            self.assertEqual(paused.status_code, 200, paused.text)
            self.assertEqual(next(row for row in paused.json()['catalog'] if row['id'] == 'sdxl')['state'], 'paused')
        self.assertTrue(read_state(self.root)['sdxl']['progress'])

    def test_malformed_status_keeps_local_marketplace_and_pause_available(self):
        invalid_device = self.valid_stats()
        invalid_device['devices'] = [None]
        for payload in (None, {'system': None}, invalid_device):
            with self.subTest(payload=payload):
                self.payload = payload
                self.assert_local_management_available()

    def test_malformed_status_reports_waiting_on_desktop(self):
        invalid_device = self.valid_stats()
        invalid_device['devices'] = [None]
        for payload in (None, {'system': None}, invalid_device):
            with self.subTest(payload=payload), patch('desktop.image_setup.Comfy', side_effect=self.renderer):
                self.payload = payload
                result = probe(self.root)
                self.assertEqual(result['mode'], 'managed')
                self.assertEqual(result['state'], 'waiting')
                self.assertNotIn('models', result)

    def test_unavailable_status_retains_existing_local_management_fallback(self):
        self.status = 503
        self.assert_local_management_available()
        with patch('desktop.image_setup.Comfy', side_effect=self.renderer):
            self.assertEqual(probe(self.root)['state'], 'waiting')

    def test_invalid_stats_shapes_use_controlled_errors_for_managed_and_external_backends(self):
        values = [None, [], 'invalid', False, 42]
        for devices in (None, {}, 'invalid', 1, [None], ['invalid'], [{}, None]):
            value = self.valid_stats()
            value['devices'] = devices
            values.append(value)
        for managed in (self.scratch, None):
            with self.subTest(managed=bool(managed)):
                client = self.renderer(managed=managed)
                try:
                    for payload in values:
                        with self.subTest(payload=payload):
                            self.payload = payload
                            with self.assertRaises(ImageError) as error:
                                client.stats()
                            self.assertEqual(error.exception.status, 502)
                            self.assertEqual(error.exception.code, 'IMAGE_BACKEND_REJECTED')
                finally:
                    client.close()

    def test_malformed_or_unrelated_managed_identity_never_releases_another_renderer(self):
        valid_argv = self.valid_stats()['system']['argv']
        for system in (None, [], 'invalid', {}, {'argv': None}, {'argv': ' '.join(valid_argv)},
                       {'argv': valid_argv + [None]}, {'argv': valid_argv[:-1]},
                       {'argv': ['--offline', '--disable-metadata', 'another/input']}):
            with self.subTest(system=system):
                self.payload = {'system': system, 'devices': []}
                self.requests.clear()
                client = self.renderer(managed=self.scratch)
                try:
                    with self.assertRaises(ImageError) as error:
                        client.free_if_idle()
                    self.assertEqual(error.exception.status, 409)
                    self.assertEqual(self.requests, [('GET', '/system_stats')])
                finally:
                    client.close()

    def test_valid_gpu_and_legacy_cpu_stats_keep_existing_discovery(self):
        client = self.renderer(managed=self.scratch)
        try:
            self.assertEqual(client.stats(), dict(device='Fixture GPU', freeVramMiB=9000, vramUsedMiB=7000))
        finally:
            client.close()
        with patch('desktop.image_setup.Comfy', side_effect=self.renderer):
            result = probe(self.root)
            self.assertEqual(result['state'], 'ready')
            self.assertEqual(len(result['models']), 1)
        client = self.renderer(managed=None)
        try:
            for payload in ({}, {'devices': []}, {'devices': [{'type': 'cpu', 'name': 'Fixture CPU'}]}):
                with self.subTest(payload=payload):
                    self.payload = payload
                    info = client.stats()
                    self.assertIn('device', info)
                    self.assertNotIn('freeVramMiB', info)
        finally:
            client.close()


if __name__ == '__main__':
    unittest.main()
