"""Local desktop observations; never an authentication or job-ownership source."""
from collections import OrderedDict
import contextvars
import functools
import json
import math
import os
from pathlib import Path
import threading
import time
import uuid

from gateway_security import current_device

current_peer = contextvars.ContextVar('gateway_observed_peer', default=None)
MAX_ACTIVITIES = 300
MAX_DEVICES = 128


def text(value, limit=160):
    return ''.join(c for c in str(value or '') if c.isprintable())[:limit]


def category(name):
    name = str(name).lower()
    if 'github' in name:
        return 'github'
    if any(word in name for word in ('search', 'research', 'crawl', 'browse')):
        return 'search'
    return 'tool'


class ActivityTracker:
    def __init__(self, history_path=None, now=time.time):
        self.now = now
        self.started = now()
        self.lock = threading.RLock()
        self.resource_lock = threading.Lock()
        self.resource_sample = None
        self.resource_clock = None
        self.resource_cpu = None
        self.system_cpu = None
        self.gpu_resource_identity = None
        self.gpu_resource_at = None
        self.gpu_resource_sample = None
        self.devices = OrderedDict()
        self.activities = OrderedDict()
        self.requests = self.errors = self.received = self.sent = 0
        if history_path:
            try:
                path = Path(history_path)
                if path.stat().st_size <= 1024 * 1024:
                    saved = json.loads(path.read_text(encoding='utf-8'))
                    for item in saved.get('activities', [])[-MAX_ACTIVITIES:]:
                        if not isinstance(item, dict) or not isinstance(item.get('id'), str):
                            continue
                        record = {key: item.get(key) for key in ('id', 'kind', 'title', 'status', 'started', 'updated', 'duration', 'peer', 'job')}
                        if record['status'] == 'running':
                            record['status'] = 'interrupted'
                        self.activities[record['id']] = record
            except (OSError, ValueError, TypeError):
                pass

    def begin(self, kind, title, peer=None, job=None):
        ident = uuid.uuid4().hex
        stamp = self.now()
        with self.lock:
            self.activities[ident] = {'id': ident, 'kind': kind, 'title': text(title), 'status': 'running',
                                      'started': stamp, 'updated': stamp, 'duration': None, '_principal': current_device.get(),
                                      'peer': text(peer, 80), 'job': text(job, 128)}
            while len(self.activities) > MAX_ACTIVITIES:
                self.activities.popitem(last=False)
        return ident

    def finish(self, ident, status):
        with self.lock:
            item = self.activities.get(ident)
            if item:
                item.update(status=status, updated=self.now(), duration=max(0, self.now() - item['started']))

    def enter(self, peer, agent):
        stamp = self.now()
        peer = text(peer, 80) or 'unknown'
        with self.lock:
            self.requests += 1
            owner = current_device.get()
            key = (owner, peer)
            item = self.devices.pop(key, {'address': peer, 'firstSeen': stamp, 'activeRequests': 0, 'requests': 0,
                                          'errors': 0, 'receivedBytes': 0, 'sentBytes': 0, '_principal': owner})
            item.update(lastSeen=stamp, agent=text(agent, 100), requests=item['requests'] + 1,
                        activeRequests=item['activeRequests'] + 1)
            self.devices[key] = item
            while len(self.devices) > MAX_DEVICES:
                self.devices.popitem(last=False)
        return peer

    def leave(self, peer, status, received, sent):
        with self.lock:
            item = self.devices.get((current_device.get(), peer))
            if item:
                item.update(activeRequests=max(0, item['activeRequests'] - 1), lastSeen=self.now(),
                            errors=item['errors'] + int(status >= 400), receivedBytes=item['receivedBytes'] + received,
                            sentBytes=item['sentBytes'] + sent)
            self.errors += int(status >= 400)
            self.received += received
            self.sent += sent

    def snapshot(self, principal=None):
        now = self.now()
        def visible(item):
            return principal is None or item.get('_principal') == principal
        def public(item):
            return {key: value for key, value in item.items() if not key.startswith('_')}
        with self.lock:
            devices = [dict(public(item), state='active' if item['activeRequests'] else 'recent' if now - item['lastSeen'] <= 60 else 'idle')
                       for item in reversed(self.devices.values()) if visible(item)]
            counters = {'requests': self.requests, 'errors': self.errors, 'receivedBytes': self.received, 'sentBytes': self.sent}
            if principal is not None:
                counters = {key: sum(item.get(key, 0) for item in devices) for key in counters}
            return {'capturedAt': now, 'startedAt': self.started, 'uptime': max(0, now - self.started), **counters,
                    'requestCounterScope': 'retained_devices' if principal is not None else 'since_gateway_start',
                    'devices': devices, 'activities': [public(item) for item in self.activities.values() if visible(item)],
                    'deviceWindowSeconds': 60, 'activityLimit': MAX_ACTIVITIES}

    def install_tools(self, runtime):
        original = runtime._execute_mcp_tool_single
        @functools.wraps(original)
        def observed(name, *args, **kwargs):
            from v14.actions import current_gateway_job_id
            ident = self.begin(category(name), name, current_peer.get(), current_gateway_job_id.get())
            try:
                result = original(name, *args, **kwargs)
            except BaseException:
                self.finish(ident, 'failed')
                raise
            else:
                bad = isinstance(result, dict) and (result.get('isError') is True or result.get('error') is not None)
                self.finish(ident, 'failed' if bad else 'completed')
                return result
        runtime._execute_mcp_tool_single = observed


