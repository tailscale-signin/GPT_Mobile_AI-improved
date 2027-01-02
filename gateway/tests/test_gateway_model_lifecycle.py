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
from unittest.mock import Mock, call, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from test_gateway_model_preparation import Response, runtime
from v14.health import BackendReadiness, readiness
from v14.backend_observation import model_state
from v14.inference_capabilities import InferenceCapabilities
from v14.model_lifecycle import ModelResidency, WorkloadResidency, WorkloadSwitchError, TransientPreparation, text_workload
from v14.model_preparation import prepare_model
from v14.model_preparation_routes import ModelPreparationService, prepare_with_workload
from v14.llama_launch import server_arguments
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
    def test_reconnecting_backend_accepts_durable_work_without_claiming_inference_ready(self):
        from unittest.mock import MagicMock
        runtime_state = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(), _durable_connect=MagicMock(),
            gateway_model_preparation=object(), gateway_durable_queue_installed=True,
            GATEWAY_VERSION='test', gateway_conversations=None)
        state = SimpleNamespace(snapshot=lambda: {'draining': False, 'queueAvailable': True,
            'activeWorkers': 2, 'maxWorkers': 2}, instance_id='test')
        observation = {'networkReachable': False, 'modelAvailable': None, 'modelLoaded': None,
            'modelState': 'UNKNOWN', 'generationReady': False, 'backend': 'unreachable',
            'reasonCode': 'BACKEND_CONNECT_TIMEOUT', 'retryable': True}
        with patch('v14.health.schema_version', return_value=14), \
             patch('v14.health.SCHEMA_VERSION', 14), \
             patch('v14.health._backend_readiness.inspect', side_effect=lambda *_: dict(observation)), \
             patch('v14.health.observations', return_value={}):
            result = readiness(runtime_state, state, 'selected')
            self.assertFalse(result['inferenceReady'])
            self.assertTrue(result['gatewayReady'])
            self.assertTrue(result['canQueue'])
            self.assertTrue(result['canAccept'])
            observation.update(modelAvailable=False, reasonCode='SELECTED_MODEL_NOT_AVAILABLE', retryable=False)
            self.assertFalse(readiness(runtime_state, state, 'missing')['canQueue'])
            observation.update(modelAvailable=None, reasonCode='BACKEND_METADATA_DENIED')
            self.assertFalse(readiness(runtime_state, state, 'selected')['canQueue'])

    def test_backend_recovery_can_outlast_five_observation_attempts(self):
        router = Router('loaded')
        rt = router.setup_runtime()
        original = rt.http_get
        failures = [True] * 7
        def get(url, **kwargs):
            if failures:
                failures.pop()
                raise rt.requests.ConnectionError('temporarily offline')
            return original(url, **kwargs)
        rt.http_get = get
        with patch.object(threading.Event, 'wait', return_value=False):
            self.assertIsNone(await_model(rt))
        self.assertEqual([], router.posts)

    def test_managed_launch_defaults_to_five_minute_idle_sleep(self):
        with patch('v14.llama_launch._local_path', side_effect=lambda key, value: value):
            profile = {'executable': 'llama-server', 'models_dir': 'models', 'models_max': 1}
            args = server_arguments(profile, 'http://127.0.0.1:8080')
            self.assertEqual('300', args[args.index('--sleep-idle-seconds') + 1])
            self.assertEqual('1', args[args.index('--models-max') + 1])
            args = server_arguments(dict(profile, sleep_idle_seconds=60), 'http://127.0.0.1:8080')
            self.assertEqual('60', args[args.index('--sleep-idle-seconds') + 1])

    def test_router_failed_load_is_reported_without_repeating_dispatch(self):
        router = Router('unloaded')
        rt = router.setup_runtime()
        original_get = rt.http_get
        def get(url, **kwargs):
            if url.endswith('/models') and router.state == 'failed':
                return Response({'data': [{'id': 'selected', 'status': {
                    'value': 'unloaded', 'failed': True, 'exit_code': 137}}]})
            return original_get(url, **kwargs)
        def post(url, **kwargs):
            router.posts.append(url)
            router.state = 'failed'
            return Response({'success': True})
        rt.http_get = get
        rt.get_http_session = lambda: SimpleNamespace(post=post)
        cap = InferenceCapabilities(rt)
        result = prepare_model(cap, 'selected')
        self.assertEqual('LOAD_FAILED', result['state'])
        self.assertEqual('MODEL_LOAD_FAILED', result['failure']['reasonCode'])
        self.assertEqual(137, result['failure']['backendExitCode'])
        again = prepare_model(cap, 'selected', prior=result)
        self.assertEqual('LOAD_FAILED', again['state'])
        self.assertEqual(1, len(router.posts))
        observed = BackendReadiness().inspect(rt, 'selected')
        self.assertEqual('FAILED', observed['modelState'])
        self.assertEqual('MODEL_LOAD_FAILED', observed['reasonCode'])
        self.assertFalse(observed['generationReady'])
        self.assertTrue(observed['retryable'])

    def test_failed_model_can_be_retried_by_a_new_operation(self):
        router = Router('failed')
        rt = router.setup_runtime()
        original_get = rt.http_get
        def get(url, **kwargs):
            if url.endswith('/models') and router.state == 'failed':
                return Response({'data': [{'id': 'selected', 'status': {'value': 'unloaded', 'failed': True}}]})
            return original_get(url, **kwargs)
        rt.http_get = get
        self.assertIsNone(await_model(rt))
        self.assertEqual(1, len(router.posts))

    def test_downloading_is_pending_and_malformed_failure_is_not_exposed(self):
        self.assertEqual('LOADING', model_state({'status': {'value': 'downloading'}}))
        self.assertEqual('UNLOADED', model_state({'status': {'value': 'unloaded', 'failed': 'true'}}))

    def test_queued_async_load_failure_returns_backend_result(self):
        router = Router('unloaded')
        rt = router.setup_runtime()
        original_get = rt.http_get
        def get(url, **kwargs):
            if url.endswith('/models') and router.state == 'failed':
                return Response({'data': [{'id': 'selected', 'status': {
                    'value': 'unloaded', 'failed': True, 'exit_code': 1}}]})
            return original_get(url, **kwargs)
        def post(url, **kwargs):
            router.posts.append(url)
            router.state = 'loading'
            return Response({'success': True})
        rt.http_get = get
        rt.get_http_session = lambda: SimpleNamespace(post=post)
        stop = threading.Event()
        def finish_loading(_):
            router.state = 'failed'
            return False
        with patch.object(stop, 'wait', side_effect=finish_loading):
            result = await_queued_model(rt, 'failed-load', 'selected', 'principal', time.time() + 5,
                authorized=lambda _: True, draining=lambda: False, cancelled=stop)
        self.assertEqual(503, result[0])
        self.assertEqual('MODEL_LOAD_FAILED', result[1]['error']['code'])
        self.assertEqual(1, result[1]['error']['backendFailure']['backendExitCode'])
        self.assertEqual(1, len(router.posts))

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


