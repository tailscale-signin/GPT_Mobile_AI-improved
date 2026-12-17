"""Bounded per-backend admission with explicit interactive priority and aging."""
from __future__ import annotations

import contextvars
import copy
import threading
import time
import uuid
from collections import deque
from dataclasses import dataclass

from v14.execution_binding import ExecutionBindingError
from v14.inference_resources import MemoryObserver, admission, integer


admission_context = contextvars.ContextVar('gateway_inference_admission', default=None)
bound_invocation = contextvars.ContextVar('gateway_bound_invocation', default=None)
LANES = ('interactive', 'verification', 'background', 'maintenance')
LANE_ALIASES = {
    'verification': 'verification', 'verify': 'verification', 'test': 'verification', 'qualification': 'verification',
    'background': 'background', 'long': 'background', 'review': 'background',
    'retrieval': 'background', 'search': 'background', 'crawl': 'background',
    'maintenance': 'maintenance', 'index': 'maintenance', 'indexing': 'maintenance',
}


@dataclass
class Ticket:
    id: str
    lane: str
    created: float
    byte_length: int
    tokens: int
    memory_bytes: int
    memory_reservation: dict | None = None
    state: str = 'QUEUED'
    bypasses: int = 0
    job_id: str | None = None
    job_kind: str = 'generation'


