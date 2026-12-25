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
