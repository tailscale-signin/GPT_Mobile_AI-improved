"""Physical validation admission, fairness, cleanup and fresh measurement controls."""
from contextlib import contextmanager
from dataclasses import replace
import io
from pathlib import Path
import subprocess
import sys
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import engineering_validation as validation, workspace_resources as resources


def measurement(*, available=16 * resources.GIB, total=32 * resources.GIB, cpus=4000, stamp=None):
    return dict(observed_monotonic=time.monotonic() if stamp is None else stamp,
                memory=dict(origin='MEASURED', total_bytes=total, available_bytes=available,
                            reserve_bytes=resources.GIB, source='HOST_FIXTURE'),
                cpu=dict(origin='MEASURED', capacity_millis=cpus, source='CPU_QUOTA_FIXTURE'))


class WorkspaceResourceTests(unittest.TestCase):
    def wait_for(self, predicate):
        until = time.monotonic() + 2
        while not predicate() and time.monotonic() < until:
            time.sleep(.005)
        self.assertTrue(predicate())

    def test_parallel_jobs_share_cpu_memory_and_retain_lease_on_observer_cancellation(self):
        pool = resources.ResourcePool(observe=lambda: measurement(available=6 * resources.GIB))
        first = pool.acquire(memory_bytes=3 * resources.GIB, cpus=2)
        cancelled, entered = threading.Event(), threading.Event()
        observed = []
        def wait():
            entered.set()
            try:
                observed.append(pool.acquire(memory_bytes=3 * resources.GIB, cpus=2, cancelled=cancelled.is_set))
            except InterruptedError:
                observed.append('cancelled')
        worker = threading.Thread(target=wait)
        worker.start()
        try:
            self.assertTrue(entered.wait(1))
            self.wait_for(lambda: pool.snapshot()['queued'] == 1)
            cancelled.set()
            worker.join(1)
            self.assertEqual(['cancelled'], observed)
            self.assertEqual(3 * resources.GIB, pool.snapshot()['reserved_memory_bytes'])
            pool.release(replace(first))
            self.assertEqual(1, pool.snapshot()['active'])
            pool.release(first)
            second = pool.acquire(memory_bytes=3 * resources.GIB, cpus=2)
            pool.release(second)
            self.assertEqual(0, pool.snapshot()['active'])
        finally:
            cancelled.set()
            pool.release(first)
            worker.join(2)

    def test_current_cpu_quota_reduces_new_allocation_without_changing_existing_owner(self):
        sample = measurement(cpus=3000)
        pool = resources.ResourcePool(observe=lambda: dict(sample, observed_monotonic=time.monotonic()))
        first = pool.acquire(memory_bytes=resources.GIB, cpus=2)
        second = pool.acquire(memory_bytes=resources.GIB, cpus=2)
        self.assertEqual((2000, 1000), (first.cpu_millis, second.cpu_millis))
        sample['cpu']['capacity_millis'] = 1500
        with self.assertRaises(resources.WorkspaceCapacityError) as blocked:
            pool.acquire(memory_bytes=resources.GIB, cpus=2, timeout=.02)
        self.assertEqual('HOST_CPU_RESERVED', blocked.exception.reason)
        pool.release(first)
        third = pool.acquire(memory_bytes=resources.GIB, cpus=2)
        self.assertEqual(500, third.cpu_millis)
        pool.release(second)
        pool.release(third)

    def test_background_has_lower_cpu_weight_and_measured_allocation(self):
        pool = resources.ResourcePool(observe=lambda: measurement(cpus=3000))
        background = pool.acquire(memory_bytes=resources.GIB, cpus=8, lane='background')
        foreground = pool.acquire(memory_bytes=resources.GIB, cpus=8)
        self.assertEqual((1500, 1500), (background.cpu_millis, foreground.cpu_millis))
        self.assertEqual(256, background.receipt()['cpu_shares'])
        self.assertEqual(1024, foreground.receipt()['cpu_shares'])
        self.assertEqual('verification', resources.lane({'request': {'priority': 'background'}}))
        self.assertEqual('background', resources.lane({'_scheduled_validation': True}))

    def test_subminimum_cpu_residual_waits_without_overallocation_then_recovers(self):
        pool = resources.ResourcePool(observe=lambda: measurement(cpus=1001))
        first = pool.acquire(memory_bytes=resources.GIB, cpus=1)
        observed = []
        def acquire():
            try:
                observed.append(pool.acquire(memory_bytes=resources.GIB, cpus=1, timeout=1))
            except Exception as error:
                observed.append(error)
        worker = threading.Thread(target=acquire)
        try:
            with self.assertRaises(resources.WorkspaceCapacityError) as blocked:
                pool.acquire(memory_bytes=resources.GIB, cpus=1, timeout=.02)
            self.assertEqual('HOST_CPU_BELOW_MINIMUM_ALLOCATION', blocked.exception.reason)
            self.assertTrue(blocked.exception.retryable)
            self.assertEqual(1000, pool.snapshot()['reserved_cpu_millis'])
            self.assertEqual((1, 0), (pool.snapshot()['active'], pool.snapshot()['queued']))
            worker.start()
            self.wait_for(lambda: pool.snapshot()['queued'] == 1)
            self.assertEqual([], observed)
            self.assertEqual(1000, pool.snapshot()['reserved_cpu_millis'])
            pool.release(first)
            worker.join(1)
            self.assertFalse(worker.is_alive())
            self.assertEqual(1, len(observed))
            self.assertIsInstance(observed[0], resources.Reservation)
            self.assertEqual(1000, observed[0].cpu_millis)
        finally:
            pool.release(first)
            if worker.ident is not None:
                worker.join(2)
            for lease in observed:
                if isinstance(lease, resources.Reservation):
                    pool.release(lease)

    def test_cpu_minimum_respects_foreground_and_background_capacity_bounds(self):
        for cpus, lane, expected in ((9, 'verification', None), (10, 'verification', 10),
                                      (19, 'background', None), (20, 'background', 10)):
            with self.subTest(cpus=cpus, lane=lane):
                pool = resources.ResourcePool(observe=lambda: measurement(cpus=cpus))
                if expected is None:
                    with self.assertRaises(resources.WorkspaceCapacityError) as blocked:
                        pool.acquire(memory_bytes=resources.GIB, cpus=1, lane=lane, timeout=.02)
                    self.assertEqual('HOST_CPU_BELOW_MINIMUM_ALLOCATION', blocked.exception.reason)
                    self.assertEqual((0, 0), (pool.snapshot()['active'], pool.snapshot()['queued']))
                else:
                    lease = pool.acquire(memory_bytes=resources.GIB, cpus=1, lane=lane)
                    self.assertEqual(expected, lease.cpu_millis)
                    self.assertEqual(expected, lease.receipt()['allocated_cpu_millis'])
                    pool.release(lease)

    def test_priority_then_aging_allows_background_progress_without_preemption(self):
        now = [0.0]
        pool = resources.ResourcePool(clock=lambda: now[0], observe=lambda: measurement(stamp=now[0], cpus=1000),
                                      background_age=10)
        first = pool.acquire(memory_bytes=resources.GIB, cpus=1)
        order, leases = [], []
        def run(lane):
            lease = pool.acquire(memory_bytes=resources.GIB, cpus=1, lane=lane)
            order.append(lane)
            leases.append(lease)
        background = threading.Thread(target=run, args=('background',))
        foreground = threading.Thread(target=run, args=('verification',))
        background.start()
        self.wait_for(lambda: pool.snapshot()['queued'] == 1)
        now[0] = 1
        foreground.start()
        self.wait_for(lambda: pool.snapshot()['queued'] == 2)
        now[0] = 11
        pool.release(first)
        self.wait_for(lambda: bool(order))
        self.assertEqual('background', order[0])
        # The background uses half the core and leaves room for the foreground.
        background.join(1)
        foreground.join(1)
        self.assertEqual(['background', 'verification'], order)
        for lease in leases:
            pool.release(lease)

    def test_stale_unknown_and_impossible_observations_never_launch(self):
        for sample in (None, {}, measurement(stamp=time.monotonic() - 6), measurement(stamp=float('nan'))):
            with self.subTest(sample=sample):
                pool = resources.ResourcePool(observe=lambda: sample)
                with self.assertRaises(resources.WorkspaceCapacityError) as denied:
                    pool.acquire(memory_bytes=resources.GIB, cpus=1)
                self.assertEqual('HOST_CAPACITY_UNMEASURED', denied.exception.reason)
                self.assertEqual((0, 0), (pool.snapshot()['active'], pool.snapshot()['queued']))
        pool = resources.ResourcePool(observe=lambda: measurement(total=resources.GIB, available=resources.GIB))
        with self.assertRaises(resources.WorkspaceCapacityError) as denied:
            pool.acquire(memory_bytes=resources.GIB, cpus=1)
        self.assertFalse(denied.exception.retryable)

    def test_cleanup_unknown_keeps_capacity_then_reconciles_without_holding_pool_lock(self):
        now = [0.0]
        pool = resources.ResourcePool(clock=lambda: now[0], observe=lambda: measurement(stamp=now[0], cpus=1000))
        first = pool.acquire(memory_bytes=resources.GIB, cpus=1)
        entered, release, inspected = threading.Event(), threading.Event(), []
        def cleanup():
            entered.set()
            release.wait(2)
            return True
        pool.defer_release(first, cleanup)
        self.assertEqual(1, pool.snapshot()['held_for_cleanup'])
        now[0] = 6
        worker = threading.Thread(target=pool.reconcile)
        worker.start()
        try:
            self.assertTrue(entered.wait(1))
            observer = threading.Thread(target=lambda: inspected.append(pool.snapshot()))
            observer.start()
            observer.join(1)
            self.assertEqual(1, inspected[0]['active'])
            release.set()
            worker.join(1)
            self.assertEqual(0, pool.snapshot()['active'])
        finally:
            release.set()
            worker.join(2)

    def test_cpu_observer_uses_narrowest_ancestor_quota(self):
        def file(path, *args, **kwargs):
            path = str(path)
            if path == '/proc/self/cgroup':
                return io.StringIO('0::/parent/worker\n')
            raise OSError()
        def quota(path, *args, **kwargs):
            values = {'/sys/fs/cgroup/cpu.max': 'max 100000',
                      '/sys/fs/cgroup/parent/cpu.max': '150000 100000',
                      '/sys/fs/cgroup/parent/worker/cpu.max': '300000 100000'}
            return io.StringIO(values[path.as_posix()])
        # Exercise the Linux quota fixture on every CI host without changing the
        # process-global os.name or asking a Windows capacity API for Linux data.
        linux = SimpleNamespace(name='posix', sched_getaffinity=lambda pid: set(range(8)))
        with patch.object(resources, 'os', linux), \
                patch('builtins.open', side_effect=file), patch.object(Path, 'open', quota):
            self.assertEqual({'origin': 'MEASURED', 'capacity_millis': 1500, 'source': 'CGROUP_V2_CPU_QUOTA'},
                             resources.cpu_capacity())

    def test_cpu_observer_keeps_windows_capacity_and_unknown_results_in_their_domain(self):
        measured = {'origin': 'MEASURED', 'capacity_millis': 1500, 'source': 'WINDOWS_CPU_RATE'}
        with patch.object(resources, 'os', SimpleNamespace(name='nt')), \
                patch('v14.windows_resources.cpu_capacity', side_effect=[measured, None]) as observe, \
                patch('builtins.open') as linux_files:
            self.assertEqual(measured, resources.cpu_capacity())
            self.assertIsNone(resources.cpu_capacity())
            self.assertEqual(2, observe.call_count)
            linux_files.assert_not_called()


