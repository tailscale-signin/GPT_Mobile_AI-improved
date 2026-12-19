"""Production NVIDIA observation and selected-request memory admission fences."""
import copy
from pathlib import Path
import sys
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.execution_binding import configured_route
from v14.inference_device_memory import device_memory_snapshot, nvidia_memory
from v14.inference_resources import MIB, MemoryObserver, admission
from v14.inference_scheduler import FairInferenceScheduler
import test_gateway_selected_execution as fixtures

DEVICE = 'GPU-12345678-1234-1234-1234-123456789abc'
OTHER_DEVICE = 'GPU-12345678-1234-1234-1234-123456789def'


def host():
    return {'origin': 'MEASURED', 'total_bytes': 8192 * MIB, 'available_bytes': 4096 * MIB,
            'reserve_bytes': 64 * MIB, 'observed_monotonic': time.monotonic()}


def qualify(runtime, capability=None):
    if capability is None:
        route = configured_route(runtime, 'LLAMA')
        capability = dict(backend_endpoint_identity=route['endpoint_identity'], requested_model_id='A',
                          model_revision='weights', template_digest='template', backend_build='build', context_tokens=8192,
                          runtime_config_revision=route['runtime_config_revision'])
    runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = dict(capability, schema_version=1, origin='QUALIFIED_RUNTIME_MEASUREMENT',
        memory_domain='DEVICE', kv_bytes_per_token=16384, workspace_bytes=2 * MIB, device_uuid=DEVICE)
    return capability


