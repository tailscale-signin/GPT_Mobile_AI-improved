"""Measured, shared admission for host-approved validation containers.

Docker's memory limit bounds one container; it does not prevent several jobs
from reserving the same host capacity. This pool spans foreground and scheduled
validation and retains a reservation until the physical command has stopped.
CPU and memory observations are host observations, never GPU measurements or
proof of Docker Desktop VM capacity.
"""
from __future__ import annotations

from dataclasses import dataclass
import math
import os
import shutil
from pathlib import Path
import threading
import time
import uuid

from v14.inference_resources import host_memory, integer

GIB = 1024 ** 3
# Docker --cpus uses a 100 ms period; CFS requires at least 1 ms of quota.
# Smaller residual capacity must wait, never round up beyond the host budget.
MIN_CPU_ALLOCATION_MILLIS = 10


def cpu_capacity():
    """Effective processors, further bounded by every observed Linux v2 quota."""
    if os.name == 'nt':
        from v14.windows_resources import cpu_capacity as windows_cpu_capacity
        return windows_cpu_capacity()
    try:
        affinity = getattr(os, 'sched_getaffinity', None)
        count = len(affinity(0)) if affinity else os.cpu_count()
        if type(count) is not int or not 1 <= count <= 65536:
            return None
        capacity, source = count * 1000, 'PROCESS_AFFINITY' if affinity else 'OS_PROCESSOR_COUNT'
        try:
            with open('/proc/self/cgroup', encoding='ascii') as stream:
                paths = [line[3:].strip() for line in stream.read(65536).splitlines() if line.startswith('0::')]
        except OSError:
            paths = []
        visited = set()
        for relative in [''] + paths:
            parts = relative.strip('/').split('/') if relative.strip('/') else []
            if len(parts) > 64 or any(part in {'', '.', '..'} for part in parts):
                continue
            for depth in range(len(parts), -1, -1):
                directory = Path('/sys/fs/cgroup').joinpath(*parts[:depth])
                if directory in visited:
                    continue
                visited.add(directory)
                try:
                    with (directory / 'cpu.max').open(encoding='ascii') as stream:
                        quota, period = stream.read(128).split()
                    if quota == 'max':
                        continue
                    quota, period = int(quota), int(period)
                    if quota > 0 and period > 0:
                        capacity = min(capacity, max(1, quota * 1000 // period))
                        source = 'CGROUP_V2_CPU_QUOTA'
                except (OSError, ValueError):
                    pass
        return dict(origin='MEASURED', capacity_millis=capacity, source=source)
    except (OSError, ValueError, AttributeError):
        return None


def observe_host():
    return dict(observed_monotonic=time.monotonic(), memory=host_memory(), cpu=cpu_capacity())


class WorkspaceCapacityError(ValueError):
    def __init__(self, reason, *, retryable=True):
        super().__init__('Approved validation is waiting for measured host capacity (' + reason + ').')
        self.reason, self.retryable = reason, retryable


@dataclass
class Reservation:
    id: str
    lane: str
    created: float
    memory_bytes: int
    requested_cpu_millis: int
    cpu_millis: int = 0
    bypasses: int = 0
    observation: dict | None = None
    held_for_cleanup: bool = False
    volume: int | None = None
    reserved_growth_bytes: int = 0

    def receipt(self):
        return dict(schema_version=1, lane=self.lane, memory_bytes=self.memory_bytes,
                    requested_cpu_millis=self.requested_cpu_millis, allocated_cpu_millis=self.cpu_millis,
                    cpu_shares=256 if self.lane == 'background' else 1024,
                    reserved_growth_bytes=self.reserved_growth_bytes,
                    observation=self.observation, scope='HOST_VALIDATION_ADMISSION')


class ResourcePool:
    def __init__(self, *, observe=observe_host, clock=time.monotonic, maximum_queue=64,
                 background_age=30, maximum_bypasses=4):
        self.observe, self.clock = observe, clock
        self.maximum_queue, self.background_age, self.maximum_bypasses = maximum_queue, background_age, maximum_bypasses
        self.condition = threading.Condition(threading.RLock())
        self.queued, self.active = [], {}
        self.cleanup = {}

    def _sample(self):
        try:
            sample = self.observe()
        except Exception:
            return None
        if not isinstance(sample, dict):
            return None
        stamp, memory, cpu = sample.get('observed_monotonic'), sample.get('memory'), sample.get('cpu')
        if (type(stamp) not in (int, float) or not math.isfinite(stamp) or not 0 <= self.clock() - stamp <= 5
                or not isinstance(memory, dict) or memory.get('origin') != 'MEASURED'
                or not integer(memory.get('total_bytes')) or not memory['total_bytes']
                or not integer(memory.get('available_bytes')) or memory['available_bytes'] > memory['total_bytes']
                or not integer(memory.get('reserve_bytes', 0))
                or not isinstance(cpu, dict) or cpu.get('origin') != 'MEASURED'
                or not integer(cpu.get('capacity_millis'), 65536000) or not cpu['capacity_millis']):
            return None
        # Only known measurement dimensions cross the retained diagnostic boundary.
        cpu_fields = ('capacity_millis', 'source', 'scope') if cpu.get('scope') else ('capacity_millis', 'source')
        return dict(observed_monotonic=stamp, memory={key: memory.get(key) for key in
                    ('total_bytes', 'available_bytes', 'reserve_bytes', 'source')},
                    cpu={key: cpu.get(key) for key in cpu_fields})

    def _allocation(self, ticket, sample):
        if sample is None:
            return None, 'HOST_CAPACITY_UNMEASURED'
        memory, cpu = sample['memory'], sample['cpu']
        reserve = memory['reserve_bytes'] or 0
        if ticket.memory_bytes + reserve > memory['total_bytes']:
            return None, 'VALIDATION_MEMORY_EXCEEDS_HOST'
        if (ticket.memory_bytes + sum(row.memory_bytes for row in self.active.values()) + reserve
                > memory['available_bytes']):
            return None, 'HOST_MEMORY_PRESSURE'
        available = cpu['capacity_millis'] - sum(row.cpu_millis for row in self.active.values())
        if available <= 0:
            return None, 'HOST_CPU_RESERVED'
        maximum = cpu['capacity_millis']
        if ticket.lane == 'background':
            maximum = max(1, maximum // 2)
        allocation = min(ticket.requested_cpu_millis, available, maximum)
        if allocation < MIN_CPU_ALLOCATION_MILLIS:
            return None, 'HOST_CPU_BELOW_MINIMUM_ALLOCATION'
        return allocation, None

    def _next(self, sample):
        ordered = sorted(self.queued, key=lambda row: (row.lane == 'background', row.created))
        if not ordered:
            return None
        oldest = min(ordered, key=lambda row: row.created)
        if self.clock() - oldest.created >= self.background_age or oldest.bypasses >= self.maximum_bypasses:
            ordered.remove(oldest)
            ordered.insert(0, oldest)
        first = ordered[0]
        for ticket in ordered[:8]:
            cpu, _ = self._allocation(ticket, sample)
            if cpu is not None:
                return ticket, cpu, first
            if ticket is first and (self.clock() - first.created >= self.background_age
                                    or first.bypasses >= self.maximum_bypasses):
                break
        return None

    def acquire(self, *, memory_bytes, cpus, lane='verification', timeout=30, cancelled=lambda: False):
        if (not integer(memory_bytes) or memory_bytes == 0 or type(cpus) is not int or not 1 <= cpus <= 8
                or lane not in {'verification', 'background'} or type(timeout) not in {int, float}
                or not math.isfinite(timeout) or timeout <= 0):
            raise ValueError('Invalid approved validation resource reservation')
        started = self.clock()
        if cancelled():
            raise InterruptedError('Approved validation cancelled before resource admission')
        self.reconcile()
        ticket = Reservation(uuid.uuid4().hex, lane, started, memory_bytes, cpus * 1000)
        with self.condition:
            if len(self.queued) >= self.maximum_queue:
                raise WorkspaceCapacityError('HOST_VALIDATION_QUEUE_FULL')
            self.queued.append(ticket)
            try:
                while True:
                    if cancelled():
                        raise InterruptedError('Approved validation cancelled before resource admission')
                    sample = self._sample()
                    _, reason = self._allocation(ticket, sample)
                    # Unknown measurements and a request larger than total host
                    # capacity cannot be repaired by waiting on another worker.
                    if reason in {'HOST_CAPACITY_UNMEASURED', 'VALIDATION_MEMORY_EXCEEDS_HOST'}:
                        raise WorkspaceCapacityError(reason, retryable=reason != 'VALIDATION_MEMORY_EXCEEDS_HOST')
                    if self.clock() - ticket.created >= timeout:
                        raise WorkspaceCapacityError(reason or 'HOST_VALIDATION_QUEUE_DEADLINE')
                    selected = self._next(sample)
                    if selected and selected[0] is ticket:
                        ticket.cpu_millis, ticket.observation = selected[1], sample
                        if selected[2] is not ticket:
                            selected[2].bypasses += 1
                        self.queued.remove(ticket)
                        self.active[ticket.id] = ticket
                        self.condition.notify_all()
                        return ticket
                    self.condition.wait(min(.1, max(.001, timeout - (self.clock() - ticket.created))))
            finally:
                if ticket in self.queued:
                    self.queued.remove(ticket)
                    self.condition.notify_all()

    def reserve_checkout(self, ticket, path, used, limit):
        """Allocate remaining growth against other active checkouts on this volume.

        Keep a quarter GiB free and leave half the unallocated space available
        for other work. CheckoutBudget enforces the resulting sampled ceiling.
        Retain this allocation until the physical lease can be retired.
        """
        if not integer(used) or not integer(limit) or used > limit:
            raise ValueError('Invalid checkout allocation')
        try:
            volume, free = path.stat().st_dev, shutil.disk_usage(path).free
        except OSError:
            raise WorkspaceCapacityError('VALIDATION_VOLUME_UNOBSERVED') from None
        if not integer(volume, 2 ** 64 - 1) or not integer(free):
            raise WorkspaceCapacityError('VALIDATION_VOLUME_UNOBSERVED')
        with self.condition:
            if self.active.get(ticket.id) is not ticket or ticket.volume is not None or ticket.held_for_cleanup:
                raise ValueError('An original unallocated lease is required')
            held = sum(row.reserved_growth_bytes for row in self.active.values() if row.volume == volume)
            available = free - GIB // 4 - held
            if available <= 0:
                raise WorkspaceCapacityError('VALIDATION_VOLUME_LOW')
            growth = min(limit - used, available // 2)
            if growth < min(limit - used, 16 * 1024 * 1024):
                raise WorkspaceCapacityError('VALIDATION_VOLUME_LOW')
            ticket.volume = volume
            ticket.reserved_growth_bytes = growth
            return used + growth

    def release(self, ticket):
        with self.condition:
            # The physical owner must return the exact lease; a copied receipt
            # or another worker's string ID cannot retire it.
            if self.active.get(ticket.id) is ticket:
                del self.active[ticket.id]
                self.cleanup.pop(ticket.id, None)
                self.condition.notify_all()

    def defer_release(self, ticket, cleanup):
        with self.condition:
            if self.active.get(ticket.id) is ticket:
                ticket.held_for_cleanup = True
                self.cleanup[ticket.id] = dict(callback=cleanup, checked=self.clock(), checking=False)

    def reconcile(self):
        """Retry bounded physical retirement before a subsequent admission.

        Docker transport must not hold the pool mutex or stall other workers'
        release/cancellation. The exact lease remains reserved while observed.
        """
        with self.condition:
            pending = []
            for key, row in self.cleanup.items():
                if not row['checking'] and self.clock() - row['checked'] >= 5:
                    row.update(checking=True, checked=self.clock())
                    pending.append((self.active[key], row))
                    # One bounded cleanup per admission; recovery cannot spend
                    # several additional command deadlines before queuing work.
                    if len(pending) == 1:
                        break
        for ticket, row in pending:
            try:
                retired = row['callback']() is True
            except Exception:
                retired = False
            with self.condition:
                if retired:
                    self.release(ticket)
                else:
                    row['checking'] = False

    def snapshot(self):
        with self.condition:
            return dict(active=len(self.active), queued=len(self.queued),
                        reserved_memory_bytes=sum(row.memory_bytes for row in self.active.values()),
                        reserved_checkout_growth_bytes=sum(row.reserved_growth_bytes for row in self.active.values()),
                        reserved_cpu_millis=sum(row.cpu_millis for row in self.active.values()),
                        held_for_cleanup=sum(row.held_for_cleanup for row in self.active.values()))


host_pool = ResourcePool()


def lane(job):
    # Only a host-created scheduled validation job sets this top-level field.
    # Repository policy and model-produced command data do not choose priority.
    return 'background' if job.get('_scheduled_validation') is True else 'verification'
