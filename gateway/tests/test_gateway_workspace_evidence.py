import copy
import hashlib
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import EngineeringStore
from v14.engineering_artifacts import EngineeringArtifacts
from v14.evidence import EvidenceLedger
from v14.execution_binding import canonical
from v14.workspace_evidence import query
from v14.workspace_intelligence import act
from v14 import workspace_task_plan
from v14.workspace_progress import act as progress, projection, strategy


class WorkspaceEvidenceTests(unittest.TestCase):
    def test_distribution_requires_evidence_and_progress_runtime_companions(self):
        from v14 import VERSION
        from v14.package import REQUIRED, validate_package
        with tempfile.TemporaryDirectory() as folder:
            manifest = Path(folder) / 'manifest-v14.json'
            for missing in ('v14/workspace_evidence.py', 'v14/workspace_progress.py'):
                with self.subTest(missing=missing):
                    manifest.write_text(canonical({'version': VERSION, 'files': {
                        path: '0' * 64 for path in REQUIRED if path != missing}}), encoding='utf-8')
                    with self.assertRaisesRegex(ValueError, 'Incomplete or incompatible v14 manifest'):
                        validate_package(folder)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(Path(self.temp.name) / 'jobs.db'))
        self.store = EngineeringStore(self.runtime, lambda: 2000.)
        self.ledger = EvidenceLedger(self.store)
        self.job = {'id': 'job', 'principal': 'owner', 'request': {'repository': 'owner/repository',
            'acceptance': [{'id': 'r1', 'evidence': [{'kind': 'behavior_test', 'name': 'test.one'}]},
                           {'id': 'r2', 'evidence': [{'kind': 'behavior_test', 'name': 'test.two'}]}]},
            'data': {'head_sha': 'a' * 40, 'tree': {'src/large.py': {'sha': 'b' * 40, 'mode': '100644'}},
                     'admission': {'policy_sha256': 'policy'}, 'workspace_checks': {}, 'workspace_receipts': []}}
        self.store.tx(lambda db: db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
            ('job', 'owner', 'request', 'digest', 'IMPLEMENT', 0, 0, None, canonical(self.job))))
        self.backend = SimpleNamespace(private_artifacts=EngineeringArtifacts(self.store))

    def append(self, **fields):
        receipt = dict(head_sha=self.job['data']['head_sha'], **fields)
        receipt['receipt_sha256'] = hashlib.sha256(json.dumps(receipt, sort_keys=True).encode()).hexdigest()
        self.ledger.append(self.job, 'github_api', {'workspace_receipt': receipt})
        self.job['data']['workspace_receipts'] = (self.job['data']['workspace_receipts'] + [receipt])[-12:]
        return receipt

    def passing_check(self):
        self.job['data']['workspace_checks']['check-one'] = {
            'source_sha': 'a' * 40, 'status': 'PASSED', 'policy_sha256': 'policy', 'patch_identity': 'patch',
            'case_results': [{'name': 'test.one', 'status': 'PASSED', 'report_sha256': 'c' * 64}]}
        return self.append(action='check', check_id='check-one', patch_identity='patch', status='PASSED')

    def test_index_ciphertext_alone_prevents_replacing_a_lost_engineering_key(self):
        from v14.engineering_crypto import EngineeringCipher
        from v14.workspace_evidence import index

        receipt = dict(action='read', head_sha=self.job['data']['head_sha'], path='src/large.py', start_line=7, end_line=9)
        receipt['receipt_sha256'] = hashlib.sha256(json.dumps(receipt, sort_keys=True).encode()).hexdigest()
        # Write through the actual index producer without a separate ledger
        # payload, so the older ledger guard cannot mask a missing index guard.
        self.store.tx(lambda db: index(db, self.job, {'workspace_receipt': receipt}, 0, 'retained-receipt'))
        binding, reference, encrypted = self.store.read(lambda db: db.execute(
            'SELECT binding,receipt_sha256,metadata FROM engineering_workspace_evidence').fetchone())
        identity = self.job['id'] + ':workspace-evidence:' + binding + ':' + reference
        key_path = self.store.read(EngineeringCipher.key_path)
        original_key = key_path.read_bytes()
        key_path.unlink()
        with self.assertRaisesRegex(ValueError, 'key is missing'):
            self.store.tx(lambda db: EngineeringCipher.encrypt(db, 'new-record', 'new private value'))
        self.assertFalse(key_path.exists())
        with self.assertRaisesRegex(ValueError, 'key is missing'):
            self.store.read(lambda db: EngineeringCipher.decrypt(db, identity, encrypted))
        key_path.write_bytes(original_key)
        restored = self.store.read(lambda db: json.loads(EngineeringCipher.decrypt(db, identity, encrypted)))
        self.assertEqual(receipt['receipt_sha256'], restored['receipt_sha256'])
        self.assertEqual('src/large.py', restored['path'])

    def test_completed_dependency_survives_context_rollover_and_restart_but_revalidates_checks(self):
        workspace_task_plan.act(self.job, {'action': 'task_plan', 'items': [
            {'id': 'first', 'requirement_ids': ['r1']},
            {'id': 'second', 'requirement_ids': ['r2'], 'depends_on': ['first']}]})
        proof = self.passing_check()
        workspace_task_plan.act(self.job, {'action': 'task_plan_complete', 'id': 'first',
                                           'receipt_sha256': [proof['receipt_sha256']]}, self.backend)
        for number in range(13):
            self.append(action='progress', next_action='step ' + str(number))
        self.assertNotIn(proof, self.job['data']['workspace_receipts'])
        restored = json.loads(canonical(self.job))
        backend = SimpleNamespace(private_artifacts=EngineeringArtifacts(EngineeringStore(self.runtime)))
        self.assertEqual(1, workspace_task_plan.status(restored, backend)['completed'])
        self.assertEqual('second', workspace_task_plan.next_work(restored, backend)['id'])
        for change in ({'status': 'FAILED'}, {'policy_sha256': 'new-policy'}, {'source_sha': 'd' * 40},
                       {'patch_identity': 'other-patch'}, {'case_results': []}):
            changed = copy.deepcopy(restored)
            changed['data']['workspace_checks']['check-one'].update(change)
            self.assertEqual(0, workspace_task_plan.status(changed, backend)['completed'])
        changed = copy.deepcopy(restored)
        changed['data']['head_sha'] = 'd' * 40
        self.assertEqual('STALE', workspace_task_plan.status(changed, backend)['state'])

    def test_retained_passing_receipt_is_reused_without_reexecuting_a_check(self):
        workspace_task_plan.act(self.job, {'action': 'task_plan', 'items': [
            {'id': 'first', 'requirement_ids': ['r1']}, {'id': 'second', 'requirement_ids': ['r2']}]})
        proof = self.passing_check()
        self.job['data']['workspace_receipts'] = []
        decision = workspace_task_plan.next_work(self.job, self.backend)
        self.assertEqual('task_plan_complete', decision['action'])
        self.assertEqual([proof['receipt_sha256']], decision['receipt_sha256'])
        result = act(self.backend, self.job, dict(decision))
        self.assertEqual(1, result['completed'])
        self.assertFalse(result['completion_authority'])
        conflict = dict(proof, patch_identity='conflicting')
        self.job['data']['workspace_receipts'] = [conflict]
        self.assertEqual(0, workspace_task_plan.status(self.job, self.backend)['completed'])

    def test_query_is_snapshot_paged_owner_revision_and_filter_bound(self):
        for number in range(5):
            self.append(action='read', path='src/large.py', blob_sha='b' * 40,
                        start_line=1000 + number, end_line=1000 + number, content='private source ' + str(number))
        action = {'action': 'evidence_query', 'head_sha': 'a' * 40,
                  'filters': {'path': 'src/large.py'}, 'limit': 2}
        first = act(self.backend, self.job, action)
        self.append(action='read', path='src/large.py', start_line=2000, content='new concurrent observation')
        second = query(self.store, self.job, dict(action, cursor=first['next_cursor']))
        third = query(self.store, self.job, dict(action, cursor=second['next_cursor']))
        matches = first['matches'] + second['matches'] + third['matches']
        self.assertEqual(list(range(1000, 1005)), [row['start_line'] for row in matches])
        self.assertTrue(third['page_complete'])
        self.assertTrue(third['index_complete'])
        self.assertFalse(first['source_text_included'])
        self.assertFalse(first['completion_authority'])
        self.assertNotIn('private source', canonical(matches))
        original = self.ledger.read('job', matches[0]['ledger_receipt_id'])['payload']['workspace_receipt']
        self.assertEqual('private source 0', original['content'])
        for changed in (dict(action, filters={'action': 'check'}), dict(action, limit=3)):
            with self.assertRaises(ValueError):
                query(self.store, self.job, dict(changed, cursor=first['next_cursor']))
        forged = dict(first['next_cursor'], after=first['next_cursor']['upper'])
        with self.assertRaisesRegex(ValueError, 'not issued'):
            query(self.store, self.job, dict(action, cursor=forged))
        moved = copy.deepcopy(self.job)
        moved['data']['head_sha'] = 'd' * 40
        with self.assertRaises(ValueError):
            query(self.store, moved, dict(action, cursor=first['next_cursor']))
        self.assertEqual([], query(self.store, moved, {'filters': {}})['matches'])
        with self.assertRaises(PermissionError):
            query(self.store, dict(self.job, principal='other'), action)
        with self.assertRaises(PermissionError):
            query(self.store, dict(self.job, _workspace_scoped_worker=True), action)
        ciphertext = self.store.tx(lambda db: [row[0] for row in db.execute('SELECT metadata FROM engineering_workspace_evidence')])
        self.assertNotIn('src/large.py', canonical(ciphertext))

    def test_latest_and_exact_plan_proofs_survive_more_than_256_check_observations(self):
        workspace_task_plan.act(self.job, {'action': 'task_plan', 'items': [
            {'id': 'first', 'requirement_ids': ['r1']},
            {'id': 'second', 'requirement_ids': ['r2'], 'depends_on': ['first']}]})
        original = self.passing_check()
        workspace_task_plan.act(self.job, {'action': 'task_plan_complete', 'id': 'first',
                                           'receipt_sha256': [original['receipt_sha256']]}, self.backend)
        for number in range(260):
            self.append(action='check', check_id='check-one', patch_identity='patch', observation_number=number)
        self.job['data']['workspace_checks']['check-two'] = {
            'source_sha': 'a' * 40, 'status': 'PASSED', 'policy_sha256': 'policy', 'patch_identity': 'patch',
            'case_results': [{'name': 'test.two', 'status': 'PASSED', 'report_sha256': 'd' * 64}]}
        latest = self.append(action='check', check_id='check-two', patch_identity='patch')
        self.job['data']['workspace_receipts'] = []
        self.assertEqual(1, workspace_task_plan.status(self.job, self.backend)['completed'])
        next_work = workspace_task_plan.next_work(self.job, self.backend)
        self.assertEqual('second', next_work['id'])
        self.assertEqual([latest['receipt_sha256']], next_work['receipt_sha256'])
        self.assertEqual(2, act(self.backend, self.job, next_work)['completed'])

    def test_explicit_completion_can_name_an_older_queried_check_receipt(self):
        workspace_task_plan.act(self.job, {'action': 'task_plan', 'items': [
            {'id': 'first', 'requirement_ids': ['r1']}, {'id': 'second', 'requirement_ids': ['r2']}]})
        original = self.passing_check()
        self.append(action='check', check_id='check-one', patch_identity='patch', later_observation=True)
        self.job['data']['workspace_receipts'] = []
        queried = query(self.store, self.job, {'filters': {'receipt_sha256': original['receipt_sha256']}})
        self.assertEqual(original['receipt_sha256'], queried['matches'][0]['receipt_sha256'])
        result = workspace_task_plan.act(self.job, {'action': 'task_plan_complete', 'id': 'first',
            'receipt_sha256': [original['receipt_sha256']]}, self.backend)
        self.assertEqual(1, result['completed'])

    def test_imported_candidates_cannot_hide_the_last_allowed_passing_check(self):
        workspace_task_plan.act(self.job, {'action': 'task_plan', 'items': [
            {'id': 'first', 'requirement_ids': ['r1']},
            {'id': 'second', 'requirement_ids': ['r2'], 'depends_on': ['first']}]})
        data = self.job['data']
        for number in range(23):
            check_id = 'failed-' + str(number)
            data['workspace_checks'][check_id] = {
                'source_sha': 'a' * 40, 'status': 'FAILED', 'policy_sha256': 'policy',
                'patch_identity': 'patch', 'case_results': []}
            self.append(action='check', check_id=check_id, patch_identity='patch', status='FAILED')
        # Agent imports retain candidates separately from the execution counter.
        data['workspace_checks']['imported'] = {
            'source_sha': 'a' * 40, 'status': 'UNVERIFIED', 'check_index': None,
            'policy_sha256': 'policy', 'patch_identity': 'patch', 'agent_run_id': 'agent-run'}
        proof = self.passing_check()
        data['workspace_check_executions'] = 24
        self.assertEqual(25, len(data['workspace_checks']))
        for number in range(13):
            self.append(action='progress', next_action='step ' + str(number))
        self.assertNotIn(proof, data['workspace_receipts'])
        queried = query(self.store, self.job, {'filters': {'check_id': 'check-one'}})
        self.assertEqual([proof['receipt_sha256']], [row['receipt_sha256'] for row in queried['matches']])

        decision = workspace_task_plan.next_work(self.job, self.backend)
        self.assertEqual('task_plan_complete', decision.get('action'))
        self.assertEqual('RETAINED_BEHAVIOR_EVIDENCE', decision['reason'])
        self.assertEqual([proof['receipt_sha256']], decision['receipt_sha256'])
        result = act(self.backend, self.job, decision)
        self.assertEqual(1, result['completed'])
        self.assertFalse(result['completion_authority'])
        self.assertEqual(24, data['workspace_check_executions'])
        self.assertEqual('second', workspace_task_plan.next_work(self.job, self.backend)['id'])

    def test_requirement_filter_finds_evidence_without_converting_match_to_proof(self):
        proof = self.passing_check()
        self.job['data']['workspace_checks']['check-one']['status'] = 'FAILED'
        result = query(self.store, self.job, {'filters': {'requirement_id': 'r1'}})
        self.assertEqual([proof['receipt_sha256']], [row['receipt_sha256'] for row in result['matches']])
        self.assertFalse(result['completion_authority'])
        self.assertEqual([], query(self.store, self.job, {'filters': {'requirement_id': 'r2'}})['matches'])
        self.assertIsNone(workspace_task_plan.observed_check(self.job['data'], result['matches'][0]))

    def test_legacy_index_rebuild_has_bounded_exact_continuation(self):
        for number in range(130):
            self.ledger.append(self.job, 'github_api', {'observation': number})
        proof = self.passing_check()
        before = self.ledger.page('job')
        self.store.tx(lambda db: [db.execute('DROP TABLE ' + name) for name in (
            'engineering_workspace_evidence', 'engineering_workspace_evidence_keys', 'engineering_workspace_evidence_scan')])
        action = {'filters': {'check_id': 'check-one'}}
        first = query(self.store, self.job, action)
        self.assertEqual([], first['matches'])
        self.assertFalse(first['index_complete'])
        self.assertEqual(63, first['next_cursor']['after'])
        second = query(self.store, self.job, dict(action, cursor=first['next_cursor']))
        self.assertEqual(127, second['next_cursor']['after'])
        third = query(self.store, self.job, dict(action, cursor=second['next_cursor']))
        self.assertEqual(proof['receipt_sha256'], third['matches'][0]['receipt_sha256'])
        self.assertTrue(third['index_complete'])
        self.assertIsNone(third['next_cursor'])
        self.assertEqual(before, self.ledger.page('job'))

    def test_invalid_or_oversize_index_metadata_is_explicitly_incomplete(self):
        self.ledger.append(self.job, 'github_api', {'workspace_receipt': {
            'action': 'read', 'head_sha': 'a' * 40, 'receipt_sha256': 'f' * 64}})
        self.append(action='read', path='x' * 5000)
        result = query(self.store, self.job, {})
        self.assertEqual([], result['matches'])
        self.assertFalse(result['index_complete'])
        self.assertEqual(2, result['index_omissions'])
        for invalid in ({'limit': True}, {'limit': 9}, {'filters': {'arbitrary': 'x'}},
                        {'filters': {'path': ''}}, {'cursor': {'binding': 'fake', 'after': 0, 'upper': 1}}):
            with self.assertRaises(ValueError):
                query(self.store, self.job, invalid)

    def test_named_hypotheses_retain_expected_observations_and_real_support_or_refutation(self):
        action = {'hypothesis_id': 'paging', 'hypothesis': 'A repeated prefix hides the changed function',
                  'next_action': 'Read the next exact range', 'expected_observation': 'The target symbol occurs after line 3000'}
        self.assertEqual('OPEN', progress(self.backend, self.job, action)['working_hypothesis']['state'])
        observed = self.append(action='read', path='src/large.py', start_line=3001, end_line=3005)
        self.job['data']['workspace_receipts'] = []
        supported = progress(self.backend, self.job, dict(action, supports=[observed['receipt_sha256']]))
        self.assertEqual('SUPPORTED_INFERENCE', supported['working_hypothesis']['state'])
        refuted = progress(self.backend, self.job, dict(action, refutes=[observed['receipt_sha256']]))
        restored = json.loads(canonical(self.job))
        self.assertEqual('REFUTED_INFERENCE', projection(restored['data'])[0]['state'])
        self.assertEqual('WORKING_INFERENCE_ONLY', refuted['working_hypothesis']['proof_status'])
        self.assertFalse(refuted['working_hypothesis']['completion_authority'])
        for invalid in (dict(action, supports=['invented']), dict(action, hypothesis='A different claim'),
                        dict(action, supports=[observed['receipt_sha256']], refutes=[observed['receipt_sha256']])):
            with self.assertRaises(ValueError):
                progress(self.backend, self.job, invalid)
        restored['data']['head_sha'] = 'd' * 40
        self.assertEqual('STALE', projection(restored['data'])[0]['state'])
        with self.assertRaises(ValueError):
            progress(self.backend, restored, dict(action, supports=[observed['receipt_sha256']]))

    def test_no_progress_hint_uses_actual_immutable_range_and_does_not_fire_for_paging(self):
        for _ in range(3):
            self.append(action='read', path='src/large.py', blob_sha='b' * 40, start_line=1,
                        end_line=160, next_line=161, content_sha256='e' * 64)
        result = strategy(self.job['data'])
        self.assertEqual('REPEATED_IMMUTABLE_RANGE', result['reason'])
        self.assertEqual(161, result['recommended_action']['start_line'])
        self.assertFalse(result['completion_authority'])
        self.append(action='read', path='src/large.py', blob_sha='b' * 40, start_line=161,
                    end_line=320, next_line=321, content_sha256='f' * 64)
        self.assertIsNone(strategy(self.job['data']))


if __name__ == '__main__':
    unittest.main()