class DeviceMemoryObserverTests(unittest.TestCase):
    def setUp(self):
        self.runtime = SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080', GATEWAY_INFERENCE_PROVIDER='LLAMA')
        self.capability = qualify(self.runtime)

    def test_default_observer_uses_exact_qualified_gpu_and_preserves_host_domain(self):
        with patch('v14.inference_device_memory.nvidia_memory', return_value=dict(total_bytes=16384 * MIB, available_bytes=4096 * MIB)) as probe:
            observer = MemoryObserver(self.runtime, host=host)
            observed = observer()
            probe.assert_called_once_with(DEVICE)
            self.assertEqual('MEASURED', observed['backend']['origin'])
            self.assertEqual('NVIDIA_SMI', observed['backend']['source'])
            self.assertEqual(4096 * MIB, observed['backend']['available_bytes'])
            self.assertEqual(256 * MIB, observed['backend']['reserve_bytes'])
            self.assertEqual(8192 * MIB, observed['host']['total_bytes'])
            self.assertNotIn(DEVICE, str(observed))
            observed['backend']['available_bytes'] = 1
            self.assertEqual(4096 * MIB, observer()['backend']['available_bytes'])
            probe.assert_called_once()

    def test_driver_command_is_read_only_bounded_and_does_not_inherit_credentials(self):
        raw = (DEVICE + ', 16384, 4096\n').encode()
        executable = str(Path('driver installation') / 'nvidia-smi')
        with patch('v14.inference_device_memory.shutil.which', return_value=executable), \
                patch('desktop.repository_validation.run', return_value=raw) as native:
            self.assertEqual(dict(total_bytes=16384 * MIB, available_bytes=4096 * MIB), nvidia_memory(DEVICE))
        args, kwargs = native.call_args
        self.assertEqual([str(Path(executable).resolve()), '--id=' + DEVICE,
                          '--query-gpu=uuid,memory.total,memory.free', '--format=csv,noheader,nounits'], args[0])
        self.assertEqual(2, kwargs['timeout'])
        self.assertEqual(4096, kwargs['maximum'])
        self.assertTrue(kwargs['raw_output'])
        self.assertLessEqual(set(kwargs['env']), {'PATH', 'LANG', 'LC_ALL', 'SystemRoot'})

    def test_dashboard_gpu_observation_is_bounded_and_identity_fenced(self):
        from v14.activity import ActivityTracker, gpu_resource_snapshot
        tracker = ActivityTracker()
        clock = [100.0]
        raw = (DEVICE + ', 16384, 4096, 42, 67\n').encode()
        with patch('v14.inference_device_memory.shutil.which', return_value='/opt/driver/nvidia-smi'), \
                patch('desktop.repository_validation.run', return_value=raw) as native:
            observed = gpu_resource_snapshot(self.runtime, tracker, clock=lambda: clock[0])
            self.assertEqual(42, observed['utilizationPercent'])
            self.assertEqual(67, observed['temperatureCelsius'])
            self.assertEqual(4096 * MIB, observed['availableBytes'])
            self.assertNotIn(DEVICE, str(observed))
            clock[0] += 2
            self.assertEqual(2000, gpu_resource_snapshot(self.runtime, tracker, clock=lambda: clock[0])['sampleAgeMs'])
            native.assert_called_once()
            self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE['device_uuid'] = OTHER_DEVICE
            self.assertIsNone(gpu_resource_snapshot(self.runtime, tracker, clock=lambda: clock[0]))
            self.assertEqual(2, native.call_count)
            self.runtime.LLAMA_BASE = 'http://10.0.0.4:8080'
            self.assertIsNone(gpu_resource_snapshot(self.runtime, tracker, clock=lambda: clock[0]))
            self.assertEqual(2, native.call_count)

    def test_dashboard_missing_utilization_preserves_measured_vram(self):
        raw = (DEVICE + ', 16384, 4096, N/A\n').encode()
        with patch('v14.inference_device_memory.shutil.which', return_value='/opt/driver/nvidia-smi'), \
                patch('desktop.repository_validation.run', return_value=raw):
            self.assertEqual(dict(total_bytes=16384 * MIB, available_bytes=4096 * MIB),
                             nvidia_memory(DEVICE, include_utilization=True))

    def test_missing_wrong_multiple_or_invalid_driver_observation_never_qualifies(self):
        rows = [b'', b'N/A', (OTHER_DEVICE + ', 100, 50').encode(),
                (DEVICE + ', 100, 50\n' + OTHER_DEVICE + ', 100, 50').encode(),
                (DEVICE + ', 100, 101').encode(), (DEVICE + ', 100, -1').encode(),
                (DEVICE + ', 0, 0').encode(), (DEVICE + ', N/A, N/A').encode(), b'x' * 4097]
        for raw in rows:
            with self.subTest(raw=raw[:80]), patch('v14.inference_device_memory.shutil.which', return_value='/opt/driver/nvidia-smi'), \
                    patch('desktop.repository_validation.run', return_value=raw):
                observed = device_memory_snapshot(self.runtime)
                self.assertEqual('UNKNOWN', observed['origin'])
                self.assertNotIn('available_bytes', observed)

    def test_remote_backend_unqualified_uuid_and_changed_route_do_not_query_local_gpu(self):
        profile = copy.deepcopy(self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE)
        variations = [dict(device_uuid='0'), dict(device_uuid=DEVICE + ',1'), dict(device_uuid=None),
                      dict(device_reserve_bytes=-1), dict(runtime_config_revision='stale'),
                      dict(backend_endpoint_identity='other')]
        with patch('v14.inference_device_memory.nvidia_memory') as probe:
            for change in variations:
                self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = dict(profile, **change)
                self.assertEqual('UNKNOWN', device_memory_snapshot(self.runtime)['origin'])
            self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = profile
            self.runtime.LLAMA_BASE = 'http://10.0.0.4:8080'
            qualify(self.runtime)
            self.assertEqual('UNKNOWN', device_memory_snapshot(self.runtime)['origin'])
            probe.assert_not_called()

    def test_profile_replacement_invalidates_cache_and_inflight_measurement(self):
        now = [100.0]
        observer = MemoryObserver(self.runtime, clock=lambda: now[0], host=host)
        with patch('v14.inference_device_memory.nvidia_memory', return_value=dict(total_bytes=1024 * MIB, available_bytes=512 * MIB)) as probe:
            first = observer()['backend']
            self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE['device_uuid'] = OTHER_DEVICE
            second = observer()['backend']
            self.assertEqual(2, probe.call_count)
            self.assertNotEqual(first['profile_digest'], second['profile_digest'])
        def change_profile(device):
            self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE['workspace_bytes'] += 1
            return dict(total_bytes=1024 * MIB, available_bytes=512 * MIB)
        self.assertEqual('DEVICE_OBSERVATION_CHANGED', device_memory_snapshot(self.runtime, probe=change_profile)['reason'])

    def test_timeout_or_slow_driver_result_cannot_reuse_previous_capacity(self):
        now = [100.0]
        observer = MemoryObserver(self.runtime, clock=lambda: now[0], host=host)
        with patch('v14.inference_device_memory.nvidia_memory', return_value=dict(total_bytes=1024 * MIB, available_bytes=512 * MIB)):
            self.assertEqual('MEASURED', observer()['backend']['origin'])
        now[0] += 1
        with patch('v14.inference_device_memory.nvidia_memory', side_effect=TimeoutError('private driver message')):
            value = observer()['backend']
            self.assertEqual('UNKNOWN', value['origin'])
            self.assertNotIn('private', str(value))
        def slow(device):
            now[0] += 3
            return dict(total_bytes=1024 * MIB, available_bytes=512 * MIB)
        self.assertEqual('DEVICE_OBSERVATION_CHANGED', device_memory_snapshot(self.runtime, clock=lambda: now[0], probe=slow)['reason'])

    def test_real_scheduler_reserves_device_headroom_for_each_active_request(self):
        values = admission(self.runtime, 2000, 1000, self.capability)
        scheduler = FairInferenceScheduler(3, memory=MemoryObserver(self.runtime, host=host))
        with patch('v14.inference_device_memory.nvidia_memory', return_value=dict(total_bytes=16384 * MIB, available_bytes=300 * MIB)):
            first = scheduler.acquire('interactive', **values)
            second = scheduler.acquire('background', **values)
            try:
                with self.assertRaises(TimeoutError) as blocked:
                    scheduler.acquire('interactive', timeout=.06, **values)
                self.assertEqual('DEVICE_MEMORY_PRESSURE', blocked.exception.observation['reasonCode'])
                self.assertEqual(2, scheduler.snapshot()['active'])
            finally:
                scheduler.release(first)
                scheduler.release(second)
            self.assertEqual(0, scheduler.snapshot()['active'])