class FairInferenceScheduler:
    def __init__(self, slots=1, *, max_queue=64, max_queue_bytes=32 * 1024 * 1024,
                 max_queue_tokens=4 * 1024 * 1024, interactive_burst=4,
                 background_age_seconds=30, clock=time.monotonic, memory=None):
        if type(slots) is not int or not 1 <= slots <= 8:
            raise ValueError('Invalid qualified slot count')
        self.slots, self.max_queue = slots, max_queue
        self.max_queue_bytes, self.max_queue_tokens = max_queue_bytes, max_queue_tokens
        self.interactive_burst, self.background_age_seconds = interactive_burst, background_age_seconds
        self.clock, self.memory = clock, memory
        self.condition = threading.Condition(threading.RLock())
        self.queues = {lane: deque() for lane in LANES}
        self.active = {}
        self.burst = 0
        self.completed = self.cancelled = self.rejected = 0
        self.resource_id = uuid.uuid4().hex

    def _next(self):
        heads = [self.queues[lane][0] for lane in LANES if self.queues[lane]]
        if not heads:
            return None
        preferred, oldest = heads[0], min(heads, key=lambda ticket: ticket.created)
        # The lane order gives foreground and verification work deterministic
        # priority. An older lower-priority stage still receives bounded progress
        # after a burst/aging boundary; active generation is never preempted.
        aged = self.clock() - oldest.created >= self.background_age_seconds
        return oldest if oldest is not preferred and (aged or self.burst >= self.interactive_burst) else preferred

    def _queued(self):
        return [ticket for lane in LANES for ticket in self.queues[lane]]

    def _observation(self):
        try:
            observed = self.memory() if self.memory else None
        except Exception:
            observed = None
        if not isinstance(observed, dict):
            return {'host': {}, 'backend': {}}
        # Existing host observers can retain their public callable contract.
        return observed if 'host' in observed else {'host': observed, 'backend': {}}

    def _measured(self, value):
        if not isinstance(value, dict) or value.get('origin') != 'MEASURED':
            return False
        stamp = value.get('observed_monotonic')
        return (type(stamp) in {int, float} and 0 <= self.clock() - stamp <= 5
                and integer(value.get('available_bytes')) and integer(value.get('reserve_bytes', 0)))

    def _memory_diagnostic(self, ticket, observed):
        """Explain the same admission decision without exposing request content."""
        if self.memory is None and ticket.memory_reservation is None:
            return None  # Standalone scheduler callers, not the production adapter.
        host, backend = observed.get('host', {}), observed.get('backend', {})
        def denied(reason, retry, domain, required=None, measurement=None):
            result = dict(reasonCode=reason, retryCondition=retry, capacityDomain=domain, failureCategory='CAPACITY')
            if required is not None:
                result['requiredBytes'] = required
            if self._measured(measurement):
                result.update(availableBytes=measurement['available_bytes'], reserveBytes=measurement.get('reserve_bytes', 0))
            return result
        measured_host = self._measured(host)
        active = list(self.active.values())
        required = ticket.memory_bytes + sum(value.memory_bytes for value in active)
        if measured_host:
            if required + host.get('reserve_bytes', 0) > host['available_bytes']:
                return denied('HOST_MEMORY_PRESSURE', 'HOST_CAPACITY_AVAILABLE', 'HOST', required, host)
        elif active or ticket.memory_bytes:
            return denied('HOST_MEMORY_UNMEASURED', 'FRESH_HOST_MEASUREMENT', 'HOST', required)
        reservations = [value.memory_reservation or {} for value in active] + [ticket.memory_reservation or {}]
        if any(value.get('backend_origin') != 'QUALIFIED_RUNTIME_MEASUREMENT' or not integer(value.get('backend_bytes')) for value in reservations):
            return denied('BACKEND_RESERVATION_UNQUALIFIED', 'ACTIVE_REQUEST_FINISHED', 'BACKEND') if active else None
        current = reservations[-1]
        if current.get('memory_domain') == 'HOST':
            if not measured_host:
                return denied('HOST_MEMORY_UNMEASURED', 'FRESH_HOST_MEASUREMENT', 'HOST', required)
            if any(value.get('memory_domain') != 'HOST' for value in reservations):
                return denied('MEMORY_DOMAIN_CONFLICT', 'CONFLICTING_ALLOCATION_RELEASED', 'HOST')
            required += sum(value['backend_bytes'] for value in reservations)
            return denied('HOST_MEMORY_PRESSURE', 'HOST_CAPACITY_AVAILABLE', 'HOST', required, host) if required + host.get('reserve_bytes', 0) > host['available_bytes'] else None
        if not self._device_observed(backend, reservations):
            # A known device requirement needs its own fresh, bound headroom,
            # including the first request with a zero-byte host allocation.
            return denied('DEVICE_MEMORY_UNMEASURED' if not self._measured(backend) else 'DEVICE_MEASUREMENT_MISMATCH',
                          'FRESH_BOUND_DEVICE_MEASUREMENT', 'DEVICE')
        required = sum(value['backend_bytes'] for value in reservations)
        return denied('DEVICE_MEMORY_PRESSURE', 'DEVICE_CAPACITY_AVAILABLE', 'DEVICE', required, backend) if required + backend.get('reserve_bytes', 0) > backend['available_bytes'] else None

    def _device_observed(self, backend, reservations):
        matching = ('backend_endpoint_identity', 'requested_model_id', 'profile_digest')
        if not reservations or not self._measured(backend):
            return False
        current = reservations[-1]
        return (all(value.get('memory_domain') == 'DEVICE' and value.get('backend_origin') == 'QUALIFIED_RUNTIME_MEASUREMENT'
                    and integer(value.get('backend_bytes')) for value in reservations)
                and all(current.get(key) is not None and backend.get(key) == current[key] for key in matching)
                and all(all(value.get(key) == current[key] for key in matching) for value in reservations))

    def _fitting(self):
        preferred = self._next()
        if preferred is None:
            return None, None, None
        observed = self._observation()
        diagnostic = self._memory_diagnostic(preferred, observed)
        if diagnostic is None:
            return preferred, preferred, None
        # Smaller work may fit while a large allocation waits, but aging and a
        # bounded bypass count reserve its opportunity to make progress.
        if preferred.bypasses >= self.interactive_burst or self.clock() - preferred.created >= self.background_age_seconds:
            return preferred, None, diagnostic
        candidates = list(self.queues[preferred.lane])
        candidates.extend(ticket for lane in LANES if lane != preferred.lane for ticket in self.queues[lane])
        for candidate in candidates[:8]:
            if candidate is not preferred and self._memory_diagnostic(candidate, observed) is None:
                return preferred, candidate, diagnostic
        return preferred, None, diagnostic

    def acquire(self, mode, *, byte_length=0, tokens=0, memory_bytes=0, memory_reservation=None, timeout=20,
                cancelled=lambda: False, progress=lambda value: None, validate=lambda: None, job_id=None, job_kind='generation'):
        lane = LANE_ALIASES.get(str(mode).lower(), 'interactive')
        if any(not integer(value) for value in (byte_length, tokens, memory_bytes)):
            raise ValueError('Invalid inference reservation')
        if memory_reservation is not None and (not isinstance(memory_reservation, dict) or memory_reservation.get('host_bytes') != memory_bytes):
            raise ValueError('Invalid inference memory reservation')
        ticket = Ticket(uuid.uuid4().hex, lane, self.clock(), byte_length, tokens, memory_bytes, copy.deepcopy(memory_reservation))
        ticket.job_id, ticket.job_kind = job_id, job_kind
        deadline = ticket.created + timeout
        with self.condition:
            queued = self._queued()
            for dimension, occupied, requested, capacity in (
                    ('requests', len(queued), 1, self.max_queue),
                    ('bytes', sum(value.byte_length for value in queued), byte_length, self.max_queue_bytes),
                    ('tokens', sum(value.tokens for value in queued), tokens, self.max_queue_tokens)):
                if occupied + requested > capacity:
                    self.rejected += 1
                    message = (f'The backend queue has {occupied} of {capacity} {dimension} in use. '
                               + ('Reduce the request size before retrying.' if requested > capacity else
                                  'Retry after queued work starts, or cancel one of your queued jobs.'))
                    error = ExecutionBindingError('INFERENCE_QUEUE_FULL', message, 429,
                              observation={'queueDimension': dimension, 'queueOccupied': occupied,
                                           'queueCapacity': capacity, 'queueRequested': requested,
                                           'reasonCode': 'QUEUE_' + dimension.upper() + '_LIMIT', 'failureCategory': 'CAPACITY',
                                           'retryCondition': 'REDUCE_REQUEST' if requested > capacity else 'QUEUE_CAPACITY_AVAILABLE'})
                    error.retryable = requested <= capacity
                    raise error
            self.queues[lane].append(ticket)
            last_progress = -float('inf')
            try:
                while True:
                    if cancelled():
                        self.cancelled += 1
                        ticket.state = 'CANCELLED'
                        raise InterruptedError('Inference cancelled while queued; no model request was sent')
                    if self.clock() >= deadline:
                        error = TimeoutError('The selected backend inference queue deadline expired')
                        error.observation = self._memory_diagnostic(ticket, self._observation()) or dict(reasonCode='MODEL_SLOTS_BUSY', retryCondition='ACTIVE_REQUEST_FINISHED')
                        # A deadline can expire before the first queue iteration
                        # under scheduler pressure. Deliver the terminal observation
                        # once so diagnostics retain the actual reason.
                        if last_progress == -float('inf'):
                            progress({'phase': 'model_queue', 'state': 'EXPIRED', 'lane': lane,
                                      'queue_ms': int((self.clock() - ticket.created) * 1000),
                                      'active_slots': len(self.active), 'admission': error.observation})
                        raise error
                    preferred, selected, blocked = self._fitting() if len(self.active) < self.slots else (None, None, None)
                    slot_ready, memory_ready = preferred is ticket, selected is ticket
                    if selected is ticket:
                        if preferred is not ticket:
                            preferred.bypasses += 1
                        self.queues[lane].remove(ticket)
                        ticket.state = 'PREFLIGHT'
                        self.active[ticket.id] = ticket
                        self.burst = self.burst + 1 if lane in {'interactive', 'verification'} else 0
                        break
                    if self.clock() - last_progress >= 1:
                        diagnostic = blocked if slot_ready else None
                        diagnostic = diagnostic or dict(reasonCode='MODEL_SLOTS_BUSY' if len(self.active) >= self.slots else 'QUEUE_ORDER',
                                                        retryCondition='ACTIVE_REQUEST_FINISHED' if len(self.active) >= self.slots else 'EARLIER_REQUEST_ADMITTED')
                        progress({'phase': 'model_queue', 'state': 'QUEUED', 'lane': lane,
                                  'queue_ms': int((self.clock() - ticket.created) * 1000), 'active_slots': len(self.active),
                                  'queue_reason': 'memory_capacity' if slot_ready and not memory_ready else 'model_capacity',
                                  'admission': diagnostic})
                        last_progress = self.clock()
                    self.condition.wait(.05)
            except BaseException:
                if ticket in self.queues[lane]:
                    self.queues[lane].remove(ticket)
                self.condition.notify_all()
                raise
        try:
            validate()
            if cancelled():
                raise InterruptedError('Inference cancelled before dispatch')
        except BaseException:
            self.release(ticket)
            raise
        self.transition(ticket, 'PREFILL')
        return ticket

    def transition(self, ticket, state):
        if state not in {'PREFLIGHT', 'LOADING', 'PREFILL', 'DECODING', 'CANCELLING'}:
            raise ValueError('Invalid inference stage')
        with self.condition:
            if ticket.id in self.active:
                ticket.state = state

    def reserve(self, ticket, reservation):
        """Fence changed physical payloads against the same held model lease."""
        if not isinstance(reservation, dict) or not integer(reservation.get('host_bytes')):
            raise ValueError('Invalid physical memory reservation')
        with self.condition:
            if ticket.id not in self.active:
                raise ExecutionBindingError('INFERENCE_LEASE_UNAVAILABLE', 'The model admission lease is no longer active.')
            prior_bytes, prior = ticket.memory_bytes, ticket.memory_reservation
            self.active.pop(ticket.id)
            ticket.memory_bytes, ticket.memory_reservation = reservation['host_bytes'], copy.deepcopy(reservation)
            try:
                diagnostic = self._memory_diagnostic(ticket, self._observation())
                if diagnostic is not None:
                    error = ExecutionBindingError('INFERENCE_MEMORY_PRESSURE',
                        'The physical request no longer fits the observed memory reservation. Retry when capacity is available.', 429,
                        observation=diagnostic)
                    error.retryable = True
                    raise error
            except BaseException:
                ticket.memory_bytes, ticket.memory_reservation = prior_bytes, prior
                raise
            finally:
                self.active[ticket.id] = ticket

    def release(self, ticket):
        with self.condition:
            if self.active.pop(ticket.id, None) is not None:
                ticket.state = 'FINISHED'
                self.completed += 1
            self.condition.notify_all()

    def snapshot(self):
        with self.condition:
            queued = self._queued()
            observed = self._observation()
            allocations = [value.memory_reservation or {} for value in self.active.values()]
            host = self._measured(observed.get('host'))
            backend = self._device_observed(observed.get('backend'), allocations)
            memory_status = 'HOST_' + ('MEASURED' if host else 'UNKNOWN') + '_BACKEND_' + ('MEASURED' if backend else 'UNKNOWN')
            waiting_reasons = {}
            for ticket in queued:
                reason = (self._memory_diagnostic(ticket, observed) or {}).get('reasonCode', 'MODEL_SLOTS_BUSY' if len(self.active) >= self.slots else 'QUEUE_ORDER')
                waiting_reasons[reason] = waiting_reasons.get(reason, 0) + 1
            return {'schema_version': 1, 'qualified_slots': self.slots, 'active': len(self.active),
                    'queued': len(queued), 'queued_bytes': sum(value.byte_length for value in queued),
                    'queued_tokens': sum(value.tokens for value in queued),
                    'queued_by_lane': {lane: len(self.queues[lane]) for lane in LANES},
                    'reserved_memory_bytes': sum(value.memory_bytes for value in self.active.values()),
                    'active_states': [value.state for value in self.active.values()],
                    'completed': self.completed, 'cancelled_before_dispatch': self.cancelled,
                    'rejected': self.rejected, 'memory_observation': memory_status, 'waiting_reasons': waiting_reasons,
                    'memory': {'host_status': 'MEASURED' if host else 'UNKNOWN', 'backend_status': 'MEASURED' if backend else 'UNKNOWN',
                               'host_available_bytes': observed['host']['available_bytes'] if host else None,
                               'host_reserve_bytes': observed['host'].get('reserve_bytes', 0) if host else None,
                               'active_host_reserved_bytes': sum(value.memory_bytes for value in self.active.values()),
                               'active_backend_reserved_bytes': (sum(value['backend_bytes'] for value in allocations)
                                    if all(integer(value.get('backend_bytes')) for value in allocations) else None),
                               'unknown_backend_policy': 'SERIAL'},
                    'preemption_supported': False}

    def queue_observations(self, now):
        from v14.queue_observation import observation, revision
        with self.condition:
            # Position is within a lane. Aging, memory fitting and bounded
            # bypasses deliberately prevent promising a single global order.
            ordered = [(lane, ticket.id) for lane in LANES for ticket in self.queues[lane]]
            stamp = revision(self.resource_id, ordered)
            waiting = {}
            active_owners = {(ticket.job_kind, ticket.job_id) for ticket in self.active.values() if ticket.job_id}
            for lane in LANES:
                for index, ticket in enumerate(self.queues[lane]):
                    owner = (ticket.job_kind, ticket.job_id)
                    if ticket.job_id and owner not in active_owners:
                        waiting.setdefault(owner, []).append(observation(index + 1, 'inference_lane', self.resource_id, stamp, now, lane))
            # Parallel roles can own several tickets. The task is queued, but
            # those requests have no single honest task position or lane.
            return {owner: values[0] if len(values) == 1 else observation(None, 'inference_lane', self.resource_id, stamp, now)
                    for owner, values in waiting.items()}