class WorkloadResidencyTest(unittest.TestCase):
    def test_chat_waits_for_external_renderer_then_loads_once(self):
        router = Router('unloaded')
        rt = router.setup_runtime()
        rt.GATEWAY_DURABLE_JOBS = False
        rt.process_chat_payload = Mock(return_value=(200, {}))
        inference = rt.process_chat_payload
        ServiceState().install(rt)
        gate = rt.gateway_workload_residency = WorkloadResidency(rt)
        with gate.hold(('comfy', 8188, '3d'), time.monotonic() + 3):
            pass
        with patch('v14.image_comfy.Comfy') as backend:
            request = backend.return_value.call
            request.side_effect = [dict(queue_running=[['other']], queue_pending=[]),
                dict(queue_running=[], queue_pending=[]), dict(devices=[dict(vram_free=200, vram_total=16000)]),
                {}, dict(devices=[dict(vram_free=15000, vram_total=16000)])]
            result = rt.process_chat_payload({'model': 'selected', 'messages': []})
        self.assertEqual(200, result[0], result)
        self.assertEqual(['/queue', '/queue', '/system_stats', '/free', '/system_stats'],
                         [entry.args[0] for entry in request.call_args_list])
        self.assertEqual(1, len(router.posts))
        inference.assert_called_once()
        self.assertEqual(('text', 'selected'), gate.last)

    def test_cancel_while_waiting_for_studio_never_loads_chat_or_evicts(self):
        router = Router('unloaded')
        rt = router.setup_runtime()
        rt.GATEWAY_DURABLE_JOBS = False
        inference = rt.process_chat_payload = Mock()
        ServiceState().install(rt)
        gate = rt.gateway_workload_residency = WorkloadResidency(rt)
        with gate.hold(('comfy', 8188, '3d'), time.monotonic() + 3):
            pass
        stopped = threading.Event()
        def busy(path):
            stopped.set()
            return dict(queue_running=[], queue_pending=[['other']])
        with patch('v14.image_comfy.Comfy') as backend:
            backend.return_value.call.side_effect = busy
            status, _ = rt.process_chat_payload({'model': 'selected', 'messages': []}, hard_cancel_event=stopped)
            backend.return_value.call.assert_called_once_with('/queue')
        self.assertEqual(499, status)
        self.assertEqual(('comfy', 8188, '3d'), gate.last)
        self.assertFalse(gate.waiters)
        self.assertFalse(router.posts)
        inference.assert_not_called()

    def test_chat_to_image_and_back_reloads_the_exact_chat_model(self):
        router = Router('loaded')
        rt = router.setup_runtime()
        rt.GATEWAY_DURABLE_JOBS = False
        commands = []

        def get(url, **kwargs):
            if url.endswith('/slots'):
                self.assertEqual({'model': 'selected', 'autoload': 'false'}, kwargs['params'])
                return Response([{'is_processing': False}])
            return router.get(url, **kwargs)

        def post(url, **kwargs):
            self.assertEqual({'model': 'selected'}, kwargs['json'])
            commands.append(url.rsplit('/', 1)[1])
            if url.endswith('/models/unload'):
                router.state = 'unloaded'
                return Response({'success': True})
            return router.post(url, **kwargs)

        def inference(payload, *args):
            self.assertEqual('loaded', router.state)
            commands.append(payload['model'])
            return 200, {}

        rt.http_get = get
        rt.get_http_session = lambda: SimpleNamespace(post=post)
        rt.process_chat_payload = inference
        ServiceState().install(rt)
        chat = {'model': 'selected', 'messages': []}
        self.assertEqual(200, rt.process_chat_payload(chat)[0])
        with rt.gateway_workload_residency.hold(('comfy', 8188, 'scene'), time.monotonic() + 3):
            self.assertEqual('unloaded', router.state)
            commands.append('scene')
        with patch('v14.image_comfy.Comfy') as backend, patch('v14.model_lifecycle.time.sleep'):
            stats = dict(devices=[dict(vram_free=15000, vram_total=16000)])
            backend.return_value.call.side_effect = [dict(queue_running=[], queue_pending=[]), stats, {}, stats]
            self.assertEqual(200, rt.process_chat_payload(chat)[0])
            backend.return_value.call.assert_any_call('/free', json={'unload_models': True, 'free_memory': True})
        self.assertEqual(['selected', 'unload', 'scene', 'load', 'selected'], commands)

    def test_confirmed_idle_cpu_renderer_does_not_wait_for_gpu_memory(self):
        gate = WorkloadResidency(None)
        with gate.hold(('comfy', 8188, 'cpu-image'), time.monotonic() + 2):
            pass
        with patch('v14.image_comfy.Comfy') as backend, patch('v14.model_lifecycle.time.sleep') as sleep:
            request = backend.return_value.call
            request.side_effect = [dict(queue_running=[], queue_pending=[]), {'devices': [dict(type='cpu')]}, {}]
            with gate.hold(('text', 'next-model'), time.monotonic() + 2):
                self.assertEqual(gate.current, ('text', 'next-model'))
            sleep.assert_not_called()
            self.assertEqual(request.call_args_list, [call('/queue'), call('/system_stats'),
                call('/free', json={'unload_models': True, 'free_memory': True})])

    def test_switch_from_3d_to_image_waits_for_release_and_preserves_busy_queue(self):
        gate = WorkloadResidency(None)
        mesh = ('comfy', 8188, 'trellis2')
        image = ('comfy', 8188, 'checkpoint/test')
        with gate.hold(mesh, time.monotonic() + 3):
            pass
        with patch('v14.image_comfy.Comfy') as backend, patch('v14.model_lifecycle.time.sleep'):
            request = backend.return_value.call
            request.return_value = dict(queue_running=[['other']], queue_pending=[])
            with self.assertRaises(WorkloadSwitchError):
                with gate.hold(image, time.monotonic() + 3):
                    self.fail('An external prompt was active')
            request.assert_called_once_with('/queue')
            request.reset_mock()
            def memory(free, reserved):
                return {'devices': [dict(vram_free=free, vram_total=16000, torch_vram_total=reserved)]}
            queue = dict(queue_running=[], queue_pending=[])
            request.side_effect = [queue, memory(500, 12000), {}, memory(500, 12000), memory(9000, 200)]
            with gate.hold(image, time.monotonic() + 3):
                self.assertEqual(gate.current, image)
            self.assertEqual(request.call_args_list, [
                call('/queue'), call('/system_stats'), call('/free', json={'unload_models': True, 'free_memory': True}),
                call('/system_stats'), call('/system_stats')])
            request.side_effect = [queue, memory(9000, 0), {}, memory(9000, 0)]
            with gate.hold(mesh, time.monotonic() + 3):
                self.assertEqual(gate.current, mesh)

    def test_busy_comfy_switch_waits_then_observes_a_lost_release_reply(self):
        import httpx
        gate = WorkloadResidency(None)
        with gate.hold(('comfy', 8188, '3d'), time.monotonic() + 3):
            pass
        waiting = Mock()
        with patch('v14.image_comfy.Comfy') as backend, patch('v14.model_lifecycle.time.sleep'):
            request = backend.return_value.call
            request.side_effect = [
                dict(queue_running=[['other']], queue_pending=[]), dict(queue_running=[], queue_pending=[]),
                dict(devices=[dict(vram_free=100, vram_total=16000)]), httpx.ReadTimeout('lost receipt'),
                dict(devices=[dict(vram_free=13500, vram_total=16000)])]
            with gate.hold(('comfy', 8188, 'image'), time.monotonic() + 3, on_busy=waiting) as released:
                self.assertEqual(('comfy', 8188, '3d'), released)
            waiting.assert_called_once()
            self.assertEqual(['/queue', '/queue', '/system_stats', '/free', '/system_stats'],
                             [entry.args[0] for entry in request.call_args_list])

    def test_standalone_text_server_waits_for_sleep_without_loading_or_router_mutations(self):
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        request = rt.gateway_model_preparation.capabilities._json = Mock()
        with gate.hold(text_workload(rt, 'selected'), time.monotonic() + 3):
            pass
        rows = {'data': [{'id': 'selected'}]}
        request.side_effect = [rows, dict(model_alias='different', is_sleeping=True)]
        with self.assertRaises(WorkloadSwitchError):
            with gate.hold(('comfy', 8198, 'image'), time.monotonic() + 3):
                self.fail('a different model cannot prove sleep')
        request.side_effect = [rows, dict(model_alias='selected', is_sleeping=False),
                               dict(model_alias='selected', is_sleeping=True)]
        with patch('v14.model_lifecycle.time.sleep') as sleep:
            with gate.hold(('comfy', 8198, 'image'), time.monotonic() + 3):
                sleep.assert_called_once()
        self.assertTrue(all(x.args[0] == 'GET' and x.kwargs['params']['autoload'] == 'false'
                            for x in request.call_args_list))

    def test_standalone_idle_wait_backs_off_reads_without_delaying_cancellation(self):
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        text = text_workload(rt, 'selected')
        with gate.hold(text, time.monotonic() + 3):
            pass
        cancelled = threading.Event()
        probes, waits, pauses = [], [], []

        def read(method, url, **kwargs):
            self.assertEqual(method, 'GET')
            self.assertEqual(kwargs['params']['autoload'], 'false')
            if url.endswith('/models'):
                return {'data': [{'id': 'selected'}]}
            probes.append(url)
            return dict(model_alias='selected', is_sleeping=False)

        def delay(seconds):
            pauses.append(seconds)
            if len(pauses) == 6:
                cancelled.set()

        rt.gateway_model_preparation.capabilities._json = read
        with patch('v14.model_lifecycle.time.sleep', side_effect=delay), self.assertRaises(InterruptedError):
            with gate.hold(('comfy', 8198, 'image'), time.monotonic() + 10, cancelled.is_set,
                           on_idle_wait=waits.append):
                self.fail('Cancelled during the sleep countdown.')
        self.assertEqual(len(probes), 3)
        self.assertEqual(len(waits), len(probes))
        self.assertTrue(all(0 < seconds <= 10 for seconds in waits))
        self.assertTrue(all(0 < seconds <= .5 for seconds in pauses))
        self.assertEqual(text, gate.last)
        self.assertFalse(gate.users or gate.waiters)

    def test_switch_from_text_requires_idle_slots_and_actual_unload_readback(self):
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        request = Mock()
        rt.gateway_model_preparation.capabilities._json = request
        key = text_workload(rt, 'selected')
        with gate.hold(key, time.monotonic() + 3):
            pass
        def catalog(state):
            return {'data': [{'id': 'selected', 'status': {'value': state}}]}
        def switch():
            with gate.hold(('comfy', 8188, 'trellis2'), time.monotonic() + 3):
                return True
        request.side_effect = [catalog('loaded'), [{'is_processing': True}]]
        with self.assertRaises(WorkloadSwitchError):
            switch()
        self.assertTrue(all(item.args[0] == 'GET' for item in request.call_args_list))
        request.side_effect = [catalog('loaded'), [{'is_processing': False}], {'success': True},
                               catalog('loaded'), catalog('unloaded')]
        with patch('v14.model_lifecycle.time.sleep') as sleep:
            self.assertTrue(switch())
            sleep.assert_called_once()
        self.assertEqual(gate.last, ('comfy', 8188, 'trellis2'))
        posts = [item for item in request.call_args_list if item.args[0] == 'POST']
        self.assertEqual(posts, [call('POST', 'http://127.0.0.1:8080/models/unload', body={'model': 'selected'})])
        rt.LLAMA_BASE = 'https://example.org/v1'
        self.assertIsNone(text_workload(rt, 'selected'))

    def test_queued_switch_waits_out_busy_slots_and_reconciles_lost_reply_without_resending(self):
        from v14.execution_binding import ExecutionBindingError
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        with gate.hold(text_workload(rt, 'selected'), time.monotonic() + 3):
            pass
        lost = ExecutionBindingError('EXECUTION_BACKEND_UNAVAILABLE', 'Lost response')
        lost.retryable = True
        loaded = {'data': [{'id': 'selected', 'status': {'value': 'loaded'}}]}
        unloaded = {'data': [{'id': 'selected', 'status': {'value': 'unloaded'}}]}
        request = rt.gateway_model_preparation.capabilities._json = Mock(side_effect=[
            loaded, [{'is_processing': True}], loaded, [{'is_processing': False}], lost, loaded, unloaded])
        waiting = Mock()
        with patch('v14.model_lifecycle.time.sleep'):
            with gate.hold(('comfy', 8188, 'scene'), time.monotonic() + 3, on_busy=waiting):
                self.assertEqual(gate.current, ('comfy', 8188, 'scene'))
        waiting.assert_called_once_with()
        self.assertEqual([call('POST', 'http://127.0.0.1:8080/models/unload', body={'model': 'selected'})],
                         [c for c in request.call_args_list if c.args[0] == 'POST'])

    def test_cold_gateway_never_unloads_ambiguous_or_unmanaged_weights(self):
        import os
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        request = rt.gateway_model_preparation.capabilities._json = Mock()
        before = Mock()
        loaded = {'id': 'selected', 'status': {'value': 'loaded'}}
        with tempfile.TemporaryDirectory() as root, patch.dict(os.environ, GATEWAY_DESKTOP_ROOT=root):
            outside = Path(root) / 'unknown.gguf'
            outside.touch()
            models = Path(root) / 'local'
            models.mkdir()
            with patch('v14.llama_launch.supervised_profile', return_value={'models_dir': str(models)}):
                request.side_effect = [{'data': [loaded, dict(loaded, id='another')]},
                                       {'data': [loaded]}, dict(model_alias='selected', model_path=str(outside))]
                for _ in range(2):
                    gate.release_supervised_text(lambda: None, time.monotonic() + 3, before)
        before.assert_not_called()
        self.assertTrue(all(c.args[0] == 'GET' and c.kwargs['params']['autoload'] == 'false'
                            for c in request.call_args_list))

    def test_cancel_or_revoke_during_backend_probes_never_sends_free_or_unload(self):
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        stop = threading.Event()
        mesh = ('comfy', 8188, 'trellis2')
        text = text_workload(rt, 'selected')
        with gate.hold(text, time.monotonic() + 2):
            pass
        def probe(method, url, **kwargs):
            self.assertEqual('GET', method)
            if url.endswith('/slots'):
                stop.set()
                return [{'is_processing': False}]
            return {'data': [{'id': 'selected', 'status': {'value': 'loaded'}}]}
        rt.gateway_model_preparation.capabilities._json = Mock(side_effect=probe)
        with self.assertRaises(InterruptedError):
            with gate.hold(mesh, time.monotonic() + 2, stop.is_set):
                self.fail('cancelled while checking slots')
        self.assertEqual(gate.last, text)
        gate = WorkloadResidency(rt)
        with gate.hold(mesh, time.monotonic() + 2):
            pass
        stop.clear()
        def stats(path, **kwargs):
            if path == '/queue':
                return dict(queue_running=[], queue_pending=[])
            stop.set()
            return {}
        def validate():
            if stop.is_set():
                raise InterruptedError('revoked')
        with patch('v14.image_comfy.Comfy') as backend:
            backend.return_value.call.side_effect = stats
            with self.assertRaises(InterruptedError):
                with gate.hold(text, time.monotonic() + 2, validate=validate):
                    self.fail('revoked while checking GPU')
            self.assertEqual([call('/queue'), call('/system_stats')], backend.return_value.call.call_args_list)
        self.assertEqual(gate.last, mesh)
        self.assertFalse(gate.waiters)
        self.assertEqual(gate.users, 0)

    def test_ollama_expiry_targets_only_the_exact_local_digest_and_waits_for_removal(self):
        from v14.service import ServiceState
        rt = Router('loaded').setup_runtime()
        rt.GATEWAY_INFERENCE_PROVIDER = 'OLLAMA'
        local = dict(name='selected:latest', size=10, digest='a' * 64, details={'format': 'gguf'})
        tags = {'models': [local]}
        show = {'details': local['details'], 'model_info': {'general.architecture': 'llama'}}
        rt.process_chat_payload = Mock(return_value=(200, {}))
        service = ServiceState()
        service.install(rt)
        cap = rt.gateway_model_preparation.capabilities
        request = cap._json = Mock(return_value=tags)
        with patch('v14.image_comfy.Comfy') as comfy, patch('v14.model_lifecycle.time.sleep'):
            gate = rt.gateway_workload_residency = WorkloadResidency(rt)
            with gate.hold(('comfy', 8188, 'mesh'), time.monotonic() + 3):
                pass
            stats = {'devices': [dict(vram_free=15000, vram_total=16000)]}
            comfy.return_value.call.side_effect = [dict(queue_running=[], queue_pending=[]), stats, {}, stats]
            self.assertEqual(200, rt.process_chat_payload({'model': 'selected'})[0])
            self.assertEqual('ollama', gate.last[0])
            self.assertEqual(local['name'], gate.last[1])
            def switch():
                with gate.hold(('comfy', 8188, 'image'), time.monotonic() + 3):
                    pass
            request.side_effect = [{'models': [dict(local, digest='b' * 64)]}]
            with self.assertRaises(WorkloadSwitchError):
                switch()
            request.side_effect = [tags, dict(show, remote_host='cloud')]
            with self.assertRaises(WorkloadSwitchError):
                switch()
            self.assertFalse(any(x.args[1].endswith('/api/generate') for x in request.call_args_list))
            request.side_effect = [tags, show, tags, {'done': True}, tags, {'models': []}]
            switch()
            self.assertEqual([call('POST', 'http://127.0.0.1:8080/api/generate',
                                   body={'model': 'selected:latest', 'keep_alive': 0, 'stream': False})],
                              [x for x in request.call_args_list if x.args[1].endswith('/api/generate')])
            self.assertEqual(('comfy', 8188, 'image'), gate.last)
        request.side_effect = [{'models': [dict(local, remote_host='cloud')]}]
        self.assertIsNone(text_workload(rt, 'selected'))
        rt.LLAMA_BASE = 'https://example.org'
        self.assertIsNone(text_workload(rt, 'selected'))

    def test_revoked_or_replaced_durable_request_cannot_evict_render(self):
        from v14.conversations import fingerprint
        from v14.service import ServiceState
        for reason, expected in [('revoked', 403), ('cancelled', 499), ('changed', 409)]:
            with self.subTest(reason=reason):
                rt = Router('loaded').setup_runtime()
                rt.process_chat_payload = Mock()
                rt.GATEWAY_DURABLE_JOBS = True
                rt.job_registry_lock = threading.RLock()
                rt.job_registry = {'job': dict(status='queued', generation=1, cancellation_requested=reason == 'cancelled')}
                row = dict(dispatch_state='queued', principal='owner', accepted_at=time.time(), deadline=time.time() + 5,
                           binding_fingerprint=fingerprint([rt.LLAMA_BASE, 'other' if reason == 'changed' else 'selected']))
                rt.gateway_conversations = SimpleNamespace(pending_generation=lambda _: row)
                service = ServiceState()
                service.install(rt)
                service.authorized = lambda _: reason != 'revoked'
                releases = []
                gate = rt.gateway_workload_residency = WorkloadResidency(rt, releases.append)
                with gate.hold(('comfy', 8188, 'trellis2'), time.monotonic() + 2):
                    pass
                response = rt.process_chat_payload({'model': 'selected', '_gateway_job_id': 'job'})
                self.assertEqual(expected, response[0], response)
                self.assertEqual([], releases)
                self.assertEqual(0, gate.users)
                self.assertFalse(service.workers)

    def test_reconfigured_text_endpoint_cannot_unload_another_routers_model(self):
        rt = Router('loaded').setup_runtime()
        gate = WorkloadResidency(rt)
        with gate.hold(text_workload(rt, 'selected'), time.monotonic() + 3):
            pass
        rt.LLAMA_BASE = 'http://127.0.0.1:8081/v1'
        rt.gateway_model_preparation.capabilities._json = Mock()
        with self.assertRaises(WorkloadSwitchError):
            with gate.hold(('comfy', 8188, 'mesh'), time.monotonic() + 3):
                self.fail('Changed endpoint admitted')
        rt.gateway_model_preparation.capabilities._json.assert_not_called()

    def test_conflicting_or_replayed_operation_cannot_evict_the_resident_model(self):
        from v14.execution_binding import ExecutionBindingError
        rt = Router('unloaded').setup_runtime()
        with tempfile.TemporaryDirectory() as folder:
            rt.GATEWAY_DURABLE_JOBS = rt.durable_job_initialized = True
            rt.durable_job_lock = threading.RLock()
            rt._durable_connect = lambda: sqlite3.connect(str(Path(folder) / 'jobs.db'))
            service = rt.gateway_model_preparation = ModelPreparationService(InferenceCapabilities(rt))
            released = []
            gate = rt.gateway_workload_residency = WorkloadResidency(rt, released.append)
            def prepare(model):
                return prepare_with_workload(service, 'principal', model, 'operation', threading.Event())
            first = prepare('selected')
            self.assertEqual(first['state'], 'METADATA_QUALIFIED')
            with gate.hold(('comfy', 8188, 'trellis2'), time.monotonic() + 3):
                pass
            self.assertEqual(prepare('selected'), first)
            with self.assertRaises(ExecutionBindingError) as conflict:
                prepare('different')
            self.assertEqual(conflict.exception.code, 'MODEL_PREPARATION_OPERATION_CONFLICT')
            self.assertEqual(released, [text_workload(rt, 'selected')])
            self.assertEqual(gate.last, ('comfy', 8188, 'trellis2'))

    def test_cancelled_waiter_can_leave_while_another_switch_is_unloading(self):
        entered, resume = threading.Event(), threading.Event()
        def unload(_):
            entered.set()
            resume.wait(5)
        gate = WorkloadResidency(None, unload)
        def switch(model, cancelled):
            with gate.hold(('text', model), time.monotonic() + 5, cancelled):
                return model
        switch('a', lambda: False)
        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(switch, 'b', lambda: False)
            try:
                self.assertTrue(entered.wait(2))
                cancelled = pool.submit(switch, 'c', lambda: True)
                with self.assertRaises(InterruptedError):
                    cancelled.result(timeout=1)
            finally:
                resume.set()
            self.assertEqual(first.result(timeout=2), 'b')

    def test_switch_waits_for_all_users_and_releases_once(self):
        released = []
        gate = WorkloadResidency(None, released.append)
        deadline = lambda: time.monotonic() + 3
        with ThreadPoolExecutor(max_workers=1) as pool:
            with gate.hold(('text', 'a'), deadline()):
                with gate.hold(('text', 'a'), deadline()):
                    def switch():
                        with gate.hold(('comfy', 8188, 'trellis'), deadline()):
                            return True
                    future = pool.submit(switch)
                    self.assertFalse(future.done())
                self.assertFalse(future.done())
            self.assertTrue(future.result(timeout=3))
        self.assertEqual(released, [('text', 'a')])

    def test_failed_unload_never_admits_next_model(self):
        def fail(_):
            raise WorkloadSwitchError('busy')
        gate = WorkloadResidency(None, fail)
        with gate.hold(('comfy', 8188, 'trellis'), time.monotonic() + 2):
            pass
        with self.assertRaises(WorkloadSwitchError):
            with gate.hold(('text', 'a'), time.monotonic() + 2):
                self.fail('Unsafe switch')
        self.assertEqual(gate.users, 0)
        self.assertEqual(gate.last, ('comfy', 8188, 'trellis'))

    def test_expiry_during_unload_does_not_admit_or_record_next_model(self):
        now = 10.0
        released = []

        def unload(key):
            nonlocal now
            released.append(key)
            now = 21.0

        gate = WorkloadResidency(None, unload)
        with patch('v14.model_lifecycle.time.monotonic', side_effect=lambda: now):
            with gate.hold(('text', 'a'), 20.0):
                pass
            with self.assertRaises(InterruptedError):
                with gate.hold(('comfy', 8188, 'image'), 20.0):
                    self.fail('Expired work reached the renderer')
            self.assertEqual(0, gate.users)
            self.assertIsNone(gate.last)
            with gate.hold(('comfy', 8188, 'image'), 30.0):
                self.assertEqual(('comfy', 8188, 'image'), gate.current)
        self.assertEqual([('text', 'a')], released)

    def test_cancelled_switch_does_not_release_previous(self):
        released = []
        gate = WorkloadResidency(None, released.append)
        with gate.hold(('text', 'a'), time.monotonic() + 2):
            pass
        with self.assertRaises(InterruptedError):
            with gate.hold(('comfy', 8188, 'image'), time.monotonic() + 2, lambda: True):
                self.fail('Cancelled work admitted')
        self.assertEqual(released, [])


if __name__ == '__main__':
    unittest.main()
