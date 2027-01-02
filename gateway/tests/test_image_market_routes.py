"""Marketplace removal respects accepted work, admission races and caller revocation."""
from concurrent.futures import ThreadPoolExecutor, TimeoutError as FutureTimeout
from contextlib import contextmanager
import json
from pathlib import Path
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_security import DeviceStore
from v14.config import Config
from v14.identity import Admission
from v14.image_jobs import ImageJobs
from v14.image_routes import install_image_routes
from v14.inference_scheduler import FairInferenceScheduler
from v14.model_lifecycle import WorkloadResidency
from test_gateway_desktop_image_studio import Backend, OWNER, RAW

BASE = '/gateway/images'
REMOVE = BASE + '/marketplace/remove'


class MarketplaceRouteTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        (self.root / 'data').mkdir()
        self.profile = self.root / 'data' / 'image-studio.json'
        self.profile.write_text(json.dumps(dict(mode='managed')))
        environment = patch.dict('os.environ', {'GATEWAY_DESKTOP_ROOT': str(self.root)})
        environment.start()
        self.addCleanup(environment.stop)
        self.scheduler = FairInferenceScheduler()
        self.runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=self.root / 'data' / 'jobs.sqlite',
            gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gateway-1'),
            selected_model_scheduler=self.scheduler)
        self.residency = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime, lambda _: None)
        self.host, self.jobs = Backend(), None
        self.allowed = True
        self.remove = Mock(side_effect=self.removal)
        replacement = patch('v14.image_routes.image_market.remove', self.remove)
        replacement.start()
        self.addCleanup(replacement.stop)

    def removal(self, root, model, authorized=lambda: True):
        self.assertEqual((root, model), (self.root, 'sd15'))
        self.assertTrue(authorized())
        return [dict(id='sd15', state='removed')]

    def client(self, shared=False):
        app = FastAPI()
        config = Config(mode='open_network') if shared else Config(mode='trusted_proxy', trusted_users={
            'owner@example.com': dict(principalId='owner', scopes=['chat', 'tools']),
            'reader@example.com': dict(principalId='reader', scopes=['chat'])}).validate()
        app.add_middleware(Admission, config=config, store=DeviceStore(self.root / 'auth.db'))
        def authorized(_):
            return self.allowed
        def factory(runtime, check):
            self.jobs = ImageJobs(runtime, check, configuration=lambda: (8198, Path('managed')), adapter=self.host.client)
            return self.jobs
        install_image_routes(app, self.runtime, authorized, factory)
        return TestClient(app, base_url='http://127.0.0.1:8090', client=('127.0.0.1', 1234), headers=OWNER)

    def initialized(self, client):
        self.assertEqual(client.get(BASE + '/models').status_code, 200)
        self.assertIsNotNone(self.jobs)

    def wait(self, client, status):
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            result = client.get(BASE + '/jobs/' + RAW['id']).json()
            if result.get('status') == status:
                return result
            time.sleep(.01)
        self.fail(str(result))

    def test_accepted_job_waiting_for_residency_blocks_removal_without_scheduler_ticket(self):
        with self.client() as client:
            with self.residency.hold(('text', 'fixture'), time.monotonic() + 5):
                accepted = client.post(BASE + '/jobs', json=RAW)
                self.assertEqual(accepted.status_code, 200)
                self.assertEqual(accepted.json()['status'], 'queued')
                with self.scheduler.condition:
                    self.assertFalse(self.scheduler.active)
                    self.assertFalse(self.scheduler._queued())
                blocked = client.post(REMOVE, json={'model': 'sd15'})
                self.assertEqual(blocked.status_code, 409)
                self.assertEqual(blocked.json()['error']['code'], 'IMAGE_MODEL_IN_USE')
                self.remove.assert_not_called()
                self.assertFalse(self.host.posts)
            self.wait(client, 'completed')
            self.assertEqual(client.post(REMOVE, json={'model': 'sd15'}).status_code, 200)
            self.remove.assert_called_once()

    def test_active_text_or_3d_scheduler_ticket_blocks_removal(self):
        with self.client() as client:
            for kind in ('generation', 'mesh'):
                with self.subTest(kind=kind):
                    ticket = self.scheduler.acquire('interactive', job_kind=kind)
                    try:
                        result = client.post(REMOVE, json={'model': 'sd15'})
                        self.assertEqual(result.status_code, 409)
                        self.assertEqual(result.json()['error']['code'], 'IMAGE_MODEL_IN_USE')
                    finally:
                        self.scheduler.release(ticket)
            self.remove.assert_not_called()

    def test_recovered_durable_job_blocks_removal_before_new_scheduler_admission(self):
        with self.residency.hold(('text', 'fixture'), time.monotonic() + 5):
            with self.client() as client:
                self.assertEqual(client.post(BASE + '/jobs', json=RAW).status_code, 200)
            self.jobs = None
            with self.client() as client:
                # Lifespan recovers the accepted request from the encrypted journal.
                self.assertIsNotNone(self.jobs)
                self.assertTrue(self.jobs.jobs)
                self.assertFalse(self.scheduler.active)
                self.assertFalse(self.scheduler._queued())
                result = client.post(REMOVE, json={'model': 'sd15'})
                self.assertEqual(result.status_code, 409)
                self.assertEqual(result.json()['error']['code'], 'IMAGE_MODEL_IN_USE')
                self.remove.assert_not_called()
        self.assertFalse(self.host.posts)

    def test_scheduler_request_waiting_for_memory_also_blocks_removal(self):
        queued, cancelled = threading.Event(), threading.Event()
        self.scheduler.memory = lambda: {'host': dict(origin='MEASURED', observed_monotonic=time.monotonic(),
                                                       available_bytes=0, reserve_bytes=0)}
        with self.client() as client, ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(self.scheduler.acquire, 'background', memory_bytes=1, timeout=4,
                                 cancelled=cancelled.is_set, progress=lambda _: queued.set())
            try:
                self.assertTrue(queued.wait(2))
                self.assertFalse(self.scheduler.active)
                result = client.post(REMOVE, json={'model': 'sd15'})
                self.assertEqual(result.status_code, 409)
                self.assertEqual(result.json()['error']['code'], 'IMAGE_MODEL_IN_USE')
                self.remove.assert_not_called()
            finally:
                cancelled.set()
                with self.assertRaises(InterruptedError):
                    future.result(timeout=2)

    def test_remove_waits_for_discovery_then_observes_accepted_job(self):
        entered, resume = threading.Event(), threading.Event()
        original = self.host.request
        def response(request):
            if request.url.path == '/models/checkpoints':
                entered.set()
                if not resume.wait(4):
                    raise AssertionError('Discovery was not released')
            return original(request)
        with self.client() as client:
            self.initialized(client)
            self.host.request = response
            with self.residency.hold(('text', 'fixture'), time.monotonic() + 5), ThreadPoolExecutor(max_workers=2) as pool:
                submit = pool.submit(client.post, BASE + '/jobs', json=RAW)
                self.assertTrue(entered.wait(2))
                removal = pool.submit(client.post, REMOVE, json={'model': 'sd15'})
                try:
                    with self.assertRaises(FutureTimeout):
                        removal.result(timeout=.1)
                    self.remove.assert_not_called()
                finally:
                    resume.set()
                self.assertEqual(submit.result(timeout=2).status_code, 200)
                result = removal.result(timeout=2)
                self.assertEqual(result.status_code, 409)
                self.assertEqual(result.json()['error']['code'], 'IMAGE_MODEL_IN_USE')
            self.wait(client, 'completed')

    def test_submit_waits_for_removal_and_rediscovers_remaining_models(self):
        entered, resume = threading.Event(), threading.Event()
        def removing(root, model, authorized):
            entered.set()
            if not resume.wait(4):
                raise AssertionError('Removal was not released')
            self.host.checkpoints = []
            return self.removal(root, model, authorized)
        self.remove.side_effect = removing
        with self.client() as client, ThreadPoolExecutor(max_workers=2) as pool:
            self.initialized(client)
            removal = pool.submit(client.post, REMOVE, json={'model': 'sd15'})
            self.assertTrue(entered.wait(2))
            submit = pool.submit(client.post, BASE + '/jobs', json=RAW)
            try:
                with self.assertRaises(FutureTimeout):
                    submit.result(timeout=.1)
                self.assertFalse(self.jobs.jobs)
            finally:
                resume.set()
            self.assertEqual(removal.result(timeout=2).status_code, 200)
            self.assertEqual(submit.result(timeout=2).status_code, 409)
            self.assertFalse(self.jobs.jobs)
            self.assertFalse(self.host.posts)

    def test_mutations_require_owner_and_matching_installation_identity(self):
        with self.client(shared=True) as client:
            self.assertEqual(client.post(REMOVE, json={'model': 'sd15'}).status_code, 403)
        with self.client() as client:
            self.assertEqual(client.post(REMOVE, json={'model': 'sd15'}, headers={
                'Tailscale-User-Login': 'reader@example.com'}).status_code, 403)
            self.assertEqual(client.post(REMOVE, json={'model': 'sd15'}, headers={
                'X-Gateway-Installation-ID': 'other', 'X-Gateway-Principal-ID': 'tailnet:owner'}).status_code, 409)
            self.allowed = False
            self.assertEqual(client.post(REMOVE, json={'model': 'sd15'}).status_code, 403)
        self.remove.assert_not_called()

    def test_permission_and_configuration_are_rechecked_after_admission_wait(self):
        with self.client() as client:
            self.initialized(client)
            entered = threading.Event()
            original = self.jobs.idle_model_removal
            @contextmanager
            def waiting():
                # Route authorization and renderer selection have already passed.
                entered.set()
                with original():
                    yield
            with patch.object(self.jobs, 'idle_model_removal', waiting):
                for change, expected in (('permission', 403), ('configuration', 409)):
                    with self.subTest(change=change), ThreadPoolExecutor(max_workers=1) as pool:
                        self.allowed = True
                        self.profile.write_text(json.dumps(dict(mode='managed')))
                        entered.clear()
                        with self.jobs.model_admission:
                            future = pool.submit(client.post, REMOVE, json={'model': 'sd15'})
                            self.assertTrue(entered.wait(2))
                            if change == 'permission':
                                self.allowed = False
                            else:
                                self.profile.write_text(json.dumps(dict(mode='off')))
                        self.assertEqual(future.result(timeout=2).status_code, expected)
            self.remove.assert_not_called()

    def test_marketplace_collects_live_model_warnings_before_stats(self):
        class LiveRenderer:
            client = SimpleNamespace(timeout=None)
            warnings = []
            def models(self):
                self.warnings = ['A local model profile needs attention.']
                return []
            def stats(self):
                return dict(modelCatalogWarnings=self.warnings)
            def close(self):
                pass
        with self.client() as client, patch('v14.image_comfy.Comfy', return_value=LiveRenderer()):
            result = client.get(BASE + '/marketplace')
        self.assertEqual(result.status_code, 200)
        body = result.json()
        self.assertEqual(body['rendererState'], 'online')
        self.assertEqual(body['hardware']['modelCatalogWarnings'], ['A local model profile needs attention.'])
        self.assertEqual(body['actions'], ['install', 'pause', 'remove'])


if __name__ == '__main__':
    unittest.main()
