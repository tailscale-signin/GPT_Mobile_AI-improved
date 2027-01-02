"""End-to-end job checkpoints plus deterministic Ultra assignment and memory regressions."""
import copy
import json
import threading
import unittest
from unittest.mock import patch

import test_gateway_v14_engineering_backend as transport
import test_gateway_v14_engineering as durable
import test_gateway_v14_engineering_memory as history
import test_gateway_workspace_intelligence as workspace
from v14 import engineering_team as team, workspace_workers
from v14.engineering import EngineeringStore, command_journey_worker, public_job, validate_request
from v14.engineering_specialists import investigate


class AgentWorkflowTests(unittest.TestCase):
    setUp = durable.DurableEngineeringTests.setUp
    tearDown = durable.DurableEngineeringTests.tearDown

    def test_durable_restart_and_no_approval_from_agent_reports(self):
        self.request['engineering_team_protocol'] = 1
        job = durable.DurableEngineeringTests.ready(self)
        reopened = EngineeringStore(self.runtime, lambda: self.time).get(job['id'], 'owner')
        self.assertEqual(job, reopened)
        view = public_job(reopened)
        members = {item['role']: item for item in view['engineering_agents']}
        self.assertEqual('REPORTED', members['builder']['state'])
        self.assertEqual(['builder'], members['reviewer']['handoffs'])
        self.assertIn('verifier', members)
        self.assertNotIn('merge', self.backend.calls)
        self.assertIsNone(self.store.get(job['id'], 'other'))
        self.assertNotIn('new', json.dumps(members))

    def test_live_status_requires_dispatched_attempt_current_owner_and_revision(self):
        self.request['engineering_team_protocol'] = 1
        job = self.store.create('owner', self.request)
        claimed, lease, _ = self.store.claim(job['id'])
        self.store.complete(claimed, lease, 'REVIEW', {'head_sha': 'a' * 40})
        claimed, lease, _ = self.store.claim(job['id'])
        claimed['data']['head_sha'] = 'a' * 40
        def dispatch(epoch):
            payload = json.dumps(dict(role='design reviewer', owner_epoch=epoch, lease_id=lease))
            self.store.tx(lambda db: db.execute('INSERT OR REPLACE INTO engineering_model_attempts VALUES(?,?,?,?,?,?,?,?)',
                ('dispatch', job['id'], self.request['execution_binding_id'], claimed['revision'], 'DISPATCHED', 1, 10, payload)))
        dispatch(claimed['_owner_epoch'])
        active = team.live(self.store, claimed, [])
        self.assertEqual(['designer'], [row['role'] for row in active])
        team.record(claimed, 'design reviewer', 'designer', 'FAILED', event='layout', index=1)
        retry = team.live(self.store, claimed, team.public(claimed))[0]
        self.assertEqual(('DISPATCHED', ['FAILED'], 1), (retry['state'], retry['recent_states'], retry['index']))
        self.assertEqual([], team.live(self.store, dict(claimed, revision=0), []))
        dispatch(claimed['_owner_epoch'] - 1)
        self.assertEqual([], team.live(self.store, claimed, []))

    def test_legacy_and_unknown_versions(self):
        for value in [True, False, 0, '1', 2, None]:
            with self.assertRaises(ValueError):
                validate_request(dict(self.request, engineering_team_protocol=value))
        job = durable.DurableEngineeringTests.ready(self)
        self.assertNotIn('engineering_agents', public_job(job))
        self.assertNotIn('engineering_team', job['data'])
        self.assertEqual({}, team.primary_brief(job, 'planner'))


