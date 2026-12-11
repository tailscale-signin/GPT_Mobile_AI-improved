"""Behavior tests for D01-D04. No model, repository write or physical device is simulated as verified."""
import asyncio
import hashlib
import io
import json
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fastapi import FastAPI, Request
from fastapi.testclient import TestClient
from v14.config import Config
from v14.debug import (DebugLogStore, DebugMiddleware, DiagnosticDownload, install_routes, diagnostic_trace_headers,
                       capture_context_snapshot, execution_diagnostic_context, diagnostic_execution_event,
                       current_diagnostic_capture, current_diagnostic_trace)
from v14.diagnostic_events import (DiagnosticSessionJournal, DiagnosticProtocolError, event_identity,
                                  MAX_EVENTS, MAX_EVENT_BYTES, MAX_CAPTURE_SECONDS, sanitize_event, trace_context)
from v14.identity import Admission

NOW = 1800000000
SESSION, ORIGIN, BOOT = 'a' * 32, 'b' * 32, 'c' * 32


def event(sequence, origin=ORIGIN, boot=BOOT, **fields):
    return dict(schema_version=2, event_id=event_identity(origin, boot, sequence), origin_device_pseudonym=origin,
                origin_boot_id=boot, origin_sequence=sequence, occurred_at_utc=NOW * 1000 + sequence,
                stage='transport', severity='info', **fields)


def batch(events=(), gaps=(), session=SESSION):
    return {'schema_version': 2, 'session_id': session, 'capture_started_at_utc': NOW * 1000, 'events': list(events), 'gaps': list(gaps)}


def unpack(data):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        raw = archive.read('events.jsonl')
        manifest = json.loads(archive.read('manifest.json'))
        rows = [json.loads(line) for line in raw.splitlines()]
    assert manifest['files'][0]['sha256'] == hashlib.sha256(raw).hexdigest()
    assert manifest['files'][0]['bytes'] == len(raw)
    assert manifest['files'][0]['records'] == len(rows)
    assert len(rows) <= MAX_EVENTS
    assert all(len(line) + 1 <= MAX_EVENT_BYTES for line in raw.splitlines())
    return manifest, rows, raw


class DiagnosticJournalTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = tempfile.TemporaryDirectory()
        cls.addClassCleanup(directory.cleanup)
        cls.full_capture = Path(directory.name) / 'full.sqlite3'

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name) / 'events.sqlite3'
        self.store = DiagnosticSessionJournal(self.path, now=lambda: NOW)
        self.addCleanup(lambda: self.store.close())

    def append(self, first, last):
        for start in range(first, last + 1, 64):
            self.store.ingest('paired-owner', batch(event(n) for n in range(start, min(last + 1, start + 64))))

    def restore_full_capture(self):
        # Create the retention boundary through real durable batch receipts once.
        # Closing the last connection checkpoints its WAL before copying it.
        if self.full_capture.exists():
            shutil.copyfile(self.full_capture, self.path)
        else:
            self.append(1, MAX_EVENTS)
            self.store.close()
            shutil.copyfile(self.path, self.full_capture)

    def test_metadata_acknowledgment_states_survive_durable_export_without_boolean_coercion(self):
        states = ('ACCEPTED', 'NOT_REQUESTED', 'REJECTED_BEFORE_PROCESSING', 'NOT_CONFIRMED')
        values = [event(index, bounded_attributes={'client_metadata_acknowledgment': state,
                                                  'gateway_admission_code': 'remote_surface_not_admitted'})
                  for index, state in enumerate(states, 1)]
        self.store.ingest('paired-owner', batch(values))
        self.store.close()
        self.store = DiagnosticSessionJournal(self.path, now=lambda: NOW)
        _, rows, raw = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(list(states), [row['bounded_attributes']['client_metadata_acknowledgment'] for row in rows])
        self.assertTrue(all(row['bounded_attributes']['gateway_admission_code'] == 'remote_surface_not_admitted' for row in rows))
        self.assertNotIn(b'client_metadata_accepted', raw)

    def test_unknown_android_errors_keep_only_closed_source_hints_in_the_export(self):
        allowed = {'source_event_type': 'unclassified_error', 'source_recorder_family': 'research',
                   'source_error_class': 'research_schema'}
        private = {key: 'private-recorder-detail' for key in allowed}
        rows = [{**event(i), 'owner': 'android', 'category': 'unknown', 'stage': 'unknown', 'severity': 'error',
                 'error_code': 'UNKNOWN_CAUSE', 'bounded_attributes': attributes}
                for i, attributes in enumerate((allowed, private), 1)]
        self.store.ingest('paired-owner', batch(rows))
        _, exported, raw = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(allowed, exported[0]['bounded_attributes'])
        self.assertEqual({}, exported[1].get('bounded_attributes', {}))
        self.assertTrue(all(row['error_code'] == 'UNKNOWN_CAUSE' for row in exported))
        self.assertNotIn(b'private-recorder-detail', raw)

    def test_metadata_projection_discards_unknown_acknowledgment_and_admission_text(self):
        result = sanitize_event(event(1, bounded_attributes={'client_metadata_acknowledgment': 'private credential',
                                                           'gateway_admission_code': 'https://private.example/token'}))
        self.assertEqual({}, result.get('bounded_attributes', {}))
        self.assertNotIn('private', json.dumps(result))

    def test_5001_unique_combined_events_evict_exactly_one_with_truthful_integrity(self):
        self.restore_full_capture()
        self.store.ingest('paired-owner', batch([event(1, origin='d' * 32, boot='e' * 32)]), local=True)
        manifest, rows, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(5000, len(rows))
        self.assertEqual(2, rows[0]['gateway_ingest_sequence'])
        self.assertEqual(5001, rows[-1]['gateway_ingest_sequence'])
        self.assertEqual(1, manifest['evicted_count'])
        self.assertEqual({'android', 'gateway'}, {row['owner'] for row in rows})
        self.assertFalse(manifest['complete'])
        self.assertFalse(manifest['vendor_log_available'])

    def test_acknowledged_wal_commit_survives_process_exit_and_uncommitted_watermark_does_not(self):
        script = (
            'import json,os,sys\n'
            f'sys.path.insert(0,{str(Path(__file__).resolve().parents[1])!r})\n'
            'from v14.diagnostic_events import DiagnosticSessionJournal\n'
            f'journal=DiagnosticSessionJournal(sys.argv[1],now=lambda:{NOW})\n'
            f'receipt=journal.ingest("paired-owner",json.loads({json.dumps(batch([event(1)]))!r}))\n'
            f'assert receipt["committed_event_ids"]==[{event(1)["event_id"]!r}]\n'
            'assert journal.db.execute("PRAGMA journal_mode").fetchone()[0]=="wal"\n'
            'assert journal.db.execute("PRAGMA synchronous").fetchone()[0]==2\n'
            'journal.db.execute("BEGIN IMMEDIATE")\n'
            'journal.db.execute("UPDATE captures SET last_ingest=999")\n'
            # No connection close/checkpoint or transaction rollback can run.
            'os._exit(0)\n'
        )
        result = subprocess.run([sys.executable, '-c', script, str(self.path)],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue(Path(str(self.path) + '-wal').is_file())
        receipt = self.store.ingest('paired-owner', batch([event(1)]))
        self.assertEqual([{'event_id': event(1)['event_id'], 'content_verified': True}], receipt['duplicates'])
        self.assertEqual(1, receipt['last_ingest_sequence'])
        manifest, rows, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual([1], [row['origin_sequence'] for row in rows])
        self.assertEqual(1, manifest['sources'][0]['accounted_through'])

    def test_second_journal_owner_cannot_overlap_and_recovers_after_the_first_closes(self):
        self.store.ingest('paired-owner', batch([event(1)]))
        replacement = DiagnosticSessionJournal(self.path, now=lambda: NOW)
        self.addCleanup(replacement.close)
        with self.assertRaises(DiagnosticProtocolError) as blocked:
            replacement.ingest('paired-owner', batch([event(2)]))
        self.assertEqual('DEBUG_STORAGE_UNAVAILABLE', blocked.exception.code)
        self.assertIsNone(replacement.db)
        self.store.close()
        receipt = replacement.ingest('paired-owner', batch([event(2)]))
        self.assertEqual(2, receipt['last_ingest_sequence'])
        self.assertEqual(2, receipt['watermarks'][0]['accounted_through'])
        self.assertIsNone(replacement.storage_error)

    def test_out_of_order_lost_range_and_duplicate_receipts_have_separate_received_and_accounted_counts(self):
        first = self.store.ingest('paired-owner', batch([event(2), event(4)]))
        self.assertEqual(0, first['watermarks'][0]['accounted_through'])
        gap = {'origin_device_pseudonym': ORIGIN, 'origin_boot_id': BOOT, 'first': 1, 'last': 1, 'reason': 'OFFLINE_EVICTED'}
        receipt = self.store.ingest('paired-owner', batch([event(3), event(2)], [gap]))
        source = receipt['watermarks'][0]
        self.assertEqual(4, source['accounted_through'])
        self.assertEqual(4, source['highest_committed_received'])
        self.assertEqual(3, source['received_count'])
        self.assertEqual(1, source['lost_count'])
        self.assertEqual(1, len(receipt['duplicates']))
        self.assertEqual(3, receipt['retained_count'])
        duplicate_gap = self.store.ingest('paired-owner', batch(gaps=[gap]))
        self.assertEqual(1, duplicate_gap['watermarks'][0]['lost_count'])

    def test_protected_watermark_reads_reject_corrupt_persisted_metadata(self):
        self.store.ingest('paired-owner', batch([event(2), event(4)], [
            {'origin_device_pseudonym': ORIGIN, 'origin_boot_id': BOOT,
             'first': 1, 'last': 1, 'reason': 'OFFLINE_EVICTED'}]))
        db = self.store.db
        original = dict(db.execute('SELECT * FROM origins').fetchone())
        valid = self.store.read('paired-owner', SESSION)['watermarks'][0]
        self.assertEqual([[4, 4]], valid['pending_accounted_ranges'])
        self.assertEqual('OFFLINE_EVICTED', valid['gaps'][0]['reason'])
        for column, value in (
            ('ranges', '[["private-range",2]]'),
            ('ranges', ' ' * 65537 + '[]'),
            ('ranges', '[' * 2000 + ']' * 2000),
            ('gaps', '[{"first":1,"last":1,"reason":"private-gap"}]'),
            ('gaps', '[{"first":1,"last":1,"reason":"OFFLINE_EVICTED","private":"secret"}]'),
            ('updated', 'private-timestamp'),
        ):
            with self.subTest(column=column, size=len(value)):
                db.execute(f'UPDATE origins SET {column}=?', (value,))
                db.commit()
                try:
                    for operation in (self.store.read, self.store.export):
                        with self.assertRaises(DiagnosticProtocolError) as caught:
                            operation('paired-owner', SESSION)
                        self.assertEqual(('DEBUG_STORAGE_UNAVAILABLE', 503),
                                         (caught.exception.code, caught.exception.status))
                finally:
                    db.execute(f'UPDATE origins SET {column}=?', (original[column],))
                    db.commit()
        self.assertEqual(valid, self.store.read('paired-owner', SESSION)['watermarks'][0])
        manifest, _, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(valid['gaps'], manifest['sources'][0]['gaps'])

    def test_batched_insert_preserves_in_batch_duplicate_conflict_and_restart(self):
        identical = event(1)
        changed = event(1, bounded_attributes={'status': 503})
        following = event(2)
        receipt = self.store.ingest('paired-owner', batch([identical, identical, changed, following]))
        self.assertEqual([identical['event_id'], following['event_id']], receipt['committed_event_ids'])
        self.assertEqual([{'event_id': identical['event_id'], 'content_verified': True}], receipt['duplicates'])
        self.assertEqual([{'event_id': changed['event_id'], 'code': 'EVENT_ID_CONFLICT'}], receipt['rejected'])
        self.assertEqual(2, receipt['last_ingest_sequence'])
        self.assertEqual(2, receipt['watermarks'][0]['accounted_through'])
        self.store.close()
        replay = self.store.ingest('paired-owner', batch([identical]))
        self.assertEqual([{'event_id': identical['event_id'], 'content_verified': True}], replay['duplicates'])
        self.assertEqual(2, replay['last_ingest_sequence'])

    def test_batched_insert_rolls_back_events_digests_and_watermark_on_invalid_gap(self):
        invalid = {'origin_device_pseudonym': ORIGIN, 'origin_boot_id': BOOT,
                   'first': 2, 'last': 2, 'reason': 'INVALID'}
        with self.assertRaises(DiagnosticProtocolError) as rejected:
            self.store.ingest('paired-owner', batch([event(1)], [invalid]))
        self.assertEqual('INVALID_GAP', rejected.exception.code)
        receipt = self.store.ingest('paired-owner', batch([event(1)]))
        self.assertEqual([event(1)['event_id']], receipt['committed_event_ids'])
        self.assertEqual([], receipt['duplicates'])
        self.assertEqual(1, receipt['last_ingest_sequence'])

    def test_conflicting_identity_is_rejected_while_verification_digest_survives_row_eviction(self):
        self.restore_full_capture()
        self.append(5001, 5001)
        changed = event(1, bounded_attributes={'status': 500})
        receipt = self.store.ingest('paired-owner', batch([changed]))
        self.assertEqual('EVENT_ID_CONFLICT', receipt['rejected'][0]['code'])
        self.assertEqual(5001, receipt['last_ingest_sequence'])
        self.assertEqual(5000, receipt['retained_count'])

    def test_rejected_oversized_event_is_a_durable_tombstone_and_cannot_stall_ack_forever(self):
        oversized = event(1, exception='Bearer private-secret\r\nforged=' + 'x' * 3000)
        receipt = self.store.ingest('paired-owner', batch([oversized, event(2)]))
        self.assertEqual('EVENT_TOO_LARGE', receipt['rejected'][0]['code'])
        self.assertEqual(2, receipt['watermarks'][0]['accounted_through'])
        self.assertEqual(1, receipt['watermarks'][0]['lost_count'])
        replay = self.store.ingest('paired-owner', batch([event(1)]))
        self.assertEqual(False, replay['already_accounted'][0]['content_verified'])
        manifest, rows, raw = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(1, manifest['dropped_count'])
        self.assertEqual(1, len(rows))
        self.assertNotIn(b'private-secret', raw)

    def test_secret_fields_and_crlf_are_discarded_before_storage_and_export(self):
        malicious = event(1, exception='Bearer secret-token\r\nforged event', url='https://private/path?token=secret',
                          bounded_attributes={'status': 502, 'password': 'private', 'nested': {'token': 'private'}, 'vendor_log_available': True},
                          owner='gateway', error_code='UNKNOWN_CAUSE', operation_id='op_' + 'f' * 32)
        self.store.ingest('paired-owner', batch([malicious]))
        self.store.close()
        self.assertNotIn(b'secret-token', self.path.read_bytes())
        manifest, rows, raw = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(1, len(raw.splitlines()))
        self.assertNotIn(b'private', raw)
        self.assertEqual('android', rows[0]['owner'])
        self.assertFalse(rows[0]['bounded_attributes']['vendor_log_available'])
        self.assertIsNone(manifest['confirmed_defect_count'])

    def test_owner_scoping_missing_sources_and_offline_export_are_explicit(self):
        self.store.ingest('paired-owner', batch([event(1)]))
        with self.assertRaises(DiagnosticProtocolError) as failed:
            self.store.read('other-owner', SESSION)
        self.assertEqual('CAPTURE_NOT_FOUND', failed.exception.code)
        self.store.now = lambda: NOW + 60
        manifest, _, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(['gateway'], manifest['missing_sources'])
        self.assertEqual('disconnected_or_idle', manifest['sources'][0]['state'])
        self.assertFalse(manifest['complete'])
        self.assertIsNone(manifest['clock_uncertainty_ms'])

    def test_export_rejected_retained_event_prevents_complete_manifest(self):
        self.store.ingest('paired-owner', batch([event(1), event(2)]))
        self.store.ingest('paired-owner', batch([event(1, origin='d' * 32, boot='e' * 32)]), local=True)
        before, rows, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertTrue(before['complete'])
        self.assertEqual(3, len(rows))

        # Simulate a retained row that no longer passes export-time projection.
        with self.store.lock:
            connection = self.store._connection()
            with connection:
                connection.execute('UPDATE events SET payload=? WHERE cursor=2',
                                   (json.dumps(dict(rows[1], event_id='invalid')),))

        after, rows, raw = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual([], after['missing_sources'])
        self.assertEqual(0, after['rejected_count'])
        self.assertEqual(1, after['export_rejected_count'])
        self.assertEqual(2, len(rows))
        self.assertNotIn(b'invalid', raw)
        self.assertFalse(after['complete'])

    def test_export_rejects_malformed_rows_and_unchecked_observation_metadata(self):
        self.store.ingest('paired-owner', batch([event(n) for n in range(1, 8)]))
        self.store.ingest('paired-owner', batch([event(1, origin='d' * 32, boot='e' * 32)]), local=True)
        before, rows, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertTrue(before['complete'])
        with self.store.lock:
            connection = self.store._connection()
            with connection:
                damaged = [
                    ('{', 2),
                    ('[]', 3),
                    (json.dumps(dict(rows[3], observed_at_utc='PRIVATE_MARKER')), 4),
                    (json.dumps(dict(rows[4], gateway_ingest_sequence=1)), 5),
                    (json.dumps(dict(rows[5], owner='gateway')), 6),
                    (json.dumps(rows[6]) + ' ' * MAX_EVENT_BYTES, 7),
                ]
                connection.executemany('UPDATE events SET payload=? WHERE cursor=?', damaged)
                connection.execute('UPDATE events SET payload=? WHERE cursor=1',
                                   (json.dumps(dict(rows[0], untrusted_extra='PRIVATE_MARKER')),))

        # Paired read delivery returns a verified prefix, never a forged
        # observation or an acknowledgement across an unreadable cursor.
        page = self.store.read('paired-owner', SESSION)
        self.assertEqual([1], [item['gateway_ingest_sequence'] for item in page['events']])
        self.assertEqual(1, page['next_cursor'])
        self.assertTrue(page['has_more'])
        self.assertNotIn('PRIVATE_MARKER', json.dumps(page))
        for cursor in range(1, 7):
            with self.subTest(cursor=cursor), self.assertRaises(DiagnosticProtocolError) as failure:
                self.store.read('paired-owner', SESSION, after=cursor)
            self.assertEqual('DEBUG_STORAGE_UNAVAILABLE', failure.exception.code)
        tail = self.store.read('paired-owner', SESSION, after=7)
        self.assertEqual([8], [item['gateway_ingest_sequence'] for item in tail['events']])
        self.assertEqual(8, tail['next_cursor'])
        self.assertFalse(tail['has_more'])

        after, clean, raw = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual([1, 8], [item['gateway_ingest_sequence'] for item in clean])
        self.assertEqual(6, after['export_rejected_count'])
        self.assertEqual([], after['missing_sources'])
        self.assertFalse(after['complete'])
        self.assertNotIn(b'PRIVATE_MARKER', raw)

        # The full local support bundle must not trust a different copy of
        # the stored payload or falsely certify forged Gateway observations.
        streamed = []
        buffered, metadata = self.store.local_snapshot(emit_event=streamed.append)
        self.assertEqual([], buffered)
        self.assertEqual([1, 8], [item['gateway_ingest_sequence'] for item in streamed])
        self.assertEqual(6, metadata['exportRejectedCount'])
        self.assertEqual(2, metadata['exportedCount'])
        self.assertEqual(0, metadata['omittedRetainedCount'])
        self.assertFalse(metadata['retainedExportComplete'])
        self.assertEqual({'android', 'gateway'}, {item['owner'] for item in streamed})
        self.assertNotIn('PRIVATE_MARKER', json.dumps(streamed))
        # The stopped-journal read-only path uses the same projection.
        self.store.close()
        retained, stopped = self.store.local_snapshot()
        self.assertEqual(streamed, retained)
        self.assertEqual(6, stopped['exportRejectedCount'])
        self.assertFalse(stopped['retainedExportComplete'])

    def test_read_pages_never_echo_origin_and_return_eviction_gaps(self):
        self.restore_full_capture()
        self.append(5001, 5001)
        page = self.store.read('paired-owner', SESSION, exclude_origin=ORIGIN)
        self.assertEqual([], page['events'])
        self.assertEqual(5001, page['next_cursor'])
        self.assertFalse(page['has_more'])
        self.assertEqual({'first': 1, 'last': 1, 'reason': 'EVICTED'}, page['cursor_gap'])
        self.store.ingest('paired-owner', batch([event(1, origin='d' * 32, boot='e' * 32)]), local=True)
        page = self.store.read('paired-owner', SESSION, after=5001, exclude_origin=ORIGIN)
        self.assertEqual('gateway', page['events'][0]['owner'])
        self.assertEqual(5002, page['next_cursor'])

    def test_storage_error_returns_no_committed_receipt_and_transaction_rolls_back(self):
        self.store.ingest('paired-owner', batch([event(1)]))
        connection = self.store.db
        connection.set_authorizer(lambda action, table, *_: sqlite3.SQLITE_DENY if action == sqlite3.SQLITE_INSERT and table == 'events' else sqlite3.SQLITE_OK)
        with self.assertRaises(DiagnosticProtocolError) as failed:
            self.store.ingest('paired-owner', batch([event(2)]))
        self.assertEqual('DEBUG_STORAGE_UNAVAILABLE', failed.exception.code)
        connection.set_authorizer(None)
        self.assertEqual(1, self.store.read('paired-owner', SESSION)['last_ingest_sequence'])
        receipt = self.store.ingest('paired-owner', batch([event(2)]))
        self.assertEqual([event(2)['event_id']], receipt['committed_event_ids'])
        with patch.object(self.store, '_connection', side_effect=OSError('disk full: /private/path Bearer secret')):
            with self.assertRaises(DiagnosticProtocolError) as failure:
                self.store.ingest('paired-owner', batch([event(3)]))
            self.assertEqual('DEBUG_STORAGE_UNAVAILABLE', str(failure.exception))

    def test_concurrent_export_has_one_commit_consistent_counts_hashes_and_no_duplicate_rows(self):
        self.append(1, 64)
        start = threading.Event()
        def produce():
            start.wait()
            self.append(65, 512)
        with ThreadPoolExecutor(max_workers=2) as pool:
            writer = pool.submit(produce)
            start.set()
            for _ in range(8):
                manifest, rows, _ = unpack(self.store.export('paired-owner', SESSION))
                self.assertEqual(len(rows), len({row['event_id'] for row in rows}))
                self.assertEqual(manifest['last_ingest_sequence'], rows[-1]['gateway_ingest_sequence'])
            writer.result(timeout=20)

    def test_session_export_spools_records_before_compression_and_caps_retention(self):
        self.append(1, 3)
        entered, release = threading.Event(), threading.Event()
        original_open = zipfile.ZipFile.open

        def blocked_open(archive, name, mode='r', *args, **kwargs):
            if name == 'events.jsonl' and mode == 'w':
                entered.set()
                self.assertTrue(release.wait(5))
            return original_open(archive, name, mode, *args, **kwargs)

        with patch.object(zipfile.ZipFile, 'open', blocked_open), ThreadPoolExecutor(max_workers=2) as pool:
            export = pool.submit(self.store.export, 'paired-owner', SESSION)
            try:
                self.assertTrue(entered.wait(5))
                writer = pool.submit(self.append, 4, 4)
                writer.result(timeout=3)
            finally:
                release.set()
            manifest, rows, _ = unpack(export.result(timeout=5))
        self.assertEqual(3, manifest['last_ingest_sequence'])
        self.assertEqual([1, 2, 3], [row['origin_sequence'] for row in rows])
        self.assertEqual(3, manifest['sources'][0]['retained_count'])
        self.assertEqual(4, self.store.read('paired-owner', SESSION)['last_ingest_sequence'])

        # Lower the limit only after real committed ingestion to model a damaged
        # retention invariant without creating thousands of corrupt database rows.
        with patch('v14.diagnostic_events.MAX_EVENTS', 2):
            with self.assertRaises(DiagnosticProtocolError) as failure:
                self.store.export('paired-owner', SESSION)
            self.assertEqual('DEBUG_STORAGE_UNAVAILABLE', failure.exception.code)
            self.assertEqual(503, failure.exception.status)

    def test_full_bundle_streams_every_retained_capture_and_reports_clock_domains(self):
        sessions = [SESSION, 'd' * 32]
        for session in sessions:
            for first in range(1, 2601, 64):
                self.store.ingest('paired-owner', batch((event(n) for n in range(first, min(first + 64, 2601))), session=session))
        debug = DebugLogStore(Path(self.directory.name) / 'debug.jsonl', enabled=True, now=lambda: NOW)
        debug.journal = self.store
        with zipfile.ZipFile(io.BytesIO(debug.export_bundle())) as archive:
            raw = archive.read('diagnostic-events.jsonl')
            rows = [json.loads(line) for line in raw.splitlines()]
            manifest = json.loads(archive.read('manifest.json'))
        self.assertEqual(5200, len(rows))
        self.assertEqual(set(sessions), {row['session_id'] for row in rows})
        coverage = manifest['journal']
        self.assertEqual(5200, coverage['retainedCount'])
        self.assertEqual(5200, coverage['exportedCount'])
        self.assertEqual(0, coverage['omittedRetainedCount'])
        self.assertFalse(coverage['exportTruncated'])
        self.assertTrue(coverage['retainedExportComplete'])
        self.assertFalse(coverage['complete'])
        self.assertEqual([2600, 2600], sorted(capture['exportedCount'] for capture in coverage['captures']))
        self.assertEqual('origin_sequence_and_causal_trace_only', coverage['clockOrdering'])
        self.assertIsNone(coverage['clockUncertaintyMs'])
        self.assertLess(coverage['clockDomains'][0]['minimumObservedMinusOccurredMs'], 0)
        file = next(item for item in manifest['files'] if item['path'] == 'diagnostic-events.jsonl')
        self.assertEqual(hashlib.sha256(raw).hexdigest(), file['sha256'])
        self.assertEqual(5200, file['records'])

    def test_streaming_export_propagates_sink_failure_instead_of_reporting_empty_coverage(self):
        self.append(1, 1)
        def broken_sink(event):
            raise OSError('export sink unavailable')
        with self.assertRaises(OSError):
            self.store.local_snapshot(emit_event=broken_sink)

    def test_streaming_snapshot_keeps_ingestion_writable_and_coverage_at_one_commit(self):
        self.append(1, 1)
        entered, release = threading.Event(), threading.Event()
        def slow_sink(event):
            entered.set()
            self.assertTrue(release.wait(5))
        with ThreadPoolExecutor(max_workers=2) as pool:
            export = pool.submit(self.store.local_snapshot, slow_sink)
            self.assertTrue(entered.wait(5))
            writer = pool.submit(self.append, 2, 2)
            try:
                writer.result(timeout=3)
            finally:
                release.set()
            _, coverage = export.result(timeout=5)
        self.assertEqual(1, coverage['retainedCount'])
        self.assertEqual(1, coverage['exportedCount'])
        self.assertEqual(1, coverage['sources'][0]['received_count'])
        self.assertEqual(2, self.store.read('paired-owner', SESSION)['last_ingest_sequence'])

    def test_capture_source_and_sequence_metadata_are_bounded(self):
        self.store.ingest('paired-owner', batch([event(1)]))
        with self.assertRaises(DiagnosticProtocolError) as too_far:
            self.store.ingest('paired-owner', batch([event(100002)]))
        self.assertEqual('SOURCE_SEQUENCE_WINDOW', too_far.exception.code)
        for n in range(1, 16):
            self.store.ingest('paired-owner', batch([event(1, boot=f'{n:032x}')]))
        with self.assertRaises(DiagnosticProtocolError) as limit:
            self.store.ingest('paired-owner', batch([event(1, boot='f' * 32)]))
        self.assertEqual('SOURCE_LIMIT', limit.exception.code)
        self.store.now = lambda: NOW + MAX_CAPTURE_SECONDS + 1
        with self.assertRaises(DiagnosticProtocolError) as expired:
            self.store.ingest('paired-owner', batch([event(2)]))
        self.assertEqual('CAPTURE_EXPIRED', expired.exception.code)

    def test_error_taxonomy_preserves_unknown_dispatch_and_groups_causal_occurrences(self):
        rows = [event(n, error_code=code, operation_id='op_' + 'd' * 32, dispatch_state='dispatched') for n, code in enumerate(('PRECHECK_REJECTED', 'DISPATCH_UNCERTAIN', 'UNKNOWN_CAUSE'), 1)]
        for row in rows:
            row['severity'] = 'error'
        self.store.ingest('paired-owner', batch(rows))
        manifest, exported, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual('not_dispatched', exported[0]['dispatch_state'])
        self.assertEqual('unknown', exported[1]['dispatch_state'])
        self.assertEqual('reconcile', exported[1]['retry_class'])
        self.assertEqual(1, manifest['incident_count'])
        self.assertEqual(1, manifest['operation_count'])
        self.assertEqual(3, manifest['incidents'][0]['occurrences'])
        self.assertEqual(3, len(manifest['incidents'][0]['event_ids']))
        self.assertIsNone(manifest['confirmed_defect_count'])


    def test_incident_evidence_preserves_unknown_causes_and_separates_identifier_types(self):
        shared = 'op_' + 'f' * 32
        rows = [dict(event(1, operation_id=shared), severity='warning'),
                dict(event(2, error_code='PRECHECK_REJECTED', operation_id=shared), severity='error'),
                dict(event(3, request_id=shared), severity='error')]
        self.store.ingest('paired-owner', batch(rows))
        manifest, _, _ = unpack(self.store.export('paired-owner', SESSION))
        self.assertEqual(2, manifest['incident_key_version'])
        groups = {group['correlation_field']: group for group in manifest['incidents']}
        self.assertEqual({'operation_id', 'request_id'}, set(groups))
        self.assertEqual(('mixed', 1, 2), tuple(groups['operation_id'][key] for key in
                         ('cause_status', 'unknown_cause_count', 'occurrences')))
        self.assertEqual(('unknown', 1), tuple(groups['request_id'][key] for key in ('cause_status', 'occurrences')))
        self.assertNotEqual(groups['operation_id']['incident_id'], groups['request_id']['incident_id'])
        self.assertEqual([row['event_id'] for row in rows[:2]], groups['operation_id']['event_ids'])
        self.assertIsNone(manifest['confirmed_defect_count'])


class DiagnosticDownloadTests(unittest.IsolatedAsyncioTestCase):
    scope = {'type': 'http', 'asgi': {'spec_version': '2.4'}, 'method': 'GET', 'headers': []}

    async def test_chunk_boundary_and_cleanup_cover_slow_and_aborted_downloads(self):
        store = SimpleNamespace(download_lock=threading.Lock())
        payload = b'0123456789' * 22000
        files, sizes, busy_messages = [], [], []
        def write(*, output):
            files.append(output)
            output.write(payload)
        download = DiagnosticDownload(None, store, 'capture.zip', write)
        async def no_receive():
            self.fail('HTTP 2.4 streams directly to send')
        async def collect_busy(message):
            busy_messages.append(message)
        async def send(message):
            if message['type'] == 'http.response.start':
                headers = dict(message['headers'])
                self.assertEqual(str(len(payload)).encode(), headers[b'content-length'])
                self.assertEqual(b'no-store', headers[b'cache-control'])
                await download(self.scope, no_receive, collect_busy)
                return
            sizes.append(len(message['body']))
        await download(self.scope, no_receive, send)
        self.assertEqual(429, busy_messages[0]['status'])
        self.assertEqual([65536, 65536, 65536, len(payload) - 3 * 65536, 0], sizes)
        self.assertEqual(1, len(files))
        self.assertTrue(files[0].closed)
        async def abort(message):
            if message['type'] == 'http.response.body':
                raise asyncio.CancelledError()
        with self.assertRaises(asyncio.CancelledError):
            await download(self.scope, no_receive, abort)
        self.assertTrue(files[-1].closed)
        self.assertFalse(store.download_lock.locked())

    async def test_cancelled_preparation_keeps_slot_until_the_writer_finishes(self):
        store = SimpleNamespace(download_lock=threading.Lock())
        entered, finish = threading.Event(), threading.Event()
        files = []
        def write(*, output):
            files.append(output)
            entered.set()
            if not finish.wait(5):
                raise TimeoutError('writer did not resume')
            output.write(b'completed')
        async def unexpected(*args):
            self.fail('Cancelled preparation cannot deliver a response')
        download = DiagnosticDownload(None, store, 'capture.zip', write)
        task = asyncio.create_task(download(self.scope, unexpected, unexpected))
        try:
            self.assertTrue(await asyncio.to_thread(entered.wait, 5))
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
            self.assertTrue(store.download_lock.locked())
            self.assertFalse(files[0].closed)
        finally:
            finish.set()
        async with asyncio.timeout(5):
            while store.download_lock.locked():
                await asyncio.sleep(.01)
        self.assertTrue(files[0].closed)


class DiagnosticProtocolHTTPTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.store = DebugLogStore(Path(self.temp.name) / 'debug.jsonl', True, lambda: NOW)
        self.addCleanup(self.store.stop)
        self.app = FastAPI()
        install_routes(self.app, self.store)

        @self.app.post('/chat/completions')
        async def backend(request: Request):
            return {'backend_headers': diagnostic_trace_headers()}

        self.app.add_middleware(Admission, config=Config())
        self.app.add_middleware(DebugMiddleware, store=self.store, instance_id='d' * 32)
        self.client = TestClient(self.app, base_url='http://127.0.0.1:8090', client=('127.0.0.1', 4444))
        self.addCleanup(self.client.close)

    def test_v2_ingestion_fetch_export_and_trace_response_are_real_routes(self):
        response = self.client.post('/gateway/debug/events', json=batch([event(1)]))
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual([event(1)['event_id']], response.json()['committed_event_ids'])
        trace = '00-' + '1' * 32 + '-' + '2' * 16 + '-01'
        response = self.client.post('/chat/completions', json={}, headers={
            'traceparent': trace, 'X-Gateway-Diagnostic-Session': SESSION, 'X-Gateway-Diagnostic-Started': str(NOW * 1000)})
        self.assertEqual('2', response.headers['X-Gateway-Debug-Protocol'])
        self.assertEqual('2' * 16, response.headers['X-Gateway-Client-Span-ID'])
        self.assertEqual(response.headers['traceparent'], response.json()['backend_headers']['traceparent'])
        self.store.flush()
        result = self.client.get('/gateway/debug/events', params={'session_id': SESSION, 'exclude_origin': ORIGIN}).json()
        self.assertEqual(2, len(result['events']))
        self.assertTrue(all(row['trace_id'] == '1' * 32 for row in result['events']))
        export = self.client.get('/gateway/debug/export', params={'session_id': SESSION})
        self.assertEqual('no-store', export.headers['cache-control'])
        manifest, rows, _ = unpack(export.content)
        self.assertEqual(3, len(rows))
        self.assertEqual([], manifest['missing_sources'])

    def test_session_export_storage_failures_are_typed_and_release_the_export_slot(self):
        response = self.client.post('/gateway/debug/events', json=batch([event(1)]))
        self.assertEqual(200, response.status_code)
        for target in ('v14.diagnostic_events.tempfile.TemporaryFile',
                       'v14.diagnostic_events.zipfile.ZipFile.open'):
            with self.subTest(target=target):
                with patch(target, side_effect=OSError('private export path')):
                    failed = self.client.get('/gateway/debug/export', params={'session_id': SESSION})
                self.assertEqual(503, failed.status_code)
                self.assertEqual('no-store', failed.headers['cache-control'])
                self.assertEqual('DEBUG_STORAGE_UNAVAILABLE', failed.json()['error']['code'])
                self.assertNotIn('private export path', failed.text)
                # Failed preparation must not consume the export slot or damage
                # the retained capture. Retry through the same authorized route.
                retry = self.client.get('/gateway/debug/export', params={'session_id': SESSION})
                self.assertEqual(200, retry.status_code)
                _, rows, _ = unpack(retry.content)
                self.assertEqual([event(1)['event_id']], [row['event_id'] for row in rows])

    def test_disabled_capture_no_upload_and_invalid_body_do_not_grant_admin(self):
        self.store.set_enabled(False)
        self.assertEqual(409, self.client.post('/gateway/debug/events', json=batch([event(1)])).status_code)
        self.assertEqual(413, self.client.post('/gateway/debug/events', content=b'x' * 65537).status_code)
        self.assertEqual(400, self.client.post('/gateway/debug/events', content=b'{').status_code)
        unadmitted = FastAPI()
        install_routes(unadmitted, self.store)
        with TestClient(unadmitted) as unauthenticated:
            self.assertEqual(401, unauthenticated.post('/gateway/debug/events', json=batch([event(1)])).status_code)
            self.assertEqual(401, unauthenticated.get('/gateway/debug/events', params={'session_id': SESSION}).status_code)

    def test_w3c_context_rejects_zero_and_malicious_context_without_retaining_baggage(self):
        self.assertIsNone(trace_context('00-' + '0' * 32 + '-' + '1' * 16 + '-01'))
        self.assertIsNone(trace_context('00-' + '1' * 32 + '-' + '0' * 16 + '-01'))
        self.assertIsNone(trace_context('Bearer private-secret\r\nforged'))
        context = trace_context('00-' + '1' * 32 + '-' + '2' * 16 + '-01')
        self.assertEqual('1' * 32, context['trace_id'])
        self.assertEqual('2' * 16, context['parent_span_id'])


class DiagnosticExecutionContextTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.now = NOW
        self.store = DebugLogStore(Path(self.temp.name) / 'debug.jsonl', True, lambda: self.now)
        self.addCleanup(self.store.stop)
        self.runtime = SimpleNamespace(gateway_debug=self.store)

    def snapshot(self, owner='paired-owner'):
        capture = current_diagnostic_capture.set({'session': SESSION, 'started': NOW * 1000,
            'request_state': {'principal': SimpleNamespace(id=owner)}, 'untrusted': 'private-secret'})
        trace = current_diagnostic_trace.set({'trace_id': '1' * 32, 'span_id': '2' * 16})
        try:
            return capture_context_snapshot('paired-owner', self.runtime)
        finally:
            current_diagnostic_trace.reset(trace)
            current_diagnostic_capture.reset(capture)

    def test_durable_snapshot_keeps_only_admitted_identity_and_worker_context_is_restored(self):
        snapshot = self.snapshot()
        self.assertEqual({'schema_version', 'session_id', 'capture_started_at_utc', 'principal_digest', 'trace_id', 'parent_span_id'}, set(snapshot))
        self.assertNotIn('private-secret', json.dumps(snapshot))
        self.assertIsNone(self.snapshot('other-owner'))

        def execute():
            self.assertIsNone(current_diagnostic_capture.get())
            with execution_diagnostic_context(snapshot, self.runtime, 'paired-owner', lambda: True):
                self.assertTrue(diagnostic_execution_event(self.runtime, 'paired-owner', 'MODEL_EXECUTION', state='DISPATCHED', dispatched=True))
            self.assertIsNone(current_diagnostic_capture.get())
            self.assertIsNone(current_diagnostic_trace.get())
            self.assertFalse(diagnostic_execution_event(self.runtime, 'paired-owner', 'MODEL_EXECUTION', state='DISPATCHED', dispatched=True))

        with ThreadPoolExecutor(max_workers=1) as pool:
            pool.submit(execute).result(timeout=5)
        self.store.flush()
        _, rows, _ = unpack(self.store.export_session('paired-owner', SESSION))
        self.assertEqual(1, len(rows))
        self.assertEqual('1' * 32, rows[0]['trace_id'])
        self.assertEqual('2' * 16, rows[0]['parent_span_id'])
        self.assertNotEqual('2' * 16, rows[0]['span_id'])
        self.assertEqual('operation_dispatch', rows[0]['stage'])
        self.assertEqual('model', rows[0]['category'])

    def test_capture_rechecks_revocation_disable_and_expiry_before_each_event(self):
        snapshot = self.snapshot()
        allowed = [True]
        with execution_diagnostic_context(snapshot, self.runtime, 'paired-owner', lambda: allowed[0]):
            allowed[0] = False
            self.assertFalse(diagnostic_execution_event(self.runtime, 'paired-owner', 'MODEL_EXECUTION'))
            allowed[0] = True
            self.store.set_enabled(False)
            self.assertFalse(diagnostic_execution_event(self.runtime, 'paired-owner', 'MODEL_EXECUTION'))
            self.store.set_enabled(True)
            self.now += MAX_CAPTURE_SECONDS + 1
            self.assertFalse(diagnostic_execution_event(self.runtime, 'paired-owner', 'MODEL_EXECUTION'))
        for snapshot_value, owner in ((snapshot, 'paired-owner'), (snapshot, 'other-owner'), (None, 'paired-owner')):
            with execution_diagnostic_context(snapshot_value, self.runtime, owner, lambda: True):
                self.assertIsNone(current_diagnostic_capture.get())
                self.assertEqual({}, diagnostic_trace_headers())
        self.assertEqual(0, self.store.event_queue.qsize())
        self.assertEqual({}, self.store.origin_sequences)

    def test_execution_error_taxonomy_keeps_failed_prechecks_and_uncertain_dispatch(self):
        with execution_diagnostic_context(self.snapshot(), self.runtime, 'paired-owner', lambda: True):
            diagnostic_execution_event(self.runtime, 'paired-owner', 'MODEL_EXECUTION', state='PRECHECK_REJECTED',
                dispatched=False, error_code='EXECUTION_PARAMETERS_CHANGED', bounded_attributes={'model_digest': 'a' * 64})
            diagnostic_execution_event(self.runtime, 'paired-owner', 'GITHUB_OPERATION', state='UNKNOWN_OUTCOME',
                dispatched=True, error_code='TimeoutError', operation_id='operation_' + 'b' * 40)
        self.store.flush()
        _, rows, _ = unpack(self.store.export_session('paired-owner', SESSION))
        self.assertEqual(['error', 'error'], [row['severity'] for row in rows])
        self.assertEqual(['PRECHECK_REJECTED', 'DISPATCH_UNCERTAIN'], [row['error_code'] for row in rows])
        self.assertEqual(['not_dispatched', 'unknown'], [row['dispatch_state'] for row in rows])
        self.assertEqual('reconcile', rows[1]['retry_class'])
        self.assertEqual(['model', 'tool'], [row['category'] for row in rows])
        self.assertEqual('a' * 64, rows[0]['bounded_attributes']['model_digest'])

    def test_storage_readiness_requires_an_observed_storage_operation(self):
        snapshot = self.store.snapshot()
        self.assertFalse(snapshot['storageChecked'])
        self.assertIsNone(snapshot['storageReady'])
        self.store.ingest('paired-owner', batch([event(1)])).result(timeout=5)
        self.assertTrue(self.store.snapshot()['storageChecked'])
        self.assertTrue(self.store.snapshot()['storageReady'])
        self.store.journal.db.set_authorizer(lambda action, table, *_:
            sqlite3.SQLITE_DENY if action == sqlite3.SQLITE_INSERT and table == 'events' else sqlite3.SQLITE_OK)
        with self.assertRaises(DiagnosticProtocolError):
            self.store.ingest('paired-owner', batch([event(2)])).result(timeout=5)
        self.assertFalse(self.store.snapshot()['storageReady'])
        self.store.journal.db.set_authorizer(None)
        self.store.ingest('paired-owner', batch([event(2)])).result(timeout=5)
        self.assertTrue(self.store.snapshot()['storageReady'])

    def test_overlapping_full_exports_are_rejected_before_allocating_a_second_snapshot(self):
        self.store.ingest('paired-owner', batch([event(1)])).result(timeout=5)
        entered, release = threading.Event(), threading.Event()
        original = self.store.journal.export

        def blocked(*args, **kwargs):
            entered.set()
            self.assertTrue(release.wait(5))
            return original(*args, **kwargs)

        with patch.object(self.store.journal, 'export', side_effect=blocked), ThreadPoolExecutor(max_workers=1) as pool:
            first = pool.submit(self.store.export_session, 'paired-owner', SESSION)
            self.assertTrue(entered.wait(5))
            try:
                with self.assertRaises(DiagnosticProtocolError) as busy:
                    self.store.export_session('paired-owner', SESSION)
                self.assertEqual('DIAGNOSTIC_EXPORT_BUSY', busy.exception.code)
                self.assertEqual(429, busy.exception.status)
            finally:
                release.set()
            _, rows, _ = unpack(first.result(timeout=5))
            self.assertEqual(1, len(rows))
        self.assertEqual(1, len(unpack(self.store.export_session('paired-owner', SESSION))[1]))


if __name__ == '__main__':
    unittest.main()
