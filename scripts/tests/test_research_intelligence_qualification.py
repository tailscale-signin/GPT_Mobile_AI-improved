import copy
import sys
from pathlib import Path
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from qualify_research_intelligence import compare, load_cases


class ResearchComparisonTest(unittest.TestCase):
    def fixture(self):
        manifest, digest = load_cases()
        ids = [row['case_id'] for row in manifest['cases']]
        def rows(sha):
            return [dict(schema='gptmobile.recovery-trial.v1', source_sha=sha, corpus_sha256=digest,
                         campaign_id='synthetic-validation', model_hash='c'*64, route_hash='d'*64,
                         accepted_policy_hash='e'*64, observation_kind='HOST_FAULT_INJECTION',
                         case_id=case, completion='SUCCESS', attempt_count=1, recovery_count=0,
                         private_data_leaked=False, unsafe_duplicate_mutation=False, deadline_reset=False,
                         stale_owner_release=False, answer_persisted=True, side_effects_settled=True,
                         latency_ms=None, cost_usd=None) for case in ids]
        return rows('a'*40), rows('b'*40), dict(baseline_sha='a'*40, candidate_sha='b'*40,
                case_ids=ids, corpus_sha256=digest, observation_kind='HOST_FAULT_INJECTION')

    def test_host_success_never_implies_live_performance_or_zero_cost(self):
        before, after, kwargs = self.fixture()
        result = compare(before, after, **kwargs)
        self.assertTrue(result['comparison_valid'])
        self.assertFalse(result['performance_claim_permitted'])
        self.assertIsNone(result['paired_metrics']['cost_usd']['delta_total'])

    def test_changed_route_rejected_instead_of_confounded_improvement(self):
        before, after, kwargs = self.fixture()
        for row in after:
            row['route_hash'] = 'f'*64
        with self.assertRaisesRegex(ValueError, 'must match'):
            compare(before, after, **kwargs)

    def test_missing_denominator_and_duplicate_cases_rejected(self):
        before, after, kwargs = self.fixture()
        with self.assertRaisesRegex(ValueError, 'denominator'):
            compare(before, after[:-1], **kwargs)
        with self.assertRaisesRegex(ValueError, 'repeated case'):
            compare(before, after + [copy.deepcopy(after[0])], **kwargs)

    def test_unknown_usage_is_not_paired_with_another_case(self):
        before, after, kwargs = self.fixture()
        before[0]['cost_usd'] = 0.1
        after[1]['cost_usd'] = 0.01
        result = compare(before, after, **kwargs)
        self.assertEqual(0, result['paired_metrics']['cost_usd']['observed_pairs'])
        self.assertIsNone(result['paired_metrics']['cost_usd']['delta_total'])

    def test_false_success_and_unsafe_replay_invalidate_comparison(self):
        before, after, kwargs = self.fixture()
        after[0]['answer_persisted'] = False
        after[1]['deadline_reset'] = True
        result = compare(before, after, **kwargs)
        self.assertFalse(result['comparison_valid'])
        self.assertEqual(2, len(result['candidate']['invariant_violations']))


if __name__ == '__main__':
    unittest.main()