class TeamTests(unittest.TestCase):
    setUp = workspace.WorkspaceIntelligenceTests.setUp

    def ultra(self):
        self.job['request'].update(engineering_team_protocol=1, execution_mode='full', objective='Repair scroll jank and UI themes')
        self.job['data'].update(actor_id=44, permission_revision='permission', base_sha='b' * 40)
        self.backend.save_specialists = lambda job, value: job['data'].update(specialists=copy.deepcopy(value))
        return self.job

    def test_compaction_preserves_assignment_and_worker_limits_or_declines_dispatch(self):
        from v14.inference_budget import fit_engineering_payload
        from v14.execution_binding import ExecutionBindingError
        job = self.ultra()
        caps = dict(context_tokens=8192, max_output_tokens=2048, limits_verified=True)
        def count(p):
            return len(p['messages'][-1]['content'].encode()), 'CONSERVATIVE_UTF8_BOUND'
        for name, role in {**team.SPECIALISTS, 'lead': 'lead', 'builder': 'builder',
                           'verifier': 'verifier', 'reviewer': 'reviewer'}.items():
            with self.subTest(instance=name):
                team.record(job, name, role, 'FAILED', event=name, refs=['a' * 40], index=1)
                keep = dict(engineering_assignment=team.brief(job, name, role),
                            permitted_tools=['read'], scope_paths=['src/a.py'], remaining_calls=1,
                            synthesis_requested=True, format_repair=False, output_schema='FINDINGS_V1')
                evidence = dict(diff=['x' * 20000] * 5, workspace_receipts=[{'status': 'FAILED'}], **keep)
                original = json.dumps(dict(objective='repair', evidence=evidence))
                payload = dict(messages=[dict(role='user', content=original)], max_tokens=512)
                fitted, budget, receipt = fit_engineering_payload(payload, caps, count)
                visible = json.loads(fitted['messages'][-1]['content'])['evidence']
                self.assertTrue(receipt['omissions'])
                self.assertEqual(keep, {k: visible.get(k) for k in keep})
                self.assertEqual(evidence['workspace_receipts'], visible['workspace_receipts'])
                self.assertEqual(original, payload['messages'][-1]['content'])
                self.assertEqual(512, budget['output_tokens'])
                self.assertGreaterEqual(budget['remaining_tokens'], 0)
        keep['engineering_assignment']['goal'] = 'v' * 20000
        evidence = dict(diff=['x' * 20000] * 5, **keep)
        payload['messages'][-1]['content'] = json.dumps(dict(evidence=evidence))
        with self.assertRaises(ExecutionBindingError) as error:
            fit_engineering_payload(payload, caps, count)
        self.assertEqual('EXECUTION_CONTEXT_EXHAUSTED', error.exception.code)

    def test_remaining_dependencies_take_priority_beyond_first_eight_and_only_at_this_head(self):
        job = self.ultra()
        rows = [dict(id=str(i), paths=['src/a.py']) for i in range(12)]
        rows[8]['depends_on'] = ['10']
        rows[10]['depends_on'] = ['11']
        job['request']['acceptance'] = rows
        job['data']['completion_verification'] = dict(schema='github.completion.v2', head_sha=job['data']['head_sha'],
            remaining_requirements=['8', '9', '10', '11', 'foreign'], deferred_requirements=['9'])
        for role in ['lead', 'builder', 'verifier', 'test']:
            self.assertEqual(['11', '10', '8', '9'], team.targets(job, role))
        job['data']['changes'] = [dict(path='src/a.py', content='candidate')]
        self.assertEqual(['11', '10', '8', '9'], team.targets(job, 'reviewer'))
        job['data']['completion_verification']['head_sha'] = 'd' * 40
        self.assertEqual([str(i) for i in range(8)], team.targets(job, 'lead'))
        job['data']['completion_verification'].update(head_sha=job['data']['head_sha'], remaining_requirements=[])
        self.assertEqual([], team.targets(job, 'lead'))

    def test_a_new_attempt_never_promotes_prior_memory_back_into_current_evidence(self):
        job = self.ultra()
        team.record(job, 'lead', 'lead', 'FAILED', refs=['d' * 40], event='old', index=1)
        job['data']['engineering_team']['lead']['state'] = 'PRIOR'
        self.assertFalse(team.brief(job, 'lead', 'lead')['personal_memory'])
        team.record(job, 'lead', 'lead', 'WORKING', event='new')
        self.assertEqual([dict(state='WORKING', references=[])], team.brief(job, 'lead', 'lead')['personal_memory'])

    def test_each_fixed_reviewer_has_a_separate_goal_and_three_steps(self):
        job = self.ultra()
        names = ['reviewer', 'regression reviewer', 'patch reviewer']
        assignments = [team.brief(job, name, 'reviewer') for name in names]
        self.assertEqual(3, len({item['goal'] for item in assignments}))
        self.assertEqual(9, len({step for item in assignments for step in item['tasks']}))
        for name in names:
            team.record(job, name, 'reviewer', 'WORKING')
        self.assertEqual([None, 'regression', 'patch'], [row.get('review_focus') for row in team.public(job)])
        with patch.dict(team.REVIEW_TASKS, patch=team.ROLES['reviewer']):
            self.assertTrue(all(row['state'] == 'STALE' for row in team.public(job)))

    def test_only_actual_host_observations_are_eligible_for_future_agent_memory(self):
        job = self.ultra()
        tree = job['data']['tree']
        self.assertNotEqual(tree['src/a.py']['sha'], tree['src/b.py']['sha'])
        self.backend.model.side_effect = [
            dict(workspace_action=dict(action='read', path='src/a.py', head_sha=job['data']['head_sha'])),
            dict(findings=['also see b'], paths=['src/b.py'])]
        [result] = investigate(self.backend, job, [dict(role='patch reviewer', evidence={})])
        self.assertIn('src/b.py', result['paths'])
        note = team.brief(job, 'patch reviewer', 'reviewer')
        self.assertEqual([tree['src/a.py']['sha']], note['personal_memory'][0]['references'])
        self.assertEqual(['src/a.py'], note['observed_paths_to_recheck'])

    def test_every_instance_resumes_only_its_own_goal_steps_evidence_and_recovery(self):
        job = self.ultra()
        agents = {**team.SPECIALISTS, **{r: r for r in ('lead', 'builder', 'reviewer', 'verifier')}}
        self.assertEqual(12, len(agents))
        self.assertEqual(set(team.ROLES), set(agents.values()))
        self.assertEqual(10, len({goal for goal, *_ in team.ROLES.values()}))
        refs = {name: '%040x' % i for i, name in enumerate(agents, start=1)}
        for name, role in agents.items():
            team.record(job, name, role, 'FAILED', refs=[refs[name]], event=name, index=1)
        restored = json.loads(json.dumps(job))
        for name, role in agents.items():
            with self.subTest(instance=name):
                goal, *tasks = team.assignment_for(name, role)
                self.assertEqual(3, len(set(tasks)))
                assignment = team.brief(restored, name, role, inputs=[name])
                self.assertEqual((goal, tasks, tasks[1]), tuple(assignment[k] for k in ('goal', 'tasks', 'next_task')))
                self.assertEqual([dict(state='FAILED', references=[refs[name]])], assignment['personal_memory'])
                self.assertFalse(assignment['handoffs'])
                self.assertIn('recovery', assignment)
                team.record(restored, name, role, 'REPORTED', event='finished', index=3)
                self.assertNotIn('recovery', team.brief(restored, name, role))
        for row in team.public(restored):
            self.assertEqual(['FAILED', 'REPORTED'], row['recent_states'])
            self.assertEqual(3, row['index'])
        restored['data']['head_sha'] = 'e' * 40
        for name, role in agents.items():
            assignment = team.brief(restored, name, role)
            self.assertEqual(team.assignment_for(name, role)[1], assignment['next_task'])
            self.assertEqual([], assignment['personal_memory'])
            self.assertIn('refresh', assignment)
        self.assertTrue(all(not row['recent_states'] and not row['index'] for row in team.public(restored)))

    def test_retry_keeps_cursor_and_an_unfunded_retry_never_returns_a_cached_failure(self):
        job = self.ultra()
        tasks = [dict(role='design reviewer', evidence={})]
        self.backend.model.return_value = {'workspace_action': {'action': 'write'}}
        self.assertEqual('ACTION_REJECTED', investigate(self.backend, job, tasks)[0]['status'])
        self.backend.team_capacity = lambda job: 0
        self.assertEqual([], investigate(self.backend, job, tasks))
        self.backend.team_capacity = lambda job: 1
        self.backend.model.return_value = {'findings': [], 'paths': []}
        self.assertEqual('COMPLETED', investigate(self.backend, job, tasks)[0]['status'])
        assignment = self.backend.model.call_args.args[-1]['engineering_assignment']
        self.assertEqual(assignment['tasks'][1], assignment['next_task'])
        self.assertIn('recovery', assignment)

    def test_candidate_replaced_during_dispatch_cannot_be_saved_as_current(self):
        job = self.ultra()
        job['data']['changes'] = [dict(path='ui/Theme.kt', content='first')]
        def race(*args):
            job['data']['changes'][0]['content'] = 'second'
            return {'findings': [], 'paths': []}
        self.backend.model.side_effect = race
        with self.assertRaises(InterruptedError):
            investigate(self.backend, job, [dict(role='design reviewer', evidence={})])
        self.assertFalse(team.public(job))
        self.assertNotIn('specialists', job['data'])

    def test_stale_handoffs_and_unresolved_verification_never_report_success(self):
        job = self.ultra()
        data = job['data']
        team.record(job, 'builder', 'builder', 'REPORTED', event='edit')
        team.record(job, 'lead', 'lead', 'WORKING', inputs=['builder'], event='plan')
        self.assertEqual(['builder'], team.public(job)[1]['handoffs'])
        data['changes'] = [dict(path='new', content='changed')]
        self.assertEqual([], team.public(job)[1]['handoffs'])
        for attr in ('remaining_requirements', 'deferred_requirements', 'failures'):
            data['completion_verification'] = {'passed': True, 'head_sha': data['head_sha'], attr: ['one']}
            team.observe(job, 'CI', 'CI', dict(head_sha=data['head_sha'], checks_passed=True))
            self.assertNotEqual('REPORTED', data['engineering_team']['verifier']['state'])

    def test_worker_card_tracks_the_dispatched_and_next_step_on_a_short_budget(self):
        job = self.ultra()
        _, worker = workspace_workers.admit(job, dict(worker_id='one', objective='Inspect', role='reviewer', budget=2))
        worker['personal_memory'] = [dict(failed=False)]
        worker['calls'] = 1
        brief = team.worker_brief(job, 'one', worker)
        for state, calls in [('ACTIVE', 1), ('CALL_PENDING', 2)]:
            worker.update(state=state, calls=calls)
            card = command_journey_worker(job, 'one', worker)
            self.assertEqual(brief['next_task'], brief['tasks'][card['agent_record']['index']])
        worker['state'] = 'COMPLETED'
        self.assertEqual(3, team.worker_summary(worker)['index'])

    def test_replaced_task_plan_hides_the_notebook_even_when_the_head_is_unchanged(self):
        job = self.ultra()
        _, worker = workspace_workers.admit(job, dict(worker_id='one', objective='Inspect', role='reviewer', budget=2))
        self.assertIn('agent_record', command_journey_worker(job, 'one', worker))
        worker['task_assignment'] = {'package_id': 'removed'}
        for state in ('ACTIVE', 'CALL_PENDING', 'COMPLETED'):
            worker['state'] = state
            card = command_journey_worker(job, 'one', worker)
            self.assertEqual('STALE', card['assignment_state'])
            self.assertNotIn('agent_record', card)

    def test_same_role_separate_goals_memory_and_capped_tasks(self):
        job = self.ultra()
        for name, path in [('one', 'src/a.py'), ('two', 'src/b.py')]:
            self.backend.model.return_value = {'workspace_action': {'action': 'read', 'head_sha': 'a' * 40, 'path': path}}
            workspace_workers.advance(self.backend, job, dict(worker_id=name, objective='Inspect ' + path, role='reviewer', paths=[path], budget=3))
        self.backend.model.return_value = {'findings': 'Reviewed source'}
        for name in ('one', 'two'):
            workspace_workers.advance(self.backend, job, dict(worker_id=name))
            local, _, packet = self.backend.model.call_args.args
            assignment = packet['engineering_assignment']
            worker = job['data']['workspace_workers'][name]
            self.assertEqual(assignment['goal'], worker['objective'])
            self.assertEqual([worker['last_receipt']], [r['reference'] for r in assignment['personal_memory']])
            self.assertEqual(3, len(assignment['tasks']))
            self.assertNotIn('engineering_team', local['data'])
            self.assertEqual('ADVISORY_ONLY', assignment['authority'])
        self.assertNotEqual(*[r['last_receipt'] for r in job['data']['workspace_workers'].values()])

    def test_assignment_isolated_from_peer_and_only_fresh_reuse(self):
        job = self.ultra()
        job['data']['workspace_receipts'] = [{'unrelated': 'never disclose'}]
        seen = []
        def model(local, role, evidence):
            self.assertNotIn('never disclose', json.dumps(evidence))
            self.assertNotIn('engineering_team', local['data'])
            self.assertNotIn('specialists', local['data'])
            self.assertTrue(local['_workspace_scoped_worker'])
            seen.append((role, evidence['engineering_assignment']))
            return {'findings': ['private suggestion'], 'paths': ['src/a.py']}
        self.backend.model.side_effect = model
        roles = team.extra_reviews(job, {'status': 'FAILED'})
        self.assertEqual(['CI debugger', 'design reviewer', 'performance reviewer'], [pair[0] for pair in roles])
        tasks = [dict(role=role, evidence={'focus': focus}) for role, focus in roles]
        investigate(self.backend, job, tasks)
        investigate(self.backend, job, tasks)
        self.assertEqual(3, len(seen))
        self.assertEqual(3, len(set(r['goal'] for _, r in seen)))
        self.assertNotIn('private suggestion', json.dumps(team.public(job)))
        job['data']['changes'] = [{'path': 'src/a.py', 'content': 'changed'}]
        self.assertTrue(all(row['state'] == 'STALE' for row in team.public(job)))
        investigate(self.backend, job, tasks)
        self.assertEqual(6, len(seen))
        self.assertTrue(all('refresh' in brief and not brief['personal_memory'] for _, brief in seen[3:]))
        job['data']['permission_revision'] = 'other'
        self.assertEqual([], team.public(job))

    def test_failure_steers_the_builder_without_verifying_the_patch(self):
        job = self.ultra()
        job['data']['changes'] = [{'path': 'src/a.py', 'content': 'candidate'}]
        for i in range(10):
            team.observe(job, 'REVIEW', 'IMPLEMENT', {'review': {'approved': False, 'issues': [str(i)]}})
        brief = team.primary_brief(job, 'coding agent')['engineering_assignment']
        self.assertIn('recovery', brief)
        self.assertEqual([{'from': 'reviewer', 'state': 'REJECTED'}], brief['handoffs'])
        self.assertEqual(6, team.public(job)[0]['observations'])
        self.assertFalse(brief['personal_memory'])
        self.assertNotIn('completion_verification', job['data'])
        job['data']['base_sha'] = 'd' * 40
        self.assertFalse(team.primary_brief(job, 'coding agent')['engineering_assignment']['handoffs'])

    def test_prioritize_the_failure_when_only_one_specialist_fits(self):
        job = self.ultra()
        self.backend.team_capacity = lambda job: 1
        self.backend.model.return_value = {'findings': [], 'paths': []}
        tasks = [dict(role=role, evidence={}) for role in ('performance reviewer', 'CI debugger', 'design reviewer')]
        selected = investigate(self.backend, job, tasks)
        self.assertEqual(['CI debugger'], [result['role'] for result in selected])
        self.backend.team_capacity = lambda job: 0
        self.assertEqual(selected, investigate(self.backend, job, tasks))
        self.assertEqual(1, self.backend.model.call_count)

    def test_multiple_changed_paths_route_the_correct_acceptance_ids(self):
        job = self.ultra()
        paths = ['layout/main.xml', 'src/cache.py']
        job['data']['changes'] = [dict(path=path) for path in paths]
        for path, criterion in zip(paths, job['request']['acceptance']):
            criterion['paths'] = [path]
        self.assertEqual(['r1'], team.targets(job, 'designer'))
        self.assertEqual(['r2'], team.targets(job, 'performance'))
        self.assertEqual(['r1', 'r2'], team.targets(job, 'lead'))
        job['request']['objective'] = 'Repair the build'
        self.assertEqual(['design reviewer', 'performance reviewer'], [r for r, _ in team.extra_reviews(job, {})])
        job['data']['changes'] = [dict(path='src/build.py')]
        self.assertFalse(team.extra_reviews(job, {}))

    def test_cancel_before_accept_and_role_filter(self):
        job = self.ultra()
        job['request']['specialist_roles'] = ['design reviewer']
        token = threading.Event()
        self.backend.cancellation = lambda job: token
        def model(local, role, evidence):
            self.assertEqual('design reviewer', role)
            token.set()
            return {'findings': [], 'paths': []}
        self.backend.model.side_effect = model
        with self.assertRaises(InterruptedError):
            investigate(self.backend, job, [dict(role=r, evidence={}) for r, _ in team.extra_reviews(job, {})])
        self.assertNotIn('specialists', job['data'])
        self.assertFalse(team.public(job))

    def test_serialized_selected_route_and_repeated_read_suppression(self):
        job = self.ultra()
        job['request']['execution_binding_id'] = 'bound'
        self.backend.model.return_value = dict(workspace_action=dict(action='read', path='src/a.py', head_sha='a' * 40))
        import v14.engineering_specialists as specialists
        with patch.object(specialists, 'act', wraps=specialists.act) as read:
            result = investigate(self.backend, job, [dict(role='design reviewer', evidence={})])
            self.assertEqual(1, read.call_count)
            self.assertEqual('LIMIT_REACHED', result[0]['status'])
            self.assertEqual(3, self.backend.model.call_count)
        self.assertEqual(1, team.public(job)[0]['failures'])


