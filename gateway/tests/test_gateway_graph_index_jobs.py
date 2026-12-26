"""Persistent graph indexing runs independently of the observing client."""
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
import unittest
from types import SimpleNamespace
from unittest.mock import patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.engine import GraphStore
from v14.code_graph.index_jobs import GraphIndexJobs, GraphRequestObserver
from v14.code_graph.index_errors import IndexFailure
from v14.code_graph.service import validate
from v14.code_graph.sync_receipts import SynchronousGraphReceipts, owner_identity, public_owner_identity
from v14.engineering import EngineeringStore
from v14.engineering_crypto import EngineeringCipher
from v14.engineering_memory import EngineeringMemory
from v14.github_api_governor import GitHubApiRateWait


class GraphIndexRunnerBudgetTests(unittest.TestCase):
    def test_windows_graph_index_suite_keeps_a_finite_platform_specific_deadline(self):
        from check_gateway import suite_timeout
        name = 'test_gateway_graph_index_jobs.py'
        self.assertEqual(300, suite_timeout(name, platform='win32'))
        self.assertEqual(120, suite_timeout(name, platform='linux'))
        self.assertEqual(120, suite_timeout('test_gateway_graph_context.py', platform='win32'))
        self.assertEqual(480, suite_timeout('test_gateway_v14_engineering.py', platform='win32'))
        self.assertEqual(600, suite_timeout('test_gateway_diagnostic_stress.py', platform='win32'))


class IndexJobTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.database = Path(self.temp.name) / 'jobs.db'
        self.clock = 1000.0
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
                                  durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(self.database),
                                  gateway_draining=False, gateway_service=SimpleNamespace(lock=threading.RLock(), draining=False))
        self.storage = EngineeringStore(runtime)
        self.actor = 7
        self.authorized = True
        self.batches = 0
        self.seen_scopes = []
        self.service = SimpleNamespace(store=GraphStore(self.storage), public=False, authorized=lambda principal: self.authorized,
                                       authorize=self.authorize, execute=self.execute)
        self.jobs = GraphIndexJobs(self.service, now=lambda: self.clock)
        self.request = {'action': 'index', 'background': True, 'repository': 'private-owner/private-repository',
                        'branch': 'feature', 'commit_sha': 'a' * 40, 'request_id': 'request-1'}
        self.started = patch.object(self.jobs, 'start')
        self.started.start()

    def tearDown(self):
        self.started.stop()
        self.jobs.close()
        self.temp.cleanup()

    def authorize(self, principal, request):
        return f'{principal}-{self.actor}-{request["branch"]}', '/repository', request['commit_sha'], self.actor

    def execute(self, principal, request, *, expected_scope=None):
        self.seen_scopes.append(expected_scope)
        if expected_scope != self.authorize(principal, request)[0]:
            raise PermissionError('Changed scope')
        if request['action'] == 'index':
            self.batches += 1
        return {'graph': {'repository': request['repository'], 'branch': request['branch'],
                          'commit_sha': request['commit_sha'], 'processed_files': self.batches,
                          'expected_files': 2, 'file_statuses': {'indexed': self.batches},
                          'complete': self.batches == 2},
                'has_more': self.batches < 2, 'index_cursor': f'cursor-{self.batches}' if self.batches < 2 else None}

    def enqueue(self, **extra):
        return self.jobs.handle('principal', dict(self.request, **extra))

    def step(self):
        job = self.jobs._take()
        self.assertIsNotNone(job)
        self.jobs._step(job)
        return self.jobs.status('principal', self.request)

    def test_physical_request_receipts_are_encrypted_owner_bound_and_restart_safe(self):
        self.enqueue()
        claimed = self.jobs._take()
        observer = GraphRequestObserver(self.jobs, claimed)
        request_id = 'ghr_' + '1' * 32
        private_path = '/repos/private-owner/private-repository/git/blobs/' + 'b' * 40
        observer.started(request_id, method='GET', path=private_path, request_role='GRAPH_API',
                         preparation_ms=2, queue_wait_ms=3, dispatch_preparation_ms=4)
        observer.finished(request_id, status=200, success=True,
                          response_headers_ms=5, transport_and_decode_ms=6)

        page_request = dict(self.request, action='status', request_receipt_after=0, request_receipt_limit=1)
        page = self.jobs.status('principal', page_request)['physical_requests']
        self.assertEqual('github.graph-index-requests.v1', page['schema'])
        self.assertEqual(claimed['id'], page['graph_job_id'])
        self.assertEqual(request_id, page['requests'][0]['started']['physical_request_id'])
        self.assertEqual(private_path, page['requests'][0]['started']['path'])
        self.assertTrue(page['requests'][0]['finished']['success'])
        self.assertFalse(page['requests'][0]['completion_authority'])

        def raw(db):
            return db.execute('SELECT started,finished FROM code_graph_request_receipts WHERE request_id=?',
                              (request_id,)).fetchone()
        started, finished = self.storage.tx(raw)
        self.assertNotIn(private_path, started)
        self.assertNotIn('principal', started)
        self.assertNotIn(request_id, started)
        self.assertNotIn(request_id, finished)

        restored = GraphIndexJobs(self.service, now=lambda: self.clock)
        try:
            restored_page = restored.status('principal', page_request)['physical_requests']
            self.assertEqual(page, restored_page)
        finally:
            restored.close()

        self.jobs._finish(claimed, state='CANCELLED')
        with self.assertRaises(PermissionError):
            observer.started('ghr_' + '2' * 32, method='GET', path='/user')


    def test_physical_request_receipt_page_is_status_only_and_bounded(self):
        base = dict(self.request)
        for request in (
                dict(base, request_receipt_limit=1),
                dict(base, action='status', request_receipt_after=0),
                dict(base, action='status', request_receipt_after=-1, request_receipt_limit=1),
                dict(base, action='status', request_receipt_limit=0),
                dict(base, action='status', request_receipt_limit=101)):
            with self.subTest(request=request), self.assertRaises(ValueError):
                validate(request)
        valid = dict(base, action='status', request_receipt_after=0, request_receipt_limit=100)
        self.assertIs(valid, validate(valid))

    def test_durable_priority_paths_survive_restart_and_are_identity_bound(self):
        self.enqueue(paths=['gateway/v14/health.py'])
        self.enqueue(request_id='second-focus', paths=['gateway/v14/jobs.py'])
        with self.assertRaises(ValueError):
            self.enqueue(paths=['different.py'])
        restored = GraphIndexJobs(self.service, now=lambda: self.clock)
        claimed = restored._take()
        self.assertEqual(['gateway/v14/jobs.py', 'gateway/v14/health.py'], claimed['request']['paths'])
        original = self.service.execute
        observed = []
        def execute(principal, request, **kwargs):
            observed.append(request.get('paths'))
            return original(principal, request, **kwargs)
        self.service.execute = execute
        restored._step(claimed)
        self.assertEqual([claimed['request']['paths']] * 2, observed)
        restored.close()

    def test_memory_pressure_parks_and_rechecks_headroom_before_another_source_batch(self):
        self.enqueue()
        self.jobs._failure(self.jobs._take(), IndexFailure('INDEX_MEMORY_PRESSURE', needed_bytes=32000))
        saved = self.jobs.status('principal', self.request)
        self.assertEqual('QUEUED', saved['state'])
        self.assertEqual('WAIT_FOR_HOST_MEMORY', saved['failure']['recovery_action'])
        self.assertIsNone(self.jobs._take())
        self.clock += 61
        restored = GraphIndexJobs(self.service, now=lambda: self.clock)
        try:
            job = restored._take()
            with patch('v14.inference_resources.host_memory', return_value=None), self.assertRaises(IndexFailure) as wait:
                restored._step(job)
            self.assertEqual(0, self.batches)
            restored._failure(job, wait.exception)
            self.clock += 61
            with patch('v14.inference_resources.host_memory', return_value={'available_bytes': 64000, 'reserve_bytes': 8000}):
                restored._step(restored._take())
            self.assertEqual(1, self.batches)
        finally:
            restored.close()

    def test_changed_cursor_reconciles_without_reset_and_repeated_stall_is_bounded(self):
        self.enqueue()
        for attempt in range(1, 5):
            claimed = self.jobs._take()
            self.jobs._failure(claimed, IndexFailure('INDEX_CURSOR_CHANGED', cursor='private-cursor'))
            saved = self.jobs.status('principal', self.request)
            self.assertEqual('QUEUED' if attempt <= 3 else 'FAILED', saved['state'])
            self.assertEqual('INDEX_CURSOR_CHANGED', saved['failure']['code'])
            self.assertEqual('a' * 40, saved['failure']['commit_sha'])
            self.assertNotIn('private-cursor', json.dumps(saved))
            self.clock += 6
        self.assertEqual(0, self.batches)
        self.assertIsNone(self.jobs._take())

    def test_stalled_batch_rechecks_the_pinned_cursor_and_recovers_without_reset(self):
        accepted = self.enqueue()['index_job']
        self.assertEqual((self.clock, 'INDEX_WORKER', 'WAIT_FOR_INDEX'),
                         (accepted['next_attempt_at'], accepted['queue_reason'], accepted['recovery_action']))
        original = self.service.execute
        def stalled(principal, request, **kwargs):
            return original(principal, dict(request, action='status'), **kwargs)
        with patch.object(self.service, 'execute', side_effect=stalled):
            job = self.jobs._take()
            with self.assertRaises(IndexFailure) as failure:
                self.jobs._step(job)
            self.jobs._failure(job, failure.exception)
        waiting = self.jobs.status('principal', self.request)
        self.assertEqual('QUEUED', waiting['state'])
        self.assertEqual('INDEX_BATCH_STALLED', waiting['queue_reason'])
        self.assertEqual('REFRESH_SAME_REVISION_CURSOR', waiting['recovery_action'])
        self.assertGreater(waiting['next_attempt_at'], self.clock)
        self.assertIsNone(self.jobs._take())
        self.clock = waiting['next_attempt_at']
        self.assertEqual('QUEUED', self.step()['state'])
        result = self.step()
        self.assertEqual(('COMPLETED', accepted['id'], accepted['generation']),
                         (result['state'], result['id'], result['generation']))
        self.assertIsNone(result['next_attempt_at'])
        self.assertIsNone(result['queue_reason'])
        self.assertEqual(2, self.batches)

    def test_repeated_stall_terminates_and_unknown_reset_is_never_replayed(self):
        self.enqueue()
        for _ in range(4):
            claimed = self.jobs._take()
            self.jobs._failure(claimed, IndexFailure('INDEX_BATCH_STALLED'))
            self.clock += 6
        saved = self.jobs.status('principal', self.request)
        self.assertEqual(('FAILED', 'INSPECT_INDEX_CHECKPOINT', False),
                         (saved['state'], saved['recovery_action'], saved['failure']['retryable']))
        self.assertIsNone(self.jobs._take())
        self.enqueue(request_id='retry', retry_failed=True)
        original = self.service.execute
        resets = []
        def stall_reset(principal, request, **kwargs):
            observed = original(principal, dict(request, action='status'), **kwargs)
            if request.get('retry_failed'):
                resets.append(request['commit_sha'])
                return dict(observed, index_cursor=None)
            return observed
        with patch.object(self.service, 'execute', side_effect=stall_reset):
            job = self.jobs._take()
            with self.assertRaises(IndexFailure) as failure:
                self.jobs._step(job)
            self.jobs._failure(job, failure.exception)
            self.clock += 6
            unknown = self.step()
        self.assertEqual(['a' * 40], resets)
        self.assertEqual(('FAILED', 'INDEX_RETRY_OUTCOME_UNKNOWN'), (unknown['state'], unknown['error_code']))
        self.assertEqual('INSPECT_INDEX_CHECKPOINT', unknown['recovery_action'])
        self.assertFalse(unknown['failure']['retryable'])

    def test_queue_supervisor_replaces_only_dead_worker_and_survives_broken_maintenance(self):
        accepted = self.enqueue()['index_job']
        self.jobs.thread = threading.Thread(target=lambda: None)
        self.jobs.thread.start()
        self.jobs.thread.join()
        dead = self.jobs.thread
        self.started.stop()
        entered, release = threading.Event(), threading.Event()
        def maintenance():
            raise RuntimeError('Failed watch storage')
        def batch(job):
            entered.set()
            release.wait(3)
            self.jobs._finish(job, state='COMPLETED', processing_complete=True)
        self.service._maintenance = SimpleNamespace(tick=maintenance)
        with patch.object(self.jobs, '_step', side_effect=batch):
            try:
                self.storage.runtime.gateway_service.draining = True
                self.assertFalse(self.jobs.supervise())
                self.assertIs(dead, self.jobs.thread)
                self.storage.runtime.gateway_service.draining = False
                self.assertTrue(self.jobs.supervise())
                self.assertTrue(entered.wait(2))
                active = self.jobs.thread
                self.assertFalse(self.jobs.supervise())
                self.assertIs(active, self.jobs.thread)
            finally:
                release.set()
                self.jobs.close()
        self.assertFalse(self.jobs.supervise())
        self.assertFalse(self.jobs.thread.is_alive())
        saved = self.jobs.status('principal', self.request)
        self.assertEqual((accepted['id'], 'COMPLETED'), (saved['id'], saved['state']))

    def test_storage_capacity_failure_is_typed_and_never_blindly_retried(self):
        self.enqueue()
        self.jobs._failure(self.jobs._take(), IndexFailure('INDEX_STORAGE_CAPACITY'))
        saved = self.jobs.status('principal', self.request)
        self.assertEqual('FAILED', saved['state'])
        self.assertEqual('index_storage', saved['failure']['stage'])
        self.assertFalse(saved['failure']['retryable'])
        self.assertIsNone(self.jobs._take())

    def test_saved_acceptance_and_continuation_survive_observer_disconnection(self):
        ack = self.enqueue()
        self.assertEqual('QUEUED', ack['index_job']['state'])
        self.assertEqual(['request-1'], ack['index_job']['accepted_request_ids'])
        self.assertNotIn(b'private-repository', self.database.read_bytes())
        self.assertEqual('QUEUED', self.step()['state'])
        finished = self.step()
        self.assertEqual('COMPLETED', finished['state'])
        self.assertEqual(2, finished['completed_files'])
        self.assertTrue(finished['coverage_complete'])
        self.assertIsNone(self.jobs._take())
        self.assertEqual(['principal-7-feature'] * 4, self.seen_scopes)

    def test_repeat_request_reconciles_without_restarting_completed_work(self):
        first = self.enqueue()['index_job']
        self.step()
        self.step()
        repeated = self.enqueue()['index_job']
        self.assertEqual(first['id'], repeated['id'])
        self.assertEqual(first['generation'], repeated['generation'])
        self.assertEqual('COMPLETED', repeated['state'])
        self.assertEqual(2, self.batches)

    def test_concurrent_observers_keep_both_request_acknowledgements(self):
        one = self.enqueue()['index_job']
        two = self.enqueue(request_id='request-2')['index_job']
        self.assertEqual(one['id'], two['id'])
        self.assertEqual(['request-1', 'request-2'], two['accepted_request_ids'])
        self.assertEqual(1, two['generation'])
        with self.assertRaises(ValueError):
            self.enqueue(retry_failed=True)

    def test_expired_worker_lease_reconciles_saved_progress_after_restart(self):
        self.enqueue()
        old = self.jobs._take()
        self.batches = 1  # First batch committed; its response/checkpoint was lost.
        replacement = GraphIndexJobs(self.service, now=lambda: self.clock)
        self.assertIsNone(replacement._take())
        self.clock += 301
        recovered = replacement._take()
        replacement._step(recovered)
        self.assertEqual('COMPLETED', replacement.status('principal', self.request)['state'])
        self.assertEqual(2, self.batches)
        self.jobs._finish(old, state='FAILED', error_code='STALE_WORKER')
        self.assertEqual('COMPLETED', replacement.status('principal', self.request)['state'])
        replacement.close()

    def test_cancel_fences_an_inflight_worker_and_preserves_result_identity(self):
        ack = self.enqueue()['index_job']
        old = self.jobs._take()
        cancelled = self.enqueue(job_action='cancel', job_id=ack['id'], job_generation=ack['generation'], request_id='cancel-1')['index_job']
        self.assertEqual('CANCELLED', cancelled['state'])
        self.jobs._step(old)
        self.assertEqual(0, self.batches)
        self.assertEqual('CANCELLED', self.jobs.status('principal', self.request)['state'])

    def test_cannot_cancel_another_principal_revision_or_job(self):
        ack = self.enqueue()['index_job']
        self.assertIsNone(self.jobs.status('other-principal', self.request))
        with self.assertRaises(ValueError):
            self.jobs.handle('other-principal', dict(self.request, job_action='cancel', job_id=ack['id']))
        with self.assertRaises(ValueError):
            self.enqueue(job_action='cancel', job_id='wrong')

    def test_stale_observer_cannot_cancel_a_new_index_generation(self):
        old = self.enqueue()['index_job']
        self.step()
        self.step()
        new = self.enqueue(request_id='retry-1', retry_failed=True)['index_job']
        self.assertGreater(new['generation'], old['generation'])
        with self.assertRaisesRegex(ValueError, 'generation changed'):
            self.enqueue(job_action='cancel', job_id=old['id'], job_generation=old['generation'], request_id='old-cancel')
        self.assertEqual('QUEUED', self.jobs.status('principal', self.request)['state'])
        with self.assertRaisesRegex(ValueError, 'observed index job generation'):
            self.enqueue(job_action='cancel', job_id=new['id'], request_id='missing-generation')

    def test_lease_renewal_stops_at_authorized_horizon_and_fences_late_completion(self):
        from v14.code_graph.index_jobs import LEASE_SECONDS
        self.enqueue()
        self.clock += 24 * 3600 - 60
        job = self.jobs._take()
        deadline = job['deadline']
        self.assertEqual(deadline, job['lease_until'])
        self.clock += 30
        self.jobs._finish(job, state='RUNNING', lease_until=self.clock + LEASE_SECONDS)
        current = self.jobs._transaction(lambda db: self.jobs._read(db, job['id']))
        self.assertEqual(deadline, current['lease_until'])
        self.assertTrue(self.jobs._owned(job))
        self.clock = deadline
        self.assertFalse(self.jobs._owned(job))
        self.jobs._finish(job, state='COMPLETED', processing_complete=True)
        paused = self.jobs.status('principal', self.request)
        self.assertEqual(('PAUSED', 'INDEX_BUDGET_REACHED'), (paused['state'], paused['error_code']))
        self.assertFalse(paused['processing_complete'])
        resumed = self.enqueue(job_action='resume', job_id=paused['id'], job_generation=paused['generation'],
                              request_id='renew-at-horizon')['index_job']
        replacement = self.jobs._take()
        self.assertEqual(resumed['generation'], replacement['generation'])
        self.assertTrue(self.jobs._owned(replacement))
        self.assertFalse(self.jobs._owned(job))

    def test_resume_refreshes_exhausted_batch_budget_and_reconciles_repeated_request(self):
        from v14.code_graph.index_jobs import MAX_BATCHES
        self.enqueue()
        old = self.jobs._take()
        self.jobs._finish(old, state='QUEUED', batches=MAX_BATCHES)
        self.assertIsNone(self.jobs._take())
        paused = self.jobs.status('principal', self.request)
        self.assertEqual('INDEX_BUDGET_REACHED', paused['error_code'])
        request = dict(job_action='resume', job_id=paused['id'], job_generation=paused['generation'], request_id='resume-1')
        resumed = self.enqueue(**request)['index_job']
        self.assertEqual(paused['generation'] + 1, resumed['generation'])
        self.assertEqual(0, resumed['batches'])
        self.assertEqual(resumed, self.enqueue(**request)['index_job'])
        self.assertEqual('QUEUED', self.step()['state'])

    def test_git_account_change_or_principal_revocation_stops_new_batches(self):
        self.enqueue()
        job = self.jobs._take()
        self.actor = 8
        with self.assertRaises(PermissionError):
            self.jobs._step(job)
        self.assertEqual(0, self.batches)
        self.actor = 7
        self.authorized = False
        with self.assertRaises(PermissionError):
            self.jobs._step(job)
        self.assertEqual(0, self.batches)

    def test_transient_failure_is_bounded_and_records_no_exception_body(self):
        self.enqueue()
        for attempt in range(6):
            job = self.jobs._take()
            self.jobs._failure(job, OSError('private source and credential must never appear'))
            self.clock += 31
        result = self.jobs.status('principal', self.request)
        self.assertEqual('FAILED', result['state'])
        self.assertEqual('INDEX_CONNECTION_UNAVAILABLE', result['error_code'])
        self.assertNotIn('private source', json.dumps(result))
        self.assertIsNone(self.jobs._take())

    def test_anonymous_quota_preserves_the_accepted_index_across_restart(self):
        from v14.code_graph.public_github import PublicGitHubRateLimited, require_ok

        self.clock = 1_800_000_000
        self.enqueue()
        self.step()
        upstream = requests.Response()
        upstream.status_code = 403
        upstream.headers.update({'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': str(self.clock + 300)})
        with self.assertRaises(PublicGitHubRateLimited) as raised:
            require_ok(upstream)
        self.jobs._failure(self.jobs._take(), raised.exception)
        replacement = GraphIndexJobs(self.service, now=lambda: self.clock)
        try:
            waiting = replacement.status('principal', self.request)
            self.assertEqual(('QUEUED', self.clock + 300, 1), (waiting['state'], waiting['retry_at'], waiting['completed_files']))
            self.clock += 299
            self.assertIsNone(replacement._take())
            self.clock += 1
            resumed = replacement._take()
            self.assertEqual(0, resumed['attempts'])
            active = replacement.status('principal', self.request)
            self.assertEqual(('RUNNING', None, None, None),
                             (active['state'], active['error_code'], active['retry_at'], active['failure']))
            replacement._step(resumed)
            complete = replacement.status('principal', self.request)
            self.assertEqual((waiting['id'], 'COMPLETED', ['request-1']), (complete['id'], complete['state'], complete['accepted_request_ids']))
        finally:
            replacement.close()

    def test_rate_wait_survives_restart_and_reconciles_progress_at_the_reset(self):
        self.enqueue()
        self.step()
        job = self.jobs._take()
        self.jobs._failure(job, GitHubApiRateWait(900, reason='FOREGROUND_RESERVE'))
        waiting = self.jobs.status('principal', self.request)
        self.assertEqual('QUEUED', waiting['state'])
        self.assertEqual('INDEX_CAPACITY_RESERVED', waiting['error_code'])
        self.assertEqual(self.clock + 900, waiting['retry_at'])
        self.assertEqual(1, waiting['completed_files'])
        self.assertIsNone(self.jobs._take())
        replacement = GraphIndexJobs(self.service, now=lambda: self.clock)
        self.assertIsNone(replacement._take())
        self.clock += 899
        self.assertIsNone(replacement._take())
        self.clock += 1
        resumed = replacement._take()
        self.assertEqual(0, resumed['attempts'])
        replacement._step(resumed)
        finished = replacement.status('principal', self.request)
        self.assertEqual('COMPLETED', finished['state'])
        self.assertIsNone(finished['retry_at'])
        self.assertEqual(2, self.batches)
        replacement.close()

    def test_close_retains_new_local_and_upstream_wait_before_fresh_worker_can_claim(self):
        upstream = requests.HTTPError('private rate response')
        upstream.response = SimpleNamespace(status_code=429, headers={'Retry-After': '900'})
        for label, failure in (('local', GitHubApiRateWait(900, reason='FOREGROUND_RESERVE')), ('upstream', upstream)):
            with self.subTest(origin=label):
                fixture = IndexJobTests()
                fixture.setUp()
                replacement = None
                try:
                    fixture.clock = 1_800_000_000
                    fixture.enqueue()
                    entered = threading.Event()
                    original = fixture.service.execute

                    def execute(principal, request, **kwargs):
                        if request['action'] == 'index':
                            entered.set()
                            if not fixture.jobs.stop.wait(3):
                                raise AssertionError('close did not signal its active worker')
                            raise failure
                        return original(principal, request, **kwargs)

                    with patch.object(fixture.service, 'execute', side_effect=execute):
                        fixture.jobs.thread = threading.Thread(target=fixture.jobs._run, daemon=True)
                        fixture.jobs.thread.start()
                        self.assertTrue(entered.wait(3))
                        fixture.jobs.close()
                    saved = fixture.jobs.status('principal', fixture.request)
                    self.assertEqual('INTERRUPTED', saved['state'])
                    self.assertEqual(fixture.clock + 900, saved['retry_at'])
                    self.assertNotIn('private', json.dumps(saved))
                    replacement = GraphIndexJobs(fixture.service, now=lambda: fixture.clock)
                    self.assertIsNone(replacement._take())
                    fixture.clock += 899
                    self.assertIsNone(replacement._take())
                    fixture.clock += 1
                    self.assertIsNotNone(replacement._take())
                    self.assertEqual(0, fixture.batches)
                finally:
                    if replacement is not None:
                        replacement.close()
                    fixture.tearDown()

    def test_late_wait_does_not_resurrect_same_generation_pause_or_cancel(self):
        for control, restart in (('pause', 'resume'), ('cancel', 'start')):
            for origin in ('local', 'upstream'):
                with self.subTest(control=control, origin=origin):
                    fixture = IndexJobTests()
                    fixture.setUp()
                    replacement = None
                    try:
                        fixture.enqueue()
                        claimed = fixture.jobs._take()
                        fixture.enqueue(job_action=control, job_id=claimed['id'], job_generation=claimed['generation'], request_id=control)
                        before = fixture.jobs._transaction(lambda db: fixture.jobs._read(db, claimed['id']))
                        failure = GitHubApiRateWait(900, reason='FOREGROUND_RESERVE')
                        if origin == 'upstream':
                            failure = requests.HTTPError('private rate response')
                            failure.response = SimpleNamespace(status_code=429, headers={'Retry-After': '900'})
                        interrupted = InterruptedError('source batch cancelled')
                        interrupted.__cause__ = failure
                        fixture.jobs._failure(claimed, interrupted)
                        after = fixture.jobs._transaction(lambda db: fixture.jobs._read(db, claimed['id']))
                        self.assertEqual(fixture.clock + 900, after['retry_at'])
                        self.assertEqual({key: value for key, value in before.items() if key not in {'retry_at', 'rate_wait_code'}},
                                         {key: value for key, value in after.items() if key not in {'retry_at', 'rate_wait_code'}})
                        replacement = GraphIndexJobs(fixture.service, now=lambda: fixture.clock)
                        self.assertIsNone(replacement._take())
                        with patch.object(replacement, 'start'):
                            resumed = replacement.handle('principal', dict(fixture.request, job_action=restart,
                                job_id=claimed['id'], job_generation=claimed['generation'], request_id=restart))['index_job']
                        self.assertEqual(claimed['generation'] + 1, resumed['generation'])
                        self.assertEqual('QUEUED', resumed['state'])
                        self.assertIsNone(replacement._take())
                        fixture.clock += 900
                        self.assertIsNotNone(replacement._take())
                        self.assertEqual(0, fixture.batches)
                    finally:
                        if replacement is not None:
                            replacement.close()
                        fixture.tearDown()

    def test_late_rate_observation_cannot_modify_another_namespace_or_newer_generation(self):
        self.enqueue()
        claimed = self.jobs._take()
        before = self.jobs._transaction(lambda db: self.jobs._read(db, claimed['id']))
        self.jobs._failure(dict(claimed, namespace='different-scope'), GitHubApiRateWait(900))
        self.assertEqual(before, self.jobs._transaction(lambda db: self.jobs._read(db, claimed['id'])))
        self.enqueue(job_action='cancel', job_id=claimed['id'], job_generation=claimed['generation'], request_id='cancel-old')
        self.enqueue(request_id='new-generation')
        newer = self.jobs._transaction(lambda db: self.jobs._read(db, claimed['id']))
        self.assertGreater(newer['generation'], claimed['generation'])
        self.jobs._failure(claimed, GitHubApiRateWait(900))
        self.assertEqual(newer, self.jobs._transaction(lambda db: self.jobs._read(db, claimed['id'])))
        self.assertIsNone(newer['retry_at'])

    def test_interrupted_wait_requires_a_direct_observed_rate_cause(self):
        self.enqueue()
        for kind in ('message-only', 'nested-rate', 'bare-forbidden'):
            with self.subTest(kind=kind):
                claimed = self.jobs._take()
                failure = InterruptedError('Retry-After: 900; rate capacity')
                if kind == 'nested-rate':
                    wrapper = ValueError('unqualified wrapper')
                    wrapper.__cause__ = GitHubApiRateWait(900)
                    failure.__cause__ = wrapper
                elif kind == 'bare-forbidden':
                    forbidden = requests.HTTPError('forbidden')
                    forbidden.response = SimpleNamespace(status_code=403, headers={})
                    failure.__cause__ = forbidden
                self.jobs._failure(claimed, failure)
                saved = self.jobs.status('principal', self.request)
                self.assertEqual('INTERRUPTED', saved['state'])
                self.assertIsNone(saved['retry_at'])

    def test_current_success_preserves_late_old_lease_wait_and_clears_it_only_after_expiry(self):
        for initial_batches, expected_state in ((0, 'QUEUED'), (1, 'COMPLETED')):
            with self.subTest(checkpoint=expected_state):
                fixture = IndexJobTests()
                fixture.setUp()
                replacement = None
                try:
                    fixture.batches = initial_batches
                    fixture.enqueue()
                    old = fixture.jobs._take()
                    fixture.clock = old['lease_until'] + 1
                    current = fixture.jobs._take()
                    self.assertEqual(old['generation'], current['generation'])
                    self.assertNotEqual(old['lease'], current['lease'])
                    original = fixture.service.execute
                    observed = []

                    def execute(principal, request, **kwargs):
                        result = original(principal, request, **kwargs)
                        if request['action'] == 'index':
                            fixture.jobs._failure(old, GitHubApiRateWait(900, reason='FOREGROUND_RESERVE'))
                            observed.append(fixture.jobs._transaction(lambda db: fixture.jobs._read(db, current['id'])))
                        return result

                    with patch.object(fixture.service, 'execute', side_effect=execute):
                        fixture.jobs._step(current)
                    self.assertEqual(1, len(observed))
                    self.assertEqual('RUNNING', observed[0]['state'])
                    self.assertEqual(current['lease'], observed[0]['lease'])
                    saved = fixture.jobs.status('principal', fixture.request)
                    self.assertEqual(expected_state, saved['state'])
                    self.assertEqual(initial_batches + 1, saved['completed_files'])
                    self.assertEqual(1, saved['batches'])
                    self.assertEqual(fixture.clock + 900, saved['retry_at'])
                    row = fixture.jobs._transaction(lambda db: fixture.jobs._read(db, current['id']))
                    self.assertEqual('INDEX_CAPACITY_RESERVED', row['rate_wait_code'])
                    replacement = GraphIndexJobs(fixture.service, now=lambda: fixture.clock)
                    if expected_state == 'COMPLETED':
                        with patch.object(replacement, 'start'):
                            queued = replacement.handle('principal', dict(fixture.request, request_id='after-completion'))['index_job']
                        self.assertEqual(saved['generation'] + 1, queued['generation'])
                    self.assertIsNone(replacement._take())
                    fixture.clock += 899
                    self.assertIsNone(replacement._take())
                    fixture.clock += 1
                    ready = replacement._take()
                    self.assertIsNotNone(ready)
                    replacement._step(ready)
                    finished = replacement.status('principal', fixture.request)
                    self.assertEqual('COMPLETED', finished['state'])
                    self.assertIsNone(finished['retry_at'])
                    self.assertIsNone(replacement._transaction(lambda db: replacement._read(db, ready['id']))['rate_wait_code'])
                    self.assertEqual(2, fixture.batches)
                finally:
                    if replacement is not None:
                        replacement.close()
                    fixture.tearDown()

    def test_current_shorter_wait_cannot_overwrite_late_longer_observation_or_extend_budget(self):
        self.enqueue()
        old = self.jobs._take()
        self.clock = old['lease_until'] + 1
        current = self.jobs._take()
        later_deadline = self.clock + 3 * 24 * 3600
        shorter = requests.HTTPError('private shorter rate response')
        shorter.response = SimpleNamespace(status_code=429, headers={'Retry-After': '300'})
        finish = self.jobs._finish
        injected = False

        def interleaved_finish(claimed, **changes):
            nonlocal injected
            if claimed['lease'] == current['lease'] and not injected:
                injected = True
                self.jobs._failure(old, GitHubApiRateWait(3 * 24 * 3600, reason='FOREGROUND_RESERVE'))
            return finish(claimed, **changes)

        with patch.object(self.jobs, '_finish', side_effect=interleaved_finish):
            self.jobs._failure(current, shorter)
        self.assertTrue(injected)
        row = self.jobs._transaction(lambda db: self.jobs._read(db, current['id']))
        self.assertEqual('QUEUED', row['state'])
        self.assertEqual(later_deadline, row['retry_at'])
        self.assertEqual('INDEX_CAPACITY_RESERVED', row['rate_wait_code'])
        self.assertEqual(current['deadline'], row['next_at'])
        self.assertIsNone(self.jobs._take())
        self.clock = current['deadline']
        self.assertIsNone(self.jobs._take())
        paused = self.jobs.status('principal', self.request)
        self.assertEqual('PAUSED', paused['state'])
        self.assertEqual('INDEX_BUDGET_REACHED', paused['error_code'])
        self.assertEqual(later_deadline, paused['retry_at'])
        self.assertEqual(0, self.batches)

    def test_primary_rate_limit_uses_reset_but_bare_forbidden_is_terminal(self):
        self.clock = 1_800_000_000
        self.enqueue()
        error = requests.HTTPError('private endpoint must not be retained')
        error.response = SimpleNamespace(status_code=403, headers={'X-RateLimit-Remaining': '0',
                                                                  'X-RateLimit-Reset': '1800001800'})
        self.jobs._failure(self.jobs._take(), error)
        waiting = self.jobs.status('principal', self.request)
        self.assertEqual('INDEX_RATE_LIMIT_WAIT', waiting['error_code'])
        self.assertEqual(1_800_001_800, waiting['retry_at'])
        self.assertNotIn('private endpoint', json.dumps(waiting))
        self.clock = waiting['retry_at']
        error.response = SimpleNamespace(status_code=403, headers={})
        self.jobs._failure(self.jobs._take(), error)
        self.assertEqual('FAILED', self.jobs.status('principal', self.request)['state'])

    def test_control_requests_cannot_erase_an_unexpired_rate_wait_after_restart(self):
        self.enqueue()
        self.jobs._failure(self.jobs._take(), GitHubApiRateWait(900, reason='FOREGROUND_RESERVE'))
        replacement = GraphIndexJobs(self.service, now=lambda: self.clock)
        with patch.object(replacement, 'start'):
            for control, restart in (('pause', 'resume'), ('cancel', 'start')):
                observed = replacement.status('principal', self.request)
                changed = replacement.handle('principal', dict(self.request, job_action=control,
                    job_id=observed['id'], job_generation=observed['generation'], request_id=control))['index_job']
                self.assertEqual('PAUSED' if control == 'pause' else 'CANCELLED', changed['state'])
                queued = replacement.handle('principal', dict(self.request, job_action=restart,
                    job_id=changed['id'], job_generation=changed['generation'], request_id=restart))['index_job']
                self.assertEqual('QUEUED', queued['state'])
                self.assertEqual('INDEX_CAPACITY_RESERVED', queued['error_code'])
                self.assertEqual(self.clock + 900, queued['retry_at'])
                self.assertIsNone(replacement._take())
        self.assertEqual(0, self.batches)
        self.clock += 900
        self.assertIsNotNone(replacement._take())
        replacement.close()

    def test_rate_wait_beyond_budget_pauses_at_deadline_without_early_dispatch(self):
        self.enqueue()
        job = self.jobs._take()
        server_wait = 3 * 24 * 3600
        retry_at = self.clock + server_wait
        self.jobs._failure(job, GitHubApiRateWait(server_wait, reason='FOREGROUND_RESERVE'))
        saved = self.jobs._transaction(lambda db: self.jobs._read(db, job['id']))
        self.assertEqual(retry_at, saved['retry_at'])
        self.assertEqual(job['deadline'], saved['next_at'])
        replacement = GraphIndexJobs(self.service, now=lambda: self.clock)
        self.clock = job['deadline'] - 1
        self.assertIsNone(replacement._take())
        self.clock += 1
        self.assertIsNone(replacement._take())
        paused = replacement.status('principal', self.request)
        self.assertEqual('PAUSED', paused['state'])
        self.assertEqual('INDEX_BUDGET_REACHED', paused['error_code'])
        self.assertEqual(retry_at, paused['retry_at'])
        self.assertEqual(0, self.batches)
        with patch.object(replacement, 'start'):
            resumed = replacement.handle('principal', dict(self.request, job_action='resume',
                job_id=paused['id'], job_generation=paused['generation'], request_id='resume-wait'))['index_job']
        self.assertEqual('QUEUED', resumed['state'])
        self.assertEqual(retry_at, resumed['retry_at'])
        renewed = replacement._transaction(lambda db: replacement._read(db, job['id']))
        self.assertEqual(renewed['deadline'], renewed['next_at'])
        self.assertLess(renewed['next_at'], retry_at)
        self.assertIsNone(replacement._take())
        self.assertEqual(0, self.batches)
        replacement.close()

    def test_missing_encryption_key_does_not_create_a_replacement_over_saved_jobs(self):
        self.enqueue()
        key = self.database.with_suffix('.engineering.key')
        key.unlink()
        with self.assertRaisesRegex(ValueError, 'key is missing'):
            self.storage.tx(lambda db: EngineeringCipher.encrypt(db, 'other-record', 'value'))
        self.assertFalse(key.exists())
        # Remove unreachable encrypted rows so teardown can complete without
        # pretending that the original key or job content was recovered.
        self.storage.tx(lambda db: db.execute('DELETE FROM code_graph_index_jobs'))

    def test_receipt_only_missing_key_blocks_another_subsystem_without_losing_receipts(self):
        self.enqueue()
        claimed = self.jobs._take()
        observer = GraphRequestObserver(self.jobs, claimed)
        request_id = 'ghr_' + '3' * 32
        observer.started(request_id, method='GET', path='/repos/private-owner/private-repository/git/trees/' + 'a' * 40)
        observer.finished(request_id, status=200, success=True, transport_and_decode_ms=5)
        expected_page = self.jobs._transaction(lambda db: self.jobs._request_page(db, claimed, 0, 1))
        self.jobs._finish(claimed, state='COMPLETED')
        # Model independently retained receipts after removal of their job. There
        # is no production graph-job cleanup owner to invoke for this state.
        self.storage.tx(lambda db: db.execute('DELETE FROM code_graph_index_jobs'))
        self.assertEqual(0, self.storage.tx(lambda db: db.execute('SELECT COUNT(*) FROM code_graph_index_jobs').fetchone()[0]))

        def retained_receipt(db):
            return tuple(db.execute('SELECT started,finished FROM code_graph_request_receipts WHERE request_id=?',
                                    (request_id,)).fetchone())

        original_receipt = self.storage.tx(retained_receipt)
        self.assertTrue(all(original_receipt))
        memory = EngineeringMemory(self.storage, self.storage.runtime)
        memory_job = {'id': 'memory-job', 'revision': 1, 'principal': 'principal',
                      'request': {'repository': self.request['repository'], 'branch': 'feature', 'model': 'local'},
                      'data': {'actor_id': self.actor, 'head_sha': self.request['commit_sha']}}
        self.storage.tx(EngineeringMemory.schema)
        key = self.storage.tx(EngineeringCipher.key_path)
        original_key = key.read_bytes()
        key.unlink()
        try:
            with self.assertRaisesRegex(ValueError, 'Engineering key is missing'):
                memory.remember(memory_job, 'requirements', {'objective': 'private retained requirement'})
            self.assertFalse(key.exists())
            self.assertEqual(original_receipt, self.storage.tx(retained_receipt))
            self.assertEqual(0, self.storage.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_memory').fetchone()[0]))
        finally:
            key.touch(mode=0o600)
            key.write_bytes(original_key)

        memory.remember(memory_job, 'requirements', {'objective': 'private retained requirement'})
        self.assertEqual(1, self.storage.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_memory').fetchone()[0]))
        self.assertEqual(expected_page, self.jobs._transaction(lambda db: self.jobs._request_page(db, claimed, 0, 1)))

    def test_explicit_retry_creates_new_generation_and_no_reset_replay(self):
        self.enqueue()
        self.step()
        self.step()
        retry = self.enqueue(request_id='retry-1', retry_failed=True)['index_job']
        self.assertEqual(2, retry['generation'])
        job = self.jobs._take()
        with patch.object(self.service, 'execute', side_effect=[self.execute('principal', dict(self.request, action='status'), expected_scope='principal-7-feature'), OSError('connection lost')]):
            with self.assertRaises(OSError):
                self.jobs._step(job)
        retained = self.jobs._transaction(lambda db: self.jobs._read(db, job['id']))
        self.assertFalse(retained['retry_pending'])
        self.assertTrue(retained['retry_outcome_unknown'])
        self.jobs._failure(job, OSError('connection lost'))
        self.clock += 31
        unknown = self.step()
        self.assertEqual('FAILED', unknown['state'])
        self.assertEqual('INDEX_RETRY_OUTCOME_UNKNOWN', unknown['error_code'])
        self.assertFalse(unknown['processing_complete'])
        self.assertEqual(2, self.batches)

    def test_existing_worker_closes_without_initializing_disabled_or_unavailable_storage(self):
        self.enqueue()
        for flag in ('GATEWAY_DURABLE_JOBS', 'durable_job_initialized'):
            with self.subTest(flag=flag), patch.object(self.storage.runtime, flag, False), \
                    patch.object(self.storage, 'tx', side_effect=AssertionError('Disabled storage must not be opened')):
                self.jobs.close()
                self.assertTrue(self.jobs.stop.is_set())

    def test_maintenance_drain_blocks_new_admission_and_worker_claims(self):
        runtime = self.storage.runtime
        for target, flag in ((runtime, 'gateway_draining'), (runtime.gateway_service, 'draining')):
            with self.subTest(flag=flag), patch.object(target, flag, True), \
                    patch.object(self.service, 'authorize', side_effect=AssertionError('must not read after drain')):
                with self.assertRaises(TimeoutError):
                    self.enqueue()
        self.enqueue()
        with runtime.gateway_service.lock:
            runtime.gateway_service.draining = True
        self.assertIsNone(self.jobs._take())
        self.assertEqual('QUEUED', self.jobs.status('principal', self.request)['state'])
        self.assertEqual({'activeIndexBatches': 0}, self.jobs.snapshot())
        runtime.gateway_service.draining = False
        self.assertIsNotNone(self.jobs._take())

    def test_drain_during_authorization_rejects_before_persisting_admission(self):
        def authorize(*args):
            result = self.authorize(*args)
            with self.storage.runtime.gateway_service.lock:
                self.storage.runtime.gateway_service.draining = True
            return result
        with patch.object(self.service, 'authorize', side_effect=authorize):
            with self.assertRaises(TimeoutError):
                self.enqueue()
        count = self.jobs._transaction(lambda db: db.execute('SELECT COUNT(*) FROM code_graph_index_jobs').fetchone()[0])
        self.assertEqual(0, count)
        self.jobs.start.assert_not_called()

    def test_cancelled_row_keeps_physical_batch_visible_until_close_settles(self):
        accepted = self.enqueue()['index_job']
        entered, release, closed = threading.Event(), threading.Event(), threading.Event()
        def slow_step(_job):
            entered.set()
            if not release.wait(3):
                raise AssertionError('test batch was not released')
        def close():
            self.jobs.close()
            closed.set()
        with patch.object(self.jobs, '_step', side_effect=slow_step):
            self.jobs.thread = threading.Thread(target=self.jobs._run, name='test-index-worker', daemon=True)
            self.jobs.thread.start()
            closer = None
            try:
                self.assertTrue(entered.wait(2))
                self.enqueue(job_action='cancel', job_id=accepted['id'], job_generation=accepted['generation'], request_id='cancel-active')
                self.assertEqual('CANCELLED', self.jobs.status('principal', self.request)['state'])
                self.assertEqual({'activeIndexBatches': 1}, self.jobs.snapshot())
                closer = threading.Thread(target=close, daemon=True)
                closer.start()
                self.assertFalse(closed.wait(.05))
                self.assertEqual({'activeIndexBatches': 1}, self.jobs.snapshot())
            finally:
                release.set()
                self.jobs.thread.join(2)
                if closer is not None:
                    closer.join(2)
            self.assertTrue(closed.is_set())
            self.assertFalse(self.jobs.thread.is_alive())
            self.assertEqual({'activeIndexBatches': 0}, self.jobs.snapshot())


class GraphIndexIntegrationTests(unittest.TestCase):
    def setUp(self):
        from test_gateway_v14_code_graph import GraphServiceTests
        self.fixture = GraphServiceTests()
        self.fixture.setUp()
        self.service = self.fixture.service
        self.jobs = self.service.index_jobs
        self.started = patch.object(self.jobs, 'start')
        self.started.start()

    def tearDown(self):
        self.started.stop()
        self.jobs.close()
        self.fixture.tearDown()

    def enqueue(self):
        return self.fixture.call('index', background=True, request_id='integration-start')

    def finish(self):
        for _ in range(4):
            claimed = self.jobs._take()
            if claimed is None:
                break
            self.jobs._step(claimed)
        return self.fixture.call('status')

    def test_real_service_continues_multiple_source_batches_and_publishes_final_coverage(self):
        self.fixture.files = {f'module_{i}.py': f'def symbol_{i}(): return {i}\n' for i in range(30)}
        acknowledged = self.enqueue()
        self.assertEqual('INDEX_JOB_ACCEPTED', acknowledged['status'])
        self.assertEqual(0, self.fixture.blob_reads)
        self.assertEqual('QUEUED', self.fixture.call('status')['index_job']['state'])
        completed = self.finish()
        self.assertFalse(completed['has_more'])
        self.assertEqual('COMPLETED', completed['index_job']['state'])
        self.assertEqual(2, completed['index_job']['batches'])
        self.assertEqual(30, completed['index_job']['completed_files'])
        self.assertTrue(completed['index_job']['processing_complete'])
        self.assertTrue(completed['index_job']['coverage_complete'])
        self.assertEqual('FOUND', self.fixture.call('query', query='symbol_29')['status'])
        self.assertEqual(30, self.fixture.blob_reads)

    def test_network_outage_keeps_partial_index_and_resumes_without_reset(self):
        from v14.engineering_backend import blob_sha
        original = self.fixture.api
        retry_path = '/git/blobs/' + blob_sha(self.fixture.files['b.py'])
        def offline(path):
            if path.endswith(retry_path):
                raise requests.ConnectionError('temporary read failure')
            return original(path)
        with patch.object(self.service.backend, 'api', side_effect=offline):
            with self.assertRaises(requests.ConnectionError):
                self.fixture.call('index')
        state = self.fixture.call('status')['graph']
        self.assertEqual(1, state['processed_files'])
        self.assertEqual(0, state['file_statuses'].get('failed', 0))
        reads = self.fixture.blob_reads
        self.enqueue()
        complete = self.finish()['index_job']
        self.assertTrue(complete['coverage_complete'])
        self.assertEqual(1, self.fixture.blob_reads - reads)

    def test_index_outage_dispatches_at_most_one_worker_window(self):
        self.fixture.files = {f'm{i}.py': f'x = {i}' for i in range(24)}
        original = self.fixture.api
        calls = []
        def offline(path):
            if '/git/blobs/' in path:
                calls.append(path)
                raise requests.Timeout()
            return original(path)
        with patch.object(self.service.backend, 'api', side_effect=offline), self.assertRaises(requests.Timeout):
            self.fixture.call('index')
        self.assertGreater(len(calls), 0)
        self.assertLessEqual(len(calls), 4)

    def test_real_source_failure_and_unsupported_file_remain_visible_after_processing(self):
        self.fixture.files = {'broken.py': 'def broken(', 'huge.py': '#' * (2 * 1024 * 1024 + 1)}
        self.enqueue()
        completed = self.finish()
        self.assertEqual('COMPLETED', completed['index_job']['state'])
        self.assertTrue(completed['index_job']['processing_complete'])
        self.assertFalse(completed['index_job']['coverage_complete'])
        self.assertEqual(1, completed['index_job']['failed_files'])
        self.assertEqual(1, completed['index_job']['unsupported_files'])
        self.assertEqual(1, self.fixture.blob_reads)

    def test_fresh_request_rebuilds_an_evicted_snapshot_after_historical_completion(self):
        self.enqueue()
        completed = self.finish()
        reads = self.fixture.blob_reads
        self.fixture.storage.tx(lambda db: db.execute('DELETE FROM code_graph_snapshots'))
        self.assertEqual('NOT_INDEXED', self.fixture.call('status')['status'])
        accepted = self.fixture.call('index', background=True, request_id='rebuild-evicted-snapshot')
        self.assertGreater(accepted['index_job']['generation'], completed['index_job']['generation'])
        self.assertEqual('COMPLETED', self.finish()['index_job']['state'])
        self.assertGreater(self.fixture.blob_reads, reads)
        self.assertEqual('FOUND', self.fixture.call('query', query='private_function')['status'])

    def test_cancel_during_source_read_prevents_snapshot_publish_and_restores_thread_hook(self):
        accepted = self.enqueue()['index_job']
        claimed = self.jobs._take()
        original_api = self.fixture.api
        previous = lambda: False
        self.service._cancellation.check = previous
        def cancel_during_read(path):
            if '/git/blobs/' in path:
                self.jobs.handle('principal', dict(self.fixture.request, background=True, job_action='cancel',
                    job_id=accepted['id'], job_generation=accepted['generation'], request_id='cancel-during-read'))
            return original_api(path)
        with patch.object(self.service.backend, 'api', side_effect=cancel_during_read):
            with self.assertRaises(InterruptedError):
                self.jobs._step(claimed)
        self.assertIs(previous, self.service._cancellation.check)
        status = self.fixture.call('status')
        self.assertEqual('NOT_INDEXED', status['status'])
        self.assertEqual('CANCELLED', status['index_job']['state'])

    def test_lost_retry_reply_reconciles_observed_processing_instead_of_repeating_reset(self):
        self.fixture.files = {'broken.py': 'def broken('}
        self.enqueue()
        self.finish()
        self.fixture.call('index', background=True, retry_failed=True, request_id='retry-broken-source')
        claimed = self.jobs._take()
        execute = self.service.execute
        def lose_index_reply(principal, request, **kwargs):
            result = execute(principal, request, **kwargs)
            if request['action'] == 'index':
                raise OSError('reply lost after source checkpoint')
            return result
        with patch.object(self.service, 'execute', side_effect=lose_index_reply):
            with self.assertRaises(OSError):
                self.jobs._step(claimed)
        self.jobs._finish(claimed, state='QUEUED', next_at=0)
        finished = self.finish()
        self.assertEqual('COMPLETED', finished['index_job']['state'])
        self.assertFalse(finished['index_job']['coverage_complete'])
        self.assertEqual(1, finished['index_job']['failed_files'])
        self.assertEqual(2, self.fixture.blob_reads)

    def test_public_map_job_admission_rechecks_live_tools_scope_and_device_revocation(self):
        from v14.config import Config
        from v14.identity import principal_can_graph
        devices = SimpleNamespace(list_devices=lambda: [('paired', 'phone', False), ('revoked', 'old', True)])
        config = Config(legacy_bearer=True)
        self.assertTrue(principal_can_graph(config, 'paired', devices))
        self.assertFalse(principal_can_graph(config, 'revoked', devices))
        self.assertFalse(principal_can_graph(config, 'unowned', devices))
        config = Config(mode='trusted_proxy', trusted_users={'owner@example.com': {'principalId': 'owner', 'scopes': ['tools']}})
        self.assertTrue(principal_can_graph(config, 'tailnet:owner', devices))
        config.trusted_users['owner@example.com']['scopes'] = ['chat']
        self.assertFalse(principal_can_graph(config, 'tailnet:owner', devices))
        config = Config(mode='open_network', remote_engineering=False)
        self.assertTrue(principal_can_graph(config, 'network:shared', devices))
        self.assertFalse(principal_can_graph(config, 'local:single-user', devices))


class SynchronousGraphReceiptTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.database = Path(self.temp.name) / 'sync.db'
        self.clock = 1000.0
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
                                  durable_job_lock=threading.RLock(),
                                  _durable_connect=lambda: sqlite3.connect(self.database))
        self.storage = EngineeringStore(runtime)
        self.receipts = SynchronousGraphReceipts(self.storage, now=lambda: self.clock)
        self.request = {'repository': 'Private-Owner/Private-Repository', 'branch': 'feature',
                        'commit_sha': 'a' * 40,
                        'sync_index_request_id': 'b9f76ca6-419d-4aa4-98ba-c7acd5019db6'}

    def tearDown(self):
        self.temp.cleanup()

    def test_encrypted_owner_bound_receipts_survive_restart_and_reclaim_expired_owner(self):
        observer = self.receipts.begin('principal', self.request)
        physical = 'ghr_' + '1' * 32
        path = '/repos/private-owner/private-repository/git/blobs/' + 'b' * 40
        observer.started(physical, method='GET', path=path, request_role='GRAPH_SOURCE',
                         preparation_ms=2, queue_wait_ms=3, dispatch_preparation_ms=4)
        observer.finished(physical, status=200, success=True,
                          response_headers_ms=5, transport_and_decode_ms=6)
        observer.end()

        page = self.receipts.page(owner_identity('principal', self.request), 0, 1)
        self.assertEqual('github.graph-sync-requests.v1', page['schema'])
        self.assertEqual(physical, page['requests'][0]['started']['physical_request_id'])
        self.assertEqual(path, page['requests'][0]['started']['path'])
        self.assertTrue(page['requests'][0]['finished']['success'])
        self.assertFalse(page['completion_authority'])

        def raw(db):
            return db.execute('SELECT payload FROM code_graph_sync_request_owners').fetchone()[0], \
                db.execute('SELECT started,finished FROM code_graph_sync_request_receipts').fetchone()
        owner, (started, finished) = self.storage.tx(raw)
        for value in (owner, started, finished):
            self.assertNotIn(path, value)
            self.assertNotIn('principal', value)
            self.assertNotIn(physical, value)

        restored = SynchronousGraphReceipts(self.storage, now=lambda: self.clock)
        self.assertEqual(page, restored.page(owner_identity('principal', self.request), 0, 1))
        with self.assertRaises(PermissionError):
            restored.page(owner_identity('another-principal', self.request), 0, 1)

        abandoned = restored.begin('principal', self.request)
        with self.assertRaises(PermissionError):
            self.receipts.begin('principal', self.request)
        self.clock += 301
        replacement = self.receipts.begin('principal', self.request)
        with self.assertRaises(PermissionError):
            abandoned.end()
        replacement.end()

    def test_public_provider_owner_and_selector_survive_restart_without_job_identity(self):
        request = {'provider': 'gitlab', 'repository': 'Org/Sub/Repository',
                   'commit_sha': 'c' * 40, 'action': 'public_source', 'path': 'code.py',
                   'offset': 0, 'public_request_id': 'c9f76ca6-419d-4aa4-98ba-c7acd5019db6'}
        observer = self.receipts.begin_public('principal', request)
        physical = 'ghr_' + '2' * 32
        observer.started(physical, method='GET', path='/api/v4/projects/org/repository/files/code.py',
                         request_role='PUBLIC_PROVIDER_API')
        observer.finished(physical, status=200, success=True)
        observer.end()

        identity = public_owner_identity('principal', request)
        restored = SynchronousGraphReceipts(self.storage, now=lambda: self.clock)
        page = restored.page(identity, 0, 10)
        self.assertEqual('gateway.public-provider-requests.v1', page['schema'])
        self.assertEqual(request['public_request_id'], page['public_request_id'])
        self.assertEqual('PUBLIC_PROVIDER_API', page['requests'][0]['started']['request_role'])
        self.assertNotIn('job_id', json.dumps(page))
        with self.assertRaises(PermissionError):
            restored.begin_public('principal', dict(request, path='other.py'))

    def test_expired_same_instance_lease_fences_old_observer(self):
        abandoned = self.receipts.begin('principal', self.request)
        physical = 'ghr_' + '3' * 32
        abandoned.started(physical, method='GET', path='/old')
        self.clock += 301
        replacement = self.receipts.begin('principal', self.request)
        with self.assertRaises(PermissionError):
            abandoned.started('ghr_' + '4' * 32, method='GET', path='/late')
        with self.assertRaises(PermissionError):
            abandoned.finished(physical, status=200, success=True)
        with self.assertRaises(PermissionError):
            abandoned.end()
        # The replacement also cannot adopt the abandoned physical request.
        with self.assertRaises(PermissionError):
            replacement.finished(physical, status=200, success=True)
        current = 'ghr_' + '5' * 32
        replacement.started(current, method='GET', path='/new')
        replacement.finished(current, status=200, success=True)
        replacement.end()
        page = self.receipts.page(replacement.identity, 0, 10)
        self.assertEqual(2, len(page['requests']))
        self.assertIsNone(page['requests'][0]['finished'])
        self.assertTrue(page['requests'][1]['finished']['success'])
        self.assertNotIn('_lease_owner', page['requests'][1]['started'])
        self.assertFalse(page['completion_authority'])

    def test_legacy_unfinished_receipt_cannot_gain_completion_authority(self):
        observer = self.receipts.begin('principal', self.request)
        physical = 'ghr_' + '7' * 32
        observer.started(physical, method='GET', path='/legacy')

        def legacy(db):
            cipher = EngineeringCipher.records(db)
            key = 'graph-sync-request:' + physical + ':started'
            encoded = db.execute('SELECT started FROM code_graph_sync_request_receipts '
                                 'WHERE physical_id=?', (physical,)).fetchone()[0]
            admission = json.loads(cipher.decrypt(key, encoded))
            admission.pop('_lease_owner', None)
            db.execute('UPDATE code_graph_sync_request_receipts SET started=? WHERE physical_id=?',
                       (cipher.encrypt(key, json.dumps(admission)), physical))

        self.storage.tx(legacy)
        with self.assertRaises(PermissionError):
            observer.finished(physical, status=200, success=True)
        observer.end()
        page = self.receipts.page(observer.identity, 0, 10)
        self.assertIsNone(page['requests'][0]['finished'])
        self.assertFalse(page['completion_authority'])

    def test_completed_same_instance_lease_cannot_end_later_admission(self):
        previous = self.receipts.begin('principal', self.request)
        previous.end()
        replacement = self.receipts.begin('principal', self.request)
        with self.assertRaises(PermissionError):
            previous.end()
        replacement.started('ghr_' + '6' * 32, method='GET', path='/new')
        replacement.end()

    def test_validation_requires_exact_confirmation_for_sync_receipt_pages(self):
        base = {key: value for key, value in self.request.items() if key != 'sync_index_request_id'}
        base.update(action='status', budget_bytes=4096)
        with self.assertRaises(ValueError):
            validate(dict(base, sync_request_receipt_limit=10))
        confirmed = validate(dict(base, confirm_sync_index_request_id=self.request['sync_index_request_id'],
                                  sync_request_receipt_after=0, sync_request_receipt_limit=10))
        self.assertEqual(10, confirmed['sync_request_receipt_limit'])


if __name__ == '__main__':
    unittest.main()
