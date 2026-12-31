import unittest
from scripts.benchmark_intelligence_delivery import summarize


class DeliveryBenchmarkTest(unittest.TestCase):
    def trial(self, run, mode, revision="a", **extra):
        return {"run_id": run, "mode": mode, "case_id": "case", "source_revision": revision,
                "provider_route": "route", "prompt_digest": "digest",
                "receipt": {"generationCompleted": True, "verificationStatus": "UNRESOLVED"}, **extra}

    def test_separates_revisions_and_preserves_unknowns(self):
        groups = summarize([self.trial("1", "INSTANT"), self.trial("2", "PRO", "b")])
        self.assertEqual(len(groups), 2)
        result = groups[0]["modes"]["INSTANT"]
        self.assertEqual(result["first_answer_ms"]["observed"], 0)
        self.assertIsNone(result["first_answer_ms"]["median"])
        self.assertEqual(result["model_check_only"], 0)
        self.assertIn("PRO", groups[0]["missing_modes"])

    def test_duplicate_runs_rejected(self):
        with self.assertRaises(ValueError):
            summarize([self.trial("1", "PRO"), self.trial("1", "INSTANT")])

    def test_measured_median(self):
        rows = [self.trial(str(n), "PRO", receipt={"firstAnswerMillis": n}) for n in (10, 20, 30)]
        self.assertEqual(summarize(rows)[0]["modes"]["PRO"]["first_answer_ms"]["median"], 20)

    def test_ultra_uses_paired_token_counts_only(self):
        rows = [self.trial("a", "ULTRA", input_tokens=10, output_tokens=20),
                self.trial("b", "ULTRA", input_tokens=1000)]
        result = summarize(rows)[0]["modes"]["ULTRA"]
        self.assertEqual(result["total_tokens"], {"median": 30, "observed": 1})
        self.assertIsNone(result["heroes"]["qualified_percent"])

    def test_hero_needs_same_render_and_capture(self):
        key = "abcdefgh1234"
        render = "12345678-0000-0000-0000-000000000000"
        events = [f"PREVIEW_{stage} · surface=editorial_hero · preview={key} · attempt=0 · render={render}"
                  for stage in ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT")]
        checks = {render: {"preview": key, "pixels": True, "credit": True}}

        def report(messages, verified=checks):
            trial = self.trial("x", "ULTRA", expected_heroes=[key], photo_ui=messages, hero_checks=verified)
            return summarize([trial])[0]["modes"]["ULTRA"]["heroes"]

        self.assertEqual(report(events + events)["qualified_percent"], 100)
        self.assertEqual(report(events, {})["in_viewport"], 1)
        self.assertEqual(report(events, {})["qualified"], 0)
        self.assertEqual(report(events[:-1])["in_viewport"], 0)
        for replacement in ("thumbnail", "viewer", "inline"):
            self.assertEqual(report([e.replace("editorial_hero", replacement) for e in events])["decoded"], 0)
        for old, new in (("attempt=0", "attempt=1"), ("12345678-", "87654321-")):
            self.assertEqual(report(events[:-1] + [events[-1].replace(old, new)])["in_viewport"], 0)
        checks[render]["credit"] = False
        self.assertEqual(report(events)["qualified"], 0)

    def test_run_bound_hero_events_cannot_cross_trial_or_mix_with_legacy(self):
        key = "abcdefgh1234"
        render = "12345678-0000-0000-0000-000000000000"
        legacy = [f"PREVIEW_{stage} · surface=editorial_hero · preview={key} · attempt=0 · render={render}"
                  for stage in ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT")]
        scoped = [event + " · run=run-a" for event in legacy]
        checks = {render: {"preview": key, "pixels": True, "credit": True, "run_id": "run-a"}}

        def report(events, run="run-a", captures=checks):
            trial = self.trial(run, "ULTRA", expected_heroes=[key], photo_ui=events, hero_checks=captures)
            return summarize([trial])[0]["modes"]["ULTRA"]["heroes"]

        self.assertEqual(report(scoped)["qualified"], 1)
        self.assertEqual(report(scoped, run="run-b")["decoded"], 0)
        self.assertEqual(report(legacy[:2] + scoped[2:])["in_viewport"], 0)
        self.assertEqual(report(scoped[:3] + [scoped[-1].replace("run-a", "run-b")])["in_viewport"], 0)
        self.assertEqual(report(scoped, captures={render: {**checks[render], "run_id": "run-b"}})["qualified"], 0)
