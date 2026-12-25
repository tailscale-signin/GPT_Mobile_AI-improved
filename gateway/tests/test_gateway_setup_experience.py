"""Behavior tests for the reviewed setup recommendation and hardware observations."""
import sys
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop import gateway_setup


class NetworkPlanTests(unittest.TestCase):
    def test_private_and_overlay_addresses_are_eligible(self):
        for host in ('192.168.1.10', '10.2.3.4', '172.20.1.2', '100.70.1.2', 'fd7a:115c:a1e0::1'):
            with self.subTest(host=host):
                plan = gateway_setup.network_plan({'bind_host': '127.0.0.1'}, host)
                self.assertTrue(plan['available'])
                self.assertFalse(plan['network_ready'])
                self.assertEqual(plan['recommended_host'], host)

    def test_public_loopback_and_invalid_addresses_are_never_recommended(self):
        for host in ('8.8.8.8', '127.0.0.1', '0.0.0.0', '169.254.2.1', '::1', 'bad', None):
            with self.subTest(host=host):
                plan = gateway_setup.network_plan({'bind_host': '127.0.0.1'}, host)
                self.assertFalse(plan['available'])
                self.assertEqual(plan['recommended_host'], '')

    def test_existing_private_configuration_is_preserved(self):
        original = {'bind_host': '192.168.1.10', 'port': 8090}
        plan = gateway_setup.network_plan(original, '10.1.2.3')
        self.assertTrue(plan['network_ready'])
        self.assertEqual(plan['original'], original)
        self.assertEqual(original['bind_host'], '192.168.1.10')

    def test_wildcard_and_missing_configuration_do_not_claim_private_readiness(self):
        self.assertFalse(gateway_setup.network_plan({'bind_host': '0.0.0.0'}, '10.1.2.3')['network_ready'])
        self.assertFalse(gateway_setup.network_plan({}, '10.1.2.3')['network_ready'])

    def test_reviewed_change_requires_unchanged_configuration_and_network(self):
        current = {'bind_host': '127.0.0.1', 'port': 8090}
        self.assertEqual(gateway_setup.reviewed_network_change(current, '10.1.2.3', current, '10.1.2.3'),
                         {'bind_host': '10.1.2.3'})
        for original, requested, detected in ((dict(current, port=8091), '10.1.2.3', '10.1.2.3'),
                                              (current, '10.1.2.3', '10.1.2.4'),
                                              (current, '8.8.8.8', '8.8.8.8')):
            with self.subTest(original=original, requested=requested, detected=detected):
                with self.assertRaises(ValueError):
                    gateway_setup.reviewed_network_change(original, requested, current, detected)


class HardwareTests(unittest.TestCase):
    def test_non_windows_never_runs_powershell(self):
        with patch.object(gateway_setup, 'os', SimpleNamespace(name='posix')), \
             patch.object(gateway_setup.platform, 'processor', return_value='Test CPU'), \
             patch.object(gateway_setup.subprocess, 'run') as run:
            self.assertEqual(gateway_setup.hardware()['cpu'], 'Test CPU')
            run.assert_not_called()

    def test_failed_windows_probe_is_unknown_and_bounded(self):
        with patch.object(gateway_setup, 'os', SimpleNamespace(name='nt', environ={'SystemRoot': '/windows'})), \
             patch.object(gateway_setup.platform, 'processor', return_value='CPU'), \
             patch.object(gateway_setup.subprocess, 'run', side_effect=gateway_setup.subprocess.TimeoutExpired('probe', 8)) as run:
            result = gateway_setup.hardware()
            self.assertEqual(result['gpus'], [])
            self.assertNotIn('ramBytes', result)
            self.assertEqual(run.call_args.kwargs['timeout'], 8)

    def test_reported_hardware_is_bounded(self):
        import json
        data = {'cpu': 'CPU', 'ramBytes': 32 * 2**30,
                'gpus': [{'Name': 'GPU', 'AdapterRAM': 1024} for _ in range(20)]}
        with patch.object(gateway_setup, 'os', SimpleNamespace(name='nt', environ={'SystemRoot': '/windows'})), \
             patch.object(gateway_setup.platform, 'processor', return_value='CPU'), \
             patch.object(gateway_setup.subprocess, 'run', return_value=SimpleNamespace(stdout=json.dumps(data).encode())):
            result = gateway_setup.hardware()
            self.assertEqual(result['ramBytes'], 32 * 2**30)
            self.assertEqual(len(result['gpus']), 16)
            self.assertEqual(result['gpus'][0]['reportedMemoryBytes'], 1024)


if __name__ == '__main__':
    unittest.main()