class TransportTests(unittest.TestCase):
    setUp = transport.EngineeringBackendTests.setUp
    api = transport.EngineeringBackendTests.api

    def test_primary_review_sees_the_live_failure_and_design_checks_without_batch_calls(self):
        from v14.batch import digest
        job, backend = self.job, self.backend
        job['state'] = 'REVIEW'
        job['request'].update(engineering_team_protocol=1, objective='Polish settings')
        job['data'].update(permission_revision=digest({'pull': True, 'push': True}),
                           files={}, tree={}, plan={}, changes=[dict(path='ui/Card.kt', content='adjust')],
                           local_validation={'status': 'PASSED'})
        seen = []
        def execute(local, role, payload, cancellation):
            body = json.loads(payload['messages'][-1]['content'])
            seen.append((role, body['evidence']['engineering_assignment']))
            return dict(choices=[dict(finish_reason='stop', message=dict(content='{"approved":true,"issues":[]}'))])
        backend.model_executor = execute
        for mode in ('standard', 'smart'):
            job['request']['execution_mode'] = mode
            for status in ('FAILED', 'PASSED'):
                backend.model(job, 'selected-model reviewer', {'validation': {'status': status}, 'diff': ['patch']})
                role, assignment = seen[-1]
                self.assertEqual('selected-model reviewer', role)
                checks = ' '.join(assignment['additional_checks'])
                self.assertEqual(status == 'FAILED', 'first observed failure' in checks)
                self.assertIn('RTL', checks)
                self.assertIn('AMOLED', checks)
                self.assertEqual('ADVISORY_ONLY', assignment['authority'])
        self.assertEqual(4, len(seen))

    def test_review_uses_real_dispatch_and_local_failure_overrules_model_approval(self):
        from v14.batch import digest
        job, backend = self.job, self.backend
        job['state'] = 'REVIEW'
        job['request'].update(engineering_team_protocol=1, execution_mode='full', objective='Repair theme rendering')
        job['data'].update(base_sha='b' * 40, permission_revision=digest({'pull': True, 'push': True}),
                           files={}, tree={}, plan={}, changes=[dict(path='ui/Render.kt', content='adjust')])
        backend.save_specialists = lambda job, value: job['data'].update(specialists=value)
        api = backend.api
        backend.api = lambda path, **kwargs: {'tree': {'sha': 'c' * 40}} if '/git/commits/' in path else api(path, **kwargs)
        backend.job_token = lambda job: 'fixture'
        seen = {}
        def execute(local, role, payload, cancellation):
            body = json.loads(payload['messages'][-1]['content'])
            seen[role] = body['evidence']['engineering_assignment']
            if role == 'selected-model reviewer':
                content = '{"approved":true,"issues":[]}'
            else:
                self.assertEqual('EXPLICIT_WORKER_READS', body['historical_memory']['scope'])
                self.assertFalse(body['historical_memory']['records'])
                content = '{"findings":[],"paths":[]}'
            return dict(choices=[dict(finish_reason='stop', message=dict(content=content))])
        backend.model_executor = execute
        with patch('v14.engineering_source.prepare_source', return_value={}), patch(
                'v14.engineering_backend.validate_checkout', return_value={'status': 'FAILED', 'reason': 'regression'}):
            output = backend.step(job, 'REVIEW')
        self.assertEqual(7, len(seen))
        self.assertEqual('designer', seen['design reviewer']['role'])
        self.assertEqual('doctor', seen['CI debugger']['role'])
        self.assertEqual(7, len({assignment['instance'] for assignment in seen.values()}))
        self.assertFalse(output['review']['approved'])
        self.assertIn('Pre-publication validation: regression', output['review']['issues'])


