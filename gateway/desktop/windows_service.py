"""Opt-in Windows SCM adapter. The installed supervisor remains the sole runtime owner."""
import ctypes
from ctypes import wintypes
import json
import os
from pathlib import Path
import subprocess
import threading
import time

from desktop.configuration import atomic_json

NAME = 'GPTMobileGateway'
STOPPED, START_PENDING, STOP_PENDING, RUNNING = 1, 2, 3, 4


def last_boot():
    """Use the OS boot observation, never the manager start time or last sign-in."""
    executable = Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    result = subprocess.run([str(executable), '-NoLogo', '-NoProfile', '-NonInteractive', '-Command',
        "$ErrorActionPreference='Stop'; [DateTimeOffset]::new((Get-CimInstance Win32_OperatingSystem).LastBootUpTime).ToUnixTimeSeconds()"],
        stdin=subprocess.DEVNULL, capture_output=True, check=True, timeout=12,
        creationflags=subprocess.CREATE_NO_WINDOW)
    return int(result.stdout.strip())


def record_start(root, boot, status, health, started, now):
    """Only two different, admitted runtimes on increasing OS boot epochs prove restart."""
    evidence = status.get('runtimeVerification') or {}
    instance = evidence.get('instanceId')
    if (type(boot) is not int or not 0 < boot <= started <= now
            or status.get('state') != 'running' or not isinstance(instance, str) or not instance
            or not started <= evidence.get('verifiedAt', 0) <= now
            or evidence.get('protocol') != 1 or health.get('protocol') != 1
            or not evidence.get('version') or health.get('version') != evidence['version']
            or status.get('version') != evidence['version'] or health.get('instanceId') != instance
            or health.get('runtimeHealthy') is not True or (health.get('service') or {}).get('draining') is not False):
        raise ValueError('The admitted Gateway runtime could not be verified for this boot')
    path = root / 'service-startup.json'
    previous = {}
    if path.exists():
        if path.is_symlink() or path.stat().st_size > 8192:
            raise ValueError('Unusable prior service receipt')
        previous = json.loads(path.read_text(encoding='utf-8'))
        if (previous.get('schema') != 'gateway.service-startup.v1'
                or type(previous.get('boot')) is not int or not 0 < previous['boot'] <= boot
                or not isinstance(previous.get('instance'), str) or not previous['instance']
                or type(previous.get('verified')) not in (int, float)
                or not previous['boot'] <= previous['verified'] <= started):
            raise ValueError('Prior service startup is inconsistent')
    reboot = bool(previous and previous['boot'] < boot and previous['verified'] < boot
                  and previous['instance'] != instance)
    receipt = {'schema': 'gateway.service-startup.v1', 'boot': boot, 'verified': now,
               'instance': instance, 'version': evidence['version'], 'previousBoot': previous.get('boot'),
               'rebootVerified': reboot}
    atomic_json(path, receipt, retry_windows_sharing=True)
    return receipt


class ServiceControl:
    def __init__(self):
        self.stop = threading.Event()
        self.started = time.time()
        self.observed = False
        self.retry_at = 0

    def poll(self, manager):
        if self.stop.is_set():
            if manager.stop():
                manager.publish(state='stopped')
                return True
            return False
        if not self.observed and manager.status.get('state') == 'running' and time.monotonic() >= self.retry_at:
            self.retry_at = time.monotonic() + 60
            try:
                boot = last_boot()
                health = manager.control()
                receipt = record_start(manager.root, boot, manager.status, health, self.started, time.time())
                manager.publish(serviceStartup=receipt)
                self.observed = True
            except (OSError, TypeError, ValueError, AttributeError, subprocess.SubprocessError):
                manager.log.warning('Service is active but boot verification is unavailable')
        return False


def dispatch(root):
    """Register callbacks on the SCM thread and run supervision outside the control handler."""
    from desktop.manager import RESTART, supervise
    if os.name != 'nt':
        raise OSError('Windows service management requires Windows')
    api = ctypes.WinDLL('advapi32', use_last_error=True)
    dword, ptr = wintypes.DWORD, ctypes.c_void_p
    handler = ctypes.WINFUNCTYPE(dword, dword, dword, ptr, ptr)
    main = ctypes.WINFUNCTYPE(None, dword, ctypes.POINTER(wintypes.LPWSTR))

    class Entry(ctypes.Structure):
        _fields_ = [('name', wintypes.LPWSTR), ('callback', main)]

    class Status(ctypes.Structure):
        _fields_ = [(name, dword) for name in ('kind', 'state', 'accepted', 'error', 'code', 'checkpoint', 'wait')]

    register = api.RegisterServiceCtrlHandlerExW
    register.argtypes, register.restype = (wintypes.LPCWSTR, handler, ptr), wintypes.HANDLE
    publish = api.SetServiceStatus
    publish.argtypes, publish.restype = (wintypes.HANDLE, ctypes.POINTER(Status)), wintypes.BOOL
    start = api.StartServiceCtrlDispatcherW
    start.argtypes, start.restype = (ctypes.POINTER(Entry),), wintypes.BOOL
    control = ServiceControl()
    outcome = [1]

    @handler
    def handle(code, event, data, context):
        if code in (1, 5):  # STOP and SHUTDOWN. No blocking work on the handler thread.
            control.stop.set()
            return 0
        return 0 if code == 4 else 120

    @main
    def service_main(argc, argv):
        handle_id = register(NAME, handle, None)
        if not handle_id:
            return

        def report(state, checkpoint=0):
            status = Status(0x10, state, 5 if state == RUNNING else 0,
                            1066 if state == STOPPED and outcome[0] else 0,
                            outcome[0] if state == STOPPED else 0, checkpoint, 30000 if checkpoint else 0)
            if not publish(handle_id, ctypes.byref(status)):
                raise ctypes.WinError(ctypes.get_last_error())

        def worker():
            while True:
                value = supervise(root, headless=True, service=control)
                if value != RESTART or control.stop.is_set():
                    outcome[0] = 0 if value == RESTART else value
                    return

        try:
            report(START_PENDING, 1)
            thread = threading.Thread(target=worker, name='gateway-service')
            thread.start()
            # SCM running measures the supervisor. Engine readiness is a separate live observation.
            report(RUNNING)
            checkpoint = 0
            while thread.is_alive():
                thread.join(2)
                if control.stop.is_set() and thread.is_alive():
                    checkpoint += 1
                    report(STOP_PENDING, checkpoint)
        finally:
            report(STOPPED)

    entries = (Entry * 2)(Entry(NAME, service_main), Entry())
    if not start(entries):
        raise ctypes.WinError(ctypes.get_last_error())
    return outcome[0]
