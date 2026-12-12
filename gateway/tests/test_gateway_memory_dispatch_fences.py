"""HTTP dispatch and queue behavior for fresh, exact resource reservations."""
import copy
from pathlib import Path
import sys
import threading
import time
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.execution_binding import ExecutionBindingError
from v14.inference_execution import before_physical_dispatch
from v14.inference_resources import MIB
from v14.inference_scheduler import FairInferenceScheduler
import test_gateway_selected_execution as fixtures


def measured(available=256 * MIB, reserve=16 * MIB):
    return {'host': {'origin': 'MEASURED', 'available_bytes': available, 'reserve_bytes': reserve,
                     'observed_monotonic': time.monotonic()}, 'backend': {'origin': 'UNKNOWN'}}


class MemoryDispatchFenceTests(unittest.TestCase):
    setUp = fixtures.SelectedExecutionTests.setUp
    tearDown = fixtures.SelectedExecutionTests.tearDown
    runtime_for = fixtures.SelectedExecutionTests.runtime_for
    service_for = fixtures.SelectedExecutionTests.service_for

    def assert_precheck_rejected(self, code):
        self.assertEqual([], self.calls)
        receipt = self.store.model_attempts(self.job['id'])[-1]
        self.assertFalse(receipt['dispatched'])
        self.assertEqual('PRECHECK_REJECTED', receipt['state'])
        self.assertEqual(code, receipt['error_code'])
        snapshot = self.service.scheduler.snapshot()
        self.assertEqual(0, snapshot['active'])
        self.assertEqual(0, snapshot['queued'])
        self.assertEqual(0, snapshot['memory']['active_host_reserved_bytes'])

    def qualify_host(self):
        self.props_overrides = {'build_info': 'memory-qualified-build'}
        _, _, capability = self.service.validate_execution(self.job, force=True)
        self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = dict(capability, schema_version=1,
            origin='QUALIFIED_RUNTIME_MEASUREMENT', memory_domain='HOST',
            workspace_bytes=MIB, kv_bytes_per_token=1024)
        self.service.scheduler.memory = measured
        return capability

    def test_same_model_hardware_change_is_rejected_after_queue_without_dispatch_or_leak(self):
        self.props_overrides = {'memory': {'kv_cache_preallocated': True, 'vram_bytes': 4 * 1024 * MIB}}
        _, _, before = self.service.validate_execution(self.job, force=True)
        self.service.scheduler.memory = measured
        acquire = self.service.scheduler.acquire
        def changed(*args, **kwargs):
            self.props_overrides['memory'] = {'kv_bytes_per_token': 16384, 'vram_bytes': 4 * 1024 * MIB}
            return acquire(*args, **kwargs)
        with patch.object(self.service.scheduler, 'acquire', side_effect=changed):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
        self.assertEqual('EXECUTION_MEMORY_REQUIREMENT_CHANGED', failure.exception.code)
        _, _, after = self.service.validate_execution(self.job, force=True)
        self.assertEqual(before['capability_revision'], after['capability_revision'])
        self.assert_precheck_rejected('EXECUTION_MEMORY_REQUIREMENT_CHANGED')

    def test_operator_profile_change_at_queue_rejects_old_allocation_and_releases_ticket(self):
        self.qualify_host()
        acquire = self.service.scheduler.acquire
        def changed(*args, **kwargs):
            self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE['workspace_bytes'] += MIB
            return acquire(*args, **kwargs)
        with patch.object(self.service.scheduler, 'acquire', side_effect=changed):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
        self.assertEqual('EXECUTION_MEMORY_REQUIREMENT_CHANGED', failure.exception.code)
        self.assert_precheck_rejected('EXECUTION_MEMORY_REQUIREMENT_CHANGED')

    def test_profile_loss_after_admission_is_fenced_again_at_physical_dispatch(self):
        self.qualify_host()
        def changed(url, payload):
            del self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE
            before_physical_dispatch(url, payload)
        with patch('gateway_v13_transport.before_physical_dispatch', side_effect=changed):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
        self.assertEqual('EXECUTION_MEMORY_REQUIREMENT_CHANGED', failure.exception.code)
        self.assert_precheck_rejected('EXECUTION_MEMORY_REQUIREMENT_CHANGED')

    def test_fitting_physical_growth_updates_same_held_lease_and_receipt_before_real_http(self):
        self.service.scheduler.memory = measured
        reservations = []
        def grow(url, payload):
            scheduler = self.service.scheduler
            ticket = next(iter(scheduler.active.values()))
            original = ticket.memory_bytes
            payload['messages'][-1]['content'] += 'x' * 32768
            before_physical_dispatch(url, payload)
            self.assertIs(ticket, scheduler.active[ticket.id])
            self.assertGreater(ticket.memory_bytes, original)
            self.assertEqual(1, scheduler.snapshot()['active'])
            reservations.append(copy.deepcopy(ticket.memory_reservation))
        with patch('gateway_v13_transport.before_physical_dispatch', side_effect=grow):
            self.backend.model(self.job, 'planner', {})
        self.assertEqual(1, len(self.calls))
        self.assertEqual(reservations[-1], self.store.model_attempts(self.job['id'])[-1]['memory_reservation'])
        self.assertEqual(0, self.service.scheduler.snapshot()['active'])
        self.assertEqual(0, self.service.scheduler.snapshot()['memory']['active_host_reserved_bytes'])

    def test_unfitting_physical_growth_never_posts_and_releases_original_lease(self):
        self.service.scheduler.memory = lambda: measured(66 * MIB, 64 * MIB)
        def grow(url, payload):
            payload['messages'][-1]['content'] += 'x' * MIB
            before_physical_dispatch(url, payload)
        with patch('gateway_v13_transport.before_physical_dispatch', side_effect=grow):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
        self.assertEqual('INFERENCE_MEMORY_PRESSURE', failure.exception.code)
        self.assert_precheck_rejected('INFERENCE_MEMORY_PRESSURE')


