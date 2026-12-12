"""Portable process/namespace observation owners, not Docker qualification."""
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

from v14.workspace_process import Processes, task_processes
from v14.workspace_terminal import observe_quiescence


class PauseProcessObservationTests(unittest.TestCase):
    def test_actual_process_is_observed_without_stop_or_restart(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            processes = Processes(root, root, time.time() + 15)
            try:
                started = processes.dispatch({'action': 'terminal_start', 'process_id': 'work',
                                              'argv': [sys.executable, '-c', 'import time; time.sleep(.4)'], 'timeout_seconds': 5})
                with patch.object(processes, 'stop', wraps=processes.stop) as stop:
                    active = processes.dispatch({'action': 'terminal_observation'})
                    self.assertEqual(1, active['active_count'])
                    self.assertFalse(active['namespace_observed'])
                    deadline = time.monotonic() + 5
                    while processes.jobs['work']['exit_code'] is None and time.monotonic() < deadline:
                        time.sleep(.01)
                    final = processes.dispatch({'action': 'terminal_observation'})
                    self.assertEqual(0, final['active_count'])
                    self.assertEqual(started['pid'], processes.jobs['work']['proc'].pid)
                    self.assertEqual(1, len(processes.jobs))
                    stop.assert_not_called()
            finally:
                processes.close()

    def test_namespace_read_includes_detached_descendants_and_excludes_zombies(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for pid, state, group, uid in ((12, 'S', 12, 65534), (13, 'Z', 12, 65534), (14, 'S', 14, 0), (15, 'S', 12, 65534)):
                entry = root / str(pid)
                entry.mkdir()
                (entry / 'stat').write_text(f'{pid} (bounded child) ' + ' '.join([state, '1', str(group), '1'] + ['0'] * 15 + ['42']))
                (entry / 'status').write_text(f'Name:\tchild\nUid:\t{uid}\t{uid}\t{uid}\t{uid}\n')
            self.assertEqual(2, task_processes(65534, root=root))
            # The child in the idle server's group remains active. A reused PID
            # with a different start identity is not the registered idle server.
            self.assertEqual(1, task_processes(65534, idle_processes={12: '42'}, root=root))
            self.assertEqual(2, task_processes(65534, idle_processes={12: 'different-generation'}, root=root))
            (root / '12' / 'stat').write_text('unreadable process shape')
            self.assertIsNone(task_processes(65534, root=root))

    def session(self):
        return {'data': {'terminal_session': {'session_id': 'saved', 'container': 'a' * 64, 'identity': 'owned'}}}

    def test_terminal_owner_rejects_idle_parent_when_namespace_child_is_active(self):
        replies = ['a' * 64 + ' owned true', json.dumps({'schema': 'gateway.terminal-quiescence.v1',
                   'process_count': 1, 'active_count': 0, 'namespace_observed': True, 'namespace_active_count': 1})]
        with patch('v14.workspace_terminal.docker', side_effect=replies) as docker:
            result = observe_quiescence(self.session())
        self.assertFalse(result['quiescent'])
        self.assertEqual(1, result['active_count'])
        self.assertTrue(all(call.args[0][0] in {'container', 'exec'} for call in docker.call_args_list))
        self.assertIn('terminal_observation', docker.call_args_list[1].args[0][-1])

    def test_missing_stopped_and_fully_observed_namespaces_are_quiescent(self):
        cases = [[None], ['a' * 64 + ' owned false'], ['a' * 64 + ' owned true', json.dumps({
            'schema': 'gateway.terminal-quiescence.v1', 'process_count': 2, 'active_count': 0,
            'namespace_observed': True, 'namespace_active_count': 0})]]
        for replies in cases:
            with patch('v14.workspace_terminal.docker', side_effect=replies):
                self.assertTrue(observe_quiescence(self.session())['quiescent'])

    def test_foreign_or_unobserved_namespace_cannot_confirm_pause(self):
        cases = [['a' * 64 + ' foreign true'], ['a' * 64 + ' owned true', json.dumps({
            'schema': 'gateway.terminal-quiescence.v1', 'process_count': 0, 'active_count': 0})]]
        for replies in cases:
            with patch('v14.workspace_terminal.docker', side_effect=replies):
                self.assertFalse(observe_quiescence(self.session())['quiescent'])

    def test_idle_language_services_are_separate_from_busy_queries(self):
        from threading import RLock
        from types import SimpleNamespace
        from v14.workspace_lsp import SessionPool
        owner = object.__new__(SessionPool)
        owner.lock = RLock()
        owner.rows = {
            'idle': {'busy': False, 'proc': SimpleNamespace(pid=10, poll=lambda: None)},
            'busy': {'busy': True, 'proc': SimpleNamespace(pid=11, poll=lambda: None)},
            'exited': {'busy': False, 'proc': SimpleNamespace(pid=12, poll=lambda: 0)}
        }
        stat = '10 (server) ' + ' '.join(['S', '1', '10', '10'] + ['0'] * 15 + ['42'])
        with patch('v14.workspace_lsp.Path.read_text', return_value=stat):
            self.assertEqual({10: '42'}, owner.idle_processes())


if __name__ == '__main__':
    unittest.main()