class ValidationRetirementTests(unittest.TestCase):
    @contextmanager
    def command(self, argv):
        yield argv

    def test_lost_remove_reply_never_retires_wrong_or_unobserved_container(self):
        identity, container = 'a' * 32, 'b' * 64
        name = 'gpt-validation-' + identity
        reply = lambda code, raw=b'': SimpleNamespace(returncode=code, stdout=raw)
        scenarios = [([reply(0)], True),
                     ([reply(1)], False),
                     ([reply(0, container.encode()), reply(0, b'wrong-owner')], False),
                     ([reply(0, container.encode()), reply(0, identity.encode()), reply(0)], True),
                     ([reply(0, container.encode()), reply(0, identity.encode()), reply(1)], False)]
        with patch('v14.validation_host.command', self.command):
            for responses, expected in scenarios:
                with self.subTest(expected=expected, count=len(responses)), \
                        patch.object(validation.subprocess, 'run', side_effect=responses) as execute:
                    self.assertEqual(expected, validation.remove_validation_container(name, identity))
                    if len(responses) > 1:
                        self.assertEqual(container, execute.call_args_list[1].args[0][-1])
        with patch.object(validation.subprocess, 'run') as execute:
            self.assertFalse(validation.remove_validation_container('another-name', identity))
            execute.assert_not_called()


if __name__ == '__main__':
    unittest.main()
