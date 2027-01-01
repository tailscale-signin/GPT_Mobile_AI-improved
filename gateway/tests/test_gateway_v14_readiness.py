"""Readiness evidence is authenticated-route/model specific and never an inference replay."""
import hashlib
import json
from pathlib import Path
import sys
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import weakref
import gc
from concurrent.futures import ThreadPoolExecutor

import requests
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.health import BackendReadiness, readiness
from v14.journal import SCHEMA_VERSION
from v14.service import ServiceState


def response(status, body=None):
    return Mock(status_code=status, iter_content=Mock(side_effect=lambda size: iter([json.dumps(body or {}).encode()])))


def runtime(get):
    return SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080', http_get=get, requests=requests,
                           reset_http_session=Mock(), GATEWAY_DURABLE_JOBS=False, GATEWAY_VERSION='15.0.0')


class BackendReadinessTests(unittest.TestCase):
    def test_restricted_health_and_live_catalog_are_not_generation_readiness(self):
        get = Mock(side_effect=[response(403), response(200, {'data': [{'id': 'selected'}]}), response(403)])
        state = ServiceState(2)
        result = readiness(runtime(get), state, 'selected')
        self.assertFalse(result['ready'])
        self.assertEqual('restricted', result['checks']['backend'])
        self.assertTrue(result['capabilities']['networkReachable'])
        self.assertTrue(result['capabilities']['modelAvailable'])
        self.assertFalse(result['capabilities']['generationReady'])
        self.assertEqual('restricted', result['capabilities']['metadataAccess'])
        self.assertEqual(hashlib.sha256(b'selected').hexdigest(), result['capabilities']['selectedModelDigest'])
        self.assertEqual(state.instance_id, result['instanceId'])
        for call in get.call_args_list:
            self.assertEqual({'model': 'selected', 'autoload': 'false'}, call.kwargs['params'])
            self.assertEqual((0.5, 1), call.kwargs['timeout'])

    def test_a_different_listed_model_cannot_substitute_for_selected_profile(self):
        get = Mock(side_effect=[response(200), response(200, {'data': [{'id': 'other'}]})])
        result = readiness(runtime(get), ServiceState(2), 'selected')
        self.assertFalse(result['ready'])
        self.assertTrue(result['capabilities']['generationReady'])
        self.assertFalse(result['capabilities']['modelAvailable'])

    def test_switching_profiles_reuses_each_models_short_cache_and_refreshes_after_expiry(self):
        clock = [0]
        get = Mock(side_effect=lambda url, **kwargs: response(200, {'data': [{'id': kwargs['params']['model']}]}))
        probe = BackendReadiness(now=lambda: clock[0])
        backend = runtime(get)
        self.assertTrue(probe.inspect(backend, 'first')['modelAvailable'])
        self.assertTrue(probe.inspect(backend, 'second')['modelAvailable'])
        self.assertTrue(probe.inspect(backend, 'first')['modelAvailable'])
        self.assertEqual(6, get.call_count)
        clock[0] = 4
        probe.inspect(backend, 'first')
        self.assertEqual(9, get.call_count)

    def test_parallel_profile_checks_share_one_bounded_probe(self):
        started, release = threading.Event(), threading.Event()
        def get(url, **kwargs):
            if url.endswith('/health'):
                started.set()
                release.wait(2)
            return response(200, {'data': [{'id': 'selected'}]})
        transport = Mock(side_effect=get)
        probe, backend = BackendReadiness(), runtime(transport)
        with ThreadPoolExecutor(max_workers=5) as workers:
            pending = [workers.submit(probe.inspect, backend, 'selected') for _ in range(5)]
            self.assertTrue(started.wait(1))
            release.set()
            self.assertTrue(all(future.result(timeout=3)['modelAvailable'] for future in pending))
        self.assertEqual(3, transport.call_count)

    def test_cached_model_evidence_keeps_original_time_and_monotonic_age(self):
        clock = [10.0]
        transport = Mock(side_effect=lambda url, **kwargs: response(200, {'data': [{'id': 'selected'}]}))
        probe, backend = BackendReadiness(now=lambda: clock[0]), runtime(transport)
        with patch('v14.health.time.time', return_value=1000):
            first = probe.inspect(backend, 'selected')
        clock[0] = 11.25
        with patch('v14.health._backend_readiness', probe), patch('v14.health.time.time', return_value=2000):
            cached = readiness(backend, ServiceState(2), 'selected')
        self.assertEqual(1000000, first['observedAtMs'])
        self.assertEqual(0, first['observationAgeMs'])
        self.assertEqual(1000000, cached['capabilities']['observedAtMs'])
        self.assertEqual(1250, cached['capabilities']['observationAgeMs'])
        self.assertEqual(1000000, cached['components']['selectedModel']['observedAtMs'])
        self.assertEqual(1250, cached['components']['selectedModel']['observationAgeMs'])
        self.assertEqual(2000000, cached['serverTimeMs'])
        self.assertEqual(3, transport.call_count)
        clock[0] = 14.0
        with patch('v14.health.time.time', return_value=2001):
            refreshed = probe.inspect(backend, 'selected')
        self.assertEqual(2001000, refreshed['observedAtMs'])
        self.assertEqual(0, refreshed['observationAgeMs'])
        self.assertEqual(6, transport.call_count)

    def test_cache_retains_transport_identity_only_for_its_bounded_lifetime(self):
        probe = BackendReadiness()
        def transport(url, **kwargs):
            return response(200, {'data': [{'id': kwargs['params']['model']} ]})
        reference = weakref.ref(transport)
        probe.inspect(runtime(transport), 'original')
        del transport
        gc.collect()
        self.assertIsNotNone(reference())
        for index in range(64):
            get = Mock(side_effect=lambda url, **kwargs: response(200, {'data': [{'id': kwargs['params']['model']}]}))
            probe.inspect(runtime(get), str(index))
        gc.collect()
        self.assertEqual(64, len(probe.entries))
        self.assertIsNone(reference())

    def test_disconnected_health_resets_socket_but_only_performs_read_only_checks(self):
        get = Mock(side_effect=[requests.ConnectionError('socket closed'), response(200, {'data': [{'id': 'selected'}]}),
                                response(200, {'model_alias': 'selected'})])
        backend = runtime(get)
        result = BackendReadiness().inspect(backend, 'selected')
        self.assertFalse(result['generationReady'])
        self.assertTrue(result['modelAvailable'])
        backend.reset_http_session.assert_called_once_with()
        self.assertEqual(3, get.call_count)

    def test_each_gateway_restart_has_a_new_runtime_identity(self):
        first, second = ServiceState(2), ServiceState(2)
        self.assertNotEqual(first.instance_id, second.instance_id)
        self.assertRegex(first.instance_id, '^[a-f0-9]{32}$')

    def test_model_load_is_distinct_and_oversized_metadata_cannot_claim_availability(self):
        oversized = Mock(status_code=200, iter_content=Mock(side_effect=lambda size: iter([b'x' * (1024 * 1024 + 1)])))
        get = Mock(side_effect=[response(503, {'error': {'message': 'Loading model'}}), oversized])
        result = readiness(runtime(get), ServiceState(1), 'selected')
        self.assertFalse(result['ready'])
        self.assertEqual('LOADING', result['components']['selectedModel']['state'])
        self.assertIsNone(result['capabilities']['modelAvailable'])
        for call in get.call_args_list:
            self.assertTrue(call.kwargs['stream'])
            self.assertFalse(call.kwargs['allow_redirects'])
        oversized.close.assert_called_once()


    def test_sleeping_model_can_queue_preparation_and_is_reported_retryable(self):
        class Cursor:
            def fetchone(self):
                return None

        class Connection:
            def execute(self, *args):
                return Cursor()
            def close(self):
                pass

        backend = {
            'networkReachable': True, 'modelAvailable': True, 'generationReady': False,
            'modelLoaded': False, 'modelState': 'SLEEPING', 'backend': 'unavailable',
            'reasonCode': 'SELECTED_MODEL_NOT_LOADED', 'retryable': False,
        }
        runtime_state = runtime(Mock())
        runtime_state.GATEWAY_DURABLE_JOBS = True
        runtime_state.durable_job_initialized = True
        runtime_state.durable_job_lock = threading.RLock()
        runtime_state._durable_connect = Connection
        runtime_state.durable_write_healthy = True
        runtime_state.gateway_durable_queue_installed = True
        runtime_state.gateway_model_preparation = object()
        runtime_state.GATEWAY_INFERENCE_PROVIDER = 'LLAMA'
        runtime_state.GATEWAY_VERSION = 'test'
        service = SimpleNamespace(snapshot=lambda: {
            'draining': False, 'maxWorkers': 2, 'activeWorkers': 0, 'queueAvailable': True,
        }, instance_id='a' * 32)

        with patch('v14.health.schema_version', return_value=SCHEMA_VERSION):
            with patch('v14.health._backend_readiness') as probe:
                probe.inspect.return_value = dict(backend)
                result = readiness(runtime_state, service, 'selected')

        self.assertFalse(result['ready'])
        self.assertTrue(result['capabilities']['canQueue'])
        self.assertTrue(result['capabilities']['canAccept'])
        self.assertTrue(result['retryable'])
        self.assertEqual('SELECTED_MODEL_NOT_LOADED', result['reasonCode'])


if __name__ == '__main__':
    unittest.main()
