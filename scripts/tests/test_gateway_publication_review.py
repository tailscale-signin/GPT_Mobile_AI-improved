import sqlite3
import subprocess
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

    def test_review_import_keeps_server_dependencies_out_of_the_lean_stage(self):
        command = '''import hashlib
import sys
sys.path.insert(0, sys.argv[1])
import reconcile_gateway_publication as review
expected = hashlib.sha256(b'github-publication-v1|github.com|owner/repo').hexdigest()
assert review.publication_scope('GITHUB.COM', 'Owner/REPO') == expected
assert not {'fastapi', 'requests', 'v14.debug'} & sys.modules.keys()
'''
        result = subprocess.run([sys.executable, '-I', '-S', '-c', command,
                                 str(Path(review.__file__).parent)], capture_output=True, text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_missing_runtime_dependency_fails_before_mutation_or_job_projection(self):
        command = '''import sys
from types import SimpleNamespace
sys.path.insert(0, sys.argv[1])
from v14.engineering_operations import EngineeringOperations
transactions = []
store = SimpleNamespace(tx=lambda write: transactions.append(write))
operation = EngineeringOperations(SimpleNamespace(store=store))
job = {'data': {'retained': 'original'}}
try:
    operation.save(job, {})
except ModuleNotFoundError as error:
    assert error.name == 'fastapi', error
else:
    raise AssertionError('Runtime save proceeded without its diagnostic dependency')
assert transactions == []
assert job == {'data': {'retained': 'original'}}
'''
        gateway = Path(review.__file__).resolve().parents[1] / 'gateway'
        result = subprocess.run([sys.executable, '-I', '-S', '-c', command, str(gateway)],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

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
