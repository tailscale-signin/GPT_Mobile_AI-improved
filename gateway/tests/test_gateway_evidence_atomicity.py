"""Behavioral checks for durable, content-addressed evidence admission."""
import hashlib
from pathlib import Path
import sqlite3
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from v14.engineering import EngineeringStore
from v14.engineering_artifacts import EngineeringArtifacts
from v14.evidence import EvidenceLedger, MAX_INLINE_BYTES, canonical


class EvidenceAtomicityTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.runtime = SimpleNamespace(
            GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(),
            _durable_connect=lambda: sqlite3.connect(Path(self.temp.name) / 'jobs.db'))
        self.store = EngineeringStore(self.runtime, lambda: 2000.)
        self.ledger = EvidenceLedger(self.store)
        self.job = {'id': 'job', 'principal': 'owner', 'request': {'repository': 'owner/repository'},
                    'data': {'head_sha': 'a' * 40}}
        self.store.tx(lambda db: db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
            ('job', 'owner', 'request', 'digest', 'IMPLEMENT', 0, 0, None, canonical(self.job))))
        self.store.tx(EvidenceLedger.schema)
        self.payload = {'success': True, 'head_sha': 'a' * 40, 'result': {'rows': ['retained source ' * 100] * 120}}

    def counts(self):
        return self.store.read(lambda db: tuple(db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]
            for table in ('engineering_evidence', 'engineering_artifacts',
                          'engineering_artifact_chunks', 'engineering_artifact_pins')))

    def test_failed_index_append_rolls_back_large_artifact_chunks_and_pins(self):
        with patch('v14.workspace_evidence.index', side_effect=RuntimeError('index unavailable')):
            with self.assertRaisesRegex(RuntimeError, 'index unavailable'):
                self.ledger.append(self.job, 'source', self.payload)
        self.assertEqual((0, 0, 0, 0), self.counts())
        receipt = self.ledger.append(self.job, 'source', self.payload)
        reopened = EvidenceLedger(EngineeringStore(self.runtime))
        reference = reopened.read(self.job['id'], receipt['receipt_id'])['payload']['result_ref']
        encoded = canonical(self.payload).encode('utf-8')
        self.assertEqual(hashlib.sha256(encoded).hexdigest(), reference['sha256'])
        self.assertEqual(encoded, EngineeringArtifacts(self.store).read_bytes(self.job, reference))
        self.assertEqual(0, receipt['sequence'])

    def test_repin_failure_preserves_original_content_and_retry_reuses_its_identity(self):
        first = self.ledger.append(self.job, 'source', self.payload)
        original = self.ledger.read(self.job['id'], first['receipt_id'])['payload']['result_ref']
        before = self.counts()
        with patch('v14.workspace_evidence.index', side_effect=RuntimeError('index unavailable')):
            with self.assertRaises(RuntimeError):
                self.ledger.append(self.job, 'verification', self.payload)
        self.assertEqual(before, self.counts())
        second = self.ledger.append(self.job, 'verification', self.payload)
        retained = self.ledger.read(self.job['id'], second['receipt_id'])['payload']['result_ref']
        self.assertEqual(original, retained)
        self.assertEqual((2, 1, before[2], 2), self.counts())
        self.assertEqual(first['sha256'], self.ledger.page(self.job['id'])['receipts'][1]['previous_hash'])

    def test_ledger_byte_capacity_counts_encryption_and_leaves_no_orphan_artifact(self):
        small = {'result': {'count': 3}}
        # The plaintext fits this allowance; its encrypted envelope does not.
        with patch('v14.evidence.MAX_LEDGER_BYTES', len(canonical(small).encode()) + 1):
            with self.assertRaisesRegex(ValueError, 'evidence capacity'):
                self.ledger.append(self.job, 'source', small)
        self.assertEqual((0, 0, 0, 0), self.counts())
        with patch('v14.evidence.MAX_LEDGER_BYTES', 256):
            with self.assertRaisesRegex(ValueError, 'evidence capacity'):
                self.ledger.append(self.job, 'source', self.payload)
        self.assertEqual((0, 0, 0, 0), self.counts())

    def test_full_receipt_capacity_does_not_start_an_artifact_write(self):
        self.ledger.append(self.job, 'source', {'result': {'count': 3}})
        before = self.counts()
        with patch('v14.evidence.MAX_RECEIPTS', 1), patch.object(EngineeringArtifacts, 'put_json') as put:
            with self.assertRaisesRegex(ValueError, 'evidence capacity'):
                self.ledger.append(self.job, 'source', self.payload)
            put.assert_not_called()
        self.assertEqual(before, self.counts())

    def test_oversized_serialization_failure_is_atomic_and_foreign_owner_is_rejected(self):
        invalid = dict(self.payload, z_unsupported={1, 2})
        with self.assertRaises(TypeError):
            self.ledger.append(self.job, 'source', invalid)
        self.assertEqual((0, 0, 0, 0), self.counts())
        with self.assertRaises(PermissionError):
            self.ledger.append(dict(self.job, principal='different-owner'), 'source', self.payload)
        self.assertEqual((0, 0, 0, 0), self.counts())

    def test_utf8_byte_limit_preserves_exact_content_across_restart(self):
        payload = {'result': {'rows': ['\U0001f332' * 250] * 132}}
        encoded = canonical(payload).encode('utf-8')
        self.assertLess(len(canonical(payload)), MAX_INLINE_BYTES)
        self.assertGreater(len(encoded), MAX_INLINE_BYTES)
        receipt = self.ledger.append(self.job, 'source', payload)
        reopened = EngineeringStore(self.runtime)
        reference = EvidenceLedger(reopened).read(self.job['id'], receipt['receipt_id'])['payload']['result_ref']
        self.assertEqual(len(encoded), reference['byte_length'])
        self.assertEqual(payload, EngineeringArtifacts(reopened).json_value(self.job, reference))

    def test_inline_content_identity_is_stable_but_observations_remain_distinct(self):
        payload = {'success': True, 'result': {'count': 3, 'verified': False}}
        first = self.ledger.append(self.job, 'source', payload)
        reordered = {'result': {'verified': False, 'count': 3}, 'success': True}
        second = self.ledger.append(self.job, 'source', reordered)
        self.assertEqual(hashlib.sha256(canonical(payload).encode('utf-8')).hexdigest(), first['payload_sha256'])
        self.assertEqual(first['payload_sha256'], second['payload_sha256'])
        self.assertNotEqual(first['receipt_id'], second['receipt_id'])
        reopened = EvidenceLedger(EngineeringStore(self.runtime))
        for receipt in (first, second):
            read = reopened.read(self.job['id'], receipt['receipt_id'])
            self.assertEqual(receipt['payload_sha256'], read['payload_sha256'])
            self.assertEqual(payload, read['payload'])
            self.assertIsNone(reopened.read('foreign-job', receipt['receipt_id']))
        changed = self.ledger.append(self.job, 'source', {'success': True, 'result': {'count': 4, 'verified': False}})
        self.assertNotEqual(first['payload_sha256'], changed['payload_sha256'])


if __name__ == '__main__':
    unittest.main()
