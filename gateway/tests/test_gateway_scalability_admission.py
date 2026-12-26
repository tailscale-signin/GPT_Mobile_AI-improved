"""Behavioral qualification of lane isolation, memory leases and compiled contracts."""
import asyncio
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import sys
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.contracts import CompiledContract, SchemaValidationError, model_schema, validate_arguments
from v14.conversations import Conversations, generation_binding
from v14.execution_lanes import ExecutionLane, control_call
from v14.inference_resources import MIB, admission
from v14.inference_scheduler import FairInferenceScheduler, Ticket
from v14.service import ServiceState


class ScalabilityAdmissionTests(unittest.TestCase):
    def test_shared_kotlin_python_contract_dialect(self):
        path = Path(__file__).resolve().parents[1] / 'contracts/tool-schema-v1.json'
        for row in json.loads(path.read_text(encoding='utf-8')):
            with self.subTest(row['name']):
                try:
                    validate_arguments(CompiledContract(row['schema']), row['arguments'])
                    accepted = True
                except SchemaValidationError:
                    accepted = False
                self.assertEqual(row['accepted'], accepted)

    def test_execution_and_presentation_reuse_the_compiled_contract(self):
        source = {'type': 'object', 'properties': {'id': {'type': ['string', 'integer'], 'enum': [1, 'one']}}}
        contract = CompiledContract(source)
        source['properties']['id']['enum'].clear()
        with patch('v14.contracts.compile_schema', side_effect=AssertionError('recompiled')):
            validate_arguments(contract, {'id': 1})
            self.assertEqual([1, 'one'], model_schema(contract)['properties']['id']['enum'])
            with self.assertRaises(SchemaValidationError):
                validate_arguments(contract, {'id': True})

    def test_queued_execution_does_not_occupy_control_or_default_threads(self):
        async def run():
            asyncio.get_running_loop().set_default_executor(ThreadPoolExecutor(max_workers=1))
            lane = ExecutionLane(1, 'qualification-recovery')
            release, entered = threading.Event(), threading.Event()
            def blocked():
                entered.set()
                release.wait(5)
            jobs = [asyncio.create_task(lane.call(blocked)) for _ in range(40)]
            try:
                self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                self.assertEqual('status', await asyncio.wait_for(control_call(lambda: 'status'), .5))
                self.assertEqual('auth', await asyncio.wait_for(asyncio.to_thread(lambda: 'auth'), .5))
            finally:
                release.set()
                await asyncio.gather(*jobs)
                lane.executor.shutdown()
        asyncio.run(run())

    def test_cancelled_observer_does_not_release_a_running_physical_lease(self):
        async def run():
            lane = ExecutionLane(1, 'qualification-cancellation')
            release, entered, second = threading.Event(), threading.Event(), threading.Event()
            def blocked():
                entered.set()
                release.wait(5)
            first = asyncio.create_task(lane.call(blocked))
            try:
                self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                first.cancel()
                with self.assertRaises(asyncio.CancelledError): await first
                waiter = asyncio.create_task(lane.call(second.set))
                await asyncio.sleep(.03)
                self.assertFalse(second.is_set())
                release.set()
                await asyncio.wait_for(waiter, 1)
                self.assertTrue(second.is_set())
            finally:
                release.set()
                lane.executor.shutdown()
        asyncio.run(run())

    def test_recovery_journal_retains_capacity_when_regular_controls_are_saturated(self):
        async def run():
            state = ServiceState(1)
            release = threading.Event()
            entered = [threading.Event() for _ in range(2)]
            def block(event):
                event.set()
                release.wait(5)
            job_id = 'unowned-job'
            row = dict(job_id=job_id, principal='previous-owner')
            reads = []
            def owns(job, principal):
                reads.append((job, principal, threading.current_thread().name))
                return False
            runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True,
                gateway_conversations=SimpleNamespace(pending_generation=lambda: [row]),
                device_store=SimpleNamespace(owns=owns))
            requests = [asyncio.create_task(control_call(block, event)) for event in entered]
            try:
                for event in entered:
                    self.assertTrue(await asyncio.to_thread(event.wait, 2))
                await asyncio.wait_for(state.recover_queued(runtime), 1)
                self.assertEqual([(job_id, 'previous-owner')], [(job, owner) for job, owner, _ in reads])
                self.assertTrue(reads[0][2].startswith('gateway-recovery-control'))
                self.assertFalse(state.recovery_tasks)
                self.assertFalse(state.physical_calls)
            finally:
                release.set()
                await asyncio.gather(*requests)
                state.recovery_controls.executor.shutdown()
                state.recovery_lane.executor.shutdown()
        asyncio.run(run())

    def test_cancelled_recovery_task_retains_duplicate_fence_until_physical_completion(self):
        async def run():
            state = ServiceState(1)
            entered, release, finished = threading.Event(), threading.Event(), threading.Event()
            now = time.time()
            raw = json.dumps({'model': 'selected'})
            row = dict(job_id='retained', principal='owner', payload_json=raw, accepted_at=now, deadline=now + 60,
                       binding_fingerprint=generation_binding('a' * 64, 'retained', 'owner', now + 60, raw))
            journal = Conversations(SimpleNamespace())
            journal.pending_generation = lambda: [row]
            calls = []
            def process(*args):
                calls.append('physical')
                entered.set()
                release.wait(3)
                return 200, {}
            runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True,
                gateway_conversations=journal,
                device_store=SimpleNamespace(owns=lambda *args: True),
                job_registry_lock=threading.RLock(), job_registry={'retained': {'status': 'queued', 'generation': 1}},
                singleflight_lock=threading.RLock(), singleflight_workers={}, process_chat_payload=process,
                finish_gateway_job=lambda *args, **kwargs: finished.set(), update_gateway_job=lambda *args: None,
                mark_singleflight_worker_finished=lambda *args: None, logger=SimpleNamespace(error=lambda *args: None))
            try:
                await state.recover_queued(runtime)
                self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                task = next(iter(state.recovery_tasks))
                task.cancel()
                with self.assertRaises(asyncio.CancelledError): await task
                await asyncio.sleep(0)
                self.assertIn('retained', state.recovering_jobs)
                await state.recover_queued(runtime)
                self.assertEqual(['physical'], calls)
                release.set()
                self.assertTrue(await asyncio.to_thread(finished.wait, 1))
                await asyncio.sleep(.02)
                self.assertNotIn('retained', state.recovering_jobs)
            finally:
                release.set()
                state.recovery_lane.executor.shutdown()
        asyncio.run(run())

    @staticmethod
    def memory_lease(host, backend=0, domain='HOST'):
        return {'memory_bytes': host, 'memory_reservation': {
            'host_bytes': host, 'backend_bytes': backend, 'memory_domain': domain,
            'backend_origin': 'QUALIFIED_RUNTIME_MEASUREMENT', 'backend_endpoint_identity': 'endpoint',
            'requested_model_id': 'model', 'profile_digest': 'qualified-profile'}}

    def test_weighted_host_and_gpu_reservations_hold_until_release(self):
        def sample():
            stamp = time.monotonic()
            return {'host': dict(origin='MEASURED', available_bytes=100, reserve_bytes=10, observed_monotonic=stamp),
                    'backend': dict(origin='MEASURED', available_bytes=80, reserve_bytes=10, observed_monotonic=stamp,
                                    backend_endpoint_identity='endpoint', requested_model_id='model', profile_digest='qualified-profile')}
        scheduler = FairInferenceScheduler(2, memory=sample)
        first = scheduler.acquire('interactive', **self.memory_lease(60, 40, 'DEVICE'))
        with self.assertRaises(TimeoutError):
            scheduler.acquire('interactive', **self.memory_lease(40, 0, 'DEVICE'), timeout=.02)
        with self.assertRaises(TimeoutError):
            scheduler.acquire('interactive', **self.memory_lease(10, 40, 'DEVICE'), timeout=.02)
        scheduler.transition(first, 'CANCELLING')
        self.assertEqual(60, scheduler.snapshot()['reserved_memory_bytes'])
        self.assertEqual(40, scheduler.snapshot()['memory']['active_backend_reserved_bytes'])
        scheduler.release(first)
        second = scheduler.acquire('interactive', **self.memory_lease(40, 40, 'DEVICE'))
        scheduler.release(second)
        self.assertEqual(0, scheduler.snapshot()['reserved_memory_bytes'])

    def test_unknown_gpu_headroom_does_not_admit_gpu_allocation(self):
        scheduler = FairInferenceScheduler(memory=lambda: dict(origin='MEASURED', available_bytes=100, reserve_bytes=0, observed_monotonic=time.monotonic()))
        with self.assertRaises(TimeoutError):
            scheduler.acquire('interactive', **self.memory_lease(0, 1, 'DEVICE'), timeout=.02)
        scheduler = FairInferenceScheduler(memory=lambda: {'origin': 'NOT_MEASURED'})
        with self.assertRaises(TimeoutError):
            scheduler.acquire('interactive', **self.memory_lease(0, 1, 'DEVICE'), timeout=.02)

    def test_small_fitting_request_can_pass_a_waiting_large_reservation(self):
        scheduler = FairInferenceScheduler(2, memory=lambda: dict(origin='MEASURED', available_bytes=100, reserve_bytes=10, observed_monotonic=time.monotonic()))
        first = scheduler.acquire('interactive', **self.memory_lease(60))
        large = []
        thread = threading.Thread(target=lambda: large.append(scheduler.acquire('background', **self.memory_lease(80), timeout=2)))
        thread.start()
        try:
            until = time.monotonic() + 1
            while scheduler.snapshot()['queued'] == 0 and time.monotonic() < until: time.sleep(.001)
            small = scheduler.acquire('background', **self.memory_lease(20), timeout=.2)
            self.assertEqual(80, scheduler.snapshot()['reserved_memory_bytes'])
            scheduler.release(small)
            scheduler.release(first)
            thread.join(1)
            self.assertEqual(1, len(large))
            scheduler.release(large[0])
        finally:
            scheduler.release(first)
            thread.join(2)

    def test_one_capacity_measurement_per_queue_decision_and_snapshot(self):
        capacities = iter([100, 8, 200])
        samples = []
        def measure():
            capacity = next(capacities)
            samples.append(capacity)
            return dict(origin='MEASURED', available_bytes=capacity, observed_monotonic=time.monotonic())

        scheduler = FairInferenceScheduler(memory=measure)
        large = Ticket('large', 'background', time.monotonic(), 0, 0, 150)
        small = Ticket('small', 'background', time.monotonic(), 0, 0, 9)
        scheduler.queues['background'].extend([large, small])
        preferred, selected, blocked = scheduler._fitting()
        self.assertIs(large, preferred)
        self.assertIs(small, selected)
        self.assertEqual(100, blocked['availableBytes'])
        snapshot = scheduler.snapshot()
        self.assertEqual(8, snapshot['memory']['host_available_bytes'])
        self.assertEqual({'HOST_MEMORY_PRESSURE': 2}, snapshot['waiting_reasons'])
        self.assertEqual((large, large, None), scheduler._fitting())
        self.assertEqual([100, 8, 200], samples)

    def test_loaded_weights_are_reported_once_and_remote_kv_is_not_host_ram(self):
        local = SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080')
        capability = {'hardware': {'memory': {'value': {'resident_bytes': 4 * 2**30, 'kv_cache_preallocated': True}}}}
        first = admission(local, 1000, 32000, capability)
        self.assertLess(first['memory_bytes'], 4 * MIB)
        self.assertEqual(4 * 2**30, first['memory_reservation']['resident_bytes'])
        self.assertIsNone(first['memory_reservation']['backend_bytes'])
        remote = admission(SimpleNamespace(LLAMA_BASE='https://backend.example'), 1000, 32000)
        self.assertEqual(first['memory_bytes'], remote['memory_bytes'])
        self.assertEqual('UNKNOWN', remote['memory_reservation']['backend_origin'])

    def test_unreported_local_allocation_is_explicitly_unknown_and_serialized(self):
        values = admission(None, 256000, 256064)
        self.assertLess(values['memory_bytes'], 16 * MIB)
        self.assertIsNone(values['memory_reservation']['backend_bytes'])
        scheduler = FairInferenceScheduler(2, memory=lambda: dict(origin='MEASURED', available_bytes=128 * MIB,
            reserve_bytes=0, observed_monotonic=time.monotonic()))
        first = scheduler.acquire('interactive', **values)
        with self.assertRaises(TimeoutError): scheduler.acquire('interactive', timeout=.02)
        scheduler.release(first)

    def test_reported_dynamic_kv_requires_exact_profile_and_does_not_infer_device_placement(self):
        capability = {'backend_endpoint_identity': 'endpoint', 'requested_model_id': 'model', 'model_revision': 'weights',
            'template_digest': 'template', 'backend_build': 'build', 'context_tokens': 8192, 'runtime_config_revision': 'config',
            'hardware': {'memory': {'value': {'resident_bytes': 4 * 2**30, 'vram_bytes': 3 * 2**30, 'kv_bytes_per_token': 1024}}}}
        runtime = SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080')
        unqualified = admission(runtime, 256000, 4096, capability)
        self.assertIsNone(unqualified['memory_reservation']['backend_bytes'])
        runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = dict(capability, schema_version=1, origin='QUALIFIED_RUNTIME_MEASUREMENT',
            memory_domain='DEVICE', kv_bytes_per_token=1024, workspace_bytes=0)
        qualified = admission(runtime, 256000, 4096, capability)
        self.assertEqual(4 * MIB, qualified['memory_reservation']['backend_bytes'])
        self.assertEqual('DEVICE', qualified['memory_reservation']['memory_domain'])
        self.assertEqual(unqualified['memory_bytes'], qualified['memory_bytes'])


if __name__ == '__main__': unittest.main()
