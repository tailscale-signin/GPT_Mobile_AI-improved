"""Production recovery grading must reopen the durable v2 evidence contract."""
import copy
import unittest
from types import SimpleNamespace

from v14.engineering import record_verified_mutation_reconciliation
from v14.engineering_acceptance import recovered_publication, journal_receipts


class RecoveryBenchmarkEvidenceTests(unittest.TestCase):
    def fixture(self):
        binding = 'bind_' + 'a' * 32
        job = {'id': 'job', 'revision': 7,
               'request': {'repository': 'owner/repo', 'branch': 'feature/work', 'base': 'main',
                           'execution_binding_id': binding},
               'data': {'head_sha': 'a' * 40}}
        operation = {'operation_id': 'operation_original', 'job_id': job['id'], 'revision': 7,
                     'binding_id': binding, 'dispatched': True, 'state': 'UNKNOWN_OUTCOME',
                     'method': 'PATCH', 'path': '/repos/owner/repo/git/refs/heads/feature%2Fwork',
                     'request_ref': {'result_ref': 'intent'}}
        recovered = {'head_sha': 'b' * 40}
        values = {'intent': {'method': operation['method'], 'path': operation['path'],
                             'body': {'sha': 'b' * 40, 'force': False}}, 'result': recovered}
        service = SimpleNamespace(artifacts=SimpleNamespace(json_value=lambda _job, ref: values[ref['result_ref']]),
                                  operations=SimpleNamespace(page=lambda *_: {'operations': [operation], 'has_more': False}))
        record_verified_mutation_reconciliation(job, 'COMMIT', recovered, operation=operation,
                                                result_ref={'result_ref': 'result'})
        job['data']['head_sha'] = 'b' * 40
        job['data']['admission'] = {'typed_acceptance_producers': [
            {'type': 'REMOTE_ACTION', 'requirement_id': 'published', 'name': 'publish_commit'}]}
        return service, job, operation, values

    def test_recovered_publication_is_shared_by_acceptance_and_recovery_grading(self):
        service, job, operation, _ = self.fixture()
        self.assertEqual('publish_commit', recovered_publication(service, job, operation)['action'])
        self.assertEqual('b' * 40, journal_receipts(service, job)[0]['target_sha'])
        # Later publication invalidates current acceptance, not historical recovery.
        job['data']['head_sha'] = 'c' * 40
        self.assertIsNotNone(recovered_publication(service, job, operation))
        self.assertEqual([], journal_receipts(service, job))

    def test_legacy_duplicate_foreign_and_corrupt_recovery_are_not_evidence(self):
        for kind in ('legacy', 'duplicate', 'foreign', 'wrong-binding', 'replayed', 'missing-result', 'changed-intent',
                     'changed-result', 'failed-operation', 'acknowledged-operation'):
            with self.subTest(kind=kind):
                service, job, operation, values = self.fixture()
                proof = job['data']['mutation_reconciliations'][0]
                if kind == 'legacy':
                    proof['schema'] = 'gateway.mutation-reconciliation.v1'
                elif kind == 'duplicate':
                    job['data']['mutation_reconciliations'].append(copy.deepcopy(proof))
                elif kind == 'foreign':
                    operation['job_id'] = 'other'
                elif kind == 'wrong-binding':
                    operation['binding_id'] = 'foreign'
                elif kind == 'replayed':
                    proof['replay_performed'] = True
                elif kind == 'missing-result':
                    values.pop('result')
                elif kind == 'changed-intent':
                    values['intent']['body']['force'] = True
                elif kind == 'changed-result':
                    values['result']['head_sha'] = 'c' * 40
                elif kind == 'failed-operation':
                    operation['state'] = 'FAILED'
                else:
                    operation['state'] = 'COMPLETED'
                self.assertIsNone(recovered_publication(service, job, operation))
                if kind != 'acknowledged-operation':
                    self.assertEqual([], journal_receipts(service, job))