class ActivityMiddleware:
    def __init__(self, app, tracker):
        self.app, self.tracker = app, tracker

    async def __call__(self, scope, receive, send):
        path = scope.get('path', '').removeprefix('/v1')
        if scope['type'] != 'http' or path.startswith('/gateway/admin/') or path in {'/gateway/live', '/gateway/ready', '/gateway/dashboard', '/gateway/telemetry', '/gateway/privacy/inference'}:
            return await self.app(scope, receive, send)
        headers = dict(scope.get('headers', []))
        peer = self.tracker.enter((scope.get('client') or ('unknown', 0))[0], headers.get(b'user-agent', b'').decode('latin1'))
        marker = current_peer.set(peer)
        ident = self.tracker.begin('chat', 'Chat completion', peer) if path == '/chat/completions' else None
        received = sent = 0
        status = 499
        async def observed_receive():
            nonlocal received
            message = await receive()
            received += len(message.get('body', b''))
            return message
        async def observed_send(message):
            nonlocal sent, status
            if message['type'] == 'http.response.start':
                status = message['status']
            sent += len(message.get('body', b''))
            await send(message)
        try:
            await self.app(scope, observed_receive, observed_send)
        except BaseException:
            status = 499
            raise
        finally:
            self.tracker.leave(peer, status, received, sent)
            if ident:
                self.tracker.finish(ident, 'completed' if status < 400 else 'interrupted' if status == 499 else 'failed')
            current_peer.reset(marker)


