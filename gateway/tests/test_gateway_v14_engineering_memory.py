import copy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
import time
import unittest
from types import SimpleNamespace
from unittest.mock import patch
from cryptography.exceptions import InvalidTag

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import EngineeringStore
from v14.engineering_crypto import EngineeringCipher
from v14.engineering_memory import EngineeringMemory, embedding_configuration, hybrid_history_order, requirements
from v14.evidence import EvidenceLedger, canonical
from v14.engineering_backup import (backup, incremental_backup, restore, restore_incremental,
                                    verify, verify_incremental, register_history_archive,
                                    history_capacity)
from v14.state_lock import StateDirectoryLock, StateDirectoryAlreadyOwned


class EmbeddingResponse:
    def __init__(self, inputs):
        self.body = {'data': [{'index': i, 'embedding': [1., float(i + 1)]} for i, _ in enumerate(inputs)]}
        self.chunks = iter(self.iter_content(8192))
        self.raw = self
    def read1(self, size, decode_content=True):
        return next(self.chunks, b'')
    def __enter__(self):
        return self
    def __exit__(self, *args):
        pass
    def raise_for_status(self):
        pass
    def iter_content(self, size):
        yield json.dumps(self.body).encode()


class EngineeringMemoryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.database = self.root / 'jobs.db'
        self.runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(), LLAMA_BASE='http://127.0.0.1:8080',
                                       _durable_connect=lambda: sqlite3.connect(self.database))
        self.store = EngineeringStore(self.runtime, lambda: 1000.)
        self.memory = EngineeringMemory(self.store, self.runtime)
        self.job = {'id': 'job', 'principal': 'owner', 'revision': 1,
                    'request': {'repository': 'owner/repo', 'branch': 'fix', 'model': 'local', 'profile_id': 'profile', 'objective': 'fix tests'},
                    'data': {'actor_id': 123, 'head_sha': 'a' * 40}}

    def tearDown(self):
        self.temp.cleanup()

    @staticmethod
    def diagnostic_ci(head, run, fingerprint='f' * 64, excerpt='runner: no space left on device'):
        return dict(checks_failed=True, head_sha=head, failure_fingerprint=fingerprint, failure_logs=[
            dict(head_sha=head, run_id=run, attempt=2, job_id=run * 10, step_number=3,
                 excerpt=excerpt, diagnosis={'fingerprint': 'forged', 'category': 'source'})])

    def test_cross_revision_diagnostics_group_distinct_runs_after_restart(self):
        original = self.diagnostic_ci('a' * 40, 10, 'd' * 64)
        for revision in range(3):
            self.job['revision'] = revision
            self.memory.capture(self.job, 'CI', original)
        self.job['id'] = 'successor'
        current = self.diagnostic_ci('b' * 40, 20, 'e' * 64)
        self.job['data'].update(head_sha='b' * 40, ci=current)
        reopened = EngineeringMemory(self.store, self.runtime)
        result = reopened.recall(self.job, 'unrelated question')
        self.assertFalse(result['recurring_failed_checks'])
        self.assertEqual([], result['records'])
        group, = result['equivalent_failure_groups']
        self.assertEqual('infrastructure', group['category'])
        self.assertEqual([('b' * 40, 20, 2, 200, 3), ('a' * 40, 10, 2, 100, 3)], [
            tuple(row[key] for key in ('head_sha', 'run_id', 'attempt', 'job_id', 'step_number')) for row in group['jobs']])
        self.assertNotIn('memory_id', group['jobs'][0])
        self.assertRegex(group['jobs'][1]['memory_id'], '^[a-f0-9]{64}$')
        self.assertFalse(group['current_evidence'])
        self.assertFalse(group['common_root_cause_verified'])
        self.assertNotIn('excerpt', canonical(group))
        self.assertNotIn(b'no space left', self.database.read_bytes())
        self.assertNotIn(group['fingerprint'].encode(), self.database.read_bytes())
        self.assertEqual(current, self.job['data']['ci'])

    def test_diagnostic_groups_reject_claims_and_respect_permission_and_privacy_scope(self):
        self.memory.capture(self.job, 'CI', self.diagnostic_ci('a' * 40, 10))
        current = self.diagnostic_ci('b' * 40, 20)
        self.job['data'].update(head_sha='b' * 40, ci=current)
        self.assertTrue(self.memory.recall(self.job, '')['equivalent_failure_groups'])
        for section, key, value in [('request', 'repository', 'other/repo'), ('request', 'branch', 'other'),
                                    ('request', 'profile_id', 'other'), ('data', 'actor_id', 456),
                                    ('data', 'permission_scope', 'changed')]:
            changed = copy.deepcopy(self.job)
            changed[section][key] = value
            self.assertFalse(self.memory.recall(changed, '')['equivalent_failure_groups'])
        for key, value in [('head_sha', 'c' * 40), ('run_id', True), ('attempt', 0), ('job_id', None),
                           ('step_number', False), ('excerpt', 'Process completed with exit code 1.'),
                           ('excerpt', 'FAIL: test_one (tests.Cases.test_one)')]:
            changed = copy.deepcopy(self.job)
            changed['data']['ci']['failure_logs'][0][key] = value
            self.assertNotIn('equivalent_failure_groups', self.memory.recall(changed, ''))
        stale = copy.deepcopy(self.job)
        stale['data']['ci']['head_sha'] = 'c' * 40
        self.assertNotIn('equivalent_failure_groups', self.memory.recall(stale, ''))
        session = copy.deepcopy(self.job)
        session['request']['memory_mode'] = 'SESSION_ONLY'
        self.assertEqual('SESSION_ONLY', self.memory.recall(session, '')['status'])
        contradictory = copy.deepcopy(self.job)
        contradictory['data']['ci']['failure_logs'][0].update(run_id=10, job_id=100)
        self.assertFalse(self.memory.recall(contradictory, '')['equivalent_failure_groups'])
        self.runtime.LLAMA_BASE = 'https://cloud.example.com'
        self.assertEqual('LOCAL_ONLY', self.memory.recall(self.job, '')['status'])

    def test_legacy_diagnostic_index_migrates_in_bounded_batches(self):
        for index in range(20):
            self.store.now = lambda index=index: 1000. + index
            self.job['revision'] = index
            self.memory.capture(self.job, 'CI', self.diagnostic_ci('a' * 40, 10 + index,
                excerpt='source.py:10: error: unrelated_' + str(index)))
        self.store.now = lambda: 1021.
        self.memory.capture(self.job, 'CI', self.diagnostic_ci('a' * 40, 99))
        self.store.tx(lambda db: (db.execute('DELETE FROM engineering_memory_terms'),
                                 db.execute('DELETE FROM engineering_memory_diagnostics_indexed')))
        self.job['data'].update(head_sha='b' * 40, ci=self.diagnostic_ci('b' * 40, 100))
        first = self.memory.recall(self.job, '')
        self.assertFalse(first['diagnostic_history_index_complete'])
        self.assertGreaterEqual(first['diagnostic_history_unindexed_records'], 5)
        self.assertFalse(first['equivalent_failure_groups'])
        for _ in range(21):
            result = self.memory.recall(self.job, '')
            if result['diagnostic_history_index_complete']:
                break
        self.assertTrue(result['diagnostic_history_index_complete'])
        self.assertEqual([100, 99], [row['run_id'] for row in result['equivalent_failure_groups'][0]['jobs']])

    def test_historical_diagnostic_groups_share_the_context_budget_and_deduplicate_polling(self):
        for index in range(12):
            head = f'{index:040x}'
            self.job['data']['head_sha'] = head
            self.store.now = lambda index=index: 1000. + index
            for revision in range(3):
                self.job['revision'] = revision
                self.memory.capture(self.job, 'CI', self.diagnostic_ci(head, index + 1))
        self.job['data'].update(head_sha='f' * 40, ci=self.diagnostic_ci('f' * 40, 100))
        result = self.memory.recall(self.job, '')
        group, = result['equivalent_failure_groups']
        self.assertEqual(8, len(group['jobs']))
        self.assertEqual(5, group['observations_omitted'])
        self.assertEqual(8, len({row['head_sha'] for row in group['jobs']}))
        self.assertLessEqual(result['diagnostic_groups_byte_length'], 4000)
        self.assertLessEqual(result['records_byte_length'] + result['diagnostic_groups_byte_length'], 12000)
        same_run = copy.deepcopy(self.job)
        same_run['data']['ci']['failure_logs'][0].update(run_id=12, job_id=120)
        # One Actions run cannot belong to two different heads. Contradictory
        # identity cannot establish a historical match for the current failure.
        again = self.memory.recall(same_run, '')
        self.assertFalse(again['equivalent_failure_groups'])

    def test_incident_recall_precedes_unrelated_recent_history_after_restart(self):
        fingerprint = 'd' * 64
        self.memory.capture(self.job, 'CI', dict(checks_failed=True, head_sha='a' * 40,
                            failure_fingerprint=fingerprint, failure_logs=['original repair']))
        for i in range(30):
            self.memory.capture(self.job, 'CI', dict(checks_failed=True, head_sha='a' * 40,
                                failure_fingerprint='e' * 64, failure_logs=[f'noise {i}']))
        self.job['data'].update(head_sha='b' * 40, ci=dict(checks_failed=True, head_sha='b' * 40,
                                failure_fingerprint=fingerprint))
        self.job['id'] = 'next-job'
        restored = EngineeringMemory(self.store, self.runtime)
        with patch.object(restored, 'semantic_scores', side_effect=AssertionError):
            result = restored.recall(self.job, 'noise')
        self.assertEqual('incident_fingerprint', result['retrieval'])
        self.assertEqual([['original repair']], [r['record']['failure_logs'] for r in result['records']])
        self.assertTrue(result['records'][0]['refresh_required'])
        self.assertFalse(result['current_evidence'])
        self.assertNotIn(fingerprint.encode(), self.database.read_bytes())
        self.job['data']['permission_scope'] = 'changed'
        self.assertFalse(restored.recall(self.job, 'noise')['recurring_failed_checks'])
        self.job['request']['memory_mode'] = 'SESSION_ONLY'
        self.assertEqual('SESSION_ONLY', restored.recall(self.job, 'noise')['status'])

    def test_recurring_checks_count_distinct_prior_heads_only(self):
        ci = dict(checks_failed=True, head_sha='a' * 40, failure_fingerprint='f' * 64)
        self.job['data']['ci'] = ci
        for revision in range(3):
            self.job['revision'] = revision
            self.memory.capture(self.job, 'CI', dict(ci, failure_logs=['x' * 17000]))
        self.assertFalse(self.memory.recall(self.job, '')['recurring_failed_checks'])
        for head in ('b' * 40, 'c' * 40):
            self.job['data']['head_sha'] = ci['head_sha'] = head
            self.memory.capture(self.job, 'CI', ci)
        result = self.memory.recall(self.job, '')
        self.assertTrue(result['recurring_failed_checks'])
        self.assertFalse(result['common_root_cause_verified'])
        self.assertEqual(2, result['prior_heads_sampled'])
        self.assertEqual(['b' * 40], [r['record']['head_sha'] for r in result['records']])
        self.assertLessEqual(result['records_byte_length'], 12000)
        ci['head_sha'] = 'd' * 40
        self.assertNotIn('recurring_failed_checks', self.memory.recall(self.job, ''))

    def test_encrypted_restart_retrieval_and_every_permission_scope(self):
        self.memory.remember(self.job, 'decision', {'content': 'private repository architecture secret sample'})
        self.assertNotIn(b'private repository architecture', self.database.read_bytes())
        restored = EngineeringMemory(self.store, self.runtime)
        recall = restored.recall(self.job, 'architecture')
        self.assertEqual(1, len(recall['records']))
        self.assertFalse(recall['current_evidence'])
        for section, key, value in [('request', 'repository', 'other/repo'), ('request', 'branch', 'other'), ('request', 'profile_id', 'other'), ('data', 'actor_id', 456), ('data', 'permission_scope', 'changed')]:
            other = copy.deepcopy(self.job)
            other[section][key] = value
            self.assertEqual([], restored.recall(other, 'architecture')['records'])
        other = dict(self.job, principal='other')
        self.assertEqual([], restored.recall(other, 'architecture')['records'])
        changed = copy.deepcopy(self.job)
        changed['data']['head_sha'] = 'b' * 40
        self.assertTrue(restored.recall(changed, 'architecture')['records'][0]['refresh_required'])

    def test_cloud_and_session_only_do_not_recall_repository_memory(self):
        self.memory.remember(self.job, 'code', {'content': 'sensitive source'})
        self.runtime.LLAMA_BASE = 'https://cloud.example.com'
        self.assertEqual([], self.memory.recall(self.job, 'source')['records'])
        self.runtime.LLAMA_BASE = 'http://localhost:8080'
        self.job['request']['memory_mode'] = 'SESSION_ONLY'
        self.assertEqual([], self.memory.recall(self.job, 'source')['records'])
        self.memory.remember(self.job, 'code', {'content': 'never save'})
        self.assertEqual(1, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_memory').fetchone()[0]))

    def test_key_loss_fails_closed(self):
        self.memory.remember(self.job, 'code', {'content': 'private'})
        key = self.database.with_suffix('.engineering.key')
        if os.name != 'nt':
            self.assertEqual(0o600, key.stat().st_mode & 0o777)
        key.unlink()
        with self.assertRaises(ValueError):
            self.memory.recall(self.job, 'private')
        with self.assertRaises(ValueError):
            self.memory.remember(self.job, 'code', {'content': 'new'})
        self.assertFalse(key.exists())

    def test_modified_encrypted_memory_is_not_recalled(self):
        self.memory.remember(self.job, 'code', {'content': 'private'})
        def modify(db):
            record = json.loads(db.execute('SELECT payload FROM engineering_memory').fetchone()[0])
            record['ciphertext'] = ('A' if record['ciphertext'][0] != 'A' else 'B') + record['ciphertext'][1:]
            db.execute('UPDATE engineering_memory SET payload=?', (json.dumps(record),))
        self.store.tx(modify)
        with self.assertRaises(InvalidTag):
            self.memory.recall(self.job, 'private')

    def test_password_backup_restores_database_ledger_and_encryption_metadata(self):
        self.memory.remember(self.job, 'code', {'content': 'sensitive source'})
        receipt = EvidenceLedger(self.store).append(self.job, 'api', {'result': {'count': 7}})
        archive = self.root / 'saved.enc'
        backup(self.database, archive, 'long private password')
        archive_bytes = archive.read_bytes()
        self.assertNotIn(b'sensitive source', archive_bytes)
        before = self.database.read_bytes()
        receipt_info = verify(archive, 'long private password')
        self.assertTrue(receipt_info['archive_authenticated'])
        self.assertTrue(receipt_info['sqlite_integrity_verified'])
        self.assertEqual(1, receipt_info['record_counts']['engineering_evidence'])
        self.assertFalse(receipt_info['remote_outcomes_verified'])
        self.assertFalse(receipt_info['live_storage_reclaimed'])
        self.assertEqual(before, self.database.read_bytes())
        self.assertEqual(archive_bytes, archive.read_bytes())
        with self.assertRaises(InvalidTag):
            verify(archive, 'wrong private password')
        damaged = self.root / 'damaged.enc'
        damaged.write_bytes(archive_bytes[:-1] + bytes([archive_bytes[-1] ^ 1]))
        with self.assertRaises(InvalidTag):
            verify(damaged, 'long private password')
        with self.assertRaises(InvalidTag):
            restore(archive, self.root / 'wrong', 'wrong private password')
        self.assertFalse((self.root / 'wrong').exists())
        recovered = restore(archive, self.root / 'restored', 'long private password')
        self.runtime._durable_connect = lambda: sqlite3.connect(recovered)
        self.assertEqual(7, EvidenceLedger(self.store).read('job', receipt['receipt_id'])['payload']['result']['count'])
        self.assertEqual(1, len(self.memory.recall(self.job, 'source')['records']))
        with self.assertRaises(ValueError):
            restore(archive, self.root / 'restored', 'long private password')

    def test_incremental_encrypted_backup_reconstructs_exact_changed_snapshot(self):
        self.memory.remember(self.job, 'code', {'content': 'baseline sensitive source'})
        self.store.tx(lambda db: (db.execute('CREATE TABLE incremental_padding(value BLOB NOT NULL)'),
                                  db.execute('INSERT INTO incremental_padding VALUES(zeroblob(?))',
                                             (4 * 1024 * 1024,))))
        base = self.root / 'base.enc'
        backup(self.database, base, 'long private password')
        self.memory.remember(self.job, 'decision', {'content': 'incremental private decision'})
        evidence = EvidenceLedger(self.store).append(self.job, 'api', {'result': {'count': 19}})
        delta = self.root / 'changes.enc'
        report = incremental_backup(self.database, base, delta, 'long private password')
        self.assertEqual('gateway.engineering-incremental-backup.v1', report['schema'])
        self.assertGreater(report['total_chunks'], 3)
        self.assertGreater(report['changed_chunks'], 0)
        self.assertLess(report['changed_chunks'], report['total_chunks'])
        self.assertLess(delta.stat().st_size, base.stat().st_size)
        self.assertNotIn(b'baseline sensitive source', delta.read_bytes())
        self.assertNotIn(b'incremental private decision', delta.read_bytes())

        before_database, before_base, before_delta = (path.read_bytes() for path in
                                                       (self.database, base, delta))
        receipt = verify_incremental(base, delta, 'long private password')
        self.assertEqual(3, receipt['format_version'])
        self.assertTrue(receipt['incremental'])
        self.assertTrue(receipt['archive_authenticated'])
        self.assertEqual(report['target_database_sha256'], receipt['database_sha256'])
        self.assertEqual(1, receipt['record_counts']['engineering_evidence'])
        self.assertFalse(receipt['remote_outcomes_verified'])
        self.assertEqual((before_database, before_base, before_delta),
                         (self.database.read_bytes(), base.read_bytes(), delta.read_bytes()))

        recovered = restore_incremental(base, delta, self.root / 'incremental-restored',
                                        'long private password')
        self.runtime._durable_connect = lambda: sqlite3.connect(recovered)
        self.assertEqual(19, EvidenceLedger(self.store).read('job', evidence['receipt_id'])['payload']['result']['count'])
        recalled = EngineeringMemory(self.store, self.runtime).recall(self.job, 'private')
        self.assertEqual(2, len(recalled['records']))

    def test_incremental_backup_rejects_wrong_base_password_tampering_and_existing_restore(self):
        self.memory.remember(self.job, 'code', {'content': 'baseline'})
        base = self.root / 'base.enc'
        backup(self.database, base, 'long private password')
        self.memory.remember(self.job, 'decision', {'content': 'changed'})
        delta = self.root / 'changes.enc'
        incremental_backup(self.database, base, delta, 'long private password')
        later_base = self.root / 'later.enc'
        backup(self.database, later_base, 'long private password')
        with self.assertRaisesRegex(ValueError, 'base or bounds'):
            verify_incremental(later_base, delta, 'long private password')
        with self.assertRaises(InvalidTag):
            verify_incremental(base, delta, 'wrong private password')
        damaged = self.root / 'damaged-delta.enc'
        raw = delta.read_bytes()
        damaged.write_bytes(raw[:-1] + bytes([raw[-1] ^ 1]))
        with self.assertRaises(InvalidTag):
            verify_incremental(base, damaged, 'long private password')
        occupied = self.root / 'occupied'
        occupied.mkdir()
        with self.assertRaisesRegex(ValueError, 'new destination'):
            restore_incremental(base, delta, occupied, 'long private password')
        self.assertEqual([], list(occupied.iterdir()))
        with self.assertRaises(InvalidTag):
            restore_incremental(base, damaged, self.root / 'not-restored',
                                'long private password')
        self.assertFalse((self.root / 'not-restored').exists())

    def test_streaming_disk_bound_is_checked_before_copy_and_creates_no_archive(self):
        self.memory.remember(self.job, 'code', {'content': 'private'})
        archive = self.root / 'oversized.enc'
        before = self.database.read_bytes()
        # The real database has more than one byte; no snapshot should be
        # copied or serialized before this deliberately small limit rejects it.
        with patch('v14.engineering_archive_stream.MAX_DATABASE_BYTES', 1):
            with self.assertRaisesRegex(ValueError, 'streaming disk'):
                backup(self.database, archive, 'long private password')
        self.assertFalse(archive.exists())
        self.assertEqual(before, self.database.read_bytes())

    def test_oversized_archive_is_rejected_before_decryption_or_restore(self):
        archive = self.root / 'oversized.enc'
        archive.write_bytes(b'x' * 33)
        destination = self.root / 'not-restored'
        with patch('v14.engineering_backup.LIMIT', 16):
            with patch('v14.engineering_backup.derive') as derive_key:
                with self.assertRaisesRegex(ValueError, 'restore bound'):
                    verify(archive, 'long private password')
                with self.assertRaisesRegex(ValueError, 'restore bound'):
                    restore(archive, destination, 'long private password')
                derive_key.assert_not_called()
        self.assertFalse(destination.exists())

    def test_backup_verification_keeps_terminal_leased_and_nonterminal_counts_distinct(self):
        # Use an actual private sentinel, distinct from public schema words
        # such as the engineering_ownership_history table name.
        principal = 'private-backup-principal-e7d4c8'
        self.job['principal'] = principal
        self.memory.remember(self.job, 'code', {'content': 'private'})
        def seed(db):
            for index, (state, lease) in enumerate((('COMPLETED', None), ('FAILED', None), ('READ', 'lease'), ('NEEDS_INPUT', None))):
                identifier = f'job-{index}'
                db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
                           (identifier, principal, identifier, 'digest', state, 1, 1000., lease, '{}'))
        self.store.tx(seed)
        archive = self.root / 'counts.enc'
        backup(self.database, archive, 'long private password')
        receipt = verify(archive, 'long private password')
        self.assertEqual(4, receipt['record_counts']['engineering_jobs'])
        self.assertEqual(2, receipt['terminal_job_count'])
        self.assertEqual(2, receipt['nonterminal_job_count'])
        self.assertEqual(1, receipt['leased_job_count'])
        self.assertEqual(64, len(receipt['database_sha256']))
        self.assertNotIn('job-0', json.dumps(receipt))
        self.assertNotIn(principal, json.dumps(receipt))

    def test_archive_registration_credits_exact_terminal_rows_only_and_is_idempotent(self):
        self.memory.remember(self.job, 'code', {'content': 'private'})
        def seed(db):
            for index, (state, lease) in enumerate((('COMPLETED', None), ('FAILED', None), ('READ', 'lease'), ('CANCELLED', 'lease'), ('NEEDS_INPUT', None))):
                identifier = f'job-{index}'
                db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
                           (identifier, 'owner', identifier, 'digest', state, 1, 1000., lease, '{}'))
        self.store.tx(seed)
        archive = self.root / 'terminal.enc'
        backup(self.database, archive, 'long private password')
        self.store.tx(lambda db: db.execute("UPDATE engineering_jobs SET revision=2 WHERE id='job-1'"))
        report = register_history_archive(archive, self.database, 'long private password')
        self.assertEqual(1, report['registered_terminal_jobs'])
        self.assertEqual(1, report['skipped_unmatched_terminal_jobs'])
        self.assertEqual({'retained': 5, 'credited': 1, 'uncredited': 4}, report['history_after'])
        self.assertFalse(report['live_storage_reclaimed'])
        self.assertFalse(report['remote_outcomes_verified'])
        self.assertTrue(report['source_records_preserved'])
        self.assertEqual(0, register_history_archive(archive, self.database, 'long private password')['registered_terminal_jobs'])
        self.store.tx(lambda db: db.execute("UPDATE engineering_jobs SET lease=NULL WHERE id='job-0'"))
        self.assertEqual(1, self.store.tx(history_capacity)['credited'])
        self.store.tx(lambda db: db.execute("UPDATE engineering_jobs SET data='{\"changed\":true}' WHERE id='job-0'"))
        self.assertEqual({'retained': 5, 'credited': 0, 'uncredited': 5}, self.store.tx(history_capacity))
        self.assertEqual(0, register_history_archive(archive, self.database, 'long private password')['registered_terminal_jobs'])

    def test_registration_rejects_running_gateway_and_wrong_installation(self):
        self.memory.remember(self.job, 'code', {'content': 'private'})
        archive = self.root / 'identity.enc'
        backup(self.database, archive, 'long private password')
        lock = StateDirectoryLock(self.database)
        lock.acquire()
        try:
            with self.assertRaises(StateDirectoryAlreadyOwned):
                register_history_archive(archive, self.database, 'long private password')
        finally:
            lock.release()
        other = restore(archive, self.root / 'other', 'long private password')
        db = sqlite3.connect(other)
        try:
            with db:
                db.execute("UPDATE gateway_installation SET value='different' WHERE key='gateway_id'")
        finally:
            db.close()
        with self.assertRaisesRegex(ValueError, 'installation identity'):
            register_history_archive(archive, other, 'long private password')
        self.assertEqual({'retained': 0, 'credited': 0, 'uncredited': 0}, self.store.tx(history_capacity))

    def test_requirements_are_preserved_without_inventing_acceptance(self):
        task = '\n'.join('requirement ' + str(i) for i in range(100))
        rows = requirements(task, [])
        self.assertEqual(task, rows[0]['requirement'])
        self.assertEqual('PLANNED', rows[0]['status'])

    def test_remote_embedding_destination_is_never_called(self):
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'https://cloud.example.com', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'embed'}), patch('requests.Session.post') as post:
            self.assertIsNone(self.memory.semantic_scores('query', [('id', {'content': 'source'})]))
            post.assert_not_called()

    def test_local_embedding_transport_ignores_environment_proxy_and_netrc(self):
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed',
                  'GATEWAY_ENGINEERING_EMBEDDING_REVISION': '', 'HTTP_PROXY': 'http://unapproved.example',
                  'HTTPS_PROXY': 'http://unapproved.example', 'ALL_PROXY': 'http://unapproved.example',
                  'NO_PROXY': '', 'NETRC': '/unapproved/credentials'}
        def local_post(session, url, **kwargs):
            self.assertFalse(session.trust_env)
            self.assertEqual({}, session.proxies)
            self.assertEqual('http://127.0.0.1:8080/v1/embeddings', url)
            self.assertFalse(kwargs['allow_redirects'])
            return EmbeddingResponse(kwargs['json']['input'])
        with patch.dict(os.environ, config), patch('requests.Session.post', autospec=True, side_effect=local_post) as post:
            self.assertIsNotNone(self.memory.semantic_scores('query', [('one', {'content': 'private'})], namespace='scope'))
            self.assertEqual(1, post.call_count)

    def test_real_slow_socket_preserves_cancellation_deadline_and_read_timeout(self):
        for mode in ('cancel', 'deadline', 'silent', 'cancel_silent'):
            with self.subTest(mode=mode):
                stop, received = threading.Event(), threading.Event()
                class Handler(BaseHTTPRequestHandler):
                    def do_POST(self):
                        self.rfile.read(int(self.headers.get('Content-Length', '0')))
                        self.send_response(200)
                        self.send_header('Content-Type', 'application/json')
                        self.send_header('Content-Length', '32768')
                        self.end_headers()
                        if mode in {'silent', 'cancel_silent'}:
                            received.set()
                            stop.wait(3)
                            return
                        for _ in range(256):
                            if stop.is_set():
                                break
                            received.set()
                            try:
                                self.wfile.write(b' ' * 128)
                                self.wfile.flush()
                            except (BrokenPipeError, ConnectionResetError):
                                break
                            stop.wait(.04)
                    def log_message(self, *args):
                        pass
                server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:' + str(server.server_port),
                          'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-fixture',
                          'GATEWAY_ENGINEERING_EMBEDDING_REVISION': ''}
                def validate():
                    if mode.startswith('cancel') and received.is_set():
                        raise InterruptedError('Stopped fixture response')
                try:
                    with patch.dict(os.environ, config):
                        started = time.monotonic()
                        if mode.startswith('cancel'):
                            with self.assertRaises(InterruptedError):
                                self.memory.semantic_scores('query', [('one', {'content': 'public fixture'})], validate=validate)
                        else:
                            self.assertIsNone(self.memory.semantic_scores('query', [('one', {'content': 'public fixture'})], validate=validate))
                        elapsed = time.monotonic() - started
                    self.assertLess(elapsed, 2.2 if mode == 'deadline' else 1.5)
                finally:
                    stop.set()
                    server.shutdown()
                    server.server_close()
                    thread.join(2)

    def test_hybrid_history_preserves_exact_incidents_and_ignores_envelope_keywords(self):
        rows = [('irrelevant', {'content': 'Other work', 'source_receipt': 'CONTEXT_OVERFLOW'}),
                ('exact', {'content': 'Repair CONTEXT_OVERFLOW before sending'}),
                ('semantic', {'content': 'Admission limit'})]
        ranked = hybrid_history_order(rows, 'CONTEXT_OVERFLOW', {'irrelevant': .99, 'semantic': .95, 'exact': .02})
        self.assertEqual('exact', ranked[0][0])
        self.assertEqual('exact', hybrid_history_order(rows, 'CONTEXT_OVERFLOW')[0][0])
        self.assertEqual('semantic', hybrid_history_order(rows, 'unrelatedquery', {'semantic': .9, 'exact': -.1})[0][0])

    def test_recall_counts_utf8_envelopes_and_keeps_small_relevant_history(self):
        self.memory.remember(self.job, 'decision', {'content': 'repair multilingual ' + '語' * 5000})
        self.memory.remember(self.job, 'decision', {'content': 'repair multilingual exact hint'})
        self.job['execution_binding'] = None
        with patch.object(self.memory, 'semantic_scores', return_value=None):
            result = self.memory.recall(self.job, 'repair multilingual')
        self.assertEqual(1, len(result['records']))
        self.assertIn('exact hint', result['records'][0]['record']['content'])
        self.assertEqual(len(canonical(result['records']).encode()), result['records_byte_length'])
        self.assertLessEqual(result['records_byte_length'], result['records_budget_bytes'])
        self.assertFalse(result['current_evidence'])

    def test_old_architecture_is_found_beyond_the_recent_record_window(self):
        self.memory.remember(self.job, 'decision', {'content': 'The neutron scheduler owns repository arbitration.'})
        for index in range(140):
            self.store.now = lambda i=index: 1001. + i
            self.memory.remember(self.job, 'ci_history', {'content': 'Unrelated completed build ' + str(index)})
        result = self.memory.recall(self.job, 'neutron repository arbitration')
        self.assertTrue(any('neutron scheduler' in row['record'].get('content', '') for row in result['records']))
        self.assertNotIn(b'neutron', self.database.read_bytes())
        # Existing installations get a bounded oldest-first index upgrade.
        self.store.tx(lambda db: (db.execute('DELETE FROM engineering_memory_terms'), db.execute('DELETE FROM engineering_memory_indexed')))
        result = self.memory.recall(self.job, 'neutron scheduler')
        self.assertTrue(any('neutron scheduler' in row['record'].get('content', '') for row in result['records']))
        self.assertLessEqual(self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_memory_indexed').fetchone()[0]), 16)

    def test_embedding_vectors_reuse_content_and_stay_scoped_and_model_bound(self):
        calls = []
        def post(url, **kwargs):
            inputs = kwargs['json']['input']
            calls.append(inputs)
            self.assertLessEqual(kwargs['timeout'][1], .6)
            self.assertFalse(kwargs['allow_redirects'])
            return EmbeddingResponse(inputs)
        rows = [('one', {'content': 'private architecture'}), ('two', {'content': 'private caller'})]
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed',
                  'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'a' * 64}
        with patch.dict(os.environ, config), patch('requests.Session.post', side_effect=post):
            first = self.memory.semantic_scores('query', rows, namespace='authorized-one')
            self.assertEqual({'one', 'two'}, set(first))
            restarted = EngineeringMemory(self.store, self.runtime)
            self.assertEqual(first, restarted.semantic_scores('query', rows, namespace='authorized-one'))
            self.assertEqual(1, len(calls))
            restarted.semantic_scores('new-query', rows, namespace='authorized-one')
            self.assertEqual(1, len(calls[-1]))
            restarted.semantic_scores('query', rows, namespace='authorized-two')
            self.assertEqual(3, len(calls[-1]))
            with patch.dict(os.environ, {'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'new-embed'}):
                restarted.semantic_scores('query', rows, namespace='authorized-one')
            self.assertEqual(3, len(calls[-1]))
            before = len(calls)
            with patch.dict(os.environ, {'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'b' * 64}):
                restarted.semantic_scores('query', rows, namespace='authorized-one')
            self.assertEqual(before + 1, len(calls))
            self.assertEqual(3, len(calls[-1]))
        self.assertNotIn(b'private architecture', self.database.read_bytes())
        self.assertNotIn(b'new-query', self.database.read_bytes())

    def test_mutable_encoder_identity_ranks_without_durable_vector_reuse(self):
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed'}
        for revision in ('', 'latest', 'main'):
            with self.subTest(revision=revision), patch.dict(os.environ, dict(config, GATEWAY_ENGINEERING_EMBEDDING_REVISION=revision)), \
                    patch('requests.Session.post', side_effect=lambda url, **kwargs: EmbeddingResponse(kwargs['json']['input'])) as post:
                for _ in range(2):
                    self.assertEqual({'one'}, set(self.memory.semantic_scores('query', [('one', {'content': 'private'})], namespace='scope')))
                self.assertEqual(2, post.call_count)
        self.assertFalse(self.database.with_suffix('.engineering.key').exists())
        def count(db):
            self.memory.schema(db)
            return db.execute('SELECT COUNT(*) FROM engineering_embedding_cache').fetchone()[0]
        self.assertEqual(0, self.store.tx(count))

    def test_corrupt_derived_vectors_are_rebuilt_without_discarding_protected_history(self):
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed',
                  'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'a' * 64}
        rows = [('one', {'content': 'private'})]
        self.memory.remember(self.job, 'decision', {'content': 'Retained private architecture'})
        with patch.dict(os.environ, config), patch('requests.Session.post', side_effect=lambda url, **kwargs: EmbeddingResponse(kwargs['json']['input'])) as post:
            self.assertIsNotNone(self.memory.semantic_scores('query', rows, namespace='scope'))
            for malformed in ('invalid envelope', 'invalid authenticated data', 'invalid JSON', 'invalid vector'):
                with self.subTest(malformed=malformed):
                    def corrupt(db):
                        scope, identity, payload = db.execute('SELECT scope,id,payload FROM engineering_embedding_cache LIMIT 1').fetchone()
                        if malformed == 'invalid authenticated data':
                            envelope = json.loads(payload)
                            envelope['ciphertext'] = ('A' if envelope['ciphertext'][0] != 'A' else 'B') + envelope['ciphertext'][1:]
                            payload = json.dumps(envelope)
                        elif malformed in {'invalid JSON', 'invalid vector'}:
                            payload = EngineeringCipher.encrypt(db, 'embedding:' + scope + ':' + identity,
                                                                '{invalid' if malformed == 'invalid JSON' else '{"not":"vector"}')
                        else:
                            payload = 'invalid envelope'
                        db.execute('UPDATE engineering_embedding_cache SET payload=? WHERE scope=? AND id=?', (payload, scope, identity))
                    self.store.tx(corrupt)
                    before = post.call_count
                    self.assertIsNotNone(self.memory.semantic_scores('query', rows, namespace='scope'))
                    self.assertEqual(before + 1, post.call_count)
                    self.assertEqual(1, len(post.call_args.kwargs['json']['input']))
                    self.assertIsNotNone(self.memory.semantic_scores('query', rows, namespace='scope'))
                    self.assertEqual(before + 1, post.call_count)
            self.assertEqual(1, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_memory').fetchone()[0]))

    def test_vector_cache_key_loss_fails_before_network_even_after_encoder_revision_change(self):
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed',
                  'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'a' * 64}
        with patch.dict(os.environ, config), patch('requests.Session.post', side_effect=lambda url, **kwargs: EmbeddingResponse(kwargs['json']['input'])) as post:
            self.memory.semantic_scores('query', [('one', {'content': 'private'})], namespace='scope')
            key = self.database.with_suffix('.engineering.key')
            key.unlink()
            for revision in ('a' * 64, 'b' * 64):
                with patch.dict(os.environ, {'GATEWAY_ENGINEERING_EMBEDDING_REVISION': revision}):
                    with self.assertRaisesRegex(ValueError, 'key is missing'):
                        self.memory.semantic_scores('query', [('one', {'content': 'private'})], namespace='scope')
            self.assertEqual(1, post.call_count)
            self.assertFalse(key.exists())

    def test_frozen_encoder_and_admission_are_rechecked_before_and_during_transport(self):
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed',
                  'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'a' * 64}
        rows = [('one', {'content': 'private'})]
        with patch.dict(os.environ, config), patch('requests.Session.post') as post:
            selected = embedding_configuration()
            with patch.dict(os.environ, {'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'b' * 64}):
                with self.assertRaises(PermissionError):
                    self.memory.semantic_scores('query', rows, namespace='scope', configuration=selected)
            for error in (PermissionError('revoked'), InterruptedError('cancelled'), ValueError('binding changed')):
                with self.subTest(error=error):
                    with self.assertRaises((PermissionError, InterruptedError)):
                        self.memory.semantic_scores('query', rows, namespace='scope', configuration=selected,
                                                    validate=unittest.mock.Mock(side_effect=error))
            post.assert_not_called()
            class ChangedResponse(EmbeddingResponse):
                def iter_content(self, size):
                    yield b'{"data":'
                    os.environ['GATEWAY_ENGINEERING_EMBEDDING_REVISION'] = 'b' * 64
                    yield b'[]}'
            post.return_value = ChangedResponse([])
            with self.assertRaises(PermissionError):
                self.memory.semantic_scores('query', rows, namespace='scope', configuration=selected)
            self.assertEqual(1, post.call_count)
            self.assertEqual(0, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_embedding_cache').fetchone()[0]))

    def test_admission_is_rechecked_even_when_all_vectors_are_cached(self):
        config = {'GATEWAY_ENGINEERING_EMBEDDINGS_URL': 'http://127.0.0.1:8080', 'GATEWAY_ENGINEERING_EMBEDDING_MODEL': 'local-embed',
                  'GATEWAY_ENGINEERING_EMBEDDING_REVISION': 'a' * 64}
        rows = [('one', {'content': 'private'})]
        with patch.dict(os.environ, config), patch('requests.Session.post', side_effect=lambda url, **kwargs: EmbeddingResponse(kwargs['json']['input'])) as post:
            self.memory.semantic_scores('query', rows, namespace='scope')
            guard = unittest.mock.Mock(side_effect=[None, PermissionError('revoked')])
            with self.assertRaises(PermissionError):
                self.memory.semantic_scores('query', rows, namespace='scope', validate=guard)
            self.assertEqual(2, guard.call_count)
            self.assertEqual(1, post.call_count)

    def test_selected_only_and_session_only_never_run_auxiliary_embeddings(self):
        self.memory.semantic_scores = unittest.mock.Mock()
        self.job['execution_binding'] = {'routing_policy': 'SELECTED_ONLY'}
        self.assertIsNone(self.memory.task_scores(self.job, 'query', [('one', {'content': 'code'})]))
        self.job.pop('execution_binding')
        self.job['request']['memory_mode'] = 'SESSION_ONLY'
        self.assertIsNone(self.memory.task_scores(self.job, 'query', [('one', {'content': 'code'})]))
        self.memory.semantic_scores.assert_not_called()
