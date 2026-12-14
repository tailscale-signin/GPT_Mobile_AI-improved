"""A combined scanner process must retain each independent fixture's assertions."""
import copy
import importlib.util
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("gitleaks_batch_controls", ROOT / "scripts/test_gitleaks_model_pin.py")
CONTROLS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CONTROLS)


class GitleaksControlBatchTest(unittest.TestCase):
    def setUp(self):
        self.cases = [
            {"name": "public", "path": "receipt.json", "expected": []},
            {"name": "changed", "path": "receipt.json", "expected": [("generic-api-key", 2)]},
        ]
        self.commits = {"public": "a" * 40, "changed": "b" * 40}
        self.findings = [{"Commit": "b" * 40, "RuleID": "generic-api-key", "File": "receipt.json",
                          "StartLine": 2, "Secret": "REDACTED", "Match": "field: REDACTED"}]

    def classify(self, findings=None, commits=None, exit_code=1):
        return CONTROLS.validate_batch_findings(
            self.cases, self.commits if commits is None else commits,
            self.findings if findings is None else findings, exit_code)

    def test_exact_negative_and_positive_commits_are_both_accounted_for(self):
        self.assertEqual([True, True], [item["passed"] for item in self.classify()])

    def test_suppressed_negative_or_finding_on_positive_commit_fails(self):
        self.assertFalse(all(item["passed"] for item in self.classify(findings=[])))
        moved = copy.deepcopy(self.findings)
        moved[0]["Commit"] = self.commits["public"]
        self.assertEqual([False, False], [item["passed"] for item in self.classify(findings=moved)])

    def test_wrong_rule_path_line_or_redaction_cannot_pass(self):
        for field, value in [("RuleID", "different-rule"), ("File", "different.json"),
                             ("StartLine", 3), ("Secret", "unredacted"), ("Match", "unredacted")]:
            with self.subTest(field=field):
                changed = copy.deepcopy(self.findings)
                changed[0][field] = value
                self.assertFalse(self.classify(findings=changed)[1]["passed"])

    def test_unrecognized_extra_finding_fails_the_entire_batch(self):
        changed = copy.deepcopy(self.findings)
        changed[0]["Commit"] = "c" * 40
        with self.assertRaisesRegex(ValueError, "unaccounted_finding"):
            self.classify(findings=self.findings + changed)

    def test_missing_or_shared_commit_cannot_merge_fixture_identities(self):
        for changed in [{"public": "a" * 40}, {"public": "a" * 40, "changed": "a" * 40}]:
            with self.subTest(commits=changed), self.assertRaisesRegex(ValueError, "batch_identity"):
                self.classify(commits=changed)

    def test_unexpected_scanner_success_or_error_fails_every_case(self):
        for code in [0, 2, 128]:
            with self.subTest(code=code):
                self.assertEqual([False, False], [item["passed"] for item in self.classify(exit_code=code)])


if __name__ == "__main__":
    unittest.main()
