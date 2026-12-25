"""Only advertise a running listener on a verified Windows Private interface."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.gateway_discovery import announcement, SERVICE_TYPE


class GatewayDiscoveryTest(unittest.TestCase):
    cfg = dict(access='network', bind_host='192.168.0.20', port=8090, management_token='private')
    rows = ['0 192.168.0.20', '12 8.8.8.8', '8 192.168.0.20', '9 10.0.1.2']

    def test_scoped_interface_and_public_port_only(self):
        self.assertEqual('_gptmobile._tcp', SERVICE_TYPE)
        self.assertEqual((8, '192.168.0.20', 8090), announcement(self.cfg, self.rows, True, True))
        self.assertEqual((8, '192.168.0.20', 8090),
                         announcement(dict(self.cfg, bind_host='0.0.0.0'), self.rows, True, True))

    def test_not_running_opted_out_or_no_private_profile(self):
        for enabled, running in [(True, False), (False, True), (False, False)]:
            self.assertIsNone(announcement(self.cfg, self.rows, enabled, running))
        self.assertIsNone(announcement(self.cfg, self.rows[:2], True, True))
        self.assertIsNone(announcement(dict(self.cfg, access='loopback'), self.rows, True, True))

    def test_public_loopback_overlay_and_other_private_address_never_substituted(self):
        for host in ['8.8.8.8', '127.0.0.1', '100.101.102.103', '10.0.0.22', 'localhost']:
            self.assertIsNone(announcement(dict(self.cfg, bind_host=host), self.rows, True, True))
        for port in (0, True, -1, 65536, '8090'):
            self.assertIsNone(announcement(dict(self.cfg, port=port), self.rows, True, True))