def install_scheduler(runtime):
    existing = getattr(runtime, 'selected_model_scheduler', None)
    if existing is not None:
        return existing
    requested = max(1, int(getattr(runtime, 'LLAMA_SLOT_COUNT', 1)))
    qualified = max(1, min(8, int(getattr(runtime, 'GATEWAY_QUALIFIED_LOCAL_SLOTS', 1))))
    observer = getattr(runtime, 'inference_memory_snapshot', None)
    if not callable(observer):
        observer = runtime.inference_memory_snapshot = MemoryObserver(runtime)
    scheduler = FairInferenceScheduler(min(requested, qualified), memory=observer)
    runtime.selected_model_scheduler = scheduler
    if not callable(getattr(runtime, '_acquire_llama_model_gate', None)):
        return scheduler
    local = threading.local()
    def acquire(mode, cancel_event=None, hard_cancel_event=None, progress_callback=None, round_number=None):
        metadata = admission_context.get() or {}
        if not isinstance(metadata.get('memory_reservation'), dict):
            metadata = admission(runtime, metadata.get('byte_length', 0), metadata.get('tokens', 0))
        invocation = bound_invocation.get()
        timeout = getattr(runtime, 'LLAMA_LONG_MODEL_QUEUE_TIMEOUT_SECONDS', 45) if mode == 'long' else getattr(runtime, 'LLAMA_MODEL_QUEUE_TIMEOUT_SECONDS', 20)
        from v14.actions import current_gateway_job_id
        job_id = current_gateway_job_id.get()
        with getattr(runtime, 'job_registry_lock', threading.RLock()):
            job = getattr(runtime, 'job_registry', {}).get(job_id) or {}
            if job.get('_durable_background_admitted') and job.get('run_deadline'):
                timeout = max(.001, job['run_deadline'] - time.time())
        cancelled = lambda: any(signal is not None and signal.is_set() for signal in (cancel_event, hard_cancel_event))
        def progress(event):
            if progress_callback:
                progress_callback(dict(event, event='model_queue_wait', status='running', scheduling_state='queued', round=round_number))
        ticket = scheduler.acquire(mode, byte_length=metadata.get('byte_length', 0), tokens=metadata.get('tokens', 0),
                                   memory_bytes=metadata['memory_bytes'], memory_reservation=metadata['memory_reservation'], timeout=timeout, cancelled=cancelled,
                                   progress=progress, validate=(invocation.validate_queue if invocation else lambda: None),
                                   job_id=getattr(invocation, 'job', {}).get('id') if invocation else job_id, job_kind='engineering' if invocation else 'generation')
        local.ticket = ticket
        try:
            if progress_callback:
                progress_callback({'event': 'model_queue_admitted', 'phase': 'model_execution', 'status': 'running', 'scheduling_state': 'running', 'queue_reason': '', 'round': round_number})
            if invocation:
                invocation.queue_receipt(ticket, scheduler)
        except BaseException:
            # The caller does not own the acquired lease until this function
            # returns. A disconnected progress consumer must not leak its slot.
            scheduler.release(ticket)
            local.ticket = None
            raise
        return max(0, int((time.monotonic() - ticket.created) * 1000))
    def release(request_started):
        ticket = getattr(local, 'ticket', None)
        if ticket is not None:
            scheduler.release(ticket)
            local.ticket = None
    runtime._acquire_llama_model_gate, runtime._release_llama_model_gate = acquire, release
    return scheduler
