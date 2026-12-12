"""Real SQLite/AES checkpoint and migration regressions for fragment storage."""
import copy
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph import fragments
from v14.code_graph.engine import encoded
from v14.code_graph.index_errors import IndexFailure
from v14.engineering_crypto import EngineeringCipher
import test_gateway_v14_code_graph as fixtures


class FragmentStorageTests(unittest.TestCase):
    api = fixtures.GraphServiceTests.api
    call = fixtures.GraphServiceTests.call

    def setUp(self):
        fixtures.GraphServiceTests.setUp(self)
        self.call('index')
        self.namespace = self.service.authorize('principal', self.request)[0]

    def tearDown(self):
        fixtures.GraphServiceTests.tearDown(self)

    def rows(self):
        return self.storage.tx(lambda db: dict(db.execute('SELECT digest,payload FROM code_graph_fragments WHERE scope=?', (self.namespace,))))

    def test_fragment_reconstruction_streams_one_query_and_reads_one_batch_key(self):
        store = self.service.store
        expected = store.load(self.namespace, self.head)
        statements = []
        transact = self.storage.tx
        def trace(read):
            def observe(db):
                db.set_trace_callback(statements.append)
                try:
                    return read(db)
                finally:
                    db.set_trace_callback(None)
            return transact(observe)
        with patch.object(self.storage, 'tx', side_effect=trace), patch.object(EngineeringCipher, 'key', wraps=EngineeringCipher.key) as key:
            result = store.load(self.namespace, self.head)
        self.assertEqual(expected, result)
        self.assertEqual(1, sum('SELECT r.digest,f.byte_length,f.payload' in q for q in statements))
        self.assertEqual(2, key.call_count)  # root and fragment batch

    def test_resumed_batch_serializes_only_new_files_and_checks_retained_payloads(self):
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.files = {f'file{i}.py': f'def function_{i}(): return {i}\n' for i in range(30)}
        first = self.call('index')
        self.assertEqual(24, first['processed_files'])
        self.assertTrue(first['has_more'])
        before = self.rows()
        with patch.object(fragments, 'compact_fragment', wraps=fragments.compact_fragment) as compact:
            final = self.call('index', index_cursor=first['index_cursor'])
        self.assertFalse(final['has_more'])
        self.assertEqual(30, final['processed_files'])
        self.assertEqual(6, compact.call_count)
        self.assertEqual(6, self.service.store.last_storage_write['inserted_fragments'])
        after = self.rows()
        self.assertTrue(all(after[key] == value for key, value in before.items()))
        changed = self.service.store.load(self.namespace, self.head)
        changed['fragments']['file0.py']['warnings'].append('new diagnostic')
        self.service.store.save(self.namespace, changed)
        self.assertEqual(1, self.service.store.last_storage_write['inserted_fragments'])
        self.assertEqual(changed, self.service.store.load(self.namespace, self.head))

    def test_unchanged_fragments_are_not_reencrypted_and_changed_revision_reuses_them(self):
        before = self.rows()
        store = self.service.store
        saved = store.load(self.namespace, self.head)
        store.save(self.namespace, saved)
        self.assertEqual(before, self.rows())
        self.assertEqual(0, store.last_storage_write['inserted_fragments'])
        self.assertEqual(0, store.last_storage_write['fragment_write_bytes'])
        self.files['b.py'] += '\ndef added(): return 4\n'
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.call('index')
        after = self.rows()
        self.assertEqual(1, store.last_storage_write['inserted_fragments'])
        self.assertEqual(before, {key: after[key] for key in before})
        self.assertEqual('FOUND', self.call('query', query='added')['status'])
        self.assertNotIn(b'private_function', self.database.read_bytes())

    def test_legacy_snapshot_is_read_and_migrates_only_at_a_successful_save(self):
        store = self.service.store
        saved = store.load(self.namespace, self.head)
        def legacy(db):
            payload = EngineeringCipher.encrypt(db, 'graph:' + self.namespace + ':' + self.head,
                                                fragments.packed(encoded(saved).encode()))
            db.execute('UPDATE code_graph_snapshots SET payload=? WHERE scope=? AND sha=?', (payload, self.namespace, self.head))
            db.execute('DELETE FROM code_graph_fragment_refs')
            db.execute('DELETE FROM code_graph_fragments')
        self.storage.tx(legacy)
        self.assertEqual(saved, store.load(self.namespace, self.head))
        self.assertEqual({}, self.rows())
        store.save(self.namespace, saved)
        self.assertEqual(saved, store.load(self.namespace, self.head))
        self.assertEqual(2, store.last_storage_write['inserted_fragments'])

    def test_interrupted_checkpoint_rolls_back_new_fragments_root_and_summary(self):
        store = self.service.store
        saved, rows = store.load(self.namespace, self.head), self.rows()
        candidate = copy.deepcopy(saved)
        candidate['fragments']['a.py']['warnings'].append('new retained observation')
        with patch.object(store, '_save_summary', side_effect=OSError('injected durable failure')):
            with self.assertRaises(OSError):
                store.save(self.namespace, candidate)
        self.assertEqual(rows, self.rows())
        self.assertEqual(saved, store.load(self.namespace, self.head))

    def test_missing_fragment_fails_closed_and_lost_key_is_never_replaced(self):
        key = next(iter(self.rows()))
        self.storage.tx(lambda db: db.execute('DELETE FROM code_graph_fragments WHERE digest=?', (key,)))
        with self.assertRaises(IndexFailure) as error:
            self.service.store.load(self.namespace, self.head)
        self.assertEqual('INDEX_STORAGE_INTEGRITY', error.exception.code)
        self.storage.tx(lambda db: db.execute('DELETE FROM code_graph_snapshots'))
        key_file = self.database.with_suffix('.engineering.key')
        key_file.unlink()
        with self.assertRaises(ValueError):
            self.storage.tx(lambda db: EngineeringCipher.key(db, create=True))
        self.assertFalse(key_file.exists())

    def test_unchanged_storage_bound_rolls_back_oversized_fragment(self):
        store = self.service.store
        saved, rows = store.load(self.namespace, self.head), self.rows()
        candidate = copy.deepcopy(saved)
        candidate['fragments']['a.py']['warnings'].append('x' * 10000)
        with patch('v14.code_graph.engine.MAX_GRAPH_BYTES', 5000):
            with self.assertRaises(IndexFailure) as error:
                store.save(self.namespace, candidate)
        self.assertEqual('INDEX_STORAGE_CAPACITY', error.exception.code)
        self.assertEqual(rows, self.rows())
        self.assertEqual(saved, store.load(self.namespace, self.head))

    def test_measured_headroom_admits_separate_fragments_but_preserves_per_record_limit(self):
        store = self.service.store
        candidate = store.load(self.namespace, self.head)
        for fragment in candidate['fragments'].values():
            fragment['warnings'].append('r' * 8000)
        rich = {'available_bytes': 1024 * 1024, 'reserve_bytes': 1000}
        with patch('v14.code_graph.engine.MAX_GRAPH_BYTES', 12000), patch.object(fragments, 'LARGE_MANIFEST', 2), \
                patch.object(fragments, 'host_memory', return_value=rich) as memory:
            store.save(self.namespace, candidate)
            self.assertGreater(store.last_storage_write['logical_bytes'], 12000)
            self.assertLess(store.last_storage_write['encrypted_fragment_bytes'] + store.last_storage_write['root_bytes'], 12000)
            self.assertEqual(candidate, store.load(self.namespace, self.head))
            memory.return_value = None
            with self.assertRaises(IndexFailure) as pressure:
                store.load(self.namespace, self.head)
            self.assertEqual('INDEX_MEMORY_PRESSURE', pressure.exception.code)
            memory.return_value = rich
            candidate['fragments']['a.py']['warnings'].append('r' * 16000)
            with self.assertRaises(IndexFailure) as oversized:
                store.save(self.namespace, candidate)
            self.assertEqual('INDEX_STORAGE_CAPACITY', oversized.exception.code)

    def test_retention_collects_only_unowned_fragments_and_keeps_shared_revision_bytes(self):
        store = self.service.store
        for number in range(1, 6):
            self.files['b.py'] = f'def revision_{number}(): return {number}\n'
            self.head = f'{number:040x}'
            self.request['commit_sha'] = self.head
            self.call('index')
        counts = self.storage.tx(lambda db: (
            db.execute('SELECT COUNT(*) FROM code_graph_snapshots').fetchone()[0],
            db.execute('SELECT COUNT(*) FROM code_graph_fragments').fetchone()[0],
            db.execute('SELECT COUNT(*) FROM code_graph_fragment_refs').fetchone()[0]))
        self.assertEqual((4, 5, 8), counts)
        self.assertEqual('FOUND', self.call('query', query='private_function')['status'])
        self.assertEqual(2, len(store.load(self.namespace, self.head)['fragments']))


if __name__ == '__main__':
    unittest.main()
