"""Durable, revision-scoped source indexing independent of a phone screen.

Only source reads and local index checkpoints run here. Every batch rechecks the
gateway principal, GitHub identity, repository access, and immutable revision.
"""
from contextlib import contextmanager, nullcontext
import json
import logging
import re
import threading
import time
import uuid

import requests

from v14.engineering_crypto import EngineeringCipher
from v14.github_api_governor import GitHubApiGovernor
from v14.state_lock import PhysicalStateCall
from .extract import identity
from .index_errors import IndexFailure


TERMINAL = frozenset({'COMPLETED', 'CANCELLED', 'FAILED'})
LEASE_SECONDS = 300
MAX_BATCHES = 512
MAX_JOBS = 1024
MAX_REQUEST_RECEIPTS = 4096


class GraphRequestObserver:
    """Encrypted physical-request journal bound to one claimed graph job."""
    def __init__(self, jobs, claimed):
        self.jobs, self.claimed = jobs, claimed

    def started(self, request_id, **details):
        self.jobs._request_started(self.claimed, request_id, details)

    def finished(self, request_id, **details):
        self.jobs._request_finished(self.claimed, request_id, details)

    @contextmanager
    def context(self, role, path):
        request_id = 'ghr_' + uuid.uuid4().hex
        self.started(request_id, method='GET', path=path, request_role=role,
                     preparation_ms=0, queue_wait_ms=0, dispatch_preparation_ms=0)
        receipt, success, failed, started = {'status': None}, False, False, time.monotonic()
        try:
            yield receipt
            success = True
        except BaseException:
            failed = True
            raise
        finally:
            try:
                self.finished(request_id, status=receipt.get('status'), success=success,
                              response_headers_ms=None,
                              transport_and_decode_ms=max(0, int((time.monotonic() - started) * 1000)))
            except Exception:
                if not failed:
                    raise


