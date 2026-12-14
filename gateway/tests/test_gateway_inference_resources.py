"""Memory admission uses real host domains and exact qualified backend evidence."""
import copy
import io
import os
from pathlib import Path
import sys
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.execution_binding import ExecutionBindingError
from v14.inference_resources import MIB, MemoryObserver, admission, host_memory, memory_profile, reservation
from v14.inference_scheduler import FairInferenceScheduler, install_scheduler
import test_gateway_selected_execution as fixtures


def measured(available=1024 * MIB, now=None, **extra):
    return dict(origin='MEASURED', available_bytes=available, reserve_bytes=64 * MIB,
                observed_monotonic=time.monotonic() if now is None else now, **extra)


class MemoryAdmissionTests(unittest.TestCase):
    def setUp(self):
        self.runtime = SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080')
        self.capability = dict(backend_endpoint_identity='endpoint', requested_model_id='A',
                              model_revision='weights', template_digest='template', backend_build='build', context_tokens=8192,
                              runtime_config_revision='runtime-config')

    def profile(self, domain='HOST'):
        self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = dict(self.capability, schema_version=1,
            origin='QUALIFIED_RUNTIME_MEASUREMENT', memory_domain=domain, kv_bytes_per_token=16384, workspace_bytes=2 * MIB)
        return self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE

    def test_host_observer_never_relabels_ram_as_backend_or_device_memory(self):
        observer = MemoryObserver(self.runtime, host=lambda: measured())
        value = observer()
        self.assertEqual('MEASURED', value['host']['origin'])
        self.assertEqual('UNKNOWN', value['backend']['origin'])
        self.assertNotIn('available_bytes', value['backend'])
        actual = host_memory()
        if os.name == 'nt' or Path('/proc/meminfo').exists():
            self.assertIsNotNone(actual)
            self.assertGreater(actual['total_bytes'], 0)
            self.assertLessEqual(actual['available_bytes'], actual['total_bytes'])

    def cgroup_memory(self, parent_limit, parent_used, leaf_limit='max', leaf_used=10 * MIB):
        files = {
            '/proc/meminfo': 'MemTotal: 8388608 kB\nMemAvailable: 6291456 kB\n',
            '/proc/self/cgroup': '0::/parent/leaf\n',
            '/sys/fs/cgroup/memory.max': 'max',
            '/sys/fs/cgroup/memory.current': str(2048 * MIB),
            '/sys/fs/cgroup/parent/memory.max': str(parent_limit),
            '/sys/fs/cgroup/parent/memory.current': str(parent_used),
            '/sys/fs/cgroup/parent/leaf/memory.max': str(leaf_limit),
            '/sys/fs/cgroup/parent/leaf/memory.current': str(leaf_used),
        }
        with patch('v14.inference_resources.os', SimpleNamespace(name='posix')), \
                patch('builtins.open', side_effect=lambda path, **kwargs: io.StringIO(files[path])), \
                patch.object(Path, 'read_text', autospec=True, side_effect=lambda path, **kwargs: files[path.as_posix()]):
            return host_memory()

    def assert_parent_pressure_blocks_admission(self, host):
        scheduler = FairInferenceScheduler(memory=MemoryObserver(self.runtime, host=lambda: host))
        values = admission(self.runtime, 8 * MIB, 0, self.capability)
        events = []
        with self.assertRaises(TimeoutError):
            scheduler.acquire('interactive', timeout=.06, progress=events.append, **values)
        self.assertEqual('memory_capacity', events[0]['queue_reason'])
        self.assertEqual(0, scheduler.snapshot()['active'])
        self.assertEqual(0, scheduler.snapshot()['queued'])

    def test_intermediate_cgroup_limit_bounds_host_observation_and_admission(self):
        host = self.cgroup_memory(512 * MIB, 500 * MIB)
        self.assertEqual('MEASURED', host['origin'])
        self.assertEqual('CGROUP_V2_LIMIT', host['source'])
        self.assertEqual(512 * MIB, host['total_bytes'])
        self.assertEqual(12 * MIB, host['available_bytes'])
        self.assert_parent_pressure_blocks_admission(host)

    def test_larger_parent_limit_still_bounds_headroom_after_tighter_leaf_limit(self):
        host = self.cgroup_memory(1024 * MIB, 1012 * MIB, leaf_limit=512 * MIB, leaf_used=100 * MIB)
        self.assertEqual(512 * MIB, host['total_bytes'])
        self.assertEqual(12 * MIB, host['available_bytes'])
        self.assert_parent_pressure_blocks_admission(host)

    def test_nonzero_request_buffers_and_unknown_kv_are_reserved_by_production_adapter(self):
        values = admission(self.runtime, 5000, 1500, self.capability)
        self.assertGreater(values['memory_bytes'], 5000)
        self.assertEqual(values['memory_bytes'], values['memory_reservation']['host_bytes'])
        self.assertIsNone(values['memory_reservation']['backend_bytes'])
        self.assertEqual('UNKNOWN', values['memory_reservation']['backend_origin'])
        self.runtime._acquire_llama_model_gate = lambda *args, **kwargs: None
        scheduler = install_scheduler(self.runtime)
        self.runtime._acquire_llama_model_gate('interactive')
        try:
            self.assertGreater(scheduler.snapshot()['memory']['active_host_reserved_bytes'], 0)
            self.assertIsNone(scheduler.snapshot()['memory']['active_backend_reserved_bytes'])
        finally:
            self.runtime._release_llama_model_gate(None)

    def test_unknown_backend_stays_serial_even_with_eight_qualified_slots(self):
        scheduler = FairInferenceScheduler(8, memory=lambda: {'host': measured(), 'backend': {'origin': 'UNKNOWN'}})
        values = admission(self.runtime, 2000, 100, self.capability)
        first = scheduler.acquire('interactive', **values)
        try:
            with self.assertRaises(TimeoutError):
                scheduler.acquire('interactive', timeout=.06, **values)
            self.assertEqual(1, scheduler.snapshot()['active'])
            self.assertEqual(0, scheduler.snapshot()['queued'])
        finally:
            scheduler.release(first)

    def test_low_host_memory_prevents_dispatch_and_cancellation_removes_reservation(self):
        scheduler = FairInferenceScheduler(memory=lambda: {'host': measured(64 * MIB), 'backend': {}})
        values = admission(self.runtime, 2000, 100, self.capability)
        events = []
        with self.assertRaises(TimeoutError):
            scheduler.acquire('interactive', timeout=.06, progress=events.append, **values)
        self.assertEqual('memory_capacity', events[0]['queue_reason'])
        with self.assertRaises(InterruptedError):
            scheduler.acquire('background', cancelled=lambda: True, **values)
        self.assertEqual(0, scheduler.snapshot()['active'])
        self.assertEqual(0, scheduler.snapshot()['queued'])

    def test_scheduler_isolates_and_prioritizes_four_workload_lanes(self):
        scheduler = FairInferenceScheduler(1)
        active = scheduler.acquire('interactive')
        order = []
        errors = []

        def queued(mode):
            try:
                ticket = scheduler.acquire(mode, timeout=2)
                order.append(ticket.lane)
                scheduler.release(ticket)
            except BaseException as failure:
                errors.append(failure)

        modes = ('maintenance', 'background', 'verification', 'interactive')
        workers = [threading.Thread(target=queued, args=(mode,)) for mode in modes]
        for worker in workers:
            worker.start()
            deadline = time.monotonic() + 1
            expected = workers.index(worker) + 1
            while scheduler.snapshot()['queued'] < expected and time.monotonic() < deadline:
                time.sleep(.001)
        self.assertEqual({lane: 1 for lane in modes}, scheduler.snapshot()['queued_by_lane'])
        scheduler.release(active)
        for worker in workers:
            worker.join(2)
        self.assertEqual([], errors)
        self.assertEqual(['interactive', 'verification', 'background', 'maintenance'], order)

    def test_qualified_local_cpu_footprint_allows_only_measured_capacity(self):
        self.profile()
        values = admission(self.runtime, 2000, 1000, self.capability)
        self.assertEqual(2 * MIB + 1000 * 16384, values['memory_reservation']['backend_bytes'])
        scheduler = FairInferenceScheduler(3, memory=lambda: {'host': measured(110 * MIB), 'backend': {}})
        first = scheduler.acquire('interactive', **values)
        second = scheduler.acquire('background', **values)
        try:
            with self.assertRaises(TimeoutError):
                scheduler.acquire('interactive', timeout=.06, **values)
            self.assertEqual(2, scheduler.snapshot()['active'])
        finally:
            scheduler.release(first)
            scheduler.release(second)

    def test_retrieval_aliases_queue_behind_interactive_and_do_not_raise_qualified_slots(self):
        runtime = SimpleNamespace(LLAMA_SLOT_COUNT=8, GATEWAY_QUALIFIED_LOCAL_SLOTS=1,
                                  inference_memory_snapshot=lambda: {'host': measured(), 'backend': {}})
        scheduler = install_scheduler(runtime)
        self.assertEqual(1, scheduler.slots)
        active = scheduler.acquire('interactive')
        order, errors = [], []
        def acquire(mode):
            try:
                ticket = scheduler.acquire(mode, timeout=2)
                order.append((mode, ticket.lane))
                scheduler.release(ticket)
            except BaseException as error:
                errors.append(error)
        workers = [threading.Thread(target=acquire, args=(mode,)) for mode in ('retrieval', 'search', 'crawl', 'interactive')]
        try:
            for index, worker in enumerate(workers):
                worker.start()
                deadline = time.monotonic() + 1
                while scheduler.snapshot()['queued'] < index + 1 and time.monotonic() < deadline:
                    time.sleep(.001)
            self.assertEqual({'interactive': 1, 'verification': 0, 'background': 3, 'maintenance': 0}, scheduler.snapshot()['queued_by_lane'])
        finally:
            scheduler.release(active)
            for worker in workers:
                if worker.ident is not None:
                    worker.join(2)
        self.assertEqual([], errors)
        self.assertEqual(('interactive', 'interactive'), order[0])
        self.assertEqual([('retrieval', 'background'), ('search', 'background'), ('crawl', 'background')], order[1:])
        self.assertEqual(0, scheduler.snapshot()['active'])

    def test_profile_is_invalidated_by_any_exact_runtime_identity_or_remote_host(self):
        profile = self.profile()
        for key in self.capability:
            changed = dict(self.capability, **{key: 'different'})
            self.assertIsNone(memory_profile(self.runtime, changed), key)
        self.runtime.LLAMA_BASE = 'http://10.0.0.3:8080'
        self.assertIsNone(memory_profile(self.runtime, self.capability))
        self.runtime.LLAMA_BASE = 'http://127.0.0.1:8080'
        profile['origin'] = 'PARAMETER_COUNT_ESTIMATE'
        self.assertIsNone(memory_profile(self.runtime, self.capability))

    def test_device_overlap_requires_fresh_matching_device_observation(self):
        self.profile('DEVICE')
        values = admission(self.runtime, 2000, 1000, self.capability)
        memory = values['memory_reservation']
        device = measured(110 * MIB, **{key: memory[key] for key in
                          ('backend_endpoint_identity', 'requested_model_id', 'profile_digest')})
        scheduler = FairInferenceScheduler(3, memory=lambda: {'host': measured(), 'backend': device})
        first = scheduler.acquire('interactive', **values)
        try:
            second = scheduler.acquire('background', **values)
            scheduler.release(second)
            for change in ({'profile_digest': 'other'}, {'observed_monotonic': time.monotonic() - 6},
                           {'observed_monotonic': time.monotonic() + 100}, {'available_bytes': 1}):
                original = copy.deepcopy(device)
                device.update(change)
                with self.assertRaises(TimeoutError):
                    scheduler.acquire('interactive', timeout=.06, **values)
                device.clear()
                device.update(original)
        finally:
            scheduler.release(first)

    def test_physical_payload_growth_rechecks_memory_without_leaking_lease(self):
        values = admission(self.runtime, 2000, 100, self.capability)
        scheduler = FairInferenceScheduler(memory=lambda: {'host': measured(80 * MIB), 'backend': {}})
        first = scheduler.acquire('interactive', **values)
        try:
            with self.assertRaises(ExecutionBindingError) as failure:
                scheduler.reserve(first, reservation(self.runtime, 8 * MIB, 100, self.capability))
            self.assertEqual('INFERENCE_MEMORY_PRESSURE', failure.exception.code)
            self.assertEqual(values['memory_bytes'], first.memory_bytes)
            self.assertEqual(1, scheduler.snapshot()['active'])
        finally:
            scheduler.release(first)
        self.assertEqual(0, scheduler.snapshot()['memory']['active_host_reserved_bytes'])


