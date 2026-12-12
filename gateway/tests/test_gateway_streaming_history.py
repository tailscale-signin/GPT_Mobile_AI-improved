"""Authenticated streaming backup, cold read-through and failed-publication regressions."""
import base64
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tracemalloc
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import test_gateway_v14_engineering_memory as memory_fixtures
import test_gateway_v14_engineering as engineering_fixtures
import test_gateway_post_merge_recovery as recovery_fixtures
from cryptography.exceptions import InvalidTag
from v14.engineering_artifacts import EngineeringArtifacts
from v14.engineering_backup import backup, restore, verify, history_capacity
from v14.engineering_cold_history import compact
from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import ExecutionBindingError


class StreamingHistoryTests(unittest.TestCase):
    setUp = memory_fixtures.EngineeringMemoryTests.setUp
    tearDown = memory_fixtures.EngineeringMemoryTests.tearDown

    def seed(self, uncertain=False):
        job = dict(self.job, state='COMPLETED', revision=1)
        self.store.tx(lambda db: db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
            (job['id'], job['principal'], 'request', 'request-digest', 'COMPLETED', 1, 1000., None, json.dumps(job))))
        content = {'content': 'private retained evidence π\n' * 40000}
        reference = EngineeringArtifacts(self.store).put_json(job, content, 'final-report')
        if uncertain:
            def record(db):
                db.execute('CREATE TABLE engineering_operations(id TEXT PRIMARY KEY,job_id TEXT,revision INTEGER,state TEXT,payload TEXT)')
                db.execute('INSERT INTO engineering_operations VALUES(?,?,?,?,?)', ('operation', job['id'], 1, 'UNKNOWN_OUTCOME', '{"dispatched":true}'))
            self.store.tx(record)
        archive = self.root / 'source.enc'
        backup(self.database, archive, 'long private password')
        return job, content, reference, archive

    def test_compaction_keeps_identity_and_pins_with_authenticated_cold_read_through(self):
        job, content, reference, archive = self.seed()
        report = compact(archive, self.database, 'long private password')
        self.assertEqual(1, report['compacted_terminal_jobs'])
        self.assertTrue(report['operation_tombstones_preserved'])
        self.assertEqual(job, self.store.get(job['id']))
        reconstructed = self.store.reconstruct(job['id'], job['principal'])
        self.assertEqual(job, reconstructed['task'])
        self.assertFalse(reconstructed['reconstruction']['history_complete'])
        self.assertTrue(reconstructed['reconstruction']['migrated_baseline'])
        self.assertFalse(reconstructed['reconstruction']['execution_authority_restored'])
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))
        with closing(sqlite3.connect(self.database)) as db, db:
            self.assertEqual(0, db.execute('SELECT COUNT(*) FROM engineering_artifact_chunks').fetchone()[0])
            self.assertEqual(1, db.execute('SELECT COUNT(*) FROM engineering_artifact_pins').fetchone()[0])
            self.assertEqual(('request', 'request-digest'), db.execute('SELECT request_id,request_digest FROM engineering_jobs').fetchone())
            self.assertEqual(0, history_capacity(db)['retained'])
        self.assertEqual(0, compact(archive, self.database, 'long private password')['compacted_terminal_jobs'])
        # A subsequent portable backup includes cold records, never broken file pointers.
        portable = self.root / 'portable.enc'
        backup(self.database, portable, 'long private password')
        recovered = restore(portable, self.root / 'recovered', 'long private password')
        self.runtime._durable_connect = lambda: sqlite3.connect(recovered)
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))
        self.assertEqual(job, self.store.get(job['id']))

    def test_cold_key_loss_cannot_create_a_replacement_key_or_grant_a_new_owner(self):
        job, content, reference, archive = self.seed()
        compact(archive, self.database, 'long private password')
        self.assertIsNone(self.store.get(job['id'], principal='other'))
        with self.assertRaises(ExecutionBindingError):
            EngineeringArtifacts(self.store).page(dict(job, principal='other'), reference['result_ref'])
        self.database.with_suffix('.engineering.key').unlink()
        with self.assertRaises(ValueError):
            self.store.tx(lambda db: EngineeringCipher.encrypt(db, 'new', 'new value'))
        self.assertFalse(self.database.with_suffix('.engineering.key').exists())

    def test_cold_backup_expansion_obeys_disk_and_time_limits_before_archive_publication(self):
        from v14.engineering_archive_stream import file_digest
        from v14.engineering_cold_history import iter_artifact_chunks
        job, content, reference, archive = self.seed()
        compact(archive, self.database, 'long private password')
        original = file_digest(self.database)
        with closing(sqlite3.connect(self.database)) as db:
            page_size = db.execute('PRAGMA page_size').fetchone()[0]
            compacted_bytes = db.execute('PRAGMA page_count').fetchone()[0] * page_size
        bounded = self.root / 'disk-bounded.enc'
        with patch('v14.engineering_archive_stream.MAX_DATABASE_BYTES', compacted_bytes + 4 * page_size):
            with self.assertRaises(sqlite3.DatabaseError):
                backup(self.database, bounded, 'long private password')
        self.assertFalse(bounded.exists())
        self.assertEqual(original, file_digest(self.database))
        self.assertFalse(list(self.root.glob('.engineering-snapshot-*')))

        clock, observed = [0.], []
        def timed_chunks(*args, **kwargs):
            for row in iter_artifact_chunks(*args, **kwargs):
                observed.append(row[0])
                if len(observed) == 2:
                    clock[0] = 601.
                yield row
        timed = self.root / 'time-bounded.enc'
        with patch('v14.engineering_backup.time.monotonic', side_effect=lambda: clock[0]), \
                patch('v14.engineering_cold_history.iter_artifact_chunks', timed_chunks):
            with self.assertRaisesRegex(ValueError, 'disk or time bound'):
                backup(self.database, timed, 'long private password')
        self.assertEqual([0, 1], observed)
        self.assertFalse(timed.exists())
        self.assertFalse(list(self.root.glob('.engineering-snapshot-*')))
        self.assertEqual(original, file_digest(self.database))
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))

    def test_explicit_parent_metadata_update_rehydrates_same_identity_and_keeps_portable_backups(self):
        job, content, reference, archive = self.seed()
        compact(archive, self.database, 'long private password')
        def edit(db):
            restored = self.store.get_in_transaction(db, job['id'], job['principal'])
            restored['data']['recovery_note'] = 'retained follow-up'
            db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(restored), job['id']))
        self.store.tx(edit)
        self.assertEqual('retained follow-up', self.store.get(job['id'])['data']['recovery_note'])
        self.assertEqual(0, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_cold_jobs').fetchone()[0]))
        portable = self.root / 'updated.enc'
        backup(self.database, portable, 'long private password')
        self.assertGreater(verify(portable, 'long private password')['record_counts']['engineering_artifact_chunks'], 0)
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))

    def test_legacy_authenticated_backup_remains_readable(self):
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        from v14.engineering_backup import AAD, derive
        job, content, reference, archive = self.seed()
        with closing(sqlite3.connect(self.database)) as db, db:
            binary, key = db.serialize(), EngineeringCipher.key(db)
        salt, nonce = os.urandom(16), os.urandom(12)
        payload = json.dumps({'schema_version': 1, 'encryption_version': 1, 'database': base64.b64encode(binary).decode(), 'engineering_key': base64.b64encode(key).decode()}).encode()
        old = self.root / 'legacy.enc'
        old.write_bytes(AAD + salt + nonce + AESGCM(derive('long private password', salt)).encrypt(nonce, payload, AAD))
        self.assertEqual(1, verify(old, 'long private password')['format_version'])
        restored = restore(old, self.root / 'legacy-restored', 'long private password')
        self.runtime._durable_connect = lambda: sqlite3.connect(restored)
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))

    def test_unknown_dispatch_and_its_pinned_bytes_remain_hot(self):
        job, content, reference, archive = self.seed(uncertain=True)
        report = compact(archive, self.database, 'long private password')
        self.assertEqual(0, report['compacted_terminal_jobs'])
        self.assertEqual(1, report['skipped_jobs'])
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))
        self.assertEqual('UNKNOWN_OUTCOME', self.store.read(lambda db: db.execute('SELECT state FROM engineering_operations').fetchone()[0]))

    def test_skipped_unknown_job_does_not_starve_a_later_eligible_job(self):
        job, content, reference, archive = self.seed(uncertain=True)
        later = dict(job, id='later-job')
        self.store.tx(lambda db: db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
            (later['id'], later['principal'], 'later-request', 'later-digest', 'COMPLETED', 1, 1000., None, json.dumps(later))))
        complete_archive = self.root / 'complete.enc'
        backup(self.database, complete_archive, 'long private password')
        with patch('v14.engineering_cold_history.MAX_COLD_RECORDS', 1):
            report = compact(complete_archive, self.database, 'long private password')
        self.assertEqual(1, report['compacted_terminal_jobs'])
        self.assertEqual(1, report['skipped_jobs'])
        self.assertEqual(later, self.store.get(later['id']))
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))

    def test_failed_cold_file_publication_never_removes_hot_evidence(self):
        job, content, reference, archive = self.seed()
        with patch('v14.engineering_cold_history.sync_directory', side_effect=OSError('injected interrupted publication')):
            with self.assertRaises(OSError):
                compact(archive, self.database, 'long private password')
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))
        self.assertEqual(job, self.store.get(job['id']))
        self.assertGreater(self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_artifact_chunks').fetchone()[0]), 0)

    def test_process_exit_before_descriptor_commit_keeps_the_hot_journal_readable(self):
        job, content, reference, archive = self.seed()
        script = """
import os, sys
import v14.engineering_cold_history as history
original = history.sync_directory
def crash(path):
    original(path)
    os._exit(91)
history.sync_directory = crash
history.compact(sys.argv[1], sys.argv[2], 'long private password')
"""
        result = subprocess.run([sys.executable, '-c', script, str(archive), str(self.database)],
            env=dict(os.environ, PYTHONPATH=str(Path(__file__).resolve().parents[1])), timeout=15)
        self.assertEqual(91, result.returncode)
        self.assertEqual(job, self.store.get(job['id']))
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))
        self.assertEqual(1, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_artifact_pins').fetchone()[0]))
        # The OS released the maintenance lock; retry can compact normally.
        self.assertEqual(1, compact(archive, self.database, 'long private password')['compacted_terminal_jobs'])

    def test_changed_or_missing_cold_bytes_fail_closed_without_execution(self):
        job, content, reference, archive = self.seed()
        compact(archive, self.database, 'long private password')
        files = sorted((self.root / 'cold-history').glob('*.bin'))
        for path in files:
            path.unlink()
        with self.assertRaises(ExecutionBindingError):
            EngineeringArtifacts(self.store).json_value(job, reference)
        with self.assertRaises(OSError):
            self.store.get(job['id'])

    def test_streaming_backup_exceeds_legacy_bound_without_whole_database_allocations(self):
        job, content, reference, archive = self.seed()
        # A caller can select 514 MiB for the dedicated qualification run. The
        # ordinary gate retains a fast multi-frame case with the same code path.
        size = int(os.getenv('GATEWAY_ARCHIVE_QUALIFICATION_MIB', '4')) * 1024 * 1024
        self.store.tx(lambda db: db.execute('CREATE TABLE large_snapshot(data BLOB)'))
        self.store.tx(lambda db: db.execute('INSERT INTO large_snapshot VALUES(zeroblob(?))', (size,)))
        target = self.root / 'streamed.enc'
        tracemalloc.start()
        try:
            with patch('v14.engineering_backup.LIMIT', 1):
                backup(self.database, target, 'long private password')
                receipt = verify(target, 'long private password')
            _, peak = tracemalloc.get_traced_memory()
        finally:
            tracemalloc.stop()
        self.assertEqual(2, receipt['format_version'])
        self.assertGreater(receipt['database_bytes'], size)
        self.assertLess(peak, 24 * 1024 * 1024)
        if os.getenv('GATEWAY_ARCHIVE_QUALIFICATION_MIB'):
            print('STREAM_ARCHIVE_QUALIFICATION ' + json.dumps({'database_bytes': receipt['database_bytes'], 'python_peak_bytes': peak, 'format_version': receipt['format_version']}))
        # Removing the authenticated final frame prevents publication/restoration.
        raw = target.read_bytes() if size < 8 * 1024 * 1024 else None
        if raw is not None:
            broken = self.root / 'truncated.enc'
            broken.write_bytes(raw[:-32])
            with self.assertRaises((ValueError, InvalidTag)):
                restore(broken, self.root / 'unpublished', 'long private password')
            self.assertFalse((self.root / 'unpublished').exists())


class ColdHistoryConsumerTests(unittest.TestCase):
    def setUp(self):
        self.fixture = engineering_fixtures.DurableEngineeringTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.tearDown)
        self.store, self.service = self.fixture.store, self.fixture.service
        self.root = Path(self.fixture.temp.name)
        self.database = self.root / 'jobs.db'

    def test_control_dashboard_and_capture_inventory_keep_the_same_retained_evidence(self):
        from v14.activity import ActivityTracker, desktop_snapshot
        from v14.diagnostic_support import engineering_inventory
        from v14.retained_work_control import RetainedWorkControl

        job = self.store.create('owner', self.fixture.request)
        job, lease, _ = self.store.claim(job['id'])
        job['diagnostic_capture'] = {'session_id': 'saved-capture'}
        job['message'] = 'Retained completion evidence'
        job['data']['head_sha'] = 'a' * 40
        job['data']['final_report'] = {'terminal_receipt': {
            'status': 'COMPLETED', 'acceptance_verified': True, 'required_criteria': 1,
            'verified_criteria': 1, 'remaining_criteria': 0, 'task_scope': 'implement'}}
        self.store.complete(job, lease, 'COMPLETED', {})
        self.service.authorized = lambda saved: saved['principal'] == 'owner'
        controls = RetainedWorkControl(self.fixture.runtime, self.service)
        before_controls = controls.listing()
        before_capture = engineering_inventory(self.service, 'owner', 'saved-capture')
        self.assertEqual(1, len(before_capture['jobs']))
        # The dashboard also has an empty generation inventory in this fixture.
        self.store.tx(lambda db: db.execute('CREATE TABLE gateway_jobs('
            'job_id TEXT PRIMARY KEY,public_json TEXT,status TEXT,created_at REAL,updated_at REAL)'))
        tracker = ActivityTracker()
        state = SimpleNamespace(snapshot=lambda: {})
        def dashboard():
            return desktop_snapshot(self.fixture.runtime, state, tracker, include_inventory=False)
        before_dashboard = dashboard()
        self.assertIsNone(before_dashboard['historyError'])
        archive = self.root / 'consumers.enc'
        backup(self.database, archive, 'long private password')
        self.assertEqual(1, compact(archive, self.database, 'long private password')['compacted_terminal_jobs'])
        with self.subTest(view='retained_controls'):
            self.assertEqual(before_controls, controls.listing())
        with self.subTest(view='diagnostic_capture'):
            self.assertEqual(before_capture, engineering_inventory(self.service, 'owner', 'saved-capture'))
        with self.subTest(view='dashboard'):
            self.assertEqual(before_dashboard['engineering'], dashboard()['engineering'])
        self.assertEqual([], engineering_inventory(self.service, 'other', 'saved-capture')['jobs'])
        self.assertEqual([], engineering_inventory(self.service, 'owner', 'other-capture')['jobs'])
        self.service.authorized = lambda saved: False
        denied = engineering_inventory(self.service, 'owner', 'saved-capture')
        self.assertEqual('access_denied', denied['availability'])
        self.assertFalse(denied['complete'])


class ColdHistoryRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.fixture = recovery_fixtures.PostMergeRecoveryTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.store = self.fixture.store
        self.root = Path(self.fixture.fixture.temp.name)
        self.database = self.root / 'jobs.db'

    def retained_child(self, parent_state='VERIFY', missing_parent_link=False):
        from v14.engineering_post_merge_recovery import enqueue
        with patch('v14.engineering_source.prepare_source'):
            child = enqueue(self.fixture.service, self.fixture.job, self.fixture.failed)
        EngineeringArtifacts(self.store).put_json(child, {'evidence': 'retained'}, 'recovery-evidence')
        claimed, lease, _ = self.store.claim(child['id'])
        self.store.complete(claimed, lease, 'COMPLETED', {})
        self.store.complete(self.fixture.job, self.fixture.lease, parent_state, {})
        parent = self.store.get(self.fixture.job['id'])
        self.assertEqual(child['id'], self.store.recovery_for(parent)['id'])
        if missing_parent_link:
            parent['data'].pop('post_merge_recovery_job_id')
            parent['data'].pop('recovery_budget_reservation')
            self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(parent), parent['id'])))
        archive = self.root / 'recovery.enc'
        backup(self.database, archive, 'long private password')
        report = compact(archive, self.database, 'long private password')
        self.assertEqual(2 if parent_state == 'COMPLETED' else 1, report['compacted_terminal_jobs'])
        return self.store.get(parent['id']), self.store.get(child['id'])

    def test_active_parent_reconciles_its_cold_terminal_child_without_new_admission(self):
        from v14.engineering_post_merge_recovery import enqueue
        parent, child = self.retained_child()
        self.assertEqual(child, self.store.recovery_for(parent))
        parent, _, _ = self.store.claim(parent['id'])
        self.fixture.backend.api.side_effect = AssertionError('Retained recovery cannot prepare new source')
        self.fixture.service.validate_execution.side_effect = AssertionError('Retained recovery cannot select a new model')
        self.fixture.service.preflight_submission.side_effect = AssertionError('Retained recovery cannot repeat admission')
        self.assertEqual(child, enqueue(self.fixture.service, parent, dict(self.fixture.failed, branch_head='e' * 40)))
        self.assertEqual(2, len(self.store.list('owner')))

    def test_cold_parent_metadata_update_preserves_its_entire_authenticated_payload(self):
        parent, child = self.retained_child(parent_state='COMPLETED', missing_parent_link=True)
        self.assertEqual(child, self.store.recovery_for(parent))
        self.assertEqual(parent, self.store.get(parent['id']))
        # The update rehydrates only the parent; the child remains compacted.
        self.assertEqual([child['id']], self.store.read(lambda db: [row[0] for row in db.execute(
            'SELECT job_id FROM engineering_cold_jobs')]))
        portable = self.root / 'reconciled.enc'
        backup(self.database, portable, 'long private password')
        restored = restore(portable, self.root / 'restored', 'long private password')
        self.fixture.fixture.runtime._durable_connect = lambda: sqlite3.connect(restored)
        self.assertEqual(parent, self.store.get(parent['id']))
        self.assertEqual(child, self.store.recovery_for(parent))

    def test_cold_query_metadata_cannot_rebind_an_authenticated_recovery(self):
        parent, child = self.retained_child()
        def corrupt(db):
            marker = json.loads(db.execute('SELECT data FROM engineering_jobs WHERE id=?', (child['id'],)).fetchone()[0])
            marker['recovery_of'] = 'another-parent'
            encoded = json.dumps(marker)
            db.execute('UPDATE engineering_cold_jobs SET marker_json=? WHERE job_id=?', (encoded, child['id']))
            db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (encoded, child['id']))
        self.store.tx(corrupt)
        with self.assertRaisesRegex(ValueError, 'query metadata'):
            self.store.get(child['id'])


