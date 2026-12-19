"""Actual SQLite/HTTP control transitions; no remote write is simulated as proof."""
import copy
import json
import sqlite3
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

import test_gateway_v14_engineering as fixtures
from v14 import engineering_pause
from v14.engineering import EngineeringStore, public_job, record_verified_mutation_reconciliation
from v14.engineering_operations import EngineeringOperations
from v14.engineering_routes import install_engineering_routes
from v14.execution_binding import ExecutionBindingError
from v14.agent_runs import AgentRuns


class EngineeringPauseTests(unittest.TestCase):
    setUp = fixtures.DurableEngineeringTests.setUp
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def created(self, phase='PLAN', head=None):
        job = self.store.create('owner', self.request)
        if phase != 'PLAN' or head is not None:
            claimed, lease, _ = self.store.claim(job['id'])
            if head:
                claimed['data']['head_sha'] = head
            self.store.complete(claimed, lease, phase, {})
            job = self.store.get(job['id'])
        return job

    def pause(self, job):
        return engineering_pause.request(self.store, job['id'], job['principal'], job['revision'], job['data'].get('head_sha'))

    def resume(self, job, *, revision=None):
        return engineering_pause.resume(self.service, job['id'], job['principal'], job['revision'] if revision is None else revision,
                                        job['data'].get('head_sha'), job['_pause']['pause_id'])

    def authority(self, head='a' * 40):
        self.backend.identity = Mock(return_value={'id': 7})
        self.backend.root = Mock(return_value='/repos/owner/repo')
        self.backend.api = Mock(return_value={'permissions': {'push': True, 'pull': True}, 'archived': False})
        self.backend.ref = Mock(return_value=head)

    def lease(self, job):
        return tuple(self.store.read(lambda db: db.execute('SELECT revision,lease FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone()))

    def test_active_pause_preserves_owner_cas_and_retains_actual_result(self):
        created = self.created()
        job, lease, _ = self.store.claim(created['id'])
        pending = self.pause(created)
        self.assertEqual('REQUESTED', pending['_pause']['status'])
        self.assertEqual((job['revision'], lease), self.lease(job))
        self.store.assert_claim(job)
        job['data']['head_sha'] = 'a' * 40
        self.assertTrue(self.store.complete(job, lease, 'READ', {'actual': 'phase output'}))
        parked = self.store.get(job['id'])
        self.assertEqual('READ', parked['state'])
        self.assertEqual('PAUSED', parked['_pause']['status'])
        self.assertEqual('a' * 40, parked['_pause']['head_sha'])
        self.assertEqual(parked['revision'], parked['_pause']['confirmed_revision'])
        self.assertIsNone(self.store.claim(job['id']))
        self.assertEqual([], self.store.due())
        receipt = self.store.read(lambda db: db.execute('SELECT output_json FROM engineering_receipts WHERE job_id=? AND revision=?', (job['id'], job['revision'])).fetchone()[0])
        self.assertEqual({'actual': 'phase output'}, json.loads(receipt))

    def test_immediate_pause_is_durable_across_restart_and_duplicate_request(self):
        job = self.created('IMPLEMENT', 'a' * 40)
        paused = self.pause(job)
        self.assertEqual('PAUSED', paused['_pause']['status'])
        self.assertEqual(job['revision'], paused['revision'])
        reopened = EngineeringStore(self.runtime, lambda: self.time + 1)
        reopened.recover()
        self.assertEqual(paused, reopened.get(job['id']))
        duplicate = engineering_pause.request(reopened, job['id'], 'owner', job['revision'], 'a' * 40)
        self.assertEqual(paused, duplicate)
        self.assertEqual(1, reopened.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_pause_controls').fetchone()[0]))
        self.assertEqual([], reopened.due())

    def test_duplicate_pause_after_current_step_finished_does_not_start_new_cycle(self):
        initial = self.created()
        job, lease, _ = self.store.claim(initial['id'])
        self.pause(initial)
        job['data']['head_sha'] = 'b' * 40
        self.store.complete(job, lease, 'READ', {})
        first = self.store.get(initial['id'])
        self.assertEqual(first, self.pause(initial))
        self.assertEqual('PAUSED', first['_pause']['status'])

    def test_pause_and_new_claim_are_atomic(self):
        job = self.created()
        barrier = threading.Barrier(2)
        def pause():
            barrier.wait()
            return self.pause(job)
        def claim():
            barrier.wait()
            return self.store.claim(job['id'])
        with ThreadPoolExecutor(max_workers=2) as pool:
            left, right = pool.submit(pause), pool.submit(claim)
            pending, claimed = left.result(), right.result()
        if claimed:
            self.assertEqual('REQUESTED', pending['_pause']['status'])
            self.assertTrue(self.store.complete(claimed[0], claimed[1], 'READ', {}))
        self.assertEqual('PAUSED', self.store.get(job['id'])['_pause']['status'])
        self.assertIsNone(self.store.claim(job['id']))

    def test_resume_keeps_same_job_scope_deadline_budgets_and_does_not_reuse_approval(self):
        job = self.created('MERGE', 'a' * 40)
        self.store.tx(lambda db: db.execute("UPDATE engineering_jobs SET data=json_set(data,'$.approval',json(?)) WHERE id=?", (json.dumps({'principal': 'owner', 'head_sha': 'a' * 40}), job['id'])))
        paused = self.pause(self.store.get(job['id']))
        self.authority()
        resumed = self.resume(paused)
        self.assertEqual('CI', resumed['state'])
        self.assertIsNone(resumed['approval'])
        for key in ('id', 'request', 'deadline', 'steps', 'repairs', 'execution_binding'):
            self.assertEqual(paused[key], resumed[key])
        self.assertEqual(paused['revision'] + 1, resumed['revision'])
        self.assertEqual('RESUMED', resumed['_pause']['status'])
        self.assertEqual(resumed, self.resume(paused))
        self.assertEqual(1, self.backend.identity.call_count)
        self.assertEqual([], self.backend.calls)

    def test_resume_preserves_existing_input_and_merge_review_barriers(self):
        self.authority()
        for index, state in enumerate(('NEEDS_INPUT', 'MERGE_READY')):
            self.request['request_id'] = 'barrier-' + str(index)
            paused = self.pause(self.created(state, 'a' * 40))
            resumed = self.resume(paused)
            self.assertEqual(state, resumed['state'])
            self.assertIsNone(self.store.claim(resumed['id']))
            self.assertIsNone(resumed.get('approval'))

    def test_full_mode_resume_revalidates_without_completing_the_parked_merge_node(self):
        fixtures.DurableEngineeringTests.enable_full_batch(self)
        ready = fixtures.DurableEngineeringTests.ready(self)
        approved = self.service.approve(ready['id'], 'owner', ready['revision'], 7, 'a' * 40)
        paused = self.pause(approved)
        original = copy.deepcopy(paused['data']['integration_batch'])
        merge_node = original['nodes'][-1]
        self.authority()
        resumed = self.resume(paused)
        plan = resumed['data']['integration_batch']
        self.assertEqual('CI', resumed['state'])
        self.assertEqual('CI', plan['nodes'][-1]['phase'])
        self.assertEqual(merge_node['id'], plan['nodes'][-1]['revalidates'])
        self.assertEqual(merge_node['depends_on'], plan['nodes'][-1]['depends_on'])
        self.assertEqual('blocked', plan['nodes'][-2]['state'])
        self.assertIsNone(plan['nodes'][-2]['receipt_sha256'])
        self.assertEqual(original['nodes'][:-1], plan['nodes'][:-2])
        self.assertEqual(original['identity_digest'], plan['identity_digest'])
        for key in ('id', 'request', 'deadline', 'steps', 'repairs'):
            self.assertEqual(paused[key], resumed[key])
        self.service.tick(resumed['id'])
        fresh = self.store.get(resumed['id'])
        self.assertEqual('MERGE_READY', fresh['state'])
        self.assertEqual('MERGE_READY', public_job(fresh)['batch_progress']['current_phase'])
        self.assertNotEqual('reconcile_required', public_job(fresh)['batch_progress']['status'])
        self.assertNotIn('merge', self.backend.calls)
        self.service.approve(fresh['id'], 'owner', fresh['revision'], 7, 'a' * 40)
        self.service.tick(fresh['id'])
        self.assertEqual(1, self.backend.calls.count('merge'))
        self.assertEqual('VERIFY', self.store.get(fresh['id'])['state'])

    def test_keep_running_withdraws_only_intent_while_original_lease_is_active(self):
        created = self.created('IMPLEMENT', 'a' * 40)
        worker, lease, _ = self.store.claim(created['id'])
        pending = self.pause(created)
        before = self.store.read(lambda db: tuple(db.execute('SELECT state,revision,lease,data FROM engineering_jobs WHERE id=?', (created['id'],)).fetchone()))
        self.authority()
        withdrawn = self.resume(pending)
        after = self.store.read(lambda db: tuple(db.execute('SELECT state,revision,lease,data FROM engineering_jobs WHERE id=?', (created['id'],)).fetchone()))
        self.assertEqual(before, after)
        self.assertEqual('WITHDRAWN', withdrawn['_pause']['status'])
        self.assertEqual(withdrawn, self.resume(pending))
        self.store.assert_claim(worker)
        self.assertTrue(self.store.complete(worker, lease, 'REVIEW', {'candidate': 'actual output'}))
        self.assertEqual('WITHDRAWN', self.store.get(created['id'])['_pause']['status'])
        self.assertIn(created['id'], self.store.due())

    def test_new_pause_can_follow_withdrawal_at_same_revision_without_reusing_receipt(self):
        created = self.created('IMPLEMENT', 'a' * 40)
        worker, lease, _ = self.store.claim(created['id'])
        first = self.pause(created)
        self.authority()
        withdrawn = self.resume(first)
        second = engineering_pause.request(self.store, created['id'], 'owner', created['revision'], 'a' * 40, withdrawn['_pause']['pause_id'])
        self.assertNotEqual(first['_pause']['pause_id'], second['_pause']['pause_id'])
        self.assertEqual('REQUESTED', second['_pause']['status'])
        with self.assertRaises(ExecutionBindingError):
            self.resume(first)
        self.assertEqual(second, engineering_pause.request(self.store, created['id'], 'owner', created['revision'], 'a' * 40, withdrawn['_pause']['pause_id']))
        self.assertTrue(self.store.complete(worker, lease, 'REVIEW', {}))
        self.assertEqual('PAUSED', self.store.get(created['id'])['_pause']['status'])

    def test_checkpoint_winning_withdrawal_race_requires_fresh_explicit_resume(self):
        created = self.created('IMPLEMENT', 'a' * 40)
        worker, lease, _ = self.store.claim(created['id'])
        pending = self.pause(created)
        self.authority()
        self.backend.ref.side_effect = lambda *_: self.store.complete(worker, lease, 'REVIEW', {}) and 'a' * 40
        with self.assertRaises(ExecutionBindingError):
            self.resume(pending)
        saved = self.store.get(created['id'])
        self.assertEqual('PAUSED', saved['_pause']['status'])
        self.assertIsNone(self.store.claim(created['id']))

    def test_unknown_write_stays_fenced_after_keep_running_and_restart(self):
        created = self.created('COMMIT', 'a' * 40)
        original = self.add_operation(created)
        self.pause(created)
        self.backend.physical_operation_journal = True
        self.service.tick(created['id'])
        pending = self.store.get(created['id'])
        self.authority()
        withdrawn = self.resume(pending)
        self.assertEqual('WITHDRAWN', withdrawn['_pause']['status'])
        self.store.recover()
        with patch.object(self.backend, 'step') as step:
            self.service.tick(created['id'])
            step.assert_not_called()
        saved = self.store.get(created['id'])
        self.assertEqual(created['revision'], saved['data']['pause_unconfirmed_mutation']['revision'])
        self.assertEqual(original, self.store.read(lambda db: json.loads(db.execute('SELECT payload FROM engineering_operations').fetchone()[0])))

    def test_concurrent_resume_transitions_once_and_keeps_original_budget(self):
        paused = self.pause(self.created('READ', 'a' * 40))
        self.authority()
        barrier = threading.Barrier(2)
        self.backend.ref.side_effect = lambda *_: barrier.wait() is not None and 'a' * 40
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: self.resume(paused), range(2)))
        self.assertEqual(results[0], results[1])
        self.assertEqual(paused['revision'] + 1, results[0]['revision'])
        self.assertEqual(paused['deadline'], results[0]['deadline'])

    def test_resume_refuses_changed_source_revoked_authority_expired_deadline_and_binding(self):
        paused = self.pause(self.created('IMPLEMENT', 'a' * 40))
        self.authority('b' * 40)
        with self.assertRaisesRegex(ExecutionBindingError, 'source moved'):
            self.resume(paused)
        self.backend.ref.return_value = 'a' * 40
        self.service.authorized = lambda _: False
        with self.assertRaises(ExecutionBindingError):
            self.resume(paused)
        self.service.authorized = lambda _: True
        self.time = paused['deadline']
        with self.assertRaises(ExecutionBindingError):
            self.resume(paused)
        self.time = 1000
        with patch.object(self.service.bindings, 'validate', return_value=({'requested_model_id': 'other'}, None, None)):
            with self.assertRaises(ExecutionBindingError):
                self.resume(paused)
        self.assertEqual(paused, self.store.get(paused['id']))

    def test_source_fallback_only_for_unpublished_original_candidate(self):
        paused = self.pause(self.created('IMPLEMENT', 'a' * 40))
        self.authority()
        self.backend.ref.side_effect = [None, 'a' * 40]
        self.resume(paused)
        self.assertEqual(['feature/job', 'main'], [call.args[1] for call in self.backend.ref.call_args_list])

    def test_cancel_wins_while_pause_waits_and_old_worker_never_resurrects(self):
        created = self.created()
        job, lease, _ = self.store.claim(created['id'])
        pending = self.pause(created)
        self.assertEqual('REQUESTED', pending['_pause']['status'])
        cancelled = self.store.control(job['id'], 'owner', 'cancel', job['revision'])
        self.assertEqual('CANCELLING', cancelled['state'])
        self.assertFalse(self.store.complete(job, lease, 'READ', {}))
        final = self.store.get(job['id'])
        self.assertEqual('CANCELLED', final['state'])
        self.assertEqual('SUPERSEDED', public_job(final)['pause']['status'])
        self.authority()
        with self.assertRaises(ExecutionBindingError):
            self.resume(pending)

    def test_concurrent_cancel_during_resume_authority_check_blocks_transition(self):
        paused = self.pause(self.created('READ', 'a' * 40))
        self.authority()
        self.backend.ref.side_effect = lambda *_: self.store.control(paused['id'], 'owner', 'cancel', paused['revision']) and 'a' * 40
        with self.assertRaises(ExecutionBindingError):
            self.resume(paused)
        self.assertEqual('CANCELLED', self.store.get(paused['id'])['state'])

    def test_pause_cannot_be_bypassed_by_approval_or_workspace_actions(self):
        from v14.workspace_board import available_actions
        paused = self.pause(self.created('MERGE_READY', 'a' * 40))
        with self.assertRaises(ValueError):
            self.store.control(paused['id'], 'owner', 'approve', paused['revision'], {'principal': 'owner'})
        self.assertFalse(public_job(paused)['merge_ready'])
        self.assertEqual(['review_draft'], available_actions(paused))

    def add_operation(self, job, state='UNKNOWN_OUTCOME'):
        operation = dict(operation_id='operation_' + 'd' * 40, job_id=job['id'], revision=job['revision'],
                         binding_id=job['request']['execution_binding_id'], state=state, dispatched=True,
                         request_ref={'result_ref': 'original'}, method='PATCH', path='/repos/owner/repo/git/refs/heads/feature/job')
        def save(db):
            EngineeringOperations.schema(db)
            db.execute('INSERT INTO engineering_operations VALUES(?,?,?,?,?)', (operation['operation_id'], job['id'], job['revision'], state, json.dumps(operation)))
        self.store.tx(save)
        return operation

    def test_unknown_external_outcome_stays_pending_across_restart_and_is_never_replayed(self):
        job = self.created('COMMIT', 'a' * 40)
        operation = self.add_operation(job)
        pending = self.pause(job)
        self.assertEqual('EXTERNAL_OUTCOME_UNCONFIRMED', pending['_pause']['reason'])
        self.backend.physical_operation_journal = True
        self.store.recover()
        self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('REQUESTED', saved['_pause']['status'])
        self.assertEqual('COMMIT', saved['state'])
        self.assertEqual([], [call for call in self.backend.calls if not call.startswith('reconcile:')])
        self.assertEqual(operation, self.store.read(lambda db: json.loads(db.execute('SELECT payload FROM engineering_operations').fetchone()[0])))

    def test_verified_original_operation_can_finish_pending_pause_without_changing_receipt(self):
        job = self.created('COMMIT', 'a' * 40)
        operation = self.add_operation(job)
        self.pause(job)
        # The production host verifier owns reconciliation proof; an optimistic
        # UI acknowledgement alone never satisfies the quiescence predicate.
        def reconciled(current, phase):
            result = {'head_sha': 'b' * 40}
            record_verified_mutation_reconciliation(current, phase, result, operation=operation, result_ref={'result_ref': 'observed-read'})
            return result
        with patch.object(self.service, 'reconcile_mutation', side_effect=reconciled):
            self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('PAUSED', saved['_pause']['status'])
        self.assertEqual('OPEN_PR', saved['state'])
        self.assertEqual('b' * 40, saved['_pause']['head_sha'])
        self.assertEqual('UNKNOWN_OUTCOME', self.store.read(lambda db: db.execute('SELECT state FROM engineering_operations').fetchone()[0]))

    def test_legacy_unknown_write_survives_failed_observation_and_next_checkpoint(self):
        job = self.created('COMMIT', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        self.store.tx(lambda db: db.execute("UPDATE engineering_receipts SET status='DISPATCHING' WHERE job_id=? AND revision=?", (job['id'], job['revision'])))
        self.pause(job)
        self.store.recover()
        with patch.object(self.backend, 'reconcile', side_effect=ValueError('unavailable')):
            self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('REQUESTED', saved['_pause']['status'])
        self.assertEqual(job['revision'], saved['data']['pause_unconfirmed_mutation']['revision'])
        self.backend.recovered = {'head_sha': 'a' * 40}
        self.service.tick(job['id'])
        self.assertEqual('PAUSED', self.store.get(job['id'])['_pause']['status'])

    def test_active_legacy_write_failure_keeps_pause_pending_after_needs_input_checkpoint(self):
        created = self.created('COMMIT', 'a' * 40)
        def fail(job, phase):
            self.pause(self.store.get(job['id']))
            raise OSError('lost response')
        with patch.object(self.backend, 'step', side_effect=fail):
            self.service.tick(created['id'])
        saved = self.store.get(created['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('REQUESTED', saved['_pause']['status'])
        self.assertTrue(saved['data']['blocked_reason']['requires_reconciliation'])
        self.backend.recovered = {'head_sha': 'a' * 40}
        self.service.tick(created['id'])
        confirmed = self.store.get(created['id'])
        self.assertEqual('PAUSED', confirmed['_pause']['status'])
        self.assertEqual('NEEDS_INPUT', confirmed['state'])
        self.assertTrue(confirmed['data']['blocked_reason']['requires_reconciliation'])

    def add_agent(self, job, state='RUNNING', operation_state='CONFIRMED'):
        run = dict(run_id='ar_' + 'a' * 40, job_id=job['id'], principal='owner', request_id='agent', request_digest='digest',
                   state=state, operation_state=operation_state, next_at=0, deadline=999)
        def save(db):
            AgentRuns.schema(db)
            db.execute('INSERT INTO engineering_agent_runs VALUES(?,?,?,?,?,?)', (run['run_id'], job['id'], 'owner', 'agent', 'digest', json.dumps(run)))
        self.store.tx(save)
        return run

    def test_delegated_work_only_observed_and_never_cancelled_even_after_deadline(self):
        job = self.created('IMPLEMENT', 'a' * 40)
        run = self.add_agent(job)
        self.assertEqual('REQUESTED', self.pause(job)['_pause']['status'])
        def observe(current, value):
            self.service.agent_runs.save(current, value, state='COMPLETED')
        with patch.object(self.service.agent_runs, 'observe', side_effect=observe) as read, patch.object(self.service.agent_runs, 'cancel_one') as cancel, patch.object(self.backend, 'step') as step:
            self.service.tick(job['id'])
        self.assertEqual(1, read.call_count)
        cancel.assert_not_called()
        step.assert_not_called()
        self.assertEqual('PAUSED', self.store.get(job['id'])['_pause']['status'])

    def test_remote_continues_runtime_lost_and_unknown_agent_operations_are_not_quiescent(self):
        job = self.created('IMPLEMENT', 'a' * 40)
        run = self.add_agent(job, state='REMOTE_CONTINUES')
        pending = self.pause(job)
        self.assertEqual('REQUESTED', pending['_pause']['status'])
        for state in ('RUNTIME_LOST', 'OUTCOME_UNKNOWN', 'WAITING_FOR_INPUT'):
            run['state'] = state
            self.store.tx(lambda db: db.execute('UPDATE engineering_agent_runs SET payload=?', (json.dumps(run),)))
            self.assertIsNotNone(self.store.read(lambda db: engineering_pause.quiescence(db, job, pending['_pause'])))

    def test_dispatched_or_unknown_model_attempt_cannot_confirm_pause(self):
        for index, state in enumerate(('DISPATCHED', 'UNKNOWN_OUTCOME')):
            self.request['request_id'] = 'model-' + str(index)
            job = self.created('IMPLEMENT', 'a' * 40)
            self.store.tx(lambda db: db.execute('INSERT INTO engineering_model_attempts VALUES(?,?,?,?,?,?,?,?)',
                                               ('model-' + str(index), job['id'], job['request']['execution_binding_id'], job['revision'], state, 1, 200, '{}')))
            pending = self.pause(job)
            self.assertEqual('REQUESTED', pending['_pause']['status'])
            self.assertEqual('MODEL_OUTCOME_UNCONFIRMED', pending['_pause']['reason'])
            self.service.tick(job['id'])
            self.assertEqual('REQUESTED', self.store.get(job['id'])['_pause']['status'])

    def test_revocation_during_source_check_is_rechecked_in_resume_transaction(self):
        paused = self.pause(self.created('READ', 'a' * 40))
        self.authority()
        def revoke(*_):
            self.store.tx(lambda db: db.execute('UPDATE engineering_bindings SET revoked=1 WHERE id=?', (paused['request']['execution_binding_id'],)))
            return 'a' * 40
        self.backend.ref.side_effect = revoke
        with self.assertRaises(ExecutionBindingError):
            self.resume(paused)
        self.assertEqual('PAUSED', self.store.get(paused['id'])['_pause']['status'])

    def test_unconfirmed_workspace_integrations_and_workers_cannot_confirm_pause(self):
        job = self.created('IMPLEMENT', 'a' * 40)
        original = copy.deepcopy(job)
        for key, value in (('workspace_integrations', {'call': {'status': 'DISPATCH_PENDING'}}),
                           ('workspace_workers', {'worker': {'state': 'RECONCILIATION_REQUIRED'}})):
            job = copy.deepcopy(original)
            job['data'][key] = value
            self.assertEqual('WORKSPACE_OUTCOME_UNCONFIRMED', self.store.read(lambda db: engineering_pause.quiescence(db, job, {})))

    def test_unknown_workspace_command_is_retained_and_never_confirmed_as_paused(self):
        job = self.created('IMPLEMENT', 'a' * 40)
        self.store.tx(lambda db: db.execute(
            'INSERT INTO engineering_workspace_commands(job_id,principal,command_id,source_sha,revision,digest,action,payload_ref,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)',
            (job['id'], 'owner', 'uncertain-workspace', 'a' * 40, job['revision'], 'digest', 'integration_call', '{}', 'UNKNOWN', self.time, self.time)))
        pending = self.pause(job)
        self.assertEqual('WORKSPACE_OUTCOME_UNCONFIRMED', pending['_pause']['reason'])
        with patch.object(self.service.workspace_commands, 'process') as dispatch:
            self.service.tick(job['id'])
            dispatch.assert_not_called()
        self.assertEqual('REQUESTED', self.store.get(job['id'])['_pause']['status'])
        self.assertEqual('UNKNOWN', self.store.read(lambda db: db.execute('SELECT status FROM engineering_workspace_commands').fetchone()[0]))

    def test_agent_decisions_bind_original_ids_source_and_checkpoint_without_approval(self):
        from v14.engineering_decisions import projection
        job = self.created('IMPLEMENT', 'a' * 40)
        run = self.add_agent(job, state='WAITING_FOR_INPUT')
        run.update(source_sha='a' * 40, capabilities=['approve_plan'])
        self.store.tx(lambda db: db.execute('UPDATE engineering_agent_runs SET payload=?', (json.dumps(run),)))
        current = projection(self.store, job)
        self.assertEqual('COMPLETE', current['coverage'])
        self.assertEqual({'run_id': run['run_id'], 'kind': 'PLAN_REVIEW', 'state': 'WAITING_FOR_INPUT', 'source_sha': 'a' * 40}, current['decisions'][0])
        self.assertNotIn('approved', json.dumps(current))
        run['source_sha'] = 'b' * 40
        self.store.tx(lambda db: db.execute('UPDATE engineering_agent_runs SET payload=?', (json.dumps(run),)))
        self.assertEqual('SOURCE_REVIEW', projection(self.store, job)['decisions'][0]['kind'])
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET revision=revision+1 WHERE id=?', (job['id'],)))
        self.assertEqual('STALE', projection(self.store, job)['coverage'])
        self.assertEqual([], projection(self.store, job)['decisions'])

    def test_agent_decision_projection_reports_bounded_and_invalid_record_omissions(self):
        from v14.engineering_decisions import projection
        job = self.created('IMPLEMENT', 'a' * 40)
        original = self.add_agent(job, state='WAITING_FOR_INPUT')
        original.update(source_sha='a' * 40, job_id='foreign')
        self.store.tx(lambda db: db.execute('UPDATE engineering_agent_runs SET payload=?', (json.dumps(original),)))
        def seed(db):
            for index in range(1, 35):
                run = dict(original, job_id=job['id'], run_id='ar_' + f'{index:040x}', request_id='agent-' + str(index))
                db.execute('INSERT INTO engineering_agent_runs VALUES(?,?,?,?,?,?)', (run['run_id'], job['id'], 'owner', run['request_id'], 'digest', json.dumps(run)))
        self.store.tx(seed)
        view = projection(self.store, job)
        self.assertEqual('PARTIAL', view['coverage'])
        self.assertEqual((35, 32, 1, 31), (view['total_runs'], view['inspected_runs'], view['unavailable_runs'], len(view['decisions'])))
        self.assertEqual([], self.backend.calls)

    def test_authenticated_cold_history_does_not_manufacture_pending_agent_decisions(self):
        from v14.engineering_decisions import projection
        from v14.engineering_backup import backup
        from v14.engineering_cold_history import compact
        from v14.engineering_crypto import EngineeringCipher
        job = self.created('COMPLETED', 'a' * 40)
        before = projection(self.store, job)
        self.store.tx(lambda db: EngineeringCipher.key(db, create=True))
        database, archive = Path(self.temp.name) / 'jobs.db', Path(self.temp.name) / 'pause-cold.enc'
        backup(database, archive, 'cold controls test password')
        compact(archive, database, 'cold controls test password')
        inline = self.store.read(lambda db: json.loads(db.execute('SELECT data FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone()[0]))
        self.assertTrue(inline.get('cold_history_ref'))
        self.assertEqual({}, inline['data'])
        restored = self.store.get(job['id'])
        self.assertEqual('a' * 40, restored['data']['head_sha'])
        after = projection(self.store, restored)
        self.assertEqual(before, after)
        self.assertEqual('COMPLETE', after['coverage'])
        self.assertEqual([], after['decisions'])

    def test_terminal_pause_requires_observed_process_exit(self):
        job = self.created('IMPLEMENT', 'a' * 40)
        session = {'session_id': 'saved', 'container': 'c' * 64, 'identity': 'owned'}
        self.store.tx(lambda db: db.execute("UPDATE engineering_jobs SET data=json_set(data,'$.data.terminal_session',json(?)) WHERE id=?", (json.dumps(session), job['id'])))
        self.assertEqual('REQUESTED', self.pause(self.store.get(job['id']))['_pause']['status'])
        with patch('v14.workspace_terminal.observe_quiescence', return_value={'quiescent': False, 'active_count': 1}):
            self.service.tick(job['id'])
        self.assertEqual('REQUESTED', self.store.get(job['id'])['_pause']['status'])
        with patch('v14.workspace_terminal.observe_quiescence', return_value={'quiescent': True, 'active_count': 0}):
            self.service.tick(job['id'])
        self.assertEqual('PAUSED', self.store.get(job['id'])['_pause']['status'])

    def test_http_requires_explicit_action_owner_exact_revision_and_source(self):
        job = self.created('READ', 'a' * 40)
        app = FastAPI()
        @app.middleware('http')
        async def owner(request, call_next):
            request.state.principal = SimpleNamespace(id='owner', engineering_allowed=True)
            return await call_next(request)
        install_engineering_routes(app, self.service)
        base = '/gateway/engineering/jobs/' + job['id']
        headers = {'X-Gateway-Installation-ID': self.store.conversations.gateway_id(), 'X-Gateway-Principal-ID': 'owner'}
        with TestClient(app) as client:
            payload = {'revision': job['revision'], 'head_sha': job['data']['head_sha']}
            self.assertEqual(403, client.post(base + '/pause', json=payload, headers=headers).status_code)
            explicit = dict(headers, **{'X-Gateway-User-Action': 'pause-engineering-task'})
            rejected = client.post(base + '/pause', json=dict(payload, revision=job['revision'] + 1), headers=explicit)
            self.assertEqual(409, rejected.status_code)
            response = client.post(base + '/pause', json=payload, headers=explicit)
            self.assertEqual(200, response.status_code, response.text)
            self.assertEqual('PAUSED', response.json()['pause']['status'])
            self.authority()
            resumed = client.post(base + '/resume', json=dict(payload, pause_id=response.json()['pause']['pause_id']),
                                  headers=dict(headers, **{'X-Gateway-User-Action': 'resume-engineering-task'}))
            self.assertEqual(200, resumed.status_code, resumed.text)
            self.assertEqual('RESUMED', resumed.json()['pause']['status'])


if __name__ == '__main__':
    unittest.main()
