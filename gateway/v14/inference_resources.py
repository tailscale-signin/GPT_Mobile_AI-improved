"""Measured Gateway RAM and honest per-request memory admission.

Host RAM is never advertised as accelerator or remote-backend memory. Unknown
backend allocations keep admission serial; an exact runtime/model profile and
fresh backend observation are both required before memory-qualified overlap.
"""
from __future__ import annotations

import copy
import ctypes
import ipaddress
import json
import os
import threading
import time
from pathlib import Path
from urllib.parse import urlsplit

from v14.execution_binding import fingerprint

MIB = 1024 * 1024


def integer(value, maximum=2 ** 60):
    return type(value) is int and 0 <= value <= maximum


def local_endpoint(value):
    try:
        # DNS aliases are not proof that backend and Gateway share host RAM.
        return ipaddress.ip_address(urlsplit(value).hostname).is_loopback
    except (ValueError, TypeError):
        return False


def host_memory():
    """Bounded, dependency-free measurements; no process/source data is exposed."""
    try:
        if os.name == 'nt':
            class MemoryStatus(ctypes.Structure):
                _fields_ = [('length', ctypes.c_ulong), ('load', ctypes.c_ulong)] + [
                    (name, ctypes.c_ulonglong) for name in
                    ('total', 'available', 'page_total', 'page_available', 'virtual_total', 'virtual_available', 'extended')]
            status = MemoryStatus()
            status.length = ctypes.sizeof(status)
            if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
                return None
            total, available, source = int(status.total), int(status.available), 'WINDOWS_GLOBAL_MEMORY_STATUS'
        else:
            with open('/proc/meminfo', encoding='ascii') as handle:
                fields = {line.split(':', 1)[0]: int(line.split()[1]) * 1024
                          for line in handle.read(65536).splitlines() if line.startswith(('MemTotal:', 'MemAvailable:'))}
            total, available, source = fields['MemTotal'], fields['MemAvailable'], 'PROC_MEMINFO'
            # Every ancestor can constrain the process. Resolve only bounded
            # v2 cgroup paths under their fixed mount; never an input path.
            try:
                with open('/proc/self/cgroup', encoding='ascii') as handle:
                    paths = [line[3:].strip() for line in handle.read(65536).splitlines() if line.startswith('0::')]
            except OSError:
                paths = []
            visited = set()
            for relative in [''] + paths:
                components = relative.strip('/').split('/') if relative.strip('/') else []
                if any(value in {'.', '..'} for value in components):
                    continue
                for depth in range(len(components), -1, -1):
                    directory = Path('/sys/fs/cgroup').joinpath(*components[:depth])
                    if directory in visited:
                        continue
                    visited.add(directory)
                    try:
                        limit = (directory / 'memory.max').read_text(encoding='ascii')[:64].strip()
                        used = int((directory / 'memory.current').read_text(encoding='ascii')[:64])
                        if limit == 'max':
                            continue
                        limit = int(limit)
                        if limit > 0 and used >= 0:
                            # A larger parent limit can still have less headroom
                            # because its other children consume the same budget.
                            total, available = min(total, limit), min(available, max(0, limit - used))
                            source = 'CGROUP_V2_LIMIT'
                    except (OSError, ValueError):
                        pass
        if not integer(total) or total == 0 or not integer(available) or available > total:
            return None
        return {'origin': 'MEASURED', 'source': source, 'total_bytes': total, 'available_bytes': available,
                'reserve_bytes': min(512 * MIB, max(16 * MIB, total // 20))}
    except (OSError, KeyError, ValueError, AttributeError):
        return None


class MemoryObserver:
    def __init__(self, runtime, *, clock=time.monotonic, host=host_memory):
        self.runtime, self.clock, self.host = runtime, clock, host
        self.lock, self.cached, self.cache_identity = threading.Lock(), None, None

    def __call__(self):
        with self.lock:
            now = self.clock()
            callback = getattr(self.runtime, 'inference_backend_memory_snapshot', None)
            from v14.inference_device_memory import observation_identity, device_memory_snapshot
            identity = observation_identity(self.runtime), id(callback)
            if self.cached and identity == self.cache_identity and 0 <= now - self.cached['observed_monotonic'] < .25:
                return copy.deepcopy(self.cached)
            measured = self.host()
            host = dict(measured, observed_monotonic=now) if measured else {'origin': 'UNKNOWN'}
            backend = {'origin': 'UNKNOWN', 'reason': 'BACKEND_ALLOCATION_NOT_MEASURED'}
            if callable(callback):
                try:
                    value = callback()
                    if isinstance(value, dict):
                        backend = copy.deepcopy(value)
                except Exception:
                    backend['reason'] = 'BACKEND_OBSERVER_UNAVAILABLE'
            else:
                backend = device_memory_snapshot(self.runtime, clock=self.clock)
            self.cached = {'schema_version': 1, 'observed_monotonic': now, 'host': host, 'backend': backend}
            self.cache_identity = identity
            return copy.deepcopy(self.cached)


def configured_memory_profile(runtime):
    """Read only host configuration; no request or model result can qualify memory."""
    value = getattr(runtime, 'GATEWAY_INFERENCE_MEMORY_PROFILE', None) or os.getenv('GATEWAY_INFERENCE_MEMORY_PROFILE')
    try:
        if isinstance(value, str) and len(value) <= 8192:
            value = json.loads(value)
        return copy.deepcopy(value) if isinstance(value, dict) else None
    except (ValueError, TypeError, RecursionError):
        return None


def memory_profile(runtime, capability):
    """Accept only an operator-qualified footprint for this exact loaded runtime.

    A profile contains measured worst-case workspace and KV bytes/token. It is
    deliberately not inferred from weight size, parameter count, or host RAM.
    Its values alone never establish available backend memory.
    """
    value = configured_memory_profile(runtime)
    try:
        if not isinstance(value, dict) or not isinstance(capability, dict):
            return None
        expected = {key: capability.get(key) for key in
                    ('backend_endpoint_identity', 'requested_model_id', 'model_revision', 'template_digest', 'backend_build', 'context_tokens', 'runtime_config_revision')}
        if any(item is None for item in expected.values()) or any(value.get(key) != item for key, item in expected.items()):
            return None
        if (type(value.get('schema_version')) is not int or value['schema_version'] != 1 or value.get('origin') != 'QUALIFIED_RUNTIME_MEASUREMENT'
                or value.get('memory_domain') not in {'HOST', 'DEVICE'}
                or not integer(value.get('kv_bytes_per_token'), 64 * MIB) or value['kv_bytes_per_token'] == 0
                or not integer(value.get('workspace_bytes'))):
            return None
        if value['memory_domain'] == 'HOST' and not local_endpoint(getattr(runtime, 'LLAMA_BASE', '')):
            return None
        return dict(value, profile_digest=fingerprint(value))
    except (ValueError, TypeError):
        return None


def reservation(runtime, byte_length, tokens, capability=None):
    if not integer(byte_length) or not integer(tokens):
        raise ValueError('Invalid memory reservation dimensions')
    # Retained request, JSON/UTF-8 transport copies and bounded decoded output.
    # This is a conservative allocation bound, not a hardware measurement.
    host = 4 * byte_length + 32 * tokens + MIB
    result = {'schema_version': 1, 'host_bytes': host, 'host_origin': 'CONSERVATIVE_REQUEST_BUFFER_BOUND',
              'backend_bytes': None, 'backend_origin': 'UNKNOWN', 'backend_tokens': tokens,
              'backend_endpoint_identity': (capability or {}).get('backend_endpoint_identity'),
              'requested_model_id': (capability or {}).get('requested_model_id')}
    hardware = (capability or {}).get('hardware') or {}
    # These are reported allocation facts, not free-memory measurements. Keep
    # the evidence in a separate revision because the general model capability
    # intentionally excludes hardware; queued/physical guards still fence it.
    allocation = {name: hardware[name] for name in ('model_file_digest', 'offloaded_layers', 'accelerator', 'memory') if name in hardware}
    result['allocation_revision'] = fingerprint(allocation)
    reported = (hardware.get('memory') or {}).get('value') or {}
    if isinstance(reported, dict):
        for name in ('resident_bytes', 'vram_bytes'):
            if integer(reported.get(name)):
                result[name] = reported[name]
    # Loaded weights/preallocated KV are already reflected in observed free
    # memory. Reporting them must never add that resident allocation per call.
    profile = memory_profile(runtime, capability)
    if profile is not None:
        result.update(backend_bytes=profile['workspace_bytes'] + tokens * profile['kv_bytes_per_token'],
                      backend_origin='QUALIFIED_RUNTIME_MEASUREMENT', memory_domain=profile['memory_domain'],
                      profile_digest=profile['profile_digest'])
    if not integer(host) or result['backend_bytes'] is not None and not integer(result['backend_bytes']):
        raise ValueError('Inference memory reservation exceeds supported dimensions')
    return result


def admission(runtime, byte_length, tokens, capability=None):
    memory = reservation(runtime, byte_length, tokens, capability)
    return {'byte_length': byte_length, 'tokens': tokens, 'memory_bytes': memory['host_bytes'], 'memory_reservation': memory}
