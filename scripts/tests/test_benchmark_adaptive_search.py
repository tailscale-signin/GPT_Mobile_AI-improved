import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmark_adaptive_search import LEVELS, summarize


def trial(level, ms=1000, cached=False):
    policy = dict(effort=level, engineLimit=2, pageLimit=1, allowed=True,
                  engineAttempts=0, pageAttempts=0, cacheHits=0, previousDispatchesAvoided=0)
    events = [
        dict(kind='INPUT_PERSISTED', monotonicNanos=100, searchEffort=policy),
        dict(kind='FIRST_VISIBLE_TEXT', measured=True, fence=2,
             outputOrigin='APPLICATION_REPORT' if cached else 'MODEL_TEXT',
             monotonicNanos=100 + ms * 1000000),
        dict(kind='RUN_TERMINAL', fence=2, successful=True),
        dict(kind='CACHE_OBSERVATION', searchEffort=dict(policy, answeredFromCache=cached,
             cacheHits=int(cached), previousDispatchesAvoided=int(cached))),
    ]
    return [dict(row, eventId=str(i), processSession='process', runId=level) for i, row in enumerate(events)]


class AdaptiveSearchJournalTest(unittest.TestCase):
    def test_matched_five_mode_runs_and_duplicate_export(self):
        rows = [row for level in LEVELS for row in trial(level, cached=level == 'INSTANT')]
        report = summarize(rows + rows)
        self.assertTrue(report['passed'])
        self.assertEqual(1, report['levels']['INSTANT']['cacheHits'])
        self.assertEqual(1000, report['levels']['PRO']['p95Ms'])

    def test_unrelated_report_or_incomplete_receipt_cannot_qualify(self):
        for field, value in [('outputOrigin', 'APPLICATION_REPORT'), ('fence', 3), ('measured', False)]:
            rows = trial('INSTANT')
            rows[1][field] = value
            self.assertEqual(1, summarize(rows)['incompleteRuns'])
        rows = trial('INSTANT')
        del rows[-1]['searchEffort']['pageAttempts']
        self.assertEqual(1, summarize(rows)['incompleteRuns'])

    def test_latency_and_per_run_engine_ceiling_are_independent_gates(self):
        others = [row for level in LEVELS[1:] for row in trial(level)]
        self.assertFalse(summarize(others + trial('INSTANT', ms=5001))['passed'])
        rows = trial('INSTANT', ms=5000)
        rows[-1]['searchEffort']['engineAttempts'] = 3
        over = summarize(others + rows)
        self.assertFalse(over['passed'])
        self.assertEqual(1, over['levels']['INSTANT']['budgetViolations'])
        self.assertFalse(summarize(others)['passed'])
