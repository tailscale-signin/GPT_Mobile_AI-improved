"""Route the packaged Windows UI to WPF without transferring runtime ownership."""
import json
import os
import subprocess
import sys
import time
from pathlib import Path
from urllib.parse import urlsplit

from desktop.configuration import atomic_json
from v14.state_lock import StateDirectoryLock, StateDirectoryAlreadyOwned


NATIVE_VIEWS = ("Overview", "Devices", "AI center", "Marketplace", "Setup", "Chat", "Saved", "Jobs", "Tools", "Benchmarks",
                "Android controls", "Diagnostics", "Settings", "Connect phone", "Advanced settings")


def native_executable():
    return Path(sys.executable).parent / 'native' / 'Gateway.Desktop.exe'


def _launcher(root, command):
    powershell = Path(os.environ['SystemRoot']) / 'System32' / 'WindowsPowerShell' / 'v1.0' / 'powershell.exe'
    return subprocess.Popen([str(powershell), '-NoProfile', '-WindowStyle', 'Hidden', '-ExecutionPolicy', 'Bypass',
                      '-File', str(Path(root) / 'Start-Gateway.ps1'), '-Command', command],
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                     creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))


def start_supervisor(root):
    return _launcher(root, 'supervise')


def launch_installed_dashboard(root):
    _launcher(root, 'dashboard')
    return 0


def start_phone_notifications(manager):
    """Start the installed notification window once on local tray startup only."""
    from desktop.configuration import gateway_automation, private_lan_ip
    from v14.account_connection import overlay
    if (sys.platform != 'win32' or not getattr(sys, 'frozen', False) or manager.headless
            or getattr(manager, 'service', None) or not manager.tray or not manager.owner_controls
            or manager.cfg['access'] != 'network' or not native_executable().is_file()):
        return
    controls = manager.owner_controls
    host = urlsplit(controls.endpoint).hostname
    if (not private_lan_ip(host) or overlay(host) or not controls.connection_port()
            or not gateway_automation(manager.root)['automatic']):
        return
    prefs = manager.root / 'data' / 'desktop-appearance.json'
    if prefs.exists():
        if prefs.is_symlink() or prefs.stat().st_size > 8 * 1024 * 1024:
            return
        value = json.loads(prefs.read_text(encoding='utf-8-sig'))
        if not isinstance(value, dict) or value.get('tray', True) is not True:
            return
    if not manager.tray.ready.wait(3):
        return
    # At sign-in, Explorer can finish starting after the tray thread. Wait
    # briefly for the icon and TLS together, away from engine startup.
    for _ in range(30):
        if manager.tray.available and controls.description()['enabled']:
            break
        if manager.observer_stop.wait(.1):
            return
    if manager.observer_stop.is_set() or not manager.tray.available or not controls.description()['enabled']:
        return
    # A normal foreground launch already owns the native lock. Avoid starting
    # a second frozen interpreter while its supervisor is coming up.
    lock = StateDirectoryLock(manager.root / 'native-ui' / 'owner')
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        return
    lock.release()
    subprocess.Popen([sys.executable, 'dashboard', '--background', '--root', str(manager.root)],
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                     creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))


def show(root, view='Overview', smoke=False, *, background=False):
    view = {'Connection': 'Settings/Connection', 'GitHub': 'Tools/GitHub'}.get(view, view)
    executable = native_executable()
    if sys.platform != 'win32' or not getattr(sys, 'frozen', False) or not executable.is_file():
        return None
    lock = StateDirectoryLock(Path(root) / 'native-ui' / 'owner')
    since = time.time()
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        if not background:
            atomic_json(Path(root) / 'show-native.json', {'requestedAt': time.time(), 'view': view})
        return 0
    try:
        # The stable supervisor already serializes startup with its state-directory lock.
        # Open the window immediately, including when the backend is offline.
        if not smoke and not background:
            start_supervisor(root)
        args = [str(executable), '--root', str(root), '--runtime', str(Path(sys.executable)), '--view', view]
        if background:
            args.extend(['--background', '--background-since', str(since)])
        if smoke:
            args.append('--smoke-ui')
        try:
            result = subprocess.run(args, check=False).returncode
        except OSError:
            if smoke:
                raise
            return None
        return result if result == 0 or smoke else None
    finally:
        lock.release()
