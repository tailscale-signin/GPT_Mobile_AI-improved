"""Real SQLite migration and compatibility checks; no provider or model fixtures."""
from contextlib import closing
import json
import sqlite3
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.jobs import upgrade_legacy_journal
from v14.journal import JOURNAL_TABLES, schema_version


class JournalCompatibilityTests(unittest.TestCase):
    def legacy(self, db):
        db.execute('CREATE TABLE gateway_jobs (job_id TEXT PRIMARY KEY, public_json TEXT NOT NULL, '
                   'result_json TEXT, status TEXT, updated_at REAL)')
        db.execute('CREATE TABLE gateway_events (job_id TEXT NOT NULL, sequence INTEGER NOT NULL, '
                   'event_json TEXT NOT NULL, PRIMARY KEY(job_id,sequence))')
        db.execute('INSERT INTO gateway_jobs VALUES(?,?,?,?,?)',
                   ('saved', '{"created_at":12.5,"finished_at":14,"secret":"retained"}',
                    '{"answer":"original"}', 'completed', 15))
        db.execute('INSERT INTO gateway_events VALUES(?,?,?)', ('saved', 1, '{"created_at":13}'))
        db.commit()

    def state(self, db):
        return tuple(db.iterdump())

    def test_fresh_journal_publishes_both_core_tables_and_version_in_one_transaction(self):
        with closing(sqlite3.connect(':memory:')) as db:
            upgrade_legacy_journal(db)
            self.assertEqual(1, schema_version(db))
            for name in JOURNAL_TABLES:
                self.assertTrue(db.execute('SELECT 1 FROM sqlite_master WHERE name=?', (name,)).fetchone())
            original = self.state(db)
            upgrade_legacy_journal(db)
            self.assertEqual(original, self.state(db))

    def test_legacy_migration_preserves_payload_additive_columns_and_indices(self):
        with closing(sqlite3.connect(':memory:')) as db:
            self.legacy(db)
            db.execute('ALTER TABLE gateway_jobs ADD COLUMN extension TEXT NOT NULL DEFAULT \'saved-default\'')
            db.execute('CREATE INDEX fixture_extension ON gateway_jobs(extension)')
            db.commit()
            original = db.execute('SELECT public_json,result_json,extension FROM gateway_jobs').fetchone()
            event = db.execute('SELECT event_json FROM gateway_events').fetchone()[0]
            upgrade_legacy_journal(db)
            self.assertEqual(original, db.execute('SELECT public_json,result_json,extension FROM gateway_jobs').fetchone())
            self.assertEqual((12.5, 14), db.execute('SELECT created_at,finished_at FROM gateway_jobs').fetchone())
            self.assertEqual((event, 13), db.execute('SELECT event_json,created_at FROM gateway_events').fetchone())
            db.execute('INSERT INTO gateway_jobs(job_id,public_json) VALUES(?,?)', ('new', '{}'))
            self.assertEqual('saved-default', db.execute('SELECT extension FROM gateway_jobs WHERE job_id=?', ('new',)).fetchone()[0])
            self.assertIn('fixture_extension', {row[1] for row in db.execute('PRAGMA index_list(gateway_jobs)')})

    def test_identity_type_missing_table_and_extra_required_fields_fail_before_recovery(self):
        declarations = [
            'CREATE TABLE gateway_jobs (job_id TEXT, public_json TEXT, result_json TEXT, status TEXT, '
            'created_at REAL, updated_at REAL, finished_at REAL)',
            'CREATE TABLE gateway_jobs (job_id TEXT PRIMARY KEY, public_json BLOB, result_json TEXT, status TEXT, '
            'created_at REAL, updated_at REAL, finished_at REAL)',
            JOURNAL_TABLES['gateway_jobs']['create'][:-1] + ', extension TEXT NOT NULL)',
            JOURNAL_TABLES['gateway_jobs']['create'][:-1] + ', extension TEXT NOT NULL DEFAULT NULL)',
            'CREATE VIEW gateway_jobs AS SELECT 1 AS job_id',
            None,
        ]
        for declaration in declarations:
            with self.subTest(declaration=declaration), closing(sqlite3.connect(':memory:')) as db:
                if declaration:
                    db.execute(declaration)
                db.execute(JOURNAL_TABLES['gateway_events']['create'])
                db.execute('CREATE TABLE gateway_schema(id INTEGER PRIMARY KEY,version INTEGER)')
                db.execute('INSERT INTO gateway_schema VALUES(1,1)')
                db.commit()
                before = self.state(db)
                with self.assertRaises(ValueError):
                    upgrade_legacy_journal(db)
                self.assertEqual(before, self.state(db))

    def test_unknown_or_ambiguous_version_never_rewrites_the_journal(self):
        for rows in ([(1, 2)], [(1, 1), (2, 1)], [(2, 1)], []):
            with self.subTest(rows=rows), closing(sqlite3.connect(':memory:')) as db:
                self.legacy(db)
                db.execute('CREATE TABLE gateway_schema(id INTEGER PRIMARY KEY,version INTEGER)')
                db.executemany('INSERT INTO gateway_schema VALUES(?,?)', rows)
                db.commit()
                before = self.state(db)
                with self.assertRaises(ValueError):
                    upgrade_legacy_journal(db)
                self.assertEqual(before, self.state(db))

    def test_later_incompatible_table_rolls_back_prior_table_migration(self):
        with closing(sqlite3.connect(':memory:')) as db:
            self.legacy(db)
            db.execute('ALTER TABLE gateway_events RENAME COLUMN sequence TO unknown_key')
            before = self.state(db)
            with self.assertRaises(ValueError):
                upgrade_legacy_journal(db)
            self.assertEqual(before, self.state(db))
            self.assertEqual(0, schema_version(db))

    def test_timestamp_failure_rolls_back_added_columns_and_version(self):
        with closing(sqlite3.connect(':memory:')) as db:
            self.legacy(db)
            db.execute("CREATE TRIGGER refuse_migration BEFORE UPDATE ON gateway_events "
                       "BEGIN SELECT RAISE(ABORT,'injected checkpoint failure'); END")
            before = self.state(db)
            with self.assertRaises(sqlite3.IntegrityError):
                upgrade_legacy_journal(db)
            self.assertEqual(before, self.state(db))
            self.assertEqual(0, schema_version(db))

    def test_timestamp_projection_rejects_boolean_nonfinite_missing_and_damaged_payloads(self):
        values = ['{"created_at":true}', '{"created_at":false}', '{"created_at":"12"}',
                  '{"created_at":1e999}', '{"created_at":null}', '{}', '[]', '{broken']
        with closing(sqlite3.connect(':memory:')) as db:
            self.legacy(db)
            for index, payload in enumerate(values):
                db.execute('INSERT INTO gateway_events VALUES(?,?,?)', ('saved', index + 2, payload))
            db.commit()
            upgrade_legacy_journal(db)
            rows = db.execute('SELECT event_json,created_at FROM gateway_events WHERE sequence>1 ORDER BY sequence').fetchall()
            self.assertEqual([(value, None) for value in values], rows)

    def test_large_legacy_history_migrates_scalar_pages_without_loading_saved_json(self):
        observed = []

        class ObservedCursor(sqlite3.Cursor):
            def fetchmany(self, size=None):
                rows = super().fetchmany(size)
                if self.description and self.description[0][0] == 'job_id':
                    observed.append((size, len(rows), max((sum(len(str(value)) for value in row) for row in rows), default=0)))
                return rows

            def fetchall(self):
                if self.description and self.description[0][0] == 'job_id':
                    raise AssertionError('Migration attempted to load unbounded history')
                return super().fetchall()

        class ObservedConnection(sqlite3.Connection):
            def execute(self, sql, parameters=()):
                return self.cursor(factory=ObservedCursor).execute(sql, parameters)

        with closing(sqlite3.connect(':memory:', factory=ObservedConnection)) as db:
            self.legacy(db)
            payload = json.dumps({'created_at': 12, 'finished_at': 15, 'private': 'x' * 4096})
            db.executemany('INSERT INTO gateway_jobs VALUES(?,?,?,?,?)',
                           ((f'job-{i}', payload, None, 'completed', 15) for i in range(1300)))
            db.commit()
            upgrade_legacy_journal(db)
            self.assertEqual(1300, db.execute('SELECT COUNT(*) FROM gateway_jobs WHERE created_at=12 AND finished_at=15').fetchone()[0])
            self.assertGreater(len(observed), 5)
            self.assertTrue(all(size == 256 and count <= 256 and maximum < 80 for size, count, maximum in observed))


if __name__ == '__main__':
    unittest.main()
