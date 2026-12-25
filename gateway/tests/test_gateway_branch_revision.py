"""Revision transitions through Gateway's durable supervisor and bounded PR review."""
import copy
import json
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_v14_engineering as durable
import test_gateway_v14_engineering_backend as provider
from v14.engineering import public_job
from v14.engineering_backend import GitHubEngineeringBackend
from v14.engineering_report import build_report
from v14.engineering_validation import patch_identity
from v14.evidence import completion_gate, observation_failure
from v14.pull_change_review import current_review, record_findings, review_changes

OLD, BASE, NEW = 'a' * 40, 'b' * 40, 'c' * 40


class BranchRevisionTests(unittest.TestCase):
    def setUp(self):
        self.fixture = durable.DurableEngineeringTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.tearDown)
        self.store, self.backend, self.service = self.fixture.store, self.fixture.backend, self.fixture.service
        self.real = GitHubEngineeringBackend(SimpleNamespace())
        self.real.identity = Mock()
        self.real.ref = Mock(return_value=NEW)
        self.files = [{'filename': 'docs/topic.md', 'status': 'added', 'patch': 'private diff'}]
        self.real.api = Mock(return_value={'status': 'ahead', 'merge_base_commit': {'sha': OLD}, 'files': self.files})
        self.backend.reconcile_ci_head = self.real.reconcile_ci_head
        self.backend.evidence['head_sha'] = NEW

    def start(self):
        job, lease, _ = self.store.claim(self.store.create('owner', self.fixture.request)['id'])
        job['data'].update(head_sha=OLD, base_sha=BASE, pr=7, changed_paths=['file'], plan={'paths': ['src/a.kt']},
                           tree={'file': {}}, files={'src/read.kt': {}}, graph_retrieval={'indexed_sha': OLD},
                           changes=[{'path': 'src/edited.kt'}], read_batch={'id': 'old'}, workspace_context_pack={'old': True},
                           workspace_check_executions=3, workspace_iterations=6, workspace_workers={},
                           local_validation={'status': 'PASSED', 'source_sha': OLD}, branch_validated_head=OLD,
                           criterion_receipts={'old': {}}, ci={'head_sha': OLD}, review={'approved': True})
        self.store.complete(job, lease, 'CI', {})
        return job['id']

    def tick(self, uid):
        self.service.tick(uid)
        return self.store.get(uid)

    def test_adoption_discards_old_selections_and_rechecks_original_contract(self):
        uid = self.start()
        job = self.tick(uid)
        data = job['data']
        self.assertEqual(NEW, data['head_sha'])
        self.assertEqual('DISJOINT', data['branch_change_review']['state'])
        self.assertEqual([], data['plan']['paths'])
        self.assertEqual((3, 6), (data['workspace_check_executions'], data['workspace_iterations']))
        for key in ('tree', 'files', 'graph_retrieval', 'changes', 'read_batch', 'workspace_context_pack',
                    'ci', 'review', 'criterion_receipts', 'local_validation', 'branch_validated_head'):
            self.assertNotIn(key, data)
        self.assertEqual(['file', 'src/a.kt', 'src/edited.kt', 'src/read.kt'], data['reconciliation_scope'])
        self.backend.validate_reconciled_head = Mock(return_value={
            'status': 'PASSED', 'scope': 'complete', 'source_sha': NEW, 'patch_identity': patch_identity(NEW, []),
            'requirement_evidence': [{'requirement_id': 'unrelated', 'kind': 'behavior_test', 'name': 'unrelated',
                                      'scope': 'behavior', 'status': 'PASSED'}]})
        self.assertEqual(NEW, self.tick(uid)['data']['branch_validated_head'])
        saved = self.tick(uid)
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual(['build-fix'], saved['data']['completion_verification']['remaining_requirements'])
        self.assertEqual(['inspect'] * 3, self.backend.calls)

    def test_conflict_persists_bounded_review_and_revokes_old_green(self):
        self.files[:] = [{'filename': 'dst.kt', 'previous_filename': 'SRC/Read.kt', 'status': 'renamed',
                          'patch': 'private diff'}, {'filename': 'src', 'status': 'modified'}]
        self.files.extend({'filename': f'.github/workflows/{n}.yml', 'status': 'added'} for n in range(13))
        job = self.tick(self.start())
        self.assertEqual('NEEDS_INPUT', job['state'])
        self.assertEqual(OLD, job['data']['head_sha'])
        for key in ('ci', 'readiness', 'review', 'branch_validated_head', 'local_validation'):
            self.assertNotIn(key, job['data'])
        review = public_job(job)['branch_change_review']
        self.assertEqual((15, 12, 'CONFLICT'), (review['conflict_count'], len(review['conflicts']), review['state']))
        self.assertEqual(review, build_report(job, job['state'], {})['branch_change_review'])
        self.assertNotIn('private diff', json.dumps(review))
        self.assertFalse(review['remote_mutation'])
        self.real.ref.assert_not_called()

    def test_malformed_inventory_and_unsettled_workers_cannot_be_adopted(self):
        job = self.store.get(self.start())
        for row, expected in (({'filename': 'doc', 'previous_filename': 'SRC/a.kt', 'status': 'modified'}, 'CONFLICT'),
                              ({'filename': 'src/edited.kt/child', 'status': 'added'}, 'CONFLICT'),
                              ({'filename': 'src', 'status': 'removed'}, 'CONFLICT'),
                              ({'filename': 'build.gradle.kts', 'status': 'modified'}, 'CONFLICT'),
                              ({'filename': 'doc', 'status': 'copied'}, 'INVALID_INVENTORY'),
                              ({'filename': '../file', 'status': 'modified'}, 'INVALID_INVENTORY'),
                              ({'filename': 'file', 'status': 'unknown'}, 'INVALID_INVENTORY')):
            with self.subTest(row=row):
                self.files[:] = [row]
                self.assertIsNone(self.real.reconcile_ci_head(job, self.backend.evidence))
                self.assertEqual(expected, job['data']['branch_change_review']['state'])
        self.files.clear()
        self.assertIsNone(self.real.reconcile_ci_head(job, self.backend.evidence))
        self.assertEqual('INVENTORY_UNPROVEN', job['data']['branch_change_review']['state'])
        job['data']['workspace_workers'] = {'editor': {'state': 'OUTCOME_UNKNOWN'}}
        self.real.api.reset_mock()
        self.assertIsNone(self.real.reconcile_ci_head(job, self.backend.evidence))
        self.assertEqual('WORKER_OUTCOME_PENDING', job['data']['branch_change_review']['state'])
        self.real.api.assert_not_called()

    def test_branch_move_during_checkout_cannot_supply_a_pass(self):
        job = self.tick(self.start())
        self.real.api.return_value = {'sha': NEW, 'tree': {'sha': 'e' * 40}}
        self.real.ref.return_value = 'f' * 40
        self.real.token, self.real.cancellation = Mock(), Mock()
        self.backend.validate_reconciled_head = self.real.validate_reconciled_head
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_backend.validate_checkout',
                return_value={'status': 'PASSED', 'scope': 'complete', 'source_sha': NEW,
                              'patch_identity': patch_identity(NEW, [])}) as validation:
            saved = self.tick(job['id'])
        self.assertEqual([], validation.call_args.args[1])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('STALE', saved['data']['local_validation']['status'])
        self.assertNotIn('branch_validated_head', saved['data'])

    def test_same_head_changed_review_evidence_retires_pending_and_granted_approval(self):
        self.backend.evidence['head_sha'] = OLD
        for stage in ('before', 'after'):
            self.fixture.request['request_id'] = stage
            self.backend.evidence['changed_files'] = ['file']
            job = self.fixture.ready()
            def approve():
                self.service.approve(job['id'], 'owner', job['revision'], 7, OLD)
            if stage == 'after':
                approve()
            self.backend.evidence['changed_files'].append('unreviewed.py')
            if stage == 'before':
                with self.assertRaisesRegex(ValueError, 'changed since review'):
                    approve()
            else:
                self.tick(job['id'])
            saved = self.store.get(job['id'])
            self.assertEqual('CI', saved['state'])
            self.assertIsNone(saved.get('approval'))
            self.assertNotIn('completion_verification', saved['data'])
            self.assertNotIn('merge', self.backend.calls)

    def test_wrong_base_or_pull_cannot_promote_a_green_draft(self):
        self.backend.evidence.update(head_sha=OLD, base_sha='d' * 40, draft=True)
        job = self.tick(self.start())
        self.assertEqual('NEEDS_INPUT', job['state'])
        self.assertIsNone(job.get('approval'))
        self.assertNotIn('readiness', job['data'])
        self.assertTrue(observation_failure(dict(self.backend.evidence, base_sha=BASE, pr=42), job))


