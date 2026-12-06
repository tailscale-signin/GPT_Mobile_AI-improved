import contextvars
import copy
import sqlite3
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.batch import BatchExecutor, BatchJournal, BatchTransportWait, deferred_read, retry_delay, transport_deferred_receipt, validate_plan


def node(i, dependencies=()):
    return {'id': str(i), 'tool': 'github_get_file_contents', 'arguments': {'path': str(i)}, 'depends_on': list(dependencies)}


class IntelligentBatchTests(unittest.TestCase):
    def test_reads_overlap_and_dependencies_wait_with_stable_receipts(self):
        barrier = threading.Barrier(3)
        finished, lock = set(), threading.Lock()
        def invoke(call):
            if call['id'] in {'a', 'b', 'c'}:
                barrier.wait(2)
            else:
                self.assertTrue({'a', 'b'} <= finished)
            with lock:
                finished.add(call['id'])
            return {'value': call['id']}
        progress = []
        result = BatchExecutor().execute([node('a'), node('b'), node('c'), node('d', ['a', 'b'])], invoke, progress=progress.append)
        self.assertEqual({'a', 'b', 'c', 'd'}, set(result))
        self.assertEqual(4, progress[-1]['progress'])
        self.assertEqual(0, progress[-1]['active'])

    def test_failed_dependency_is_not_dispatched_and_other_reads_finish(self):
        calls = []
        result = BatchExecutor().execute([node('a'), node('b', ['a']), node('c')],
            lambda call: calls.append(call['id']) or ({'isError': True} if call['id'] == 'a' else {'ok': True}))
        self.assertEqual({'a', 'c'}, set(calls))
        self.assertEqual('DEPENDENCY_FAILED', result['b']['error']['code'])
        self.assertFalse(result['b']['dispatched'])

    def test_duplicate_reads_coalesce_and_completed_receipts_resume(self):
        calls = []
        a, b = node('a'), node('b')
        b['arguments'] = a['arguments']
        first = BatchExecutor().execute([a, b], lambda call: calls.append(call) or {'ok': True})
        self.assertEqual(1, len(calls))
        resumed = BatchExecutor().execute([a, b], lambda call: self.fail('completed reads must not repeat'), receipts=first)
        self.assertEqual(first, resumed)

    def test_context_identity_reaches_every_worker(self):
        principal = contextvars.ContextVar('batch_test_principal')
        marker = principal.set('owner')
        try:
            result = BatchExecutor().execute([node('a'), node('b')], lambda call: {'owner': principal.get()})
            self.assertTrue(all(value['owner'] == 'owner' for value in result.values()))
        finally:
            principal.reset(marker)

    def test_transient_read_retries_are_bounded_and_permission_errors_do_not_retry(self):
        attempts = []
        def read(call):
            attempts.append(1)
            if len(attempts) < 3:
                raise TimeoutError()
            return {'ok': True}
        with patch('v14.batch.retry_delay', return_value=0):
            self.assertEqual({'ok': True}, BatchExecutor().execute([node('a')], read)['a'])
        self.assertEqual(3, len(attempts))
        self.assertIsNone(retry_delay(PermissionError(), 0))
        error = Exception()
        error.response = SimpleNamespace(status_code=403, headers={})
        self.assertIsNone(retry_delay(error, 0))

    def test_transport_deferral_retries_only_unresolved_reads_after_restart(self):
        import requests
        calls = []
        nodes = [node('good'), node('slow'), node('dependent', ['slow'])]
        def invoke(call):
            calls.append(call['id'])
            if call['id'] == 'slow':
                response = requests.Response()
                response.status_code = 503
                response.headers['Retry-After'] = '600'
                raise requests.HTTPError(response=response)
            return {'ok': True}
        first = BatchExecutor().execute(nodes, invoke, defer_transient_reads=True)
        self.assertEqual({'good', 'slow'}, set(first))
        self.assertEqual(1, calls.count('slow'))
        self.assertTrue(deferred_read(first['slow']))
        self.assertEqual(503, first['slow']['error']['http_status'])
        self.assertGreaterEqual(first['slow']['error']['retry_at'], time.time() + 590)
        self.assertNotIn('dependent', calls)
        before = list(calls)
        again = BatchExecutor().execute(nodes, invoke, receipts=first, defer_transient_reads=True)
        self.assertEqual(before, calls)
        self.assertEqual(first, again)
        retained = copy.deepcopy(first)
        retained['slow']['error']['retry_at'] = 0
        final = BatchExecutor().execute(nodes, lambda call: calls.append(call['id']) or {'ok': True},
                                        receipts=retained, defer_transient_reads=True)
        self.assertEqual({'good', 'slow', 'dependent'}, set(final))
        self.assertEqual(1, calls.count('good'))
        self.assertEqual(2, calls.count('slow'))
        self.assertEqual(1, calls.count('dependent'))

    def test_transport_deferral_never_forges_status_or_retries_security_denials(self):
        import requests
        failure = transport_deferred_receipt(requests.Timeout(), 2)
        self.assertTrue(deferred_read(failure))
        self.assertNotIn('http_status', failure['error'])
        self.assertNotIn('dispatched', failure)
        for error in (PermissionError(), requests.exceptions.SSLError(), requests.exceptions.ProxyError()):
            self.assertIsNone(transport_deferred_receipt(error, 2))
        for status in (401, 403, 404, 422, 429):
            response = requests.Response()
            response.status_code = status
            self.assertIsNone(transport_deferred_receipt(requests.HTTPError(response=response), 2))
        response = requests.Response()
        response.status_code = 503
        response.headers['Retry-After'] = 'not-a-deadline'
        self.assertIsNone(transport_deferred_receipt(requests.HTTPError(response=response), 2))

    def test_admission_cooldown_survives_batch_checkpoint_without_an_inline_retry(self):
        calls = []
        def read(call):
            calls.append(call['id'])
            wait = BatchTransportWait({}, 180)
            wait.dispatched = False
            raise wait
        with patch('v14.batch.time.time', return_value=1000):
            result = BatchExecutor().execute([node('a')], read, defer_transient_reads=True)['a']
        self.assertEqual(['a'], calls)
        self.assertFalse(result['dispatched'])
        self.assertEqual(1180, result['error']['retry_at'])
        self.assertNotIn('http_status', result['error'])

    def test_failure_reduces_adaptive_window_and_cancellation_stops_pending(self):
        cancellation, progress = threading.Event(), []
        def invoke(call):
            cancellation.set()
            return {'isError': True}
        with self.assertRaises(InterruptedError):
            BatchExecutor(1).execute([node(i) for i in range(10)], invoke, progress=progress.append, cancel_event=cancellation)
        self.assertLessEqual(progress[-1]['progress'], 1)

    def test_cancel_drains_every_completed_read_before_resuming(self):
        cancellation, checkpointed = threading.Event(), threading.Event()
        barrier = threading.Barrier(2)
        saved, calls = [], []
        def invoke(call):
            calls.append(call['id'])
            barrier.wait(2)
            if call['id'] == 'a':
                cancellation.set()
            else:
                self.assertTrue(checkpointed.wait(2))
            return {'value': call['id']}
        def checkpoint(results):
            saved.append(copy.deepcopy(results))
            if 'a' in results:
                checkpointed.set()
        plan = [node('a'), node('b'), node('c', ['a', 'b'])]
        executor = BatchExecutor(2)
        with self.assertRaises(InterruptedError):
            executor.execute(plan, invoke, checkpoint=checkpoint, cancel_event=cancellation)
        self.assertEqual({'a', 'b'}, set(calls))
        self.assertEqual({'a': {'value': 'a'}, 'b': {'value': 'b'}}, saved[-1])
        resumed_calls = []
        result = executor.execute(plan, lambda call: resumed_calls.append(call['id']) or {'value': call['id']}, receipts=saved[-1])
        self.assertEqual(['c'], resumed_calls)
        self.assertEqual({'a', 'b', 'c'}, set(result))

    def test_interrupted_worker_is_not_saved_as_failure_or_loses_peer_receipts(self):
        barrier = threading.Barrier(2)
        saved = []
        def invoke(call):
            barrier.wait(2)
            if call['id'] == 'a':
                raise InterruptedError('job stopped')
            return {'value': 'b'}
        plan = [node('a'), node('b'), node('c', ['a'])]
        with self.assertRaises(InterruptedError):
            BatchExecutor(2).execute(plan, invoke, checkpoint=lambda results: saved.append(copy.deepcopy(results)))
        self.assertEqual({'b': {'value': 'b'}}, saved[-1])
        calls = []
        result = BatchExecutor(2).execute(plan, lambda call: calls.append(call['id']) or {'ok': True}, receipts=saved[-1])
        self.assertEqual(['a', 'c'], calls)
        self.assertEqual({'a', 'b', 'c'}, set(result))

    def test_cancel_during_backoff_keeps_node_unfinished_without_replay(self):
        cancellation, calls, saved = threading.Event(), [], []
        def invoke(call):
            calls.append(call['id'])
            cancellation.set()
            raise TimeoutError('read transport interrupted')
        with patch('v14.batch.retry_delay', return_value=120):
            with self.assertRaises(InterruptedError):
                BatchExecutor(1).execute([node('a')], invoke, checkpoint=saved.append, cancel_event=cancellation)
        self.assertEqual(['a'], calls)
        self.assertEqual([], saved)

    def test_entire_graph_and_authorized_schema_are_validated_before_dispatch(self):
        schema = {'type': 'object', 'required': ['path'], 'properties': {'path': {'type': 'string'}}, 'additionalProperties': False}
        definitions = {'read': {'function': {'parameters': schema}}, 'write': {'function': {'parameters': schema}}}
        metadata = {'read': {'tool': 'get_file_contents'}, 'write': {'tool': 'push_files'}}
        valid = {'id': 'a', 'tool': 'read', 'arguments': {'path': 'a'}}
        self.assertEqual('a', validate_plan({'calls': [valid]}, definitions, metadata)[0]['id'])
        for calls in ([valid, valid], [dict(valid, tool='write')], [dict(valid, tool='client_read')],
                      [dict(valid, depends_on=['missing'])], [dict(valid, depends_on=['a'])],
                      [dict(valid, depends_on=['b']), dict(valid, id='b', depends_on=['a'])],
                      [dict(valid, arguments={'path': 3})]):
            with self.assertRaises(ValueError):
                validate_plan({'calls': calls}, definitions, metadata)

    def test_journal_reopens_after_restart_and_fences_owner_and_connection(self):
        with tempfile.TemporaryDirectory() as temp:
            runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(),
                                      _durable_connect=lambda: sqlite3.connect(Path(temp) / 'jobs.db'))
            journal = BatchJournal(runtime)
            self.assertEqual({}, journal.open('owner', 'job', 'batch', [node('a')], 'binding'))
            journal.save('owner', 'job', 'batch', {'a': {'value': 1}})
            resumed = BatchJournal(runtime).open('owner', 'job', 'batch', [node('a')], 'binding')
            self.assertEqual({'a': {'value': 1}}, resumed)
            self.assertEqual({}, journal.open('other', 'job', 'batch', [node('a')], 'binding'))
            with self.assertRaises(ValueError):
                journal.open('owner', 'job', 'batch', [node('a')], 'changed')
