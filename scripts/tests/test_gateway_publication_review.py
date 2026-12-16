import sqlite3
import subprocess
import sys
import time
import unittest
from unittest import mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import reconcile_gateway_publication as review
from validation import qualify_gateway_branch_policy as policy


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


class BranchPolicyRevisionTests(unittest.TestCase):
    class PolicyUnavailable(ValueError):
        pass

    class Backend:
        def __init__(self, revisions):
            self.revisions = iter(revisions)
            self.reads = 0

        def root(self, job):
            return '/repos/fixture'

        def api(self, path, *, job, read_only):
            assert read_only is True
            self.reads += 1
            head, base, node = next(self.revisions)
            self.record_evidence(job, dict(method='GET', path=path, status=200))
            repo = {'full_name': policy.REPOSITORY}
            return dict(number=policy.PULL, draft=True, state='open', node_id=node,
                        head=dict(repo=repo, ref=policy.BRANCH, sha=head * 40),
                        base=dict(repo=repo, ref='main', sha=base * 40))

    def run_observation(self, revisions, gate=None, max_attempts=3, deadline=None):
        backend = self.Backend(revisions)
        job = {'data': {}, 'deadline': time.time() + 60 if deadline is None else deadline}
        return policy.observe_stable_draft(backend, job, gate or self.withhold,
                                           self.PolicyUnavailable, max_attempts)

    def withhold(self, backend, job, subject):
        self.assertEqual(subject['head_sha'], job['data']['head_sha'])
        for method, path, status in [('POST', '/graphql', 200),
                                     ('GET', backend.root(job) + '/branches/main/protection', 403),
                                     ('GET', backend.root(job) + '/rules/branches/main', 200)]:
            backend.record_evidence(job, dict(method=method, path=path, status=status))
        raise self.PolicyUnavailable()

    def test_changed_head_discards_prior_attempt_and_requalifies_stable_revision(self):
        before, checks, classic, active, graphql = self.run_observation(
            [('a', 'b', 'node'), ('c', 'b', 'node'), ('c', 'b', 'node'), ('c', 'b', 'node')])
        self.assertEqual('c' * 40, before['head_sha'])
        self.assertTrue(all(checks.values()))
        self.assertEqual(([403], [200], [200]), (classic, active, graphql))

    def test_continuous_churn_exhausts_bound_and_changed_identity_fails(self):
        with self.assertRaisesRegex(ValueError, 'No stable live draft'):
            self.run_observation([('a', 'b', 'node'), ('c', 'b', 'node')] * 3)
        with self.assertRaisesRegex(ValueError, 'identity changed'):
            self.run_observation([('a', 'b', 'node'), ('c', 'b', 'different')])
        with self.assertRaisesRegex(ValueError, 'No stable live draft'):
            self.run_observation([], deadline=time.time() - 1)

    def test_deadline_expiring_between_observations_prevents_new_reads(self):
        for clock in ([0, 10], [0, 0, 10], [0, 0, 0, 10]):
            with self.subTest(clock=clock):
                backend = self.Backend([('a', 'b', 'node')] * 2)
                gate = mock.Mock(side_effect=self.withhold)
                job = {'data': {}, 'deadline': 10}
                with mock.patch.object(policy.time, 'time', side_effect=clock):
                    with self.assertRaisesRegex(ValueError, 'No stable live draft'):
                        policy.observe_stable_draft(backend, job, gate, self.PolicyUnavailable)
                self.assertEqual(2 if len(clock) == 4 else 1, backend.reads)
                self.assertEqual(0 if len(clock) == 2 else 1, gate.call_count)

    def test_only_proven_revision_errors_can_retry(self):
        def gate(backend, job, subject):
            if subject['head_sha'] == 'a' * 40:
                raise ValueError('PR changed during inspection')
            self.withhold(backend, job, subject)
        before, *_ = self.run_observation(
            [('a', 'b', 'node'), ('c', 'b', 'node'), ('c', 'b', 'node'), ('c', 'b', 'node')], gate)
        self.assertEqual('c' * 40, before['head_sha'])
        with self.assertRaisesRegex(ValueError, 'PR changed during inspection'):
            self.run_observation([('a', 'b', 'node')] * 2, gate)
        def unrelated(*args):
            raise ValueError('Unrecognized CI aggregate state')
        with self.assertRaisesRegex(ValueError, 'Unrecognized CI'):
            self.run_observation([('a', 'b', 'node'), ('c', 'b', 'node')], unrelated)

    def test_mutations_and_incomplete_observations_cannot_pass(self):
        def unsafe(backend, job, subject):
            backend.record_evidence(job, dict(method='PATCH', path='/pulls/2651', status=200))
            self.withhold(backend, job, subject)
        with self.assertRaisesRegex(ValueError, 'non-observation'):
            self.run_observation([('a', 'b', 'node'), ('c', 'b', 'node')], unsafe)
        def incomplete(*args):
            raise self.PolicyUnavailable()
        with self.assertRaisesRegex(ValueError, 'Incomplete policy qualification'):
            self.run_observation([('a', 'b', 'node')] * 2, incomplete)
        with self.assertRaisesRegex(ValueError, 'did not withhold'):
            self.run_observation([('a', 'b', 'node')], lambda *args: None)
