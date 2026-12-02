"""Receipt membership and terminal checkpoint qualification for intelligence scoring."""
import copy
import unittest

from benchmarks.github_intelligence import criterion_evidence, terminal_completion_evidence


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


if __name__ == '__main__':
    unittest.main()