class ColdHistoryWiringTests(unittest.TestCase):
    def setUp(self):
        import test_gateway_v14_engineering as fixtures
        self.fixture = fixtures.DurableEngineeringTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.tearDown)
        self.store, self.service = self.fixture.store, self.fixture.service
        self.runtime = self.fixture.runtime
        self.root = Path(self.fixture.temp.name)
        self.database = self.root / 'jobs.db'

    def compact_jobs(self, legacy=False):
        self.store.tx(lambda db: EngineeringCipher.key(db, create=True))
        archive = self.root / 'wiring.enc'
        backup(self.database, archive, 'cold wiring password')
        report = compact(archive, self.database, 'cold wiring password')
        if legacy:
            self.legacy_markers()
        return report

    def legacy_markers(self):
        # Packages before metadata indexing retained only the small marker.
        # Keep both copies equal without altering original encrypted bytes.
        def old_markers(db):
            for job_id, raw in db.execute('SELECT job_id,marker_json FROM engineering_cold_jobs').fetchall():
                value = json.loads(raw)
                value.pop('recovery_of', None)
                value.pop('diagnostic_capture', None)
                marker = json.dumps(value, sort_keys=True, separators=(',', ':'))
                db.execute('UPDATE engineering_cold_jobs SET marker_json=? WHERE job_id=?', (marker, job_id))
                db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (marker, job_id))
        self.store.tx(old_markers)

    def finished_job(self):
        created = self.store.create('owner', self.fixture.request)
        job, lease, _ = self.store.claim(created['id'])
        job['diagnostic_capture'] = {'session_id': 'cold-session'}
        job['message'] = 'Retained terminal detail'
        job['data']['head_sha'] = 'a' * 40
        job['data']['final_report'] = {'terminal_receipt': {'status': 'FAILED', 'checkpoint_revision': job['revision']}}
        self.store.complete(job, lease, 'FAILED', {})
        return self.store.get(job['id'])

    def test_supervisor_listing_and_removal_lookup_keep_the_original_compacted_job(self):
        from v14.retained_work_control import RetainedWorkControl
        job = self.finished_job()
        control = RetainedWorkControl(self.runtime, self.service)
        before, detail = control.listing(), control.read(job['id'])
        self.assertTrue(detail['removal_available'])
        self.assertEqual(1, self.compact_jobs(legacy=True)['compacted_terminal_jobs'])
        self.assertEqual(before, control.listing())
        self.assertEqual(detail, control.read(job['id']))
        self.assertEqual(job, self.store.get(job['id']))
        cold_files = list((self.root / 'cold-history').glob('*.bin'))
        self.assertTrue(cold_files)
        ciphertexts = {path: path.read_bytes() for path in cold_files}
        for path, ciphertext in ciphertexts.items():
            path.write_bytes(ciphertext[:-1] + bytes([ciphertext[-1] ^ 1]))
        with self.assertRaises(ValueError):
            control.listing()
        with self.assertRaises(ValueError):
            control.read(job['id'])
        for path, ciphertext in ciphertexts.items():
            path.write_bytes(ciphertext)
        for path in (self.root / 'cold-history').glob('*.bin'):
            path.unlink()
        with self.assertRaises(OSError):
            control.listing()
        with self.assertRaises(OSError):
            control.read(job['id'])

    def test_diagnostic_capture_keeps_verified_receipts_for_legacy_compacted_jobs(self):
        from v14.diagnostic_support import engineering_inventory
        job = self.finished_job()
        before = engineering_inventory(self.service, 'owner', 'cold-session')
        self.assertEqual([job['id']], [item['job_id'] for item in before['jobs']])
        self.assertEqual(1, self.compact_jobs(legacy=True)['compacted_terminal_jobs'])
        self.assertEqual(before, engineering_inventory(self.service, 'owner', 'cold-session'))
        self.assertEqual([], engineering_inventory(self.service, 'other-owner', 'cold-session')['jobs'])
        self.assertEqual([], engineering_inventory(self.service, 'owner', 'other-session')['jobs'])
        for path in (self.root / 'cold-history').glob('*.bin'):
            path.unlink()
        with self.assertRaises(OSError):
            engineering_inventory(self.service, 'owner', 'cold-session')

    def test_dashboard_keeps_authenticated_terminal_metadata_after_compaction(self):
        from types import SimpleNamespace
        from v14.activity import desktop_snapshot
        job = self.finished_job()
        self.store.tx(lambda db: db.execute('CREATE TABLE gateway_jobs(job_id TEXT,public_json TEXT,status TEXT,created_at REAL,updated_at REAL)'))
        service = SimpleNamespace(snapshot=lambda: {})
        tracker = SimpleNamespace(snapshot=lambda principal: {})
        snapshot = lambda: desktop_snapshot(self.runtime, service, tracker, principal='owner', include_inventory=False)
        before = snapshot()
        self.assertIsNone(before['historyError'])
        self.assertEqual(job['created_at'], before['engineering'][0]['started'])
        self.assertEqual(1, self.compact_jobs(legacy=True)['compacted_terminal_jobs'])
        after = snapshot()
        self.assertIsNone(after['historyError'])
        self.assertEqual(before['engineering'], after['engineering'])
        for path in (self.root / 'cold-history').glob('*.bin'):
            path.unlink()
        self.assertIsNotNone(snapshot()['historyError'])

    def test_projected_capture_identity_is_authenticated_without_copying_unneeded_metadata(self):
        from v14.diagnostic_support import engineering_inventory
        job = self.finished_job()
        job['diagnostic_capture']['source_detail'] = 'retained private capture metadata'
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(job), job['id'])))
        before = engineering_inventory(self.service, 'owner', 'cold-session')
        self.assertEqual(1, self.compact_jobs()['compacted_terminal_jobs'])
        marker = self.store.read(lambda db: json.loads(db.execute('SELECT marker_json FROM engineering_cold_jobs').fetchone()[0]))
        self.assertEqual({'session_id': 'cold-session'}, marker['diagnostic_capture'])
        self.assertEqual(job, self.store.get(job['id']))
        self.assertEqual(before, engineering_inventory(self.service, 'owner', 'cold-session'))
        marker['diagnostic_capture']['session_id'] = 'forged-session'
        encoded = json.dumps(marker)
        def corrupt(db):
            db.execute('UPDATE engineering_cold_jobs SET marker_json=? WHERE job_id=?', (encoded, job['id']))
            db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (encoded, job['id']))
        self.store.tx(corrupt)
        with self.assertRaisesRegex(ValueError, 'query metadata'):
            self.store.get(job['id'])
        with self.assertRaisesRegex(ValueError, 'query metadata'):
            engineering_inventory(self.service, 'owner', 'forged-session')

    def test_nullable_query_identities_are_distinct_from_missing_legacy_fields(self):
        from v14.diagnostic_support import engineering_inventory
        from v14.engineering_cold_history import job_payload
        job = self.finished_job()
        job['diagnostic_capture'] = None
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(job), job['id'])))
        self.assertEqual(1, self.compact_jobs()['compacted_terminal_jobs'])
        marker = self.store.read(lambda db: json.loads(db.execute('SELECT marker_json FROM engineering_cold_jobs').fetchone()[0]))
        self.assertIn('diagnostic_capture', marker)
        self.assertIn('recovery_of', marker)
        self.assertIsNone(marker['diagnostic_capture'])
        self.assertIsNone(marker['recovery_of'])
        with patch('v14.engineering_cold_history.job_payload', wraps=job_payload) as hydrate:
            self.assertEqual([], engineering_inventory(self.service, 'owner', 'no-capture')['jobs'])
            hydrate.assert_not_called()
        with patch.object(self.store, 'decode', wraps=self.store.decode) as hydrate:
            self.assertIsNone(self.store.recovery_for(job))
            # recovery_for reads the parent once, but no legacy candidates.
            self.assertEqual(1, hydrate.call_count)
        self.legacy_markers()
        with patch('v14.engineering_cold_history.job_payload', wraps=job_payload) as hydrate:
            self.assertEqual([], engineering_inventory(self.service, 'owner', 'no-capture')['jobs'])
            self.assertEqual(1, hydrate.call_count)
        with patch.object(self.store, 'decode', wraps=self.store.decode) as hydrate:
            self.assertIsNone(self.store.recovery_for(job))
            self.assertEqual(2, hydrate.call_count)