def desktop_snapshot(runtime, service, tracker, principal=None, ownership=None, *, inventory_preview=False, include_inventory=True):
    """Bounded metadata only: no auth headers, tool arguments, or result bodies."""
    from v14.usage import usage_snapshot
    from v14.engineering_batch_plan import summary as batch_summary
    result = tracker.snapshot(principal)
    result['usage'] = usage_snapshot(runtime)
    result['service'] = service.snapshot()
    from v14.capability_inventory import capability_inventory
    if include_inventory:
        result['capabilityInventory'] = capability_inventory(runtime, tracker, principal, page_size=24 if inventory_preview else None)
    result['jobs'], result['engineering'] = [], []
    result['historyError'] = None
    result['openJobs'] = None
    if runtime.GATEWAY_DURABLE_JOBS and runtime.durable_job_initialized:
        try:
            with runtime.durable_job_lock:
                db = runtime._durable_connect()
                try:
                    order = ("CASE WHEN LOWER(COALESCE(status,'')) IN ('completed','failed','cancelled','canceled','interrupted') THEN 1 ELSE 0 END," if principal is None else '')
                    rows = list(db.execute('SELECT job_id, public_json, status, created_at, updated_at FROM gateway_jobs ORDER BY ' + order + 'updated_at DESC LIMIT 100'))
                    owned = ownership.owned_job_ids([row[0] for row in rows], principal) if principal and ownership else set()
                    for row in rows:
                        if principal is not None and row[0] not in owned:
                            continue
                        public = json.loads(row[1])
                        result['jobs'].append({'id': row[0], 'kind': 'chat', 'title': text(public.get('model') or 'Chat'),
                            'status': text(row[2], 40), 'started': row[3], 'updated': row[4],
                            'detail': text(public.get('stage')), 'toolCalls': public.get('total_tool_calls', 0),
                            'job_kind': 'generation', 'principal_id': public.get('principal_id'),
                            'revision': public.get('last_sequence', 0), 'generation': public.get('generation'),
                            'cancellation_requested': bool(public.get('cancellation_requested'))})
                    # Count the complete active inventory, never the 100 displayed history rows.
                    active_ids = [row[0] for row in db.execute(
                        "SELECT job_id FROM gateway_jobs WHERE LOWER(COALESCE(status,'')) NOT IN ('completed','failed','cancelled','canceled','interrupted') LIMIT 201")]
                    open_chats = None
                    if len(active_ids) <= 200:
                        open_chats = len(ownership.owned_job_ids(active_ids, principal)) if principal and ownership else len(active_ids) if principal is None else None
                    open_engineering = 0
                    exists = db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='engineering_jobs'").fetchone()
                    if exists:
                        active_engineering = list(db.execute("SELECT data FROM engineering_jobs WHERE state NOT IN ('COMPLETED','CANCELLED','FAILED') LIMIT 201"))
                        open_engineering = (sum(principal is None or json.loads(row[0]).get('principal') == principal for row in active_engineering)
                                            if len(active_engineering) <= 200 else None)
                        order = "CASE WHEN state IN ('COMPLETED','CANCELLED','FAILED') THEN 1 ELSE 0 END," if principal is None else ''
                        for row in db.execute('SELECT id, state, data FROM engineering_jobs ORDER BY ' + order + 'next_at DESC LIMIT 100'):
                            job = json.loads(row[2])
                            if principal is not None and job.get('principal') != principal:
                                continue
                            from v14.engineering_cold_history import job_payload
                            job = job_payload(db, row[2])
                            request = job.get('request', {})
                            result['engineering'].append({'id': row[0], 'kind': 'github', 'title': text(request.get('repository') or 'GitHub job'),
                                'status': text(row[1], 40), 'started': job.get('created_at'), 'updated': job.get('updated_at'),
                                'detail': text(job.get('message')), 'branch': text(request.get('branch')), 'pr': job.get('pr'),
                                'job_kind': 'engineering', 'principal_id': job.get('principal'),
                                'cancellation_requested': row[1] == 'CANCELLING',
                                'execution_mode': request.get('execution_mode', 'standard'),
                                'batch_progress': batch_summary(job.get('data', {}).get('integration_batch'))})
                    copilot_table = db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='engineering_copilot_tasks'").fetchone()
                    open_copilot = 0
                    if copilot_table:
                        from v14.copilot_tasks import TERMINAL as COPILOT_TERMINAL, CopilotTasks
                        query = 'SELECT COUNT(*) FROM engineering_copilot_tasks WHERE state NOT IN (' + ','.join('?' for _ in COPILOT_TERMINAL) + ')'
                        parameters = list(sorted(COPILOT_TERMINAL))
                        if principal is not None:
                            query += ' AND principal=?'
                            parameters.append(principal)
                        open_copilot = db.execute(query, parameters).fetchone()[0]
                        for row in db.execute('SELECT data FROM engineering_copilot_tasks ORDER BY next_at DESC,id LIMIT 100'):
                            task = json.loads(row[0])
                            if principal is not None and task['principal'] != principal:
                                continue
                            request = task['request']
                            public = CopilotTasks.public(task)
                            result['engineering'].append({'id': task['id'], 'kind': 'github',
                                'title': 'Copilot · ' + text(request['repository']), 'status': text(task['state'], 40),
                                'started': task['accepted_at'], 'updated': task['updated_at'],
                                'detail': public['progress']['message'], 'progress': public['progress'],
                                'task_name': public.get('task_name'), 'pull_request_numbers': public['pull_request_numbers'],
                                'job_kind': 'copilot', 'principal_id': task['principal'], 'revision': task['revision'],
                                'branch': text(request.get('head_ref', request['base_ref'])), 'execution_mode': 'copilot'})
                    if open_chats is not None and open_engineering is not None:
                        result['openJobs'] = open_chats + open_engineering + open_copilot
                finally:
                    db.close()
        except Exception:
            result['historyError'] = 'Saved job history is temporarily unavailable.'
    return result


