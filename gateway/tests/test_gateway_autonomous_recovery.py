"""Local checkpoint, streaming and qualification failure regressions."""
from copy import deepcopy
import base64
import errno
import requests
import ssl
import json
import sqlite3
import threading
from pathlib import Path
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_v14_engineering as durable_fixture
from v14.engineering_checkpoints import rewind, history, candidate_details
from v14.engineering_specialists import investigate
from v14.engineering_operations import EngineeringOperations
from v14.engineering import EngineeringService, EngineeringStore, public_job
from v14.engineering_recovery import NO_PROGRESS_LIMIT, observation_identity, classify_failure
from v14.engineering_validation import patch_identity
from v14.inference_execution import BoundModelInvocation
from benchmarks.engineering_qualification import SCENARIOS, run_manifest, snapshot


class AutonomousRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.fixture = durable_fixture.DurableEngineeringTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.tearDown)
        self.service, self.store, self.backend = self.fixture.service, self.fixture.store, self.fixture.backend
        job = self.store.create('owner', self.fixture.request)
        job, lease, _ = self.store.claim(job['id'])
        head, policy = 'a' * 40, 'p' * 64
        changes = [{'path': 'file', 'expected_blob_sha': 'b' * 40, 'content': 'fixed', 'mode': '100644'}]
        job['data'].update(head_sha=head, files={}, tree={})
        candidate = self.service.artifacts.put_json(job, changes, 'workspace-check-candidate')
        self.check_id = 'e' * 64
        job['data']['workspace_checks'] = {self.check_id: {'check_id': self.check_id, 'source_sha': head,
            'policy_sha256': policy, 'patch_identity': patch_identity(head, changes), 'candidate_ref': candidate,
            'check_index': 0, 'status': 'PASSED'}}
        self.store.complete(job, lease, 'NEEDS_INPUT', {})
        self.job = self.store.get(job['id'], 'owner')
        self.service.evidence_access = Mock(side_effect=lambda principal, job_id: self.store.get(job_id, principal))
        self.backend.ref = Mock(return_value=head)
        self.backend.private_artifacts = self.service.artifacts
        mocker = patch('v14.engineering_workspace_checks.catalog', return_value=(policy, []))
        mocker.start()
        self.addCleanup(mocker.stop)

    def test_restore_revalidates_unpublished_candidate_and_invalidates_approval(self):
        restored = rewind(self.service, 'owner', self.job['id'], self.job['revision'], self.check_id)
        self.assertEqual('REVIEW', restored['state'])
        self.assertEqual('fixed', restored['data']['changes'][0]['content'])
        self.assertIsNone(restored['approval'])
        self.assertNotIn('local_validation', restored['data'])
        self.assertEqual(self.job['revision'] + 1, restored['revision'])
        with self.assertRaises(ValueError):
            rewind(self.service, 'owner', self.job['id'], self.job['revision'], self.check_id)

    def test_unknown_remote_mutation_prevents_local_rewind(self):
        def insert(db):
            EngineeringOperations.schema(db)
            db.execute('INSERT INTO engineering_operations VALUES(?,?,?,?,?)',
                       ('operation', self.job['id'], self.job['revision'], 'UNKNOWN_OUTCOME', '{}'))
        self.store.tx(insert)
        with self.assertRaisesRegex(ValueError, 'unpublished'):
            rewind(self.service, 'owner', self.job['id'], self.job['revision'], self.check_id)
        self.assertEqual('NEEDS_INPUT', self.store.get(self.job['id'])['state'])

    def test_changed_remote_head_prevents_rewind_and_history_has_test_receipts(self):
        value = history(self.service, 'owner', self.job['id'])
        self.assertEqual(self.check_id, value['candidates'][0]['check_id'])
        self.assertFalse(value['published'])
        details = candidate_details(self.service, 'owner', self.job['id'], self.check_id)
        self.assertIn('+fixed', details['diff'])
        self.assertEqual(self.check_id, details['check_id'])
        self.backend.ref.return_value = 'c' * 40
        with self.assertRaisesRegex(ValueError, 'branch changed'):
            rewind(self.service, 'owner', self.job['id'], self.job['revision'], self.check_id)

    def test_stream_checkpoints_never_become_executable_partial_patches(self):
        invocation = BoundModelInvocation.__new__(BoundModelInvocation)
        invocation.job = self.job
        invocation.service = SimpleNamespace(artifacts=Mock())
        invocation.current = {'dispatched': True}
        invocation.cancellation = None
        invocation.stream_checkpoint_size = 0
        invocation.persist = Mock()
        invocation.checkpoint_stream('{"changes":' + 'x' * 8192)
        saved = invocation.service.artifacts.put_json.call_args.args[1]
        self.assertFalse(saved['complete'])
        self.assertFalse(saved['executable'])
        self.assertFalse(invocation.current['partial_action']['executable'])
        invocation.checkpoint_stream('short')
        self.assertEqual(1, invocation.service.artifacts.put_json.call_count)

    def test_all_ten_scenarios_remain_unqualified_without_live_execution(self):
        manifest = {'schema': 'gateway.production-qualification.v1', 'test_repository': 'owner/repo',
                    'cases': [{'scenario': scenario} for scenario in SCENARIOS]}
        client = Mock()
        result = run_manifest(client, manifest)
        self.assertEqual(10, result['total'])
        self.assertEqual(0, result['passed'])
        self.assertFalse(result['qualified'])
        client.submit_engineering.assert_not_called()
        for scenario in SCENARIOS:
            result = snapshot(self.service, 'owner', self.job['id'], scenario)
            self.assertEqual('NOT_VERIFIED', result['status'])
            self.assertEqual('NOT_EXECUTED', result['liveGitHub'])
            self.assertIsNone(result['tokens'])

    def test_criterion_receipt_is_immutable_after_new_verification(self):
        first = self.service.completion_verification(self.job, self.backend.evidence)
        original = deepcopy(first)
        self.service.completion_verification(self.job, dict(self.backend.evidence, head_sha='c' * 40))
        self.assertEqual(original, first)
        self.assertTrue(first['criterion_receipts'])


