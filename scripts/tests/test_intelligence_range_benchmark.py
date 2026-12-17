import unittest
from scripts.benchmark_intelligence_range import LEVELS, plan, score


class IntelligenceRangeBenchmarkTest(unittest.TestCase):
    def setUp(self):
        self.manifest = dict(source_sha="a" * 40, seed=42, repeats=2,
                             tasks=[dict(id="simple", fixture_sha256="b" * 64, provider_sha256="c" * 64)])

    def test_matched_randomized_schedule(self):
        schedule = plan(self.manifest)
        self.assertEqual(schedule, plan(self.manifest))
        for repeat in range(2):
            self.assertEqual(set(LEVELS), {r["level"] for r in schedule["trials"] if r["repeat"] == repeat})
        self.assertNotEqual([r["level"] for r in schedule["trials"][:5]], list(LEVELS))

    def test_outages_missing_and_quality_are_distinct(self):
        schedule = plan(self.manifest)
        rows = [dict(r, source_sha=schedule["source_sha"], outcome="SUPPORTED", quality=1) for r in schedule["trials"][:5]]
        rows[0]["outcome"] = "PROVIDER_UNAVAILABLE"
        report = score(schedule, rows)
        self.assertEqual(report["missing_trials"], 5)
        self.assertEqual(sum(r["provider_unavailable"] for r in report["levels"].values()), 1)
        with self.assertRaises(ValueError):
            score(schedule, rows + rows[:1])
        with self.assertRaises(ValueError):
            score(schedule, [dict(rows[0], fixture_sha256="d" * 64)])