def system_cpu_counters():
    """Bounded OS counters; Windows reports the calling processor group on large hosts."""
    try:
        if os.name == 'nt':
            import ctypes as c
            from ctypes.wintypes import FILETIME
            read = c.WinDLL('kernel32', use_last_error=True).GetSystemTimes
            read.argtypes = [c.POINTER(FILETIME)] * 3
            read.restype = c.c_int
            idle, system, user = FILETIME(), FILETIME(), FILETIME()
            if not read(c.byref(idle), c.byref(system), c.byref(user)):
                return None
            def ticks(value):
                return (value.dwHighDateTime << 32) | value.dwLowDateTime
            return ('WINDOWS_SYSTEM_TIMES', ticks(system) + ticks(user), ticks(idle))
        with open('/proc/stat', encoding='ascii') as handle:
            fields = handle.readline(4096).split()
        if not fields or fields[0] != 'cpu' or len(fields) < 9:
            return None
        # Guest counters are already included in user and nice.
        values = [int(field) for field in fields[1:9]]
        if any(value < 0 for value in values):
            return None
        return ('PROC_STAT', sum(values), values[3] + values[4])
    except (OSError, ValueError, AttributeError, ImportError):
        return None


def system_cpu_delta(previous, current):
    if previous is None or current is None or previous[0] != current[0]:
        return None
    total = current[1] - previous[1]
    idle = current[2] - previous[2]
    if total <= 0 or not 0 <= idle <= total:
        return None
    return {'source': current[0], 'utilizationPercent': (total - idle) / total * 100}


def cpu_temperature_snapshot(root="/sys/class/thermal"):
    """Read a bounded set of explicitly CPU-labelled Linux thermal zones."""
    from pathlib import Path
    try:
        zones = sorted(Path(root).glob("thermal_zone[0-9]*"))[:64]
        readings = []
        for zone in zones:
            try:
                with (zone / "type").open(encoding="ascii") as handle:
                    kind = handle.read(128).strip().lower()
                if kind not in {"x86_pkg_temp", "cpu-thermal", "cpu_thermal"}:
                    continue
                with (zone / "temp").open(encoding="ascii") as handle:
                    raw = handle.read(32).strip()
                if not raw.isdigit():
                    continue
                celsius = int(raw) / 1000
                if 0 <= celsius <= 150:
                    readings.append(celsius)
            except (OSError, ValueError, UnicodeError):
                continue
        return {"source": "LINUX_CPU_THERMAL", "celsius": max(readings)} if readings else None
    except (OSError, ValueError):
        return None


def resource_snapshot(tracker, *, clock=time.monotonic, cpu_clock=time.process_time, system_clock=system_cpu_counters):
    """Installation metadata only; never identify another job, user or device."""
    from v14.inference_resources import host_memory, integer
    with tracker.resource_lock:
        now, cpu = clock(), cpu_clock()
        previous = tracker.resource_clock
        if tracker.resource_sample is not None and previous is not None and 0 <= now - previous < 5:
            return dict(tracker.resource_sample, sampleAgeMs=int((now - previous) * 1000))
        percent = None
        if previous is not None and tracker.resource_cpu is not None:
            interval = now - previous
            delta = cpu - tracker.resource_cpu
            if 0 < interval <= 30 and delta >= 0:
                measured = delta / interval * 100
                if math.isfinite(measured):
                    percent = measured
        current_system = system_clock()
        system = system_cpu_delta(tracker.system_cpu, current_system) if previous is not None and 0 < now - previous <= 30 else None
        tracker.system_cpu = current_system
        memory = host_memory()
        host = None
        if isinstance(memory, dict) and memory.get('origin') == 'MEASURED':
            total, available = memory.get('total_bytes'), memory.get('available_bytes')
            source = memory.get('source')
            if (source in {'WINDOWS_GLOBAL_MEMORY_STATUS', 'PROC_MEMINFO', 'CGROUP_V2_LIMIT'}
                    and integer(total) and total > 0 and integer(available) and available <= total):
                host = {'source': source, 'totalBytes': total, 'availableBytes': available}
        tracker.resource_clock, tracker.resource_cpu = now, cpu
        tracker.resource_sample = {'schemaVersion': 1, 'scope': 'this_installation',
                                   'processCpuPercent': percent, 'hostMemory': host, 'systemCpu': system,
                                   'cpuTemperature': cpu_temperature_snapshot()}
        return dict(tracker.resource_sample, sampleAgeMs=0)


