"""Literal intent, durable acceptance and physical dispatch restriction regressions."""
import copy
import hashlib
import json
import unittest
from unittest.mock import patch

import test_gateway_v14_engineering as fixtures
from v14.engineering import EngineeringStore, public_job
from v14.engineering_intent import compile_intent, rejection, require_operation
from v14.engineering_preflight import preflight
from v14.execution_binding import ExecutionBindingError


class IntentCompilerTests(unittest.TestCase):
    def test_nested_negation_restricts_each_operation_until_an_explicit_contrast(self):
        for request, actions in [
                ('Implement but do not merge or publish.', ['MERGE', 'RELEASE', 'PUSH']),
                ('Fix without merging or deploying.', ['MERGE', 'DEPLOY']),
                ('Review, but do not delete foo.py or push.', ['DELETE', 'PUSH']),
                ('Avoid removing foo.py or closing issues.', ['DELETE', 'CLOSE']),
                ('Implement and test without creating a PR.', ['CREATE_PR']),
                ('You must not enqueue this PR or push.', ['MERGE', 'PUSH'])]:
            contract = compile_intent(request)
            for action in actions:
                self.assertEqual('TASK_INTENT_PROHIBITED', rejection(contract, action), (request, action))
        contract = compile_intent('Review, but do not merge PR #7 or delete a.py but merge PR #8.')
        self.assertEqual('TASK_INTENT_PROHIBITED', rejection(contract, 'MERGE', {'kind':'PR','values':['7']}))
        self.assertIsNone(rejection(contract, 'MERGE', {'kind':'PR','values':['8']}))

    def test_queue_submission_cannot_escape_retained_merge_restrictions(self):
        for request in ['Do not enqueue PR #7.', 'Never queue the pull request.', 'Do not merge or enqueue PR #7.']:
            contract = compile_intent(request)
            self.assertEqual('TASK_INTENT_PROHIBITED', rejection(contract, 'MERGE', {'kind': 'PR', 'values': ['7']}))
            self.assertFalse(contract['authorization_granted'])

    def test_long_shared_condition_is_referenced_once_and_repeated_operations_are_compact(self):
        text = 'If ' + 'x' * 11000 + ', ' + ' and '.join('merge PR #' + str(i) for i in range(1, 257))
        self.assertLess(len(text), 16000)
        contract = compile_intent(text)
        self.assertEqual(256, len(contract['clauses']))
        self.assertTrue(contract['analysis_complete'])
        self.assertLess(len(json.dumps(contract, ensure_ascii=False).encode()), 256 * 1024)
        for clause in contract['clauses']:
            condition = clause['condition']
            self.assertNotIn('text', condition)
            span = condition['source_span']
            self.assertEqual('If ' + 'x' * 11000, text[span['start']:span['end_exclusive']])
        repeated = compile_intent('Do not ' + ' and '.join(['edit'] * 1000) + ' protected.py.')
        self.assertEqual(1, len(repeated['clauses'][0]['operations']))
        mixed = compile_intent('Do not ' + ' and '.join(['edit'] * 1000) + ' or push protected.py.')
        self.assertEqual('TASK_INTENT_PROHIBITED', rejection(mixed, 'PUSH'))
        ci = compile_intent('If ' + 'all ' * 3000 + 'CI passes, merge PR #8.')
        self.assertIsNone(rejection(ci, 'MERGE', conditions={'CI_PASSED'}))
        conflicts = compile_intent('Merge PR #8. ' * 128 + 'Never merge PR #8. ' * 128)
        self.assertEqual(256, len(conflicts['clauses']))
        self.assertEqual(256, len(conflicts['contradictions']))
        self.assertTrue(conflicts['contradictions_truncated'])
        self.assertLess(len(json.dumps(conflicts).encode()), 256 * 1024)
        self.assertEqual('TASK_INTENT_PROHIBITED', rejection(conflicts, 'MERGE'))

    def test_supplementary_bound_uses_codepoints_and_long_masked_prose_stays_bounded(self):
        for text, complete in [('🦊' * 32769, True), ('🦊' * 65537, False), ('"' + '🦊' * 32769 + '" future objective', True)]:
            self.assertEqual(complete, compile_intent(text)['analysis_complete'])

    def test_embedded_without_and_trailing_negative_clauses_keep_commit_restrictions(self):
        for text in ('Fix it but do not commit', 'Implement without commits', 'Fix the parser without committing', 'Change it; never push', "Update this, don't commit or push"):
            with self.subTest(text=text):
                contract = compile_intent(text)
                self.assertTrue(rejection(contract, 'COMMIT') or rejection(contract, 'PUSH'))

    def test_compound_objectives_keep_exact_unicode_spans_and_unknown_work(self):
        text = 'Inspect 🦊 source. Implement src/app.py and test the regression; explain the latency tradeoff.'
        compiled = compile_intent(text)
        self.assertEqual(hashlib.sha256(text.encode()).hexdigest(), compiled['source_sha256'])
        self.assertEqual(['REQUEST', 'REQUEST', 'REQUEST', 'UNINTERPRETED'], [row['kind'] for row in compiled['clauses']])
        for row in compiled['clauses']:
            span = row['source_span']
            self.assertEqual(row['text'], text.encode('utf-16-le')[span['start'] * 2:span['end_exclusive'] * 2].decode('utf-16-le'))
        self.assertFalse(compiled['authorization_granted'])
        self.assertEqual(compiled, compile_intent(text))

    def test_grouped_negative_verbs_and_object_conjuncts_remain_negative(self):
        compiled = compile_intent('Do not commit and push. Do not edit a.py and delete b.py.')
        for action, target in [('COMMIT', None), ('PUSH', None), ('SOURCE_CHANGE', {'kind': 'PATH', 'values': ['a.py']}), ('DELETE', {'kind': 'PATH', 'values': ['b.py']})]:
            self.assertEqual('TASK_INTENT_PROHIBITED', rejection(compiled, action, target))
        self.assertIsNone(rejection(compiled, 'DELETE', {'kind': 'PATH', 'values': ['c.py']}))
        self.assertIn('context_span', compiled['clauses'][-1])

    def test_but_starts_an_independent_positive_directive(self):
        compiled = compile_intent('Do not edit a.py but edit b.py and delete c.py.')
        self.assertEqual(['PROHIBITION', 'REQUEST', 'REQUEST'], [row['kind'] for row in compiled['clauses']])
        self.assertEqual([], compiled['contradictions'])

    def test_leading_condition_applies_to_each_compound_operation(self):
        compiled = compile_intent('If CI passes, merge PR #8 and publish the release.')
        self.assertEqual(['CONDITIONAL', 'CONDITIONAL'], [row['kind'] for row in compiled['clauses']])
        for action in ('MERGE', 'RELEASE'):
            self.assertEqual('TASK_INTENT_CONDITION_UNRESOLVED', rejection(compiled, action))
            self.assertIsNone(rejection(compiled, action, conditions={'CI_PASSED'}))

    def test_negative_after_and_unknown_conditions_cannot_be_released_by_green_ci(self):
        for text in ('Do not merge PR #8 after CI passes.', 'Merge PR #8 if the operator approves.', 'Merge PR #8 before CI passes.', 'Merge PR #8 until CI passes.'):
            with self.subTest(text=text):
                self.assertEqual('TASK_INTENT_CONDITION_UNRESOLVED', rejection(compile_intent(text), 'MERGE', conditions={'CI_PASSED'}))
        self.assertIsNone(rejection(compile_intent('Do not merge PR #8 until CI passes.'), 'MERGE', conditions={'CI_PASSED'}))

    def test_tail_condition_does_not_change_prior_explicit_objective(self):
        compiled = compile_intent('Implement src/app.py and merge PR #8 after CI passes.')
        self.assertEqual(['REQUEST', 'CONDITIONAL'], [row['kind'] for row in compiled['clauses']])
        self.assertIsNone(rejection(compiled, 'SOURCE_CHANGE'))
        self.assertEqual('TASK_INTENT_CONDITION_UNRESOLVED', rejection(compiled, 'MERGE'))

    def test_literal_file_and_issue_restrictions_do_not_block_unrelated_targets(self):
        compiled = compile_intent('Do not edit `src/app.py`. Keep issue #7 open. Do not merge PR #9.')
        self.assertEqual('TASK_INTENT_PROHIBITED', rejection(compiled, 'SOURCE_CHANGE', {'kind': 'PATH', 'values': ['src/app.py']}))
        self.assertIsNone(rejection(compiled, 'SOURCE_CHANGE', {'kind': 'PATH', 'values': ['tests/app_test.py']}))
        self.assertEqual('TASK_INTENT_PROHIBITED', rejection(compiled, 'CLOSE', {'kind': 'ISSUE', 'values': ['7']}))
        self.assertIsNone(rejection(compiled, 'CLOSE', {'kind': 'ISSUE', 'values': ['8']}))
        self.assertIsNone(rejection(compiled, 'CLOSE', {'kind': 'PR', 'values': ['7']}))

    def test_direct_contradictions_are_target_bound(self):
        self.assertEqual([], compile_intent('Edit a.py. Do not edit b.py.')['contradictions'])
        self.assertEqual(1, len(compile_intent('Edit a.py. Do not edit a.py.')['contradictions']))
        self.assertEqual(1, len(compile_intent('Merge PR #8. Never publish.')['contradictions']))

    def test_source_material_never_becomes_a_new_restriction(self):
        cases = [
            'Inspect the report "Do not commit or push". Implement the fix.',
            'Inspect source.\n> Never publish\nImplement the fix.',
            'Inspect source.\n````text\nDo not push\n```\nNever merge\n````\nImplement the fix.',
            'Inspect source.\n```text\nDo not push\nNever merge',
            'Review the following report.\nWorked for 46s\nDo not commit or push.\nEnd report\nPlease implement the fix.',
            'Inspect source.\nPasted report:\nDo not commit or push.\nEnd report\nImplement the fix.',
        ]
        for text in cases:
            with self.subTest(text=text):
                compiled = compile_intent(text)
                self.assertIsNone(rejection(compiled, 'PUSH'))
                self.assertIsNone(rejection(compiled, 'MERGE'))
                self.assertTrue(any(row['kind'] == 'REFERENCE' or '"' in row['text'] for row in compiled['clauses']))

    def test_limits_are_explicit_and_do_not_turn_partial_analysis_into_permission(self):
        for text in ('x' * 65537, '\n'.join('Inspect source' for _ in range(257))):
            compiled = compile_intent(text)
            self.assertFalse(compiled['analysis_complete'])
            self.assertEqual('TASK_INTENT_INCOMPLETE', rejection(compiled, 'PUSH'))
            self.assertIsNone(rejection(compiled, 'INVESTIGATE'))

    def test_captured_report_commands_are_data_but_explicit_user_tail_is_retained(self):
        contract = compile_intent('Implement the remaining features.\nWorked for 46s\nValidation\nDo not commit or push.\nEnd report\nDo not merge.')
        self.assertIsNone(rejection(contract, 'PUSH'))
        self.assertEqual('TASK_INTENT_PROHIBITED', rejection(contract, 'MERGE'))


