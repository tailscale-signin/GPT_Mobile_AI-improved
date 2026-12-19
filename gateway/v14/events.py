"""Generation-bound recovery when durable event history is incomplete."""


from .progress_wire import GatewayProgress, RECOVERY, SNAPSHOT, TERMINAL, TERMINAL_STATUSES


def replay_snapshot(job_id: str, job: dict, events: list[dict], cursor: int, protocol: str,
                    expected_generation: str | None = None) -> GatewayProgress | None:
    if type(cursor) is not int or cursor < 0:
        raise ValueError('Event cursor must be a nonnegative integer')
    sequences = [event.get('sequence') for event in events if isinstance(event, dict)
                 and type(event.get('sequence')) is int and event['sequence'] > 0]
    malformed = len(sequences) != len(events)
    distinct = sorted(set(sequences))
    latest = distinct[-1] if distinct else 0
    last = job.get('last_sequence', latest)
    if last is None:
        last = latest
    if type(last) is not int or last < 0:
        raise ValueError('Durable event sequence must be a nonnegative integer')
    through = job.get('_replay_through_sequence', last)
    if type(through) is not int or not 0 <= through <= last:
        raise ValueError('Invalid replay page high-water mark')
    generation = str(job.get('generation') or job_id)
    generation_changed = expected_generation is not None and expected_generation != generation
    inconsistent = malformed or sequences != distinct or latest > through or cursor > last or job.get('_replay_inconsistent', False)
    missing, missing_count, expected = [], 0, cursor + 1
    for sequence in distinct:
        if not cursor < sequence <= through:
            continue
        if sequence > expected:
            missing_count += 1
            if len(missing) < 32:
                missing.append({'start': expected, 'end': sequence - 1})
        expected = sequence + 1
    if expected <= through:
        missing_count += 1
        if len(missing) < 32:
            missing.append({'start': expected, 'end': through})
    gap = inconsistent or missing_count > 0
    if not gap and not generation_changed:
        return None
    return {
        'protocol': protocol,
        'job_id': job_id,
        'generation': generation,
        'event': SNAPSHOT,
        'status': job.get('status'),
        'stage': job.get('stage'),
        'message': job.get('message'),
        'sequence': last,
        'replayGap': gap or generation_changed,
        'generationChanged': generation_changed,
        'previousGeneration': expected_generation if generation_changed else None,
        'missingRanges': missing,
        'missingRangesTruncated': missing_count > len(missing),
        'sequenceEvidenceConsistent': not inconsistent,
        'resultAvailable': bool(job.get('result_available')),
        'recovery': RECOVERY,
    }


def terminal_progress(job_id: str, job: dict, cursor: int, protocol: str) -> GatewayProgress | None:
    if job.get('status') not in TERMINAL_STATUSES:
        return None
    return {'protocol': protocol, 'job_id': job_id, 'generation': job.get('generation') or job_id,
            'event': TERMINAL, 'status': job['status'], 'stage': job.get('stage'),
            'message': job.get('message'), 'sequence': cursor}


class EventCursorIndex:
    """Bounded committed history with O(log n + page) reads and no idle ring scan."""
    def __init__(self, capacity, events=()):
        self.capacity = max(1, int(capacity))
        self.sequences, self.values = [], []
        self.inconsistent_sequences = set()
        self.malformed = False
        for event in events:
            self.append(event)

    def append(self, event):
        import bisect
        sequence = event.get('sequence') if isinstance(event, dict) else None
        if type(sequence) is not int or sequence <= 0:
            self.malformed = True
            return
        at = bisect.bisect_left(self.sequences, sequence)
        if at < len(self.sequences) and self.sequences[at] == sequence:
            self.values[at] = dict(event)
            self.inconsistent_sequences.add(sequence)
        else:
            if at < len(self.sequences):
                # Sorted reads must retain the evidence that this event arrived late.
                self.inconsistent_sequences.add(sequence)
            self.sequences.insert(at, sequence)
            self.values.insert(at, dict(event))
        excess = len(self.sequences) - self.capacity
        if excess > 0:
            del self.sequences[:excess]
            del self.values[:excess]
            self.inconsistent_sequences.intersection_update(self.sequences)

    def after(self, cursor, limit=256):
        import bisect
        at = bisect.bisect_right(self.sequences, cursor)
        end = min(len(self.values), at + max(1, min(256, limit)))
        return [dict(value) for value in self.values[at:end]], end < len(self.values)


class EventObservationFull(RuntimeError):
    """Observation capacity is rejected before an HTTP stream starts."""


class EventSubscription:
    def __init__(self, notifications, job_id, item):
        self.notifications, self.job_id, self.item = notifications, job_id, item
        self.event = item[1]

    def close(self):
        notifications = self.notifications
        with notifications.lock:
            listeners = notifications.subscribers.get(self.job_id)
            if listeners is not None:
                listeners.discard(self.item)
                if not listeners:
                    notifications.subscribers.pop(self.job_id, None)
            notifications.pending.discard(self.item)


def reserved_event_response(content, subscription, **kwargs):
    """Release admission even when ASGI fails before consuming the first byte."""
    import weakref
    from starlette.responses import StreamingResponse

    class ReservedEventStream(StreamingResponse):
        def __init__(self):
            # Also handle a response abandoned by middleware before __call__.
            # The finalizer retains the subscription, never the response itself.
            self.release_subscription = weakref.finalize(self, subscription.close)
            try:
                super().__init__(content, **kwargs)
            except BaseException:
                self.release_subscription()
                raise

        async def __call__(self, scope, receive, send):
            try:
                await super().__call__(scope, receive, send)
            finally:
                self.release_subscription()

    return ReservedEventStream()


class EventNotifications:
    """Observer-only commit notifications; no worker ownership or stored payloads."""
    def __init__(self, maximum=128):
        import threading
        self.lock = threading.Lock()
        self.maximum = maximum
        self.subscribers = {}
        self.pending = set()

    def reserve(self, job_id):
        import asyncio
        item = (asyncio.get_running_loop(), asyncio.Event())
        with self.lock:
            if sum(map(len, self.subscribers.values())) >= self.maximum:
                raise EventObservationFull('Gateway event observation capacity is occupied')
            self.subscribers.setdefault(job_id, set()).add(item)
        return EventSubscription(self, job_id, item)

    def subscribe(self, job_id):
        from contextlib import asynccontextmanager
        @asynccontextmanager
        async def subscription():
            reserved = self.reserve(job_id)
            try:
                yield reserved.event
            finally:
                reserved.close()
        return subscription()

    def publish(self, job_id):
        with self.lock:
            listeners = tuple(item for item in self.subscribers.get(job_id, ()) if item not in self.pending)
            self.pending.update(listeners)
        def signal(item):
            with self.lock:
                self.pending.discard(item)
                active = item in self.subscribers.get(job_id, ())
            if active:
                item[1].set()
        for item in listeners:
            try:
                item[0].call_soon_threadsafe(signal, item)
            except RuntimeError:
                # Closing an observer's loop cannot fail a committed job.
                with self.lock:
                    self.pending.discard(item)