def gpu_resource_snapshot(runtime, tracker, *, clock=time.monotonic):
    """Independent, bounded dashboard observation; never reserve inference memory."""
    from v14.inference_device_memory import observation_identity, device_memory_snapshot, nvidia_memory
    from v14.inference_resources import integer
    with tracker.resource_lock:
        identity = observation_identity(runtime)
        now = clock()
        if identity is None:
            tracker.gpu_resource_identity = tracker.gpu_resource_at = tracker.gpu_resource_sample = None
            return None
        if (identity == tracker.gpu_resource_identity and tracker.gpu_resource_at is not None
                and 0 <= now - tracker.gpu_resource_at < 5):
            sample = tracker.gpu_resource_sample
            return None if sample is None else dict(sample, sampleAgeMs=int((now - tracker.gpu_resource_at) * 1000))
        observed = device_memory_snapshot(runtime, clock=clock,
                                          probe=lambda device: nvidia_memory(device, include_utilization=True, include_temperature=True))
        sample = None
        if (observed.get('origin') == 'MEASURED' and observed.get('source') == 'NVIDIA_SMI'
                and observed.get('profile_digest') == identity and observation_identity(runtime) == identity):
            total, available = observed.get('total_bytes'), observed.get('available_bytes')
            if integer(total) and total > 0 and integer(available) and available <= total:
                utilization = observed.get('utilization_percent')
                sample = {'source': 'NVIDIA_SMI', 'totalBytes': total, 'availableBytes': available,
                          'utilizationPercent': utilization if type(utilization) is int and 0 <= utilization <= 100 else None}
        if sample is not None and type(observed.get('temperature_celsius')) is int and 0 <= observed['temperature_celsius'] <= 150:
            sample['temperatureCelsius'] = observed['temperature_celsius']
        tracker.gpu_resource_identity, tracker.gpu_resource_at, tracker.gpu_resource_sample = identity, now, sample
        return None if sample is None else dict(sample, sampleAgeMs=int((clock() - now) * 1000))


def client_snapshot(runtime, service, tracker, principal, ownership, *, inventory_preview=False):
    """Same measured dashboard contract, with device/activity/history scoped to the admitted caller."""
    include_inventory = 'tools' in principal.scopes
    result = desktop_snapshot(runtime, service, tracker, principal=principal.id, ownership=ownership,
                              inventory_preview=inventory_preview, include_inventory=include_inventory)
    result.update(schema='gptmobile.gateway.dashboard.v1', schemaVersion=1, instanceId=service.instance_id, scope='admitted_identity',
                  serviceScope='this_installation', historyLimit=100,
                  availability={'devices': True, 'activities': True, 'service': True, 'capabilities': include_inventory,
                                'usage': bool(result['usage'].get('available')),
                                'openJobs': result['openJobs'] is not None,
                                'history': result['historyError'] is None and bool(runtime.GATEWAY_DURABLE_JOBS and runtime.durable_job_initialized)})
    if principal.engineering_allowed:
        try:
            result['resources'] = resource_snapshot(tracker)
            gpu = gpu_resource_snapshot(runtime, tracker)
            if gpu is not None:
                result['resources'] = dict(result['resources'], gpu=gpu)
        except Exception:
            # Optional measurements must not interrupt an otherwise valid dashboard.
            pass
    return result
