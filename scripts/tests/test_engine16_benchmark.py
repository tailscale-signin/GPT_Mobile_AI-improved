import json
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from scripts.validation.benchmark_engine16 import LEVELS, compare, run_adapter, schedule, summarize


class EngineBenchmarkTest(unittest.TestCase):
    def observation(self, repeat=0, **changes):
        return dict(dict(level="INSTANT", repeat=repeat, elapsed_ns=1_000_000, completed=True,
                         correct=True, tokens=100, tools=5, successful_tools=5), **changes)

    def test_reproducible_matched_cohorts_and_explicit_ultra(self):
        trials = list(schedule(3, 42, False))
        self.assertEqual(trials, list(schedule(3, 42, False)))
        self.assertNotEqual(trials, list(schedule(3, 43, False)))
        self.assertEqual(len(LEVELS) * 3, len(trials))
        for turn in range(3):
            matched = [(row, answer) for row, answer in trials if row["repeat"] == turn]
            self.assertEqual(set(LEVELS), {row["level"] for row, _ in matched})
            self.assertEqual(1, len({(row["question"], row["source"], answer) for row, answer in matched}))
        self.assertIn("ULTRA", {row["level"] for row, _ in schedule(1, 42, True)})

    def test_fast_errors_and_missing_counts_do_not_pass(self):
        before = [self.observation()]
        after = [self.observation(correct=False, completed=False, elapsed_ns=5, tokens=None,
                                  tools=None, successful_tools=None, cause="quota")]
        row = compare(before, after, live=True)["INSTANT"]
        self.assertFalse(row["quality_passed"])
        self.assertIsNone(row["targets_met"]["latency"])
        self.assertIsNone(row["targets_met"]["tools"])
        self.assertEqual({"quota": 1}, row["after"]["failures"])
        self.assertTrue({"accuracy", "completion", "lost_correct_pair", "missing_tool_success",
                         "missing_tokens_per_correct"}.issubset(row["regressions"]))
        with self.assertRaises(ValueError):
            compare(before, [self.observation(1)])
        with self.assertRaises(ValueError):
            compare(before, [])

    def test_slow_tail_and_cost_regressions_do_not_hide_behind_median(self):
        before = [self.observation(i) for i in range(10)]
        after = before[:-1] + [self.observation(9, elapsed_ns=9_000_000, tokens=200, successful_tools=3)]
        row = compare(before, after, live=True)["INSTANT"]
        self.assertEqual({"p95_ms", "tool_success", "tokens_per_correct"}, set(row["regressions"]))
        self.assertFalse(row["targets_met"]["tools"])
        self.assertTrue(row["quality_passed"])
        self.assertIsNone(summarize([self.observation(tools=0, successful_tools=0)])["tool_success"])

    @patch("scripts.validation.benchmark_engine16.subprocess.run")
    def test_secondary_number_match_does_not_turn_format_failure_into_a_pass(self, execute):
        def run(**response):
            execute.return_value = SimpleNamespace(stdout=json.dumps(dict(completed=True, **response)))
            return run_adapter("local", {}, "84")
        self.assertTrue(run(answer="84\n")["correct"])
        sentence = run(answer="Received 84 samples.")
        self.assertTrue(sentence["number_only_match"])
        self.assertFalse(sentence["correct"])
        self.assertEqual("format", sentence["cause"])
        self.assertNotIn("answer", sentence)
        for answer in ("84 or 42", "-84", "84.9"):
            self.assertFalse(run(answer=answer)["number_only_match"])
        for invalid in (dict(tokens=True), dict(tools=1, successful_tools=2), dict(tools=2), dict(tokens=0)):
            self.assertEqual("adapter", run(answer="84", **invalid)["cause"])
