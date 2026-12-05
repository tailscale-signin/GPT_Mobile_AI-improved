"""Authenticated streaming backup, cold read-through and failed-publication regressions."""
import base64
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tracemalloc
import unittest
from unittest.mock import patch

import test_gateway_v14_engineering_memory as memory_fixtures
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
        self.assertEqual(content, EngineeringArtifacts(self.store).json_value(job, reference))
        with sqlite3.connect(self.database) as db:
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
        with sqlite3.connect(self.database) as db:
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
