"""Exercise the production history triggers and migration against SQLite."""
import json
from pathlib import Path
import sqlite3
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import engineering_state_history as history


class HistoryAccountingTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.executescript('''
            CREATE TABLE gateway_installation (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            CREATE TABLE engineering_jobs (id TEXT PRIMARY KEY, state TEXT NOT NULL, revision INTEGER NOT NULL,
                next_at REAL NOT NULL, lease TEXT, data TEXT NOT NULL);
        ''')
        history.schema(self.db)
        self.create('first')
        self.db.commit()

    def create(self, job):
        self.db.execute('INSERT INTO engineering_jobs VALUES(?, ?, 0, 0, NULL, ?)',
                        (job, 'PLAN', json.dumps({'id': job, 'detail': 'São Miguel'}, ensure_ascii=False)))

    def append(self, job='first'):
        self.db.execute('UPDATE engineering_jobs SET revision=revision+1 WHERE id=?', (job,))

    def usage(self, job='first'):
        return self.db.execute('SELECT records,bytes FROM engineering_state_history_usage WHERE job_id=?',
                               (job,)).fetchone()

    def assert_accounted(self, job='first'):
        actual = self.db.execute('SELECT COUNT(*),SUM(LENGTH(CAST(data AS BLOB))) '
                                 'FROM engineering_state_history WHERE job_id=?', (job,)).fetchone()
        self.assertEqual(actual, self.usage(job))

    def test_steady_state_does_not_recount_the_complete_journal_on_every_write(self):
        self.create('other')
        for _ in range(1000):
            self.append('other')
            self.append()
        traces = []
        self.db.set_trace_callback(traces.append)
        # A scan of either thousand-row history exceeds this VM instruction budget.
        self.db.set_progress_handler(lambda: 1, 5000)
        try:
            history.schema(self.db)
            self.append()
        finally:
            self.db.set_progress_handler(None, 0)
            self.db.set_trace_callback(None)
        self.assertFalse(any('GROUP BY job_id' in sql or 'DROP TRIGGER' in sql for sql in traces))
        self.assertEqual(1002, self.usage()[0])
        self.assertEqual(1001, self.usage('other')[0])
        self.assert_accounted()
        self.assert_accounted('other')

    def test_old_trigger_is_upgraded_once_and_stale_usage_is_rebuilt(self):
        self.append()
        self.db.execute('DROP TRIGGER engineering_state_history_update')
        self.db.execute('CREATE TRIGGER engineering_state_history_update AFTER UPDATE ON engineering_jobs BEGIN SELECT 1; END')
        self.db.execute('UPDATE engineering_state_history_usage SET records=1,bytes=0')
        history.schema(self.db)
        self.assert_accounted()
        self.append()
        self.assertEqual(3, self.usage()[0])
        self.assert_accounted()
        self.assertTrue(history.reconstruct(self.db, 'first')['reconstruction']['history_complete'])

    def test_rollback_and_compaction_preserve_exact_utf8_usage_and_incomplete_baseline(self):
        expected = self.usage()
        self.append()
        self.db.rollback()
        self.assertEqual(expected, self.usage())
        self.append()
        history.compact_to_baseline(self.db, 'first')
        self.append()
        self.assert_accounted()
        self.assertEqual([(0, 0), (1, 0)], self.db.execute(
            'SELECT sequence,complete_history FROM engineering_state_history ORDER BY sequence').fetchall())
        self.assertFalse(history.reconstruct(self.db, 'first')['reconstruction']['history_complete'])

    def test_missing_or_inconsistent_counter_cannot_silently_skip_a_transition(self):
        for corrupt in ('DELETE FROM engineering_state_history_usage',
                        'UPDATE engineering_state_history_usage SET records=3',
                        'UPDATE engineering_state_history_usage SET bytes=-1'):
            self.db.execute(corrupt)
            with self.assertRaisesRegex(sqlite3.IntegrityError, 'accounting'):
                self.append()
            self.db.rollback()
            self.assert_accounted()
            self.assertEqual(0, self.db.execute('SELECT revision FROM engineering_jobs').fetchone()[0])

    def test_exact_record_and_byte_limits_reject_the_next_transition_atomically(self):
        for name, limit in [('MAX_TRANSITIONS_PER_JOB', 2), ('MAX_RETAINED_BYTES_PER_JOB', self.usage()[1] * 2)]:
            with patch.object(history, name, limit):
                history.schema(self.db)
                self.append()
                with self.assertRaisesRegex(sqlite3.IntegrityError, 'capacity'):
                    self.append()
                self.assertEqual(2, self.usage()[0])
                self.assert_accounted()
                self.db.rollback()
