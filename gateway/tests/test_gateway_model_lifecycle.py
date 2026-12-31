"""Model lifecycle regression tests using a stateful llama.cpp router fixture."""
import sys
import sqlite3
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from test_gateway_model_preparation import Response, runtime
from v14.health import BackendReadiness
from v14.inference_capabilities import InferenceCapabilities
from v14.model_lifecycle import ModelResidency, TransientPreparation
from v14.model_preparation import prepare_model
from v14.model_preparation_routes import ModelPreparationService
from v14.queued_model_readiness import await_queued_model
from v14.service import ServiceState


class Router:
    def __init__(self, state='unloaded', legacy=False):
        self.state, self.legacy = state, legacy
        self.posts = []
        self.lock = threading.Lock()

    def get(self, url, **kwargs):
        with self.lock:
            if url.endswith('/health'):
                return Response()
            if url.endswith('/models'):
                value = 'loaded' if self.legacy and self.state == 'sleeping' else self.state
                return Response({'data': [{'id': 'selected', 'status': {'value': value}}]})
            if url.endswith('/props'):
                return Response({'model_alias': 'selected', 'is_sleeping': self.state == 'sleeping',
                                 'default_generation_settings': {'n_ctx': 8192}})
        raise AssertionError(url)

    def post(self, url, **kwargs):
        with self.lock:
            self.posts.append(url)
            if url.endswith('/models/load') or url.endswith('/tokenize'):
                self.state = 'loaded'
                return Response({'success': True} if url.endswith('/models/load') else {'tokens': []})
        raise AssertionError(url)

    def setup_runtime(self):
        rt = runtime(self.get, self.post)
        cap = InferenceCapabilities(rt)
        rt.gateway_model_preparation = TransientPreparation(cap)
        return rt


def await_model(rt, operation='job'):
    return await_queued_model(rt, operation, 'selected', 'principal', time.time() + 5,
                              authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())


