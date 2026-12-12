"""Real SQLite/AES graph recovery without mutating authoritative engineering state."""
import base64
import copy
import json
import os
from pathlib import Path
import sys
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.engine import GraphStore
from v14.code_graph.index_errors import IndexFailure
from v14.code_graph.service import GraphService, validate
from v14.engineering_crypto import EngineeringCipher
from v14.engineering_operations import EngineeringOperations
from v14.evidence import EvidenceLedger
import test_gateway_v14_code_graph as fixtures


class DerivedIndexRecoveryTests(unittest.TestCase):
    call = fixtures.GraphServiceTests.call

    def setUp(self):
        fixtures.GraphServiceTests.setUp(self)
        self.tree_sha = 'c' * 40
        self.reads = []
        self.call('index')
        self.namespace = self.service.authorize('principal', self.request)[0]
        self.saved = self.service.store.load(self.namespace, self.head)

    def tearDown(self):
        fixtures.GraphServiceTests.tearDown(self)

    def api(self, path):
        self.reads.append(path)
        if '/git/commits/' in path:
            return {'sha': path.rsplit('/', 1)[-1], 'tree': {'sha': self.tree_sha}}
        result = fixtures.GraphServiceTests.api(self, path)
        if '/git/trees/' in path:
            result['sha'] = self.tree_sha
        return result

    def derived_rows(self):
        tables = ('code_graph_snapshots', 'code_graph_snapshot_summaries',
                  'code_graph_fragment_refs', 'code_graph_fragments')
        return self.storage.tx(lambda db: {table: [tuple(row) for row in db.execute('SELECT * FROM ' + table + ' ORDER BY 1,2')]
                                           for table in tables})

    def corrupt(self, kind='fragment'):
        def change(db):
            if kind == 'missing_fragment':
                db.execute('DELETE FROM code_graph_fragments WHERE scope=? AND digest=(SELECT digest FROM code_graph_fragment_refs WHERE scope=? AND sha=? LIMIT 1)',
                           (self.namespace, self.namespace, self.head))
            elif kind == 'fragment':
                db.execute("UPDATE code_graph_fragments SET payload='damaged private ciphertext' WHERE scope=?", (self.namespace,))
            else:
                table = {'root': 'code_graph_snapshots', 'summary': 'code_graph_snapshot_summaries'}[kind]
                db.execute('UPDATE ' + table + " SET payload='damaged private ciphertext' WHERE scope=? AND sha=?", (self.namespace, self.head))
        self.storage.tx(change)

    def rebuild(self):
        return self.call('index', rebuild_corrupt=True)

    def test_missing_fragments_rebuild_from_fresh_blobs_without_touching_original_records(self):
        job = {'id': 'eng_original', 'principal': 'principal', 'request': {'repository': 'owner/repo'},
               'data': {'operation_state': 'UNKNOWN_OUTCOME', 'replay_allowed': False}}
        def retain(db):
            db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
                       (job['id'], 'principal', 'original-request', 'original-digest', 'NEEDS_INPUT', 7, 0, None, json.dumps(job)))
            EngineeringOperations.schema(db)
            db.execute('INSERT INTO engineering_operations VALUES(?,?,?,?,?)',
                       ('operation', job['id'], 7, 'UNKNOWN_OUTCOME', '{"replay_allowed":false}'))
        self.storage.tx(retain)
        EvidenceLedger(self.storage).append(job, 'retained-outcome', {'source': 'host', 'result': 'unknown', 'trusted': True})
        self.service.store.note(self.namespace, {'kind': 'decision', 'content': 'Retain the original human decision',
                                                'sha': self.head, 'sources': {'a.py': self.saved['manifest']['a.py']['sha']}})
        tables = ('engineering_jobs', 'engineering_operations', 'engineering_evidence', 'code_graph_notes',
                  'code_graph_note_index', 'code_graph_note_terms', 'code_graph_watches')
        original = self.storage.tx(lambda db: {table: [tuple(row) for row in db.execute('SELECT * FROM ' + table)] for table in tables})
        self.corrupt('missing_fragment')
        with self.assertRaises(IndexFailure):
            self.service.store.load(self.namespace, self.head)
        before = self.blob_reads
        result = self.rebuild()
        self.assertEqual(2, self.blob_reads - before)
        self.assertIn('/repos/owner/repo/git/commits/' + self.head, self.reads)
        self.assertIn('/repos/owner/repo/git/trees/' + self.tree_sha + '?recursive=1', self.reads)
        self.assertTrue(result['graph']['coverage_complete'])
        self.assertEqual(0, result['graph']['index_metrics']['cache_hits'])
        self.assertFalse(result['graph']['derived_rebuild']['engineering_state_modified'])
        self.assertFalse(result['graph']['derived_rebuild']['authorizes_execution'])
        after = self.storage.tx(lambda db: {table: [tuple(row) for row in db.execute('SELECT * FROM ' + table)] for table in tables})
        self.assertEqual(original, after)
        self.assertEqual('FOUND', self.call('query', query='private_function')['status'])

    def test_corrupt_ciphertext_is_replaced_even_when_immutable_fragment_ids_match(self):
        self.corrupt()
        # The ordinary completed-index shortcut does not decrypt every fragment.
        with patch.object(self.service.store, 'completed_index', side_effect=AssertionError('Repair used cached completion')):
            result = self.rebuild()
        self.assertTrue(result['graph']['processing_complete'])
        self.assertEqual(2, self.service.store.last_storage_write['replaced_fragments'])
        self.assertEqual(0, self.service.store.last_storage_write['reused_fragments'])
        self.assertEqual(self.saved['fragments'], self.service.store.load(self.namespace, self.head)['fragments'])
        self.assertNotIn(b'private_function', self.database.read_bytes())

    def test_corrupt_root_uses_independent_authenticated_summary_key_evidence(self):
        for payload in ('damaged private ciphertext', ''):
            self.storage.tx(lambda db: db.execute('UPDATE code_graph_snapshots SET payload=? WHERE scope=? AND sha=?',
                                                  (payload, self.namespace, self.head)))
            with self.subTest(empty=not payload):
                self.assertTrue(self.rebuild()['graph']['processing_complete'])
                self.assertEqual(self.saved['manifest'], self.service.store.load(self.namespace, self.head)['manifest'])

    def test_corrupt_summary_rebuilds_and_invalidates_the_resolved_cache(self):
        self.call('query', query='private_function')
        self.assertTrue(self.service.graph_cache)
        self.corrupt('summary')
        self.rebuild()
        self.assertFalse(self.service.graph_cache)
        self.assertTrue(self.call('status')['graph']['processing_complete'])

    def test_authenticated_but_malformed_or_inconsistent_summary_is_rebuilt(self):
        for defect in ('missing_graph', 'wrong_revision', 'wrong_count'):
            summary = self.service.store.summary(self.namespace, self.head)
            if defect == 'missing_graph':
                summary.pop('graph')
            elif defect == 'wrong_revision':
                summary['graph']['commit_sha'] = 'e' * 40
            else:
                summary['graph']['processed_files'] += 1
            def corrupt(db):
                payload = EngineeringCipher.encrypt(db, 'graph-summary:' + self.namespace + ':' + self.head, json.dumps(summary))
                db.execute('UPDATE code_graph_snapshot_summaries SET payload=? WHERE scope=? AND sha=?',
                           (payload, self.namespace, self.head))
            self.storage.tx(corrupt)
            with self.subTest(defect=defect):
                result = self.rebuild()
                self.assertTrue(result['graph']['processing_complete'])
                self.assertEqual(2, result['graph']['processed_files'])

    def test_corrupt_root_and_summary_require_a_healthy_sibling_ciphertext(self):
        self.corrupt('root')
        self.corrupt('summary')
        self.assertTrue(self.rebuild()['graph']['processing_complete'])
        self.corrupt('root')
        self.corrupt('summary')
        self.corrupt('fragment')
        before, reads = self.derived_rows(), self.blob_reads
        with self.assertRaises(IndexFailure) as failure:
            self.rebuild()
        self.assertEqual('INDEX_REBUILD_KEY_UNVERIFIED', failure.exception.code)
        self.assertEqual(before, self.derived_rows())
        self.assertEqual(reads, self.blob_reads)

    def test_missing_or_changed_protected_key_never_creates_or_replaces_one(self):
        self.corrupt('fragment')
        key_path = self.database.with_suffix('.engineering.key')
        key = key_path.read_bytes()
        before = self.derived_rows()
        key_path.unlink()
        with self.assertRaises(ValueError):
            self.rebuild()
        self.assertFalse(key_path.exists())
        self.assertEqual(before, self.derived_rows())
        wrong = os.urandom(32)
        key_path.write_bytes(wrong)
        with self.assertRaises(IndexFailure) as failure:
            self.rebuild()
        self.assertEqual('INDEX_REBUILD_KEY_UNVERIFIED', failure.exception.code)
        self.assertEqual(wrong, key_path.read_bytes())
        self.assertEqual(before, self.derived_rows())
        key_path.write_bytes(key)

    def test_healthy_and_future_schema_snapshots_are_never_reset(self):
        before, reads = self.derived_rows(), self.blob_reads
        with self.assertRaises(IndexFailure) as failure:
            self.rebuild()
        self.assertEqual('INDEX_REBUILD_NOT_REQUIRED', failure.exception.code)
        self.assertEqual(before, self.derived_rows())
        self.assertEqual(reads, self.blob_reads)
        future = copy.deepcopy(self.saved)
        future['schema_version'] = 2
        self.service.store.save(self.namespace, future)
        before = self.derived_rows()
        with self.assertRaises(IndexFailure) as failure:
            self.rebuild()
        self.assertEqual('INDEX_REBUILD_SCHEMA_UNSUPPORTED', failure.exception.code)
        self.assertEqual(before, self.derived_rows())

    def test_denied_initial_or_final_repository_authorization_preserves_corrupt_state(self):
        self.corrupt()
        before = self.derived_rows()
        self.denied = True
        with self.assertRaises(PermissionError):
            self.rebuild()
        self.assertEqual(before, self.derived_rows())
        self.denied = False
        original = self.backend.api
        def revoke(path):
            value = original(path)
            if '/git/blobs/' in path:
                self.denied = True
            return value
        self.backend.api = revoke
        with self.assertRaises(PermissionError):
            self.rebuild()
        self.assertEqual(before, self.derived_rows())

    def test_account_switch_after_source_reads_cannot_publish_a_rebuild(self):
        self.corrupt()
        before = self.derived_rows()
        original = self.backend.api
        def rotate(path):
            value = original(path)
            if '/git/blobs/' in path:
                self.actor = 8
            return value
        self.backend.api = rotate
        with self.assertRaises(PermissionError):
            self.rebuild()
        self.assertEqual(before, self.derived_rows())

    def test_wrong_commit_tree_or_blob_identity_never_replaces_old_bytes(self):
        self.corrupt()
        before = self.derived_rows()
        original = self.backend.api
        for target in ('commit', 'tree', 'blob'):
            def wrong(path):
                value = original(path)
                if target == 'commit' and '/git/commits/' in path or target == 'tree' and '/git/trees/' in path:
                    value['sha'] = 'f' * 40
                if target == 'blob' and '/git/blobs/' in path:
                    value['content'] = base64.b64encode(b'private wrong source').decode()
                return value
            self.backend.api = wrong
            with self.subTest(target=target), self.assertRaises(IndexFailure) as failure:
                self.rebuild()
            self.assertEqual('INDEX_REBUILD_SOURCE_INVALID', failure.exception.code)
            self.assertNotIn('private', str(failure.exception))
            self.assertEqual(before, self.derived_rows())

    def test_malformed_or_duplicate_source_tree_entries_never_replace_saved_bytes(self):
        self.corrupt()
        before = self.derived_rows()
        original = self.backend.api
        changes = ({'path': '../private.py'}, {'size': -1}, {'size': 'unknown'}, {'sha': 'bad'},
                   {'mode': 'unknown'}, {'path': 'b.py'})
        for change in changes:
            def wrong(path):
                value = original(path)
                if '/git/trees/' in path:
                    value['tree'][0].update(change)
                return value
            self.backend.api = wrong
            with self.subTest(change=change), self.assertRaises(IndexFailure) as failure:
                self.rebuild()
            self.assertEqual('INDEX_REBUILD_SOURCE_INVALID', failure.exception.code)
            self.assertEqual(before, self.derived_rows())

    def test_truncated_tree_rebuild_verifies_pinned_directory_reads(self):
        self.corrupt()
        original = self.backend.api
        def truncated(path):
            value = original(path)
            if '/git/trees/' in path and '?recursive=1' in path:
                value.update(truncated=True, tree=[])
            return value
        self.backend.api = truncated
        result = self.rebuild()
        self.assertIn('/repos/owner/repo/git/trees/' + self.tree_sha, self.reads)
        self.assertTrue(result['graph']['tree_complete'])
        self.assertEqual(2, result['processed_files'])

    def test_public_repair_uses_fresh_git_blobs_without_an_archive_cache(self):
        backend = SimpleNamespace(api=self.api, authorize=Mock(return_value=self.head),
                                  source=Mock(side_effect=AssertionError('Repair reused cached source')),
                                  prepare_sources=Mock(side_effect=AssertionError('Repair prepared cached archive')))
        self.service = GraphService(self.storage, backend, public=True)
        self.namespace = self.service.authorize('principal', self.request)[0]
        self.service.store.save(self.namespace, copy.deepcopy(self.saved))
        self.corrupt()
        before = self.blob_reads
        result = self.rebuild()
        self.assertTrue(result['graph']['processing_complete'])
        self.assertEqual(2, self.blob_reads - before)
        backend.source.assert_not_called()
        backend.prepare_sources.assert_not_called()

    def test_transport_failure_discards_fresh_siblings_without_changing_checkpoint(self):
        self.corrupt()
        before = self.derived_rows()
        original = self.backend.api
        def unavailable(path):
            if '/git/blobs/' in path and path.endswith(fixtures.blob_sha(self.files['b.py'])):
                raise requests.Timeout('private transport detail')
            return original(path)
        self.backend.api = unavailable
        reads = self.blob_reads
        with self.assertRaises(requests.Timeout):
            self.rebuild()
        self.assertEqual(reads + 1, self.blob_reads)
        self.assertEqual(before, self.derived_rows())

    def test_another_writer_advanced_snapshot_wins_over_the_observed_rebuild_generation(self):
        self.corrupt('summary')
        original = self.backend.api
        gate = threading.Lock()
        advanced = []
        def concurrent(path):
            value = original(path)
            if '/git/blobs/' in path:
                with gate:
                    if not advanced:
                        candidate = copy.deepcopy(self.saved)
                        candidate['fragments']['a.py']['warnings'].append('new verified worker observation')
                        GraphStore(self.storage).save(self.namespace, candidate)
                        advanced.append(self.derived_rows())
            return value
        self.backend.api = concurrent
        with self.assertRaises(IndexFailure) as failure:
            self.rebuild()
        self.assertEqual('INDEX_REBUILD_CHANGED', failure.exception.code)
        self.assertEqual(advanced[0], self.derived_rows())
        saved = self.service.store.load(self.namespace, self.head)
        self.assertIn('new verified worker observation', saved['fragments']['a.py']['warnings'])

    def test_replacement_fault_rolls_back_fragments_root_summary_and_references(self):
        self.corrupt()
        before = self.derived_rows()
        with patch.object(self.service.store, '_save_summary', side_effect=OSError('injected commit failure')):
            with self.assertRaises(OSError):
                self.rebuild()
        self.assertEqual(before, self.derived_rows())

    def test_fragment_only_changes_during_rebuild_are_not_silently_overwritten(self):
        self.corrupt('summary')
        original = self.backend.api
        gate = threading.Lock()
        advanced = []
        def concurrent(path):
            value = original(path)
            if '/git/blobs/' in path:
                with gate:
                    if not advanced:
                        self.corrupt('missing_fragment')
                        advanced.append(self.derived_rows())
            return value
        self.backend.api = concurrent
        with self.assertRaises(IndexFailure) as failure:
            self.rebuild()
        self.assertEqual('INDEX_REBUILD_CHANGED', failure.exception.code)
        self.assertEqual(advanced[0], self.derived_rows())

    def test_rebuild_is_one_bounded_batch_then_restart_resumes_without_prior_reuse(self):
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.files = {f'module{i}.py': f'def function_{i}(): return {i}\n' for i in range(30)}
        first = self.call('index')
        self.call('index', index_cursor=first['index_cursor'])
        # A historical revision owns the same immutable fragments, including
        # those outside the first repaired batch. Garbage collection must not
        # be what makes a resumed repair replace their damaged ciphertext.
        historical = self.service.store.load(self.namespace, self.head)
        historical['sha'] = 'd' * 40
        self.service.store.save(self.namespace, historical)
        self.corrupt()
        before = self.blob_reads
        first = self.rebuild()
        self.assertEqual(24, self.blob_reads - before)
        self.assertEqual(24, first['processed_files'])
        self.assertTrue(first['has_more'])
        self.assertFalse(first['graph']['processing_complete'])
        self.service = GraphService(self.storage, self.backend)
        final = self.call('index', index_cursor=first['index_cursor'])
        self.assertEqual(30, self.blob_reads - before)
        self.assertFalse(final['has_more'])
        self.assertEqual(0, final['graph']['index_metrics']['cache_hits'])
        self.assertTrue(final['graph']['processing_complete'])
        self.assertEqual(first['graph']['derived_rebuild'], final['graph']['derived_rebuild'])
        self.assertEqual(6, self.service.store.last_storage_write['replaced_fragments'])
        self.assertEqual(24, self.service.store.last_storage_write['reused_fragments'])
        self.assertEqual(30, len(self.service.store.load(self.namespace, self.head)['fragments']))

    def partial_rebuild(self):
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.files = {f'module{i}.py': f'def function_{i}(): return {i}\n' for i in range(30)}
        self.call('index')
        self.corrupt()
        return self.rebuild()['index_cursor']

    def test_resumed_repair_rechecks_repository_authorization_before_publishing(self):
        cursor = self.partial_rebuild()
        before = self.derived_rows()
        original = self.backend.api
        def revoke(path):
            value = original(path)
            if '/git/blobs/' in path:
                self.denied = True
            return value
        self.backend.api = revoke
        with self.assertRaises(PermissionError):
            self.call('index', index_cursor=cursor)
        self.assertEqual(before, self.derived_rows())

    def test_recall_continues_repair_without_captured_or_public_cached_fragments(self):
        self.partial_rebuild()
        job = {'principal': 'principal', 'request': dict(self.request, memory_mode='HYBRID'),
               'data': {'actor_id': self.actor, 'head_sha': self.head}}
        before = self.derived_rows()
        tree = {path: {'sha': fixtures.blob_sha(content), 'mode': '100644'} for path, content in self.files.items()}
        self.service.capture(job, 'READ', {'tree': tree, 'files': {path: {'content': content}
                                                               for path, content in self.files.items()}})
        self.assertEqual(before, self.derived_rows())
        self.service.public_service = Mock()
        self.service.public_service.store.load.side_effect = AssertionError('Repair reused a public snapshot')
        original = self.backend.api
        self.backend.api = lambda path: (dict(original(path), private=False, visibility='public')
                                         if path == '/repos/owner/repo' else original(path))
        reads = self.blob_reads
        namespace, snapshot, provider, prepared = self.service.ensure_recall_index(job)
        self.assertEqual(self.namespace, namespace)
        self.assertEqual('authenticated', provider)
        self.assertEqual(6, prepared)
        self.assertEqual(reads + 6, self.blob_reads)
        self.assertEqual(30, len(snapshot['fragments']))
        self.service.public_service.store.load.assert_not_called()
        self.assertTrue(self.call('status')['graph']['processing_complete'])

    def test_resumed_repair_cannot_overwrite_a_newer_checkpoint(self):
        cursor = self.partial_rebuild()
        previous = self.service.store.load(self.namespace, self.head)
        original = self.backend.api
        gate = threading.Lock()
        advanced = []
        def concurrent(path):
            value = original(path)
            if '/git/blobs/' in path:
                with gate:
                    if not advanced:
                        previous['fragments'][next(iter(previous['fragments']))]['warnings'].append('other worker progress')
                        GraphStore(self.storage).save(self.namespace, previous)
                        advanced.append(self.derived_rows())
            return value
        self.backend.api = concurrent
        with self.assertRaises(IndexFailure) as failure:
            self.call('index', index_cursor=cursor)
        self.assertEqual('INDEX_REBUILD_CHANGED', failure.exception.code)
        self.assertEqual(advanced[0], self.derived_rows())

    def test_protected_key_change_during_source_reads_cannot_replace_a_checkpoint(self):
        self.corrupt()
        before = self.derived_rows()
        key_path = self.database.with_suffix('.engineering.key')
        key = key_path.read_bytes()
        wrong = os.urandom(32)
        original = self.backend.api
        def rotate(path):
            value = original(path)
            if '/git/blobs/' in path:
                key_path.write_bytes(wrong)
            return value
        self.backend.api = rotate
        try:
            with self.assertRaises(IndexFailure) as failure:
                self.rebuild()
            self.assertEqual('INDEX_REBUILD_KEY_UNVERIFIED', failure.exception.code)
            self.assertEqual(wrong, key_path.read_bytes())
            self.assertEqual(before, self.derived_rows())
        finally:
            key_path.write_bytes(key)

    def test_rebuild_requires_an_explicit_synchronous_index_without_old_controls(self):
        for options in ({'action': 'query', 'rebuild_corrupt': True}, {'rebuild_corrupt': 1},
                        {'rebuild_corrupt': True, 'background': True}, {'rebuild_corrupt': True, 'index_cursor': 'stale'},
                        {'rebuild_corrupt': True, 'job_action': 'resume'}, {'rebuild_corrupt': True, 'retry_failed': True}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                validate(dict(self.request, **options))


if __name__ == '__main__':
    unittest.main()
