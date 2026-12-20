"""Automatic desktop defaults and explicit, local crawler setup consent."""
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import (DEFAULTS, atomic_json, environment, gateway_automation,
                                   save_gateway_automation)
from desktop.native_bridge import dispatch


class AutomaticGatewayTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        atomic_json(self.root / 'settings.json', DEFAULTS)

    def test_fresh_managed_launch_defaults_on_and_ignores_stale_permissions(self):
        with patch.dict(os.environ, {'GATEWAY_AUTOMATIC': '0', 'GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE': '0',
                                     'GATEWAY_EXCLUSIVE_READ_TOOLS': '["external_paid"]'}):
            launch = environment(self.root, DEFAULTS)
        self.assertEqual('1', launch['GATEWAY_AUTOMATIC'])
        self.assertEqual('1', launch['GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE'])
        self.assertEqual('[]', launch['GATEWAY_EXCLUSIVE_READ_TOOLS'])
        self.assertEqual('loopback', launch['GATEWAY_AUTH_MODE'])

    def test_permissions_and_explicit_opt_out_survive_both_launches(self):
        original = gateway_automation(self.root)
        chosen = dict(original, exclusive_read_tools=['local_read'], web_intelligence=False)
        result = dispatch(self.root, 'gateway-automation-save', dict(original=original, changes=chosen), None)
        self.assertEqual(chosen, result)
        supervisor = environment(self.root, DEFAULTS)
        with patch.dict(os.environ, supervisor):
            engine = environment(self.root, DEFAULTS)
        self.assertEqual(['local_read'], json.loads(engine['GATEWAY_EXCLUSIVE_READ_TOOLS']))
        self.assertEqual('0', engine['GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE'])
        with self.assertRaises(ValueError):
            save_gateway_automation(self.root, original, original)
        disabled = dict(chosen, automatic=False, web_intelligence=True)
        save_gateway_automation(self.root, chosen, disabled)
        launch = environment(self.root, DEFAULTS)
        self.assertEqual(disabled, gateway_automation(self.root))
        self.assertEqual('0', launch['GATEWAY_AUTOMATIC'])
        self.assertEqual('0', launch['GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE'])
        self.assertEqual('[]', launch['GATEWAY_EXCLUSIVE_READ_TOOLS'])

    def test_malformed_preferences_cannot_grant_access(self):
        original = gateway_automation(self.root)
        for changes in (dict(original, automatic=1), dict(original, unexpected=True),
                        dict(original, exclusive_read_tools=['*']), dict(original, exclusive_read_tools=['a_b', 'a_b'])):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                save_gateway_automation(self.root, original, changes)
        atomic_json(self.root / 'data' / 'gateway-automation.json', dict(original, revision=9))
        self.assertFalse(gateway_automation(self.root)['automatic'])
        self.assertEqual('0', environment(self.root, DEFAULTS)['GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE'])

    def test_status_never_downloads_and_preparation_needs_local_confirmation(self):
        with patch('v14.crawler_worker.prepare', return_value={'ok': True}) as prepare, \
                patch('v14.crawler_worker.readiness', return_value={'ready': False}), \
                patch('v14.crawler_worker.probe', return_value={'ready': True}) as probe:
            status = dispatch(self.root, 'gateway-automation-read', {}, None)
            self.assertTrue(status['settings']['automatic'])
            self.assertFalse(status['workers']['ready'])
            probe.assert_not_called()
            self.assertTrue(dispatch(self.root, 'gateway-crawler-probe', {}, None)['ready'])
            probe.assert_called_once_with(root=self.root)
            for values in ({}, dict(profile='core', confirmed=1), dict(profile='unknown', confirmed=True),
                           dict(profile='core', confirmed=True, image='custom')):
                with self.subTest(values=values), self.assertRaises(ValueError):
                    dispatch(self.root, 'gateway-crawler-prepare', values, None)
            prepare.assert_not_called()
            for profile in ('core', 'browser', 'documents'):
                dispatch(self.root, 'gateway-crawler-prepare', dict(profile=profile, confirmed=True), None)
                prepare.assert_called_with(root=self.root, confirmed=True, profile=profile)


if __name__ == '__main__':
    unittest.main()
