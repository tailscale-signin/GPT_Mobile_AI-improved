"""Connection choices stay bound to the configured listener."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.connection_addresses import candidates


class ConnectionAddressesTest(unittest.TestCase):
    def test_wildcard_only_lists_private_matching_family_and_deduplicates(self):
        rows = candidates(['127.0.0.1', '8.8.8.8', '192.168.1.2', '100.82.14.26', '192.168.1.2',
                           'fd7a:115c:a1e0::1', 'invalid'], '0.0.0.0', 8090,
                          lambda host, port: host == '192.168.1.2' and port == 8090)
        self.assertEqual(['192.168.1.2', '100.82.14.26'], [row['address'] for row in rows])
        self.assertEqual([True, False], [row['local_tcp'] for row in rows])
        self.assertEqual('Overlay', rows[1]['network'])

    def test_specific_binding_never_advertises_another_interface(self):
        rows = candidates(['192.168.1.2', '100.82.14.26'], '100.82.14.26', 8090, lambda *_: True)
        self.assertEqual(['100.82.14.26'], [row['address'] for row in rows])
        self.assertEqual([], candidates(['192.168.1.2'], '127.0.0.1', 8090, lambda *_: True))