class VerifiedMemoryTests(unittest.TestCase):
    setUp = history.EngineeringMemoryTests.setUp
    tearDown = history.EngineeringMemoryTests.tearDown

    def test_only_verified_unchanged_blobs_recalled_for_original_agent(self):
        job = self.job
        job['request'].update(engineering_team_protocol=1, base='main')
        job['data'].update(permission_revision='revision', tree={'file.kt': {'sha': 'b' * 40}})
        role = 'source explorer'
        team.record(job, role, 'scout', 'REPORTED', event='source', refs=['b' * 40])
        other = copy.deepcopy(dict(job, id='next'))
        ci = dict(checks_passed=True, head_sha='a' * 40)
        team.capture_lessons(self.memory, job, ci)
        self.assertFalse(self.memory.orientation(other, role))
        job['data']['completion_verification'] = dict(passed=True, head_sha='a' * 40)
        contradictory = dict(ci, checks_failed=True)
        team.observe(job, 'CI', 'CI', contradictory)
        verifier = job['data']['engineering_team']['verifier']
        self.assertEqual(('FAILED', 1), (verifier['state'], verifier['index']))
        team.capture_lessons(self.memory, job, contradictory)
        self.assertFalse(self.memory.orientation(other, role))
        team.capture_lessons(self.memory, job, ci)
        self.assertEqual(['file.kt'], self.memory.orientation(other, role))
        self.assertFalse(self.memory.orientation(other, 'security reviewer'))
        self.assertFalse(self.memory.recall(other, 'file')['records'])
        self.assertFalse(self.memory.orientation(dict(other, principal='other'), role))
        for change in [dict(memory_mode='SESSION_ONLY'), dict(branch='different'), dict(model='new')]:
            self.assertFalse(self.memory.orientation(dict(other, request=dict(other['request'], **change)), role))
        other['data']['tree']['file.kt']['sha'] = 'c' * 40
        self.assertFalse(self.memory.orientation(other, role))


    def test_never_promote_a_stale_patch_or_non_source_reference(self):
        job = self.job
        job['request'].update(engineering_team_protocol=1, base='main')
        job['data'].update(permission_revision='revision', tree={'file.kt': {'sha': 'b' * 40}},
                           completion_verification=dict(passed=True, head_sha='a' * 40))
        team.record(job, 'design reviewer', 'designer', 'REPORTED', event='design', refs=['b' * 40])
        team.record(job, 'lead', 'lead', 'REPORTED', event='plan', refs=['c' * 40])
        job['data']['changes'] = [dict(path='file.kt', content='replacement')]
        with patch.object(self.memory, 'remember') as remember:
            team.capture_lessons(self.memory, job, dict(checks_passed=True, head_sha='a' * 40))
            remember.assert_not_called()