class DevicePhysicalDispatchTests(unittest.TestCase):
    setUp = fixtures.SelectedExecutionTests.setUp
    tearDown = fixtures.SelectedExecutionTests.tearDown
    runtime_for = fixtures.SelectedExecutionTests.runtime_for
    service_for = fixtures.SelectedExecutionTests.service_for

    def test_default_device_observer_blocks_real_http_and_releases_waiting_request(self):
        self.runtime.LLAMA_MODEL_QUEUE_TIMEOUT_SECONDS = .06
        self.props_overrides = {'build_info': 'qualified-device-build'}
        _, _, capability = self.service.validate_execution(self.job, force=True)
        qualify(self.runtime, capability)
        self.service.scheduler.memory = MemoryObserver(self.runtime, host=host)
        with patch('v14.inference_device_memory.nvidia_memory', return_value=dict(total_bytes=16384 * MIB, available_bytes=256 * MIB)) as probe:
            with self.assertRaises(TimeoutError) as blocked:
                self.backend.model(self.job, 'planner', {})
            self.assertEqual('DEVICE_MEMORY_PRESSURE', blocked.exception.observation['reasonCode'])
            probe.assert_called_with(DEVICE)
        self.assertEqual([], self.calls)
        self.assertFalse(self.store.model_attempts(self.job['id'])[-1]['dispatched'])
        self.assertEqual(0, self.service.scheduler.snapshot()['active'])
        self.assertEqual(0, self.service.scheduler.snapshot()['queued'])


if __name__ == '__main__':
    unittest.main()
