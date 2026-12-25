"""Real supervisor transitions with controlled process/management observations.

These tests qualify pointer, admission and watchdog behavior. They do not claim
a physical Windows reboot, SCM service installation or native process launch.
"""
import errno
from pathlib import Path
import sys
from unittest import TestCase
from unittest.mock import Mock, patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_desktop as fixture
from desktop.configuration import atomic_json
from desktop.manager import RESTART, Supervisor, read_pointer, startup_failure


class RuntimeRecoveryTests(TestCase):
    setUp = fixture.UpdateTransactionTests.setUp
    tearDown = fixture.UpdateTransactionTests.tearDown

    def ready(self, *, draining=True, instance='original-runtime'):
        return dict(protocol=1, version='15.0.1', runtimeHealthy=True, instanceId=instance,
                    service=dict(draining=draining), checks=dict(backend='unreachable'))

    def trial(self):
        manager = self.manager
        manager.status = dict(state='starting')
        manager.child = Mock()
        manager.child.poll.return_value = None
        manager.spawn.return_value = self.ready()
        manager.publish = Mock(wraps=lambda **values: Supervisor.publish(manager, **values))
        manager.activate('15.0.1')
        manager.publish.reset_mock()
        return manager

    def observe(self):
        self.manager._resume_retry_at = 0
        return self.manager.resume_verified_runtime()

    def test_lost_resume_response_retains_original_runtime_without_rollback_or_replay(self):
        manager = self.trial()
        manager.control.side_effect = [requests.Timeout('private transport text'), self.ready(draining=False)]
        self.assertEqual(0, manager.boot())
        self.assertEqual('15.0.1', read_pointer(self.root)['version'])
        self.assertNotIn('pending', read_pointer(self.root))
        self.assertEqual('RUNTIME_ADMISSION_UNCONFIRMED', manager.status['recoveryCause'])
        self.assertEqual(1, manager.status['recoveryAttempt'])
        manager.discard_failed_start.assert_not_called()
        manager.child.terminate.assert_not_called()
        self.assertTrue(self.observe())
        self.assertEqual([('resume',), ()], [call.args for call in manager.control.call_args_list])
        self.assertEqual('running', manager.status['state'])
        self.assertEqual('original-runtime', manager.status['runtimeVerification']['instanceId'])
        self.assertNotIn('private transport text', str(manager.status))
        manager.spawn.assert_called_once_with('15.0.1')

    def test_lost_request_resumes_only_after_same_child_is_observed_quiesced(self):
        manager = self.trial()
        manager.control.side_effect = [requests.ConnectionError(), self.ready(),
                                      dict(accepted=True, service=dict(draining=False))]
        manager.boot()
        self.assertTrue(self.observe())
        self.assertEqual([('resume',), (), ('resume',)], [call.args for call in manager.control.call_args_list])
        manager.discard_failed_start.assert_not_called()
        self.assertIsNone(manager._pending_resume)

    def test_unavailable_replaced_or_malformed_observation_never_lends_admission(self):
        manager = self.trial()
        manager.control.side_effect = requests.Timeout()
        manager.boot()
        observations = [requests.Timeout(), self.ready(instance='replacement'),
                        dict(self.ready(), version='15.0.0'), dict(self.ready(), runtimeHealthy=False),
                        dict(self.ready(), service=dict(draining='false')), [], None]
        for observation in observations:
            with self.subTest(observation=observation):
                manager.control.reset_mock()
                manager.control.side_effect = [observation]
                self.assertFalse(self.observe())
                manager.control.assert_called_once_with()
                self.assertEqual('15.0.1', read_pointer(self.root)['version'])
                self.assertIsNotNone(manager._pending_resume)
        manager.discard_failed_start.assert_not_called()
        manager.child.terminate.assert_not_called()
        manager.spawn.assert_called_once_with('15.0.1')

    def test_malformed_resume_response_is_unknown_until_original_status_is_read(self):
        manager = self.trial()
        manager.control.side_effect = [[], self.ready(draining=False)]
        manager.boot()
        self.assertIsNotNone(manager._pending_resume)
        self.assertTrue(self.observe())
        self.assertEqual([('resume',), ()], [call.args for call in manager.control.call_args_list])

    def test_pointer_failure_rolls_back_only_before_any_admission_is_dispatched(self):
        manager = self.trial()
        write = atomic_json
        def failed_commit(path, value, **kwargs):
            if path == self.root / 'current.json' and value.get('version') == '15.0.1' and 'pending' not in value:
                raise OSError(errno.ENOSPC, 'disk full')
            return write(path, value, **kwargs)
        with patch('desktop.manager.atomic_json', side_effect=failed_commit):
            self.assertEqual(RESTART, manager.boot())
        self.assertEqual(dict(version='15.0.0', failedVersion='15.0.1'), read_pointer(self.root))
        manager.control.assert_not_called()
        manager.discard_failed_start.assert_called_once_with()

    def test_status_publication_failure_does_not_kill_a_resumed_process(self):
        manager = self.trial()
        publish = manager.publish
        manager.publish = Mock(side_effect=PermissionError('status file locked'))
        self.assertEqual(0, manager.boot())
        self.assertIsNotNone(manager._pending_resume)
        manager.discard_failed_start.assert_not_called()
        manager.child.terminate.assert_not_called()
        manager.control.return_value = self.ready(draining=False)
        manager.publish = publish
        self.assertTrue(self.observe())
        self.assertEqual([('resume',), ()], [call.args for call in manager.control.call_args_list])
        self.assertEqual('running', manager.status['state'])

    def test_uncertain_admission_blocks_automatic_update_and_settings_restart(self):
        manager = self.trial()
        manager.control.side_effect = requests.Timeout()
        manager.boot()
        manager.resume_verified_runtime = Mock(return_value=False)
        manager.owner_controls = Mock(restart_requested=True)
        manager.take_control_request = Mock(side_effect=[(None, None), ('stop', 'safe-stop')])
        manager.respond = Mock()
        updates = Mock()
        updates.tick.return_value = True
        with patch('desktop.manager.load', return_value=dict(update_mode='auto')), patch('desktop.manager.time.sleep'):
            self.assertEqual(0, manager.run_loop(updates))
        updates.tick.assert_not_called()
        manager.owner_controls.reconcile.assert_not_called()
        manager.child.terminate.assert_not_called()
        self.assertEqual('15.0.1', read_pointer(self.root)['version'])

    def test_initial_port_conflict_uses_existing_bounded_watchdog_and_original_version(self):
        manager = self.manager
        manager.status = dict(state='starting')
        manager.child = None
        manager.publish = Mock(wraps=lambda **values: Supervisor.publish(manager, **values))
        manager.start_desktop_observer = Mock()
        manager.respond = Mock()
        clock, starts, configurations = [0.0], [], []
        manager.cfg = dict(update_mode='off', port=8090)
        repaired_config = dict(update_mode='off', port=8091)
        def spawn(number):
            starts.append((clock[0], number))
            configurations.append(manager.cfg.copy())
            if len(starts) == 1:
                raise OSError(errno.EADDRINUSE, 'private listener details')
            manager.child = Mock()
            manager.child.poll.return_value = None
            atomic_json(self.root / 'request.json', dict(action='stop', id='stop-after-recovery'))
            return dict(self.ready(), version=number)
        def sleep(seconds):
            clock[0] += seconds
        manager.spawn.side_effect = spawn
        with patch('desktop.control_settings.Controller', return_value=Mock(restart_requested=False)), \
                patch('desktop.manager.load', return_value=repaired_config), \
                patch('desktop.manager.time.monotonic', side_effect=lambda: clock[0]), \
                patch('desktop.manager.time.sleep', side_effect=sleep):
            self.assertEqual(0, manager.run())
        self.assertEqual([(0.0, '15.0.0'), (2.0, '15.0.0')], starts)
        self.assertEqual([8090, 8091], [config['port'] for config in configurations])
        self.assertTrue(any(call.kwargs.get('recoveryCause') == 'RUNTIME_PORT_IN_USE'
                            and call.kwargs.get('recoveryAction') == 'RETRY_RETAINED_RUNTIME'
                            for call in manager.publish.call_args_list))
        self.assertEqual('crash_recovery', manager.status['runtimeVerification']['startupReason'])
        self.assertEqual('15.0.0', manager.status['runtimeVerification']['version'])

    def test_manual_retry_observes_live_unconfirmed_runtime_without_restarting(self):
        manager = self.trial()
        manager.control.side_effect = requests.Timeout()
        manager.boot()
        manager.resume_verified_runtime = Mock(return_value=False)
        manager.owner_controls = Mock(restart_requested=False)
        manager.take_control_request = Mock(side_effect=[('retry-startup', 'retry'), ('stop', 'stop')])
        manager.respond = Mock()
        updates = Mock()
        with patch('desktop.manager.load', return_value=dict(update_mode='off')), patch('desktop.manager.time.sleep'):
            self.assertEqual(0, manager.run_loop(updates))
        manager.respond.assert_any_call({'id': 'retry', 'accepted': True, 'result': 'admission_check_scheduled'})
        self.assertEqual(0, manager._resume_retry_at)
        manager.spawn.assert_called_once_with('15.0.1')
        manager.child.terminate.assert_not_called()
        updates.tick.assert_not_called()

    def test_manual_retry_expedites_dead_engine_without_waiting_for_backoff(self):
        manager = self.manager
        manager.child = None
        manager.status = dict(state='recovering')
        manager.owner_controls = Mock(restart_requested=False)
        manager.respond = Mock()
        manager.take_control_request = Mock(side_effect=[('retry-startup', 'retry'), ('stop', 'stop')])
        updates = Mock()
        updates.tick.return_value = False
        clock = [0.0]
        starts = []
        def boot():
            starts.append(clock[0])
            manager.child = Mock()
            manager.child.poll.return_value = None
            return 0
        def sleep(seconds):
            clock[0] += seconds
        manager.boot = Mock(side_effect=boot)
        with patch('desktop.manager.load', return_value=dict(update_mode='off')), \
                patch('desktop.manager.time.monotonic', side_effect=lambda: clock[0]), \
                patch('desktop.manager.time.sleep', side_effect=sleep):
            self.assertEqual(0, manager.run_loop(updates))
        self.assertEqual([0.5], starts)
        manager.respond.assert_any_call({'id': 'retry', 'accepted': True, 'result': 'boot_scheduled'})

    def test_startup_accepts_only_healthy_quiesced_identified_runtime(self):
        manager = self.manager
        manager.cfg, manager.token, manager.job = dict(bind_host='127.0.0.1', port=8090), 'fixture', None
        for observation in (self.ready(draining=False), dict(self.ready(), instanceId=None),
                            dict(self.ready(), runtimeHealthy=False)):
            with self.subTest(observation=observation):
                child = Mock()
                child.poll.return_value = None
                manager.control.return_value = observation
                with patch('desktop.manager.releases.validate_release'), patch('desktop.manager.socket.socket'), \
                        patch('desktop.manager.environment', return_value={}), \
                        patch('desktop.manager.subprocess.Popen', return_value=child), \
                        patch('desktop.manager.threading.Thread'), \
                        patch('desktop.manager.time.monotonic', side_effect=[0, 0, 46]), \
                        patch('desktop.manager.time.sleep'):
                    with self.assertRaises(TimeoutError):
                        Supervisor.spawn(manager, '15.0.1')

    def test_public_repair_causes_never_include_raw_private_errors(self):
        for error, expected in ((PermissionError('secret path'), 'RUNTIME_FILES_UNAVAILABLE'),
                                (requests.Timeout('secret endpoint'), 'RUNTIME_STARTUP_TIMEOUT'),
                                (ValueError('private manifest'), 'RUNTIME_PACKAGE_INVALID'),
                                (RuntimeError('secret process text'), 'RUNTIME_START_FAILED')):
            self.assertEqual(expected, startup_failure(error))