class SubstantiveProgressTests(unittest.TestCase):
    def setUp(self):
        self.fixture = durable_fixture.DurableEngineeringTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.tearDown)
        self.store, self.service, self.backend = self.fixture.store, self.fixture.service, self.fixture.backend
        self.job = self.store.create('owner', self.fixture.request)
        self.service.tick(self.job['id'])
        self.service.tick(self.job['id'])
        self.head = 'a' * 40

    def observation(self, **fields):
        return dict(action='read', head_sha=self.head, path='file', blob_sha='b' * 40,
                    start_line=1, end_line=80, content_sha256='c' * 64, **fields)

    def workspace(self, receipt):
        self.backend.step = Mock(return_value={'workspace_continue': True, 'workspace_receipts': [receipt]})
        self.service.tick(self.job['id'])
        return self.store.get(self.job['id'])

    def real_workspace_action(self, action):
        """Use the production action/extractor and durable service, with source API fixtures."""
        from v14.engineering_backend import blob_sha
        from v14.engineering_workspace import act
        source = ''.join('value_' + str(line) + ' = ' + str(line) + '\n' for line in range(1, 161))
        blob = blob_sha(source)
        self.backend.root = lambda job: '/repos/owner/repo'
        self.backend.cancellation = lambda job: threading.Event()
        # This fixture exercises source/tool observations, without an inference
        # provider or tokenizer. Export receipts keep tokens unmeasured.
        self.backend.count_context_tokens = None
        self.backend.api = Mock(return_value={'encoding': 'base64', 'size': len(source.encode()),
                                             'content': base64.b64encode(source.encode()).decode()})
        def step(job, phase):
            self.assertEqual('IMPLEMENT', phase)
            job['data'].setdefault('tree', {'file': {'mode': '100644', 'sha': blob}})
            job['data'].setdefault('plan', {'paths': ['file']})
            receipt = act(self.backend, job, dict(action, head_sha=self.head))
            return {'workspace_continue': True, 'workspace_receipts': [receipt]}
        self.backend.step = step
        self.service.tick(self.job['id'])
        return self.store.get(self.job['id'])

    def reopen(self):
        probe = self.service.capabilities._probe
        self.store = EngineeringStore(self.fixture.runtime, lambda: self.fixture.time)
        self.service = EngineeringService(self.store, self.backend)
        self.service.capabilities._probe = probe
        self.store.recover()

    def test_repeated_immutable_observations_stop_across_store_reopen(self):
        first = self.workspace(self.observation(observed_at_ms=1))
        self.assertEqual('NEW_OBSERVATION', first['data']['substantive_progress']['last_outcome'])
        for attempt in range(NO_PROGRESS_LIMIT):
            if attempt == 2:
                self.reopen()
            saved = self.workspace(self.observation(observed_at_ms=attempt + 2,
                                                    receipt_sha256=str(attempt), elapsed_ms=attempt))
            self.assertEqual(attempt + 1, saved['data']['substantive_progress']['without_progress'])
            self.assertEqual('NEEDS_INPUT' if attempt + 1 == NO_PROGRESS_LIMIT else 'IMPLEMENT', saved['state'])
        self.assertEqual('ENGINEERING_NO_SUBSTANTIVE_PROGRESS', saved['data']['blocked_reason']['code'])
        self.assertFalse(saved['data']['blocked_reason']['retryable'])
        self.assertEqual(self.fixture.request['objective'], saved['request']['objective'])
        self.assertEqual(self.job['id'], saved['id'])
        self.assertIsNone(saved['approval'])
        self.assertNotIn('IMPLEMENT', saved['milestones'])
        self.assertEqual(NO_PROGRESS_LIMIT, public_job(saved)['substantive_progress']['without_progress'])
        self.assertNotIn('observations', public_job(saved)['substantive_progress'])
        self.backend.step.reset_mock()
        self.service.tick(self.job['id'])
        self.backend.step.assert_not_called()

    def test_changing_working_notes_does_not_manufacture_progress(self):
        for attempt in range(NO_PROGRESS_LIMIT):
            saved = self.workspace({'action': 'progress', 'head_sha': self.head,
                'hypothesis': 'Model claim ' + str(attempt), 'next_action': 'A different suggestion ' + str(attempt),
                'receipt_sha256': str(attempt), 'working_hypothesis': {'state': 'SUPPORTED_INFERENCE'}})
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual([], saved['data']['substantive_progress']['observations'])

    def test_new_immutable_range_resets_counter_but_running_process_is_not_progress(self):
        self.workspace(self.observation())
        for _ in range(3):
            saved = self.workspace(self.observation())
        self.assertEqual(3, saved['data']['substantive_progress']['without_progress'])
        for _ in range(NO_PROGRESS_LIMIT + 1):
            waiting = self.workspace({'action': 'terminal_poll', 'head_sha': self.head,
                                     'session_id': 'terminal-1', 'process_id': 'build-1', 'state': 'RUNNING'})
            self.assertEqual('IMPLEMENT', waiting['state'])
            self.assertEqual(3, waiting['data']['substantive_progress']['without_progress'])
            self.assertEqual('WAITING_EXTERNAL_PROCESS', waiting['data']['substantive_progress']['last_outcome'])
        advanced = self.workspace(dict(self.observation(), start_line=81, end_line=160))
        self.assertEqual(0, advanced['data']['substantive_progress']['without_progress'])
        self.assertEqual(2, len(advanced['data']['substantive_progress']['observations']))

    def test_progress_hint_precedes_guard_and_serialized_output_is_bound(self):
        from v14.workspace_progress import strategy
        self.workspace(self.observation())
        for _ in range(3):
            saved = self.workspace(self.observation())
        hint = strategy(saved['data'])
        self.assertEqual('NO_NEW_OBSERVATION', hint['reason'])
        self.assertEqual(3, hint['remaining_attempts'])
        self.assertEqual(self.head, hint['recommended_action']['head_sha'])
        self.assertFalse(hint['completion_authority'])
        self.assertEqual(saved['revision'], saved['data']['substantive_progress']['checkpoint_revision'])

    def test_stagnation_suggests_current_ready_package_without_granting_authority(self):
        from v14.workspace_progress import strategy
        self.workspace(self.observation())
        for _ in range(3):
            saved = self.workspace(self.observation())
        package = {'id': 'repair', 'head_sha': self.head, 'completion_authority': False}
        hint = strategy(saved['data'], package)
        self.assertEqual(package, hint['recommended_package'])
        self.assertFalse(hint['completion_authority'])
        self.assertNotIn('recommended_package', strategy(saved['data'], dict(package, head_sha='b' * 40)))

    def test_progress_identity_ignores_nested_timestamps_but_retains_outcome(self):
        row = {'action': 'check', 'head_sha': self.head,
               'result': {'status': 'FAILED', 'attempt_id': 'one', 'duration_ms': 10, 'output': 'failure'}}
        later = dict(row, receipt_sha256='different', result=dict(row['result'], attempt_id='two', duration_ms=20))
        self.assertEqual(observation_identity(row), observation_identity(later))
        self.assertNotEqual(observation_identity(row), observation_identity(dict(later, result={'status': 'PASSED'})))
        self.assertIsNone(observation_identity({}))

    def test_repeated_real_context_bundles_park_despite_timing_and_cache_changes(self):
        ticks = iter(range(1000))
        # Only the measurement clock is controlled. Source validation, range
        # selection, receipt creation and the service's journal run normally.
        clock = SimpleNamespace(monotonic=lambda: next(ticks) ** 2 / 1000)
        action = {'action': 'task_context_bundle', 'variant': 'TASK', 'query': 'file:1'}
        with patch('v14.task_context.time', clock):
            initial = self.real_workspace_action(action)
            first = initial['data']['workspace_receipts'][-1]
            for count in range(1, NO_PROGRESS_LIMIT + 1):
                if count == 3:
                    self.reopen()
                saved = self.real_workspace_action(action)
                receipt = saved['data']['workspace_receipts'][-1]
                self.assertEqual(first['selected_ranges'], receipt['selected_ranges'])
                self.assertNotEqual(first['preparation_ms'], receipt['preparation_ms'])
                self.assertEqual(count, saved['data']['substantive_progress']['without_progress'])
        self.assertNotEqual(first['cache'], receipt['cache'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('ENGINEERING_NO_SUBSTANTIVE_PROGRESS', saved['data']['blocked_reason']['code'])

    def test_real_context_bundle_with_new_range_resets_progress(self):
        action = {'action': 'task_context_bundle', 'variant': 'TASK', 'query': 'file:1'}
        first = self.real_workspace_action(action)
        for _ in range(3):
            repeated = self.real_workspace_action(action)
        self.assertEqual(3, repeated['data']['substantive_progress']['without_progress'])
        advanced = self.real_workspace_action(dict(action, query='file:110'))
        self.assertNotEqual(first['data']['workspace_receipts'][-1]['selected_ranges'],
                            advanced['data']['workspace_receipts'][-1]['selected_ranges'])
        self.assertEqual(0, advanced['data']['substantive_progress']['without_progress'])
        self.assertEqual('NEW_OBSERVATION', advanced['data']['substantive_progress']['last_outcome'])
        again = self.real_workspace_action(dict(action, query='file:110'))
        self.assertEqual(1, again['data']['substantive_progress']['without_progress'])

    def test_replanning_and_reading_plan_status_cannot_manufacture_progress(self):
        for step in range(NO_PROGRESS_LIMIT):
            if step % 2:
                action = {'action': 'task_plan_status'}
            else:
                action = {'action': 'task_plan', 'items': [
                    {'id': 'work', 'requirement_ids': ['build-fix'], 'paths': ['file'] if step % 4 else []}]}
                if step:
                    action.update(expected_plan_revision=step // 2 - 1, reason='Changed the pending plan')
            saved = self.real_workspace_action(action)
            self.assertEqual(step + 1, saved['data']['substantive_progress']['without_progress'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual([], saved['data']['substantive_progress']['observations'])
        self.backend.api.assert_not_called()

    def test_context_export_format_and_artifact_metadata_do_not_reset_progress(self):
        action = {'action': 'context_pack', 'paths': ['file']}
        first = self.real_workspace_action(dict(action, format='json'))
        for count, style in enumerate(('markdown', 'xml', 'json'), 1):
            saved = self.real_workspace_action(dict(action, format=style))
            self.assertEqual(first['data']['workspace_receipts'][-1]['files'],
                             saved['data']['workspace_receipts'][-1]['files'])
            self.assertEqual(count, saved['data']['substantive_progress']['without_progress'])
        advanced = self.real_workspace_action({'action': 'context_pack',
            'ranges': [{'path': 'file', 'start_line': 100, 'end_line': 110}]})
        self.assertEqual(0, advanced['data']['substantive_progress']['without_progress'])
        self.assertEqual('NEW_OBSERVATION', advanced['data']['substantive_progress']['last_outcome'])

    def test_plan_completion_counts_verified_proof_without_pending_plan_edits(self):
        receipt = {'action': 'task_plan_complete', 'head_sha': self.head, 'plan_revision': 0,
                   'items': [{'id': 'verified', 'state': 'EVIDENCE_OBSERVED',
                              'observed_patch_identity': 'p' * 64, 'receipt_ids': ['proof']},
                             {'id': 'pending', 'state': 'PENDING', 'paths': ['file']}]}
        original = observation_identity(receipt)
        changed = deepcopy(receipt)
        changed['plan_revision'] = 1
        changed['items'][1]['paths'] = ['different.py']
        self.assertEqual(original, observation_identity(changed))
        changed['items'][0]['receipt_ids'] = ['new-proof']
        self.assertNotEqual(original, observation_identity(changed))
        changed['items'][0]['receipt_ids'] = [True, {}]
        self.assertIsNone(observation_identity(changed))

    def test_wrong_revision_and_missing_receipts_do_not_reset_progress(self):
        for _ in range(NO_PROGRESS_LIMIT):
            saved = self.workspace(dict(self.observation(), head_sha='d' * 40))
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual([], saved['data']['substantive_progress']['observations'])

    def test_repeated_observations_ignore_physical_attempt_noise_across_restart(self):
        def check(n, result='unchanged'):
            return {'action': 'check', 'head_sha': self.head, 'result': result,
                    'attempts': [{'physical_request_id': f'ghr_{n:032x}', 'transport_and_decode_ms': n,
                                  'preparation_ms': n * 3, 'model_call_id': str(n), 'attempt_elapsed_us': n}]}
        self.workspace(check(0))
        self.workspace(check(1))
        self.assertNotEqual(observation_identity(check(1)), observation_identity(check(2, 'changed')))
        self.reopen()
        for n in range(2, NO_PROGRESS_LIMIT + 1):
            saved = self.workspace(check(n))
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('ENGINEERING_NO_SUBSTANTIVE_PROGRESS', saved['data']['blocked_reason']['code'])
        self.assertEqual(1, len(saved['data']['substantive_progress']['observations']))

    def test_transport_storage_and_size_faults_park_once_with_bound_recovery(self):
        def http(status):
            response = requests.Response()
            response.status_code = status
            return requests.HTTPError('private fault detail', response=response)
        wrapped = requests.ConnectionError('private wrapper')
        wrapped.__cause__ = ssl.SSLError('private certificate')
        faults = [(wrapped, 'TLS_VALIDATION', 'REVIEW_ENDPOINT_TRUST'),
                  (requests.exceptions.ProxyError('private route'), 'PROXY_CONFIGURATION', 'REVIEW_APPROVED_NETWORK_ROUTE'),
                  (http(413), 'REQUEST_CAPACITY', 'REPLAN_WITHIN_REQUEST_LIMIT'),
                  (http(409), 'RESOURCE_CONFLICT', 'REFRESH_AND_REVALIDATE_PRECONDITIONS'),
                  (http(412), 'RESOURCE_CONFLICT', 'REFRESH_AND_REVALIDATE_PRECONDITIONS'),
                  (sqlite3.OperationalError('private path'), 'DURABLE_STORAGE', 'RESTORE_DURABLE_STORAGE'),
                  (OSError(errno.EIO, 'private path'), 'DURABLE_STORAGE', 'RESTORE_DURABLE_STORAGE')]
        for i, (fault, category, recovery) in enumerate(faults):
            with self.subTest(category=category, index=i):
                job = self.store.create('owner', dict(self.fixture.request, request_id=f'fault-trial-{i}'))
                self.backend.step = Mock(side_effect=fault)
                self.service.tick(job['id'])
                self.reopen()
                saved = self.store.get(job['id'])
                self.assertEqual('NEEDS_INPUT', saved['state'])
                reason = saved['data']['blocked_reason']
                self.assertEqual(category, reason['failure_classification']['category'])
                self.assertEqual(recovery, reason['recovery_action'])
                self.assertFalse(reason['retryable'])
                self.assertNotIn('private ', json.dumps(public_job(saved)))
                self.assertEqual(job['request'], saved['request'])
                self.assertEqual(job['deadline'], saved['deadline'])
                self.service.tick(job['id'])
                self.assertEqual(1, self.backend.step.call_count)
                uncertain = classify_failure(fault, requires_reconciliation=True, transient=True)
                self.assertEqual('RECONCILE_REMOTE_OUTCOME', uncertain['recovery_action'])
                self.assertFalse(uncertain['authorizes_retry'])

    def test_storage_failure_is_typed_retained_and_not_retried(self):
        self.backend.step = Mock(side_effect=OSError(errno.ENOSPC, 'private storage path and credentials'))
        self.service.tick(self.job['id'])
        self.reopen()
        saved = self.store.get(self.job['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('ENGINEERING_DURABLE_STORAGE_UNAVAILABLE', saved['data']['blocked_reason']['code'])
        self.assertEqual('DURABLE_STORAGE', saved['data']['last_failure']['category'])
        self.assertEqual('RESTORE_DURABLE_STORAGE', saved['data']['blocked_reason']['recovery_action'])
        self.assertEqual('IMPLEMENT', saved['data']['last_failure']['stage'])
        self.assertNotIn('private storage', json.dumps(public_job(saved)))
        self.service.tick(self.job['id'])
        self.assertEqual(1, self.backend.step.call_count)

    def test_classification_never_turns_transient_unknown_write_into_retry(self):
        cases = [
            (TimeoutError('private'), {'transient': True}, 'TRANSPORT', 'TEMPORARY'),
            (ValueError('private'), {'rate_limited': True}, 'PROVIDER_QUOTA', 'TEMPORARY'),
            (ValueError('private'), {'model_readiness': True}, 'MODEL_READINESS', 'TEMPORARY'),
            (ValueError('private'), {'backend_readiness': True}, 'INFERENCE_TRANSPORT', 'TEMPORARY'),
            (sqlite3.DatabaseError('private'), {}, 'DURABLE_STORAGE', 'PREREQUISITE'),
            (ValueError('private'), {'http_status': 401}, 'AUTHENTICATION', 'PREREQUISITE'),
            (ValueError('private'), {'http_status': 402}, 'PROVIDER_CREDITS', 'PREREQUISITE'),
            (PermissionError('private'), {}, 'AUTHORIZATION', 'PREREQUISITE'),
            (ValueError('private'), {}, 'INPUT_CONTRACT', 'PERMANENT'),
        ]
        for error, options, category, condition in cases:
            with self.subTest(category=category):
                result = classify_failure(error, **options)
                self.assertEqual((category, condition), (result['category'], result['condition']))
                self.assertFalse(result['authorizes_retry'])
                self.assertTrue(result['requires_original_criterion_verification'])
                self.assertNotIn('private', json.dumps(result))
                uncertain = classify_failure(error, **options, requires_reconciliation=True)
                self.assertEqual('MUTATION_OUTCOME', uncertain['category'])
                self.assertEqual('RECONCILE_REMOTE_OUTCOME', uncertain['recovery_action'])
                self.assertFalse(uncertain['authorizes_retry'])


class SpecialistCheckpointTests(unittest.TestCase):
    def setUp(self):
        self.job = {'id': 'specialist-fixture', 'principal': 'test-owner',
                    'request': {'model': 'local-model', 'execution_mode': 'full',
                                'execution_binding_id': 'verified-route-a'},
                    'data': {'head_sha': 'a' * 40, 'tree': {}, 'files': {}, 'plan': {}}}
        self.tasks = [{'role': 'source explorer', 'evidence': {'focus': 'inspect source'}}]
        def save(job, value):
            job['data']['specialists'] = deepcopy(value)
        self.backend = SimpleNamespace(
            save_specialists=save, cancellation=Mock(return_value=threading.Event()), model=Mock())

    def test_malformed_model_response_recovers_and_checkpoint_is_binding_scoped(self):
        attempts = []
        def model(job, role, evidence):
            attempts.append(evidence['format_repair'])
            if len(attempts) == 1:
                raise ValueError('invalid structured response')
            return {'findings': ['bounded result ' + str(len(attempts))], 'paths': []}
        self.backend.model = Mock(side_effect=model)
        first = investigate(self.backend, self.job, self.tasks)
        self.assertEqual('COMPLETED', first[0]['status'])
        self.assertEqual(2, first[0]['calls'])
        self.assertEqual([False, True], attempts)
        self.assertEqual(first, investigate(self.backend, self.job, self.tasks))
        self.assertEqual(2, len(attempts))
        self.job['request']['execution_binding_id'] = 'verified-route-b'
        refreshed = investigate(self.backend, self.job, self.tasks)
        self.assertEqual(3, len(attempts))
        self.assertNotEqual(first[0]['findings'], refreshed[0]['findings'])

    def test_failed_format_checkpoint_is_retryable_without_claiming_success(self):
        self.backend.model.side_effect = ValueError('unusable response')
        rejected = investigate(self.backend, self.job, self.tasks)[0]
        self.assertEqual('FORMAT_REJECTED', rejected['status'])
        self.assertEqual([], rejected['findings'])
        self.assertEqual(2, rejected['calls'])
        self.backend.model.side_effect = None
        self.backend.model.return_value = {'findings': ['recovered'], 'paths': []}
        accepted = investigate(self.backend, self.job, self.tasks)[0]
        self.assertEqual('COMPLETED', accepted['status'])
        self.assertEqual(['recovered'], accepted['findings'])
        self.assertEqual('COMPLETED', self.job['data']['specialists']['results']['source explorer']['status'])

    def test_cancellation_stops_without_persisting_a_fake_result(self):
        cancelled = threading.Event()
        cancelled.set()
        self.backend.cancellation.return_value = cancelled
        with self.assertRaises(InterruptedError):
            investigate(self.backend, self.job, self.tasks)
        self.assertNotIn('specialists', self.job['data'])


if __name__ == '__main__':
    unittest.main()
