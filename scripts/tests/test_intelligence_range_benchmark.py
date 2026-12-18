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

    def test_qualification_rejects_fast_errors_and_longer_duplicates(self):
        from scripts.benchmark_intelligence_range import dashboard, qualify
        tasks = [dict(self.manifest["tasks"][0], id=c) for c in ("direct", "lookup", "research")]

        def sample(sha):
            schedule = plan(dict(self.manifest, source_sha=sha * 40, tasks=tasks))
            rows = []
            for trial in schedule["trials"]:
                claims = ["a", "b"] if sha == "b" and trial["level"] == "PRO" else ["a"]
                rows.append(dict(trial, source_sha=schedule["source_sha"], outcome="SUPPORTED",
                                 cohort=trial["task_id"], warm=bool(trial["repeat"]), correct=True,
                                 provider_failed=False, cache_hit=False, first_ms=50, words=30,
                                 elapsed_ms=100 if sha == "b" else 150, optional_tokens=20,
                                 unnecessary_words=2, claims=claims, supported=claims, cited=claims))
            return schedule, rows

        before = sample("a")
        schedule, rows = sample("b")
        report = qualify(schedule, rows, *before)
        self.assertEqual(30, len(report))
        self.assertIn("PRO/research/warm", dashboard(report))
        self.assertIn("150 → 100", dashboard(report))
        for change in (dict(correct=False), dict(provider_failed=True), dict(first_ms=90),
                       dict(claims=["a", "a"]), dict(cited=[]), dict(supported=[])):
            candidate = [dict(r, **change) if r["level"] == "INSTANT" else r for r in rows]
            with self.assertRaises(ValueError):
                qualify(schedule, candidate, *before)
        with self.assertRaises(ValueError):
            qualify(schedule, rows[:-1], *before)
        with self.assertRaises(ValueError):
            qualify(schedule, [dict(r, words=100) if r["level"] == "PRO" else r for r in rows], *before)
