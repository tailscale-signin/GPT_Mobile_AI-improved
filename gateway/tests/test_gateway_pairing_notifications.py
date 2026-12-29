"""Tray startup is local-only. A phone request can never start a process."""
from pathlib import Path
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop import native_launch
from desktop.configuration import atomic_json, default_phone_listener, gateway_automation, save_gateway_automation
from desktop.phone_approval import offer
from v14.state_lock import StateDirectoryLock


class NotificationStartupTests(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name).resolve()
        self.windows = self.root / 'native' / 'Gateway.Desktop.exe'
        self.windows.parent.mkdir()
        self.windows.touch()
        self.tray = SimpleNamespace(ready=threading.Event(), available=True)
        self.tray.ready.set()
        self.controls = SimpleNamespace(endpoint='https://192.168.0.8:8091', description=lambda: {'enabled': True},
                                        connection_port=lambda: 8090)
        self.manager = SimpleNamespace(tray=self.tray, headless=False, root=self.root, service=None,
                                       owner_controls=self.controls, observer_stop=threading.Event(),
                                       cfg={'access': 'network'})
        runtime = SimpleNamespace(platform='win32', frozen=True, executable=sys.executable)
        for item in (patch.object(native_launch, 'sys', runtime),
                     patch.object(native_launch, 'native_executable', return_value=self.windows)):
            item.start()
            self.addCleanup(item.stop)

    def test_interactive_tray_starts_only_installed_hidden_notifications(self):
        from desktop import entry
        with patch('desktop.native_launch.subprocess.Popen') as start:
            native_launch.start_phone_notifications(self.manager)
        start.assert_called_once()
        args = start.call_args.args[0]
        self.assertEqual([sys.executable, 'dashboard', '--background', '--root', str(self.root)], args)
        with patch.object(sys, 'argv', args), patch('desktop.native_launch.subprocess.run') as run, \
                patch('desktop.native_launch.start_supervisor') as supervisor:
            run.return_value.returncode = 0
            self.assertEqual(0, entry.main())
            supervisor.assert_not_called()
            command = run.call_args.args[0]
            self.assertEqual(str(self.windows), command[0])
            self.assertEqual(['--background', '--background-since'], command[-3:-1])
            self.assertGreater(float(command[-1]), 0)

    def test_existing_dashboard_never_reopens_for_a_background_launch(self):
        lock = StateDirectoryLock(self.root / 'native-ui' / 'owner')
        lock.acquire()
        self.addCleanup(lock.release)
        with patch('desktop.native_launch.subprocess.Popen') as start:
            native_launch.start_phone_notifications(self.manager)
            start.assert_not_called()
            self.assertEqual(0, native_launch.show(self.root, background=True))
            self.assertFalse((self.root / 'show-native.json').exists())
            self.assertEqual(0, native_launch.show(self.root))
            self.assertTrue((self.root / 'show-native.json').exists())

    def test_async_tls_startup_does_not_miss_the_notification_window(self):
        with patch.object(self.controls, 'description',
                          side_effect=[{'enabled': False}, {'enabled': True}, {'enabled': True}]), \
                patch('desktop.native_launch.subprocess.Popen') as start:
            native_launch.start_phone_notifications(self.manager)
            start.assert_called_once()

    def test_slow_windows_sign_in_can_register_the_tray_after_the_thread_starts(self):
        self.tray.available = False
        elapsed = 0

        def register_icon(timeout):
            nonlocal elapsed
            elapsed += timeout
            # Explorer is ready on the second two-second WM_TIMER retry.
            self.tray.available = elapsed >= 4
            return False

        with patch.object(self.manager.observer_stop, 'wait', side_effect=register_icon), \
                patch('desktop.native_launch.subprocess.Popen') as start:
            native_launch.start_phone_notifications(self.manager)
            start.assert_called_once()

    def test_sign_in_respects_opt_out_during_startup(self):
        prefs = self.root / 'data' / 'desktop-appearance.json'

        def register_icon(timeout):
            if option == 'tray':
                atomic_json(prefs, {'tray': False})
            else:
                original = gateway_automation(self.root)
                save_gateway_automation(self.root, original, dict(original, automatic=False))
            self.tray.available = True
            return False

        for option in ('tray', 'automatic'):
            self.tray.available = False
            atomic_json(prefs, {'tray': True})
            with self.subTest(option=option), patch.object(self.manager.observer_stop, 'wait', side_effect=register_icon), \
                    patch('desktop.native_launch.subprocess.Popen') as start:
                native_launch.start_phone_notifications(self.manager)
                self.assertTrue(self.tray.available)
                start.assert_not_called()

    def test_stopping_during_sign_in_interrupts_the_tray_wait(self):
        self.tray.ready.clear()
        with patch.object(self.manager.observer_stop, 'wait', return_value=True) as wait, \
                patch('desktop.native_launch.subprocess.Popen') as start:
            native_launch.start_phone_notifications(self.manager)
            wait.assert_called_once()
            start.assert_not_called()

    def test_tray_exit_closes_notifications_only_after_an_accepted_stop(self):
        from desktop import entry, manager
        supervisor = manager.Supervisor.__new__(manager.Supervisor)
        supervisor.headless = False
        supervisor.root = self.root
        atomic_json(self.root / 'current.json', {'version': '18.0.0', 'previous': None, 'pending': False})
        with patch('desktop.tray.TrayIcon') as icon, patch('desktop.manager.threading.Thread'), \
                patch('desktop.manager.subprocess.Popen') as start:
            supervisor.start_desktop_observer()
            actions = icon.call_args.args[1]
            actions['stop']()
            args = start.call_args.args[0]
        self.assertEqual(['stop', '--root', str(self.root)], args[1:])
        with patch.object(sys, 'argv', args), patch('desktop.entry.request') as request, \
                patch('desktop.window_lifecycle.close_windows') as close:
            request.side_effect = RuntimeError('active work')
            with self.assertRaisesRegex(RuntimeError, 'active work'):
                entry.main()
            close.assert_not_called()
            request.side_effect = None
            self.assertEqual(0, entry.main())
            request.assert_called_with(self.root, 'stop')
            close.assert_called_once_with(self.root)

    def test_headless_service_opt_out_or_unavailable_listener_never_starts_ui(self):
        with patch('desktop.native_launch.subprocess.Popen') as start, \
                patch.object(self.manager.observer_stop, 'wait', return_value=False):
            for obj, attr, disabled in ((self.manager, 'headless', True), (self.manager, 'service', object()),
                                        (self.manager, 'cfg', {'access': 'loopback'}), (self.tray, 'available', False),
                                        (self.controls, 'endpoint', 'https://100.89.1.1:8091'),
                                        (self.controls, 'description', lambda: {'enabled': False})):
                with self.subTest(attr=attr), patch.object(obj, attr, disabled):
                    native_launch.start_phone_notifications(self.manager)
                    start.assert_not_called()
            prefs = self.root / 'data' / 'desktop-appearance.json'
            atomic_json(prefs, {'tray': False})
            native_launch.start_phone_notifications(self.manager)
            start.assert_not_called()
            atomic_json(prefs, {'tray': True})
            original = gateway_automation(self.root)
            save_gateway_automation(self.root, original, dict(original, automatic=False))
            native_launch.start_phone_notifications(self.manager)
            start.assert_not_called()

    def test_tailnet_account_addresses_never_advertise_lan_pairing(self):
        for host in ('100.89.1.1', 'fd7a:115c:a1e0::123'):
            with self.subTest(host=host), patch.dict('os.environ', {'GATEWAY_MANAGEMENT_TOKEN': 'test'}):
                self.assertIsNone(default_phone_listener(dict(bind_host=host, port=8090)))
                address = '[' + host + ']' if ':' in host else host
                atomic_json(self.root / 'data' / 'account-address-listener.json',
                            {'endpoint': 'https://' + address + ':8091', 'fingerprint': '0' * 64})
                self.assertIsNone(offer(self.root, '192.168.1.5', host, 8090, 'test'))
