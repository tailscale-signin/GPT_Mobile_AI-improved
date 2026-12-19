"""Host controls for the installed Windows smoke's bounded stop protocol.

The UI adapter does not qualify a native Windows installation or process tree.
"""
from contextlib import contextmanager
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop import manager, smoke_windows
from desktop.windows import setup_smoke


class InstalledWindowsSmokeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.runtime = self.root / 'releases' / '18.1.6' / 'Gateway.exe'
        self.clock = 0.0
        self.sleep_calls = []

    def _sleep(self, duration):
        self.sleep_calls.append(duration)
        self.clock += duration

    @contextmanager
    def windows_adapter(self, *, replace_dashboard=False):
        visible = False
        handle = 501
        events = {'launches': [], 'closed': []}
        user = Mock()
        user.FindWindowW.side_effect = lambda *args: handle if visible else 0
        user.IsWindowVisible.side_effect = lambda found: visible and found == handle

        def launch(command, *, check, timeout):
            nonlocal visible, handle
            self.assertTrue(check)
            self.assertEqual(40, timeout)
            events['launches'].append(command)
            if command == [str(self.runtime)]:
                visible = True
            elif command == [str(self.runtime.parent / 'native' / 'Gateway.Desktop.exe')]:
                (self.root / 'show-native.json').write_text('{}', encoding='utf-8')
                if replace_dashboard:
                    handle = 502
            else:
                self.fail(f'Unexpected process request: {command}')
            return subprocess.CompletedProcess(command, 0)

        def close(root, *, timeout):
            nonlocal visible
            self.assertEqual(self.root, root)
            self.assertEqual(40, timeout)
            if visible:
                events['closed'].append(handle)
            visible = False

        with patch.object(setup_smoke.ctypes, 'WinDLL', return_value=user, create=True), \
                patch('desktop.window_lifecycle.close_windows', side_effect=close), \
                patch.object(setup_smoke.subprocess, 'run', side_effect=launch), \
                patch.object(smoke_windows.time, 'monotonic', side_effect=lambda: self.clock), \
                patch.object(smoke_windows.time, 'sleep', side_effect=self._sleep):
            yield events

    def launch_installed(self):
        ready = Mock()
        setup_smoke.check_installed_launch(
            self.root, self.runtime, ready, stop_runtime=smoke_windows.request_stop_when_idle)
        ready.assert_called_once_with(self.root, 'running')

    def test_installed_relaunch_retries_confirmed_busy_and_retains_dashboard_identity(self):
        request = Mock(side_effect=[
            manager.ManagerRequestError({'error': smoke_windows.BUSY_STOP_ERROR}),
            {'id': 'accepted-original-control-receipt', 'accepted': True},
        ])
        with self.windows_adapter() as events, \
                patch.object(smoke_windows, 'request', request), \
                patch.object(manager, 'request', request):
            self.launch_installed()
        self.assertEqual(2, request.call_count)
        self.assertEqual([.25], self.sleep_calls)
        self.assertEqual([501], events['closed'])
        self.assertEqual(2, len(events['launches']))
        self.assertEqual([50.0, 49.75], [call.kwargs['timeout'] for call in request.call_args_list])
        self.assertTrue(all(call.args == (self.root, 'stop') for call in request.call_args_list))

    def test_installed_relaunch_keeps_persistent_busy_refusal_bounded(self):
        request = Mock(side_effect=manager.ManagerRequestError({'error': smoke_windows.BUSY_STOP_ERROR}))
        with self.windows_adapter() as events, patch.object(smoke_windows, 'request', request):
            with self.assertRaisesRegex(manager.ManagerRequestError, smoke_windows.BUSY_STOP_ERROR):
                self.launch_installed()
        self.assertEqual(8, request.call_count)
        self.assertEqual(2.0, self.clock)
        self.assertEqual([501], events['closed'])
        self.assertEqual(2, len(events['launches']))

    def test_installed_relaunch_does_not_retry_unknown_stop_outcomes(self):
        for error in (TimeoutError('acknowledgement lost'), OSError('response unavailable'),
                      manager.ManagerRequestError({'error': 'owner authorization changed'})):
            with self.subTest(error=type(error).__name__):
                request = Mock(side_effect=error)
                with self.windows_adapter(), patch.object(smoke_windows, 'request', request):
                    with self.assertRaises(type(error)) as raised:
                        self.launch_installed()
                self.assertIs(error, raised.exception)
                request.assert_called_once()
                self.assertEqual([], self.sleep_calls)

    def test_installed_relaunch_requires_an_accepted_control_receipt(self):
        for receipt in ({'accepted': True, 'supervisorAbsent': True},
                        {'id': 'declined-control', 'accepted': False},
                        {'id': '', 'accepted': True}):
            with self.subTest(receipt=receipt):
                with self.windows_adapter(), patch.object(smoke_windows, 'request', return_value=receipt):
                    with self.assertRaisesRegex(AssertionError, 'accepted stop receipt'):
                        self.launch_installed()

    def test_installed_relaunch_still_rejects_a_replacement_dashboard(self):
        request = Mock(return_value={'id': 'accepted-stop', 'accepted': True})
        with self.windows_adapter(replace_dashboard=True) as events, \
                patch.object(smoke_windows, 'request', request):
            with self.assertRaisesRegex(AssertionError, 'replaced the active dashboard'):
                self.launch_installed()
        request.assert_called_once()
        self.assertEqual([502], events['closed'])

    def test_installed_relaunch_stops_runtime_even_if_window_close_fails(self):
        request = Mock(return_value={'id': 'accepted-stop', 'accepted': True})
        with self.windows_adapter(), patch.object(smoke_windows, 'request', request), \
                patch('desktop.window_lifecycle.close_windows', side_effect=RuntimeError('UI lock retained')):
            with self.assertRaisesRegex(RuntimeError, 'UI lock retained'):
                self.launch_installed()
        request.assert_called_once()


if __name__ == '__main__':
    unittest.main()
