"""Competing readers and writers of one durable Gateway operation journal."""
from concurrent.futures import ThreadPoolExecutor
import copy
import json
import threading
import unittest

import test_gateway_v14_engineering as fixture
from v14.engineering import EngineeringStore, record_verified_mutation_reconciliation
from v14.engineering_operations import EngineeringOperations, publication_targets
from v14.execution_binding import ExecutionBindingError


class PublicationOwnershipTests(unittest.TestCase):
    setUp = fixture.DurableEngineeringTests.setUp
    tearDown = fixture.DurableEngineeringTests.tearDown

    def prepare(self, name, branch='feature/job', create=False):
        job = self.store.create('owner', dict(self.request, request_id=name, branch=branch))
        for _ in range(4):
            self.service.tick(job['id'])
        job, _, _ = self.store.claim(job['id'])
        job['data']['execution_integrity'] = 'VERIFIED'
        root = '/repos/owner/repo/git/refs'
        if create:
            intent = self.service.operations.prepare(job, 'POST', root, {'ref': 'refs/heads/' + branch, 'sha': 'b' * 40})
        else:
            intent = self.service.operations.prepare(job, 'PATCH', root + '/heads/' + branch.replace('/', '%2F'),
                                                     {'sha': 'b' * 40, 'force': False})
        return job, intent

    def test_operation_saves_keep_real_dispatch_and_uncertainty_diagnostics(self):
        import hashlib
        import io
        from pathlib import Path
        import zipfile
        from v14.debug import DebugLogStore, execution_diagnostic_context

        job, record = self.prepare('diagnostic-operation')
        debug = DebugLogStore(Path(self.temp.name) / 'operation-debug.jsonl', True, lambda: self.time)
        self.runtime.gateway_debug = debug
        capture = {'schema_version': 2, 'session_id': 'a' * 32,
                   'capture_started_at_utc': int(self.time * 1000),
                   'principal_digest': hashlib.sha256(b'owner').hexdigest(),
                   'trace_id': '1' * 32, 'parent_span_id': '2' * 16}
        try:
            with execution_diagnostic_context(capture, self.runtime, 'owner', lambda: True):
                self.service.operations.dispatch(job, record)
                self.service.operations.failed(job, record, TimeoutError('acknowledgement lost'))
            debug.flush()
            with zipfile.ZipFile(io.BytesIO(debug.export_session('owner', 'a' * 32))) as archive:
                rows = [json.loads(line) for line in archive.read('events.jsonl').splitlines()]
            self.assertEqual(['dispatched', 'unknown'], [row['dispatch_state'] for row in rows])
            self.assertEqual(['NONE', 'DISPATCH_UNCERTAIN'], [row['error_code'] for row in rows])
            self.assertEqual([record['operation_id']] * 2, [row['operation_id'] for row in rows])
            self.assertEqual([job['id']] * 2, [row['job_id'] for row in rows])
            self.assertEqual(['operation_dispatch'] * 2, [row['stage'] for row in rows])
            self.assertEqual(['tool'] * 2, [row['category'] for row in rows])
            self.assertEqual(['1' * 32] * 2, [row['trace_id'] for row in rows])
            self.assertEqual('UNKNOWN_OUTCOME', self.service.operations.page(job)['operations'][0]['state'])
            self.assertEqual(record, job['data']['latest_operation'])
        finally:
            debug.stop()

    def test_concurrent_creation_and_update_get_one_dispatch_across_store_connections(self):
        pairs = [self.prepare('writer-one'), self.prepare('writer-two', create=True)]
        barrier = threading.Barrier(2)
        def dispatch(pair):
            job, record = pair
            # Separate writer locks and DB connections. Only SQLite serializes
            # the two jobs' publication admissions.
            service = copy.copy(self.service)
            runtime = copy.copy(self.runtime)
            runtime.durable_job_lock = threading.RLock()
            service.store = EngineeringStore(runtime, lambda: self.time)
            operations = EngineeringOperations(service)
            barrier.wait(timeout=15)
            try:
                operations.dispatch(job, record)
                return True
            except ExecutionBindingError as error:
                self.assertEqual('EXECUTION_PUBLICATION_PENDING', error.code)
                self.assertFalse(error.dispatched)
                self.assertFalse(record['dispatched'])
                return False
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertEqual(1, sum(pool.map(dispatch, pairs)))
        winner, = [pair for pair in pairs if pair[1]['dispatched']]
        waiting, = [pair for pair in pairs if not pair[1]['dispatched']]
        self.assertEqual('PREPARED', self.service.operations.page(waiting[0])['operations'][0]['state'])
        self.service.operations.finish(*winner, {'sha': 'b' * 40}, 200)
        self.service.operations.dispatch(*waiting)
        self.assertTrue(waiting[1]['dispatched'])

    def test_unknown_outcome_survives_reopen_until_durable_bound_reconciliation(self):
        first, op = self.prepare('original')
        second, pending = self.prepare('successor')
        self.service.operations.dispatch(first, op)
        self.service.operations.failed(first, op, TimeoutError('lost acknowledgement'))
        operations = EngineeringOperations(self.service)
        def blocked():
            with self.assertRaises(ExecutionBindingError) as error:
                operations.dispatch(second, pending)
            self.assertEqual('EXECUTION_PUBLICATION_PENDING', error.exception.code)
            self.assertFalse(pending['dispatched'])
        blocked()
        result = {'head_sha': 'b' * 40}
        matched = operations.reconciliation_operation(first, 'COMMIT', result)
        self.assertEqual(op, matched)
        proof = record_verified_mutation_reconciliation(
            first, 'COMMIT', result, operation=matched,
            result_ref=self.service.artifacts.put_json(first, result, 'operation-reconciliation'))
        blocked()
        def save(proof):
            def persist(db):
                data = json.loads(db.execute('SELECT data FROM engineering_jobs WHERE id=?', (first['id'],)).fetchone()[0])
                data['data']['mutation_reconciliations'] = [proof]
                db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(data), first['id']))
            self.store.tx(persist)
        save(dict(proof, request_ref_sha256='0' * 64))
        blocked()
        save(proof)
        operations.dispatch(second, pending)
        self.assertTrue(pending['dispatched'])

    def test_independent_branch_and_immutable_git_preparation_do_not_contend(self):
        first = self.prepare('first')
        alternate = self.prepare('alternate', branch='feature/other')
        sibling, pending = self.prepare('sibling')
        operations = self.service.operations
        operations.dispatch(*first)
        operations.dispatch(*alternate)
        tree = operations.prepare(sibling, 'POST', '/repos/owner/repo/git/trees', {'tree': []})
        operations.dispatch(sibling, tree)
        self.assertTrue(tree['dispatched'])
        operations.finish(*first, {'error': 'rejected'}, 422)
        operations.dispatch(sibling, pending)
        self.assertTrue(pending['dispatched'])

    def test_publication_scope_uses_host_repository_and_case_sensitive_branch_with_merge_base(self):
        request = self.request
        prefix = '/repos/owner/repo'
        def selected(request, method, path):
            return publication_targets(request, method, prefix + path if path != '/graphql' else path)
        refs = selected(request, 'POST', '/git/refs')
        self.assertTrue(refs)
        for method, path in [('PATCH', '/git/refs/heads/feature%2Fjob'), ('POST', '/pulls'), ('POST', '/graphql')]:
            self.assertEqual(refs, selected(dict(request, repository='OWNER/REPO'), method, path))
        self.assertTrue(refs.isdisjoint(selected(dict(request, branch='Feature/job'), 'POST', '/pulls')))
        self.assertTrue(refs.isdisjoint(selected(dict(request, github_host='git.example.invalid'), 'POST', '/pulls')))
        merge = selected(request, 'PUT', '/pulls/7/merge')
        self.assertEqual(refs | selected(dict(request, branch='main'), 'POST', '/git/refs'), merge)

    def test_merge_approval_expiring_after_preparation_cannot_dispatch(self):
        job = fixture.DurableEngineeringTests.ready(self)
        self.service.approve(job['id'], 'owner', job['revision'], 7, 'a' * 40)
        job, _, _ = self.store.claim(job['id'])
        job['data']['execution_integrity'] = 'VERIFIED'
        intent = self.service.operations.prepare(job, 'POST', '/graphql', {'query': 'mutation { fixture }'})
        self.assertTrue(intent['queue_submission'])
        self.assertIn(('github.com', 'owner/repo', 'main'),
                      publication_targets(self.request, 'POST', '/graphql', queued=True))
        self.time = job['approval']['expires_at']
        with self.assertRaises(ExecutionBindingError) as error:
            self.service.operations.dispatch(job, intent)
        self.assertEqual('MERGE_APPROVAL_CHANGED', error.exception.code)
        self.assertFalse(intent['dispatched'])

    def test_process_recovery_cannot_free_a_branch_until_exact_observation_is_checkpointed(self):
        from v14.engineering import EngineeringService

        self.backend.physical_operation_journal = True
        first, operation = self.prepare('before-restart')
        self.service.operations.dispatch(first, operation)
        self.store.recover()
        restored = EngineeringService(self.store, self.backend)
        restored.capabilities._probe = self.service.capabilities._probe
        self.service = restored
        contender, record = self.prepare('after-restart')
        with self.assertRaises(ExecutionBindingError) as blocked:
            restored.operations.dispatch(contender, record)
        self.assertEqual('EXECUTION_PUBLICATION_PENDING', blocked.exception.code)
        self.assertFalse(record['dispatched'])
        self.backend.recovered = {'head_sha': 'b' * 40}
        restored.tick(first['id'])
        saved = self.store.get(first['id'])
        self.assertEqual('OPEN_PR', saved['state'])
        self.assertEqual(operation['operation_id'], saved['data']['mutation_reconciliations'][0]['operation_id'])
        # Exercise admission alone. The remote ref precondition is still
        # independently enforced by the GitHub backend on a real publication.
        restored.operations.dispatch(contender, record)
        self.assertTrue(record['dispatched'])
