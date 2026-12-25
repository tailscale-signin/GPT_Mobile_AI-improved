"""Local-only connection address inventory for the desktop setup screen."""
import ipaddress
import json
import os
from pathlib import Path
import socket
import subprocess

from desktop.configuration import load

NETWORKS = tuple(map(ipaddress.ip_network, (
    '10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', '100.64.0.0/10',
    'fc00::/7'
)))


def candidates(addresses, bind_host, port, connect):
    """Return only selected private interfaces; a local TCP test cannot prove phone reachability."""
    bind = ipaddress.ip_address(bind_host)
    result = []
    seen = set()
    for raw in addresses[:128]:
        try:
            if not isinstance(raw, str) or '%' in raw:
                continue
            address = ipaddress.ip_address(raw)
        except ValueError:
            continue
        if address in seen or not any(address in network for network in NETWORKS):
            continue
        if address != bind and not (bind.is_unspecified and bind.version == address.version):
            continue
        seen.add(address)
        host = str(address)
        result.append({'address': host, 'port': port,
                       'network': 'Overlay' if address in ipaddress.ip_network('100.64.0.0/10') or
                       address in ipaddress.ip_network('fd7a:115c:a1e0::/48') else 'Private network',
                       'local_tcp': bool(connect(host, port))})
        if len(result) == 16:
            break
    return result


def local_tcp(host, port):
    try:
        with socket.create_connection((host, port), timeout=.25):
            return True
    except OSError:
        return False


def collect(root):
    cfg = load(root)
    if os.name != 'nt':
        return {'addresses': [], 'available': False}
    powershell = Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    script = ("@((Get-NetIPAddress -AddressState Preferred -ErrorAction Stop | "
              "Where-Object { $_.SkipAsSource -eq $false } | Select-Object -ExpandProperty IPAddress)) | ConvertTo-Json -Compress")
    try:
        run = subprocess.run([str(powershell), '-NoProfile', '-NonInteractive', '-Command', script],
                             capture_output=True, timeout=6, check=True,
                             creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        if len(run.stdout) > 32768:
            raise ValueError('Address inventory exceeded its bound')
        values = json.loads(run.stdout.decode('utf-8-sig'))
        if isinstance(values, str):
            values = [values]
        if not isinstance(values, list):
            raise ValueError('Invalid address inventory')
        return {'addresses': candidates(values, cfg['bind_host'], cfg['port'], local_tcp), 'available': True}
    except (OSError, ValueError, subprocess.SubprocessError):
        return {'addresses': [], 'available': False}
