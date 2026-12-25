"""The bounded cohorts must retain every original native Git regression exactly once."""
from collections import Counter
from pathlib import Path
import unittest

from check_gateway import suite_patterns, suite_timeout
import test_gateway_workspace_git as original


class NativeGitDiscoveryTests(unittest.TestCase):
    def test_canonical_discovery_preserves_all_original_cases_and_deadlines(self):
        root = Path(__file__).resolve().parents[1]
        names = unittest.defaultTestLoader.getTestCaseNames(original.NativeGitWorkspaceTests)
        self.assertEqual(39, len(names))
        expected = Counter(original.NativeGitWorkspaceTests(name).id() for name in names)
        discovered = unittest.defaultTestLoader.discover(str(root / 'tests'), pattern='test_gateway_workspace_git*.py')

        def cases(suite):
            for item in suite:
                if isinstance(item, unittest.TestSuite):
                    yield from cases(item)
                elif isinstance(item, original.NativeGitWorkspaceTests):
                    yield item.id()

        self.assertEqual(expected, Counter(cases(discovered)))
        modules = ['test_gateway_workspace_git.py', *[
            'test_gateway_workspace_git_' + name + '.py' for name in ('conflicts', 'authority', 'ownership', 'retention')]]
        self.assertTrue(set(modules).issubset(suite_patterns(root)))
        for module in modules:
            self.assertEqual(120, suite_timeout(module, platform='win32'))
            self.assertEqual(120, suite_timeout(module, platform='linux'))
