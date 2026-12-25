"""Production-path offline regression checks, included in Gateway test discovery."""
from pathlib import Path
from statistics import median
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmarks import engineering_regression as suite


class EngineeringRegressionTests(unittest.TestCase):
    def test_index_matches_scan_and_beats_it_on_a_fixed_large_checkout(self):
        report = suite.investigation()
        self.assertEqual((2400, 1200, 123), (report['files'], report['relationships_checked'], report['paired_lookups']))
        self.assertEqual('ae1efd8e583a01445f89b1bf8113b149c6c932e46d0cd6f358c354baabf643d4', report['fixture_sha256'])
        timings = report['trials_us']
        self.assertEqual((3, 3), (len(timings['scan']), len(timings['index'])))
        self.assertLess(median(timings['index']), median(timings['scan']))
        self.assertFalse(report['speed_regression'])

    def test_anchored_repairs_preserve_source_and_reject_stale_blobs(self):
        result = suite.repairs()
        self.assertEqual((64, 64, 64), (result['trials'], result['exact_repairs'], result['stale_rejected']))

    def test_original_claim_and_dependency_waves_after_interrupt(self):
        report = suite.recovery_and_workers()
        self.assertEqual((0, 2, 2, 3), (report['stale_commits'], report['waves'],
                                        report['concurrent_workers'], report['workers_completed']))
        for metric in ('recovery_us', 'coordination_us'):
            self.assertGreater(report[metric], 0)

    def test_regressed_lookup_cannot_report_success(self):
        with patch.object(suite, 'investigation', return_value={'speed_regression': True}), \
                patch.object(suite, 'repairs'), patch.object(suite, 'recovery_and_workers'):
            with self.assertRaisesRegex(ValueError, 'lookup regressed'):
                suite.run()