class ChangeReviewTests(unittest.TestCase):
    def setUp(self):
        self.fixture = provider.EngineeringBackendTests()
        self.fixture.setUp()
        self.job = self.fixture.job
        self.job['request']['acceptance'] = [{'id': 'repair', 'paths': ['current_fix.kt'], 'checks': [self.fixture.check['name']]}]

    def test_mutable_context_and_file_receipts_cannot_verify_a_different_observation(self):
        self.fixture.pages = [[dict(self.fixture.check, name=f'optional-{page}-{i}', isRequired=False)
                               for i in range(100)] for page in range(25)]
        self.fixture.pages[-1][-1] = self.fixture.check
        original = self.fixture.backend.inspect(self.job)
        self.assertEqual(2500, original['check_inventory']['context_count'])
        self.assertEqual(128 + 1, len(original['checks']))
        row = dict(requirement_id='repair', trusted=True, source='HOST_VALIDATION', receipt_id='test', head_sha=OLD,
                   repository='owner/repo', branch='feature/job', kind='behavior_test', name='repair', scope='behavior', status='PASSED')
        def gate(observation):
            return completion_gate(self.job, observation, semantic_receipts=[row])
        self.assertTrue(gate(original)['merge_ready'], gate(original)['failures'])
        for section, changes in [('completeness', {'expected_count': 2499}), ('completeness', {'base_sha': NEW}),
                                 ('completeness', {'repository': 'other/repo'}), ('completeness', {'pages': 24}),
                                 ('check_inventory', {'first_page_revalidated': False}), ('check_inventory', {'aggregate_conflict': True}),
                                 ('changed_file_coverage', {'remote_revision_revalidated': False}),
                                 ('changed_file_coverage', {'renamed': {'current_fix.kt': 'other.kt'}}),
                                 ('changed_file_coverage', {'head_sha': NEW}), ('changed_file_coverage', {'observed_unique': 1})]:
            with self.subTest(section=section, changes=changes):
                observation = copy.deepcopy(original)
                target = observation['check_inventory'] if section == 'completeness' else observation
                target[section].update(changes)
                result = gate(observation)
                self.assertFalse(result['merge_ready'])
                self.assertEqual([], result['verified_requirements'])
                self.assertEqual('STALE', result['requirements'][0]['status'])
        self.job['principal'] = 'another-owner'
        self.assertFalse(gate(original)['passed'])

    def observation(self, paths, head=OLD, previous=None, complete=True):
        self.job['data']['head_sha'] = head
        coverage = dict(head_sha=head, base_sha=BASE, source='GITHUB_PR_FILES', expected=len(paths), complete=complete,
                        renamed=previous or {})
        result = dict(pr=7, base_sha=BASE, head_sha=head, changed_file_coverage=coverage, changed_files=paths)
        result['change_review'] = review_changes(self.job, result)
        self.job['data']['readiness'] = result
        return result

    def test_review_links_renames_and_distinguishes_mapping_from_behavior_evidence(self):
        request = self.job['request']
        request['review_scope_paths'] = ['src/', 'current_fix.kt']
        self.observation(['current_fix.kt', 'src/a #1.kt'], previous={'src/a #1.kt': 'old/place.kt'})
        data = self.job['data']
        summary = current_review(data)
        self.assertEqual({'OUTSIDE_SCOPE': 1, 'NO_DECLARED_BEHAVIOR_TEST': 1}, summary['findings']['counts'])
        source = summary['findings']['items'][0]['source']
        self.assertIn('/' + OLD + '/src/a%20%231.kt', source['url'])
        self.assertIn('/' + BASE + '/old/place.kt', source['previous']['url'])
        self.assertEqual(['repair'], summary['behavior_review']['missing_current_test_evidence'])
        receipt = {'id': 'repair', 'status': 'BEHAVIOR_VERIFIED', 'receipt_ids': ['proof'], 'head_sha': NEW}
        data['completion_verification'] = {'requirements': [receipt]}
        self.assertEqual([], current_review(data)['behavior_review']['verified'])
        receipt['head_sha'] = OLD
        self.assertEqual(['repair'], current_review(data)['behavior_review']['verified'])
        self.assertNotIn('behavior_review', data['readiness']['change_review'])
        data['head_sha'] = NEW
        self.assertIsNone(current_review(data))

    def test_only_comparable_complete_scans_retire_review_findings(self):
        data = self.job['data']
        original = self.observation(['current_fix.kt', 'other.py', 'extra.md'])
        first = record_findings(data, original)
        self.assertEqual(3, len(first['new']))
        self.assertIsNone(record_findings(data, original))
        self.assertIsNone(record_findings(data, self.observation([], NEW, complete=False)))
        self.assertNotIn('finding_history', current_review(data))
        next_scan = record_findings(data, self.observation(['other.py'], NEW))
        self.assertEqual((1, 2), (len(next_scan['addressed']), len(next_scan['continuing'])))
        self.assertEqual(next_scan, current_review(data)['finding_history'])
        self.job['request']['review_scope_paths'] = ['other.py']
        moved = record_findings(data, self.observation([], 'd' * 40))
        self.assertIsNone(moved['previous_head'])
        self.assertEqual([], moved['addressed'])

    def test_truncation_never_resolves_a_missing_sample(self):
        data = self.job['data']
        record_findings(data, self.observation(['z.py']))
        large = self.observation([f'path{i}.py' for i in range(2700)] + ['z.py'], NEW)
        history = record_findings(data, large)
        self.assertEqual(5402, history['outstanding_count'])
        self.assertIsNone(history['addressed'])
        self.assertEqual(32, len(history['outstanding']))
        self.assertEqual(12, len(current_review(data)['source_locations']))


