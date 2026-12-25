from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmarks.large_pr_retrieval import run


class LargePrRetrievalTests(unittest.TestCase):
    def test_production_context_reaches_declared_deep_ranges_within_incident_allowance(self):
        report = run()
        baseline = report['policies']['prefix_round_robin']
        selected = report['policies']['pinned_symbol_context']
        self.assertEqual(1100, report['inventory_files'])
        self.assertEqual(64, baseline['logical_tool_calls'])
        self.assertLess(baseline['target_ranges_observed'], report['target_range_count'])
        self.assertEqual(report['target_range_count'], selected['target_ranges_observed'])
        self.assertLess(selected['logical_tool_calls'], report['tool_allowance'])
        self.assertLessEqual(selected['source_payload_bytes'], 16384)
        self.assertEqual(0, selected['warm_additional_blob_loads'])
        self.assertTrue(selected['warm_cache']['cache_hit'])
        self.assertGreater(selected['related_tests_observed'], 0)
        self.assertEqual('NOT_MEASURED', selected['token_count_status'])
        self.assertIsNone(selected['token_count'])
        self.assertFalse(selected['coverage']['exhaustive'])
        self.assertFalse(selected['completion_authority'])
        self.assertEqual(161, report['no_progress_adjustment']['recommended_action']['start_line'])
        self.assertEqual(0, report['network_calls'])
        self.assertEqual(0, report['model_calls'])
        self.assertFalse(report['full_review_completed'])
        self.assertIsNone(report['quality_score'])


if __name__ == '__main__':
    unittest.main()
