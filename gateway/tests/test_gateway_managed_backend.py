"""Deterministic supervision tests: no actual native inference is started."""
import json
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.managed_backend import ManagedLlamaBackend, local_address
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
