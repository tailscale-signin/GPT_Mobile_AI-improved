"""Check traceability of the December 19 Engine 20 inventory without promoting any item."""
import csv
import hashlib
import json
from pathlib import Path, PurePosixPath
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]
SOURCE = "4240139b3df727145871ab2f65ee12c90fbb9f55"
EVIDENCE = ROOT / "docs/repairs/evidence/engine20-2026-12-19"


class Engine20CoverageTest(unittest.TestCase):
    def test_inventory_is_contiguous_and_separates_regressions_from_acceptance(self):
        with (ROOT / "docs/architecture/engine20-coverage.csv").open(encoding="utf-8", newline="") as stream:
            rows = list(csv.DictReader(stream))
        self.assertEqual(len(rows), 500)
        self.assertEqual(len({r["workstream"] for r in rows}), 25)
        for i, row in enumerate(rows, 1):
            with self.subTest(i=i):
                self.assertEqual(row["id"], f"E20-{i:03}")
                priority = "P0" if i <= 120 else "P2" if 381 <= i <= 400 or i > 480 else "P1"
                self.assertEqual(row["priority"], priority)
                self.assertEqual(row["source_commit"], SOURCE)
                self.assertIn(row["verification"], ("focused", "partial", "unverified"))
                self.assertTrue(row["criterion"] and row["evidence_or_limit"].strip())
                self.assertTrue(row["component_owner"])
                if row["verification"] == "focused":
                    self.assertTrue(row["regression_target"])
                for path in filter(None, (row["component_owner"], row["regression_target"])):
                    self.assertNotIn("..", PurePosixPath(path).parts)
                    self.assertFalse(PurePosixPath(path).is_absolute())
                    self.assertNotIn("\\", path)

    def test_matched_results_cover_all_modes_and_retain_unknown_metrics(self):
        host = json.loads((EVIDENCE / "matched-host.json").read_text(encoding="utf-8"))
        loopback = json.loads((EVIDENCE / "matched-loopback.json").read_text(encoding="utf-8"))
        self.assertEqual(host["sources"], loopback["sources"])
        self.assertEqual(host["sources"][1]["base_commit"], SOURCE)
        self.assertNotEqual(host["sources"][0]["base_commit"], SOURCE)
        self.assertFalse(any(item["inputs_modified"] for item in host["sources"]))
        self.assertEqual(host["runner_sha256"], loopback["runner_sha256"])
        self.assertEqual(host["trial_sha256"], loopback["trial_sha256"])
        for suite, repeats in [(host["host"], 100), (loopback["adapter"]["levels"], 3)]:
            self.assertEqual(set(suite), {"INSTANT", "FAST", "BALANCED", "DEEP", "PRO", "ULTRA"})
            for level in suite.values():
                for label in ("before", "after"):
                    result = level[label]
                    self.assertEqual(result["samples"], repeats)
                    self.assertLessEqual(result["correct"], result["completed"])
                    self.assertLessEqual(result["completed"], repeats)
                    if not result["tool_attempts"]:
                        self.assertIsNone(result["tool_success"])
                    if not result["correct"]:
                        self.assertIsNone(result["tokens_per_correct"])
        self.assertIsNone(loopback["adapter"]["matched_suite_within_40000_tokens"])

    def test_historical_paths_and_measured_inputs_match_pinned_tree(self):
        # A shallow CI checkout may legitimately lack this historical object.
        # Never fetch a private commit or substitute a newer branch for it.
        def git(*args):
            return subprocess.run(["git", "--no-lazy-fetch", *args], cwd=ROOT, capture_output=True)
        if not (ROOT / ".git").exists() or git("cat-file", "-e", SOURCE + "^{commit}").returncode:
            self.skipTest("Pinned source object absent in this checkout")
        snapshot = git("ls-tree", "--name-only", "-r", SOURCE)
        snapshot.check_returncode()
        tracked = set(snapshot.stdout.decode().splitlines())
        with (ROOT / "docs/architecture/engine20-coverage.csv").open(encoding="utf-8", newline="") as stream:
            for row in csv.DictReader(stream):
                for path in filter(None, (row["component_owner"], row["regression_target"])):
                    self.assertIn(path, tracked)
        host = json.loads((EVIDENCE / "matched-host.json").read_text(encoding="utf-8"))
        for name, digest in host["sources"][1]["source_sha256"].items():
            self.assertIn(name, tracked)
            source = git("show", f"{SOURCE}:{name}")
            source.check_returncode()
            self.assertEqual(hashlib.sha256(source.stdout).hexdigest(), digest)
