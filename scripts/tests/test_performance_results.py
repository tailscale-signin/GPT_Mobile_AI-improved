import copy
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("performance", Path(__file__).resolve().parents[1] / "check_performance_results.py")
performance = importlib.util.module_from_spec(spec)
spec.loader.exec_module(performance)


class PerformanceGateTest(unittest.TestCase):
    def fixture(self):
        return {"context": {"build": {"device": "device", "model": "model", "fingerprint": "build", "version": {"sdk": 37}}}, "benchmarks": [{"name": "streamedResponse", "metrics": {"timeToInitialDisplayMs": {"median": 100}}, "sampledMetrics": {"frameDurationCpuMs": {"P50": 7, "P95": 12}, "frameOverrunMs": {"P50": -5}}}]}

    def test_sampled_frame_regression_is_detected(self):
        baseline = self.fixture()
        current = copy.deepcopy(baseline)
        current["benchmarks"][0]["sampledMetrics"]["frameDurationCpuMs"]["P95"] = 20
        self.assertEqual(1, len(performance.check(baseline, current, 0.15)))

    def test_negative_overrun_improvement_is_not_a_regression(self):
        baseline = self.fixture()
        current = copy.deepcopy(baseline)
        current["benchmarks"][0]["sampledMetrics"]["frameOverrunMs"]["P50"] = -8
        self.assertEqual([], performance.check(baseline, current, 0.15))

    def launcher(self, intro):
        return {**self.fixture(), "benchmarks": [
            {"name": method, "metrics": {
                "timeToInitialDisplayMs": {"median": 100, "runs": [100] * 10},
                "timeToFullDisplayMs": {"median": 150, "runs": [150] * 10},
                "NexusIntroReadyCount": {"runs": [int(intro)] * 10},
                "NexusChatReadyCount": {"runs": [int(not intro)] * 10}
            }} for method in ("coldStart", "warmStart")
        ]}

    def test_intro_and_chat_launch_times_cannot_be_compared_or_mixed(self):
        intro, chat = self.launcher(True), self.launcher(False)
        self.assertEqual("introduction", performance.launcher_suite(intro)["coldStart"]["destination"])
        self.assertEqual("chat", performance.launcher_suite(chat)["warmStart"]["destination"])
        with self.assertRaises(ValueError):
            performance.check(intro, chat, 0.15)
        intro["benchmarks"][1] = chat["benchmarks"][1]
        with self.assertRaises(ValueError):
            performance.launcher_suite(intro)

    def test_full_display_regression_and_missing_or_incomplete_observations(self):
        candidate = self.launcher(False)
        candidate["benchmarks"][1]["metrics"]["timeToFullDisplayMs"] = {"median": 230, "runs": [230] * 10}
        failures = performance.check(self.launcher(False), candidate, 0.15)
        self.assertEqual(1, len(failures))
        self.assertIn("timeToFullDisplayMs", failures[0])
        for metric in candidate["benchmarks"][0]["metrics"]:
            with self.subTest(metric=metric), self.assertRaises(ValueError):
                broken = copy.deepcopy(candidate)
                broken["benchmarks"][0]["metrics"][metric]["runs"].pop()
                performance.launcher_suite(broken)
        candidate["benchmarks"].pop()
        with self.assertRaises(ValueError):
            performance.launcher_suite(candidate)

    def test_legacy_cold_only_reports_keep_their_historical_comparison(self):
        old = self.launcher(False)
        old["benchmarks"] = [{"name": "coldStart", "metrics": {"timeToInitialDisplayMs": {"median": 100}}}]
        self.assertEqual([], performance.check(old, copy.deepcopy(old), 0.15))

    def test_unknown_device_and_mismatched_suites_fail_closed(self):
        for baseline, current in [({}, {}), (self.fixture(), {}), (self.fixture(), {**self.fixture(), "benchmarks": []})]:
            with self.assertRaises(ValueError):
                performance.check(baseline, current, 0.15)


if __name__ == "__main__":
    unittest.main()
