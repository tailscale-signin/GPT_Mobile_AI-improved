"""Execute the production Room SELECTs with SQLite; Android/Room wiring is separate."""
import re
import sqlite3
from pathlib import Path
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
DAO = ROOT / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/GatewayJobDao.kt'


def query(method):
    matches = re.findall(r'@Query\("([^"\n]+)"\)\s+suspend fun ' + re.escape(method) + r'\(', DAO.read_text())
    if len(matches) != 1:
        raise AssertionError('Expected one production query for ' + method)
    return matches[0]


class GatewayActivityPagingTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.path = Path(self.temporary.name) / 'activity.db'
        self.db = sqlite3.connect(self.path)
        self.addCleanup(lambda: self.db.close())
        self.db.execute('CREATE TABLE gateway_engineering_events ('
                        'requestId TEXT NOT NULL, revision INTEGER NOT NULL, state TEXT NOT NULL, '
                        'message TEXT NOT NULL, createdAt REAL NOT NULL, PRIMARY KEY (requestId,revision))')
        self.insert('saved', range(501))
        self.insert('other', range(800))

    def insert(self, request, revisions):
        self.db.executemany('INSERT INTO gateway_engineering_events VALUES (?,?,?,?,?)',
                            ((request, revision, 'READ', 'retained event', float(revision)) for revision in revisions))
        self.db.commit()

    def page(self, before=None, limit=201):
        return self.db.execute(query('eventPage'), {'requestId': 'saved', 'beforeRevision': before, 'limit': limit}).fetchall()

    def test_keyset_cursor_survives_new_events_and_database_reopen(self):
        first = self.page()
        self.assertEqual(201, len(first))
        self.assertEqual(list(range(500, 299, -1)), [row[1] for row in first])
        cursor = first[199][1]
        self.insert('saved', range(501, 520))
        self.db.close()
        self.db = sqlite3.connect(self.path)
        second = self.page(cursor)
        self.assertEqual(list(range(300, 99, -1)), [row[1] for row in second])
        self.assertFalse(set(row[1] for row in first[:200]) & set(row[1] for row in second[:200]))
        last = self.page(second[199][1])
        self.assertEqual(list(range(100, -1, -1)), [row[1] for row in last])

    def test_unread_and_total_counts_do_not_depend_on_the_loaded_window(self):
        statement = query('eventCount')
        self.assertEqual(501, self.db.execute(statement, {'requestId': 'saved', 'afterRevision': -1}).fetchone()[0])
        self.assertEqual(50, self.db.execute(statement, {'requestId': 'saved', 'afterRevision': 450}).fetchone()[0])
        self.assertEqual(0, self.db.execute(statement, {'requestId': 'saved', 'afterRevision': 500}).fetchone()[0])
        self.assertEqual(501, len(self.db.execute(query('events'), {'requestId': 'saved'}).fetchall()))
        self.assertEqual([], self.page(0))

    def test_paging_never_mutates_or_crosses_the_original_task(self):
        before = self.db.execute('SELECT COUNT(*) FROM gateway_engineering_events').fetchone()[0]
        cursor = None
        seen = []
        while True:
            page = self.page(cursor)
            visible = page[:200]
            self.assertTrue(all(row[0] == 'saved' for row in visible))
            seen.extend(row[1] for row in visible)
            if len(page) <= 200:
                break
            cursor = visible[-1][1]
        self.assertEqual(list(range(500, -1, -1)), seen)
        self.assertEqual(before, self.db.execute('SELECT COUNT(*) FROM gateway_engineering_events').fetchone()[0])


if __name__ == '__main__':
    unittest.main()
