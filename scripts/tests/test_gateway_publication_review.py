import sqlite3
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import reconcile_gateway_publication as review


class LocalPublicationReviewTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.execute('CREATE TABLE engineering_phone_publications(attempt TEXT PRIMARY KEY,scope TEXT,started_ms INTEGER,outcome INTEGER)')
        self.db.executemany('INSERT INTO engineering_phone_publications VALUES(?,?,?,NULL)',
                            [('a' * 64, 'one', 1), ('b' * 64, 'two', 2)])
        self.db.commit()

    def test_decision_retires_only_the_exact_reviewed_hold_and_never_a_second_attempt(self):
        row = review.inspect(self.db, 'one')
        review.close_reviewed(self.db, 'one', row, 'f' * 64, 'applied')
        self.assertIsNone(review.inspect(self.db, 'one'))
        self.assertIsNotNone(review.inspect(self.db, 'two'))
        with self.assertRaises(ValueError):
            review.close_reviewed(self.db, 'one', row, 'f' * 64, 'absent')
        self.assertEqual([('applied',)], self.db.execute('SELECT decision FROM engineering_phone_reviews').fetchall())

    def test_late_or_unknown_review_keeps_the_hold(self):
        row = review.inspect(self.db, 'one')
        for change in ({'attempt': 'c' * 64}, {'started_ms': 9}):
            with self.assertRaises(ValueError):
                review.close_reviewed(self.db, 'one', dict(row, **change), 'f' * 64, 'absent')
        with self.assertRaises(ValueError):
            review.close_reviewed(self.db, 'one', row, 'f' * 64, 'unknown')
        self.assertEqual(row, review.inspect(self.db, 'one'))
