"""Advertise the existing Gateway listener on Windows Private networks only.

DNS-SD is a hint, never an identity or an access grant. Registration is
scoped to one interface and has no TXT payload, credential or control port.
"""
import ctypes
import ipaddress
import os
from pathlib import Path
import re
import socket
import subprocess
import threading
import time

from desktop.configuration import private_lan_ip

SERVICE_TYPE = '_gptmobile._tcp'
DNS_REQUEST_PENDING = 9506


def private_interfaces():
    """Return specific interface indices. Index zero would include public networks."""
    shell = Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    query = (
        'Get-NetConnectionProfile -NetworkCategory Private -ErrorAction Stop | '
        'ForEach-Object { Get-NetIPAddress -InterfaceIndex $_.InterfaceIndex -AddressFamily IPv4 '
        '-AddressState Preferred -ErrorAction SilentlyContinue } | '
        'ForEach-Object { "$($_.InterfaceIndex) $($_.IPAddress)" }'
    )
    result = subprocess.run([str(shell), '-NoProfile', '-NonInteractive', '-Command', query],
                            capture_output=True, timeout=6, check=True, creationflags=subprocess.CREATE_NO_WINDOW)
    return result.stdout.decode('ascii', 'ignore').splitlines()


def announcement(cfg, interfaces, enabled, running):
    """Match one Private interface on the configured listener. Never advertise a wildcard."""
    if not enabled or not running or cfg.get('access') != 'network':
        return None
    host, port = cfg.get('bind_host'), cfg.get('port')
    if type(port) is not int or not 1024 <= port <= 65535:
        return None
    for row in interfaces:
        match = re.fullmatch(r'([1-9][0-9]{0,8}) ([0-9.]{7,15})', row.strip())
        if match and private_lan_ip(match[2]) and host in (match[2], '0.0.0.0'):
            return (int(match[1]), match[2], port)
    return None


class _Request(ctypes.Structure):
    # windns.h DNS_SERVICE_REGISTER_REQUEST. The OS owns the mDNS listener.
    _fields_ = [('version', ctypes.c_uint32), ('index', ctypes.c_uint32),
                ('instance', ctypes.c_void_p), ('callback', ctypes.c_void_p),
                ('context', ctypes.c_void_p), ('credentials', ctypes.c_void_p),
                ('unicast', ctypes.c_int32)]


# Keep the ctypes callback and request alive even if a native completion arrives
# after a route change. Wait until Windows releases it before registering again.
_pending = set()


class _Registration:
    def __init__(self, index, host, port):
        dns = self.dns = ctypes.WinDLL('dnsapi.dll', winmode=0x800)  # System32 only
        ptr = ctypes.c_void_p
        dns.DnsServiceConstructInstance.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p, ptr, ptr,
                                                   ctypes.c_ushort, ctypes.c_ushort, ctypes.c_ushort,
                                                   ctypes.c_uint32, ptr, ptr]
        dns.DnsServiceConstructInstance.restype = ptr
        for fn in (dns.DnsServiceRegister, dns.DnsServiceDeRegister):
            fn.argtypes = [ctypes.POINTER(_Request), ptr]
            fn.restype = ctypes.c_uint32
        dns.DnsServiceFreeInstance.argtypes = [ptr]
        dns.DnsServiceFreeInstance.restype = None
        machine = re.sub(r'[^a-zA-Z0-9-]', '-', socket.gethostname().split('.')[0])[:40].strip('-') or 'PC'
        self.callback = ctypes.WINFUNCTYPE(None, ctypes.c_uint32, ptr, ptr)(self._complete)
        address = (ctypes.c_ubyte * 4).from_buffer_copy(ipaddress.IPv4Address(host).packed)
        instance = dns.DnsServiceConstructInstance(f'{machine}.{SERVICE_TYPE}.local', machine + '.local',
                                                   ctypes.byref(address), None, port, 0, 0, 0, None, None)
        if not instance:
            raise OSError('Could not create the local discovery entry')
        self.request = _Request(1, index, instance, ctypes.cast(self.callback, ptr), None, None, 0)
        self.ready = threading.Event()
        self.closed = False
        self.removing = False
        self.lock = threading.RLock()
        _pending.add(self)
        if dns.DnsServiceRegister(ctypes.byref(self.request), None) != DNS_REQUEST_PENDING:
            self._release()
            raise OSError('Windows DNS-SD registration unavailable')

    def _complete(self, status, context, instance):
        with self.lock:
            if instance and instance != self.request.instance:
                self.dns.DnsServiceFreeInstance(instance)
            if status or self.removing:
                self._release()
            self.ready.set()
            if self.closed and self.request.instance:
                self.close()

    def _release(self):
        if self.request.instance:
            self.dns.DnsServiceFreeInstance(self.request.instance)
            self.request.instance = None
        _pending.discard(self)

    def close(self):
        with self.lock:
            self.closed = True
            if self.ready.is_set() and not self.removing and self.request.instance:
                self.removing = True
                if self.dns.DnsServiceDeRegister(ctypes.byref(self.request), None) != DNS_REQUEST_PENDING:
                    self._release()


def _advertise(manager, stop):
    from desktop.configuration import gateway_automation
    probe_at, rows, active, target = 0, (), None, None
    try:
        while not stop.is_set():
            try:
                cfg = manager.cfg
                running = manager.status.get('state') == 'running' and manager.child is not None and manager.child.poll() is None
                enabled = running and cfg['access'] == 'network' and gateway_automation(manager.root)['automatic'] is True
                if not enabled:
                    rows, probe_at = (), 0
                elif time.monotonic() >= probe_at:
                    probe_at = time.monotonic() + 30
                    rows = ()
                    rows = private_interfaces()
                current = announcement(cfg, rows, enabled, running)
                if active and (current != target or not active.request.instance):
                    active.close()
                    active = None
                if not stop.is_set() and current and not active and not _pending:
                    active = _Registration(*current)
                    target = current
            except (OSError, ValueError, KeyError, AttributeError, subprocess.SubprocessError):
                if active:
                    active.close()
                    active = None
                manager.log.debug('Discovery unavailable. Direct connections remain available.')
                stop.wait(10)
            stop.wait(3)
    finally:
        if active:
            active.close()


def start_discovery(manager):
    stop = threading.Event()
    if os.name == 'nt':
        threading.Thread(target=_advertise, args=(manager, stop), name='gateway-discovery', daemon=True).start()
    return stop
