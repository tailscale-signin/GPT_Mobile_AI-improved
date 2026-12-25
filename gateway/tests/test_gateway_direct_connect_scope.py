"""Firewall scope follows the explicitly selected local interface."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.firewall import rule_scope


class DirectConnectScopeTest(unittest.TestCase):
    def test_overlay_scope_is_limited_to_its_address_family(self):
        self.assertEqual({'profile': 'Any', 'remote': '100.64.0.0/10'}, rule_scope('100.82.14.26'))
        self.assertEqual({'profile': 'Any', 'remote': 'fd7a:115c:a1e0::/48'}, rule_scope('fd7a:115c:a1e0::1234'))

    def test_lan_wildcard_and_adjacent_ranges_keep_private_scope(self):
        for host in ('192.168.1.25', '0.0.0.0', '100.63.255.255', '100.128.0.1', 'fd00::1'):
            with self.subTest(host=host):
                self.assertEqual({'profile': 'Private', 'remote': 'LocalSubnet'}, rule_scope(host))