class FullValidationTests(unittest.TestCase):
    def setUp(self):
        import hashlib
        import test_gateway_v14_validation as isolated
        from v14.engineering_validation import validate_policy_entry
        fixture = isolated.IsolatedValidationTests()
        commands = [fixture.emit_report(fixture.REPORT), fixture.emit_report(fixture.REPORT)]
        self.mapping = [{'requirement_id': f'change-{n}', 'command_index': n, 'case_id': 'Fixture.behavior',
                         'scope': 'behavior', 'report_path': 'reports/behavior.xml'} for n in range(2)]
        changes = [{'path': 'source.txt', 'content': 'changed'}]
        self.result = fixture.validate_fixture(commands, self.mapping, changes=changes)
        policy = dict(image=self.result['image'], mirror='/fixture', commands=commands, acceptance_map=self.mapping)
        self.policy = validate_policy_entry(policy)
        digest = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        self.job = {'id': 'engineering', 'request': {'repository': 'owner/repo', 'branch': 'work',
                    'acceptance': [{'id': 'change-0', 'paths': ['source.txt'], 'checks': ['tests'],
                                    'evidence': [{'kind': 'behavior_test', 'name': 'Fixture.behavior'}]}]},
                    'data': {'admission': {'ready': True, 'policy_sha256': digest}, 'changes': changes,
                             'local_validation': self.result, 'review': {'approved': True}, 'head_sha': self.result['source_sha']}}

    def test_full_contract_checks_commands_reports_source_and_original_case(self):
        from v14.engineering_validation import verify_full_validation
        def verify(result):
            return verify_full_validation(self.job, self.job['data']['changes'], result)
        with patch('v14.engineering_validation.load_policy', return_value=self.policy):
            proof = verify(self.result)
            self.assertEqual((2, 2, 'HOST_VALIDATION'), (proof['command_count'], proof['case_count'], proof['producer']))
            for change in (dict(source_sha=NEW), dict(image='replacement'), dict(complete_validation=False),
                           dict(commands=self.result['commands'][::-1]), dict(commands=self.result['commands'][:1]),
                           dict(requirement_evidence=self.result['requirement_evidence'][1:])):
                with self.subTest(field=next(iter(change))), self.assertRaises(ValueError):
                    verify(dict(self.result, **change))
            self.job['request']['acceptance'][0]['evidence'][0]['name'] = 'different-case'
            with self.assertRaisesRegex(ValueError, 'Original acceptance'):
                verify(self.result)

    def test_same_model_approval_cannot_publish_with_disputed_case_or_changed_policy(self):
        backend = GitHubEngineeringBackend(SimpleNamespace())
        backend.identity, backend.api, backend.ref = Mock(), Mock(), Mock()
        with patch('v14.engineering_validation.load_policy', return_value=self.policy):
            changed = copy.deepcopy(self.result)
            changed['commands'][1]['report_snapshots']['reports/behavior.xml']['cases']['Fixture.behavior'] = 'FAILED'
            self.job['data']['local_validation'] = changed
            with self.assertRaisesRegex(ValueError, 'Named test'):
                backend.step(self.job, 'COMMIT')
            self.job['data']['local_validation'] = self.result
            self.job['data']['admission']['policy_sha256'] = 'e' * 64
            with self.assertRaisesRegex(ValueError, 'admitted policy'):
                backend.step(self.job, 'COMMIT')
        backend.api.assert_not_called()
        backend.ref.assert_not_called()
