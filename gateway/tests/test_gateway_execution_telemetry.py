"""Gateway request correlation, live measurements and local-only boundaries."""
import json
from pathlib import Path
import sys
import uuid
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from starlette.datastructures import Headers

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.control_server import proxy_permission
from desktop.control_store import ControlError
from desktop.host_metrics import gpu_rows
from gateway_security import current_device
from gateway_v13_runtime import GatewayContractError
from v14.conversations import generation_command_request
from v14.execution_binding import ExecutionBindingError
from v14.execution_telemetry import (
    ExecutionTelemetry, ID_HEADER, LOCAL_HEADER, OBSERVATION_HEADER, TRACE, STRICT,
    _measurements, _strict_weights, before_dispatch, model_session, observe, strict_http_session,
)
from v14.gateway_automatic import scoped_capabilities
from v14.identity import Principal
from v14.inference_device_memory import nvidia_host_sample

DEVICE = 'GPU-12345678-1234-1234-1234-123456789abc'
MODEL = 'qwen3.8-turbofc-48k'
URL = 'http://127.0.0.1:8080/v1/chat/completions'
ID = '128d0218-1214-48ab-84bc-c23f40848b66'


class ExecutionTelemetryTests(unittest.TestCase):
    def setUp(self):
        self.runtime = SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080', GATEWAY_INFERENCE_PROVIDER='LLAMA',
                                       GATEWAY_DURABLE_JOBS=True,
                                       gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gw_' + '6' * 32))
        self.now = 100.0
        self.monitor = ExecutionTelemetry(self.runtime, SimpleNamespace(instance_id='3' * 32), clock=lambda: self.now)
        self.monitor.sample_at = self.now
        self.owner = Principal('paired:a', frozenset({'chat', 'tools', 'owner'}))
        marker = current_device.set(self.owner.id)
        self.addCleanup(current_device.reset, marker)

    def sample(self):
        return self.monitor.snapshot(self.owner.id, ID)

    def test_separate_admission_dispatch_output_and_measured_confirmation(self):
        payload = {'model': MODEL, 'messages': [{'content': 'private prompt'}]}
        self.monitor.bind(Headers({ID_HEADER: ID}), payload, self.owner)
        self.assertEqual('IDLE', self.sample()['state'])
        def run(request):
            self.assertEqual('ADMITTED', self.sample()['state'])
            self.assertFalse(model_session(lambda: None).trust_env)
            wire = dict(model=MODEL, stream=True)
            before_dispatch(URL, wire)
            self.assertTrue(wire['timings_per_token'])
            observe({'model': MODEL, 'timings': {'prompt_n': 120, 'prompt_ms': 60, 'predicted_n': 5, 'predicted_ms': 100}})
            sample = self.sample()
            self.assertEqual('DISPATCHED', sample['state'])
            self.assertEqual(2000, sample['promptTps'])
            self.assertEqual(50, sample['generationTps'])
            self.assertEqual(5, sample['outputTokens'])
            self.assertEqual('IDLE', self.monitor.snapshot('paired:b', ID)['state'])
            self.assertEqual('IDLE', self.monitor.snapshot('paired:a', '2'*32)['state'])
            observe({'model': MODEL, 'usage': {'prompt_tokens': 145, 'completion_tokens': 9},
                     'timings': {'predicted_per_second': 41.2}}, final=True)
            return 200, {'content': 'private answer'}
        self.assertEqual(200, self.monitor.wrap(run)(payload)[0])
        self.assertEqual('VERIFIED', self.sample()['state'])
        self.assertEqual(145, self.sample()['inputTokens'])
        self.assertEqual(9, self.sample()['outputTokens'])
        self.assertEqual(41.2, self.sample()['generationTps'])
        self.assertNotIn('private', json.dumps(self.sample()))
        self.assertNotIn(ID, str(self.monitor.desktop_summary()))
        self.assertNotIn(MODEL, str(self.monitor.desktop_summary()))
        self.assertEqual(9, self.monitor.desktop_summary()['outputTokens'])
        self.now += 601
        self.assertEqual({}, self.monitor.desktop_summary())
        self.monitor.sample_at = self.now
        self.assertEqual('IDLE', self.sample()['state'])
        self.assertIsNone(model_session(lambda: None))

    def test_nonlocal_provider_preserves_response_without_claiming_identity_or_local_execution(self):
        self.runtime.LLAMA_BASE = 'https://backend.example/v1'
        payload = {'model': 'alias'}
        self.monitor.bind(Headers({ID_HEADER: ID}), payload, self.owner)
        self.assertFalse(self.sample()['localBackend'])
        def run(request):
            body = {'model': 'alias', 'stream': True}
            before_dispatch('https://backend.example/v1/chat/completions', body)
            self.assertNotIn('timings_per_token', body)
            self.assertEqual('default', model_session(lambda: 'default'))
            observe({'model': 'provider/snapshot'}, final=True)
            return 200, {'content': 'response'}
        self.assertEqual((200, {'content': 'response'}), self.monitor.wrap(run)(payload))
        self.assertEqual('MISMATCH', self.sample()['state'])
        self.assertNotIn('provider/snapshot', str(self.sample()))
        with self.assertRaises(ExecutionBindingError):
            self.monitor.bind(Headers({ID_HEADER: ID, LOCAL_HEADER: '1'}), dict(model=MODEL), self.owner)

    def test_no_active_invocation_and_failed_or_unreported_results_cannot_verify(self):
        payload = {TRACE: ID, 'model': MODEL}
        self.monitor.wrap(lambda req: (200, {}))(payload)
        self.assertEqual('UNVERIFIED', self.sample()['state'])
        def fail(request):
            before_dispatch(URL, request)
            observe({'model': MODEL}, final=True)
            return 500, {}
        self.monitor.wrap(fail)(payload)
        self.assertEqual('FAILED', self.sample()['state'])
        def unreported(request):
            before_dispatch(URL, request)
            observe({'usage': {'completion_tokens': 400}}, final=True)
            return 200, {}
        with patch('v14.execution_telemetry._strict_weights'):
            self.assertEqual(502, self.monitor.wrap(unreported)(dict(payload, **{STRICT: True}))[0])
        self.assertEqual('UNVERIFIED', self.sample()['state'])

    def test_local_lease_blocks_model_origin_replacement_and_remote_response(self):
        payload = {TRACE: ID, STRICT: True, 'model': MODEL}
        with patch('v14.execution_telemetry._strict_weights') as weights:
            for url, model in [(URL, 'other'), ('https://cloud.example/v1/chat/completions', MODEL)]:
                with self.assertRaises(GatewayContractError):
                    self.monitor.wrap(lambda req: before_dispatch(url, {'model': model}))(payload)
                self.assertEqual('MISMATCH', self.sample()['state'])
            weights.assert_not_called()
            def replaced(request):
                before_dispatch(URL, request)
                observe({'model': MODEL, 'remote_host': 'https://cloud.example'}, final=True)
            with self.assertRaises(GatewayContractError):
                self.monitor.wrap(replaced)(payload)
            self.assertEqual('MISMATCH', self.sample()['state'])
            self.assertFalse(self.sample()['localBackend'])
            self.assertNotIn('cloud.example', str(self.sample()))

    def test_router_binds_model_alias_independently_of_gguf_filename(self):
        catalog = {'data': [{'id': MODEL}, {'id': 'other'}]}
        good = {'model_alias': MODEL, 'model_path': r'D:\AI Models\TurboFCFusion-v2.gguf'}
        with patch('v14.execution_telemetry._json', side_effect=[catalog, good]) as request:
            _strict_weights(self.runtime.LLAMA_BASE, MODEL, 'LLAMA')
            self.assertIn('model=' + MODEL, request.call_args.args[2])
            self.assertIn('autoload=false', request.call_args.args[2])
        for bad in ({'model_path': 'ambiguous.gguf'}, dict(good, model_alias='other'),
                    dict(good, remote_model='cloud'), dict(good, model_path='https://other/path.gguf'),
                    dict(good, model_path=r'\\network\remote.gguf')):
            with patch('v14.execution_telemetry._json', side_effect=[catalog, bad]), self.assertRaises(ExecutionBindingError):
                _strict_weights(self.runtime.LLAMA_BASE, MODEL, 'LLAMA')

    def test_unpaired_lan_turn_has_only_its_peer_bound_receipt_and_no_host_sensors(self):
        shared = Principal('network:shared', frozenset({'chat', 'tools', 'jobs'}))
        caps = scoped_capabilities({'features': {}, 'contracts': {}}, shared)
        self.assertTrue(caps['features']['execution_telemetry_v1'])
        self.assertFalse(caps['features']['automatic_gateway_v1'])
        self.assertFalse(caps['contracts']['exclusiveTools'])
        peer, trace = '192.168.1.17', str(uuid.uuid4())
        with self.assertRaises(ExecutionBindingError):
            self.monitor.snapshot(shared.id, None, peer)
        with self.assertRaises(ExecutionBindingError):
            self.monitor.bind(Headers({ID_HEADER: 'a' * 32}), {'model': MODEL}, shared, peer)
        key = uuid.uuid4().hex
        for missing in (None, 'invalid'):
            with self.assertRaises(ExecutionBindingError):
                self.monitor.snapshot(shared.id, trace, peer, missing)
            headers = {ID_HEADER: trace}
            if missing:
                headers[OBSERVATION_HEADER] = missing
            with self.assertRaises(ExecutionBindingError):
                self.monitor.bind(Headers(headers), {'model': MODEL}, shared, peer)
        payload = {'model': MODEL}
        self.monitor.bind(Headers({ID_HEADER: trace, LOCAL_HEADER: '1', OBSERVATION_HEADER: key}), payload, shared, peer)
        self.assertNotIn(key, str(payload))
        self.assertNotIn(trace, str(payload))
        self.assertNotIn(peer, str(payload))
        def run(request):
            with self.assertRaises(ExecutionBindingError):
                strict_http_session().post('https://cloud.example/v1/chat/completions/input_tokens')
            before_dispatch(URL, request)
            observe({'model': MODEL, 'usage': {'completion_tokens': 5}}, final=True)
            return 200, {}
        self.monitor.hardware = {'gpuPercent': 65}
        marker = current_device.set(shared.id)
        try:
            with patch('v14.execution_telemetry._strict_weights') as probe:
                self.assertEqual(200, self.monitor.wrap(run)(payload)[0])
                probe.assert_called_once()
        finally:
            current_device.reset(marker)
        own = self.monitor.snapshot(shared.id, trace, peer, key)
        self.assertNotIn(key, str(own))
        self.assertEqual('3' * 32, own['gatewayId'])
        self.assertEqual('VERIFIED', own['state'])
        self.assertEqual(5, own['outputTokens'])
        self.assertNotIn('gpuPercent', own)
        for token, address, secret in [(trace, '192.168.1.18', key), (str(uuid.uuid4()), peer, key),
                                       (trace, peer, uuid.uuid4().hex)]:
            other = self.monitor.snapshot(shared.id, token, address, secret)
            self.assertEqual('IDLE', other['state'])
            self.assertNotIn('model', other)
            self.assertNotIn('outputTokens', other)

    def test_trace_cannot_relax_identity_or_strict_policy(self):
        base = {'features': {}, 'contracts': {}}
        self.assertTrue(scoped_capabilities(base, self.owner)['features']['execution_telemetry_v1'])
        for principal in (Principal('network:shared', frozenset({'chat'})), Principal('paired:b', frozenset({'chat', 'tools'}))):
            self.assertFalse(scoped_capabilities(base, principal)['features']['execution_telemetry_v1'])
            with self.assertRaises(ExecutionBindingError):
                self.monitor.bind(Headers({ID_HEADER: ID}), dict(model=MODEL), principal)
        for headers in ({LOCAL_HEADER: '1'}, {ID_HEADER: 'invalid'}, {LOCAL_HEADER: '0', ID_HEADER: ID}):
            with self.assertRaises(ExecutionBindingError):
                self.monitor.bind(Headers(headers), dict(model=MODEL), self.owner)
        for internal in (TRACE, STRICT):
            with self.assertRaises(ExecutionBindingError):
                self.monitor.bind(Headers(), {internal: 'injected'}, self.owner)
        owner = {'role': 'owner', 'repositories': '[]'}
        proxy_permission('/gateway/telemetry', 'GET', {}, owner)
        with self.assertRaises(ControlError):
            proxy_permission('/gateway/telemetry', 'GET', {}, dict(owner, role='viewer'))
        with self.assertRaises(ControlError):
            proxy_permission('/gateway/telemetry', 'POST', {}, owner)
        self.assertEqual({STRICT: True}, generation_command_request({TRACE: ID, STRICT: True}))

    def test_gpu_sensor_errors_stay_unknown_and_multi_adapter_is_not_guessed(self):
        with patch('v14.inference_device_memory.shutil.which', return_value='/driver/nvidia-smi'), \
                patch('desktop.repository_validation.run') as run:
            run.return_value = f'{DEVICE}, 16384, 10241, 93, 58, 156.15'.encode()
            sample = nvidia_host_sample(self.runtime)
            self.assertEqual(dict(gpuScope='HOST_DEVICE', vramTotalMiB=16384, vramUsedMiB=10241,
                                  gpuPercent=93, temperatureC=58, powerW=156.15), sample)
            self.assertNotIn(DEVICE, str(sample))
            self.assertNotIn('--id=', ' '.join(run.call_args.args[0]))
            run.return_value = f'{DEVICE}, 16384, 0, 0, N/A, N/A'.encode()
            sample = nvidia_host_sample(self.runtime)
            self.assertEqual(0, sample['gpuPercent'])
            self.assertNotIn('temperatureC', sample)
            self.assertNotIn('powerW', sample)
            run.return_value = run.return_value + b'\n' + run.return_value
            with self.assertRaises(ValueError):
                nvidia_host_sample(self.runtime)
        self.assertEqual([dict(name='NVIDIA', gpuPercent=0, vramMiB=100, vramTotalMiB=16384, powerW=86.2)],
                         list(gpu_rows('NVIDIA, 0, 100, 16384, N/A, 86.2')))

    def test_measurements_never_invent_token_counts_from_characters_or_elapsed_time(self):
        bad = {'usage': {'prompt_tokens': -4, 'completion_tokens': True},
               'timings': {'predicted_n': -3, 'predicted_per_second': float('nan'), 'prompt_ms': 10},
               'characters': 1000}
        self.assertEqual({}, _measurements(bad))
        self.assertEqual({'inputTokens': 54}, _measurements({'usage': {'prompt_tokens': 54}, 'timings': {'prompt_ms': 10}}))


if __name__ == '__main__':
    unittest.main()
