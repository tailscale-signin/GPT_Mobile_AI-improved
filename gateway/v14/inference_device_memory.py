"""Local NVIDIA headroom for an explicitly qualified single-device runtime.

The operator's measured profile owns the model/device association. A numeric
loopback route and its current configuration must match before this read-only
observer queries that exact GPU. Host RAM, remote devices and an arbitrary first
GPU never substitute for the qualified device. This does not qualify a model's
footprint, authorize more slots, or impose a limit on unrelated GPU clients.
"""
from __future__ import annotations

import os
from pathlib import Path
import re
import shutil
import time

from v14.execution_binding import configured_route, fingerprint
from v14.inference_resources import MIB, configured_memory_profile, integer, local_endpoint, memory_profile

GPU_UUID = re.compile(r'GPU-[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}')


def qualified_device(runtime):
    profile = configured_memory_profile(runtime)
    if not isinstance(profile, dict) or profile.get('memory_domain') != 'DEVICE':
        return None
    if (not isinstance(profile.get('device_uuid'), str) or GPU_UUID.fullmatch(profile['device_uuid']) is None
            or not integer(profile.get('device_reserve_bytes', 256 * MIB))
            or not local_endpoint(getattr(runtime, 'LLAMA_BASE', ''))):
        return None
    try:
        kind = getattr(runtime, 'GATEWAY_INFERENCE_PROVIDER', None) or os.getenv('GATEWAY_INFERENCE_PROVIDER', 'LLAMA')
        route = configured_route(runtime, str(kind).upper())
        if (profile.get('backend_endpoint_identity') != route['endpoint_identity']
                or profile.get('runtime_config_revision') != route['runtime_config_revision']):
            return None
        # The same profile is checked again against the actual selected model
        # capabilities when reserving and immediately before physical dispatch.
        return memory_profile(runtime, profile)
    except (ValueError, TypeError, RecursionError):
        return None


def observation_identity(runtime):
    """Invalidate the short measurement cache on profile or route replacement."""
    profile = qualified_device(runtime)
    return None if profile is None else profile['profile_digest']


def _gpu_fields(device_uuid, fields):
    """One bounded native query, no shell, mutation, model input or secret env."""
    found = shutil.which('nvidia-smi')
    if found is None and os.name == 'nt':
        candidate = Path(os.environ.get('SystemRoot', r'C:\Windows')) / 'System32/nvidia-smi.exe'
        found = str(candidate) if candidate.is_file() else None
    if found is None:
        raise ValueError('Device memory observer unavailable')
    from desktop.repository_validation import run
    environment = {'PATH': os.defpath, 'LANG': 'C', 'LC_ALL': 'C'}
    if os.name == 'nt' and os.environ.get('SystemRoot'):
        environment['SystemRoot'] = os.environ['SystemRoot']
    selector = ['--id=' + device_uuid] if device_uuid else []
    raw = run([str(Path(found).resolve()), *selector,
               '--query-gpu=' + fields, '--format=csv,noheader,nounits'],
              env=environment, timeout=2, maximum=4096, raw_output=True, label='Observe GPU memory')
    if not isinstance(raw, bytes) or len(raw) > 4096:
        raise ValueError('Device memory response exceeds its bound')
    rows = raw.decode('ascii').strip().splitlines()
    if len(rows) != 1:
        raise ValueError('Device memory response is ambiguous')
    return [part.strip() for part in rows[0].split(',')]