class ColdRecoveryWiringTests(unittest.TestCase):
    def setUp(self):
        import test_gateway_post_merge_recovery as fixtures
        self.fixture = fixtures.PostMergeRecoveryTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.store, self.service = self.fixture.store, self.fixture.service
        self.root = Path(self.fixture.fixture.temp.name)
        self.database = self.root / 'jobs.db'

    compact_jobs = ColdHistoryWiringTests.compact_jobs
    legacy_markers = ColdHistoryWiringTests.legacy_markers

    def test_legacy_compacted_recovery_is_reconciled_once_from_its_original_parent(self):
        from v14.engineering_post_merge_recovery import enqueue
        parent = self.fixture.job
        with patch('v14.engineering_source.prepare_source'):
            child = enqueue(self.service, parent, self.fixture.failed)
        claimed, lease, _ = self.store.claim(child['id'])
        self.store.complete(claimed, lease, 'FAILED', {'answer': 'retained child result'})
        child = self.store.get(child['id'])
        self.assertEqual(child['id'], self.store.recovery_for(parent)['id'])
        original_parent = self.store.get(parent['id'])
        self.assertEqual(1, self.compact_jobs(legacy=True)['compacted_terminal_jobs'])
        self.assertEqual(child, self.store.recovery_for(parent))
        with patch('v14.engineering_source.prepare_source') as prepare:
            self.assertEqual(child['id'], enqueue(self.service, parent, self.fixture.failed)['id'])
            prepare.assert_not_called()
        self.assertEqual(original_parent, self.store.get(parent['id']))
        self.assertEqual(2, len(self.store.list('owner')))
        for path in (self.root / 'cold-history').glob('*.bin'):
            path.unlink()
        with self.assertRaises(OSError):
            self.store.recovery_for(parent)
        with patch('v14.engineering_source.prepare_source') as prepare:
            with self.assertRaises(OSError):
                enqueue(self.service, parent, self.fixture.failed)
            prepare.assert_not_called()
        self.assertEqual(2, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))

    def test_reconciling_a_compacted_parent_preserves_its_full_original_payload(self):
        from v14.engineering_post_merge_recovery import enqueue
        parent = self.fixture.job
        with patch('v14.engineering_source.prepare_source'):
            child = enqueue(self.service, parent, self.fixture.failed)
        claimed, lease, _ = self.store.claim(child['id'])
        self.store.complete(claimed, lease, 'FAILED', {'answer': 'retained child result'})
        parent['data']['answer'] = 'retained parent result'
        self.store.complete(parent, self.fixture.lease, 'FAILED', {'answer': 'retained parent result'})
        parent, child = self.store.get(parent['id']), self.store.get(child['id'])
        self.assertEqual(2, self.compact_jobs()['compacted_terminal_jobs'])
        self.assertEqual(child, self.store.recovery_for(parent))
        self.assertEqual(parent, self.store.get(parent['id']))
        self.assertEqual('retained parent result', self.store.get(parent['id'])['data']['answer'])
        self.assertEqual(2, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_cold_jobs').fetchone()[0]))

    def test_missing_recovery_metadata_promotes_cold_parent_and_keeps_portable_backup_valid(self):
        from v14.engineering_post_merge_recovery import enqueue
        parent = self.fixture.job
        with patch('v14.engineering_source.prepare_source'):
            child = enqueue(self.service, parent, self.fixture.failed)
        claimed, lease, _ = self.store.claim(child['id'])
        self.store.complete(claimed, lease, 'FAILED', {})
        parent['data']['answer'] = 'original parent evidence'
        self.store.complete(parent, self.fixture.lease, 'FAILED', {})
        parent, child = self.store.get(parent['id']), self.store.get(child['id'])
        parent['data'].pop('post_merge_recovery_job_id')
        parent['data'].pop('recovery_budget_reservation')
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(parent), parent['id'])))
        self.assertEqual(2, self.compact_jobs()['compacted_terminal_jobs'])
        ciphertexts = {path: path.read_bytes() for path in (self.root / 'cold-history').glob('*.bin')}
        self.assertEqual(child, self.store.recovery_for(parent))
        # The existing UPDATE trigger atomically removes only the promoted
        # parent's cold marker. Its original encrypted record is never rewritten.
        remaining = self.store.read(lambda db: [row[0] for row in db.execute('SELECT job_id FROM engineering_cold_jobs')])
        self.assertEqual([child['id']], remaining)
        self.assertEqual(ciphertexts, {path: path.read_bytes() for path in ciphertexts})
        self.assertEqual(parent, self.store.get(parent['id']))
        self.assertEqual(child['id'], parent['data']['post_merge_recovery_job_id'])
        self.assertEqual(child['request']['execution_budget'], parent['data']['recovery_budget_reservation'])
        self.assertEqual('original parent evidence', parent['data']['answer'])
        portable = self.root / 'repaired-parent.enc'
        backup(self.database, portable, 'cold wiring password')
        recovered = restore(portable, self.root / 'repaired-restored', 'cold wiring password')
        self.store.runtime._durable_connect = lambda: sqlite3.connect(recovered)
        self.assertEqual(parent, self.store.get(parent['id']))
        self.assertEqual(child, self.store.get(child['id']))