class GraphIndexJobs:
    def __init__(self, service, *, now=time.time):
        self.service = service
        self.store = service.store.store
        self.now = now
        self.kind = 'public' if service.public else 'authenticated'
        self.owner = uuid.uuid4().hex
        self.stop = threading.Event()
        self.wake = threading.Event()
        self.guard = threading.Lock()
        self.admission_guard = threading.RLock()
        self.active_batches = 0
        self.thread = None

    def _admission_lock(self):
        state = getattr(self.store.runtime, 'gateway_service', None)
        return state.lock if state is not None else self.admission_guard

    def _draining(self):
        state = getattr(self.store.runtime, 'gateway_service', None)
        return self.stop.is_set() or bool(getattr(self.store.runtime, 'gateway_draining', False)) or bool(getattr(state, 'draining', False))

    def snapshot(self):
        # Keep physical work visible even after cancel/pause changes its durable
        # row. Maintenance holds this same lock through its idle/admission fence.
        with self._admission_lock():
            return {'activeIndexBatches': self.active_batches}

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_index_jobs ('
                   'id TEXT PRIMARY KEY, namespace TEXT NOT NULL, kind TEXT NOT NULL, '
                   'state TEXT NOT NULL, updated REAL NOT NULL, next_at REAL NOT NULL, '
                   'lease_until REAL NOT NULL, payload TEXT NOT NULL)')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_request_receipts ('
                   'request_id TEXT PRIMARY KEY, job_id TEXT NOT NULL, namespace TEXT NOT NULL, '
                   'principal TEXT NOT NULL, generation INTEGER NOT NULL, started TEXT NOT NULL, finished TEXT)')

    def _transaction(self, operation):
        def transact(db):
            self.schema(db)
            return operation(db)
        return self.store.tx(transact)

    @staticmethod
    def _read(db, key):
        row = db.execute('SELECT payload FROM code_graph_index_jobs WHERE id=?', (key,)).fetchone()
        return json.loads(EngineeringCipher.decrypt(db, 'graph-index:' + key, row[0])) if row else None

    @staticmethod
    def _write(db, job):
        payload = EngineeringCipher.encrypt(db, 'graph-index:' + job['id'], json.dumps(job, separators=(',', ':')))
        db.execute('INSERT OR REPLACE INTO code_graph_index_jobs VALUES(?,?,?,?,?,?,?,?)',
                   (job['id'], job['namespace'], job['kind'], job['state'], job['updated_at'],
                    job.get('next_at', 0), job.get('lease_until', 0), payload))

    def _request_started(self, claimed, request_id, details):
        def save(db):
            job = self._read(db, claimed['id'])
            if (not job or job.get('namespace') != claimed['namespace'] or job.get('principal') != claimed['principal']
                    or job.get('generation') != claimed['generation'] or job.get('lease') != claimed.get('lease')
                    or job.get('state') != 'RUNNING' or self.now() >= min(job['deadline'], job['lease_until'])):
                raise PermissionError('Repository index request owner changed before dispatch')
            count = db.execute('SELECT COUNT(*) FROM code_graph_request_receipts '
                               'WHERE job_id=? AND generation=?',
                               (job['id'], job['generation'])).fetchone()[0]
            if count >= MAX_REQUEST_RECEIPTS:
                raise ValueError('Repository index request receipt capacity reached')
            value = {'physical_request_id': request_id, 'graph_job_id': job['id'],
                     'namespace': job['namespace'], 'principal': job['principal'],
                     'generation': job['generation'], 'request_role': details.get('request_role', 'GRAPH_API'),
                     'method': details['method'], 'path': details['path'],
                     'preparation_ms': details.get('preparation_ms', 0),
                     'queue_wait_ms': details.get('queue_wait_ms', 0),
                     'dispatch_preparation_ms': details.get('dispatch_preparation_ms', 0),
                     'observed_at_ms': int(self.now() * 1000), 'completion_authority': False}
            existing = db.execute('SELECT 1 FROM code_graph_request_receipts LIMIT 1').fetchone()
            encoded = EngineeringCipher.records(db, create=existing is None).encrypt(
                'graph-request:' + request_id + ':started', json.dumps(value, sort_keys=True, separators=(',', ':')))
            db.execute('INSERT INTO code_graph_request_receipts VALUES(?,?,?,?,?,?,NULL)',
                       (request_id, job['id'], job['namespace'], job['principal'], job['generation'], encoded))
        self._transaction(save)

    def _request_finished(self, claimed, request_id, details):
        value = {'physical_request_id': request_id, 'graph_job_id': claimed['id'],
                 'generation': claimed['generation'], 'status': details.get('status'),
                 'success': details.get('success') is True,
                 'response_headers_ms': details.get('response_headers_ms'),
                 'transport_and_decode_ms': details.get('transport_and_decode_ms', 0),
                 'observed_at_ms': int(self.now() * 1000), 'completion_authority': False}
        def save(db):
            encoded = EngineeringCipher.records(db).encrypt(
                'graph-request:' + request_id + ':finished', json.dumps(value, sort_keys=True, separators=(',', ':')))
            changed = db.execute('UPDATE code_graph_request_receipts SET finished=? '
                                 'WHERE request_id=? AND job_id=? AND namespace=? AND principal=? '
                                 'AND generation=? AND finished IS NULL',
                                 (encoded, request_id, claimed['id'], claimed['namespace'], claimed['principal'],
                                  claimed['generation'])).rowcount
            if changed != 1:
                raise ValueError('Repository index request receipt could not be retained')
        self._transaction(save)

    @staticmethod
    def _request_page(db, job, after, limit):
        rows = db.execute('SELECT rowid,request_id,started,finished FROM code_graph_request_receipts '
                          'WHERE job_id=? AND namespace=? AND principal=? AND generation=? AND rowid>? '
                          'ORDER BY rowid LIMIT ?',
                          (job['id'], job['namespace'], job['principal'], job['generation'], after, limit + 1)).fetchall()
        cipher = EngineeringCipher.records(db) if rows else None
        requests_page = []
        for sequence, request_id, started, finished in rows[:limit]:
            admission = json.loads(cipher.decrypt('graph-request:' + request_id + ':started', started))
            result = json.loads(cipher.decrypt('graph-request:' + request_id + ':finished', finished)) if finished else None
            if (admission.get('physical_request_id') != request_id or admission.get('graph_job_id') != job['id']
                    or admission.get('namespace') != job['namespace'] or admission.get('principal') != job['principal']
                    or admission.get('generation') != job['generation']
                    or result is not None and (result.get('physical_request_id') != request_id
                                               or result.get('graph_job_id') != job['id']
                                               or result.get('generation') != job['generation'])):
                raise ValueError('Repository index request receipt identity changed')
            requests_page.append({'sequence': sequence, 'started': admission, 'finished': result,
                                  'completion_authority': False})
        return {'schema': 'github.graph-index-requests.v1', 'graph_job_id': job['id'],
                'generation': job['generation'], 'requests': requests_page,
                'after': rows[min(limit, len(rows)) - 1][0] if rows else after,
                'has_more': len(rows) > limit, 'completion_authority': False}

    def _scope(self, principal, request):
        if not getattr(self.service, 'authorized', lambda value: True)(principal):
            raise PermissionError('Repository map access was revoked')
        namespace, _, _, _ = self.service.authorize(principal, request)
        return namespace, self._key(namespace, request['commit_sha'])

    @staticmethod
    def _key(namespace, commit_sha):
        return 'graph_index_' + identity('durable-index-v1', namespace, commit_sha)

    @staticmethod
    def _request(request):
        result = {name: request[name] for name in ('repository', 'branch', 'commit_sha')}
        if 'github_host' in request:
            result['github_host'] = request['github_host']
        paths = request.get('paths', [])
        if (not isinstance(paths, list) or len(paths) > 100 or any(
                not isinstance(path, str) or not 1 <= len(path) <= 400 or path.startswith('/')
                or '\\' in path or any(ord(char) < 32 for char in path) or '..' in path.split('/') for path in paths)):
            raise ValueError('Invalid index priority paths')
        if paths:
            result['paths'] = list(dict.fromkeys(paths))
        return result

    @staticmethod
    def view(job):
        if not job:
            return None
        fields = ('id', 'state', 'generation', 'request_id', 'accepted_request_ids', 'created_at', 'updated_at',
                  'completed_files', 'total_files', 'failed_files', 'unsupported_files', 'partial_files',
                  'coverage_complete', 'processing_complete', 'batches', 'error_code', 'retry_at',
                  'failure', 'cursor_reconciliations', 'deadline')
        result = {name: job.get(name) for name in fields}
        state, code = job['state'], job.get('error_code')
        next_at = reason = action = None
        if state in {'QUEUED', 'INTERRUPTED'}:
            # Both the scheduler and clients use the same Unix-second deadlines.
            # A slot is still required after this time, so this is not an ETA.
            next_at = min(max(job['next_at'], job.get('retry_at') or 0), job['deadline'])
            reason = job.get('rate_wait_code') or code or ('INDEX_INTERRUPTED' if state == 'INTERRUPTED' else 'INDEX_WORKER')
            action = {
                'INDEX_CURSOR_CHANGED': 'REFRESH_SAME_REVISION_CURSOR',
                'INDEX_BATCH_STALLED': 'REFRESH_SAME_REVISION_CURSOR',
                'INDEX_MEMORY_PRESSURE': 'WAIT_FOR_HOST_MEMORY',
                'INDEX_CONNECTION_UNAVAILABLE': 'WAIT_FOR_CONNECTION',
                'INDEX_RATE_LIMIT_WAIT': 'WAIT_FOR_RATE_RESET',
                'INDEX_CAPACITY_RESERVED': 'WAIT_FOR_RATE_RESET'
            }.get(reason, 'WAIT_FOR_INDEX')
        elif state == 'FAILED':
            action = ('RETRY_INDEX' if code == 'INDEX_CONNECTION_UNAVAILABLE' else
                      (job.get('failure') or {}).get('recovery_action') or 'INSPECT_INDEX_CHECKPOINT')
        elif state == 'PAUSED':
            action = 'RESUME_INDEX'
        return dict(result, next_attempt_at=next_at, queue_reason=reason, recovery_action=action)

    def status(self, principal, request):
        namespace, _ = self._scope(principal, request)
        return self.status_in_scope(namespace, request['commit_sha'],
                                    receipt_after=request.get('request_receipt_after'),
                                    receipt_limit=request.get('request_receipt_limit'))

    def status_in_scope(self, namespace, commit_sha, *, receipt_after=None, receipt_limit=None):
        # The caller has already authorized this namespace and revision during this request.
        key = self._key(namespace, commit_sha)
        def read(db):
            job = self._read(db, key)
            result = self.view(job)
            if result is not None and receipt_limit is not None:
                result['physical_requests'] = self._request_page(db, job, receipt_after or 0, receipt_limit)
            return result
        return self._transaction(read)

    def handle(self, principal, request):
        with self._admission_lock():
            if self._draining():
                raise TimeoutError('Repository indexing admission is draining')
        namespace, key = self._scope(principal, request)
        action = request.get('job_action', 'start')
        if action not in {'start', 'cancel', 'pause', 'resume'}:
            raise ValueError('Unknown index job action')
        if action != 'start' and request.get('job_id') != key:
            raise ValueError('Index job does not match this repository revision')
        generation = request.get('job_generation')
        if action != 'start' and (type(generation) is not int or generation < 1):
            raise ValueError('An observed index job generation is required')
        retained_request = self._request(request)
        request_id = request.get('request_id') or identity('graph-index-request', key, action, bool(request.get('retry_failed')), generation,
                                                          *([retained_request['paths']] if retained_request.get('paths') else []))
        if not isinstance(request_id, str) or not re.fullmatch(r'[A-Za-z0-9_.:-]{1,128}', request_id):
            raise ValueError('Invalid index request identity')
        retry_failed = request.get('retry_failed') is True
        request_digest = identity(namespace, retained_request, action, retry_failed, generation)
        now = self.now()

        def mutate(db):
            job = self._read(db, key)
            retry_at = (job or {}).get('retry_at')
            rate_wait = {'retry_at': retry_at, 'rate_wait_code': job.get('rate_wait_code', job.get('error_code'))} \
                if retry_at is not None and retry_at > now else None
            if job and request_id in job.get('request_digests', {}):
                if job['request_digests'][request_id] != request_digest:
                    raise ValueError('Index request identity was reused for a different operation')
                return job
            if action != 'start':
                if not job:
                    raise ValueError('Index job is unavailable')
                if generation != job['generation']:
                    raise ValueError('Index job generation changed; inspect status before continuing')
                if action == 'cancel':
                    job.update(state='CANCELLED', lease=None, lease_until=0, error_code=None)
                elif action == 'pause' and job['state'] not in TERMINAL:
                    job.update(state='PAUSED', lease=None, lease_until=0)
                elif action == 'resume' and job['state'] in {'PAUSED', 'INTERRUPTED', 'FAILED'}:
                    job.update(state='QUEUED', lease=None, lease_until=0, next_at=now, error_code=None, attempts=0,
                               deadline=now + 24 * 3600, batches=0, generation=job['generation'] + 1, retry_at=None,
                               failure=None, cursor_reconciliations=0)
            elif not job or job['state'] in TERMINAL or job['state'] in {'PAUSED', 'INTERRUPTED'}:
                if not job and db.execute('SELECT COUNT(*) FROM code_graph_index_jobs').fetchone()[0] >= MAX_JOBS:
                    raise ValueError('Saved repository index job capacity reached')
                # A fresh request reconciles the current snapshot in the worker.
                # A historical completion cannot prove an evicted or invalidated
                # snapshot still exists. Replays were returned above without work.
                job = {'id': key, 'namespace': namespace, 'kind': self.kind, 'principal': principal,
                       'request': retained_request, 'state': 'QUEUED', 'generation': (job or {}).get('generation', 0) + 1,
                       'created_at': now, 'updated_at': now, 'next_at': now, 'lease': None, 'lease_until': 0,
                       'deadline': now + 24 * 3600, 'batches': 0, 'attempts': 0, 'retry_pending': retry_failed,
                       'retry_outcome_unknown': False, 'retry_baseline': None,
                       'request_digests': {}, 'completed_files': None, 'total_files': None, 'failed_files': None,
                       'unsupported_files': None, 'partial_files': None, 'processing_complete': False,
                       'coverage_complete': None, 'error_code': None, 'retry_at': None, 'rate_wait_code': None}
            if retained_request.get('paths') and action in {'start', 'resume'}:
                paths = list(dict.fromkeys(retained_request['paths'] + job['request'].get('paths', [])))
                if len(paths) > 100:
                    raise ValueError('Retained index priority capacity reached')
                job['request']['paths'] = paths
            if rate_wait and job['state'] == 'QUEUED':
                # Control requests may renew the work budget, but cannot erase an
                # observed rate deadline after the in-memory governor restarts.
                job.update(rate_wait, next_at=min(retry_at, job['deadline']), error_code=rate_wait['rate_wait_code'])
            job['request_digests'][request_id] = request_digest
            job['request_digests'] = dict(list(job['request_digests'].items())[-16:])
            job.update(request_id=request_id, accepted_request_ids=list(job['request_digests']), updated_at=now)
            self._write(db, job)
            return job

        # Authorization can perform bounded network reads. Recheck admission
        # after those reads, before saving or starting any accepted work.
        with self._admission_lock():
            if self._draining():
                raise TimeoutError('Repository indexing admission is draining')
            job = self._transaction(mutate)
            maintenance = getattr(self.service, '_maintenance', None)
            if maintenance is not None and action == 'start' and not request.get('maintenance_request'):
                maintenance.observe(principal, namespace, request, request['commit_sha'])
            self.start()
            self.wake.set()
        # The receipt is sufficient to reconcile acceptance even before the first
        # source batch creates a snapshot. Graph coverage still comes from status.
        return {'repository': request['repository'], 'branch': request['branch'], 'commit_sha': request['commit_sha'],
                'status': 'INDEX_JOB_ACCEPTED', 'index_job': self.view(job), 'background': True}

    def start(self):
        with self.guard:
            if self.thread and self.thread.is_alive():
                return
            self.stop.clear()
            self.thread = threading.Thread(target=self._run, name='repository-index-' + self.kind, daemon=True)
            self.thread.start()

    def supervise(self):
        """Replace a lost coordinator, never a slow batch or a stopped service."""
        if self.thread is None or self.thread.is_alive():
            return False
        with self._admission_lock():
            if self._draining() or self.active_batches or self.thread is None or self.thread.is_alive():
                return False
            # The replacement must still pass the durable lease, retry and
            # authorization checks in _take and _step. It cannot reset a job.
            self.start()
            return True

    def close(self):
        with self._admission_lock():
            self.stop.set()
            self.wake.set()
        if self.thread and self.thread is not threading.current_thread():
            # HTTP/source reads are bounded. Retain the backend and journal
            # until that work has actually settled, including cancellation.
            self.thread.join()
        # A later lifecycle can disable durable storage after this worker was
        # created. Stop observation without initializing or writing a disabled
        # journal; a retained lease will reconcile after storage is available.
        if not self.store.runtime.GATEWAY_DURABLE_JOBS or not self.store.runtime.durable_job_initialized:
            return
        def release(db):
            for key, in db.execute("SELECT id FROM code_graph_index_jobs WHERE kind=? AND state='RUNNING'", (self.kind,)).fetchall():
                job = self._read(db, key)
                if job.get('owner') == self.owner:
                    job.update(state='INTERRUPTED', lease=None, lease_until=0, updated_at=self.now(), next_at=self.now())
                    self._write(db, job)
        self._transaction(release)

    def _take(self):
        now = self.now()
        def take(db):
            row = db.execute("SELECT id FROM code_graph_index_jobs WHERE kind=? AND next_at<=? AND "
                             "(state IN ('QUEUED','INTERRUPTED') OR (state='RUNNING' AND lease_until<=?)) "
                             'ORDER BY updated,id LIMIT 1', (self.kind, now, now)).fetchone()
            if not row:
                return None
            job = self._read(db, row[0])
            if now >= job['deadline'] or job['batches'] >= MAX_BATCHES:
                job.update(state='PAUSED', error_code='INDEX_BUDGET_REACHED', updated_at=now, lease=None, lease_until=0)
                self._write(db, job)
                return None
            if (job.get('retry_at') or 0) > now:
                # Shutdown can retain an observation before it releases the
                # execution lease. Never let an interrupted/expired lease bypass
                # that wait, even when its older next_at is already due.
                job.update(next_at=min(job['retry_at'], job['deadline']))
                self._write(db, job)
                return None
            if job.get('retry_at') is not None:
                # This claim passed the durable deadline above. Remove only
                # the expired quota observation before publishing RUNNING.
                if job.get('error_code') in {'INDEX_CAPACITY_RESERVED', 'INDEX_RATE_LIMIT_WAIT'}:
                    job.update(error_code=None, failure=None)
                job.update(retry_at=None, rate_wait_code=None)
            job.update(state='RUNNING', owner=self.owner, lease=uuid.uuid4().hex, lease_until=min(now + LEASE_SECONDS, job['deadline']),
                       updated_at=now)
            self._write(db, job)
            return job
        with self._admission_lock():
            if self._draining():
                return None
            return self._transaction(take)

    def _finish(self, claimed, **changes):
        def finish(db):
            job = self._read(db, claimed['id'])
            if not job or job.get('lease') != claimed['lease'] or job['state'] != 'RUNNING':
                return
            updates = dict(changes)
            now = self.now()
            if now >= job['deadline']:
                job.update(state='PAUSED', error_code='INDEX_BUDGET_REACHED', updated_at=now, lease=None, lease_until=0)
                self._write(db, job)
                return
            if now >= job['lease_until']:
                return  # An expired physical worker cannot renew or publish its result.
            if 'lease_until' in updates:
                updates['lease_until'] = min(updates['lease_until'], job['deadline'])
            retained_wait = job.get('retry_at') or 0
            if retained_wait > now and (updates.get('retry_at', retained_wait) or 0) < retained_wait:
                # A late response from another lease can arrive after this
                # worker computed its checkpoint. Commit progress atomically
                # without clearing/shortening that still-authoritative wait.
                updates.update(retry_at=retained_wait, rate_wait_code=job.get('rate_wait_code'))
            effective_wait = updates.get('retry_at', job.get('retry_at')) or 0
            if updates.get('state') in {'QUEUED', 'INTERRUPTED'} and effective_wait > now:
                updates['next_at'] = min(max(updates.get('next_at', job['next_at']), effective_wait), job['deadline'])
            job.update(updates, updated_at=now)
            if updates.get('state') != 'RUNNING':
                job.update(lease=None, lease_until=0)
            self._write(db, job)
        self._transaction(finish)

    def _owned(self, claimed):
        def owned(db):
            job = self._read(db, claimed['id'])
            return bool(job and job.get('lease') == claimed['lease'] and job['state'] == 'RUNNING'
                        and self.now() < min(job['deadline'], job['lease_until']))
        return not self.stop.is_set() and self._transaction(owned)

    def _heartbeat(self, claimed, finished):
        while not finished.wait(30) and not self.stop.is_set():
            try:
                if not self._owned(claimed):
                    return
                self._finish(claimed, state='RUNNING', lease_until=self.now() + LEASE_SECONDS)
            except Exception as error:
                logging.getLogger(__name__).warning('Repository index lease unavailable: %s', type(error).__name__)
                return

    @staticmethod
    def _progress(result):
        graph = result.get('graph') or result
        counts = graph.get('file_statuses') or {}
        return {'completed_files': graph.get('processed_files'), 'total_files': graph.get('expected_files'),
                'failed_files': counts.get('failed', 0) if 'file_statuses' in graph else None,
                'unsupported_files': counts.get('unsupported', 0) if 'file_statuses' in graph else None,
                'partial_files': counts.get('partial', 0) if 'file_statuses' in graph else None,
                'coverage_complete': graph.get('coverage_complete', graph.get('complete')),
                'processing_complete': result.get('has_more') is False}

    @staticmethod
    def _retry_evidence(result):
        graph = result.get('graph') or result
        return identity(graph.get('index_metrics'), graph.get('file_statuses'), graph.get('processed_files'),
                        graph.get('pending_files'), result.get('has_more'), result.get('index_cursor'))

    def _step(self, job):
        if not self._owned(job):
            return
        bind = getattr(getattr(self.service, 'backend', None), 'physical_owner', None)
        context = bind(GraphRequestObserver(self, job)) if callable(bind) else nullcontext()
        with context:
            return self._step_owned(job)

    def _step_owned(self, job):
        if not self._owned(job):
            return
        principal, request = job['principal'], job['request']
        namespace, _ = self._scope(principal, dict(request, action='status'))
        if namespace != job['namespace']:
            raise PermissionError('Repository graph account scope changed')
        status = self.service.execute(principal, dict(request, action='status', budget_bytes=4096), expected_scope=job['namespace'])
        if job.get('retry_outcome_unknown') and job.get('retry_baseline') == self._retry_evidence(status):
            # An unchanged old complete snapshot cannot establish whether the
            # requested retry reset or read any source. Do not silently replay it
            # or promote the old completion to this new generation's outcome.
            self._finish(job, state='FAILED', error_code='INDEX_RETRY_OUTCOME_UNKNOWN', processing_complete=False,
                         failure={'schema_version': 1, 'code': 'INDEX_RETRY_OUTCOME_UNKNOWN', 'stage': 'index_checkpoint',
                                  'commit_sha': request['commit_sha'], 'retryable': False,
                                  'recovery_action': 'INSPECT_INDEX_CHECKPOINT'})
            return
        if status.get('has_more') is False and not job['retry_pending']:
            self._finish(job, state='COMPLETED', error_code=None, retry_at=None, rate_wait_code=None,
                         retry_outcome_unknown=False, failure=None, cursor_reconciliations=0, **self._progress(status))
            return
        if job.get('error_code') == 'INDEX_MEMORY_PRESSURE' and job.get('memory_needed_bytes'):
            from v14.inference_resources import host_memory
            measured = host_memory()
            if not measured or measured['available_bytes'] - measured['reserve_bytes'] < job['memory_needed_bytes']:
                raise IndexFailure('INDEX_MEMORY_PRESSURE', needed_bytes=job['memory_needed_bytes'])
        arguments = dict(request, action='index', budget_bytes=4096)
        if job['retry_pending']:
            arguments['retry_failed'] = True
            # A stopped/lost call is reconciled through status on the next step;
            # never blindly reset failures again after dispatch may have occurred.
            self._finish(job, state='RUNNING', retry_pending=False, retry_outcome_unknown=True,
                         retry_baseline=self._retry_evidence(status))
        elif status.get('index_cursor'):
            arguments['index_cursor'] = status['index_cursor']
        if self.stop.is_set():
            self._finish(job, state='INTERRUPTED', next_at=self.now())
            return
        if not self._owned(job):
            return
        cancellation = getattr(self.service, '_cancellation', None)
        missing = object()
        previous = getattr(cancellation, 'check', missing)
        if cancellation is not None:
            cancellation.check = lambda: not self._owned(job)
        try:
            result = self.service.execute(principal, arguments, expected_scope=job['namespace'])
        finally:
            if cancellation is not None:
                if previous is missing:
                    del cancellation.check
                else:
                    cancellation.check = previous
        more = result.get('has_more')
        if type(more) is not bool:
            raise IndexFailure('INDEX_OUTCOME_UNAVAILABLE')
        if more and (not result.get('index_cursor') or result.get('index_cursor') == arguments.get('index_cursor')):
            raise IndexFailure('INDEX_BATCH_STALLED', cursor=arguments.get('index_cursor'))
        self._finish(job, state='QUEUED' if more else 'COMPLETED', next_at=self.now(), retry_pending=False,
                     retry_outcome_unknown=False, batches=job['batches'] + 1, attempts=0, error_code=None,
                     retry_at=None, rate_wait_code=None, failure=None, cursor_reconciliations=0, **self._progress(result))

    def _retain_rate_wait(self, claimed, retry_at, code):
        def retain(db):
            job = self._read(db, claimed['id'])
            if not job or job['namespace'] != claimed['namespace'] or job['generation'] != claimed['generation']:
                return None
            # A same-generation pause/cancel may have revoked the execution
            # lease. Retain only the observed quota deadline, never its state,
            # lease, progress, request acknowledgments or replay authority.
            if retry_at > (job.get('retry_at') or 0):
                job.update(retry_at=retry_at, rate_wait_code=code)
                self._write(db, job)
            return job['retry_at'], job.get('rate_wait_code') or code
        return self._transaction(retain)

    def _failure(self, job, error):
        # GraphService carries an actually observed rate response as the direct
        # cause of cancellation. Do not infer a wait from messages or arbitrary
        # exception chains, and do not discard it just because shutdown won.
        rate_error = error if isinstance(error, requests.HTTPError) else error.__cause__ if isinstance(error, InterruptedError) else None
        response = rate_error.response if isinstance(rate_error, requests.HTTPError) else None
        wait = GitHubApiGovernor.retry_delay(response.status_code, response.headers, self.now()) if response is not None else None
        retained = None
        if wait is not None:
            code = 'INDEX_CAPACITY_RESERVED' if getattr(rate_error, 'reason', None) == 'FOREGROUND_RESERVE' else 'INDEX_RATE_LIMIT_WAIT'
            retained = self._retain_rate_wait(job, self.now() + wait, code)
            if retained is None:
                return
        if isinstance(error, InterruptedError) or self.stop.is_set():
            next_at = min(retained[0], job['deadline']) if retained else self.now()
            self._finish(job, state='INTERRUPTED', next_at=next_at, error_code=None)
            return
        if wait is not None:
            # Keep the durable revision/cursor and release the worker until the
            # observed reset. A rate wait does not spend transport retry attempts
            # or revoke access; the next step reconciles status before indexing.
            retry_at, code = retained or (self.now() + wait, code)
            # Wake at the budget boundary even if the server wait is longer.
            # _take pauses expired jobs without dispatching; retry_at remains the
            # full observed wait so an explicit resume cannot bypass it.
            self._finish(job, state='QUEUED', next_at=min(retry_at, job['deadline']),
                         retry_at=retry_at, rate_wait_code=code, error_code=code)
            return
        if isinstance(error, IndexFailure):
            receipt = error.receipt(job['request']['commit_sha'])
            if error.code == 'INDEX_MEMORY_PRESSURE':
                self._finish(job, state='QUEUED', error_code=error.code, failure=receipt,
                             memory_needed_bytes=error.needed_bytes, next_at=min(self.now() + 60, job['deadline']))
                return
            reconciliations = job.get('cursor_reconciliations', 0) + 1
            retry = error.code in {'INDEX_CURSOR_CHANGED', 'INDEX_BATCH_STALLED'} and reconciliations <= 3
            # Reconcile a stalled source read through the pinned status endpoint
            # before another batch. An uncertain reset retains its durable
            # retry_baseline, so the next step can never repeat the reset.
            if retry:
                receipt['recovery_action'] = 'REFRESH_SAME_REVISION_CURSOR'
            self._finish(job, state='QUEUED' if retry else 'FAILED', error_code=error.code,
                         next_at=min(self.now() + min(5, reconciliations), job['deadline']), failure=dict(receipt, retryable=retry),
                         cursor_reconciliations=reconciliations)
            return
        transient = isinstance(error, (requests.RequestException, TimeoutError, OSError))
        if isinstance(error, (PermissionError, requests.exceptions.SSLError)):
            transient = False
        if isinstance(error, requests.HTTPError) and error.response is not None:
            transient = error.response.status_code in {408, 500, 502, 503, 504}
        attempt = job.get('attempts', 0) + 1
        code = 'INDEX_ACCESS_REVOKED' if isinstance(error, PermissionError) else 'INDEX_CONNECTION_UNAVAILABLE' if transient else 'INDEX_REQUEST_REJECTED' if isinstance(error, ValueError) else 'INDEX_FAILED'
        self._finish(job, state='QUEUED' if transient and attempt <= 5 else 'FAILED', attempts=attempt,
                     next_at=min(self.now() + min(30, 2 ** attempt), job['deadline']), error_code=code,
                     failure={'schema_version': 1, 'code': code, 'stage': 'index_batch',
                              'commit_sha': job['request']['commit_sha'],
                              'recovery_action': 'WAIT_FOR_CONNECTION' if transient else 'INSPECT_INDEX_REQUEST',
                              'retryable': transient and attempt <= 5})

    def _run(self):
        maintenance_retry = 0
        while not self.stop.is_set():
            try:
                maintenance = getattr(self.service, '_maintenance', None)
                if maintenance is not None and self.now() >= maintenance_retry:
                    with self._admission_lock():
                        maintain = not self._draining()
                        if maintain:
                            self.active_batches += 1
                    if maintain:
                        try:
                            maintenance.tick()
                        except Exception as error:
                            # A broken optional branch watch must not starve
                            # explicitly accepted, revision-pinned index jobs.
                            maintenance_retry = self.now() + 60
                            logging.getLogger(__name__).warning('Repository watch unavailable: %s', type(error).__name__)
                        finally:
                            with self._admission_lock():
                                self.active_batches -= 1
                with self._admission_lock():
                    job = None if self._draining() else self._take()
                    if job:
                        self.active_batches += 1
                if job:
                    finished = threading.Event()
                    heartbeat = None
                    heartbeat_work = None
                    try:
                        # The lease writer may still be finishing after its
                        # coordinator's bounded join. Retain the state owner
                        # until this physical child has left its final commit.
                        state = getattr(self.store.runtime, 'gateway_service', None)
                        heartbeat_work = PhysicalStateCall(state, self._heartbeat, job, finished)
                        heartbeat = threading.Thread(target=heartbeat_work, daemon=True)
                        heartbeat.start()
                        self._step(job)
                    except Exception as error:
                        self._failure(job, error)
                    finally:
                        finished.set()
                        if heartbeat is not None and heartbeat.ident is not None:
                            heartbeat.join(1)
                        if heartbeat_work is not None:
                            heartbeat_work.abandon()
                        with self._admission_lock():
                            self.active_batches -= 1
                    continue
            except Exception as error:
                logging.getLogger(__name__).warning('Repository index checkpoint unavailable: %s', type(error).__name__)
            self.wake.wait(1)
            self.wake.clear()