def nvidia_host_sample(runtime):
    """Host metrics only. No guessed GPU selection or model attribution."""
    profile = qualified_device(runtime)
    device = profile['device_uuid'] if profile else None
    columns = _gpu_fields(device, 'uuid,memory.total,memory.used,utilization.gpu,temperature.gpu,power.draw')
    if len(columns) != 6 or not GPU_UUID.fullmatch(columns[0]) or device and device != columns[0]:
        return {}
    _, total, used, utilization, temperature, power = columns
    sample = {'gpuScope': 'HOST_DEVICE'}
    if re.fullmatch('[0-9]{1,8}', total) and re.fullmatch('[0-9]{1,8}', used) and int(used) <= int(total) > 0:
        sample.update(vramUsedMiB=int(used), vramTotalMiB=int(total))
    if re.fullmatch('[0-9]{1,3}', utilization) and int(utilization) <= 100:
        sample['gpuPercent'] = int(utilization)
    if re.fullmatch('[0-9]{1,3}', temperature) and int(temperature) <= 150:
        sample['temperatureC'] = int(temperature)
    if re.fullmatch(r'[0-9]{1,4}(?:\.[0-9]{1,6})?', power):
        sample['powerW'] = float(power)
    return sample


def nvidia_memory(device_uuid, *, include_utilization=False, include_temperature=False):
    fields = ('uuid,memory.total,memory.free' + (',utilization.gpu' if include_utilization else '')
              + (',temperature.gpu' if include_temperature else ''))
    columns = _gpu_fields(device_uuid, fields)
    if (len(columns) != 3 + int(include_utilization) + int(include_temperature) or columns[0] != device_uuid
            or any(re.fullmatch(r'[0-9]{1,12}', field) is None for field in columns[1:3])):
        raise ValueError('Device memory identity or dimensions unavailable')
    total, available = int(columns[1]) * MIB, int(columns[2]) * MIB
    if not integer(total) or total == 0 or not integer(available) or available > total:
        raise ValueError('Device memory dimensions invalid')
    result = {'total_bytes': total, 'available_bytes': available}
    if include_utilization and re.fullmatch(r'[0-9]{1,3}', columns[3]) and int(columns[3]) <= 100:
        result['utilization_percent'] = int(columns[3])
    if include_temperature:
        temperature = columns[3 + int(include_utilization)]
        if re.fullmatch(r'[0-9]{1,3}', temperature) and 0 <= int(temperature) <= 150:
            result['temperature_celsius'] = int(temperature)
    return result


def device_memory_snapshot(runtime, *, clock=time.monotonic, probe=None):
    unknown = {'origin': 'UNKNOWN', 'reason': 'BACKEND_ALLOCATION_NOT_MEASURED'}
    profile = qualified_device(runtime)
    if profile is None:
        return unknown
    started = clock()
    try:
        observed = (probe or nvidia_memory)(profile['device_uuid'])
        finished = clock()
        # Late output and configuration changed during a native call are not
        # fresh measurements for the reservation that requested this sample.
        current = qualified_device(runtime)
        if (not 0 <= finished - started <= 2.5 or current is None
                or current['profile_digest'] != profile['profile_digest']):
            return dict(unknown, reason='DEVICE_OBSERVATION_CHANGED')
        if (not isinstance(observed, dict) or not integer(observed.get('total_bytes'))
                or observed['total_bytes'] == 0 or not integer(observed.get('available_bytes'))
                or observed['available_bytes'] > observed['total_bytes']):
            return dict(unknown, reason='DEVICE_OBSERVATION_INVALID')
        result = {'origin': 'MEASURED', 'source': 'NVIDIA_SMI', 'observed_monotonic': started,
                'total_bytes': observed['total_bytes'], 'available_bytes': observed['available_bytes'],
                'reserve_bytes': profile.get('device_reserve_bytes', 256 * MIB),
                'backend_endpoint_identity': profile['backend_endpoint_identity'],
                'requested_model_id': profile['requested_model_id'], 'profile_digest': profile['profile_digest'],
                'device_identity': fingerprint(profile['device_uuid'])}
        utilization = observed.get('utilization_percent')
        if type(utilization) is int and 0 <= utilization <= 100:
            result['utilization_percent'] = utilization
        temperature = observed.get('temperature_celsius')
        if type(temperature) is int and 0 <= temperature <= 150:
            result['temperature_celsius'] = temperature
        return result
    except Exception:
        # Never project executable paths, driver diagnostics, or raw output.
        return dict(unknown, reason='DEVICE_OBSERVER_UNAVAILABLE')
