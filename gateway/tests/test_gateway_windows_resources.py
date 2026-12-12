"""Windows API contract controls plus the real shared reservation owner."""
import ctypes
import os
from pathlib import Path
import sys
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import windows_resources, workspace_resources

GIB = 1024 ** 3


class Kernel:
    def __init__(self, *, affinity=0b1010, system=0b1111, in_job=False, flags=0, value=0):
        def mask(process, allowed, supported):
            allowed._obj.value, supported._obj.value = affinity, system
            return 1
        def membership(process, job, member):
            member._obj.value = int(in_job)
            return 1
        def query(job, kind, buffer, size, returned):
            if job is not None or kind != 15 or size != ctypes.sizeof(windows_resources.Rate):
                raise AssertionError('Unexpected Windows constraint query')
            buffer._obj.flags, buffer._obj.value = flags, value
            returned._obj.value = size
            return 1
        self.GetCurrentProcess = Mock(return_value=-1)
        self.GetProcessAffinityMask = Mock(side_effect=mask)
        self.IsProcessInJob = Mock(side_effect=membership)
        self.QueryInformationJobObject = Mock(side_effect=query)


class WindowsResourceTests(unittest.TestCase):
    def test_affinity_is_measured_without_changing_process_or_job(self):
        kernel = Kernel()
        observed = windows_resources.cpu_capacity(kernel=kernel)
        self.assertEqual(2000, observed['capacity_millis'])
        self.assertEqual('WINDOWS_PROCESS_AFFINITY', observed['source'])
        self.assertEqual('PROCESS_PRIMARY_GROUP_AND_IMMEDIATE_JOB', observed['scope'])
        kernel.QueryInformationJobObject.assert_not_called()
        self.assertEqual(ctypes.c_void_p, kernel.GetCurrentProcess.restype)

    def test_job_hard_cap_and_min_max_rate_bound_the_measured_affinity(self):
        for flags, value, expected in ((0x5, 2500, 500), (0x11, 500 << 16 | 100, 100), (0x1, 10000, 2000)):
            with self.subTest(flags=flags):
                observed = windows_resources.cpu_capacity(kernel=Kernel(in_job=True, flags=flags, value=value))
                self.assertEqual(expected, observed['capacity_millis'])
                self.assertEqual('WINDOWS_JOB_CPU_RATE', observed['source'])

    def test_relative_job_weight_is_not_invented_cpu_capacity(self):
        observed = windows_resources.cpu_capacity(kernel=Kernel(in_job=True, flags=0x3, value=1))
        self.assertEqual(2000, observed['capacity_millis'])
        self.assertEqual('WINDOWS_PROCESS_AFFINITY', observed['source'])

    def test_unknown_or_inconsistent_affinity_never_falls_back_to_host_core_count(self):
        for affinity, system in ((0, 15), (2, 0), (8, 7)):
            with self.subTest(affinity=affinity, system=system):
                self.assertIsNone(windows_resources.cpu_capacity(kernel=Kernel(affinity=affinity, system=system)))
        for method in ('GetProcessAffinityMask', 'IsProcessInJob', 'QueryInformationJobObject'):
            kernel = Kernel(in_job=True)
            setattr(kernel, method, Mock(return_value=0))
            with self.subTest(method=method):
                self.assertIsNone(windows_resources.cpu_capacity(kernel=kernel))

    def test_malformed_rate_flags_values_and_incomplete_native_result_stay_unknown(self):
        for flags, value in ((0x80, 1), (0x4, 1000), (0x7, 1000), (0x15, 1000),
                             (0x5, 0), (0x5, 10001), (0x3, 10), (0x11, 100 << 16 | 101)):
            with self.subTest(flags=flags, value=value):
                self.assertIsNone(windows_resources.cpu_capacity(kernel=Kernel(in_job=True, flags=flags, value=value)))
        kernel = Kernel(in_job=True)
        kernel.QueryInformationJobObject.side_effect = None
        kernel.QueryInformationJobObject.return_value = 1
        self.assertIsNone(windows_resources.cpu_capacity(kernel=kernel))

    def test_production_windows_route_preserves_unknown_without_linux_or_core_fallback(self):
        with patch.object(workspace_resources, 'os', SimpleNamespace(name='nt')), \
                patch.object(windows_resources, 'cpu_capacity', return_value=None) as observed:
            self.assertIsNone(workspace_resources.cpu_capacity())
        observed.assert_called_once_with()

    def pool(self, cpu):
        def observe():
            return dict(observed_monotonic=time.monotonic(), cpu=cpu,
                        memory=dict(origin='MEASURED', total_bytes=8 * GIB, available_bytes=6 * GIB,
                                    reserve_bytes=GIB, source='CONTROLLED_MEMORY'))
        return workspace_resources.ResourcePool(observe=observe)

    def test_shared_pool_uses_windows_rate_and_preserves_measurement_scope(self):
        cpu = windows_resources.cpu_capacity(kernel=Kernel(in_job=True, flags=0x5, value=1250))
        pool = self.pool(cpu)
        first = pool.acquire(memory_bytes=GIB, cpus=8)
        try:
            self.assertEqual(250, first.cpu_millis)
            self.assertEqual('PROCESS_PRIMARY_GROUP_AND_IMMEDIATE_JOB', first.receipt()['observation']['cpu']['scope'])
            with self.assertRaises(workspace_resources.WorkspaceCapacityError) as blocked:
                pool.acquire(memory_bytes=GIB, cpus=1, timeout=.02)
            self.assertEqual('HOST_CPU_RESERVED', blocked.exception.reason)
        finally:
            pool.release(first)
        replacement = pool.acquire(memory_bytes=GIB, cpus=1)
        self.assertEqual(250, replacement.cpu_millis)
        pool.release(replacement)

    def test_unknown_constraint_blocks_physical_admission_and_recovers_after_measurement(self):
        pool = self.pool(None)
        with self.assertRaises(workspace_resources.WorkspaceCapacityError) as blocked:
            pool.acquire(memory_bytes=GIB, cpus=1)
        self.assertEqual('HOST_CAPACITY_UNMEASURED', blocked.exception.reason)
        self.assertEqual(0, pool.snapshot()['active'])
        pool.observe = self.pool(windows_resources.cpu_capacity(kernel=Kernel())).observe
        recovered = pool.acquire(memory_bytes=GIB, cpus=1)
        self.assertEqual(1000, recovered.cpu_millis)
        pool.release(recovered)

    @unittest.skipUnless(os.name == 'nt', 'Requires the native Windows process/job query APIs')
    def test_native_windows_constraint_observation_is_bounded_and_read_only(self):
        observed = windows_resources.cpu_capacity()
        self.assertIsNotNone(observed)
        self.assertEqual('MEASURED', observed['origin'])
        self.assertGreater(observed['capacity_millis'], 0)
        self.assertLessEqual(observed['capacity_millis'], (os.cpu_count() or 1) * 1000)
