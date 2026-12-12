"""Read-only Windows CPU constraints for the existing host reservation pool.

GetProcessAffinityMask reports the current primary processor group. The job
query reports the immediate job, not a complete nested-job hierarchy. These
observations are a conservative local scheduling budget, never proof of Docker
Desktop VM or accelerator capacity. An unreadable constraint stays unknown.

API contracts:
https://learn.microsoft.com/windows/win32/api/winbase/nf-winbase-getprocessaffinitymask
https://learn.microsoft.com/windows/win32/api/jobapi2/nf-jobapi2-queryinformationjobobject
https://learn.microsoft.com/windows/win32/api/winnt/ns-winnt-jobobject_cpu_rate_control_information
"""
import ctypes as c


class Rate(c.Structure):
    _fields_ = [('flags', c.c_uint32), ('value', c.c_uint32)]


def cpu_capacity(*, kernel=None):
    try:
        kernel = kernel if kernel is not None else c.WinDLL('kernel32', use_last_error=True)
        kernel.GetCurrentProcess.argtypes = []
        kernel.GetCurrentProcess.restype = c.c_void_p
        kernel.GetProcessAffinityMask.argtypes = [c.c_void_p, c.POINTER(c.c_size_t), c.POINTER(c.c_size_t)]
        kernel.GetProcessAffinityMask.restype = c.c_int32
        kernel.IsProcessInJob.argtypes = [c.c_void_p, c.c_void_p, c.POINTER(c.c_int32)]
        kernel.IsProcessInJob.restype = c.c_int32
        kernel.QueryInformationJobObject.argtypes = [c.c_void_p, c.c_int32, c.c_void_p, c.c_uint32,
                                                    c.POINTER(c.c_uint32)]
        kernel.QueryInformationJobObject.restype = c.c_int32
        process = kernel.GetCurrentProcess()
        allowed, system, in_job = c.c_size_t(), c.c_size_t(), c.c_int32()
        if not kernel.GetProcessAffinityMask(process, c.byref(allowed), c.byref(system)):
            return None
        if not allowed.value or not system.value or allowed.value & ~system.value:
            return None
        if not kernel.IsProcessInJob(process, None, c.byref(in_job)) or in_job.value not in (0, 1):
            return None
        capacity, source = allowed.value.bit_count() * 1000, 'WINDOWS_PROCESS_AFFINITY'
        if in_job.value:
            rate, returned = Rate(), c.c_uint32()
            if (not kernel.QueryInformationJobObject(None, 15, c.byref(rate), c.sizeof(rate), c.byref(returned))
                    or returned.value != c.sizeof(rate) or rate.flags & ~0x1f):
                return None
            enabled, weighted, hard, bounded = (bool(rate.flags & flag) for flag in (0x1, 0x2, 0x4, 0x10))
            if not enabled and rate.flags or weighted and (hard or bounded) or hard and bounded:
                return None
            if enabled and weighted:
                # Relative weight is not a measurable number of CPU cores.
                if not 1 <= rate.value <= 9:
                    return None
            elif enabled:
                maximum = rate.value >> 16 if bounded else rate.value
                minimum = rate.value & 0xffff if bounded else 0
                if not 1 <= maximum <= 10000 or minimum > maximum:
                    return None
                capacity = capacity * maximum // 10000
                source = 'WINDOWS_JOB_CPU_RATE'
        if capacity <= 0:
            return None
        return dict(origin='MEASURED', capacity_millis=capacity, source=source,
                    scope='PROCESS_PRIMARY_GROUP_AND_IMMEDIATE_JOB')
    except (OSError, ValueError, AttributeError, TypeError):
        return None