class DurableIntentTests(unittest.TestCase):
    setUp = fixtures.DurableEngineeringTests.setUp
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def test_conflicting_or_prohibited_pipeline_is_rejected_before_store_admission(self):
        for text, code in [('Repair the build. Do not push.', 'TASK_INTENT_PROHIBITED'), ('Edit file.py. Do not edit file.py.', 'TASK_INTENT_CONTRADICTORY')]:
            with self.subTest(text=text):
                with self.assertRaises(ExecutionBindingError) as rejected:
                    self.store.create('owner', dict(self.request, objective=text))
                self.assertEqual(code, rejected.exception.code)
                self.assertEqual(0, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))
        self.assertEqual([], self.backend.calls)

    def test_preflight_rejects_restrictions_before_policy_or_probe_and_read_scope_retains_them(self):
        request = dict(self.request, objective='Repair the build. Never push.')
        with patch('v14.engineering_preflight.load_policy') as policy, patch('v14.engineering_preflight.run_bounded') as probe:
            result = preflight(request)
            self.assertFalse(result['ready'])
            self.assertEqual('TASK_INTENT_PROHIBITED', result['blockers'][0]['reason_code'])
            self.assertEqual('not_dispatched', result['blockers'][0]['dispatch_state'])
            policy.assert_not_called()
            probe.assert_not_called()
            read = preflight(dict(request, task_scope='read'))
            self.assertTrue(read['ready'])
            self.assertEqual(result['intent_contract'], read['intent_contract'])

    def test_contract_survives_sqlite_restart_public_projection_and_continuation(self):
        request = dict(self.request, objective='Inspect source and plan the fix. Do not commit or push. Review without merging or deploying.', task_scope='read')
        created = self.store.create('owner', request)
        expected = compile_intent(request['objective'])
        self.assertEqual(expected, public_job(created)['intent_contract'])
        claimed, lease, _ = self.store.claim(created['id'])
        self.assertTrue(self.store.complete(claimed, lease, 'NEEDS_INPUT', {}))
        restarted = EngineeringStore(self.runtime, lambda: self.time)
        restarted.bindings = self.service.bindings
        prior = restarted.get(created['id'])
        self.assertEqual(expected, prior['data']['intent_contract'])
        continuation = dict(request, objective='Please continue.', request_id='continue', conversation_id=created['conversation_id'], expected_revision=restarted.conversations.snapshot('owner', created['conversation_id'])['revision'])
        resumed = restarted.create('owner', continuation)
        self.assertEqual(request['objective'], resumed['request']['objective'])
        self.assertEqual(expected, resumed['data']['intent_contract'])
        for action in ('COMMIT', 'PUSH', 'MERGE', 'DEPLOY'):
            self.assertEqual('TASK_INTENT_PROHIBITED', rejection(resumed['data']['intent_contract'], action))
        self.assertEqual('read', resumed['request']['task_scope'])
        self.assertEqual([], self.backend.calls)

    def test_tampered_retained_contract_cannot_resume(self):
        created = self.store.create('owner', dict(self.request, task_scope='read'))
        claimed, lease, _ = self.store.claim(created['id'])
        claimed['data']['intent_contract']['source_sha256'] = '0' * 64
        self.assertTrue(self.store.complete(claimed, lease, 'NEEDS_INPUT', {}))
        with self.assertRaisesRegex(ValueError, 'TASK_INTENT_CHANGED'):
            self.store.create('owner', dict(self.request, task_scope='read', objective='Continue', request_id='tampered', conversation_id=created['conversation_id'], expected_revision=self.store.conversations.snapshot('owner', created['conversation_id'])['revision']))

    def test_actual_mutation_admission_rechecks_changed_paths_and_deletes(self):
        created = self.store.create('owner', dict(self.request, objective='Repair the build. Do not edit locked.py. Do not delete retained.py.'))
        claimed, lease, _ = self.store.claim(created['id'])
        claimed['data']['execution_integrity'] = 'VERIFIED'
        self.assertTrue(self.store.complete(claimed, lease, 'COMMIT', {}))
        current, _, _ = self.store.claim(created['id'])
        for change in ({'path': 'locked.py', 'content': 'new'}, {'path': 'retained.py', 'content': None}):
            current['data']['changes'] = [change]
            with self.assertRaises(ExecutionBindingError) as rejected:
                self.service.validate_mutation(current)
            self.assertEqual('TASK_INTENT_PROHIBITED', rejected.exception.code)
        current['data']['changes'] = [{'path': 'allowed.py', 'content': 'new'}]
        self.service.validate_mutation(current)
        self.assertEqual([], self.backend.calls)

    def test_ci_condition_needs_exact_current_revision_and_observed_successes(self):
        job = self.store.create('owner', dict(self.request, objective='Repair the build. Merge PR #7 after CI passes.'))
        evidence = copy.deepcopy(self.backend.evidence)
        evidence['check_inventory'] = {
            'completeness': {'schema': 'gateway.ci-context-inventory.v1', 'status': 'COMPLETE', 'repository': 'owner/repo',
                             'pr': 7, 'head_sha': 'a' * 40, 'base_sha': 'b' * 40, 'expected_count': 1, 'observed_count': 1, 'pages': 1, 'contexts_sha256': 'd' * 64},
            'context_count': 1, 'graphql_pages': 1, 'checks_passed': True, 'policy_observed': True,
            'required_check_policy': {'state': 'SATISFIED'}, 'rollup_state': 'SUCCESS', 'aggregate_conflict': False,
            'unsatisfied_count': 0, 'blocked_count': 0,
        }
        job['data'].update(pr=7, head_sha='a' * 40, base_sha='b' * 40, readiness=evidence)
        require_operation(job, 'MERGE')
        for replacement in ({'head_sha': 'b' * 40}, {'pr': 8}, {'base_sha': 'c' * 40}, {'checks': []}, {'checks_passed': False}, {'policy_verified': False}, {'checks_blocked': True}, {'checks': [{'status': 'PENDING'}]}, {'checks': ['SUCCESS']}):
            job['data']['readiness'] = dict(evidence, **replacement)
            with self.assertRaises(ExecutionBindingError) as rejected:
                require_operation(job, 'MERGE')
            self.assertEqual('TASK_INTENT_CONDITION_UNRESOLVED', rejected.exception.code)
        for replacement in ({'completeness': {}}, {'completeness': dict(evidence['check_inventory']['completeness'], observed_count=0)},
                            {'completeness': dict(evidence['check_inventory']['completeness'], pr=8)},
                            {'policy_observed': False}, {'required_check_policy': {'state': 'UNOBSERVED'}},
                            {'rollup_state': 'PENDING'}, {'aggregate_conflict': True}, {'unsatisfied_count': 1}):
            job['data']['readiness'] = dict(evidence, check_inventory=dict(evidence['check_inventory'], **replacement))
            with self.assertRaises(ExecutionBindingError) as rejected:
                require_operation(job, 'MERGE')
            self.assertEqual('TASK_INTENT_CONDITION_UNRESOLVED', rejected.exception.code)


if __name__ == '__main__':
    unittest.main()