class LifecycleTests(unittest.TestCase):
    def test_sleeping_legacy_catalogue_is_not_ready_but_can_queue(self):
        router = Router('sleeping', legacy=True)
        rt = router.setup_runtime()
        observed = BackendReadiness().inspect(rt, 'selected')
        self.assertEqual('SLEEPING', observed['modelState'])
        self.assertEqual('MODEL_SLEEPING', observed['reasonCode'])
        self.assertTrue(observed['retryable'])
        self.assertFalse(observed['generationReady'])
        self.assertIsNone(await_model(rt))
        self.assertEqual(1, len(router.posts))
        self.assertTrue(router.posts[0].endswith('/tokenize'))

    def test_properties_reporting_unloaded_remains_recoverable(self):
        router = Router('loaded')
        rt = router.setup_runtime()
        original = rt.http_get
        def get(url, **kwargs):
            if url.endswith('/props'):
                return Response({'error': {'message': 'Model not loaded'}}, status=400)
            return original(url, **kwargs)
        rt.http_get = get
        observed = BackendReadiness().inspect(rt, 'selected')
        self.assertEqual('UNLOADED', observed['modelState'])
        self.assertFalse(observed['generationReady'])
        self.assertTrue(observed['retryable'])

    def test_loaded_unloaded_evicted_and_restart(self):
        router = Router('loaded')
        rt = router.setup_runtime()
        self.assertIsNone(await_model(rt))
        self.assertEqual([], router.posts)
        router.state = 'unloaded'
        self.assertIsNone(await_model(rt, 'evicted'))
        router.state = 'unloaded'
        restarted = router.setup_runtime()
        self.assertIsNone(await_model(restarted, 'after-restart'))
        self.assertEqual(2, len(router.posts))

    def test_parallel_queue_waiters_share_one_load(self):
        router = Router('unloaded')
        rt = router.setup_runtime()
        with ThreadPoolExecutor(max_workers=12) as pool:
            outcomes = list(pool.map(lambda i: await_model(rt, str(i)), range(24)))
        self.assertEqual([None] * 24, outcomes)
        self.assertEqual(1, len(router.posts))

    def test_observed_external_loading_can_later_load_without_prior_dispatch(self):
        router = Router('loading')
        cap = InferenceCapabilities(runtime(router.get, router.post))
        receipt = prepare_model(cap, 'selected')
        self.assertEqual('WAITING_FOR_MODEL', receipt['state'])
        router.state = 'unloaded'
        result = prepare_model(cap, 'selected', prior=receipt)
        self.assertEqual('METADATA_QUALIFIED', result['state'])
        self.assertEqual(1, len(router.posts))

    def test_missing_model_never_dispatches(self):
        router = Router()
        rt = router.setup_runtime()
        result = await_queued_model(rt, 'missing', 'other', 'principal', time.time() + 5,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())
        self.assertEqual('EXECUTION_MODEL_UNAVAILABLE', result[1]['error']['code'])
        self.assertEqual([], router.posts)

    def test_temporary_backend_failure_recovers_before_dispatch(self):
        router = Router('loaded')
        rt = router.setup_runtime()
        original = rt.http_get
        failures = [True]
        def get(url, **kwargs):
            if failures:
                failures.pop()
                raise rt.requests.ConnectionError('temporarily offline')
            return original(url, **kwargs)
        rt.http_get = get
        with patch.object(threading.Event, 'wait', return_value=False):
            self.assertIsNone(await_model(rt))
        self.assertEqual([], router.posts)

    def test_loading_deadline_is_explicit_and_never_dispatches(self):
        router = Router('loading')
        rt = router.setup_runtime()
        result = await_queued_model(rt, 'timeout', 'selected', 'principal', time.time() + .05,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())
        self.assertEqual(504, result[0])
        self.assertEqual('model_load_timeout', result[1]['error']['code'])
        self.assertEqual([], router.posts)

    def test_cancelled_wait_never_loads(self):
        router = Router('unloaded')
        rt = router.setup_runtime()
        cancelled = threading.Event()
        cancelled.set()
        result = await_queued_model(rt, 'cancelled', 'selected', 'principal', time.time() + 5,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=cancelled)
        self.assertEqual(499, result[0])
        self.assertEqual([], router.posts)

    def test_durable_fence_survives_gateway_restart(self):
        router = Router('sleeping')
        rt = runtime(router.get, router.post)
        with tempfile.TemporaryDirectory() as directory:
            database = str(Path(directory) / 'gateway.sqlite')
            rt.GATEWAY_DURABLE_JOBS = True
            rt.durable_job_initialized = True
            rt.durable_job_lock = threading.RLock()
            rt._durable_connect = lambda: sqlite3.connect(database)
            def lost_response(url, **kwargs):
                router.posts.append(url)
                raise rt.requests.exceptions.ReadTimeout('lost wake response')
            rt.get_http_session = lambda: SimpleNamespace(post=lost_response)
            first = ModelPreparationService(InferenceCapabilities(rt))
            receipt = first.prepare('principal', 'selected', 'operation')
            self.assertEqual('LOAD_OUTCOME_UNKNOWN', receipt['state'])
            restarted = ModelPreparationService(InferenceCapabilities(rt))
            again = restarted.prepare('principal', 'selected', 'operation')
            self.assertEqual('LOAD_OUTCOME_UNKNOWN', again['state'])
            self.assertEqual(1, len(router.posts))
            router.state = 'loaded'
            qualified = restarted.prepare('principal', 'selected', 'operation')
            self.assertEqual('METADATA_QUALIFIED', qualified['state'])
            self.assertEqual(1, len(router.posts))

    def test_chat_dispatch_waits_for_wake_and_never_replays_failed_inference(self):
        router = Router('sleeping')
        rt = router.setup_runtime()
        rt.GATEWAY_DURABLE_JOBS = False
        calls = []
        def inference(payload, *args):
            self.assertEqual('loaded', router.state)
            calls.append(payload['model'])
            return 502, {'error': {'code': 'inference_failed'}}
        rt.process_chat_payload = inference
        service = ServiceState()
        service.install(rt)
        status, result = rt.process_chat_payload({'model': 'selected', 'messages': []})
        self.assertEqual(502, status)
        self.assertEqual('inference_failed', result['error']['code'])
        self.assertEqual(['selected'], calls)
        self.assertEqual(1, len(router.posts))

    def test_residency_blocks_switch_until_generation_releases(self):
        gate = ModelResidency()
        self.assertTrue(gate.acquire('a', time.monotonic() + 2, lambda: False, lambda: False))
        self.assertTrue(gate.acquire('a', time.monotonic() + 2, lambda: False, lambda: False))
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(gate.acquire, 'b', time.monotonic() + 2, lambda: False, lambda: False)
            gate.release()
            self.assertFalse(future.done())
            gate.release()
            self.assertTrue(future.result(timeout=2))
            gate.release()

    def test_cancelled_or_expired_residency_never_acquires(self):
        gate = ModelResidency()
        self.assertFalse(gate.acquire('a', time.monotonic() - 1, lambda: False, lambda: False))
        self.assertFalse(gate.acquire('a', time.monotonic() + 2, lambda: True, lambda: False))
        self.assertEqual(0, gate.users)


if __name__ == '__main__':
    unittest.main()
