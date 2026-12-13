import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.windows_service import ServiceControl, record_start
from desktop.manager import supervise
from v14.state_lock import StateDirectoryLock


class ServiceTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)

    def record(self, boot, instance, now, **changes):
        health = dict(protocol=1, version='18.1.6', instanceId=instance,
                      runtimeHealthy=True, service={'draining': False})
        status = dict(state='running', version='18.1.6', runtimeVerification=dict(health, verifiedAt=now-1))
        health.update(changes)
        return record_start(self.root, boot, status, health, now-2, now)

    def test_reboot_requires_new_boot_and_new_healthy_engine(self):
        self.assertFalse(self.record(10, 'first', 14)['rebootVerified'])
        self.assertFalse(self.record(10, 'second', 18)['rebootVerified'])
        self.assertFalse(self.record(20, 'second', 24)['rebootVerified'])
        result = self.record(30, 'third', 36)
        self.assertTrue(result['rebootVerified'])
        self.assertEqual(20, result['previousBoot'])

    def test_rejects_invalid_health_without_replacing_baseline(self):
        receipt = self.record(10, 'initial', 15)
        for change in ({'version': '0'}, {'instanceId': 'other'}, {'runtimeHealthy': False},
                       {'service': {'draining': True}}, {'protocol': 0}):
            with self.assertRaises(ValueError):
                self.record(20, 'new', 25, **change)
        with self.assertRaises(ValueError):
            self.record(1, 'backwards', 30)
        self.assertEqual(receipt, json.loads((self.root / 'service-startup.json').read_text()))

    def test_stop_waits_for_work_instead_of_forcing_termination(self):
        control = ServiceControl()
        control.stop.set()
        manager = Mock()
        manager.stop.side_effect = [False, True]
        self.assertFalse(control.poll(manager))
        manager.publish.assert_not_called()
        self.assertTrue(control.poll(manager))
        manager.publish.assert_called_once_with(state='stopped')

    def test_service_cannot_adopt_an_existing_desktop_supervisor(self):
        lock = StateDirectoryLock(self.root / 'manager.sqlite3')
        lock.acquire()
        self.addCleanup(lock.release)
        self.assertEqual(1, supervise(self.root, headless=True, service=ServiceControl()))
        self.assertEqual(0, supervise(self.root, headless=True))

    def test_service_routes_through_the_installed_headless_supervisor(self):
        control = ServiceControl()
        with patch('desktop.manager.Supervisor') as supervisor, patch('desktop.manager.windows_job.close'):
            supervisor.return_value.run.return_value = 0
            self.assertEqual(0, supervise(self.root, headless=True, service=control))
            supervisor.assert_called_once_with(self.root, headless=True)
            self.assertIs(control, supervisor.return_value.service)
            self.assertEqual('windows_service', supervisor.return_value.startup_reason)
