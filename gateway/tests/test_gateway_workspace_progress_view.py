import copy
import unittest
from unittest.mock import Mock, patch

import test_gateway_workspace_commands as fixtures
from v14.engineering_workspace import act
from v14.workspace_progress_view import acceptance_progress, ci_progress, bound_board, encoded_size, ACCEPTANCE_BYTES, CI_BYTES, BOARD_BYTES


class WorkspaceProgressTests(unittest.TestCase):
    def setUp(self):
        self.fixture = fixtures.WorkspaceCommandTests()
        self.fixture.setUp()
        self.service, self.job = self.fixture.service, self.fixture.job
        self.job['data']['pr'] = 7
        self.ready = {'pr': 7, 'head_sha': 'a' * 40, 'base_sha': 'b' * 40,
                      'checks': [{'name': 'tests', 'status': 'SUCCESS', 'required': True}],
                      'checks_passed': True, 'ci_verdict': 'PASSED', 'changed_files': ['a.py']}
        self.job['data']['readiness'] = copy.deepcopy(self.ready)

    def tearDown(self):
        self.fixture.tearDown()

    def proof(self, status='PASSED'):
        row = {'requirement_id': 'repair', 'kind': 'behavior_test', 'name': 'repair', 'scope': 'behavior',
               'status': status, 'head_sha': self.job['data']['head_sha'], 'repository': 'owner/repo',
               'branch': 'feature', 'binding_id': self.job['request']['execution_binding_id'],
               'trusted': True, 'source': 'HOST_VALIDATION'}
        receipt = self.service.evidence.append(self.job, 'requirement_evidence', row)
        self.job['data'].setdefault('requirement_evidence_refs', []).append(receipt['receipt_id'])
        return receipt

    def test_actual_retained_evidence_is_rechecked_without_writing_or_using_cached_verdicts(self):
        result = acceptance_progress(self.service, self.job)
        self.assertEqual(0, result['verified'])
        receipt = self.proof()
        before = copy.deepcopy(self.job)
        with patch.object(self.service.evidence, 'append', side_effect=AssertionError('view must not write')):
            result = acceptance_progress(self.service, self.job)
        self.assertEqual(before, self.job)
        self.assertEqual((1, 1, 'BEHAVIOR_VERIFIED'), (result['total'], result['verified'], result['requirements'][0]['status']))
        self.assertEqual([receipt['receipt_id']], result['requirements'][0]['receipt_ids'])
        self.assertFalse(result['publication_authority'])

    def test_old_source_or_other_pull_cannot_display_a_cached_positive_verdict(self):
        self.proof()
        self.job['data']['completion_verification'] = {'passed': True, 'verified_requirements': ['repair']}
        for value in (dict(self.ready, head_sha='f' * 40), dict(self.ready, pr=8)):
            self.job['data']['readiness'] = value
            result = acceptance_progress(self.service, self.job)
            self.assertEqual(('STALE', 0), (result['observation'], result['verified']))
            self.assertEqual('UNKNOWN', ci_progress(self.job)['verdict'])

    def test_failed_and_missing_receipts_remove_positive_progress(self):
        self.proof()
        failed = self.proof('FAILED')
        result = acceptance_progress(self.service, self.job)
        self.assertEqual('CONTRADICTED', result['requirements'][0]['status'])
        self.assertEqual(0, result['verified'])
        self.job['data']['requirement_evidence_refs'].append('missing-retained-receipt')
        missing = acceptance_progress(self.service, self.job)
        self.assertEqual(('EVIDENCE_UNAVAILABLE', 0), (missing['observation'], missing['verified']))

    def test_access_revocation_is_not_downgraded_to_a_visible_partial_view(self):
        self.proof()
        with patch.object(self.service.evidence, 'read', side_effect=PermissionError('revoked')):
            with self.assertRaises(PermissionError):
                acceptance_progress(self.service, self.job)

    def test_large_acceptance_is_byte_bounded_with_truthful_global_and_preview_counts(self):
        self.proof()
        names = [str(index) + '\u732b' * 390 for index in range(32)]
        template = dict(self.job['request']['acceptance'][0], checks=names)
        self.job['request']['acceptance'] = [dict(template, id='criterion-' + str(index)) for index in range(255)] + [template]
        self.job['data']['readiness']['checks'] = [dict(name=name, status='SUCCESS', required=True) for name in names]
        before = copy.deepcopy(self.job)
        result = acceptance_progress(self.service, self.job)
        self.assertLessEqual(encoded_size(result), ACCEPTANCE_BYTES)
        self.assertEqual(256, result['total'])
        self.assertEqual(1, result['verified'])
        self.assertEqual(0, result['shown_verified'])
        self.assertGreater(result['omitted'], 0)
        self.assertEqual(256, result['shown'] + result['omitted'])
        self.assertEqual(256, sum(result['counts'].values()))
        board = {'head_sha': self.job['data']['head_sha'], 'requirements': self.job['request']['acceptance'],
                 'requirement_count': 256, 'acceptance_progress': result, 'ci_progress': ci_progress(self.job)}
        bounded = bound_board(board)
        self.assertLessEqual(encoded_size(bounded), BOARD_BYTES)
        self.assertFalse(bounded['projection']['complete'])
        self.assertEqual(256, bounded['projection']['omissions']['requirements']['omitted'])
        self.assertEqual(before, self.job)

    def test_ci_inventory_preview_preserves_omissions_and_distinct_check_states(self):
        readiness = self.job['data']['readiness']
        readiness['ci_verdict'] = 'PENDING'
        readiness['checks'] = [{'name': str(n), 'status': ['SUCCESS', 'SKIPPED', 'NEUTRAL', 'IN_PROGRESS'][n % 4], 'required': False} for n in range(140)]
        readiness['check_inventory'] = {'required_check_policy': {'state': 'PENDING'}, 'context_count': 512,
            'graphql_pages': 6, 'completeness': {'schema': 'gateway.ci-context-inventory.v1', 'status': 'COMPLETE',
                'repository': 'owner/repo', 'pr': 7, 'head_sha': 'a' * 40, 'base_sha': 'b' * 40,
                'expected_count': 512, 'observed_count': 512, 'pages': 6, 'contexts_sha256': 'c' * 64}}
        result = ci_progress(self.job)
        self.assertEqual((128, 512, 384), (len(result['checks']), result['observed_count'], result['omitted_checks']))
        self.assertEqual({'SUCCESS': 32, 'SKIPPED': 32, 'NEUTRAL': 32, 'IN_PROGRESS': 32}, result['shown_counts'])
        self.assertEqual('PENDING', result['verdict'])
        self.assertFalse(result['publication_authority'])
        for row in readiness['checks']:
            row['name'] += '\u732b' * 240
        result = ci_progress(self.job)
        self.assertLessEqual(encoded_size(result), CI_BYTES)
        self.assertLess(len(result['checks']), 128)
        self.assertEqual(512 - len(result['checks']), result['omitted_checks'])
        self.assertEqual(len(result['checks']), sum(result['shown_counts'].values()))

    def test_actionable_failures_require_exact_source_and_attempt_identity(self):
        token = 'ghs_' + 'f' * 36
        row = {'head_sha': 'a' * 40, 'run_id': 3, 'attempt': 2, 'job_id': 4, 'name': 'compile',
               'conclusion': 'failure', 'step_name': 'Compile', 'diagnosis': {'category': 'source', 'evidence_line': 'Main.kt:2 error: password: String ' + token}}
        self.job['data']['readiness']['failure_logs'] = [dict(row, head_sha='b' * 40), dict(row, attempt=True), row]
        result = ci_progress(self.job)
        self.assertEqual(1, len(result['failures']))
        self.assertEqual(2, result['failures'][0]['attempt'])
        self.assertNotIn(token, str(result))
        self.assertEqual('Main.kt:2 error: password: String [redacted]', result['failures'][0]['evidence_line'])

    def test_authenticated_ci_refresh_uses_existing_command_queue_without_resuming_model(self):
        job, lease, _ = self.fixture.store.claim(self.job['id'])
        job['data']['pr'] = 7
        self.fixture.store.complete(job, lease, 'NEEDS_INPUT', {})
        self.fixture.job = self.fixture.store.get(job['id'])
        payload = self.fixture.payload(action='ci_status')
        self.fixture.backend.inspect = Mock(return_value=self.ready)
        self.fixture.commands.enqueue('owner', job['id'], payload)
        with patch.object(self.service, 'validate_execution') as model:
            self.service.tick(job['id'])
        saved = self.fixture.store.get(job['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('COMPLETED', self.fixture.commands.read('owner', job['id'], payload['command_id'])['status'])
        self.assertEqual('OBSERVED', saved['data']['workspace_ci_refresh']['status'])
        self.fixture.backend.inspect.assert_called_once()
        model.assert_not_called()

    def test_refresh_does_not_adopt_a_different_head_or_keep_old_green_visible(self):
        self.fixture.backend.inspect = Mock(return_value=dict(self.ready, head_sha='f' * 40))
        result = act(self.fixture.backend, self.job, {'action': 'ci_status', 'head_sha': 'a' * 40})
        self.assertEqual(('STALE', 'UNKNOWN'), (result['observation'], result['verdict']))
        self.assertEqual('a' * 40, self.job['data']['head_sha'])
        self.assertEqual(0, acceptance_progress(self.service, self.job)['verified'])
        with self.assertRaises(ValueError):
            act(self.fixture.backend, self.job, {'action': 'ci_status', 'head_sha': 'b' * 40})
        with self.assertRaises(ValueError):
            act(self.fixture.backend, self.job, {'action': 'ci_status', 'head_sha': 'a' * 40, 'request_id': 'invented'})


    def test_ci_refresh_rejects_malformed_provider_identities_without_changing_observation(self):
        before = copy.deepcopy(self.job)
        for malformed in (dict(self.ready, pr=True), dict(self.ready, pr=8), dict(self.ready, head_sha='unknown')):
            self.fixture.backend.inspect = Mock(return_value=malformed)
            with self.assertRaises(ValueError):
                act(self.fixture.backend, self.job, {'action': 'ci_status', 'head_sha': 'a' * 40})
            self.assertEqual(before, self.job)


if __name__ == '__main__':
    unittest.main()
