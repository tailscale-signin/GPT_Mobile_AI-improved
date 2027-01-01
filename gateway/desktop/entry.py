"""Frozen Windows entry point; engine imports happen only after validated settings."""
import argparse
import json
import os
from pathlib import Path
import runpy
import shutil
import uuid
import sys

# Source development and PyInstaller use the same import roots.
SOURCE = Path(getattr(sys, '_MEIPASS', Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(SOURCE))
from desktop.configuration import DEFAULTS, atomic_json, default_phone_listener, environment, installer_settings, load, validate
from desktop.manager import read_pointer, release_path, request, startup_registration, supervise
from desktop.releases import validate_release, version
from v14.state_lock import StateDirectoryLock


def retain_damaged(root, filename):
    folder = root / 'data' / 'setup-recovery'
    folder.mkdir(parents=True, exist_ok=True)
    shutil.copy2(root / filename, folder / (uuid.uuid4().hex + '-' + filename))


def installed_before_setup(root, candidate, *, save_recovery=False):
    pointer = root / 'current.json'
    if not pointer.exists():
        return None
    try:
        previous = read_pointer(root)['version']
    except (KeyError, TypeError, ValueError):
        # A damaged pointer cannot establish a rollback target. Protect any newer
        # installed release and keep the original bytes for local recovery.
        for folder in (root / 'releases').glob('*'):
            try:
                installed = version(folder.name)
            except ValueError:
                continue
            if (folder / 'release.json').is_file() and installed > version(candidate):
                raise ValueError('Repair this installation with its newer Gateway installer.')
        if save_recovery:
            retain_damaged(root, 'current.json')
        return None
    if version(candidate) < version(previous):
        raise ValueError('This PC already has a newer Gateway. Use its installed update option.')
    return previous


def main():
    if sys.argv[1:] == ['agent-http-worker']:
        # Trusted bounded provider transport. Frozen Gateway.exe cannot execute
        # a Python script with -I; no host settings, supervisor or UI is opened.
        sys.stdin.reconfigure(encoding='utf-8')
        sys.stdout.reconfigure(encoding='utf-8')
        from v14.agent_http_worker import main as agent_http_worker
        return agent_http_worker()
    parser = argparse.ArgumentParser(description='GPT Mobile Gateway desktop manager')
    parser.add_argument('command', choices=['service', 'supervise', 'settings', 'github-settings', 'engineering-setup', 'validate-ui', 'configure', 'validate-settings', 'serve-engine', 'validate-engine', 'stop', 'restart', 'check', 'install', 'firewall', 'remove-firewall', 'dashboard', 'benchmark-settings', 'native-bridge', 'schedules', 'workspace', 'phone-settings', 'llama-check', 'llama-server', 'llama-supervised', 'llama-supervision-enable', 'llama-supervision-disable'])
    parser.add_argument('--root', required=True, type=Path)
    parser.add_argument('--version')
    parser.add_argument('--expected-backend', help=argparse.SUPPRESS)
    parser.add_argument('--headless', action='store_true', help='Run the supervisor without desktop UI')
    parser.add_argument('--background', action='store_true', help='Start tray notifications without showing the dashboard')
    parser.add_argument('--repair-damaged', action='store_true')
    parser.add_argument('--setup-network', action='store_true')
    parser.add_argument('--quiet', action='store_true')
    parser.add_argument('--error-file', type=Path)
    parser.add_argument('--settings-file', type=Path)
    parser.add_argument('--smoke-ui', action='store_true')
    parser.add_argument('--legacy-ui', action='store_true', help='Open the validated host utility inside the existing runtime')
    parser.add_argument('--section', choices=['General', 'Advanced', 'Add-ons', 'GitHub', 'Repository Validation'])
    from desktop.native_launch import NATIVE_VIEWS
    parser.add_argument('--view', choices=NATIVE_VIEWS)
    parser.add_argument('--page', choices=['Chat', 'Saved', 'Jobs', 'Tools', 'Benchmarks'], help='Compatibility alias for a workspace view')
    argv = sys.argv[1:]
    if not argv and getattr(sys, 'frozen', False):
        root = Path(sys.executable).resolve().parent.parent.parent
        if not (root / 'current.json').is_file():
            raise ValueError('Open the Gateway setup installer to install or repair this copy.')
        from desktop.native_launch import launch_installed_dashboard
        return launch_installed_dashboard(root)
    args = parser.parse_args(argv)
    if args.headless and args.command != 'supervise':
        parser.error('--headless requires the supervise command')
    root = args.root.resolve()
    if args.background:
        if args.command != 'dashboard' or args.smoke_ui or args.legacy_ui:
            parser.error('--background requires the native dashboard')
        from desktop.native_launch import show
        # A missing native notification surface must not open the legacy UI.
        return show(root, background=True) or 0
    if args.command in {'llama-supervision-enable', 'llama-supervision-disable'}:
        from v14.llama_launch import set_supervision
        set_supervision(root, load(root)['backend'], args.command == 'llama-supervision-enable')
        return 0
    if args.command == 'llama-supervised':
        from v14.llama_launch import launch
        backend = load(root)['backend']
        if args.expected_backend != backend:
            raise ValueError('The configured backend changed before managed launch.')
        return launch(root, backend, check_only=False, supervised=True)
    if args.command in {'llama-check', 'llama-server'}:
        from v14.llama_launch import launch
        return launch(root, load(root)['backend'], check_only=args.command == 'llama-check')
    if args.command == 'service':
        from desktop.windows_service import dispatch
        return dispatch(root)
    # Retain earlier launcher commands without a second workspace or owner UI.
    phone_settings = args.command == 'phone-settings'
    if args.command == 'workspace':
        args.command, args.view = 'dashboard', args.view or args.page or 'Chat'
    elif phone_settings:
        args.command, args.view, args.legacy_ui = 'dashboard', 'Android controls', False
    if args.command == 'native-bridge':
        # Native prompts and receipts use redirected pipes, never command-line text.
        sys.stdin.reconfigure(encoding='utf-8')
        sys.stdout.reconfigure(encoding='utf-8')
        from desktop.native_bridge import serve
        return serve(root)
    if args.command in {'dashboard', 'settings', 'github-settings'} and not args.legacy_ui:
        from desktop.native_launch import show
        view = args.view or {'dashboard': 'Overview', 'settings': 'Connection', 'github-settings': 'GitHub'}[args.command]
        result = show(root, view=view, smoke=args.smoke_ui)
        if result is not None:
            return result
        if phone_settings:
            raise ValueError('Open Android controls in the installed Windows Gateway app to pair an owner device.')
    if args.command == 'schedules':
        import tkinter as tk
        from desktop import theme
        from desktop.schedule_panel import show_schedules
        from desktop.window_lifecycle import watch
        lock = StateDirectoryLock(root / 'schedules-ui' / 'owner')
        lock.acquire()
        try:
            owner = tk.Tk()
            theme.apply(owner)
            owner.withdraw()
            show_schedules(owner, root)
            windows = [window for window in owner.winfo_children() if isinstance(window, tk.Toplevel)]
            for window in windows:
                window.bind('<Destroy>', lambda event, dialog=window: owner.quit() if event.widget is dialog else None, add='+')
            watch(owner, root, owner.quit)
            owner.mainloop()
            owner.destroy()
        finally:
            lock.release()
        return 0
    if args.command in {'firewall', 'remove-firewall'}:
        from desktop.firewall import apply
        if args.command == 'firewall' or (root / 'firewall.json').exists():
            if not args.setup_network or load(root)['access'] == 'network':
                apply(root, remove=args.command == 'remove-firewall', include_control=args.setup_network)
        if args.command == 'remove-firewall' and (root / 'phone-firewall.json').exists():
            apply(root, remove=True, phone=True)
        return 0
    if args.command in {'serve-engine', 'validate-engine'}:
        if args.command == 'validate-engine':
            # Run inside the candidate executable so missing frozen native grammars fail update preflight.
            from v14.code_graph.extract import extract
            samples = {'kt': 'fun probe(): Int { return 1 }', 'java': 'class Probe { int probe() { return 1; } }',
                       'js': 'function probe() { return 1; }', 'ts': 'function probe(): number { return 1; }',
                       'tsx': 'function probe(): number { return 1; }'}
            for extension, source in samples.items():
                fragment = extract('probe.' + extension, source)
                if fragment['status'] != 'indexed' or not any(n['name'] == 'probe' and n['kind'] == 'function' for n in fragment['nodes']):
                    raise RuntimeError('Packaged graph parser failed validation: ' + extension)
        token = os.environ.get('GATEWAY_MANAGEMENT_TOKEN', '')
        quiesced = os.environ.get('GATEWAY_START_QUIESCED', '')
        env = environment(root, load(root), token)
        env['GATEWAY_START_QUIESCED'] = quiesced
        os.environ.clear()
        os.environ.update(env)
        sys.argv = ['gateway.py', 'serve' if args.command == 'serve-engine' else 'validate-config']
        runpy.run_path(str(SOURCE / 'gateway.py'), run_name='__main__')
        return 0
    if args.command == 'validate-settings':
        if args.version:
            installed_before_setup(root, args.version)
        try:
            installer_settings(root, args.settings_file)
        except (ValueError, TypeError) as error:
            if not (root / 'settings.json').is_file():
                raise
            if args.error_file:
                args.error_file.write_text(str(error), encoding='utf-8-sig')
            return 12
        return 0
    if args.command == 'configure':
        # Installer only writes config/pointer after the existing supervisor has stopped.
        lock = StateDirectoryLock(root / 'manager.sqlite3')
        lock.acquire()
        try:
            validate_release(release_path(root, args.version), args.version)
            previous = installed_before_setup(root, args.version, save_recovery=True)
            try:
                cfg = installer_settings(root, args.settings_file)
            except (ValueError, TypeError):
                if not args.repair_damaged or not (root / 'settings.json').is_file():
                    raise
                retain_damaged(root, 'settings.json')
                cfg = validate({'bind_host': '127.0.0.1'})
            if not (root / 'settings.json').exists():
                from desktop.configuration import save_copilot_enabled
                if not (root / 'data' / 'copilot-settings.json').exists():
                    save_copilot_enabled(root, True)
                listener = default_phone_listener(cfg)
                if listener and not (root / 'data' / 'control-listener.json').exists():
                    atomic_json(root / 'data' / 'control-listener.json', listener)
            atomic_json(root / 'settings.json', cfg)
            atomic_json(root / 'current.json', {'version': args.version, 'previous': previous, 'pending': bool(previous and previous != args.version)})
            startup_registration(root, cfg['start_at_login'])
        finally:
            lock.release()
        return 0
    if args.command == 'benchmark-settings':
        import tkinter as tk
        from desktop.benchmark_panel import open_benchmark_settings
        owner = tk.Tk()
        owner.withdraw()
        dialog = open_benchmark_settings(owner, root)
        if dialog is None:
            owner.destroy()
            return 1
        dialog.bind('<Destroy>', lambda event: owner.quit() if event.widget is dialog else None, add='+')
        try:
            owner.mainloop()
        finally:
            owner.destroy()
        return 0
    if args.command == 'dashboard':
        from desktop.dashboard import show
        show(root, smoke=args.smoke_ui, view=args.view or 'Overview')
        return 0
    if args.command == 'engineering-setup':
        from desktop.engineering_setup_panel import show
        show(root)
        return 0
    if args.command in {'settings', 'github-settings'}:
        from desktop.ui import show
        show(root, section=args.section or ('GitHub' if args.command == 'github-settings' else 'General'))
        return 0
    if args.command == 'validate-ui':
        from desktop.ui import build_window
        from tkinter import ttk
        window = build_window(root)
        try:
            window.update()
            notebook = next(child for child in window.winfo_children() if isinstance(child, ttk.Notebook))
            assert [notebook.tab(tab, 'text') for tab in notebook.tabs()] == ['General', 'Advanced', 'Add-ons', 'GitHub']
            window.geometry('660x500')
            for tab in notebook.tabs():
                notebook.select(tab)
                window.update()
            assert window.winfo_width() >= 660
            window.lift()
            github_tabs = window.github_tabs
            labels = [github_tabs.tab(tab, 'text') for tab in github_tabs.tabs()]
            assert labels == ['Connection', 'Repository Validation', 'Job admission'], f'Unexpected GitHub settings tabs: {labels}'
            for tab in github_tabs.tabs():
                github_tabs.select(tab)
                window.update()
                assert github_tabs.nametowidget(tab).winfo_viewable(), github_tabs.tab(tab, 'text')
            github_tabs.select(github_tabs.tabs()[labels.index('Repository Validation')])
            window.update()
            panel = window.repository_validation_panel
            assert not panel.advanced_visible.get()
            # Child mapping can survive a hidden ancestor; check actual viewability.
            assert not panel.advanced.winfo_viewable()
            assert not panel.commands.winfo_viewable() and not panel.contract.winfo_viewable()

            def visible(control):
                assert control.winfo_viewable(), str(control)
                assert control.winfo_width() > 40 and control.winfo_height() > 12, str(control)
                assert window.winfo_rootx() <= control.winfo_rootx()
                assert window.winfo_rooty() <= control.winfo_rooty()
                assert control.winfo_rootx() + control.winfo_width() <= window.winfo_rootx() + window.winfo_width()
                assert control.winfo_rooty() + control.winfo_height() <= window.winfo_rooty() + window.winfo_height()
                assert window.winfo_containing(control.winfo_rootx() + control.winfo_width() // 2,
                                                control.winfo_rooty() + control.winfo_height() // 2) is control

            def capture(name):
                if os.name != 'nt':
                    return
                import subprocess
                x, y = window.winfo_rootx(), window.winfo_rooty()
                width, height = window.winfo_width(), window.winfo_height()
                script = ('Add-Type -AssemblyName System.Drawing; '
                          f'$b=New-Object System.Drawing.Bitmap({width},{height}); '
                          '$g=[System.Drawing.Graphics]::FromImage($b); '
                          f'$g.CopyFromScreen({x},{y},0,0,$b.Size); '
                          '$b.Save($env:GATEWAY_UI_CAPTURE,[System.Drawing.Imaging.ImageFormat]::Png); '
                          '$g.Dispose(); $b.Dispose()')
                subprocess.run(['powershell.exe', '-NoProfile', '-NonInteractive', '-Command', script],
                               env=dict(os.environ, GATEWAY_UI_CAPTURE=str(root / name)),
                               check=True, timeout=30, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))

            for control in (panel.enable_button, panel.repository_picker, panel.profile_box, panel.advanced_toggle,
                            panel.prepare_button, panel.check_button, panel.save_button, panel.reload_button):
                visible(control)
            capture('settings-repository-validation-basic-compact.png')
            panel.advanced_toggle.invoke()
            window.update()
            assert panel.advanced.winfo_viewable() and panel.commands.winfo_viewable()
            panel.reveal(panel.contract)
            window.update()
            assert panel.contract.winfo_viewable()
            assert window.winfo_containing(panel.contract.winfo_rootx() + panel.contract.winfo_width() // 2,
                                            panel.contract.winfo_rooty() + panel.contract.winfo_height() // 2) is panel.contract
            capture('settings-repository-validation-advanced-compact.png')
            panel.advanced_toggle.invoke()
            window.update()
            assert not panel.advanced.winfo_viewable()
            assert not panel.commands.winfo_viewable() and not panel.contract.winfo_viewable()
        finally:
            window.destroy()
        return 0
    if args.command == 'supervise':
        return supervise(root, headless=args.headless)
    request(root, args.command)
    if args.command == 'stop':
        from desktop.window_lifecycle import close_windows
        close_windows(root)
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Exception as error:
        print(str(error), file=sys.stderr)
        # No silent errors from desktop shortcuts/installer's hidden child process.
        if '--error-file' in sys.argv:
            Path(sys.argv[sys.argv.index('--error-file') + 1]).write_text(str(error), encoding='utf-8-sig')
        if os.name == 'nt' and '--quiet' not in sys.argv:
            import ctypes
            ctypes.windll.user32.MessageBoxW(None, str(error), 'Gateway could not complete the operation', 0x10)
        sys.exit(1)
