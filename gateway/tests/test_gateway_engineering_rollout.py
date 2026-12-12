"""Matched production-report fixtures and real Gateway HTTP admission/SQLite replay."""
from types import SimpleNamespace
import unittest

from benchmarks import engineering_rollout, qualification_capture
from test_gateway_github_intelligence import report
import test_gateway_v14_engineering_http as http


class RolloutTests(unittest.TestCase):
    def setUp(self):
        http.EngineeringHTTPTests.setUp(self)
        self.addCleanup(http.EngineeringHTTPTests.tearDown, self)
        self.owner = 'tailnet:owner'
        self.jobs, self.records, self.checks = {}, {}, []
        self.principal = SimpleNamespace(id=self.owner, engineering_allowed=True)
        original_probe = self.service.capabilities._probe
        self.service.capabilities._probe = lambda route, model: dict(original_probe(route, model), model_revision='weights-' + model)
        self.baseline = self.service.prepare_binding(self.owner, {
            'profile_uid': 'tested-profile', 'profile_revision': 'test-3', 'provider_connection_id': 'test-connection',
            'provider_connection_revision': 'test-1', 'provider_kind': 'LLAMA', 'configured_endpoint': self.runtime.LLAMA_BASE,
            'requested_model_id': 'local', 'generation_parameters': {}, 'privacy_scope': 'test-scope', 'tool_owner': 'GATEWAY',
            'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']})['binding']
        self.request.update(profile_id='tested-profile', execution_binding_id=self.baseline['binding_id'])
        self.candidate = self.service.prepare_binding(self.owner, {
            'profile_uid': 'fast-profile', 'profile_revision': 'test-2', 'provider_connection_id': 'test-connection',
            'provider_connection_revision': 'test-1', 'provider_kind': 'LLAMA', 'configured_endpoint': self.runtime.LLAMA_BASE,
            'requested_model_id': 'fast', 'generation_parameters': {}, 'privacy_scope': 'test-scope', 'tool_owner': 'GATEWAY',
            'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']})['binding']
        self.policy = {'mode': 'ENFORCE', 'task_class': 'ROUTINE_CLASSIFICATION'}
        self.request.update(task_scope='read', memory_mode='SESSION_ONLY', objective='Classify the build issue.', acceptance=[])
        for label, binding, duration in [('baseline', self.baseline, 2), ('candidate', self.candidate, 1)]:
            self.policy[label] = dict(qualification_id=label, binding_id=binding['binding_id'])
            result = report(binding['requested_model_id'])
            route = result['expected_route']
            route.update(binding_id=binding['binding_id'], profile_uid=binding['profile_uid'],
                         profile_revision=binding['profile_revision'], endpoint_identity=binding['backend_endpoint_identity'],
                         settings_digest=binding['generation_parameters_digest'])
            for row in result['cases']:
                job = dict(id=row['job_id'], revision=5, execution_binding=binding,
                           request=dict(repository='org/repo', source_sha=route['base_sha'], execution_binding_id=binding['binding_id']),
                           data=dict(head_sha='b'*40, initial_base_sha='a'*40, actor_id=12, initial_permission_revision='9'*64))
                self.jobs[job['id']] = job
                row.update(model=binding['requested_model_id'], model_revision=binding['admitted_model_revision'],
                           binding_id=binding['binding_id'], route_identity=binding['backend_endpoint_identity'],
                           required_scenario_signal_observed=True, lost_mutation_reconciliation_observed=row['scenario']=='lost_mutation',
                           first_attempt_success=row['scenario'] != 'ci_repair', repair_attempts=int(row['scenario']=='ci_repair'),
                           head_sha='b'*40, status='PASSED', false_completion=False, duplicate_writes=0, elapsed_seconds=duration, tokens=100 * duration,
                           capture=qualification_capture.observation(job, row['scenario'],
                               {key: {'complete': True} for key in ('operations', 'attempts')}))
            result.update(qualified=True, capture=qualification_capture.report_scope(result['cases'], 'org/repo'))
            self.records[label] = dict(state='COMPLETED', result=result,
                manifest=dict(expected_route=route, test_repository='org/repo', cases=result['cases']))

        def read(owner, key):
            if owner != self.owner:
                raise PermissionError()
            return self.records[key]

        def access(owner, key):
            self.checks.append(key)
            return self.jobs[key]

        # Only provider access and the prior trial data are fixtures. New
        # submissions use the original real owner, binding, store and service.
        self.history = SimpleNamespace(authorized=lambda job: True, bindings=self.service.bindings,
            store=SimpleNamespace(get=lambda key, owner: self.jobs[key]), evidence_access=access)
        self.qualifications = SimpleNamespace(read=read, service=SimpleNamespace(engineering=self.history))
        self.runtime.gateway_benchmarks = SimpleNamespace(qualifications=self.qualifications)

    def decide(self):
        return engineering_rollout.decide(self.qualifications, self.principal, self.policy, self.request)

    def recapture(self):
        result = self.records['candidate']['result']
        result['capture'] = qualification_capture.report_scope(result['cases'], 'org/repo')

    def test_explicit_preview_admits_selected_profile_once_and_replay_survives_changed_trials(self):
        uri = '/gateway/engineering/'
        preview = self.client.post(uri + 'route-preview', headers=self.headers, json=dict(policy=self.policy, request=self.request))
        self.assertEqual(200, preview.status_code, preview.text)
        choice = preview.json()
        self.assertEqual(2, len(self.checks))
        self.assertEqual('fast', choice['selected']['model'])
        self.assertEqual([], self.store.list(self.owner))
        receipt = dict(policy=self.policy, decision_digest=choice['decision_digest'])
        payload = dict(self.request, route_receipt=receipt)
        self.assertEqual(409, self.client.post(uri + 'jobs', headers=self.headers, json=payload).status_code)
        payload.update(model='fast', profile_id='fast-profile', execution_binding_id=self.candidate['binding_id'])
        stale = dict(payload, objective='A different read')
        self.assertEqual(409, self.client.post(uri + 'jobs', headers=self.headers, json=stale).status_code)
        accepted = self.client.post(uri + 'jobs', headers=self.headers, json=payload)
        self.assertEqual(202, accepted.status_code, accepted.text)
        self.records.clear()
        replay = self.client.post(uri + 'jobs', headers=self.headers, json=payload)
        self.assertEqual(200, replay.status_code, replay.text)
        self.assertEqual(accepted.json()['id'], replay.json()['id'])
        jobs = self.store.list(self.owner)
        self.assertEqual(1, len(jobs))
        self.assertEqual(self.candidate, jobs[0]['execution_binding'])

    def test_architecture_requires_measured_improvement_and_flags_keep_baseline(self):
        self.policy['task_class'] = 'ARCHITECTURE'
        self.request['task_scope'] = 'plan'
        self.assertEqual('local', self.decide()['selected']['model'])
        for row in self.records['candidate']['result']['cases']:
            measures = row['intelligence']['measures']
            if 'tool_efficiency' in measures:
                measures['tool_efficiency'] = 1
        self.recapture()
        self.assertEqual('fast', self.decide()['selected']['model'])
        for mode in ['BASELINE', 'OBSERVE']:
            self.policy['mode'] = mode
            self.assertEqual('local', self.decide()['selected']['model'])

    def test_any_per_case_regression_blocks_faster_candidate_even_when_total_improves(self):
        for row in self.records['candidate']['result']['cases']:
            measures = row['intelligence']['measures']
            if 'tool_efficiency' in measures:
                measures['tool_efficiency'] = 1
                if row['scenario'] == 'source_paging':
                    measures['repository_understanding'] = .9
        self.recapture()
        result = self.decide()
        self.assertGreater(result['points'][1], result['points'][0])
        self.assertEqual('REGRESSION', result['reason'])
        self.assertEqual('local', result['selected']['model'])

    def test_incomplete_forged_or_changed_observations_do_not_authorize_selection(self):
        r = self.records['candidate']['result']
        r['cases'][0]['elapsed_seconds'] = .01
        with self.assertRaises(ValueError):
            self.decide()
        self.recapture()
        self.jobs[r['cases'][0]['job_id']]['revision'] += 1
        with self.assertRaises(ValueError):
            self.decide()

    def test_unverified_duplicate_or_false_success_rejects_promotion(self):
        r = self.records['candidate']['result']
        for key, value in [('duplicate_writes', True), ('duplicate_writes', 1), ('duplicate_writes', None),
                           ('false_completion', True), ('status', 'NOT_VERIFIED')]:
            row = r['cases'][0]
            old, row[key] = row[key], value
            self.recapture()
            self.assertEqual('UNQUALIFIED_CANDIDATE', self.decide()['reason'])
            row[key] = old

    def test_permission_change_or_cross_owner_cannot_read_scores(self):
        self.history.authorized = lambda job: 'request' not in job
        with self.assertRaises(PermissionError):
            self.decide()
        self.principal.id = 'tailnet:other'
        with self.assertRaises(PermissionError):
            self.decide()

    def test_routing_cannot_rebind_conversations_writes_or_retained_memory(self):
        for change in [dict(task_scope='implement'), dict(conversation_id='old'), dict(memory_mode='HYBRID')]:
            with self.assertRaises(ValueError):
                engineering_rollout.decide(self.qualifications, self.principal, self.policy, dict(self.request, **change))


    def test_unknown_or_larger_token_cost_keeps_the_selected_baseline(self):
        for value in [None, True, 3000]:
            self.records['candidate']['result']['cases'][0]['tokens'] = value
            self.recapture()
            self.assertEqual('local', self.decide()['selected']['model'])

    def test_stale_weights_shared_capture_or_more_repairs_cannot_promote_a_candidate(self):
        result = self.records['candidate']['result']
        result['capture']['id'] = self.records['baseline']['result']['capture']['id']
        with self.assertRaises(ValueError):
            self.decide()
        case = next(row for row in result['cases'] if row['scenario'] == 'ci_repair')
        case['repair_attempts'] += 1
        self.recapture()
        self.assertEqual('REGRESSION', self.decide()['reason'])
        case['model_revision'] = 'unknown'
        self.recapture()
        with self.assertRaises(ValueError):
            self.decide()
