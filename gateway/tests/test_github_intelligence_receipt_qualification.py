"""Receipt membership and terminal checkpoint qualification for intelligence scoring."""
import copy
import unittest

from benchmarks.github_intelligence import (
    CASE_CONTRACT_SCHEMA, EVIDENCE_POLICY, RUBRIC, criterion_evidence,
    score, terminal_completion_evidence,
)


class IntelligenceReceiptQualificationTest(unittest.TestCase):
    def job(self):
        head = 'a' * 40
        evidence_id = 'ev_' + 'b' * 24
        verdict_hash = 'c' * 64
        verdict = {'source_sha': head, 'status': 'BEHAVIOR_VERIFIED',
                   'receipt': {'receipt_id': 'ev_' + verdict_hash[:24], 'sha256': verdict_hash}}
        criterion = {'id': 'unfamiliar_bug', 'head_sha': head, 'status': 'BEHAVIOR_VERIFIED',
                     'receipt_ids': [evidence_id]}
        return {'id': 'job-1', 'state': 'COMPLETED', 'revision': 7, 'data': {
            'head_sha': head,
            'requirement_evidence_refs': [evidence_id],
            'criterion_receipts': {'unfamiliar_bug': copy.deepcopy(verdict)},
            'completion_verification': {'schema': 'github.completion.v2', 'head_sha': head,
                                        'requirements': [criterion],
                                        'criterion_receipts': {'unfamiliar_bug': copy.deepcopy(verdict)}},
            'final_report': {'job_id': 'job-1', 'status': 'COMPLETED', 'head_sha': head,
                             'terminal_receipt': {'schema': 'gateway.terminal-receipt.v1',
                                                  'job_id': 'job-1', 'checkpoint_revision': 7,
                                                  'status': 'COMPLETED', 'acceptance_verified': True,
                                                  'required_criteria': 1, 'verified_criteria': 1,
                                                  'remaining_criteria': 0}}}}

    def test_exact_retained_evidence_and_terminal_checkpoint_qualify(self):
        job = self.job()
        criterion = criterion_evidence(job, 'unfamiliar_bug')
        self.assertTrue(criterion)
        self.assertTrue(terminal_completion_evidence(job, criterion))

    def test_missing_foreign_duplicate_or_malformed_receipt_never_qualifies(self):
        for ids in ([], ['ev_' + 'd' * 24], ['ev_' + 'b' * 24] * 2, 'ev_' + 'b' * 24):
            with self.subTest(ids=ids):
                job = self.job()
                job['data']['completion_verification']['requirements'][0]['receipt_ids'] = ids
                self.assertEqual({}, criterion_evidence(job, 'unfamiliar_bug'))

    def test_stale_or_ambiguous_criterion_and_unretained_verdict_never_qualify(self):
        job = self.job()
        rows = job['data']['completion_verification']['requirements']
        rows.append(copy.deepcopy(rows[0]))
        self.assertEqual({}, criterion_evidence(job, 'unfamiliar_bug'))
        job = self.job()
        job['data']['criterion_receipts']['unfamiliar_bug']['source_sha'] = 'd' * 40
        self.assertEqual({}, criterion_evidence(job, 'unfamiliar_bug'))

    def test_terminal_success_requires_exact_checkpoint_and_all_criteria(self):
        for field, value in [('checkpoint_revision', 6), ('verified_criteria', 0),
                             ('remaining_criteria', 1), ('acceptance_verified', False),
                             ('job_id', 'foreign-job')]:
            with self.subTest(field=field):
                job = self.job()
                criterion = criterion_evidence(job, 'unfamiliar_bug')
                job['data']['final_report']['terminal_receipt'][field] = value
                self.assertFalse(terminal_completion_evidence(job, criterion))


class IntelligenceEvidencePolicyTest(unittest.TestCase):
    def report(self, modern=True):
        route = {'model': 'model', 'profile_uid': 'profile', 'profile_revision': 'revision',
                 'binding_id': 'binding', 'endpoint_identity': 'endpoint',
                 'base_sha': 'a' * 40, 'settings_digest': 'b' * 64}
        cases = {}
        for dimension, (_, scenarios) in RUBRIC.items():
            basis = ('TERMINAL_RECEIPT_BACKED' if dimension in {'task_completion', 'error_recovery'}
                     else 'TEST_BACKED' if dimension in {'code_correctness', 'context_retention'}
                     else 'SOURCE_BACKED' if dimension in {'repository_understanding', 'tool_efficiency'}
                     else 'RECEIPT_BACKED')
            for scenario in scenarios:
                row = cases.setdefault(scenario, {
                    'scenario': scenario, 'job_id': 'job-' + scenario, 'repository': 'owner/fixture',
                    'source_sha': route['base_sha'], 'selected_route_verified': True,
                    'measurement_complete': True, 'comparison_route': route,
                    'intelligence': {'caseContractSchema': CASE_CONTRACT_SCHEMA,
                                     'caseContract': 'c' * 64, 'measures': {}},
                })
                intelligence = row['intelligence']
                intelligence['measures'][dimension] = 1
                if modern:
                    intelligence['evidencePolicy'] = EVIDENCE_POLICY
                    intelligence.setdefault('evidenceQuality', {})[dimension] = basis
        return {'schema': 'gateway.production-qualification.v1', 'execution_scope': 'PRODUCTION_JOBS',
                'fixture_results_included': False, 'comparisonEligible': True,
                'expected_route': route, 'test_repository': 'owner/fixture', 'cases': list(cases.values())}

    def test_complete_modern_and_historical_reports_remain_distinct(self):
        modern = score(self.report())
        self.assertEqual(100, modern['pointsOutOf100'])
        self.assertTrue(modern['evidenceQualified'])
        legacy = score(self.report(modern=False))
        self.assertEqual(100, legacy['pointsOutOf100'])
        self.assertFalse(legacy['evidenceQualified'])
        self.assertTrue(all(row['evidenceBacked'] == 0 for row in legacy['dimensions'].values()))

    def test_evidence_basis_must_match_dimension_and_value(self):
        report = self.report()
        row = next(row for row in report['cases'] if row['scenario'] == 'unfamiliar_bug')['intelligence']
        row['evidenceQuality']['task_completion'] = 'OBSERVED_FAILURE'
        row['evidenceQuality']['code_correctness'] = 'SOURCE_BACKED'
        result = score(report)
        self.assertFalse(result['evidenceQualified'])
        self.assertIsNone(result['pointsOutOf100'])
        self.assertIsNone(result['dimensions']['task_completion']['points'])
        self.assertIsNone(result['dimensions']['code_correctness']['points'])
        row['measures']['task_completion'] = 0
        self.assertIsNotNone(score(report)['dimensions']['task_completion']['points'])

    def test_partial_upgrade_cannot_fall_back_to_legacy_by_dimension(self):
        report = self.report(modern=False)
        row = report['cases'][0]['intelligence']
        row['evidencePolicy'] = EVIDENCE_POLICY
        row['evidenceQuality'] = {}
        result = score(report)
        self.assertFalse(result['evidenceQualified'])
        self.assertIsNone(result['pointsOutOf100'])
        self.assertTrue(all(row['points'] is None for row in result['dimensions'].values()))


if __name__ == '__main__':
    unittest.main()
