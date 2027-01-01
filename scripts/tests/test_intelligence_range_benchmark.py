import unittest
from scripts.benchmark_intelligence_range import FULL_SCHEMA, FULL_LEVELS, LEGACY_LEVELS, LEGACY_SCHEMA, LEVELS, QUALITY_WEIGHTS, plan, score


class IntelligenceRangeBenchmarkTest(unittest.TestCase):
    def setUp(self):
        self.manifest = dict(source_sha="a" * 40, seed=42, repeats=2,
                             tasks=[dict(id="simple", fixture_sha256="b" * 64, provider_sha256="c" * 64)])

    def test_full_matrix_isolated_and_counterbalanced(self):
        tasks = [dict(self.manifest["tasks"][0], id=str(i)) for i in range(20)]
        schedule = plan(dict(self.manifest, schema=FULL_SCHEMA, repeats=1, tasks=tasks))
        trials = schedule["trials"]
        self.assertEqual(140, len(trials))
        self.assertEqual(140, len({r["conversation_key"] for r in trials}))
        for start in range(0, 140, 7):
            levels = [r["level"] for r in trials[start:start + 7]]
            self.assertEqual(set(FULL_LEVELS), set(levels))
            self.assertEqual({"PRO", "ULTRA"}, set(levels[:2] if start % 14 == 0 else levels[-2:]))
        rows = [dict(r, conversation_id=str(i), source_sha=schedule["source_sha"], outcome="FAILED")
                for i, r in enumerate(trials)]
        self.assertEqual(0, score(schedule, rows)["missing_trials"])
        rows[1]["conversation_id"] = rows[0]["conversation_id"]
        with self.assertRaisesRegex(ValueError, "isolated"):
            score(schedule, rows)

    def test_matched_randomized_schedule(self):
        schedule = plan(self.manifest)
        self.assertEqual(schedule, plan(self.manifest))
        for repeat in range(2):
            self.assertEqual(set(LEVELS), {r["level"] for r in schedule["trials"] if r["repeat"] == repeat})
        self.assertNotEqual([r["level"] for r in schedule["trials"][:len(LEVELS)]], list(LEVELS))

    def test_outages_missing_and_quality_are_distinct(self):
        schedule = plan(self.manifest)
        rows = [dict(r, source_sha=schedule["source_sha"], outcome="SUPPORTED", quality=1) for r in schedule["trials"][:len(LEVELS)]]
        rows[0]["outcome"] = "PROVIDER_UNAVAILABLE"
        report = score(schedule, rows)
        self.assertEqual(report["missing_trials"], len(LEVELS))
        self.assertEqual(sum(r["provider_unavailable"] for r in report["levels"].values()), 1)
        with self.assertRaises(ValueError):
            score(schedule, rows + rows[:1])
        with self.assertRaises(ValueError):
            score(schedule, [dict(rows[0], fixture_sha256="d" * 64)])

    def test_rejects_duplicate_and_unknown_planned_trials(self):
        schedule = plan(self.manifest)
        with self.assertRaisesRegex(ValueError, "Duplicate planned trial"):
            score(dict(schedule, trials=schedule["trials"] + schedule["trials"][:1]), [])
        bad = dict(schedule["trials"][0], level="UNKNOWN")
        with self.assertRaisesRegex(ValueError, "Unknown planned intelligence level"):
            score(dict(schedule, trials=[bad] + schedule["trials"][1:]), [])

    def test_reviewed_quality_dimensions_support_legacy_pairs(self):
        schedule = plan(self.manifest)
        dims = dict.fromkeys(QUALITY_WEIGHTS, 100)
        dims["factual_accuracy"] = 0
        rows = [
            dict(r, source_sha=schedule["source_sha"], outcome="SUPPORTED",
                 **({"quality_dimensions": dims} if r["level"] == "PRO" else {"quality": 0.5}))
            for r in schedule["trials"]
        ]
        result = score(schedule, rows)
        self.assertEqual(0.75, result["levels"]["PRO"]["mean_quality"])
        self.assertEqual(0.25, result["mean_quality_difference"])
        pro = next(r for r in rows if r["level"] == "PRO")
        for invalid in ({}, dict(dims, factual_accuracy=True), dict(dims, evidence_quality=101)):
            with self.assertRaises(ValueError):
                score(schedule, [dict(pro, quality_dimensions=invalid)])
        with self.assertRaises(ValueError):
            score(schedule, [dict(pro, quality=0.5)])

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
                                 unnecessary_words=2, claims=claims, supported=claims, cited=claims,
                                 retrieved_findings=claims + ["unused", "unused"]))
            return schedule, rows

        before = sample("a")
        schedule, rows = sample("b")
        # Even identical mislabeling in both revisions cannot create a matched trial.
        for field, value in (("warm", True), ("cohort", "lookup")):
            def mismatched(items):
                return [dict(r, **{field: value}) if r["task_id"] == "direct"
                        and r["repeat"] == 0 and r["level"] == "PRO" else r for r in items]
            with self.assertRaisesRegex(ValueError, "Mismatched cohort or warm state"):
                qualify(schedule, mismatched(rows), before[0], mismatched(before[1]))
        report = qualify(schedule, rows, *before)
        self.assertEqual(len(LEVELS) * 6, len(report))
        evidence = report["PRO/research/warm"]["after"]
        self.assertEqual(1, evidence["evidence_utilization_samples"])
        self.assertEqual(3, evidence["evidence_retrieved"])
        self.assertAlmostEqual(2 / 3, evidence["evidence_utilization"])
        with self.assertRaises(ValueError):
            qualify(schedule, [dict(r, retrieved_findings=[]) for r in rows], *before)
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


    def test_full_range_reports_ultra_against_pro_without_mixing_legacy_schedules(self):
        schedule = plan(self.manifest)
        self.assertIn("ULTRA", schedule["levels"])
        rows = [dict(r, source_sha=schedule["source_sha"], outcome="SUPPORTED",
                     quality=0.9 if r["level"] == "ULTRA" else 0.7)
                for r in schedule["trials"]]
        report = score(schedule, rows)
        self.assertEqual(2, report["matched_ultra_pro_pairs"])
        self.assertAlmostEqual(0.2, report["mean_ultra_pro_quality_difference"])
        legacy = dict(schedule, schema=LEGACY_SCHEMA,
                      trials=[r for r in schedule["trials"] if r["level"] in LEGACY_LEVELS])
        legacy.pop("levels")
        older = score(legacy, [r for r in rows if r["level"] in LEGACY_LEVELS])
        self.assertEqual(set(LEGACY_LEVELS), set(older["levels"]))
        self.assertEqual(0, older["missing_trials"])
        self.assertIsNone(older["mean_ultra_pro_quality_difference"])
        with self.assertRaisesRegex(ValueError, "Incomplete planned level inventory"):
            score(dict(schedule, trials=schedule["trials"][:-1]), [])