class MemoryFairnessBoundTests(unittest.TestCase):
    @staticmethod
    def values(size):
        return {'memory_bytes': size, 'memory_reservation': {'host_bytes': size, 'backend_bytes': 0,
            'backend_origin': 'QUALIFIED_RUNTIME_MEASUREMENT', 'memory_domain': 'HOST'}}

    def test_fitting_bypass_stops_at_bound_and_older_request_keeps_its_turn(self):
        scheduler = FairInferenceScheduler(2, interactive_burst=2, memory=lambda: measured(100, 10))
        first = scheduler.acquire('interactive', **self.values(60))
        large, failures = [], []
        def wait_large():
            try:
                large.append(scheduler.acquire('background', timeout=2, **self.values(80)))
            except BaseException as error:
                failures.append(error)
        waiter = threading.Thread(target=wait_large)
        waiter.start()
        try:
            deadline = time.monotonic() + 1
            while scheduler.snapshot()['queued'] == 0 and time.monotonic() < deadline:
                time.sleep(.001)
            self.assertEqual(1, scheduler.snapshot()['queued'])
            for _ in range(2):
                small = scheduler.acquire('background', timeout=.2, **self.values(20))
                scheduler.release(small)
            with self.assertRaises(TimeoutError):
                scheduler.acquire('background', timeout=.06, **self.values(20))
            scheduler.release(first)
            waiter.join(1)
            self.assertFalse(waiter.is_alive())
            self.assertEqual([], failures)
            self.assertEqual(1, len(large))
            self.assertEqual(80, scheduler.snapshot()['memory']['active_host_reserved_bytes'])
        finally:
            scheduler.release(first)
            waiter.join(2)
            for ticket in large:
                scheduler.release(ticket)


if __name__ == '__main__':
    unittest.main()
