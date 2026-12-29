"""The Android decoder and live gateway route must use identical full fixtures."""
import json
import unittest
from pathlib import Path


class GatewayCapabilityFixtureTests(unittest.TestCase):
    def test_v18_loopback_contract_versions_match_the_android_fixture(self):
        root = Path(__file__).resolve().parents[2]
        compact = root / 'gateway/contracts/v18/capabilities.json'
        android = root / 'app/src/test/resources/gateway-v18-capabilities-full.json'
        self.assertEqual(json.loads(android.read_text(encoding='utf-8'))['contracts'],
                         json.loads(compact.read_text(encoding='utf-8'))['contracts'])

    def test_android_resources_are_exact_copies_of_the_gateway_contract_fixtures(self):
        root = Path(__file__).resolve().parents[2]
        for name in ('gateway-v15-capabilities-full.json', 'gateway-v15-capabilities-legacy-mixed.json', 'gateway-v16-capabilities-full.json', 'gateway-v17-capabilities-full.json', 'gateway-v18-capabilities-full.json'):
            with self.subTest(fixture=name):
                self.assertEqual((root / 'gateway/contracts' / name.split('-')[1] / name).read_bytes(),
                                 (root / 'app/src/test/resources' / name).read_bytes())


if __name__ == '__main__':
    unittest.main()
