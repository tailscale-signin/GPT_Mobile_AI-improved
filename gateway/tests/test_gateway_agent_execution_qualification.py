"""Production agent journal/candidate qualification with controlled worker transport.

SQLite, encrypted artifacts, patch attribution and the full validation verifier
are real. The provider is a fixture; these tests do not qualify a live vendor.
"""
import base64
import copy
import hashlib
import json
from pathlib import Path
import subprocess
import sys
from unittest import TestCase
from unittest.mock import Mock, patch

import test_gateway_agent_adapters as fixture
from v14.agent_runs import AgentRuns
from v14.engineering_validation import behavior_receipts, capture_behavior_reports, patch_identity, validate_policy_entry


class AgentExecutionQualificationTests(TestCase):
    setUp = fixture.DurableAgentTests.setUp
    action = fixture.DurableAgentTests.action
    qualify = fixture.DurableAgentTests.qualify
    start = fixture.DurableAgentTests.start
    local = fixture.DurableAgentTests.local

    def persist(self):
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?',
                                          (json.dumps(self.job), self.job['id'])))

    def validated_candidate(self):
        report = '<testsuite><testcase classname="Fixture" name="agent_behavior"/></testsuite>'
        command = [sys.executable, '-c', 'from pathlib import Path; Path("behavior.xml").write_text(' + repr(report) + ')']
        mapping = [dict(requirement_id='behavior', case_id='Fixture.agent_behavior', command_index=0,
                        scope='behavior', report_path='behavior.xml')]
        policy = dict(image='fixture@sha256:' + 'a' * 64, mirror=str(self.root), commands=[command], acceptance_map=mapping)
        self.policy = validate_policy_entry(policy)
        policy_sha = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        self.job['data']['admission']['policy_sha256'] = policy_sha
        self.job['request']['acceptance'] = [dict(id='behavior', type='BEHAVIOR_VERIFICATION',
            evidence=[dict(kind='behavior_test', name='Fixture.agent_behavior')])]
        self.persist()
        self.local()
        started = self.start('codex')
        self.transport.state = 'COMPLETED'
        self.action('status', run_id=started['run_id'])
        self.backend.private_artifacts = self.service.artifacts
        with patch('v14.engineering_workspace_checks.catalog', return_value=(policy_sha, [])):
            imported = self.action('import', run_id=started['run_id'])
        candidate = imported['candidate']
        self.assertEqual('NOT_QUALIFIED', imported['execution_qualification']['status'])
        self.run = self.agents.get(self.job, started['run_id'])
        changes = self.service.artifacts.json_value(self.job, candidate['candidate_ref'])
        result = subprocess.run(command, cwd=self.root, capture_output=True, check=True)
        command_result = dict(command_index=0, command=command, exit_code=result.returncode,
            output_sha256=hashlib.sha256(result.stdout + result.stderr).hexdigest(),
            report_snapshots=capture_behavior_reports(mapping, self.root))
        self.job['data']['local_validation'] = dict(status='PASSED', complete_validation=True, scope='complete',
            source_sha=self.job['data']['head_sha'], image=policy['image'], network='disabled',
            patch_identity=patch_identity(self.job['data']['head_sha'], changes), commands=[command_result],
            requirement_evidence=behavior_receipts(mapping, [command_result], self.job['data']['head_sha'], policy['image']))
        self.persist()
        return started['run_id']

    def projected(self):
        with patch('v14.engineering_validation.load_policy', return_value=self.policy):
            return self.agents.list(self.job)[0]['execution_qualification']

    def test_real_retained_run_requires_independent_cases_and_survives_store_reopen(self):
        self.validated_candidate()
        report = self.projected()
        self.assertEqual('QUALIFIED', report['status'])
        self.assertEqual(1, report['validation']['case_count'])
        self.assertTrue(all(report['observations'].values()))
        self.assertEqual([], report['outstanding'])
        self.assertFalse(report['completion_authority'] or report['publication_authority'] or report['credential_authority'])
        self.service.store = fixture.EngineeringStore(self.store.runtime, lambda: self.now)
        self.agents = AgentRuns(self.service, config_loader=Mock(side_effect=AssertionError('Passive proof cannot read credentials')),
            transport_factory=Mock(side_effect=AssertionError('Passive proof cannot dispatch a worker')))
        self.assertEqual(report, self.projected())
        self.assertEqual(1, self.transport.starts)

    def test_provider_completed_and_imported_candidate_do_not_qualify_without_host_tests(self):
        self.validated_candidate()
        self.job['data']['local_validation'] = {}
        report = self.projected()
        self.assertEqual('NOT_QUALIFIED', report['status'])
        self.assertTrue(report['observations']['completed_worker'])
        self.assertTrue(report['observations']['attributable_candidate'])
        self.assertEqual(['independent_validation'], report['outstanding'])

    def test_partial_failed_skipped_stale_or_forged_validation_never_qualifies(self):
        self.validated_candidate()
        original = copy.deepcopy(self.job['data']['local_validation'])
        mutations = [dict(complete_validation=False), dict(status='FAILED'), dict(commands=[]),
                     dict(source_sha='b' * 40), dict(requirement_evidence=[]), dict(patch_identity='c' * 64)]
        for mutation in mutations:
            with self.subTest(mutation=mutation):
                self.job['data']['local_validation'] = dict(original, **mutation)
                self.assertEqual('NOT_QUALIFIED', self.projected()['status'])
        self.job['data']['local_validation'] = copy.deepcopy(original)
        self.job['data']['local_validation']['commands'][0]['report_snapshots']['behavior.xml']['cases']['Fixture.agent_behavior'] = 'SKIPPED'
        self.assertEqual('NOT_QUALIFIED', self.projected()['status'])

    def test_unknown_dispatch_journal_blocks_otherwise_passing_candidate(self):
        self.validated_candidate()
        self.agents.tx(lambda db: db.execute("UPDATE engineering_agent_operations SET state='OUTCOME_UNKNOWN' WHERE run_id=?",
                                            (self.run['run_id'],)))
        report = self.projected()
        self.assertEqual('NOT_QUALIFIED', report['status'])
        self.assertIn('confirmed_operations', report['outstanding'])
        self.assertEqual(1, self.transport.starts)

    def test_corrupt_operation_row_stays_unqualified_without_breaking_job_inspection(self):
        self.validated_candidate()
        self.agents.tx(lambda db: db.execute('UPDATE engineering_agent_operations SET payload=? WHERE run_id=?',
                                            ('{', self.run['run_id'])))
        report = self.projected()
        self.assertEqual('NOT_QUALIFIED', report['status'])
        self.assertIn('confirmed_operations', report['outstanding'])
        self.assertEqual(1, self.transport.starts)

    def test_original_objective_current_source_and_candidate_owner_cannot_be_rebound(self):
        self.validated_candidate()
        original = copy.deepcopy(self.job)
        for change in ('objective', 'head', 'candidate-owner', 'candidate-patch', 'attribution'):
            with self.subTest(change=change):
                self.job = copy.deepcopy(original)
                candidate = self.job['data']['workspace_checks'][self.run['candidate_check_id']]
                if change == 'objective':
                    self.job['request']['objective'] = 'A different task'
                elif change == 'head':
                    self.job['data']['head_sha'] = 'b' * 40
                elif change == 'candidate-owner':
                    candidate['agent_run_id'] = 'ar_' + '0' * 40
                elif change == 'candidate-patch':
                    candidate['patch_identity'] = 'c' * 64
                else:
                    candidate['attribution']['verified_by'] = 'MODEL_ASSERTION'
                self.assertEqual('NOT_QUALIFIED', self.projected()['status'])

    def test_missing_authenticated_artifact_cannot_be_replaced_with_provider_claims(self):
        self.validated_candidate()
        with patch.object(self.service.artifacts, 'json_value', side_effect=ValueError('missing encrypted original')):
            report = self.projected()
        self.assertEqual('NOT_QUALIFIED', report['status'])
        self.assertNotIn('missing encrypted', json.dumps(report))
        self.assertEqual(1, self.transport.starts)

    def test_corrupt_ciphertext_is_unqualified_without_breaking_job_inspection(self):
        self.validated_candidate()
        candidate = self.job['data']['workspace_checks'][self.run['candidate_check_id']]
        reference = candidate['candidate_ref']
        def damage(db):
            envelope = json.loads(db.execute('SELECT payload FROM engineering_artifact_chunks WHERE artifact_id=?',
                                            (reference['result_ref'],)).fetchone()[0])
            ciphertext = bytearray(base64.b64decode(envelope['ciphertext']))
            ciphertext[-1] ^= 1
            envelope['ciphertext'] = base64.b64encode(ciphertext).decode('ascii')
            db.execute('UPDATE engineering_artifact_chunks SET payload=? WHERE artifact_id=?',
                       (json.dumps(envelope), reference['result_ref']))
        self.store.tx(damage)
        report = self.projected()
        self.assertEqual('NOT_QUALIFIED', report['status'])
        self.assertTrue(report['observations']['confirmed_operations'])
        self.assertIn('attributable_candidate', report['outstanding'])
        self.assertNotIn('ciphertext', json.dumps(report))
        self.assertEqual(1, self.transport.starts)
