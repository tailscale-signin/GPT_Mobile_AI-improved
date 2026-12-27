import unittest
from scripts.validation.github_issue_metrics import measured_cache, report_observed, verified_outcomes


class GitHubIssueMetricsTest(unittest.TestCase):
    def test_cache_is_weighted_reports_zero_and_omits_unknown(self):
        def sample(cached, total):
            return {"usageEvidenceJson": {"cached_input_tokens": cached, "input": {"selected": total}}}

        actual = [sample(0, 20), sample(80, 80)]
        self.assertEqual((2, .8), measured_cache(actual))
        self.assertEqual((1, 0.0), measured_cache(actual[:1]))
        self.assertEqual((2, None), measured_cache(actual + [{}]))
        self.assertEqual((0, None), measured_cache([sample(200, 100)]))

    def test_only_complete_bound_issue_contexts_count(self):
        scope = {"binding": "bound", "repository": "demo/app"}
        row = {**scope, "schema": "github.evidence.v1", "trusted": True, "success": True, "verification_eligible": True,
               "tool": "github_issue__selected", "arguments": {"action": "context", "issue_number": 3},
               "result": {"issue": {"number": 3, "body": "description"}}}
        self.assertEqual(3, report_observed(row, scope))
        for change in ({"binding": "other"}, {"success": False}, {"trusted": False}, {"verification_eligible": False},
                       {"result": {"issue": {"number": 3}}}, {"arguments": {"action": "list"}},
                       {"result": {"issue": {"number": 3, "body": "cut", "body_truncated": True}}},
                       {"result": {"issue": {"number": 3, "body": "text", "pull_request": {}}}}):
            self.assertIsNone(report_observed({**row, **change}, scope))

    def test_only_complete_same_issue_proof_counts_as_patched_and_tested(self):
        def row(number, stages):
            return {"issue_number": number, "issue_phases": [{"stage": s, "state": "PASS"} for s in stages]}

        cohort = {"binding": "a", "groups": [{"issue_number": i} for i in range(1, 4)]}
        final = {"binding": "a", "requirements": [
            row(1, ["CHANGE"]), row(2, ["TEST"]), row(3, ["CHANGE", "TEST", "CLOSURE"])]}
        self.assertEqual((1, 1), verified_outcomes(final, cohort))
        self.assertEqual((None, None), verified_outcomes({**final, "binding": "b"}, cohort))
        self.assertEqual((None, None), verified_outcomes({**final, "requirements": []}, cohort))
