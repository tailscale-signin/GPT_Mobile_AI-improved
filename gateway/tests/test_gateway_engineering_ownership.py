"""Ownership observations exercise the real lease store and authenticated route."""
import hashlib
import json
import sqlite3
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

import test_gateway_v14_engineering as fixtures
from v14 import engineering_ownership as history
from v14.engineering import EngineeringStore
from v14.engineering_routes import install_engineering_routes
from v14.execution_binding import ExecutionBindingError


class OwnershipHistoryTests(unittest.TestCase):
    setUp = fixtures.DurableEngineeringTests.setUp
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def created(self, request_id='request'):
        return self.store.create('owner', dict(self.request, request_id=request_id))

    def transitions(self, job):
        return self.store.ownership_history(job['id'], 'owner')['transitions']

    def owner(self, job):
        return self.store.read(lambda db: tuple(db.execute(
            'SELECT j.state,j.revision,j.lease,e.epoch FROM engineering_jobs j '
            'LEFT JOIN engineering_owner_epochs e ON e.job_id=j.id WHERE j.id=?', (job['id'],)).fetchone()))

    def test_claim_release_and_restart_preserve_encrypted_owner_history_without_leases(self):
        self.runtime.gateway_instance_id = 'observed-process'
        created = self.created()
        job, lease, _ = self.store.claim(created['id'])
        self.assertTrue(self.store.complete(job, lease, 'READ', {}))
        reopened = EngineeringStore(self.runtime, lambda: self.time + 10)
        page = reopened.ownership_history(job['id'], 'owner')
        self.assertEqual(['ADMITTED', 'CLAIMED', 'RELEASED'], [row['kind'] for row in page['transitions']])
        self.assertEqual('ADMISSION', page['history_origin'])
        self.assertTrue(page['earlier_history_retained'])
        self.assertFalse(page['grants_execution_authority'])
        first, claimed, released = page['transitions']
        self.assertEqual(first['sha256'], claimed['previous_hash'])
        self.assertEqual(claimed['sha256'], released['previous_hash'])
        self.assertEqual((0, 1), (claimed['observation']['revision'], released['observation']['revision']))
        self.assertEqual(1, released['observation']['owner_epoch'])
        self.assertEqual(hashlib.sha256(lease.encode()).hexdigest(), claimed['observation']['to_lease_sha256'])
        self.assertEqual(claimed['observation']['to_lease_sha256'], released['observation']['from_lease_sha256'])
        self.assertIsNone(released['observation']['to_lease_sha256'])
        self.assertNotIn(lease, json.dumps(page))
        self.assertNotIn('observed-process', json.dumps(page))
        raw = self.store.read(lambda db: db.execute('SELECT payload FROM engineering_ownership_history WHERE job_id=?', (job['id'],)).fetchone()[0])
        self.assertIn('ciphertext', raw)
        self.assertNotIn('principal_sha256', raw)
        self.assertIsNone(reopened.ownership_history(job['id'], 'other-owner'))

    def test_cancellation_records_revocation_then_observed_stop_without_stale_release(self):
        created = self.created()
        job, lease, _ = self.store.claim(created['id'])
        cancelled = self.store.control(job['id'], 'owner', 'cancel', job['revision'])
        self.assertEqual('CANCELLING', cancelled['state'])
        self.assertEqual(['ADMITTED', 'CLAIMED', 'REVOKED'], [row['kind'] for row in self.transitions(job)])
        with self.assertRaises(ExecutionBindingError):
            self.store.assert_claim(job)
        self.store.confirm_cancellation(job['id'], job['_owner_epoch'] + 1)
        self.assertEqual('CANCELLING', self.store.get(job['id'])['state'])
        self.assertEqual(3, len(self.transitions(job)))
        self.assertFalse(self.store.complete(job, lease, 'COMPLETED', {'untrusted': 'late completion'}))
        self.assertEqual('CANCELLED', self.store.get(job['id'])['state'])
        rows = self.transitions(job)
        self.assertEqual(['ADMITTED', 'CLAIMED', 'REVOKED', 'STOP_CONFIRMED'], [row['kind'] for row in rows])
        self.assertEqual('CANCELLING', rows[2]['observation']['state'])
        self.assertEqual('CANCELLED', rows[3]['observation']['state'])
        self.assertEqual([0, 1, 1, 1], [row['observation']['owner_epoch'] for row in rows])
        self.store.confirm_cancellation(job['id'], job['_owner_epoch'])
        self.assertEqual(rows, self.transitions(job))

    def test_incremental_backup_restores_observed_history_and_original_owner_identity(self):
        from v14.engineering_backup import backup, restore, verify
        root = Path(self.temp.name)
        created = self.created()
        full = root / 'ownership-full.enc'
        backup(root / 'jobs.db', full, 'private owner history password')
        job, lease, _ = self.store.claim(created['id'])
        self.store.complete(job, lease, 'READ', {})
        expected = self.store.ownership_history(job['id'], 'owner')
        incremental = root / 'ownership-changes.enc'
        backup(root / 'jobs.db', incremental, 'private owner history password', parents=[full])
        receipt = verify(incremental, 'private owner history password', parents=[full])
        self.assertEqual(3, receipt['record_counts']['engineering_ownership_history'])
        self.assertFalse(receipt['remote_outcomes_verified'])
        restored = restore(incremental, root / 'restored', 'private owner history password', parents=[full])
        self.runtime._durable_connect = lambda: sqlite3.connect(restored)
        reopened = EngineeringStore(self.runtime, lambda: self.time + 1)
        self.assertEqual(expected, reopened.ownership_history(job['id'], 'owner'))
        self.assertIsNone(reopened.ownership_history(job['id'], 'foreign-owner'))
        self.assertEqual([], self.backend.calls)

    def test_restart_retires_original_lease_without_clearing_uncertain_operation_or_dispatching(self):
        created = self.created()
        job, lease, _ = self.store.claim(created['id'])
        job['data']['latest_operation'] = {'state': 'UNKNOWN_OUTCOME', 'operation_id': 'operation-original'}
        self.store.complete(job, lease, 'COMMIT', {})
        old, old_lease, _ = self.store.claim(created['id'])
        previous = self.store.get(created['id'])
        fresh = EngineeringStore(self.runtime, lambda: self.time + 1)
        fresh.recover()
        self.assertEqual(previous, fresh.get(created['id']))
        self.assertEqual([], self.backend.calls)
        with self.assertRaises(ExecutionBindingError):
            fresh.assert_claim(old)
        fresh.recover()
        rows = fresh.ownership_history(created['id'], 'owner')['transitions']
        self.assertEqual(1, sum(row['kind'] == 'RECOVERED' for row in rows))
        current, _, recovering = fresh.claim(created['id'])
        self.assertTrue(recovering)
        self.assertEqual(old['_owner_epoch'] + 1, current['_owner_epoch'])
        self.assertEqual(previous['data']['latest_operation'], current['data']['latest_operation'])
        self.assertFalse(fresh.complete(old, old_lease, 'COMPLETED', {}))
        self.assertEqual(current['_owner_epoch'], self.owner(created)[3])
        fresh.assert_claim(current)

    def test_history_write_failure_rolls_back_claim_epoch_and_later_checkpoint(self):
        job = self.created()
        def reject(kind):
            self.store.tx(lambda db: db.execute("CREATE TRIGGER reject_owner BEFORE INSERT ON engineering_ownership_history "
                "WHEN NEW.kind='" + kind + "' BEGIN SELECT RAISE(ABORT,'injected owner history failure'); END"))
        reject('CLAIMED')
        with self.assertRaises(sqlite3.IntegrityError):
            self.store.claim(job['id'])
        self.assertEqual(('PLAN', 0, None, None), self.owner(job))
        self.assertEqual(['ADMITTED'], [row['kind'] for row in self.transitions(job)])
        self.store.tx(lambda db: db.execute('DROP TRIGGER reject_owner'))
        claimed, lease, _ = self.store.claim(job['id'])
        reject('RELEASED')
        with self.assertRaises(sqlite3.IntegrityError):
            self.store.complete(claimed, lease, 'READ', {})
        self.assertEqual(('PLAN', 0, lease, 1), self.owner(job))
        self.store.assert_claim(claimed)
        self.assertEqual(['ADMITTED', 'CLAIMED'], [row['kind'] for row in self.transitions(job)])

    def test_admission_and_conversation_roll_back_when_history_cannot_commit(self):
        def reject(db):
            history.schema(db)
            db.execute("CREATE TRIGGER reject_admission_history BEFORE INSERT ON engineering_ownership_history "
                       "WHEN NEW.kind='ADMITTED' BEGIN SELECT RAISE(ABORT,'injected owner history failure'); END")
        self.store.tx(reject)
        with self.assertRaises(sqlite3.IntegrityError):
            self.created()
        self.assertEqual(0, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))
        self.assertEqual(0, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM gateway_conversations').fetchone()[0]))
        self.assertEqual(0, self.store.read(lambda db: db.execute('SELECT COUNT(*) FROM engineering_ownership_history').fetchone()[0]))

    def test_row_capacity_reserves_revocation_and_confirmation_before_claim(self):
        with patch.object(history, 'MAX_ROWS', 4):
            created = self.created()
            job, lease, _ = self.store.claim(created['id'])
            self.store.control(job['id'], 'owner', 'cancel', 0)
            self.store.confirm_cancellation(job['id'], job['_owner_epoch'])
            self.assertEqual(4, len(self.transitions(job)))
            self.assertEqual('CANCELLED', self.owner(job)[0])
            second = self.created('second')
            claimed, lease, _ = self.store.claim(second['id'])
            self.store.complete(claimed, lease, 'READ', {})
            before = self.owner(second)
            with self.assertRaises(ExecutionBindingError) as error:
                self.store.claim(second['id'])
            self.assertEqual('EXECUTION_OWNERSHIP_HISTORY_CAPACITY', error.exception.code)
            self.assertEqual(before, self.owner(second))
            self.assertEqual(3, len(self.transitions(second)))

    def test_byte_capacity_does_not_take_ownership_or_discard_existing_history(self):
        job = self.created()
        used = self.store.read(lambda db: db.execute('SELECT cumulative_bytes FROM engineering_ownership_history WHERE job_id=?', (job['id'],)).fetchone()[0])
        with patch.object(history, 'MAX_BYTES', used + 2 * history.MAX_RECORD_BYTES):
            with self.assertRaises(ExecutionBindingError):
                self.store.claim(job['id'])
        self.assertEqual(('PLAN', 0, None, None), self.owner(job))
        self.assertEqual(['ADMITTED'], [row['kind'] for row in self.transitions(job)])

    def test_lost_key_blocks_reads_and_claims_without_replacing_it(self):
        job = self.created()
        key = Path(self.temp.name) / 'jobs.engineering.key'
        key.unlink()
        for action in (lambda: self.transitions(job), lambda: self.store.claim(job['id'])):
            with self.assertRaisesRegex(ValueError, 'key is missing'):
                action()
            self.assertFalse(key.exists())
        self.assertEqual(('PLAN', 0, None, None), self.owner(job))

    def test_append_only_and_integrity_checks_reject_modified_history(self):
        job = self.created()
        for statement in ('DELETE FROM engineering_ownership_history',
                          "UPDATE engineering_ownership_history SET payload='{}'"):
            with self.assertRaises(sqlite3.IntegrityError):
                self.store.tx(lambda db: db.execute(statement))
        def damage(db):
            db.execute('DROP TRIGGER engineering_ownership_no_update')
            db.execute("UPDATE engineering_ownership_history SET payload='{}'")
        self.store.tx(damage)
        with self.assertRaisesRegex(ValueError, 'integrity mismatch'):
            self.transitions(job)
        with self.assertRaisesRegex(ValueError, 'integrity mismatch'):
            self.store.claim(job['id'])
        self.assertEqual(('PLAN', 0, None, None), self.owner(job))

    def test_missing_transition_is_reported_instead_of_skipped_during_paging(self):
        for sequence in (0, 1):
            with self.subTest(sequence=sequence):
                created = self.created('missing-' + str(sequence))
                job, lease, _ = self.store.claim(created['id'])
                self.store.complete(job, lease, 'READ', {})
                def damage(db):
                    db.execute('DROP TRIGGER IF EXISTS engineering_ownership_no_delete')
                    db.execute('DELETE FROM engineering_ownership_history WHERE job_id=? AND sequence=?', (job['id'], sequence))
                self.store.tx(damage)
                with self.assertRaisesRegex(ValueError, 'incomplete'):
                    self.transitions(job)
                with self.assertRaisesRegex(ValueError, 'incomplete'):
                    self.store.claim(job['id'])

    def test_history_pages_are_bounded_and_preserve_chain_identity(self):
        created = self.created()
        leases = []
        for _ in range(12):
            job, lease, _ = self.store.claim(created['id'])
            leases.append(lease)
            self.store.complete(job, lease, 'READ', {})
        first = self.store.ownership_history(created['id'], 'owner')
        second = self.store.ownership_history(created['id'], 'owner', first['next_cursor'])
        self.assertEqual((20, 5), (len(first['transitions']), len(second['transitions'])))
        self.assertTrue(first['has_more'])
        self.assertFalse(second['has_more'])
        self.assertEqual(list(range(25)), [row['sequence'] for row in first['transitions'] + second['transitions']])
        self.assertEqual(first['transitions'][-1]['sha256'], second['transitions'][0]['previous_hash'])
        self.assertTrue(all(lease not in json.dumps(first) + json.dumps(second) for lease in leases))
        self.assertNotIn(self.request['objective'], json.dumps(first))
        for cursor in (-2, True, 1000000):
            with self.assertRaises(ValueError):
                self.store.ownership_history(created['id'], 'owner', cursor)

    def test_legacy_job_records_only_observed_transitions_and_future_schema_is_preserved(self):
        created = self.created()
        def legacy(db):
            db.execute('DROP TABLE engineering_ownership_history')
            db.execute("DELETE FROM gateway_installation WHERE key='engineering_ownership_schema'")
            db.execute('INSERT INTO engineering_owner_epochs VALUES(?,5)', (created['id'],))
        self.store.tx(legacy)
        self.assertEqual('NOT_RETAINED', self.store.ownership_history(created['id'], 'owner')['history_origin'])
        self.store.claim(created['id'])
        page = self.store.ownership_history(created['id'], 'owner')
        self.assertEqual('FIRST_RETAINED_OBSERVATION', page['history_origin'])
        self.assertFalse(page['earlier_history_retained'])
        self.assertEqual(['CLAIMED'], [row['kind'] for row in page['transitions']])
        self.assertEqual(6, page['transitions'][0]['observation']['owner_epoch'])
        self.store.tx(lambda db: db.execute("UPDATE gateway_installation SET value='999' WHERE key='engineering_ownership_schema'"))
        before = self.owner(created)
        with self.assertRaisesRegex(ValueError, 'Unsupported engineering ownership'):
            self.store.recover()
        self.assertEqual(before, self.owner(created))
        with self.assertRaisesRegex(ValueError, 'Unsupported engineering ownership'):
            self.transitions(created)

    def test_http_history_uses_current_authenticated_job_owner_and_validated_cursor(self):
        created = self.created()
        app = FastAPI()
        selected = {'id': 'owner', 'engineering_allowed': True}
        @app.middleware('http')
        async def identity(request, call_next):
            request.state.principal = SimpleNamespace(**selected)
            return await call_next(request)
        install_engineering_routes(app, self.service)
        with TestClient(app) as client:
            for prefix in ('/gateway', '/v1/gateway'):
                response = client.get(prefix + '/engineering/jobs/' + created['id'] + '/ownership')
                self.assertEqual(200, response.status_code, response.text)
                self.assertEqual('ADMITTED', response.json()['transitions'][0]['kind'])
            selected['id'] = 'someone-else'
            self.assertEqual(404, client.get('/gateway/engineering/jobs/' + created['id'] + '/ownership').status_code)
            selected['id'] = 'owner'
            selected['engineering_allowed'] = False
            self.assertEqual(403, client.get('/gateway/engineering/jobs/' + created['id'] + '/ownership').status_code)
            selected['engineering_allowed'] = True
            self.assertEqual(409, client.get('/gateway/engineering/jobs/' + created['id'] + '/ownership?after=-2').status_code)


if __name__ == '__main__':
    unittest.main()
