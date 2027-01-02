"""Bounded admission and worker accounting, independent of model/tool policy."""
import asyncio
import contextvars
import json
import os
import sqlite3
import threading
import time
import uuid
from contextlib import asynccontextmanager

from fastapi.responses import JSONResponse
from v14.deadlines import DeadlineExceeded, request_deadline
from v14.state_lock import PhysicalStateCall, StateDirectoryLock, current_state_owner, state_to_thread
from v14.execution_lanes import ExecutionLane, controls


_ownership_scope = contextvars.ContextVar('gateway_state_ownership_scope', default=None)
_retained_state_locks = set()


class ServiceState:
    QUEUE_MONITOR_INTERVAL = 5
    ORPHAN_GRACE = 15

    def __init__(self, max_workers=2, max_queued=64):
        self.max_workers = max_workers
        self.max_queued = max_queued
        self.instance_id = uuid.uuid4().hex
        self.lock = threading.RLock()
        self.capacity = threading.Condition(self.lock)
        self.pending = {}
        self.preparing_models = {}
        self.recovery_tasks = set()
        self.recovering_jobs = set()
        self.queue_recoveries = 0
        self.queue_expirations = 0
        self.monitor_healthy = None
        self._startup_recovery = None
        self._retiring = False
        self.recovery_lane = ExecutionLane(max_workers, 'gateway-recovery')
        self.recovery_controls = ExecutionLane(1, 'gateway-recovery-control')
        self.capability_reads = ExecutionLane(2, 'gateway-capabilities')
        self.draining = False
        self.workers = {}
        self.active_requests = 0
        self.maintenance_generation = 0
        self.rejected = 0
        self.runtime = None
        self.physical_calls = set()
        self.state_closing = False
        self.authorized = lambda principal: True

    def _track_state_call(self, call):
        with self.lock:
            if self.state_closing and self.draining:
                raise RuntimeError('Gateway state ownership is retiring; no new writer may start')
            self.physical_calls.add(call)

    def _untrack_state_call(self, call):
        with self.lock:
            self.physical_calls.discard(call)

    def _physical_writers_active(self, runtime):
        # This check never reads SQLite or waits for a writer's application
        # lock. Contention is an active writer, not evidence of quiescence.
        if not self.lock.acquire(blocking=False):
            return True
        try:
            if self.workers or self.pending or self.physical_calls or self.active_requests:
                return True
        finally:
            self.lock.release()
        if not controls.idle() or not self.recovery_lane.idle() or not self.recovery_controls.idle() or not self.capability_reads.idle():
            return True
        engineering = getattr(runtime, 'gateway_engineering', None)
        preparation = getattr(runtime, 'gateway_model_preparation', None)
        components = [engineering, getattr(engineering, 'copilot', None),
                      getattr(runtime, 'gateway_debug', None), getattr(runtime, 'gateway_benchmarks', None)]
        components.extend(getattr(getattr(engineering, name, None), '_index_jobs', None) for name in ('graph', 'public_graph'))
        threads = [getattr(component, 'thread', None) for component in components]
        threads.append(getattr(preparation, 'observation_thread', None))
        repository = getattr(engineering, 'repository_lifecycle', None)
        threads.append(getattr(repository, 'heartbeat', None))
        if any(isinstance(thread, threading.Thread) and thread.is_alive() for thread in threads):
            return True
        for component, attribute in ((repository, 'active'), (preparation, 'running')):
            guard = getattr(component, 'lock', None)
            if guard is not None:
                if not guard.acquire(blocking=False):
                    return True
                try:
                    if getattr(component, attribute, None):
                        return True
                finally:
                    guard.release()
        return False

    def _retire_state_lock(self, runtime, state_lock):
        if state_lock is None:
            return
        # A process-owned reference survives a cancelled/closed asyncio loop.
        # Shutdown stays bounded; only this physical reaper releases ownership.
        _retained_state_locks.add(state_lock)
        def release_when_finished():
            while True:
                try:
                    active = self._physical_writers_active(runtime)
                except BaseException:
                    return  # Unknown completion retains the lock until exit.
                if not active:
                    state_lock.release()
                    _retained_state_locks.discard(state_lock)
                    return
                time.sleep(.02)
        if not self._physical_writers_active(runtime):
            state_lock.release()
            _retained_state_locks.discard(state_lock)
        else:
            threading.Thread(target=release_when_finished, name='gateway-state-retirement', daemon=True).start()

    def ownership_lifespan(self, runtime, existing):
        """Own state before nested services start and through their finalizers."""
        @asynccontextmanager
        async def owned(app):
            state_lock = None
            database_path = getattr(runtime, 'GATEWAY_JOB_DB_PATH', None)
            if database_path:
                state_lock = StateDirectoryLock(database_path)
                # File acquisition is nonblocking; do not orphan a successful
                # background acquisition when its asyncio observer is cancelled.
                state_lock.acquire()
            with self.lock:
                self.state_closing = False
            marker = _ownership_scope.set(self)
            work_marker = current_state_owner.set(self)
            try:
                async with existing(app):
                    yield
            finally:
                self.begin_drain()
                with self.lock:
                    self.state_closing = True
                _ownership_scope.reset(marker)
                current_state_owner.reset(work_marker)
                self._retire_state_lock(runtime, state_lock)
        return owned

    def snapshot(self):
        with self.lock:
            result = {'draining': self.draining, 'activeWorkers': len(self.workers),
                      'queueMonitorHealthy': self.monitor_healthy,
                      'orphanedWorkersRescheduled': self.queue_recoveries,
                      'undispatchedJobsExpired': self.queue_expirations,
                      'preparingModels': len(self.preparing_models),
                      'queuedWorkers': len(self.pending), 'activeRequests': self.active_requests,
                      'maxWorkers': self.max_workers, 'maximumQueuedWorkers': self.max_queued, 'rejectedWorkers': self.rejected,
                      'queueAvailable': False}
        runtime = self.runtime
        if runtime is not None and getattr(runtime, 'GATEWAY_DURABLE_JOBS', False) and getattr(runtime, 'durable_job_initialized', False):
            journal = getattr(runtime, 'gateway_conversations', None)
            if journal is not None:
                try:
                    pending = journal.read(lambda db: db.execute("SELECT COUNT(*) FROM gateway_generation_admissions WHERE dispatch_state='queued'").fetchone()[0])
                    result.update(queuedWorkers=max(result['queuedWorkers'], pending),
                                  queueAvailable=not result['draining'] and pending < self.max_queued and getattr(runtime, 'durable_write_healthy', True))
                except (OSError, ValueError, RuntimeError, sqlite3.Error):
                    pass
        return result

    def queue_observations(self, now):
        from v14.queue_observation import observation, revision
        with self.capacity:
            if self.draining:
                return {}
            ordered = [value[1] for _, value in sorted(self.pending.items(), key=lambda item: item[1])]
            stamp = revision(self.instance_id, ordered)
            return {job_id: observation(index + 1, 'generation_workers', self.instance_id, stamp, now, 'generation')
                    for index, job_id in enumerate(ordered) if ordered.count(job_id) == 1}

    def model_preparation_observations(self):
        with self.capacity:
            return set() if self.draining else set(self.preparing_models.values())

    def install(self, runtime):
        self.runtime = runtime
        runtime.gateway_draining = False
        runtime.gateway_durable_queue_installed = True
        runtime.gateway_max_queued = self.max_queued
        from v14.model_lifecycle import ModelResidency, transient_preparation
        residency = ModelResidency()
        runtime.gateway_model_residency = residency
        original = runtime.process_chat_payload
        def bounded(payload, cancel_event=None, progress_callback=None, hard_cancel_event=None):
            key = uuid.uuid4().hex
            job_id = payload.get('_gateway_job_id') if isinstance(payload, dict) else None
            journal = getattr(runtime, 'gateway_conversations', None)
            durable = journal.pending_generation(job_id) if journal and job_id and getattr(runtime, "GATEWAY_DURABLE_JOBS", False) else None
            if durable:
                from v14.conversations import GenerationCheckpointChanged, generation_route
                def rejected_checkpoint(error):
                    return 409, {'error': dict(error.error_payload(), code='queued_task_changed')}
                try:
                    route = generation_route(durable, payload)
                except GenerationCheckpointChanged as error:
                    return rejected_checkpoint(error)
                with runtime.job_registry_lock:
                    current = runtime.job_registry.get(job_id) or {}
                    admitted_generation = current.get('generation')
                    if (current.get('_queue_recovered') is not None
                            and current['_queue_recovered'] is current.get('_hard_cancel_event')
                            and hard_cancel_event is not current['_queue_recovered']):
                        # A delayed original submitter cannot finish the job on
                        # behalf of a recovery worker that now owns this turn.
                        return 409, {'_gateway_deferred': True, 'error': {
                            'code': 'queued_worker_replaced', 'message': 'Follow the original accepted job for its result.'}}
                    # Retain physical entry independently of the asyncio observer.
                    # A later segment has its own hard-cancel signal.
                    current['_queue_worker_entered'] = current.get('_hard_cancel_event')
            try:
                deadline = request_deadline(payload)
                if durable:
                    # Include the persisted queue wait, including a process restart.
                    remaining = max(0.0, durable['deadline'] - time.time())
                else:
                    remaining = deadline.require_time()
            except (ValueError, DeadlineExceeded):
                return 400, {'error': {'code': 'invalid_request', 'message': 'Invalid gateway run deadline'}}
            exclusive = None
            if isinstance(payload, dict):
                exclusive = (payload.get('gateway') or {}).get('exclusive_execution')
                if exclusive is not None:
                    from v14.exclusive_contract import verify
                    try:
                        if not durable:
                            raise ValueError('Exclusive execution requires durable admission')
                        verify(exclusive, principal=durable['principal'],
                               installation=journal.gateway_id(), model=payload.get('model'))
                        metadata = payload['gateway']
                        with runtime.job_registry_lock:
                            retained = runtime.job_registry.get(job_id) or {}
                            if (exclusive.get('command_id') != metadata.get('command_id')
                                    or exclusive.get('profile_id') != metadata.get('profile_id')
                                    or exclusive.get('budget') != (metadata.get('budget') or {})
                                    or retained.get('policy_hash') != exclusive.get('hash')):
                                raise ValueError('Exclusive execution no longer matches its durable admission')
                        if payload.get('tools') or payload.get('functions') or payload.get('tool_choice') != 'none':
                            raise ValueError('Exclusive execution cannot dispatch client tools')
                    except ValueError as error:
                        return 409, {'error': {'code': 'exclusive_contract_invalid', 'message': str(error)}}
                payload.pop('gateway', None)
                # These server-owned fields already crossed the durable
                # binding check. They must not reach a model or tool.
                payload.pop('_gateway_observation_id', None)
                payload.pop('_gateway_local_only', None)
            expires = time.monotonic() + remaining
            with self.capacity:
                if durable and durable['dispatch_state'] == 'queued':
                    self.pending[key] = (durable['accepted_at'], job_id)
                    try:
                        while True:
                            if hard_cancel_event is not None and hard_cancel_event.is_set():
                                return 499, {'error': {'code': 'cancelled', 'message': 'Cancelled before dispatch'}}
                            if time.monotonic() >= expires:
                                return 504, {'error': {'code': 'queue_deadline_exceeded', 'message': 'The admitted run deadline expired before dispatch'}}
                            if self.draining:
                                # Persisted, never-dispatched work is replayable on
                                # startup. No terminal result is fabricated here.
                                return 503, {'_gateway_deferred': True, 'error': {'code': 'gateway_restarting', 'message': 'Accepted job is retained for the next gateway process'}}
                            first = min(self.pending, key=lambda value: self.pending[value])
                            if len(self.workers) < self.max_workers and first == key:
                                self.workers[key] = (cancel_event, hard_cancel_event)
                                break
                            self.capacity.wait(.1)
                    finally:
                        self.pending.pop(key, None)
                        self.capacity.notify_all()
                elif self.draining or len(self.workers) >= self.max_workers:
                    self.rejected += 1
                    return 503, {'error': {'code': 'gateway_busy', 'message': 'Gateway capacity is occupied; retry later'}}
                else:
                    self.workers[key] = (cancel_event, hard_cancel_event)
            expired = threading.Event()
            def expire_run():
                expired.set()
                for signal in (cancel_event, hard_cancel_event):
                    if signal is not None:
                        signal.set()
            def queued_rejection():
                if durable:
                    from v14.conversations import fingerprint
                    if route != fingerprint([getattr(runtime, 'LLAMA_BASE', None), payload.get('model')]):
                        return 409, {'error': {'code': 'queued_execution_binding_changed', 'message': 'The accepted model route changed before dispatch; start a new reviewed request'}}
                    if not self.authorized(durable['principal']):
                        return 403, {'error': {'code': 'principal_revoked', 'message': 'The queued job lost execution authority before dispatch'}}
                    with runtime.job_registry_lock:
                        retained = runtime.job_registry.get(job_id) or {}
                        if retained.get('generation') != admitted_generation or retained.get('status') in {'completed', 'failed', 'interrupted'}:
                            return 409, {'error': {'code': 'job_generation_changed', 'message': 'The queued job no longer owns this generation'}}
                        if retained.get('cancellation_requested') or retained.get('status') in {'cancelled', 'canceled'}:
                            return 499, {'error': {'code': 'cancelled', 'message': 'Cancelled before dispatch'}}
                    if time.time() >= durable['deadline']:
                        return 504, {'error': {'code': 'queue_deadline_exceeded', 'message': 'The accepted job expired before dispatch'}}

            def validate_switch():
                # A wait or a backend probe may outlive this grant or generation.
                nonlocal rejection
                rejection = queued_rejection()
                if rejection:
                    raise InterruptedError('Queued job lost admission before model switch.')
                if allocation is not None and allocation[0] == 'ollama':
                    from v14.execution_binding import configured_route
                    if configured_route(runtime, 'OLLAMA')['runtime_config_revision'] != allocation[2]:
                        raise InterruptedError('Ollama changed before model switch.')

            rejection = allocation = None
            timer = None
            leased = False
            workload = None
            try:
                provider = str(getattr(runtime, 'GATEWAY_INFERENCE_PROVIDER', None) or
                               os.getenv('GATEWAY_INFERENCE_PROVIDER') or 'LLAMA').upper()
                preparation = getattr(runtime, 'gateway_model_preparation', None)
                if preparation is not None and provider in ('LLAMA', 'OLLAMA') and isinstance(payload, dict):
                    model = payload.get('model')
                    if not isinstance(model, str) or not model:
                        return 400, {'error': {'code': 'invalid_model', 'message': 'Select a model before starting.'}}
                    from v14.model_lifecycle import workload_residency, WorkloadSwitchError, text_workload
                    try:
                        validate_switch()
                        allocation = text_workload(runtime, model)
                        if allocation is not None:
                            lease = workload_residency(runtime).hold(allocation, expires,
                                lambda: hard_cancel_event is not None and hard_cancel_event.is_set(), lambda: self.draining,
                                validate=validate_switch, wait_for_renderer=True)
                            lease.__enter__()
                            workload = lease
                    except (WorkloadSwitchError, InterruptedError) as error:
                        if rejection:
                            return rejection
                        if hard_cancel_event is not None and hard_cancel_event.is_set():
                            return 499, {'error': {'code': 'cancelled', 'message': 'Cancelled before model loading.'}}
                        if time.monotonic() >= expires:
                            return 504, {'error': {'code': 'queue_deadline_exceeded',
                                                   'message': 'The job expired while waiting for the active model.'}}
                        return 503, {'error': {'code': 'workload_switch_wait', 'message': str(error)},
                                     '_gateway_deferred': bool(self.draining and durable)}
                if preparation is not None and provider == 'LLAMA' and isinstance(payload, dict):
                    leased = residency.acquire(model, expires,
                        lambda: hard_cancel_event is not None and hard_cancel_event.is_set(), lambda: self.draining)
                    if not leased:
                        return 503 if self.draining else 504, {'error': {'code': 'model_residency_wait_ended',
                            'message': 'Model preparation was interrupted before dispatch.'}, '_gateway_deferred': bool(self.draining and durable)}
                    if not durable:
                        from v14.queued_model_readiness import await_queued_model
                        outcome = await_queued_model(runtime, key, model, None, time.time() + remaining,
                            authorized=lambda _: True, draining=lambda: self.draining, cancelled=hard_cancel_event,
                            expires_at=expires, preparation=transient_preparation(runtime))
                        if outcome is not None:
                            return outcome
                if durable:
                    from v14.conversations import fingerprint
                    rejection = queued_rejection()
                    if rejection:
                        return rejection
                    # Model preparation is owned by the accepted Gateway job.
                    # No Android connection is required once this job is durable.
                    from v14.queued_model_readiness import await_queued_model
                    def preparing():
                        with self.capacity:
                            self.preparing_models[key] = (job_id, admitted_generation)
                    try:
                        readiness = await_queued_model(runtime, job_id, payload.get('model'), durable['principal'], durable['deadline'],
                                                       authorized=self.authorized, draining=lambda: self.draining,
                                                       cancelled=hard_cancel_event, expires_at=expires, on_preparing=preparing)
                    finally:
                        with self.capacity:
                            self.preparing_models.pop(key, None)
                    if readiness is not None:
                        return readiness
                    if not self.authorized(durable['principal']):
                        return 403, {'error': {'code': 'principal_revoked', 'message': 'The queued job lost execution authority before dispatch'}}
                    if route != fingerprint([getattr(runtime, 'LLAMA_BASE', None), payload.get('model')]):
                        return 409, {'error': {'code': 'queued_execution_binding_changed', 'message': 'The accepted model route changed before dispatch'}}
                    with runtime.job_registry_lock:
                        job = runtime.job_registry.get(job_id)
                        if job is None:
                            raise ValueError('The admitted worker lost its durable job')
                        if job.get('generation') != admitted_generation:
                            return 409, {'error': {'code': 'job_generation_changed', 'message': 'The queued worker no longer owns this job generation'}}
                        if self.draining and durable['dispatch_state'] == 'queued' and not job.get('cancellation_requested'):
                            return 503, {'_gateway_deferred': True, 'error': {'code': 'gateway_restarting', 'message': 'Accepted job retained for restart'}}
                        if job.get('cancellation_requested') or job.get('status') in {'cancelled', 'canceled'} or hard_cancel_event is not None and hard_cancel_event.is_set():
                            return 499, {'error': {'code': 'cancelled', 'message': 'Cancelled before dispatch'}}
                        if job.get('status') in {'completed', 'failed', 'interrupted'}:
                            return 409, {'error': {'code': 'terminal_job_not_resumable', 'message': 'The admitted job is already terminal'}}
                        if time.monotonic() >= expires or time.time() >= durable['deadline']:
                            return 504, {'error': {'code': 'queue_deadline_exceeded', 'message': 'The accepted job expired during model preparation'}}
                        prior = dict(job)
                        job.update(status='running', stage='starting', queue_reason=None,
                                   started_at=job.get('started_at') or time.time(),
                                   _claim_dispatch=True, run_deadline=durable['deadline'],
                                   _generation_guard=durable['binding_fingerprint'])
                        try:
                            runtime.durable_persist_job(job_id)
                        except Exception as error:
                            job.clear()
                            job.update(prior)
                            if isinstance(error, GenerationCheckpointChanged):
                                return rejected_checkpoint(error)
                            raise
                # Queueing, model preparation and the claim commit all consume
                # the original budget. Never start a fresh timer for that time.
                remaining = expires - time.monotonic()
                if durable:
                    remaining = min(remaining, durable['deadline'] - time.time())
                if remaining <= 0:
                    return 504, {'error': {'code': 'queue_deadline_exceeded', 'message': 'The admitted run deadline expired before dispatch'}}
                timer = threading.Timer(remaining, expire_run)
                timer.daemon = True
                timer.start()
                if exclusive is None:
                    return original(payload, cancel_event, progress_callback, hard_cancel_event)
                from v14.exclusive_contract import physical_observer, reasoning_ledger
                from v14.reasoning_policy import ReasoningLedger, ReasoningLimitError, run_text, needs_review
                from v14.execution_binding import ExecutionBindingError
                def persist_observation(kind, observation):
                    if not self.authorized(durable['principal']):
                        raise PermissionError('Exclusive execution authority was revoked')
                    with runtime.job_registry_lock:
                        current = runtime.job_registry.get(job_id)
                        if not current or current.get('generation') != admitted_generation:
                            raise ValueError('Exclusive execution generation changed')
                        previous = current.get('model_invocations', [])
                        previous_tools = current.get('exclusive_tool_receipts')
                        previous_reviews = current.get('exclusive_verifications')
                        previous_agents = current.get('exclusive_agent_receipts')
                        records = [dict(item) for item in previous]
                        if kind == 'begin':
                            if len(records) >= 128:
                                raise ValueError('Exclusive invocation budget exhausted')
                            records.append(observation)
                        elif kind == 'response':
                            matching = [row for row in records if row.get('invocation_id') == observation.get('invocation_id')
                                        and row.get('state') == 'DISPATCH_RESERVED']
                            if len(matching) != 1:
                                raise ValueError('No matching exclusive invocation')
                            matching[0].update(observation)
                        elif kind in {'tool_begin', 'tool_result'}:
                            receipts = list(current.get('exclusive_tool_receipts') or [])
                            if kind == 'tool_begin':
                                if len(receipts) >= 24:
                                    raise ValueError('Exclusive tool budget exhausted')
                                receipts.append(dict(observation, state='DISPATCH_RESERVED'))
                            else:
                                if not receipts or receipts[-1].get('call_id') != observation.get('call_id') or receipts[-1].get('state') != 'DISPATCH_RESERVED':
                                    raise ValueError('No matching exclusive tool receipt')
                                receipts[-1] = dict(observation, state='RESULT_OBSERVED')
                            current['exclusive_tool_receipts'] = receipts
                        elif kind == 'verification':
                            reviews = list(current.get('exclusive_verifications') or [])
                            if len(reviews) >= 2:
                                raise ValueError('Exclusive verification budget exhausted')
                            current['exclusive_verifications'] = reviews + [observation]
                        elif kind == 'agent':
                            agents = list(current.get('exclusive_agent_receipts') or [])
                            if len(agents) >= {'ultra': 16, 'pro': 5}.get(exclusive['level'], 1):
                                raise ValueError('Exclusive specialist budget exhausted')
                            current['exclusive_agent_receipts'] = agents + [observation]
                        else:
                            raise ValueError('Unknown exclusive receipt')
                        current['model_invocations'] = records
                        try:
                            runtime.durable_persist_job(job_id)
                        except Exception:
                            current['model_invocations'] = previous
                            if previous_tools is None:
                                current.pop('exclusive_tool_receipts', None)
                            else:
                                current['exclusive_tool_receipts'] = previous_tools
                            if previous_reviews is None:
                                current.pop('exclusive_verifications', None)
                            else:
                                current['exclusive_verifications'] = previous_reviews
                            if previous_agents is None:
                                current.pop('exclusive_agent_receipts', None)
                            else:
                                current['exclusive_agent_receipts'] = previous_agents
                            raise
                marker = physical_observer.set((exclusive, persist_observation))
                ledger_marker = reasoning_ledger.set(ReasoningLedger(exclusive['level'],
                    (runtime.job_registry.get(job_id) or {}).get('model_invocations') or []))
                try:
                    if exclusive['version'] == 3:
                        from v14.actions import current_gateway_job_id
                        from v14.exclusive_tools import run as exclusive_run
                        from v14.execution_binding import ExecutionBindingError
                        action_token = current_gateway_job_id.set(job_id)
                        try:
                            payload.pop('_gateway_job_id', None)
                            status, result = exclusive_run(runtime, payload, exclusive, persist_observation,
                                lambda: self.authorized(durable['principal']), cancel_event,
                                hard_cancel_event, progress_callback)
                        except ExecutionBindingError as error:
                            return error.status, {'error': error.error_payload(stage='exclusive_execution')}
                        except runtime.GatewayContractError as error:
                            return error.status, {'error': error.error_payload(job_id)}
                        except InterruptedError:
                            return 499, {'error': {'code': 'cancelled', 'message': 'Exclusive execution cancelled.'}}
                        finally:
                            current_gateway_job_id.reset(action_token)
                    elif exclusive['version'] == 4:
                        from v14.exclusive_vision import photo_session
                        from v14.execution_binding import ExecutionBindingError
                        try:
                            with photo_session(runtime, exclusive):
                                status, result = original(payload, cancel_event, progress_callback, hard_cancel_event)
                        except ExecutionBindingError as error:
                            return error.status, {'error': error.error_payload()}
                    elif (exclusive['version'] == 2 and ReasoningLedger(exclusive['level']).policy.reviewers
                          and needs_review(payload.get('messages', []))):
                        try:
                            from v14.exclusive_contract import load_text_checkpoint, save_text_checkpoint
                            with runtime.job_registry_lock:
                                current = dict(runtime.job_registry.get(job_id) or {})
                            checkpoint = (journal.read(lambda db: load_text_checkpoint(db, current))
                                          if current.get('reasoning_resume_checkpoint') else None)
                            if current.get('reasoning_resume_checkpoint') and checkpoint is None:
                                raise ValueError('The saved reasoning checkpoint is no longer valid')
                            def save_checkpoint(result):
                                with runtime.job_registry_lock:
                                    current = runtime.job_registry.get(job_id) or {}
                                    if current.get('generation') != admitted_generation or not self.authorized(durable['principal']):
                                        raise InterruptedError()
                                    save_text_checkpoint(journal, current, result)
                            status, result = run_text(runtime, payload, exclusive, persist_observation,
                                lambda: self.authorized(durable['principal']), cancel_event,
                                hard_cancel_event, progress_callback, checkpoint, save_checkpoint)
                        except InterruptedError:
                            return 499, {'error': {'code': 'cancelled', 'message': 'Execution cancelled.'}}
                        except ExecutionBindingError as error:
                            return error.status, {'error': error.error_payload(stage='exclusive_execution')}
                    else:
                        status, result = original(payload, cancel_event, progress_callback, hard_cancel_event)
                    if status == 200:
                        with runtime.job_registry_lock:
                            records = (runtime.job_registry.get(job_id) or {}).get('model_invocations') or []
                            observed = any(item.get('state') == 'RESPONSE_OBSERVED' for item in records)
                        if not observed:
                            return 502, {'error': {'code': 'EXCLUSIVE_INFERENCE_UNVERIFIED',
                                                   'message': 'No physical model response was recorded.'}}
                    return status, result
                except ReasoningLimitError:
                    return 422, {'error': {'code': 'REASONING_BUDGET_EXHAUSTED',
                                           'message': 'The reasoning allowance was exhausted before completion.'}}
                finally:
                    reasoning_ledger.reset(ledger_marker)
                    physical_observer.reset(marker)
            finally:
                if leased:
                    residency.release()
                if workload is not None:
                    workload.__exit__(None, None, None)
                if timer is not None:
                    timer.cancel()
                if expired.is_set():
                    runtime.logger.warning('Gateway run deadline expired; cancellation signals were sent')
                with self.capacity:
                    self.workers.pop(key, None)
                    self.capacity.notify_all()
        runtime.process_chat_payload = bounded

    @staticmethod
    def _worker_retained(runtime, job_id, signal):
        with runtime.singleflight_lock:
            worker = runtime.singleflight_workers.get(job_id)
            return worker is not None and not (
                worker.get('abandoned_before_submission') is True
                and worker.get('hard_cancel_event') is signal
                and not worker.get('physical_submitted')
                and worker.get('persistence_error') is None)

    def _monitor_admissions(self, runtime, journal):
        """Inspect live queue metadata off-loop. Never infer a lost worker from age alone."""
        if self.draining or not runtime.durable_job_initialized:
            return []
        now = time.time()
        with runtime.job_registry_lock:
            waiting = {key: (job.get('generation'), job.get('_hard_cancel_event'))
                       for key, job in runtime.job_registry.items()
                       if job.get('status') == 'queued' and job.get('generation') and job.get('principal_id')}
        if not waiting:
            return []
        # Avoid loading potentially large prompts on every tick. Only a proved
        # orphan is eligible to read its original payload for rescheduling.
        rows = journal.read(lambda db: db.execute(
            "SELECT job_id,principal,deadline FROM gateway_generation_admissions "
            "WHERE dispatch_state='queued' AND payload_json IS NOT NULL ORDER BY accepted_at,job_id").fetchall())
        candidates = []
        for job_id, principal, deadline in rows:
            if job_id not in waiting or self.draining:
                continue
            generation, hard = waiting[job_id]
            if deadline > now and self._worker_retained(runtime, job_id, hard):
                continue
            if not runtime.device_store.owns(job_id, principal):
                continue
            with runtime.job_registry_lock:
                job = runtime.job_registry.get(job_id) or {}
                if (job.get('status') != 'queued' or job.get('generation') != generation
                        or job.get('principal_id') != principal or job.get('_hard_cancel_event') is not hard
                        or self.draining or job.get('cancellation_requested')):
                    continue
                if deadline > now and (not getattr(runtime, 'SINGLEFLIGHT_ENABLED', False)
                        or hard is None or hard.is_set() or job.get('_queue_worker_entered') is hard
                        or job.get('_queue_recovered') is hard or job.get('model_invocations')
                        or now - (job.get('queued_at') or now) < self.ORPHAN_GRACE):
                    continue
                # Both journal records must still identify this generation.
                # Dispatch and cancellation acquire this same registry lock.
                saved = journal.read(lambda db: db.execute(
                    "SELECT j.public_json FROM gateway_generation_admissions a JOIN gateway_jobs j ON j.job_id=a.job_id "
                    "WHERE a.job_id=? AND a.principal=? AND a.deadline=? AND a.dispatch_state='queued' "
                    "AND a.payload_json IS NOT NULL AND j.status='queued'", (job_id, principal, deadline)).fetchone())
                try:
                    public = json.loads(saved[0]) if saved else {}
                except (TypeError, ValueError):
                    continue
                if (not isinstance(public, dict) or public.get('status') != 'queued'
                        or public.get('generation') != generation or public.get('principal_id') != principal
                        or public.get('job_id') != job_id or public.get('cancellation_requested')
                        or public.get('model_invocations')):
                    continue
                if deadline <= now:
                    # A saturated recovery lane must not keep later admissions alive forever.
                    runtime.finish_gateway_job(job_id, 504, {'error': {
                        'code': 'queue_deadline_exceeded', 'dispatch_state': 'not_dispatched',
                        'message': 'The queued request expired before generation. Check model readiness and worker capacity.'}},
                        expected_generation=generation)
                    if hard is not None:
                        hard.set()
                    self.queue_expirations += 1
                    continue
            row = journal.pending_generation(job_id)
            if (row and row['dispatch_state'] == 'queued' and row['principal'] == principal
                    and row['payload_json'] and row['deadline'] == deadline):
                candidates.append(dict(row, expected_generation=generation, expected_signal=hard))
        return candidates

    async def _monitor_queues(self, runtime):
        while True:
            await asyncio.sleep(self.QUEUE_MONITOR_INTERVAL)
            if self.draining or not getattr(runtime, 'durable_job_initialized', False):
                self.monitor_healthy = None
                continue
            try:
                await self.recover_queued(runtime, monitor=True)
                self.monitor_healthy = True
            except Exception as error:
                # A failed observation never permits a dispatch. Try again on
                # the next pass without disclosing request or credential data.
                if self.monitor_healthy is not False:
                    runtime.logger.warning('Queue observation unavailable: %s', type(error).__name__)
                self.monitor_healthy = False

    async def recover_queued(self, runtime, *, monitor=False):
        """Resume only committed admissions with proof no worker dispatched."""
        journal = getattr(runtime, 'gateway_conversations', None)
        if not journal or not getattr(runtime, 'GATEWAY_DURABLE_JOBS', False):
            return
        # A saturated HTTP control pool must not delay journal recovery. Keep
        # both SQLite reads off the event loop and fence the physical call.
        def owned_rows():
            if monitor:
                return self._monitor_admissions(runtime, journal)
            return [row for row in journal.pending_generation()
                    if runtime.device_store.owns(row['job_id'], row['principal'])]
        rows = await self.recovery_controls.call_state(self, owned_rows)
        from gateway_security import current_device
        from v14.conversations import GenerationCheckpointChanged, admission_context
        for row in rows:
            job_id = row['job_id']
            cancel, hard = threading.Event(), threading.Event()
            if monitor and (self.draining or self._worker_retained(runtime, job_id, row['expected_signal'])):
                continue
            with runtime.job_registry_lock:
                job = runtime.job_registry.get(job_id)
                if job is None or job.get('status') != 'queued':
                    continue
                if monitor:
                    expected = row['expected_signal']
                    if (job.get('generation') != row['expected_generation'] or job.get('principal_id') != row['principal']
                            or job.get('_hard_cancel_event') is not expected or expected.is_set()
                            or job.get('_queue_worker_entered') is expected or job.get('cancellation_requested')):
                        continue
                with self.lock:
                    if job_id in self.recovering_jobs:
                        continue
                    self.recovering_jobs.add(job_id)
                if job.get('cancellation_requested'):
                    hard.set()
                job.update(_cancel_event=cancel, _hard_cancel_event=hard, _durable_background_admitted=True)
                if monitor:
                    job['_queue_recovered'] = hard
                    self.queue_recoveries += 1
            def run(job_id=job_id, row=row, cancel=cancel, hard=hard, principal=row['principal'],
                    generation=job['generation'], command=job.get('command_id')):
                token = current_device.set(principal)
                context_token = admission_context.set(None)
                try:
                    try:
                        # Parse each row in its own worker. An unreadable request
                        # must not abort recovery of independent queued jobs.
                        try:
                            payload = json.loads(row['payload_json'])
                        except (TypeError, ValueError):
                            payload = None
                        if not isinstance(payload, dict):
                            result = {'error': dict(GenerationCheckpointChanged().error_payload(), code='queued_task_changed')}
                            code = 409
                        elif not journal.restore_generation_policy(row, payload, command):
                            code = 409
                            result = {'error': {'code': 'queued_execution_policy_unavailable',
                                'message': 'The original tool and model controls could not be verified after the update. '
                                           'Review the saved turn and submit a new request. No model or tool was called.',
                                'dispatch_state': 'not_dispatched', 'retryable': False}}
                        else:
                            payload['_gateway_job_id'] = job_id
                            code, result = runtime.process_chat_payload(payload, cancel, lambda event: runtime.update_gateway_job(job_id, event), hard)
                    except Exception as error:
                        runtime.finish_gateway_job(job_id, 500, None, error=error, expected_generation=generation)
                        return
                    runtime.finish_gateway_job(job_id, code, result, expected_generation=generation)
                    return code, result
                finally:
                    admission_context.reset(context_token)
                    current_device.reset(token)
            worker_entry = {'cancel_event': cancel, 'hard_cancel_event': hard,
                'clients': 0, 'created_at': row['accepted_at'], 'finished_at': None, 'job_mode': 'interactive'}
            physical_call = PhysicalStateCall(self, run)
            def completed(task, job_id=job_id, worker_entry=worker_entry, physical_call=physical_call):
                physical_call.abandon()
                if task.cancelled() and worker_entry.get('physical_submitted') and not worker_entry.get('physical_finished'):
                    # Observer cancellation does not retire the physical worker's
                    # ownership or permit a second recovery of the queued row.
                    worker_entry['hard_cancel_event'].set()
                    return
                self.recovery_tasks.discard(task)
                with self.lock:
                    self.recovering_jobs.discard(job_id)
                if not task.cancelled():
                    # A recovered worker owns its outcome just like an HTTP-
                    # admitted worker. Retain a failed final commit so a later
                    # observer cannot replace this execution after cache expiry.
                    worker_entry['persistence_error'] = task.exception()
                elif not worker_entry.get('physical_submitted') and not physical_call.started:
                    # abandon() fenced the unstarted callable. A cancelled
                    # observer alone never proves the physical work stopped.
                    with runtime.singleflight_lock:
                        worker_entry['abandoned_before_submission'] = True
                runtime.mark_singleflight_worker_finished(job_id, task)
                if worker_entry.get('persistence_error') is not None:
                    runtime.logger.error('Retained queued job finalization failed: %s', job_id)
            def physical_done(future, worker_entry=worker_entry, completed=completed):
                worker_entry['physical_finished'] = True
                worker_entry['persistence_error'] = future.exception() if not future.cancelled() else RuntimeError('Physical recovery was cancelled')
                task = worker_entry['task']
                if task.cancelled():
                    completed(task)
            # Reserve the original single-flight identity before allowing HTTP
            # admission. Desktop startup begins quiesced: no physical worker may
            # exit as deferred before the manager has opened the startup gate.
            async def start(call=physical_call, entry=worker_entry, done=physical_done, gate=self._startup_recovery):
                if gate is not None:
                    await gate.wait()
                    if self.draining:
                        return 503, {'_gateway_deferred': True}
                return await self.recovery_lane.call(call,
                    _on_submitted=lambda: entry.update(physical_submitted=True),
                    _on_physical_done=done)
            task = asyncio.create_task(start())
            worker_entry['task'] = task
            self.recovery_tasks.add(task)
            with runtime.singleflight_lock:
                runtime.singleflight_workers[job_id] = worker_entry
            task.add_done_callback(completed)

    def resume_admission(self, runtime):
        """Release the original startup observers; a retry never scans live submissions."""
        with self.lock:
            if self._retiring or self.state_closing:
                return False
            self.maintenance_generation += 1
            self.draining = runtime.gateway_draining = False
            self._release_startup_recovery()
            return True

    def _release_startup_recovery(self):
        """Called on the lifespan event loop, on verified resume or retirement."""
        gate, self._startup_recovery = self._startup_recovery, None
        if gate is not None:
            gate.set()

    def begin_drain(self):
        with self.lock:
            self._retiring = True
            self.draining = True
            if self.runtime is not None:
                self.runtime.gateway_draining = True
            self.capacity.notify_all()
            for signals in self.workers.values():
                for signal in signals:
                    if signal is not None:
                        signal.set()

    def lifespan(self, runtime, grace):
        @asynccontextmanager
        async def lifecycle(app):
            # Direct users retain the same ownership contract. The production
            # composition wraps the entire nested service tree in this owner.
            if _ownership_scope.get() is not self:
                async with self.ownership_lifespan(runtime, lifecycle)(app):
                    yield
                return
            with self.lock:
                self._retiring = False
                self.draining = os.getenv("GATEWAY_START_QUIESCED") == "1"
                runtime.gateway_draining = self.draining
                self._startup_recovery = asyncio.Event() if self.draining else None
            # Database validation and recovery must finish before HTTP admission.
            try:
                await state_to_thread(self, runtime.start_gateway_background_services)
                await self.recover_queued(runtime)
            except BaseException:
                runtime.startup_services_started = False
                self.begin_drain()
                self._release_startup_recovery()
                await state_to_thread(self, runtime.close_all_mcp_sessions)
                raise
            monitor = asyncio.create_task(self._monitor_queues(runtime)) if getattr(runtime, 'GATEWAY_DURABLE_JOBS', False) else None
            try:
                yield
            finally:
                self.begin_drain()
                self._release_startup_recovery()
                if monitor is not None:
                    monitor.cancel()
                    await asyncio.gather(monitor, return_exceptions=True)
                self.monitor_healthy = None
                deadline = time.monotonic() + grace
                while self.snapshot()['activeWorkers'] and time.monotonic() < deadline:
                    await asyncio.sleep(0.05)
                try:
                    await state_to_thread(self, runtime.close_all_mcp_sessions)
                finally:
                    runtime.startup_services_started = False
        return lifecycle


