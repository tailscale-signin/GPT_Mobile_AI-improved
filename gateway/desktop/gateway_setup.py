"""Bounded, read-only hardware observations and reviewed network setup decisions."""
import ipaddress
import json
import os
import platform
from pathlib import Path
import subprocess


def hardware():
    """Return available observations. Missing vendor data remains unknown."""
    result = {'cpu': platform.processor() or platform.machine() or 'Unknown', 'gpus': []}
    if os.name != 'nt':
        return result
    powershell = Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    # CIM reports AdapterRAM as a 32-bit value on some drivers. Keep it as
    # reported and never use it for model admission or memory allocation.
    script = (
        "$ErrorActionPreference='Stop';"
        "$cpu=Get-CimInstance Win32_Processor | Select-Object -First 1 -ExpandProperty Name;"
        "$ram=(Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory;"
        "$gpu=@(Get-CimInstance Win32_VideoController | Select-Object -First 16 Name,AdapterRAM);"
        "@{cpu=$cpu;ramBytes=$ram;gpus=$gpu} | ConvertTo-Json -Depth 3 -Compress"
    )
    try:
        run = subprocess.run([str(powershell), '-NoProfile', '-NonInteractive', '-Command', script],
                             capture_output=True, timeout=8, check=True,
                             creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        if len(run.stdout) > 32768:
            return result
        data = json.loads(run.stdout.decode('utf-8-sig'))
        if isinstance(data.get('cpu'), str):
            result['cpu'] = data['cpu'][:256]
        if type(data.get('ramBytes')) is int and data['ramBytes'] > 0:
            result['ramBytes'] = data['ramBytes']
        if isinstance(data.get('gpus'), list):
            result['gpus'] = [{'name': gpu['Name'][:256],
                               'reportedMemoryBytes': gpu.get('AdapterRAM')
                               if type(gpu.get('AdapterRAM')) is int and gpu['AdapterRAM'] > 0 else None}
                              for gpu in data['gpus'][:16]
                              if isinstance(gpu, dict) and isinstance(gpu.get('Name'), str)]
    except (OSError, ValueError, TypeError, AttributeError, subprocess.SubprocessError):
        pass
    return result


def network_plan(current, candidate):
    """Only recommend private LAN or authorized overlay addresses."""
    allowed = tuple(map(ipaddress.ip_network, (
        '10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', '100.64.0.0/10', 'fd7a:115c:a1e0::/48'
    )))
    try:
        address = ipaddress.ip_address(candidate)
        available = any(address in block for block in allowed)
    except ValueError:
        available = False
    try:
        ready = any(ipaddress.ip_address(current['bind_host']) in block for block in allowed)
    except (KeyError, ValueError):
        ready = False
    return {'original': current, 'recommended_host': str(address) if available else '',
            'network_ready': ready, 'available': available}


def reviewed_network_change(original, requested_host, current, detected_host):
    """Reject stale reviews and any address outside the detected private network."""
    plan = network_plan(current, detected_host)
    if not plan['available'] or original != current or requested_host != plan['recommended_host']:
        raise ValueError('The network changed. Review the recommendation again.')
    return {'bind_host': plan['recommended_host']}
