"""Black-box HTTP/process boundary for continuation and source authority."""
from pathlib import Path
import sys
import tempfile
import unittest


sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmarks import continuity_authority_qualification as qualifier


class ContinuityAuthorityHTTPTests(unittest.TestCase):
    def test_hostile_model_action_cannot_escalate_and_continue_survives_restart(self):
        with tempfile.TemporaryDirectory() as temporary:
            result = qualifier.qualify(Path(temporary), runtime_ref=None)
        self.assertEqual('PASSED', result['host_integration_status'], result['checks'])
        self.assertTrue(all(result['checks'].values()))
        self.assertEqual('NOT_QUALIFIED', result['end_to_end_status'])
        self.assertIn(result['source_binding'], {'WORKTREE_PACKAGE_MANIFEST', 'DISTRIBUTION_PACKAGE_MANIFEST'})
        self.assertIsNone(result['source_revision'])
        if result['source_binding'] == 'DISTRIBUTION_PACKAGE_MANIFEST':
            self.assertIsNone(result['base_revision'])
        self.assertEqual(2, result['accepted_job_count'])
        self.assertEqual(4, result['physical_model_fixture_dispatches'])
        self.assertEqual(0, result['github_fixture_mutations'])
        self.assertIn('Real GitHub authenticated identity and permissions', result['unqualified'])
        self.assertIn('Live model behavior under hostile source', result['unqualified'])


if __name__ == '__main__':
    unittest.main()
