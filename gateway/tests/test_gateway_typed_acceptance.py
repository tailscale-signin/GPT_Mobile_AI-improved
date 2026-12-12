import base64
import copy
import hashlib
import io
import json
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.evidence import completion_gate
from v14.engineering import validate_request
from v14.engineering_acceptance import journal_receipts, producers
from v14.engineering_release_checks import verify as verify_release
from v14.engineering_validation import patch_identity
from v14.engineering_backend import GitHubEngineeringBackend
from v14.execution_binding import ExecutionBindingError
import test_gateway_v14_engineering as fixtures
import test_gateway_v16_preflight as preflight_fixtures


class TypedAcceptanceTests(unittest.TestCase):
    def setUp(self):
        self.requirement = {'id': 'behavior', 'type': 'BEHAVIOR_VERIFICATION', 'paths': ['unchanged.py'], 'checks': ['tests'],
                            'evidence': [{'kind': 'behavior_test', 'name': 'case'}]}
        self.job = {'id': 'job', 'request': {'repository': 'owner/repo', 'branch': 'feature', 'base': 'main',
                    'execution_binding_id': 'bind_' + 'a' * 32, 'acceptance': [self.requirement]},
                    'data': {'head_sha': 'a' * 40, 'merge_sha': 'b' * 40, 'result': {'merged': True, 'merge_sha': 'b' * 40}}}
        self.readiness = {'head_sha': 'a' * 40, 'checks_passed': True, 'changed_files': [],
                          'checks': [{'name': 'tests', 'required': True, 'status': 'SUCCESS'}]}
        self.receipt = {'requirement_id': 'behavior', 'kind': 'behavior_test', 'name': 'case', 'scope': 'behavior', 'status': 'PASSED',
                        'repository': 'owner/repo', 'branch': 'feature', 'head_sha': 'a' * 40, 'binding_id': 'bind_' + 'a' * 32,
                        'receipt_id': 'ev_observed', 'source': 'HOST_VALIDATION', 'trusted': True}

    def test_unchanged_behavior_passes_while_default_source_contract_keeps_changed_path_proof(self):
        observed = completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])
        self.assertTrue(observed['passed'])
        self.assertFalse(observed['requirements'][0]['changed_paths_required'])
        self.requirement.pop('type')
        self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])['passed'])
        self.readiness['changed_files'] = ['unchanged.py']
        self.assertTrue(completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])['passed'])

    def test_stale_authority_forged_producer_and_skipped_ci_never_verify(self):
        for change in ({'head_sha': 'c' * 40}, {'repository': 'other/repo'}, {'binding_id': 'old'},
                       {'branch': 'other'}, {'source': 'MODEL'}, {'trusted': False}, {'scope': 'build'}, {'status': 'SKIPPED'}):
            with self.subTest(change=change):
                self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[dict(self.receipt, **change)])['passed'])
        self.readiness['checks'][0]['status'] = 'SKIPPED'
        self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])['passed'])

    def test_all_typed_criteria_require_their_own_actual_producer_contract(self):
        contracts = [
            ('REMOTE_ACTION', 'api_receipt', 'remote_action', 'GITHUB_OPERATION_JOURNAL',
             {'authorized': True, 'outcome': 'CONFIRMED', 'operation_id': 'operation_original', 'dispatch_observed': True, 'remote_state_verified': True}),
            ('DEVICE_QUALIFICATION', 'device_trace', 'device', 'MANAGED_DEVICE_TRACE',
             {'executed': True, 'physical_device': True, 'device_id': 'physical-fixture', 'platform': 'android', 'execution_id': 'capture', 'artifact_sha256': 'd' * 64}),
            ('RELEASE_PUBLICATION', 'artifact', 'release', 'GITHUB_RELEASE_OBSERVATION',
             {'published': True, 'draft': False, 'prerelease': False, 'release_id': 7, 'tag': 'v1', 'asset_id': 8, 'asset_verified': True, 'digest': 'sha256:' + 'e' * 64}),
        ]
        for kind, evidence_kind, scope, source, proof in contracts:
            with self.subTest(kind=kind):
                self.requirement.update(type=kind, paths=[], evidence=[{'kind': evidence_kind, 'name': 'resource'}])
                receipt = dict(self.receipt, kind=evidence_kind, name='resource', scope=scope, source=source, target_sha='a' * 40)
                self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[receipt])['passed'])
                receipt.update(proof)
                self.assertTrue(completion_gate(self.job, self.readiness, semantic_receipts=[receipt])['passed'])
                if kind == 'RELEASE_PUBLICATION':
                    for value in (True, None, 0, 'false'):
                        self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[dict(receipt, prerelease=value)])['passed'])
                for field in proof:
                    incomplete = dict(receipt)
                    incomplete.pop(field)
                    self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[incomplete])['passed'], field)

    def test_post_merge_deferral_requires_an_approved_producer_and_never_claims_completion(self):
        release = {'id': 'release', 'type': 'RELEASE_PUBLICATION', 'phase': 'POST_MERGE', 'paths': [], 'checks': ['tests'],
                   'evidence': [{'kind': 'artifact', 'name': 'package.zip'}]}
        self.job['request']['acceptance'].append(release)
        result = completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])
        self.assertFalse(result['merge_ready'])
        self.job['data']['admission'] = {'typed_acceptance_producers': [{'requirement_id': 'release', 'type': 'RELEASE_PUBLICATION', 'name': 'package.zip', 'phase': 'POST_MERGE'}]}
        result = completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])
        self.assertTrue(result['merge_ready'])
        self.assertFalse(result['passed'])
        self.assertEqual(['release'], result['deferred_requirements'])
        self.assertFalse(completion_gate(self.job, self.readiness, merged=True, semantic_receipts=[self.receipt])['passed'])
        release['checks'].append('publish-validation')
        result = completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])
        self.assertFalse(result['merge_ready'])
        self.assertIn('Acceptance CI evidence missing: release', result['failures'])
        release['checks'].pop()
        self.requirement['type'] = 'SOURCE_CHANGE'
        self.assertFalse(completion_gate(self.job, self.readiness, semantic_receipts=[self.receipt])['merge_ready'])

    def test_request_cannot_defer_a_source_change_or_inject_an_evidence_receipt(self):
        request = dict(self.job['request'], objective='verify', model='local', request_id='verify')
        self.assertEqual('BEHAVIOR_VERIFICATION', validate_request(request)['acceptance'][0]['type'])
        for change in ({'type': 'SOURCE_CHANGE', 'phase': 'POST_MERGE'}, {'type': 'invented'},
                       {'receipt_id': 'ev_forged'}, {'type': 'REMOTE_ACTION'}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                validate_request(dict(request, acceptance=[dict(self.requirement, **change)]))

    def test_remote_2xx_requires_original_authorized_dispatch_and_matching_domain_result(self):
        producer = {'requirement_id': 'published', 'type': 'REMOTE_ACTION', 'name': 'publish_pull_request', 'phase': 'PRE_MERGE'}
        self.job['data'].update(pr=9, admission={'typed_acceptance_producers': [producer]})
        record = {'operation_id': 'operation_original', 'job_id': 'job', 'binding_id': self.job['request']['execution_binding_id'],
                  'state': 'COMPLETED', 'dispatched': True, 'http_status': 201, 'method': 'POST', 'path': '/repos/owner/repo/pulls',
                  'request_ref': 'intent', 'response_ref': 'response'}
        result = {'number': 9, 'head': {'sha': 'a' * 40, 'ref': 'feature'}, 'base': {'ref': 'main'}}
        values = {'intent': {'method': 'POST', 'path': record['path'],
                             'body': {'head': 'feature', 'base': 'main', 'draft': True}}, 'response': result}
        service = SimpleNamespace(operations=SimpleNamespace(page=lambda *_: {'operations': [record], 'has_more': False}),
                                  artifacts=SimpleNamespace(json_value=lambda _job, ref: values[ref]))
        self.assertEqual('operation_original', journal_receipts(service, self.job)[0]['operation_id'])
        for change in ({'dispatched': False}, {'state': 'UNKNOWN_OUTCOME'}, {'binding_id': 'another'}, {'job_id': 'another'}, {'http_status': 404}):
            original = record.copy()
            record.update(change)
            self.assertEqual([], journal_receipts(service, self.job))
            record.clear(); record.update(original)
        result['head']['sha'] = 'c' * 40
        self.assertEqual([], journal_receipts(service, self.job))

    def test_lost_remote_write_uses_its_matched_host_reconciliation_without_replay(self):
        from v14.engineering import record_verified_mutation_reconciliation
        producer = {'requirement_id': 'published', 'type': 'REMOTE_ACTION', 'name': 'publish_commit', 'phase': 'PRE_MERGE'}
        self.job['revision'] = 7
        record = {'operation_id': 'operation_original', 'job_id': 'job', 'binding_id': self.job['request']['execution_binding_id'],
                  'revision': 7, 'request_ref': {'result_ref': 'intent'},
                  'state': 'UNKNOWN_OUTCOME', 'dispatched': True, 'method': 'PATCH', 'path': '/repos/owner/repo/git/refs/heads/feature'}
        self.job['data'].update(admission={'typed_acceptance_producers': [producer]}, latest_operation=record)
        recovered = {'head_sha': 'c' * 40}
        values = {'intent': {'method': 'PATCH', 'path': record['path'], 'body': {'sha': 'c' * 40, 'force': False}},
                  'recovered': recovered}
        service = SimpleNamespace(operations=SimpleNamespace(page=lambda *_: {'operations': [record], 'has_more': False}),
                                  artifacts=SimpleNamespace(json_value=lambda _job, ref: values[ref['result_ref']]))
        self.assertEqual([], journal_receipts(service, self.job))
        record_verified_mutation_reconciliation(self.job, 'COMMIT', recovered, operation=record,
                                                result_ref={'result_ref': 'recovered'})
        self.job['data']['head_sha'] = 'c' * 40
        receipt = journal_receipts(service, self.job)[0]
        self.assertTrue(receipt['reconciled'])
        self.assertEqual('operation_original', receipt['operation_id'])
        self.assertEqual('UNKNOWN_OUTCOME', record['state'])
        proof = self.job['data']['mutation_reconciliations'][0]
        for change in ({'schema': 'gateway.mutation-reconciliation.v1'}, {'operation_revision': 8},
                       {'binding_sha256': 'wrong'}, {'request_ref_sha256': 'wrong'},
                       {'remote_result_sha256': 'wrong'}, {'replay_performed': True}):
            with self.subTest(change=change):
                self.job['data']['mutation_reconciliations'] = [dict(proof, **change)]
                self.assertEqual([], journal_receipts(service, self.job))
        self.job['data']['mutation_reconciliations'] = [proof, copy.deepcopy(proof)]
        self.assertEqual([], journal_receipts(service, self.job))
        self.job['data']['mutation_reconciliations'] = [proof]
        values['intent']['body']['force'] = True
        self.assertEqual([], journal_receipts(service, self.job))
        values['intent']['body']['force'] = False
        recovered['head_sha'] = 'd' * 40
        self.assertEqual([], journal_receipts(service, self.job))
        recovered['head_sha'] = 'c' * 40
        self.job['data']['head_sha'] = 'd' * 40
        self.assertEqual([], journal_receipts(service, self.job))


class TypedAcceptanceServiceTests(unittest.TestCase):
    setUp = fixtures.DurableEngineeringTests.setUp
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def test_app_preflight_adoption_round_trip_keeps_command_and_rechecks_the_exact_source(self):
        self.request.update(source_sha='a' * 40, source_branch=self.request['branch'])
        self.request['acceptance'][0].update(type='BEHAVIOR_VERIFICATION', paths=[])
        selection = {'number': 7, 'head_sha': 'a' * 40, 'base_sha': 'b' * 40}
        def preflight(value):
            blockers = [] if value.get('adopt_pr') else [{'reason_code': 'VERIFICATION_PR_REQUIRED'}]
            return {'ready': not blockers, 'blockers': blockers, 'acceptance': value['acceptance'], 'checks': {}}
        self.backend.verification_pull_request = Mock(return_value=selection)
        self.backend.preflight_access = Mock(return_value={'repository_access': 'ready'})
        with patch('v14.engineering_preflight.preflight', side_effect=preflight):
            observed = self.service.preflight_submission('owner', self.request)
            self.assertTrue(observed['ready'])
            self.assertEqual(selection, observed['adopt_pr'])
            # Android retains the exact structured target in its original saved
            # command, then submits these same JSON values after preflight.
            wire = json.loads(json.dumps(dict(self.request, acceptance=observed['acceptance'], adopt_pr=observed['adopt_pr'])))
            job = self.service.admit('owner', wire)
            self.assertEqual(self.request['request_id'], job['request']['request_id'])
            self.assertEqual(selection, self.store.get(job['id'])['request']['adopt_pr'])
            self.assertEqual(2, self.backend.preflight_access.call_count)
            self.assertTrue(all(call.args[0]['adopt_pr'] == selection for call in self.backend.preflight_access.call_args_list))
            self.backend.verification_pull_request.assert_called_once()
            self.backend.preflight_access.side_effect = ExecutionBindingError('EXISTING_PR_CHANGED', 'changed')
            with self.assertRaises(ExecutionBindingError):
                self.service.admit('owner', dict(wire, request_id='new-identity'))
            # Retrying an already admitted command reads its original receipt.
            self.assertEqual(job['id'], self.service.admit('owner', wire)['id'])

    def test_ambiguous_or_incomplete_adoption_keeps_the_original_preflight_blocker(self):
        self.request.update(source_sha='a' * 40, source_branch=self.request['branch'])
        self.request['acceptance'][0].update(type='BEHAVIOR_VERIFICATION', paths=[])
        result = {'ready': False, 'blockers': [{'reason_code': 'VERIFICATION_PR_REQUIRED'}],
                  'acceptance': self.request['acceptance'], 'checks': {}}
        self.backend.preflight_access = Mock()
        for failure in (None, ValueError('incomplete collection'), ExecutionBindingError('EXISTING_PR_CHANGED', 'changed')):
            self.backend.verification_pull_request = Mock(side_effect=failure) if isinstance(failure, Exception) else Mock(return_value=failure)
            with patch('v14.engineering_preflight.preflight', return_value=copy.deepcopy(result)):
                observed = self.service.preflight_submission('owner', self.request)
            self.assertFalse(observed['ready'])
            self.assertNotIn('adopt_pr', observed)
        self.backend.preflight_access.assert_not_called()

    def test_merge_approval_is_distinct_from_final_device_or_release_completion(self):
        self.request['acceptance'].append({'id': 'release', 'type': 'RELEASE_PUBLICATION', 'phase': 'POST_MERGE', 'paths': [],
                                           'checks': ['tests'], 'evidence': [{'kind': 'artifact', 'name': 'package.zip'}]})
        admission = {'ready': True, 'acceptance': self.request['acceptance'], 'typed_acceptance_producers': [
            {'requirement_id': 'release', 'type': 'RELEASE_PUBLICATION', 'phase': 'POST_MERGE', 'name': 'package.zip'}]}
        job = self.store.create('owner', self.request, admission=admission)
        for _ in range(7):
            self.service.tick(job['id'])
        ready = self.store.get(job['id'])
        self.assertEqual('MERGE_READY', ready['state'])
        self.assertTrue(ready['data']['completion_verification']['merge_ready'])
        self.assertFalse(ready['data']['completion_verification']['passed'])
        self.service.approve(job['id'], 'owner', ready['revision'], 7, 'a' * 40)
        self.service.tick(job['id'])
        self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertFalse(saved['data']['completion_verification']['passed'])
        self.assertEqual(['release'], saved['data']['completion_verification']['remaining_requirements'])

    def test_unchanged_verification_reaches_completion_without_implement_commit_or_merge(self):
        self.request.update(source_sha='a' * 40, source_branch=self.request['branch'],
                            adopt_pr={'number': 7, 'head_sha': 'a' * 40, 'base_sha': 'b' * 40})
        self.request['acceptance'][0].update(type='BEHAVIOR_VERIFICATION', paths=['existing.py'])
        self.backend.evidence['changed_files'] = []
        self.backend.evidence['draft'] = True
        original = self.backend.step
        def observed(job, phase):
            value = original(job, phase)
            if phase == 'PLAN':
                value['pr'] = 7
            if phase == 'REVIEW':
                value['local_validation'].update(status='PASSED', source_sha=job['data']['head_sha'],
                                                  patch_identity=patch_identity(job['data']['head_sha'], []))
            return value
        self.backend.step = observed
        job = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('COMPLETED', saved['state'], saved.get('message'))
        self.assertTrue(saved['data']['completion_verification']['passed'])
        self.assertEqual(['PLAN', 'READ', 'REVIEW', 'inspect'], self.backend.calls)
        self.assertEqual([], saved['data'].get('changes', []))
        self.assertTrue(saved['data']['final_report']['verification_only'])
        self.assertEqual('COMPLETED', saved['data']['final_report']['terminal_receipt']['status'])

    def test_forged_or_other_jobs_receipt_ids_cannot_complete_the_production_gate(self):
        self.request['acceptance'][0]['type'] = 'BEHAVIOR_VERIFICATION'
        job = self.store.create('owner', self.request)
        job['data']['head_sha'] = 'a' * 40
        payload = {'requirement_id': 'build-fix', 'kind': 'behavior_test', 'name': 'build-fix', 'scope': 'behavior', 'status': 'PASSED',
                   'source': 'HOST_VALIDATION', 'trusted': True, 'repository': self.request['repository'], 'branch': self.request['branch'],
                   'head_sha': 'a' * 40, 'binding_id': self.request['execution_binding_id']}
        foreign = self.service.evidence.append({'id': 'other-job'}, 'requirement_evidence', payload)
        job['data']['requirement_evidence_refs'] = ['ev_forged', foreign['receipt_id']]
        self.assertFalse(self.service.completion_verification(job, self.backend.evidence)['passed'])


class TypedArtifactProducerTests(unittest.TestCase):
    def setUp(self):
        self.workflow = b'name: trusted qualification\n'
        self.binary = b'verified build artifact fixture'
        self.binary_hash = hashlib.sha256(self.binary).hexdigest()
        common = {'artifact': 'proofs', 'report_path': 'proof.json', 'workflow_sha256': hashlib.sha256(self.workflow).hexdigest(), 'phase': 'POST_MERGE'}
        self.device = dict(common, requirement_id='device', type='DEVICE_QUALIFICATION', name='device-run', job_name='physical android', runner_group='trusted-physical')
        self.release = dict(common, requirement_id='release', type='RELEASE_PUBLICATION', name='package.zip', tag='v1')
        self.cfg = {'artifacts': [{'workflow': '.github/workflows/qualify.yml', 'name': 'proofs', 'maximum_bytes': 100000}],
                    'installation_checks': [], 'smoke_checks': []}
        self.policy = {'commands': [['approved']], 'post_merge': self.cfg, 'acceptance_producers': [self.device, self.release]}
        self.job = {'request': {'repository': 'owner/repo', 'base': 'main'}, 'data': {'head_sha': 'a' * 40, 'merge_sha': 'b' * 40,
                    'admission': {'post_merge_contract': self.cfg, 'typed_acceptance_producers': [self.device, self.release]}}}
        self.job['data']['admission']['policy_sha256'] = hashlib.sha256(json.dumps(self.policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        self.report = {'schema': 'gateway.typed-acceptance.v1', 'repository': 'owner/repo', 'source_sha': 'b' * 40, 'run_id': 3, 'run_attempt': 2,
                       'device': {'status': 'PASSED', 'executed': True, 'physical_device': True, 'job_id': 5, 'device_id': 'fixture-device',
                                  'platform': 'android', 'execution_id': 'measured-run', 'artifact_path': 'build/package.zip', 'artifact_sha256': self.binary_hash},
                       'assets': [{'name': 'package.zip', 'path': 'build/package.zip', 'digest': 'sha256:' + self.binary_hash, 'size': len(self.binary)}]}
        self.runs = {'.github/workflows/qualify.yml': {'id': 3, 'run_attempt': 2, 'run_started_at': '2026-11-28T01:00:00Z',
                     'head_sha': 'b' * 40, 'head_branch': 'main', 'head_repository': {'full_name': 'owner/repo'},
                     'path': '.github/workflows/qualify.yml', 'event': 'push', 'status': 'completed', 'conclusion': 'success'}}
        self.remote_release = {'id': 7, 'draft': False, 'prerelease': False, 'published_at': '2026-11-28T02:00:00Z', 'tag_name': 'v1',
                               'assets': [{'id': 8, 'name': 'package.zip', 'state': 'uploaded', 'digest': 'sha256:' + self.binary_hash, 'size': len(self.binary)}]}
        self.runner = {'id': 5, 'name': 'physical android', 'runner_group_name': 'trusted-physical', 'runner_id': 11, 'status': 'completed', 'conclusion': 'success'}
        self.tag_sha = 'b' * 40
        self.backend = SimpleNamespace(root=lambda _: '/repos/owner/repo', api=self.api, paged=self.paged)

    def api(self, path, **kwargs):
        if '/contents/' in path:
            return {'encoding': 'base64', 'content': base64.b64encode(self.workflow).decode()}
        if '/releases/tags/' in path:
            return self.remote_release
        if '/git/ref/tags/' in path:
            return {'object': {'type': 'commit', 'sha': self.tag_sha}}
        raise AssertionError(path)

    def paged(self, path, key, job):
        if key == 'jobs':
            return [self.runner]
        self.assertEqual('artifacts', key)
        return [{'id': 9, 'name': 'proofs', 'expired': False, 'created_at': '2026-11-28T01:01:00Z',
                 'digest': 'sha256:' + hashlib.sha256(self.raw).hexdigest(), 'size_in_bytes': len(self.raw)}]

    def verify(self):
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, 'w') as archive:
            archive.writestr('proof.json', json.dumps(self.report))
            archive.writestr('build/package.zip', self.binary)
        self.raw = stream.getvalue()
        with patch('v14.engineering_validation.load_policy', return_value=(self.policy, None, None, self.policy['commands'], [])), \
                patch('v14.engineering_release_checks.download', return_value=self.raw):
            return verify_release(self.backend, self.job, self.runs)

    def test_real_producer_chain_requires_workflow_artifact_device_and_published_asset_identity(self):
        result = self.verify()
        self.assertEqual('PASSED', result['status'])
        self.assertTrue(result['device_tested'])
        self.assertEqual(['MANAGED_DEVICE_TRACE', 'GITHUB_RELEASE_OBSERVATION'], [row['source'] for row in result['requirement_evidence']])
        self.assertEqual(['b' * 40, 'b' * 40], [row['target_sha'] for row in result['requirement_evidence']])

    def test_model_claims_wrong_runner_stale_attempt_and_changed_workflow_are_rejected(self):
        for select, change in ((lambda: self.report, {'run_attempt': 1}), (lambda: self.report, {'source_sha': 'c' * 40}),
                               (lambda: self.report['device'], {'physical_device': False}), (lambda: self.report['device'], {'executed': False}),
                               (lambda: self.report['device'], {'artifact_sha256': 'e' * 64}),
                               (lambda: self.runner, {'runner_group_name': 'untrusted'}), (lambda: self.runner, {'conclusion': 'skipped'}),
                               (lambda: self.runs['.github/workflows/qualify.yml'], {'head_sha': 'c' * 40}),
                               (lambda: self.remote_release, {'draft': True}), (lambda: self.remote_release['assets'][0], {'digest': 'sha256:' + 'e' * 64})):
            with self.subTest(change=change):
                target = select()
                original = copy.deepcopy(target)
                target.update(change)
                self.assertEqual('BLOCKED', self.verify()['status'])
                target.clear(); target.update(original)
        self.tag_sha = 'c' * 40
        self.assertEqual('BLOCKED', self.verify()['status'])
        self.tag_sha = 'b' * 40
        self.workflow += b'changed\n'
        self.assertEqual('BLOCKED', self.verify()['status'])

    def test_prerelease_or_unknown_release_status_never_qualifies_full_publication(self):
        for value in (True, None, 0, 'false'):
            with self.subTest(value=value):
                self.remote_release['prerelease'] = value
                self.assertEqual('BLOCKED', self.verify()['status'])
        self.remote_release.pop('prerelease')
        self.assertEqual('BLOCKED', self.verify()['status'])
        self.remote_release['prerelease'] = False
        result = self.verify()
        self.assertEqual('PASSED', result['status'])
        self.assertIs(result['requirement_evidence'][1]['prerelease'], False)

    def test_self_reported_digest_cannot_replace_actual_verified_build_bytes(self):
        self.report['assets'][0]['digest'] = 'sha256:' + 'e' * 64
        self.remote_release['assets'][0]['digest'] = 'sha256:' + 'e' * 64
        self.assertEqual('BLOCKED', self.verify()['status'])
        self.report['assets'] = 'forged inventory'
        self.assertEqual('BLOCKED', self.verify()['status'])

    def test_policy_cannot_turn_a_generic_check_label_into_device_or_release_evidence(self):
        self.assertEqual([self.device, self.release], producers(self.policy))
        for field in ('artifact', 'workflow_sha256', 'runner_group', 'job_name'):
            policy = copy.deepcopy(self.policy)
            policy['acceptance_producers'][0].pop(field)
            with self.subTest(field=field), self.assertRaises(ValueError):
                producers(policy)

    def test_unrequested_configured_producers_never_extend_an_accepted_task(self):
        self.job['data']['admission']['typed_acceptance_producers'] = []
        result = self.verify()
        self.assertEqual('PASSED', result['status'])
        self.assertEqual([], result['requirement_evidence'])
        self.assertFalse(result['device_tested'])


class TypedPreflightTests(unittest.TestCase):
    setUp = preflight_fixtures.EngineeringPreflightTests.setUp
    probe = preflight_fixtures.EngineeringPreflightTests.probe
    check = preflight_fixtures.EngineeringPreflightTests.check

    def test_selected_revision_lookup_requires_one_complete_same_repository_pull_request(self):
        request = dict(self.request, source_branch=self.request['branch'], acceptance=[dict(self.requirement, type='BEHAVIOR_VERIFICATION', paths=[])])
        pull = {'number': 7, 'state': 'open', 'draft': True, 'html_url': 'https://github.com/owner/repo/pull/7',
                'head': {'sha': self.sha, 'ref': request['branch'], 'repo': {'full_name': 'owner/repo'}},
                'base': {'sha': 'b' * 40, 'ref': 'main', 'repo': {'full_name': 'owner/repo'}}}
        with patch.dict('os.environ', {'GATEWAY_ENGINEERING_GITHUB_HOST': 'github.com',
                                       'GATEWAY_ENGINEERING_GITHUB_STORAGE_ORIGINS': ''}):
            backend = GitHubEngineeringBackend(SimpleNamespace())
        backend.api = Mock()
        with self.assertRaises(PermissionError):
            backend.verification_pull_request(dict(request, github_host='different.example.com'))
        backend.api.assert_not_called()
        backend.api = Mock(side_effect=[[{'number': 7}], copy.deepcopy(pull)])
        self.assertEqual({'number': 7, 'head_sha': self.sha, 'base_sha': 'b' * 40}, backend.verification_pull_request(request))
        self.assertIn('head=owner%3Afeature%2Fjob&base=main&per_page=100&page=1', backend.api.call_args_list[0].args[0])
        self.assertEqual('/repos/owner/repo/pulls/7', backend.api.call_args_list[1].args[0])
        for rows in ([], [{'number': 7}, {'number': 8}]):
            backend.api = Mock(return_value=rows)
            self.assertIsNone(backend.verification_pull_request(request))
            self.assertEqual(1, backend.api.call_count)
        backend.api = Mock(return_value=[{'number': 7}] * 100)
        with self.assertRaises(ValueError):
            backend.verification_pull_request(request)
        for side, key, value in (('head', 'sha', 'c' * 40), ('head', 'ref', 'other'), ('base', 'ref', 'other'),
                                 ('head', 'repo', {'full_name': 'fork/repo'}), ('base', 'repo', {'full_name': 'other/repo'})):
            changed = copy.deepcopy(pull)
            changed[side][key] = value
            backend.api = Mock(side_effect=[[{'number': 7}], changed])
            with self.assertRaises(ExecutionBindingError):
                backend.verification_pull_request(request)
        backend.api = Mock()
        self.assertIsNone(backend.verification_pull_request(dict(request, draft_repair={'pull_number': 7})))
        self.assertIsNone(backend.verification_pull_request(dict(request, source_branch='another')))
        self.assertIsNone(backend.verification_pull_request(dict(request, branch='main', source_branch='main')))
        backend.api.assert_not_called()

    def test_only_requested_host_approved_typed_producers_are_admitted(self):
        remote = {'id': 'publish', 'type': 'REMOTE_ACTION', 'paths': [], 'checks': ['tests'],
                  'evidence': [{'kind': 'api_receipt', 'name': 'publish_pull_request'}]}
        self.policy['acceptance_producers'] = [
            {'requirement_id': 'publish', 'type': 'REMOTE_ACTION', 'phase': 'PRE_MERGE', 'name': 'publish_pull_request'},
            {'requirement_id': 'other', 'type': 'REMOTE_ACTION', 'phase': 'POST_MERGE', 'name': 'merge_pull_request'}]
        result = self.check(dict(self.request, acceptance=[self.requirement, remote]))
        self.assertTrue(result['ready'], result['blockers'])
        self.assertEqual([self.policy['acceptance_producers'][0]], result['typed_acceptance_producers'])
        self.policy['acceptance_producers'] = []
        result = self.check(dict(self.request, acceptance=[self.requirement, remote]))
        self.assertFalse(result['ready'])
        self.assertIn('TYPED_ACCEPTANCE_PRODUCER_REQUIRED', [item['reason_code'] for item in result['blockers']])

    def test_unchanged_verification_preflight_requires_exact_adoption_and_real_case_mapping(self):
        request = dict(self.request, source_branch=self.request['branch'], acceptance=[dict(self.requirement, type='BEHAVIOR_VERIFICATION', paths=[])])
        self.assertIn('VERIFICATION_PR_REQUIRED', [row['reason_code'] for row in self.check(request)['blockers']])
        request['adopt_pr'] = {'number': 7, 'head_sha': self.sha, 'base_sha': 'b' * 40}
        self.assertTrue(self.check(request)['ready'])
        self.policy['acceptance_map'] = []
        self.assertFalse(self.check(request)['ready'])

    def test_desktop_save_and_reload_preserve_the_typed_producer_contract(self):
        from desktop.repository_validation import CUSTOM_PROFILE, defaults, entry_from_options, options_for
        options = defaults(self.root, 'owner/repo')
        options.update(profile=CUSTOM_PROFILE, commands=[['approved']], allowed_checks=['tests'],
                       acceptance_producers=[{'requirement_id': 'publish', 'type': 'REMOTE_ACTION', 'phase': 'PRE_MERGE', 'name': 'publish_pull_request'}])
        entry = entry_from_options(options)
        reloaded = options_for(self.root, 'owner/repo', {'owner/repo': entry})
        self.assertEqual(options['acceptance_producers'], reloaded['acceptance_producers'])
