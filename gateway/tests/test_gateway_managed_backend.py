"""Deterministic supervision tests: no actual native inference is started."""
import json
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.managed_backend import IdleRepairCooldown, ManagedLlamaBackend, local_address, observe_health
from v14.llama_launch import supervised_profile, supervision_status, launch

BACKEND = 'http://127.0.0.1:8080'


class ManagedBackendTest(unittest.TestCase):
    def setUp(self):
        self.now = 0
        self.allowed = Mock(return_value={'supervise_backend': True})
        self.available = Mock(return_value=True)
        self.health = Mock(return_value='not_ready')
        self.child = Mock()
        self.child.poll.return_value = None
        self.spawn = Mock(return_value=self.child)
        self.owner = ManagedLlamaBackend(Path('.'), self.spawn, clock=lambda: self.now,
                                        profile=self.allowed, available=self.available, health=self.health)

    def test_health_probe_accepts_complete_headers_without_reading_body(self):
        for status, expected in ((200, 'health_ready'), (503, 'not_ready'), (401, 'reachable')):
            with self.subTest(status=status), patch('desktop.managed_backend.socket.socket') as factory:
                connection = factory.return_value.__enter__.return_value
                connection.recv.side_effect = [
                    f'HTTP/1.1 {status} Test\r\n'.encode(),
                    b'Content-Length: 999999\r\n\r\n',
                ]
                self.assertEqual(expected, observe_health(BACKEND, clock=lambda: 0))
                self.assertEqual(2, connection.recv.call_count)
                self.assertIn(b'/health?autoload=false', connection.sendall.call_args.args[0])
                connection.connect.assert_called_once_with(('127.0.0.1', 8080))

    def test_slow_trickle_cannot_extend_total_health_deadline(self):
        with patch('desktop.managed_backend.socket.socket') as factory:
            connection = factory.return_value.__enter__.return_value

            def trickle(_size):
                self.now += .3
                return b'x'

            connection.recv.side_effect = trickle
            self.assertEqual('unreachable', observe_health(BACKEND, clock=lambda: self.now))
            self.assertEqual(3, connection.recv.call_count)
            deadlines = [call.args[0] for call in connection.settimeout.call_args_list]
            self.assertTrue(all(0 < seconds <= .75 for seconds in deadlines))
            self.assertLess(deadlines[-1], deadlines[0])

    def test_health_probe_rejects_invalid_or_oversized_headers(self):
        for response in (b'NOT HTTP 200 OK\r\n\r\n', b'x' * 2048):
            with self.subTest(response=response[:24]), patch('desktop.managed_backend.socket.socket') as factory:
                connection = factory.return_value.__enter__.return_value
                connection.recv.return_value = response
                self.assertEqual('unreachable', observe_health(BACKEND, clock=lambda: 0))
                self.assertLessEqual(connection.recv.call_count, 4)

    def test_opt_in_required_and_external_listener_never_replaced(self):
        self.allowed.return_value = None
        self.assertEqual('external_or_disabled', self.owner.tick(BACKEND)['state'])
        self.allowed.return_value = {'supervise_backend': True}
        self.available.return_value = False
        self.health.return_value = 'health_ready'
        self.assertEqual('existing_listener', self.owner.tick(BACKEND)['state'])
        self.spawn.assert_not_called()

    def test_live_child_not_restarted_even_when_unreachable_or_configuration_changes(self):
        self.assertEqual('starting', self.owner.tick(BACKEND)['state'])
        self.health.return_value = 'unreachable'
        self.now = 3600
        self.assertEqual('managed_running', self.owner.tick(BACKEND)['state'])
        self.assertEqual('retained_configuration_changed',
                         self.owner.tick('http://127.0.0.1:8081')['state'])
        self.spawn.assert_called_once_with(BACKEND)
        self.child.terminate.assert_not_called()

    def test_continuous_missing_listener_can_request_only_drained_idle_repair(self):
        self.owner.tick(BACKEND)
        self.health.return_value = 'health_ready'
        self.owner.tick(BACKEND)
        self.health.return_value = 'unreachable'
        stop = Mock(return_value=False)
        for self.now in range(3, 123, 3):
            self.assertEqual('managed_running', self.owner.tick(BACKEND)['state'])
        self.now = 123
        self.assertEqual('listener_missing', self.owner.tick(BACKEND)['state'])
        self.assertFalse(self.owner.try_idle_repair(BACKEND, stop))
        stop.assert_called_once()
        self.assertFalse(self.owner.try_idle_repair(BACKEND, stop))
        for self.now in range(126, 154, 3):
            self.owner.tick(BACKEND)
        stop.return_value = True
        self.assertTrue(self.owner.try_idle_repair(BACKEND, stop))
        self.assertEqual(2, stop.call_count)
        self.child.terminate.assert_not_called()

    def test_listener_recovery_during_drain_cancels_restart_and_resumes_admission(self):
        from desktop.manager import Supervisor
        self.owner.tick(BACKEND)
        self.health.return_value = 'health_ready'
        self.owner.tick(BACKEND)
        self.health.return_value = 'unreachable'
        for self.now in range(3, 124, 3):
            self.owner.tick(BACKEND)
        manager = Mock()
        manager.child.poll.return_value = None

        def control(action):
            if action == 'prepare':
                self.health.return_value = 'health_ready'
            return {'accepted': True}

        manager.control.side_effect = control
        budget = Mock()
        budget.reserve.return_value = True
        self.owner.repair_budget = budget
        self.assertFalse(self.owner.try_idle_repair(
            BACKEND, lambda **kwargs: Supervisor.stop(manager, **kwargs)))
        self.assertEqual(['prepare', 'resume'],
                         [call.args[0] for call in manager.control.call_args_list])
        manager.child.wait.assert_not_called()
        budget.release_refused.assert_called_once()
        self.assertIsNone(self.owner.missing_since)

    def test_occupied_listener_and_sleep_gap_never_authorize_restart(self):
        self.owner.tick(BACKEND)
        self.health.return_value = 'health_ready'
        self.owner.tick(BACKEND)
        self.health.return_value = 'unreachable'
        self.now = 1
        self.owner.tick(BACKEND)
        self.now = 3600
        self.assertEqual('managed_running', self.owner.tick(BACKEND)['state'])
        self.available.return_value = False
        for self.now in range(3603, 3721, 3):
            result = self.owner.tick(BACKEND)
        self.assertEqual('managed_unresponsive', result['state'])
        stop = Mock(return_value=True)
        self.assertFalse(self.owner.try_idle_repair(BACKEND, stop))
        stop.assert_not_called()
        self.health.return_value = 'not_ready'
        self.now += 3
        self.assertEqual('managed_running', self.owner.tick(BACKEND)['state'])
        self.available.return_value = True
        self.assertFalse(self.owner.try_idle_repair(BACKEND, stop))
        stop.assert_not_called()

    def test_listener_must_be_continuously_absent_not_merely_unresponsive(self):
        self.owner.tick(BACKEND)
        self.health.return_value = 'health_ready'
        self.owner.tick(BACKEND)
        self.health.return_value = 'unreachable'
        self.available.return_value = False
        for self.now in range(3, 124, 3):
            self.owner.tick(BACKEND)
        self.available.return_value = True
        self.now = 126
        self.assertEqual('managed_unresponsive', self.owner.tick(BACKEND)['state'])
        stop = Mock(return_value=True)
        self.assertFalse(self.owner.try_idle_repair(BACKEND, stop))
        stop.assert_not_called()
        for self.now in range(129, 247, 3):
            result = self.owner.tick(BACKEND)
        self.assertEqual('listener_missing', result['state'])
        self.assertTrue(self.owner.try_idle_repair(BACKEND, stop))

    def test_persisted_cooldown_survives_supervisor_recreation_and_clock_rollback(self):
        with TemporaryDirectory() as folder:
            self.now = 1000
            budget = lambda: IdleRepairCooldown(folder, clock=lambda: self.now)
            self.assertTrue(budget().reserve())
            self.now = 1599
            self.assertFalse(budget().reserve())
            self.now = 999
            self.assertFalse(budget().reserve())
            self.now = 1600
            self.assertTrue(budget().reserve())
            budget().release_refused()
            self.assertTrue(budget().reserve())
            budget().path.write_text('{invalid', encoding='utf-8')
            self.now = 3000
            self.assertFalse(budget().reserve())

    def test_definite_refusal_releases_budget_but_unknown_stop_keeps_it(self):
        self.owner.tick(BACKEND)
        self.health.return_value = 'health_ready'
        self.owner.tick(BACKEND)
        self.health.return_value = 'unreachable'
        for self.now in range(3, 124, 3):
            self.owner.tick(BACKEND)
        budget = Mock()
        budget.reserve.return_value = True
        self.owner.repair_budget = budget
        self.assertFalse(self.owner.try_idle_repair(BACKEND, Mock(return_value=False)))
        budget.release_refused.assert_called_once()
        for self.now in range(126, 154, 3):
            self.owner.tick(BACKEND)
        with self.assertRaises(OSError):
            self.owner.try_idle_repair(BACKEND, Mock(side_effect=OSError('lost confirmation')))
        budget.release_refused.assert_called_once()

    def test_crash_recovers_after_bounded_backoff_and_port_conflict(self):
        self.owner.tick(BACKEND)
        self.child.poll.return_value = 7
        self.now = 3
        self.assertEqual('recovering', self.owner.tick(BACKEND)['state'])
        self.now = 4
        self.owner.tick(BACKEND)
        self.spawn.assert_called_once()
        self.now = 5
        self.available.return_value = False
        self.assertEqual('existing_listener', self.owner.tick(BACKEND)['state'])
        self.available.return_value = True
        self.child.poll.return_value = None
        self.assertEqual('starting', self.owner.tick(BACKEND)['state'])
        self.assertEqual(2, self.spawn.call_count)

    def test_launch_failures_back_off_and_recover_after_stable_health(self):
        self.spawn.side_effect = OSError()
        for now, delay in ((0, 2), (2, 4), (6, 8), (14, 16), (30, 30)):
            self.now = now
            self.assertEqual('recovering', self.owner.tick(BACKEND)['state'])
            self.assertEqual(now + delay, self.owner.retry_at)
        self.spawn.side_effect = None
        self.now = 60
        self.owner.tick(BACKEND)
        self.health.return_value = 'health_ready'
        self.now = 61
        self.owner.tick(BACKEND)
        self.now = 91
        self.assertEqual(0, self.owner.tick(BACKEND)['recoveryAttempt'])

    def test_disable_after_crash_prevents_relaunch(self):
        self.owner.tick(BACKEND)
        self.child.poll.return_value = 1
        self.allowed.return_value = None
        self.now = 100
        self.assertEqual('external_or_disabled', self.owner.tick(BACKEND)['state'])
        self.spawn.assert_called_once()

    def test_remote_origin_rejected(self):
        for origin in ('https://example.com:8080', 'http://0.0.0.0:8080',
                       'http://localhost:8080/path', 'http://user@localhost:8080'):
            with self.subTest(origin=origin), self.assertRaises(ValueError):
                local_address(origin)

    def test_profile_opt_in_is_separate_from_resource_settings(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'data').mkdir()
            path = root / 'data/llama-server.json'
            binary = root / ('llama-server.exe' if os.name == 'nt' else 'llama-server')
            model = root / 'model.gguf'
            binary.touch()
            model.touch()
            profile = {'executable': str(binary), 'model': str(model), 'use_gateway_startup': True}
            path.write_text(json.dumps(profile), encoding='utf-8')
            self.assertEqual({'configured': True, 'enabled': False}, supervision_status(root, BACKEND))
            self.assertIsNone(supervised_profile(root, BACKEND))
            with patch('subprocess.run') as run:
                with self.assertRaises(ValueError):
                    launch(root, BACKEND, check_only=False, supervised=True)
                run.assert_not_called()
            path.write_text(json.dumps(dict(profile, supervise_backend=True)), encoding='utf-8')
            self.assertTrue(supervised_profile(root, BACKEND)['supervise_backend'])
            self.assertEqual({'configured': True, 'enabled': True}, supervision_status(root, BACKEND))
            self.assertEqual({'configured': False, 'enabled': False}, supervision_status(root, 'https://remote.example:8080'))
            with self.assertRaises(ValueError):
                supervised_profile(root, 'https://remote.example:8080')


if __name__ == '__main__':
    unittest.main()
