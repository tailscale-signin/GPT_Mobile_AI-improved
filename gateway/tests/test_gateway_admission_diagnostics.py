import time
from unittest import TestCase

from v14.execution_binding import ExecutionBindingError
from v14.inference_scheduler import FairInferenceScheduler


def measured(available, **extra):
    return dict(origin='MEASURED', available_bytes=available, reserve_bytes=0, observed_monotonic=time.monotonic(), **extra)


class AdmissionDiagnosticsTests(TestCase):
    def queued(self, scheduler, **request):
        events = []
        with self.assertRaises(TimeoutError) as failure:
            scheduler.acquire('background', timeout=.01, progress=events.append, **request)
        self.assertEqual(0, scheduler.snapshot()['queued'])
        self.assertEqual(events[0]['admission']['reasonCode'], failure.exception.observation['reasonCode'])
        return events[0]['admission']

    def test_expired_before_first_queue_iteration_reports_observation(self):
        ticks = iter([0.0, 1.0, 1.0])
        scheduler = FairInferenceScheduler(memory=lambda: {'host': {}, 'backend': {}}, clock=lambda: next(ticks))
        events = []
        with self.assertRaises(TimeoutError) as failure:
            scheduler.acquire('background', memory_bytes=10, timeout=.01, progress=events.append)
        self.assertEqual('EXPIRED', events[0]['state'])
        self.assertEqual(failure.exception.observation, events[0]['admission'])

    def test_missing_host_observation_is_distinct_from_exhausted_host_capacity(self):
        unknown = self.queued(FairInferenceScheduler(memory=lambda: {'host': {}, 'backend': {}}), memory_bytes=10)
        self.assertEqual('HOST_MEMORY_UNMEASURED', unknown['reasonCode'])
        self.assertEqual('FRESH_HOST_MEASUREMENT', unknown['retryCondition'])
        self.assertNotIn('availableBytes', unknown)
        full = self.queued(FairInferenceScheduler(memory=lambda: {'host': measured(5), 'backend': {}}), memory_bytes=10)
        self.assertEqual('HOST_MEMORY_PRESSURE', full['reasonCode'])
        self.assertEqual('HOST_CAPACITY_AVAILABLE', full['retryCondition'])
        self.assertEqual((10, 5), (full['requiredBytes'], full['availableBytes']))

    def test_unknown_backend_reports_serial_wait_without_inventing_device_headroom(self):
        scheduler = FairInferenceScheduler(4, memory=lambda: {'host': measured(1000), 'backend': {}})
        first = scheduler.acquire('interactive', memory_bytes=10)
        try:
            diagnostic = self.queued(scheduler, memory_bytes=10)
            self.assertEqual('BACKEND_RESERVATION_UNQUALIFIED', diagnostic['reasonCode'])
            self.assertEqual('ACTIVE_REQUEST_FINISHED', diagnostic['retryCondition'])
            self.assertNotIn('availableBytes', diagnostic)
            self.assertEqual(1, scheduler.snapshot()['active'])
        finally:
            scheduler.release(first)

    def test_device_identity_staleness_and_capacity_have_distinct_recovery(self):
        profile = dict(host_bytes=1, backend_bytes=100, memory_domain='DEVICE', backend_origin='QUALIFIED_RUNTIME_MEASUREMENT',
                       backend_endpoint_identity='route', requested_model_id='model', profile_digest='profile')
        identity = {key: profile[key] for key in ('backend_endpoint_identity', 'requested_model_id', 'profile_digest')}
        cases = [({}, 'DEVICE_MEMORY_UNMEASURED', 'FRESH_BOUND_DEVICE_MEASUREMENT'),
                 (measured(1000, **dict(identity, requested_model_id='other')), 'DEVICE_MEASUREMENT_MISMATCH', 'FRESH_BOUND_DEVICE_MEASUREMENT'),
                 (measured(50, **identity), 'DEVICE_MEMORY_PRESSURE', 'DEVICE_CAPACITY_AVAILABLE')]
        for device, reason, retry in cases:
            with self.subTest(reason=reason):
                scheduler = FairInferenceScheduler(memory=lambda: {'host': measured(1000), 'backend': device})
                diagnostic = self.queued(scheduler, memory_bytes=1, memory_reservation=profile)
                self.assertEqual((reason, retry, 'DEVICE'), tuple(diagnostic[k] for k in ('reasonCode', 'retryCondition', 'capacityDomain')))

    def test_full_model_slots_emit_retriable_capacity_reason(self):
        scheduler = FairInferenceScheduler(1)
        ticket = scheduler.acquire('interactive')
        try:
            diagnostic = self.queued(scheduler)
            self.assertEqual('MODEL_SLOTS_BUSY', diagnostic['reasonCode'])
            self.assertEqual('ACTIVE_REQUEST_FINISHED', diagnostic['retryCondition'])
        finally:
            scheduler.release(ticket)

    def test_queue_rejection_carries_dimension_and_non_retryable_oversize_condition(self):
        scheduler = FairInferenceScheduler(max_queue_bytes=32)
        with self.assertRaises(ExecutionBindingError) as failure:
            scheduler.acquire('background', byte_length=33)
        payload = failure.exception.error_payload(stage='admission')
        self.assertEqual('QUEUE_BYTES_LIMIT', payload['reasonCode'])
        self.assertEqual('REDUCE_REQUEST', payload['retryCondition'])
        self.assertEqual((33, 32), (payload['queueRequested'], payload['queueCapacity']))
        self.assertFalse(payload['retryable'])
        self.assertFalse(payload['inference_attempted'])

    def test_changed_physical_payload_preserves_precise_denial_and_held_lease(self):
        scheduler = FairInferenceScheduler(memory=lambda: {'host': measured(100), 'backend': {}})
        ticket = scheduler.acquire('interactive', memory_bytes=10)
        try:
            with self.assertRaises(ExecutionBindingError) as failure:
                scheduler.reserve(ticket, {'host_bytes': 200})
            payload = failure.exception.error_payload(stage='dispatch')
            self.assertEqual('HOST_MEMORY_PRESSURE', payload['reasonCode'])
            self.assertEqual((200, 100), (payload['requiredBytes'], payload['availableBytes']))
            self.assertEqual('HOST_CAPACITY_AVAILABLE', payload['retryCondition'])
            self.assertEqual(10, ticket.memory_bytes)
            self.assertEqual(1, scheduler.snapshot()['active'])
        finally:
            scheduler.release(ticket)