class MemoryPhysicalDispatchTests(unittest.TestCase):
    setUp = fixtures.SelectedExecutionTests.setUp
    tearDown = fixtures.SelectedExecutionTests.tearDown
    runtime_for = fixtures.SelectedExecutionTests.runtime_for
    service_for = fixtures.SelectedExecutionTests.service_for

    def test_physical_receipt_has_nonzero_host_reservation_and_unknown_backend_is_explicit(self):
        self.backend.model(self.job, 'planner', {})
        self.assertEqual(1, len(self.calls))
        receipt = self.store.model_attempts(self.job['id'])[-1]
        self.assertGreater(receipt['memory_reservation']['host_bytes'], MIB)
        self.assertIsNone(receipt['memory_reservation']['backend_bytes'])
        self.assertEqual('UNKNOWN', receipt['memory_reservation']['backend_origin'])
        self.assertEqual(0, self.service.scheduler.snapshot()['memory']['active_host_reserved_bytes'])

    def test_real_transport_does_not_dispatch_under_measured_host_pressure(self):
        self.runtime.LLAMA_MODEL_QUEUE_TIMEOUT_SECONDS = .06
        self.service.scheduler.memory = lambda: {'host': measured(64 * MIB), 'backend': {}}
        with self.assertRaises(TimeoutError):
            self.backend.model(self.job, 'planner', {})
        self.assertEqual([], self.calls)
        self.assertEqual(0, self.service.scheduler.snapshot()['queued'])
        self.assertFalse(self.store.model_attempts(self.job['id'])[-1]['dispatched'])


if __name__ == '__main__':
    unittest.main()
