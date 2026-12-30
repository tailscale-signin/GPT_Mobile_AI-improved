import argparse
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
import run_gateway_shard as shard  # noqa: E402


class GatewayShardTest(unittest.TestCase):
    def setUp(self):
        self.gateway = shard.load_gateway_check()
        self.patterns = self.gateway.suite_patterns(ROOT / 'gateway')

    def test_every_suite_runs_in_exactly_one_part(self):
        for total in (1, 2, 3):
            parts = [shard.select(self.patterns, part, total) for part in range(1, total + 1)]
            self.assertEqual(sorted(self.patterns), sorted(name for part in parts for name in part))
            self.assertTrue(all(parts))

    def test_only_windows_gets_the_longer_deadline(self):
        name = 'test_gateway_conversations.py'
        self.assertIn(name, self.patterns)
        self.assertEqual(300, shard.deadline(self.gateway, name, 'win32'))
        self.assertEqual(120, shard.deadline(self.gateway, name, 'linux'))
        for pattern in self.patterns:
            self.assertGreaterEqual(shard.deadline(self.gateway, pattern, 'win32'), self.gateway.suite_timeout(pattern, 'win32'))

    def test_invalid_parts_are_refused(self):
        self.assertEqual((2, 2), shard.parse_part('2/2'))
        for value in ('0/2', '3/2', '1', '1/0', 'a/b', '1/2/3'):
            with self.subTest(value=value), self.assertRaises(argparse.ArgumentTypeError):
                shard.parse_part(value)

    def test_the_workflow_runs_every_part_on_both_windows_versions(self):
        text = (ROOT / '.github/workflows/gateway-stability.yml').read_text(encoding='utf-8')
        rows = re.findall(r"- \{os: ([a-z-]+), python: '([0-9.]+)', part: '([0-9]+/[0-9]+)'\}", text)
        self.assertEqual({
            ('ubuntu-latest', '3.12', '1/1'), ('ubuntu-latest', '3.13', '1/1'),
            ('windows-latest', '3.12', '1/2'), ('windows-latest', '3.12', '2/2'),
            ('windows-latest', '3.13', '1/2'), ('windows-latest', '3.13', '2/2'),
        }, set(rows))
        self.assertEqual(6, len(rows))
        self.assertIn('python scripts/run_gateway_shard.py --part ${{ matrix.part }}', text)


if __name__ == '__main__':
    unittest.main()
