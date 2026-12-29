"""Exercise the interactive, English Inno wizard in the isolated Windows packaging job."""
import ctypes
from ctypes import wintypes
from pathlib import Path
import subprocess
import time


def check_wizard(installer, root, output):
    user = ctypes.WinDLL('user32', use_last_error=True)
    callback = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    user.EnumWindows.argtypes = (callback, wintypes.LPARAM)
    user.EnumChildWindows.argtypes = (wintypes.HWND, callback, wintypes.LPARAM)
    user.SendMessageW.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM)
    user.SendMessageW.restype = wintypes.LPARAM
    user.PostMessageW.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM)
    user.GetClassNameW.argtypes = (wintypes.HWND, wintypes.LPWSTR, ctypes.c_int)
    user.IsWindowVisible.argtypes = (wintypes.HWND,)
    user.GetWindow.argtypes = (wintypes.HWND, wintypes.UINT)
    user.GetWindow.restype = wintypes.HWND

    def windows(parent=None):
        result = []
        @callback
        def collect(handle, unused):
            if user.IsWindowVisible(handle):
                result.append(handle)
            return True
        if parent:
            user.EnumChildWindows(parent, collect, 0)
        else:
            user.EnumWindows(collect, 0)
        return result

    def name(handle):
        value = ctypes.create_unicode_buffer(256)
        user.GetClassNameW(handle, value, len(value))
        return value.value

    def label(handle):
        value = ctypes.create_unicode_buffer(1024)
        user.SendMessageW(handle, 0x000D, len(value), ctypes.addressof(value))
        return value.value.replace('&', '').strip()

    def wait(find, description):
        deadline = time.monotonic() + 18
        while time.monotonic() < deadline:
            result = find()
            if result:
                return result
            time.sleep(.1)
        raise RuntimeError('Interactive setup did not show ' + description)

    def child(form, test):
        return next((w for w in windows(form) if test(w)), None)

    def button(form, title):
        item = wait(lambda: child(form, lambda x: 'button' in name(x).lower() and title in label(x)), title)
        user.PostMessageW(item, 0x00F5, 0, 0)  # BM_CLICK: post so a modal validation prompt cannot block the driver.

    def radio(form, index):
        box = wait(lambda: child(form, lambda x: 'checklistbox' in name(x).lower()), 'network choices')
        rect = wintypes.RECT()
        if user.SendMessageW(box, 0x0198, index, ctypes.addressof(rect)) == -1:  # LB_GETITEMRECT
            raise AssertionError('Missing network choice')
        point = (rect.left + 12) | (((rect.top + rect.bottom) // 2) << 16)
        user.SendMessageW(box, 0x0201, 1, point)
        user.SendMessageW(box, 0x0202, 0, point)

    def modal(form):
        return next((w for w in windows() if user.GetWindow(w, 4) == form and name(w) != 'TWizardForm'), None)

    def capture(form, filename):
        rect = wintypes.RECT()
        user.GetWindowRect(wintypes.HWND(form), ctypes.byref(rect))
        import os
        env = dict(os.environ, GATEWAY_UI_CAPTURE=str(Path(output) / filename))
        script = ('Add-Type -AssemblyName System.Drawing; '
                  f'$b = New-Object Drawing.Bitmap({rect.right-rect.left},{rect.bottom-rect.top}); '
                  '$g=[Drawing.Graphics]::FromImage($b); '
                  f'$g.CopyFromScreen({rect.left},{rect.top},0,0,$b.Size); '
                  '$b.Save($env:GATEWAY_UI_CAPTURE,[Drawing.Imaging.ImageFormat]::Png); $g.Dispose(); $b.Dispose()')
        subprocess.run(['powershell.exe', '-NoProfile', '-NonInteractive', '-Command', script],
                       env=env, check=True, timeout=20)

    previous = set(windows())
    process = subprocess.Popen([str(installer), '/LANG=english', '/NORESTART', '/SP-', f'/DIR={root}'])
    try:
        form = wait(lambda: next((w for w in windows() if w not in previous and name(w) == 'TWizardForm'), None), 'main window')
        wait(lambda: child(form, lambda x: label(x) == 'Connect to Gateway'), 'connection page')
        capture(form, 'setup-connection.png')
        radio(form, 2)
        button(form, 'Next')
        wait(lambda: child(form, lambda x: label(x) == str(root)), 'custom install folder')
        button(form, 'Next')
        port = wait(lambda: child(form, lambda x: 'edit' in name(x).lower() and label(x) == '8090'), 'advanced port')
        invalid = ctypes.create_unicode_buffer('1')
        user.SendMessageW(port, 0x000C, 0, ctypes.addressof(invalid))
        button(form, 'Next')
        warning = wait(lambda: modal(form), 'invalid-port message')
        button(warning, 'OK')
        wait(lambda: child(form, lambda x: label(x) == 'Connection settings'), 'editable settings')
        capture(form, 'setup-advanced.png')
        button(form, 'Back')
        wait(lambda: child(form, lambda x: label(x) == str(root)), 'custom install folder')
        button(form, 'Back')
        wait(lambda: child(form, lambda x: label(x) == 'Connect to Gateway'), 'connection choices')
        # Both automatic paths must skip folder and server configuration,
        # even after trying an invalid custom port and going back.
        radio(form, 1)
        button(form, 'Next')
        wait(lambda: child(form, lambda x: 'Select Additional Tasks' in label(x)), 'local options')
        button(form, 'Next')
        wait(lambda: child(form, lambda x: 'Only this PC.' in label(x)), 'local-only review')
        button(form, 'Back')
        wait(lambda: child(form, lambda x: 'Select Additional Tasks' in label(x)), 'local options')
        button(form, 'Back')
        wait(lambda: child(form, lambda x: label(x) == 'Connect to Gateway'), 'connection choices')
        radio(form, 0)
        button(form, 'Next')
        wait(lambda: child(form, lambda x: 'Select Additional Tasks' in label(x)), 'installation options')
        capture(form, 'setup-tasks.png')
        button(form, 'Next')
        wait(lambda: child(form, lambda x: label(x) == 'Ready to install Gateway'), 'setup review')
        wait(lambda: child(form, lambda x: 'Phone and PC.' in label(x)), 'phone and PC review')
        wait(lambda: child(form, lambda x: str(root) in label(x)), 'reviewed destination')
        capture(form, 'setup-ready.png')
        button(form, 'Cancel')
        confirm = wait(lambda: modal(form), 'exit confirmation')
        button(confirm, 'Yes')
        process.wait(timeout=15)
        if (Path(root) / 'current.json').exists():
            raise AssertionError('Cancelling setup wrote an installation')
    finally:
        if process.poll() is None:
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True, timeout=10)


def check_installed_launch(root, runtime, wait_state, *, stop_runtime):
    """Open the installed desktop as a user would, then reopen it with the other executable."""
    from desktop.window_lifecycle import close_windows
    user = ctypes.WinDLL('user32', use_last_error=True)
    user.FindWindowW.argtypes = (wintypes.LPCWSTR, wintypes.LPCWSTR)
    user.FindWindowW.restype = wintypes.HWND
    user.IsWindowVisible.argtypes = (wintypes.HWND,)
    def dashboard():
        handle = user.FindWindowW(None, 'Nexus AI · Gateway')
        return handle if handle and user.IsWindowVisible(handle) else None

    def await_window(condition, description):
        deadline = time.monotonic() + 40
        while time.monotonic() < deadline:
            found = condition()
            if found:
                return found
            time.sleep(.2)
        raise RuntimeError(description)

    signal = root / 'show-native.json'
    signal.unlink(missing_ok=True)
    (root / 'status.json').unlink(missing_ok=True)
    try:
        subprocess.run([str(runtime)], check=True, timeout=40)
        first_window = await_window(dashboard, 'Double-clicking Gateway.exe did not open the installed dashboard')
        wait_state(root, 'running')
        subprocess.run([str(runtime.parent / 'native' / 'Gateway.Desktop.exe')], check=True, timeout=40)
        await_window(signal.is_file, 'Second launch did not reach the existing dashboard')
        if dashboard() != first_window:
            raise AssertionError('Reopening Gateway replaced the active dashboard')
    finally:
        # WM_CLOSE may intentionally minimize the dashboard to the tray. Use the
        # same explicit close protocol as installation, including UI lock release.
        try:
            close_windows(root, timeout=40)
        finally:
            acknowledgement = stop_runtime(root)
        if not acknowledgement.get('id') or acknowledgement.get('accepted') is not True:
            raise AssertionError('Installed launch did not return an accepted stop receipt')
