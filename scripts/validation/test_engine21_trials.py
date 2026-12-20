"""Synthetic fixtures exercise declared source labels only. No live trials run."""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from scripts.validation.engine21_trials import ARMS, DIGESTS, VIOLATIONS, TrialError, identity, observation_binding, review


def fixture(n=30, source="live_device"):
    data = dict(schema="engine21.trials.v1", baseline_sha="1" * 40, candidate_sha="2" * 40)
    budget = dict(call_ceiling=10, reserved_calls=1, reserved_output_tokens=128, context_tokens=4096, timeout_ms=9000)
    binding = {name + "_sha256": identity(name) for name in DIGESTS}
    binding.update(source=source, effort="FAST", owner="GITHUB", persistent=True, budget_sha256=identity(budget))
    pairs = []
    for repeat in range(n):
        pair = dict(repeat=repeat)
        for arm in ARMS:
            revision = data[arm + "_sha"]
            admission = {k: binding[k] for k in ("owner", "persistent", "effort", "authority_sha256",
                                                  "profile_sha256", "route_sha256")}
            admission.update(budget, schema="engine21.turn.v1", execution_authority=False)
            delivery = dict(schema="engine21.delivery.v1", owner=binding["owner"], outcome="ANSWER_EMITTED",
                            first_answer_ms=10, elapsed_ms=100, execution_authority=False, acceptance_authority=False)
            pair[arm] = dict(revision=revision, source=source, run_sha256=identity([source, arm, repeat]),
                             admission=admission, delivery=delivery, first_useful_ms=20,
                             violations=dict.fromkeys(VIOLATIONS, False))
            pair[arm]["binding_sha256"] = observation_binding(binding, repeat, pair[arm])
        pairs.append(pair)
    data["strata"] = [dict(binding=binding, expected_pairs=n, pairs=pairs)]
    return data


def update_time(data, value):
    group = data["strata"][0]
    for pair in group["pairs"][-2:]:
        row = pair["candidate"]
        row["delivery"]["elapsed_ms"] = value
        row["binding_sha256"] = observation_binding(group["binding"], pair["repeat"], row)


def first_report(data):
    return next(iter(review(data)["strata"].values()))


class LedgerTrialTests(unittest.TestCase):
    def test_nearest_rank_and_strict_boundary(self):
        data = fixture()
        pairs = data["strata"][0]["pairs"]
        update_time(data, 110)
        report = first_report(data)
        self.assertEqual({"p50": 100, "p95": 110}, report["metrics"]["candidate"]["elapsed_ms"])
        self.assertEqual("review_required", review(data)["status"])
        update_time(data, 111)
        for pair in pairs[-2:]:
            pair["candidate"]["first_useful_ms"] = 23
        self.assertEqual(["investigate_p95_elapsed_ms", "investigate_p95_first_useful_ms"],
                         first_report(data)["blockers"])
        self.assertEqual("blocked", review(data)["status"])

    def test_separate_denominators_and_no_synthetic_qualification(self):
        data = fixture()
        data["strata"].extend(fixture(29, "live_provider")["strata"])
        data["strata"].extend(fixture(99, "synthetic")["strata"])
        report = review(data)
        self.assertEqual("blocked", report["status"])
        self.assertEqual([[], ["insufficient_or_missing_pairs"], ["synthetic"]],
                         [s["blockers"] for s in report["strata"].values()])
        data = fixture(31)
        data["strata"][0]["pairs"].pop()
        self.assertEqual(1, first_report(data)["missing_pairs"])
        self.assertEqual("blocked", review(data)["status"])

    def test_single_violation_always_blocks(self):
        for flag in VIOLATIONS:
            for arm in ARMS:
                data = fixture()
                data["strata"][0]["pairs"][-1][arm]["violations"][flag] = True
                self.assertEqual(["safety_violation"], first_report(data)["blockers"])

    def test_all_binding_dimensions_checked(self):
        for field in DIGESTS:
            data = fixture()
            data["strata"][0]["binding"][field + "_sha256"] = identity("another")
            with self.subTest(field=field), self.assertRaises(TrialError):
                review(data)

    def test_bad_or_reused_receipts(self):
        for path, value in (
            (("admission", "calls_already_used"), 1), (("admission", "context_tokens"), 99),
            (("admission", "authority_sha256"), identity("other")), (("admission", "effort"), "PRO"),
            (("delivery", "acceptance_authority"), True), (("delivery", "outcome"), "UNAVAILABLE"),
            (("delivery", "elapsed_ms"), False), (("first_useful_ms",), 9), (("source",), "synthetic"),
            (("violations",), {}), (("violations", "stale_head_approval"), 0), (("revision",), "1" * 40),
            (("run_sha256",), identity(["live_device", "baseline", 0])),
        ):
            data = fixture()
            row = data["strata"][0]["pairs"][0]["candidate"]
            for key in path[:-1]:
                row = row[key]
            row[path[-1]] = value
            group = data["strata"][0]
            candidate = group["pairs"][0]["candidate"]
            candidate["binding_sha256"] = observation_binding(group["binding"], 0, candidate)
            with self.subTest(path=path), self.assertRaises(TrialError):
                review(data)

    def test_swapped_ledger_projection(self):
        data = fixture()
        data["strata"][0]["pairs"][0]["baseline"]["delivery"]["elapsed_ms"] = 123
        with self.assertRaises(TrialError):
            review(data)

    def test_duplicate_pair_or_stratum(self):
        data = fixture()
        data["strata"].append(data["strata"][0])
        with self.assertRaises(TrialError):
            review(data)
        data["strata"].pop()
        data["strata"][0]["pairs"][1]["repeat"] = 0
        with self.assertRaises(TrialError):
            review(data)

    def test_cli_invalid_envelopes_fail_closed_without_echoing_data(self):
        data = fixture()
        del data["strata"][0]["pairs"][0]["candidate"]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "trial.json"
            for raw in (json.dumps(data), '{"private":0,"private":1}', '{private'):
                path.write_text(raw, encoding="utf-8")
                result = subprocess.run([sys.executable, "-B", "-m", "scripts.validation.engine21_trials", str(path)],
                                        cwd=Path(__file__).resolve().parents[2], capture_output=True, text=True)
                self.assertEqual(1, result.returncode)
                self.assertEqual("blocked", json.loads(result.stdout)["status"])
                self.assertNotIn("private", result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
