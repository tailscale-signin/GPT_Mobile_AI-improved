"""Engine 21 tests with real SQLite journals and offline GitHub/model fixtures."""
import copy
import json
import unittest
from unittest.mock import Mock

import test_gateway_v14_engineering as fixtures
from v14 import engineering_intelligence as engine, engineering_pause
from v14.engineering import EngineeringStore, public_job
from v14.evidence import completion_gate
from v14.execution_binding import ExecutionBindingError, fingerprint


class Engine21Tests(unittest.TestCase):
    setUp = fixtures.DurableEngineeringTests.setUp
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def create(self, **overrides):
        return self.store.create('owner', dict(self.request, **overrides))

    def rewrite(self, job):
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?',
                                            (json.dumps(job), job['id'])))

    def writer(self):
        created = self.create()
        claimed, lease, _ = self.store.claim(created['id'])
        claimed['data'].update(execution_integrity='VERIFIED', head_sha='a' * 40)
        self.store.complete(claimed, lease, 'COMMIT', {})
        job, _, _ = self.store.claim(created['id'])
        record = self.service.operations.prepare(job, 'PATCH', '/repos/owner/repo/git/refs/heads/feature%2Fjob',
                                                 {'sha': 'b' * 40, 'force': False})
        return job, record

    def test_admission_anchor_and_checkpoint_match_after_restart_without_projecting_inputs(self):
        created = self.create()
        admission = self.store.ownership_history(created['id'], 'owner')['transitions'][0]['observation']
        self.assertEqual(created['intelligence_contract'], admission['intelligence_contract'])
        self.service.tick(created['id'])
        other = EngineeringStore(self.runtime, lambda: self.time + 1)
        other.recover()
        saved = other.get(created['id'])
        outcome = public_job(saved)['intelligence']
        self.assertEqual(1, saved['intelligence_checkpoint']['owner_epoch'])
        self.assertEqual(fingerprint(outcome['objectives']), saved['intelligence_checkpoint']['objectives_sha256'])
        self.assertEqual(1, saved['intelligence_checkpoint']['revision'])
        self.assertEqual('IN_PROGRESS', outcome['outcome'])
        self.assertTrue(outcome['observation_only'])
        self.assertFalse(outcome['grants_execution_authority'])
        for private in ('build-fix', 'owner/repo', 'Repair the build', 'test-profile', self.request['execution_binding_id']):
            self.assertNotIn(private, json.dumps(outcome))

    def test_changed_acceptance_deadline_or_unsupported_version_blocks_only_that_job(self):
        edits = [lambda j: j['request']['acceptance'][0].update(paths=['different']),
                 lambda j: j.update(deadline=j['deadline'] + 1),
                 lambda j: j['intelligence_contract'].update(schema='gateway.task.v9'),
                 lambda j: j.pop('intelligence_contract'),
                 lambda j: j['request'].update(branch='changed')]
        for index, edit in enumerate(edits):
            job = self.create(request_id='changed-' + str(index))
            edit(job)
            self.rewrite(job)
            self.service.tick(job['id'])
            saved = self.store.get(job['id'])
            self.assertEqual('NEEDS_INPUT', saved['state'])
            self.assertEqual('ENGINEERING_CHECKPOINT_CHANGED', saved['data']['blocked_reason']['code'])
            self.assertFalse(saved['data']['blocked_reason']['dispatched'])
        self.assertEqual([], self.backend.calls)
        self.service.tick(self.create(request_id='unaffected')['id'])
        self.assertEqual(['PLAN'], self.backend.calls)

    def test_unsupported_progress_is_retained_and_cannot_be_resumed(self):
        created = self.create()
        self.service.tick(created['id'])
        saved = self.store.get(created['id'])
        saved['intelligence_checkpoint'].update(schema='gateway.objectives.v99', future_field='retained')
        self.rewrite(saved)
        self.service.tick(saved['id'])
        blocked = self.store.get(saved['id'])
        self.assertEqual('NEEDS_INPUT', blocked['state'])
        self.assertEqual(saved['intelligence_checkpoint'], blocked['intelligence_checkpoint'])
        self.assertEqual(['PLAN'], self.backend.calls)

    def test_unknown_marker_fails_pause_resume_before_remote_reads(self):
        job = self.create()
        paused = engineering_pause.request(self.store, job['id'], 'owner', 0, None)
        job['intelligence_contract']['schema'] = 'future'
        self.rewrite(job)
        self.backend.identity = Mock()
        with self.assertRaises(ExecutionBindingError) as error:
            engineering_pause.resume(self.service, job['id'], 'owner', 0, None, paused['_pause']['pause_id'])
        self.assertEqual('ENGINEERING_CHECKPOINT_CHANGED', error.exception.code)
        self.backend.identity.assert_not_called()
        self.assertEqual('PAUSED', self.store.get(job['id'])['_pause']['status'])

    def test_physical_dispatch_wins_over_missing_phase_summary_and_499_is_unconfirmed(self):
        self.backend.physical_operation_journal = True
        worker, record = self.writer()
        self.service.operations.dispatch(worker, record)
        self.service.operations.finish(worker, record, {}, 499)
        self.assertEqual('UNKNOWN_OUTCOME', record['state'])
        self.store.tx(lambda db: db.execute('DELETE FROM engineering_receipts WHERE job_id=? AND revision=?',
                                            (worker['id'], worker['revision'])))
        self.store.recover()
        self.service.tick(worker['id'])
        self.assertEqual(['reconcile:COMMIT'], self.backend.calls)
        saved = self.store.get(worker['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('RECONCILIATION_REQUIRED', public_job(saved)['intelligence']['outcome'])
        self.assertFalse(saved['data']['blocked_reason']['request_replay_allowed'])
        self.assertEqual([record], self.service.operations.page(saved)['operations'])

    def test_restored_unanswered_model_post_never_replays_or_refunds_reservation(self):
        job, _, _ = self.store.claim(self.create()['id'])
        attempt = dict(attempt_id='attempt-a', state='DISPATCHED', dispatched=True, reserved_tokens=201,
                       binding_id=job['request']['execution_binding_id'], role='planner')
        self.store.record_model_attempt(job, attempt)
        self.store.recover()
        self.service.tick(job['id'])
        self.assertEqual([], self.backend.calls)
        saved = self.store.get(job['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('RECONCILIATION_REQUIRED', public_job(saved)['intelligence']['outcome'])
        self.assertEqual([attempt], self.store.model_attempts(job['id']))

    def test_live_timeout_with_uncertain_model_receipt_is_not_scheduled_as_a_safe_retry(self):
        created = self.create()
        def lost(job, phase):
            attempt = dict(attempt_id='attempt-timeout', state='DISPATCHED', dispatched=True, reserved_tokens=201,
                           binding_id=job['request']['execution_binding_id'], role='planner')
            self.store.record_model_attempt(job, attempt)
            self.store.record_model_attempt(job, dict(attempt, state='UNKNOWN_OUTCOME'))
            raise TimeoutError('private transport error')
        self.backend.step = Mock(side_effect=lost)
        self.service.tick(created['id'])
        self.service.tick(created['id'])
        saved = self.store.get(created['id'])
        self.backend.step.assert_called_once()
        self.assertNotIn('provider_wait', saved)
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('INFERENCE_OUTCOME', saved['data']['last_failure']['category'])
        self.assertEqual('RECONCILIATION_REQUIRED', public_job(saved)['intelligence']['outcome'])

    def test_binding_revocation_in_precheck_dispatch_gap_is_caught_in_writer(self):
        job, record = self.writer()
        original = self.service.validate_mutation
        def revoke_after_check(worker):
            original(worker)
            self.service.bindings.revoke(worker['principal'], record['binding_id'])
        self.service.validate_mutation = revoke_after_check
        with self.assertRaises(ExecutionBindingError) as error:
            self.service.operations.dispatch(job, record)
        self.assertEqual('EXECUTION_BINDING_UNAVAILABLE', error.exception.code)
        self.assertFalse(record['dispatched'])
        self.assertEqual('PREPARED', self.service.operations.page(job)['operations'][0]['state'])

    def test_durable_request_change_after_claim_prevents_dispatch_with_cached_input(self):
        job, record = self.writer()
        original = self.service.validate_mutation
        def change_after_check(worker):
            original(worker)
            changed = self.store.get(worker['id'])
            changed['request']['acceptance'][0].update(paths=['replaced'])
            self.rewrite(changed)
        self.service.validate_mutation = change_after_check
        with self.assertRaises(ExecutionBindingError) as error:
            self.service.operations.dispatch(job, record)
        self.assertEqual('ENGINEERING_CHECKPOINT_CHANGED', error.exception.code)
        self.assertFalse(record['dispatched'])

    def test_expired_execution_deadline_blocks_mutation_inside_dispatch(self):
        job, record = self.writer()
        self.time = job['deadline']
        with self.assertRaises(ExecutionBindingError) as error:
            self.service.operations.dispatch(job, record)
        self.assertEqual('EXECUTION_DEADLINE_EXPIRED', error.exception.code)
        self.assertFalse(record['dispatched'])

    def test_configuration_change_blocks_binding_even_without_explicit_revocation(self):
        job, record = self.writer()
        self.runtime.GATEWAY_INFERENCE_CONNECTION_ID = 'new-route'
        with self.assertRaises(ExecutionBindingError) as error:
            self.service.operations.dispatch(job, record)
        self.assertEqual('EXECUTION_CONFIGURATION_CHANGED', error.exception.code)
        self.assertFalse(record['dispatched'])

    def test_completed_criterion_requires_the_same_head_and_current_verdict(self):
        ready = fixtures.DurableEngineeringTests.ready(self)
        summary = public_job(ready)['intelligence']
        self.assertEqual('AWAITING_INPUT', summary['outcome'])
        self.assertEqual([{'index': 0, 'outcome': 'VERIFIED'}], summary['objectives'])
        self.service.approve(ready['id'], 'owner', ready['revision'], 7, 'a' * 40)
        self.service.tick(ready['id'])
        self.service.tick(ready['id'])
        final = self.store.get(ready['id'])
        self.assertEqual('VERIFIED', public_job(final)['intelligence']['outcome'])
        for edit in (lambda data: data.update(head_sha='0' * 40), lambda data: data['readiness'].update(base_sha='0' * 40),
                     lambda data: data.update(base_sha='0' * 40), lambda data: data.update(criterion_receipts={})):
            changed = copy.deepcopy(final)
            edit(changed['data'])
            observed = public_job(changed)['intelligence']
            self.assertEqual(0, observed['verified'])
            self.assertEqual('PARTIAL', observed['outcome'])
        final['data']['result'].update(merge_sha='0' * 40)
        self.assertEqual('PARTIAL', public_job(final)['intelligence']['outcome'])

    def test_missing_dependency_invalidates_transitive_results_without_erasing_other_criteria(self):
        rows = [dict(id=name, paths=['file'], checks=['tests'], depends_on=deps)
                for name, deps in [('third', ['second']), ('first', []), ('second', ['first']), ('other', [])]]
        job = self.create(acceptance=rows)
        job['data'].update(head_sha='a' * 40, pr=7)
        def receipt(key):
            return dict(requirement_id=key, receipt_id='receipt-' + key, source='HOST_VALIDATION',
                        trusted=True, name=key, kind='behavior_test', scope='behavior', status='PASSED',
                        repository='owner/repo', branch='feature/job', binding_id=self.request['execution_binding_id'],
                        head_sha='a' * 40)
        proofs = list(map(receipt, ('third', 'other', 'second')))
        result = completion_gate(job, self.backend.evidence, semantic_receipts=proofs)
        self.assertEqual(['other'], result['verified_requirements'])
        self.assertEqual('PREREQUISITE_UNVERIFIED', result['requirements'][0]['status'])
        self.assertEqual(['second'], result['requirements'][0]['missing_dependencies'])
        self.assertFalse(result['merge_ready'])
        self.assertTrue(completion_gate(job, self.backend.evidence, semantic_receipts=proofs + [receipt('first')])['passed'])

    def test_delivered_incomplete_read_is_partial_and_does_not_leak_content(self):
        job = self.create(task_scope='read')
        job['state'] = 'COMPLETED'
        job['data'].update(answer='private result', head_sha='b' * 40, scope_verification={
            'scope': 'read', 'head_sha': 'b' * 40, 'source_coverage_complete': False, 'delivered': True,
            'repository_mutations': 0, 'execution_integrity': 'VERIFIED'})
        self.assertEqual('PARTIAL', engine.objectives(job)['outcome'])
        job['data']['scope_verification']['source_coverage_complete'] = True
        self.assertEqual('VERIFIED', engine.objectives(job)['outcome'])
        self.assertNotIn('private result', json.dumps(engine.objectives(job)))


if __name__ == '__main__':
    unittest.main()