class LoadGuard:
    """Bound request bytes, upload time and concurrent chat streams before routing."""
    def __init__(self, app, config, state):
        self.app, self.config, self.state = app, config, state
        self.active = 0  # ASGI event-loop owned; no await between check and increment.

    async def __call__(self, scope, receive, send):
        marker = current_state_owner.set(self.state)
        try:
            return await self._call(scope, receive, send)
        finally:
            current_state_owner.reset(marker)

    async def _call(self, scope, receive, send):
        if scope['type'] != 'http' or scope.get('method') in {'GET', 'HEAD', 'OPTIONS'} or scope.get('path') in {'/gateway/admin/maintenance', '/gateway/admin/settings'}:
            return await self.app(scope, receive, send)
        body_limit = self.config.max_body_bytes
        # This owner-only file upload is admitted before LoadGuard. Preserve explicit operator caps.
        if (scope.get('method') == 'POST' and scope.get('path') in {'/gateway/3d/jobs', '/v1/gateway/3d/jobs'}
                and 'GATEWAY_MAX_BODY_BYTES' not in os.environ and body_limit == 16 * 1024 * 1024):
            from v14.mesh_comfy import MAX_REQUEST
            body_limit = MAX_REQUEST
        trace = uuid.uuid4().hex
        async def reject(code, status):
            headers = {'X-Gateway-Trace-ID': trace}
            if status == 503:
                headers['Retry-After'] = '2'
            if status == 413:
                # The guard rejects before routing; this is a request limit,
                # unlike Content-Length, which describes the error response.
                headers['X-Gateway-Max-Request-Bytes'] = str(body_limit)
            await JSONResponse({'error': {'code': code}, 'traceId': trace}, status_code=status,
                               headers=headers)(scope, receive, send)
        with self.state.lock:
            accepted = not self.state.draining and self.active < self.config.max_active_chats
            if accepted:
                self.active += 1
                self.state.active_requests += 1
        if not accepted:
            return await reject('gateway_busy', 503)
        try:
            chunks, size = [], 0
            deadline = time.monotonic() + self.config.body_timeout
            while True:
                if time.monotonic() >= deadline:
                    return await reject('request_body_timeout', 408)
                try:
                    message = await asyncio.wait_for(receive(), max(0.001, deadline - time.monotonic()))
                except asyncio.TimeoutError:
                    return await reject('request_body_timeout', 408)
                if message['type'] == 'http.disconnect':
                    return
                data = message.get('body', b'')
                size += len(data)
                if size > body_limit:
                    return await reject('request_body_too_large', 413)
                chunks.append(data)
                if not message.get('more_body', False):
                    break
            body = b''.join(chunks)
            delivered = False
            async def buffered_receive():
                nonlocal delivered
                if not delivered:
                    delivered = True
                    return {'type': 'http.request', 'body': body, 'more_body': False}
                return await receive()
            async def traced_send(message):
                if message['type'] == 'http.response.start':
                    message['headers'] = list(message.get('headers', [])) + [(b'x-gateway-trace-id', trace.encode())]
                await send(message)
            await self.app(scope, buffered_receive, traced_send)
        finally:
            with self.state.lock:
                self.active -= 1
                self.state.active_requests -= 1
