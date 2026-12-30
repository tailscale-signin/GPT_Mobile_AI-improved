import copy
import threading
from unittest import TestCase

import test_gateway_workspace_intelligence as fixture
from v14 import workspace_workers
from v14.engineering_workspace import act
from v14.workspace_intelligence import snapshot


class WorkerContractTests(TestCase):
    setUp = fixture.WorkspaceIntelligenceTests.setUp

    def declaration(self, name, path='src/a.py', **kwargs):
        return dict(worker_id=name, role='editor', objective='Inspect ' + name, budget=4, paths=[path], **kwargs)

    def read_receipt(self, path='src/a.py'):
        receipt = act(self.backend, self.job, dict(action='read', head_sha=self.job['data']['head_sha'], path=path))
        self.job['data'].setdefault('workspace_receipts', []).append(receipt)
        return receipt['receipt_sha256']

    def planner(self):
        for row, path in zip(self.job['request']['acceptance'], ['src/a.py', 'src/b.py']):
            row['paths'] = [path]
        self.job['request']['acceptance'][1]['depends_on'] = ['r1']
        paths = ['src/a.py', 'src/b.py']
        refs = [self.read_receipt(path) for path in paths]
        args = dict(worker_id='architect', role='planner', objective='Design the dependency change',
                    paths=paths, output_schema='IMPLEMENTATION_PLAN_V1', evidence_inputs=refs)
        items = [dict(id='second', requirement_ids=['r2'], paths=['src/b.py'], role='test worker'),
                 dict(id='first', requirement_ids=['r1'], paths=['src/a.py'], role='editor')]
        self.backend.model.return_value = dict(findings='Change the producer then test its consumer',
                                               sources=refs, items=items)
        return args

    def test_wave_prioritizes_dependency_unlocks_without_inventing_dispatch_authority(self):
        workspace_workers.admit(self.job, self.declaration('z-root'))
        workspace_workers.admit(self.job, self.declaration('a-independent', 'src/b.py'))
        workspace_workers.admit(self.job, self.declaration('child', 'src/b.py', depends_on=['z-root']))
        self.assertEqual('WAITING_FOR_WORKERS', workspace_workers.scheduling_state(self.job, 'child')['state'])
        self.assertEqual(['z-root', 'a-independent'], workspace_workers.dispatch_priority(self.job, ['a-independent', 'z-root']))
        self.job['data']['workspace_workers']['z-root']['state'] = 'COMPLETED'
        self.assertEqual('WAITING_FOR_RESOURCES', workspace_workers.scheduling_state(self.job, 'child')['state'])
        self.job['data']['workspace_workers']['a-independent']['state'] = 'COMPLETED'
        self.assertEqual('READY', workspace_workers.scheduling_state(self.job, 'child')['state'])
        self.backend.model.assert_not_called()

    def test_missing_worker_after_restore_blocks_dependents_and_keeps_unknown_write_lease(self):
        workspace_workers.admit(self.job, self.declaration('first'))
        workspace_workers.admit(self.job, self.declaration('dependent', 'src/b.py', depends_on=['first']))
        workspace_workers.admit(self.job, self.declaration('writer'))
        workers = self.job['data']['workspace_workers']
        del workers['first']
        self.assertEqual('DEPENDENCY_FAILED', workspace_workers.scheduling_state(self.job, 'dependent')['state'])
        failed = workspace_workers.advance(self.backend, self.job, {'worker_id': 'dependent'})
        self.assertEqual(['first'], failed['failed_dependencies'])
        waiting = workspace_workers.advance(self.backend, self.job, {'worker_id': 'writer'})
        self.assertEqual(['first'], waiting['waiting_for_resources'])
        self.assertEqual('RESERVED', workers['writer']['write_lease']['state'])
        self.backend.model.assert_not_called()

    def test_automatic_assignment_requires_unique_scope_and_is_not_retroactive(self):
        from v14.workspace_task_plan import act as plan_action
        from v14.engineering import command_journey_worker
        _, legacy = workspace_workers.admit(self.job, self.declaration('before'))
        items = [
            dict(id='pkg-a', requirement_ids=['r1'], role='editor', paths=['src/a.py']),
            dict(id='pkg-b', requirement_ids=['r2'], role='editor', paths=['src/b.py'])]
        plan_action(self.job, {'action': 'task_plan', 'items': items})
        name, worker = workspace_workers.admit(self.job, self.declaration('auto'))
        row = command_journey_worker(self.job, name, worker)
        self.assertEqual(('AUTOMATIC_EXACT_SCOPE', ['r1']), (row['assignment_origin'], row['requirement_ids']))
        self.assertEqual('UNASSIGNED', command_journey_worker(self.job, 'before', legacy)['assignment_state'])
        self.assertEqual('PENDING', self.job['data']['workspace_task_plan']['items'][0]['state'])
        self.job['data']['workspace_task_plan']['revision'] += 1
        self.assertEqual('STALE', command_journey_worker(self.job, name, worker)['assignment_state'])
        self.assertEqual(name, workspace_workers.admit(self.job, {'worker_id': name})[0])
        self.assertEqual([], command_journey_worker(self.job, name, worker)['requirement_ids'])
        ambiguous = copy.deepcopy(self.job)
        ambiguous['data'].pop('workspace_task_plan')
        plan_action(ambiguous, {'action': 'task_plan', 'items': items + [
            dict(id='also-a', requirement_ids=['r1'], role='editor', paths=['src/a.py'])]})
        name, worker = workspace_workers.admit(ambiguous, self.declaration('ambiguous'))
        self.assertEqual('UNASSIGNED', command_journey_worker(ambiguous, name, worker)['assignment_state'])
        self.backend.model.assert_not_called()

    def test_explicit_worker_assignment_is_revision_bound_and_never_completion_authority(self):
        from v14.workspace_task_plan import act as plan_action
        from v14.engineering import command_journey_worker
        plan_action(self.job, {'action': 'task_plan', 'items': [
            dict(id='pkg-a', requirement_ids=['r1'], role='editor', paths=['src/a.py']),
            dict(id='pkg-b', requirement_ids=['r2'], role='editor', paths=['src/b.py'])]})
        with self.assertRaises(ValueError):
            workspace_workers.admit(self.job, self.declaration('wrong', 'src/b.py', task_package_id='pkg-a'))
        name, worker = workspace_workers.admit(self.job, self.declaration('bound', task_package_id='pkg-a'))
        self.assertEqual(['r1'], command_journey_worker(self.job, name, worker)['requirement_ids'])
        self.assertEqual('CURRENT', command_journey_worker(self.job, name, worker)['assignment_state'])
        self.assertEqual('PENDING', self.job['data']['workspace_task_plan']['items'][0]['state'])
        with self.assertRaises(ValueError):
            workspace_workers.admit(self.job, {'worker_id': name, 'task_package_id': 'pkg-b'})
        self.backend.model.assert_not_called()
        self.job['data']['workspace_task_plan']['revision'] += 1
        self.assertEqual([], command_journey_worker(self.job, name, worker)['requirement_ids'])
        self.assertEqual('STALE', command_journey_worker(self.job, name, worker)['assignment_state'])
        with self.assertRaises(ValueError):
            workspace_workers.admit(self.job, {'worker_id': name})

    def test_planner_proposes_source_bound_dependencies_without_altering_parent(self):
        declaration = self.planner()
        row = workspace_workers.advance(self.backend, self.job, declaration)
        plan = row['plan_proposal']
        self.assertEqual(['first', 'second'], [item['id'] for item in plan['items']])
        self.assertEqual(['first'], plan['items'][1]['depends_on'])
        self.assertTrue(all(item['state'] == 'PENDING' for item in plan['items']))
        self.assertFalse(plan['completion_authority'] or plan['publication_authority'])
        self.assertEqual(['r1', 'r2'], [r['id'] for r in self.backend.model.call_args.args[2]['planning_criteria']])
        self.assertNotIn('check', row['permitted_tools'])
        self.assertNotIn('workspace_task_plan', self.job['data'])
        self.assertTrue(all('content' not in receipt for receipt in plan['sources']))
        self.assertEqual(plan, workspace_workers.advance(self.backend, copy.deepcopy(self.job),
                                                        {'worker_id': 'architect'})['plan_proposal'])
        self.assertEqual(1, self.backend.model.call_count)

    def test_planner_rejects_foreign_cyclic_stale_or_uncited_packages(self):
        declaration = self.planner()
        original = copy.deepcopy(self.backend.model.return_value)
        for case in ('cycle', 'missing', 'unknown', 'stale', 'invented', 'unread', 'wrong-path', 'authority'):
            with self.subTest(case=case):
                local = copy.deepcopy(self.job)
                proposal = copy.deepcopy(original)
                if case == 'cycle':
                    proposal['items'][1]['depends_on'] = ['second']
                elif case == 'missing':
                    proposal['items'].pop()
                elif case == 'unknown':
                    proposal['items'][0]['requirement_ids'] = ['r3']
                elif case == 'stale':
                    local['data']['tree']['src/a.py']['sha'] = 'd' * 40
                elif case == 'invented':
                    proposal['sources'][0] = 'd' * 64
                elif case == 'unread':
                    proposal['sources'].pop()
                elif case == 'wrong-path':
                    proposal['items'][0]['paths'] = ['src/a.py']
                else:
                    proposal['publication_authority'] = True
                self.backend.model.return_value = proposal
                with self.assertRaises(ValueError):
                    workspace_workers.advance(self.backend, local, declaration)
                self.assertNotIn('workspace_task_plan', local['data'])

    def test_planning_scope_rejects_incomplete_prerequisites_before_inference(self):
        declaration = self.planner()
        for change in (dict(role='editor'), dict(paths=[]), dict(paths=['src/b.py'], evidence_inputs=[])):
            with self.assertRaises(ValueError):
                workspace_workers.advance(self.backend, self.job, dict(declaration, **change))
        self.backend.model.assert_not_called()

    def test_overlapping_writer_waits_for_durable_resource_owner(self):
        self.backend.model.return_value = {'workspace_action': {'action': 'paths', 'head_sha': self.job['data']['head_sha']}}
        first = workspace_workers.advance(self.backend, self.job, self.declaration('first'))
        self.assertEqual('ACTIVE', first['write_lease']['state'])
        self.assertEqual(['src/a.py'], first['write_lease']['resources'])
        # Restoring this exact job retains resource ownership and call counters.
        self.job = copy.deepcopy(self.job)
        blocked = workspace_workers.advance(self.backend, self.job, self.declaration('second'))
        self.assertEqual(['first'], blocked['waiting_for_resources'])
        self.assertEqual(1, self.backend.model.call_count)
        self.backend.model.return_value = {'findings': 'Completed isolated work'}
        finished = workspace_workers.advance(self.backend, self.job, {'worker_id': 'first'})
        self.assertEqual('RELEASED', finished['write_lease']['state'])
        following = workspace_workers.advance(self.backend, self.job, {'worker_id': 'second'})
        self.assertEqual('COMPLETED', following['state'])
        self.assertNotEqual(first['write_lease']['lease_id'], following['write_lease']['lease_id'])

    def test_disjoint_writer_does_not_wait_and_unscoped_writer_conflicts(self):
        self.backend.model.return_value = {'workspace_action': {'action': 'paths', 'head_sha': self.job['data']['head_sha']}}
        workspace_workers.advance(self.backend, self.job, self.declaration('a'))
        result = workspace_workers.advance(self.backend, self.job, self.declaration('b', 'src/b.py'))
        self.assertEqual([], result['write_lease']['waits_for'])
        blocked = workspace_workers.advance(self.backend, self.job, dict(worker_id='all', role='editor', objective='All source'))
        self.assertEqual(['a', 'b'], blocked['waiting_for_resources'])
        self.assertEqual(['*'], blocked['write_lease']['resources'])

    def test_unknown_outcome_never_releases_write_ownership_for_a_replacement(self):
        self.backend.model.side_effect = TimeoutError('physical outcome unknown')
        with self.assertRaises(TimeoutError):
            workspace_workers.advance(self.backend, self.job, self.declaration('unknown'))
        self.backend.model.side_effect = None
        result = workspace_workers.advance(self.backend, self.job, self.declaration('replacement'))
        self.assertEqual(['unknown'], result['waiting_for_resources'])
        self.assertEqual('RECONCILIATION_REQUIRED', self.job['data']['workspace_workers']['unknown']['state'])
        self.assertEqual(1, self.backend.model.call_count)

    def test_cancelled_or_revised_parent_cannot_accept_a_late_child(self):
        cancelled = threading.Event()
        self.backend.cancellation = lambda _: cancelled
        def model(*_):
            cancelled.set()
            return {'findings': 'Obsolete completion'}
        self.backend.model.side_effect = model
        with self.assertRaises(InterruptedError):
            workspace_workers.advance(self.backend, self.job, self.declaration('cancelled'))
        worker = self.job['data']['workspace_workers']['cancelled']
        self.assertEqual('CANCELLED', worker['state'])
        self.assertNotIn('findings', worker)
        cancelled.clear()
        def revised(*_):
            self.job['request']['objective'] = 'New accepted objective'
            return {'findings': 'Old objective completion'}
        self.backend.model.side_effect = revised
        with self.assertRaises(InterruptedError):
            workspace_workers.advance(self.backend, self.job, self.declaration('revised'))
        self.assertNotIn('findings', self.job['data']['workspace_workers']['revised'])

    def test_cancelled_child_before_dispatch_retires_only_its_own_lease(self):
        cancelled = threading.Event()
        cancelled.set()
        self.backend.cancellation = lambda _: cancelled
        self.backend.model.return_value = {'findings': 'Must not be dispatched'}

        result = workspace_workers.advance(self.backend, self.job, self.declaration('cancelled'))

        self.assertEqual('CANCELLED', result['state'])
        self.assertEqual('RELEASED', result['write_lease']['state'])
        self.assertEqual(0, result['calls'])
        self.backend.model.assert_not_called()
        self.assertEqual('owner/repo', self.job['request']['repository'])
        self.assertNotIn('state', self.job)

    def test_named_cancellation_releases_only_selected_worker_and_survives_resume(self):
        workspace_workers.admit(self.job, self.declaration('left'))
        workspace_workers.admit(self.job, self.declaration('right', 'src/b.py'))
        right = copy.deepcopy(self.job['data']['workspace_workers']['right'])
        action = dict(action='worker_cancel', worker_id='left', head_sha=self.job['data']['head_sha'])
        result = act(self.backend, self.job, action)
        self.assertEqual(('CANCELLED', 'RELEASED', 0), (result['state'], result['write_lease']['state'], result['calls']))
        self.job = copy.deepcopy(self.job)
        self.assertEqual(result, act(self.backend, self.job, action))
        self.assertEqual('CANCELLED', workspace_workers.advance(self.backend, self.job, {'worker_id': 'left'})['state'])
        self.assertEqual(right, self.job['data']['workspace_workers']['right'])
        self.backend.model.assert_not_called()
        self.assertEqual('COMPLETED', workspace_workers.advance(self.backend, self.job, {'worker_id': 'right'})['state'])

    def test_cancelled_prerequisite_retires_dependent_leases_across_a_reversed_wave(self):
        workspace_workers.admit(self.job, self.declaration('root'))
        workspace_workers.admit(self.job, self.declaration('child', depends_on=['root']))
        workspace_workers.admit(self.job, self.declaration('leaf', depends_on=['child']))
        workspace_workers.cancel(self.backend, self.job, 'root')
        self.job = copy.deepcopy(self.job)
        result = workspace_workers.wave(self.backend, self.job, {'workers': [{'worker_id': 'leaf'}, {'worker_id': 'child'}]})
        for row in result['workers']:
            self.assertEqual('DEPENDENCY_FAILED', row['state'])
            self.assertEqual('RELEASED', row['write_lease']['state'])
        self.assertFalse(result['next_wave_required'])
        self.backend.model.assert_not_called()

    def test_named_cancellation_refuses_unknown_or_inflight_worker(self):
        action = dict(action='worker_cancel', worker_id='selected', head_sha=self.job['data']['head_sha'])
        with self.assertRaisesRegex(ValueError, 'existing worker'):
            act(self.backend, self.job, action)
        _, worker = workspace_workers.admit(self.job, self.declaration('selected'))
        for state in ('CALL_PENDING', 'RECONCILIATION_REQUIRED'):
            worker['state'] = state
            before = copy.deepcopy(worker)
            with self.assertRaisesRegex(ValueError, 'Reconcile'):
                act(self.backend, self.job, action)
            self.assertEqual(before, worker)
        self.backend.model.assert_not_called()

    def test_worker_contract_is_fixed_and_missing_inputs_reject_before_model(self):
        ref = self.read_receipt()
        self.backend.model.return_value = {'workspace_action': {'action': 'paths', 'head_sha': self.job['data']['head_sha']}}
        workspace_workers.advance(self.backend, self.job, self.declaration('bound', evidence_inputs=[ref]))
        for change in ({'output_schema': 'CLAIMS_V1'}, {'evidence_inputs': []}, {'stopping_condition': 'CITED_FINDINGS_OR_BUDGET'}):
            with self.assertRaises(ValueError):
                workspace_workers.advance(self.backend, self.job, dict(worker_id='bound', **change))
        self.backend.model.reset_mock()
        with self.assertRaises(ValueError):
            workspace_workers.advance(self.backend, self.job, dict(worker_id='unknown', role='reviewer', objective='Review', evidence_inputs=['f' * 64]))
        self.backend.model.assert_not_called()

    def test_evidence_input_projects_only_scoped_original_metadata(self):
        ref = self.read_receipt()
        workspace_workers.advance(self.backend, self.job, dict(worker_id='review', role='reviewer', objective='Review source', paths=['src/a.py'], evidence_inputs=[ref]))
        delivered = self.backend.model.call_args.args[2]['input_evidence'][0]
        self.assertEqual(ref, delivered['receipt_sha256'])
        self.assertEqual('src/a.py', delivered['path'])
        self.assertNotIn('content', delivered)
        self.backend.model.reset_mock()
        with self.assertRaisesRegex(ValueError, 'beyond the admitted file scope'):
            workspace_workers.advance(self.backend, self.job, dict(worker_id='other', role='reviewer', objective='Other source', paths=['src/b.py'], evidence_inputs=[ref]))
        self.backend.model.assert_not_called()

    def test_invalid_wave_evidence_cannot_dispatch_other_workers(self):
        with self.assertRaises(ValueError):
            workspace_workers.wave(self.backend, self.job, {'workers': [
                dict(worker_id='good', role='retrieval', objective='Read'),
                dict(worker_id='bad', role='reviewer', objective='Review', evidence_inputs=['f' * 64])]})
        self.backend.model.assert_not_called()
        self.assertNotIn('workspace_workers', self.job['data'])

    def test_structured_claims_require_observed_receipts_and_preserve_opposition(self):
        ref = self.read_receipt()
        self.backend.model.return_value = dict(findings='Supported', claims=[dict(id='behavior', claim='The behavior is correct', supports=[ref])])
        common = dict(role='reviewer', objective='Evaluate', paths=['src/a.py'], evidence_inputs=[ref],
                      output_schema='CLAIMS_V1', stopping_condition='CITED_FINDINGS_OR_BUDGET')
        workspace_workers.advance(self.backend, self.job, dict(worker_id='supporter', **common))
        self.backend.model.return_value = dict(findings='Opposing reading', claims=[dict(id='behavior', claim='The behavior is correct', refutes=[ref])])
        result = workspace_workers.wave(self.backend, self.job, {'workers': [dict(worker_id='opponent', **common)]})
        conflict = result['disagreements'][0]
        self.assertEqual('CONTESTED', conflict['state'])
        self.assertEqual('UNRESOLVED', conflict['resolution'])
        self.assertEqual('supporter', conflict['support'][0]['worker_id'])
        self.assertEqual('opponent', conflict['opposition'][0]['worker_id'])
        self.assertFalse(conflict['completion_authority'])
        self.assertEqual(result['disagreements'], snapshot(self.backend, self.job)['worker_disagreements'])

    def test_worker_private_observation_can_support_its_own_claim(self):
        self.backend.model.return_value = {'workspace_action': dict(action='read', path='src/a.py', head_sha=self.job['data']['head_sha'])}
        row = workspace_workers.advance(self.backend, self.job, dict(worker_id='reader', role='retrieval', objective='Read source', paths=['src/a.py'], output_schema='CLAIMS_V1', stopping_condition='CITED_FINDINGS_OR_BUDGET'))
        ref = row['last_receipt']
        self.backend.model.return_value = dict(findings='Observed source', claims=[dict(id='source', claim='The source declares a value', supports=[ref])])
        result = workspace_workers.advance(self.backend, self.job, {'worker_id': 'reader'})
        self.assertEqual('COMPLETED', result['state'])
        self.assertEqual('SUPPORT_REPORTED', result['claims'][0]['state'])
        self.assertFalse(result['claims'][0]['completion_authority'])

    def test_made_up_claim_reference_and_unbounded_or_uncited_output_fail(self):
        for name, result in (
            ('invented', dict(findings='Claim', claims=[dict(id='x', claim='Invented', supports=['f' * 64])])),
            ('uncited', dict(findings='Claim', claims=[dict(id='x', claim='Uncited')])),
            ('blank', dict(findings=' ', claims=[dict(id='x', claim='Blank')]))):
            self.backend.model.return_value = result
            with self.assertRaises(ValueError):
                workspace_workers.advance(self.backend, self.job, dict(worker_id=name, role='reviewer', objective='Review',
                    output_schema='CLAIMS_V1', stopping_condition='CITED_FINDINGS_OR_BUDGET'))
            self.assertEqual('ACTION_FAILED', self.job['data']['workspace_workers'][name]['state'])
            self.assertNotIn('claims', self.job['data']['workspace_workers'][name])
