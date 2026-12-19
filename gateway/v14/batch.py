"""Dependency-aware read bundles over exact, authorized MCP bindings.

Native Android tools stay client-owned. Writes use their existing individual
approval/transaction path and are never accepted by this aggregate read tool.
"""
import contextvars
import hashlib
import json
import math
import ssl
from email.utils import parsedate_to_datetime
import random
import threading
import time
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait

from gateway_security import current_device
from v14.actions import current_gateway_job_id, canonical_json
from v14.capability_inventory import register_local_tool
from v14.contracts import validate_arguments
from v14.engineering_secret_scan import connection_credentials, tool_projection
from v14.github_credential_use import mcp_credential_guard
from v14.operations import MUTATION, operation_class
from v14.results import bound_result

TOOL_NAME = 'gateway_batch'
MAX_CALLS = 20
MAX_RESULT_BYTES = 8 * 1024 * 1024


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False).encode()).hexdigest()


def validate_plan(arguments, definitions, metadata):
    if not isinstance(arguments, dict) or set(arguments) - {'calls'}:
        raise ValueError('A batch requires only calls')
    calls = arguments.get('calls')
    if not isinstance(calls, list) or not 1 <= len(calls) <= MAX_CALLS:
        raise ValueError('A batch requires 1–20 calls')
    ids, nodes = set(), []
    for call in calls:
        if not isinstance(call, dict) or set(call) - {'id', 'tool', 'arguments', 'depends_on'}:
            raise ValueError('Invalid batch call')
        node_id, name, args = call.get('id'), call.get('tool'), call.get('arguments')
        if not isinstance(node_id, str) or not 1 <= len(node_id) <= 64 or node_id in ids:
            raise ValueError('Batch IDs must be unique bounded strings')
        if not isinstance(name, str) or name not in definitions or name == TOOL_NAME or not isinstance(args, dict):
            raise ValueError('Unknown batch tool or malformed arguments')
        meta = metadata.get(name, {})
        # A remote readOnlyHint or a read-looking alias is not authorization.
        if operation_class(meta.get('tool'), args) == MUTATION:
            raise ValueError('Only reviewed read operations may enter a gateway batch')
        validate_arguments(meta.get('inputSchema', definitions[name]['function']['parameters']), args)
        deps = call.get('depends_on', [])
        if not isinstance(deps, list) or any(not isinstance(item, str) for item in deps) or len(set(deps)) != len(deps):
            raise ValueError('Invalid dependencies')
        ids.add(node_id)
        nodes.append({'id': node_id, 'tool': name, 'arguments': args, 'depends_on': deps})
    if any(node['id'] in node['depends_on'] or not set(node['depends_on']) <= ids for node in nodes):
        raise ValueError('Unknown or self dependency')
    checked = set()
    while len(checked) < len(nodes):
        ready = [node['id'] for node in nodes if node['id'] not in checked and set(node['depends_on']) <= checked]
        if not ready:
            raise ValueError('Batch dependency cycle')
        checked.update(ready)
    canonical_json(nodes, maximum_bytes=512 * 1024)
    return nodes


class BatchJournal:
    """Same SQLite journal as gateway jobs/actions; complete receipts precede progress."""
    def __init__(self, runtime):
        self.runtime = runtime

    def transaction(self, operation):
        if not self.runtime.GATEWAY_DURABLE_JOBS:
            raise ValueError('Durable jobs are required for batch execution')
        if not self.runtime.durable_job_initialized:
            self.runtime.init_durable_job_store()
        with self.runtime.durable_job_lock:
            db = self.runtime._durable_connect()
            try:
                with db:
                    db.execute('CREATE TABLE IF NOT EXISTS gateway_batches ('
                               'principal TEXT NOT NULL, job_id TEXT NOT NULL, batch_id TEXT NOT NULL, '
                               'plan_hash TEXT NOT NULL, plan_json TEXT NOT NULL, receipts_json TEXT NOT NULL, '
                               'updated_at REAL NOT NULL, PRIMARY KEY(principal,job_id,batch_id))')
                    return operation(db)
            finally:
                db.close()

    def open(self, principal, job_id, batch_id, plan, binding):
        raw, plan_hash = canonical_json({'plan': plan, 'binding': binding}, maximum_bytes=1024 * 1024)
        def read(db):
            row = db.execute('SELECT plan_hash,receipts_json FROM gateway_batches WHERE principal=? AND job_id=? AND batch_id=?',
                             (principal, job_id, batch_id)).fetchone()
            if row:
                if row[0] != plan_hash:
                    raise ValueError('Batch identity, connection or arguments changed')
                return json.loads(row[1])
            db.execute('DELETE FROM gateway_batches WHERE updated_at<?', (time.time() - 7 * 86400,))
            if db.execute('SELECT COUNT(*) FROM gateway_batches').fetchone()[0] >= 512:
                raise ValueError('Batch journal capacity reached')
            db.execute('INSERT INTO gateway_batches VALUES(?,?,?,?,?,?,?)',
                       (principal, job_id, batch_id, plan_hash, raw, '{}', time.time()))
            return {}
        return self.transaction(read)

    def save(self, principal, job_id, batch_id, receipts):
        raw, _ = canonical_json(receipts, maximum_bytes=MAX_RESULT_BYTES)
        def write(db):
            updated = db.execute('UPDATE gateway_batches SET receipts_json=?,updated_at=? WHERE principal=? AND job_id=? AND batch_id=?',
                                 (raw, time.time(), principal, job_id, batch_id))
            if updated.rowcount != 1:
                raise ValueError('Batch checkpoint disappeared')
        self.transaction(write)


def deferred_read(result):
    """Only typed read cooldowns are eligible for timed replay."""
    return (isinstance(result, dict) and isinstance(result.get('error'), dict)
            and result['error'].get('code') in {'BATCH_READ_DEFERRED', 'BATCH_READ_TRANSPORT_DEFERRED'})


def is_rate_limit_response(status, headers):
    if status == 429:
        return True
    if status != 403:
        return False
    normalized = {str(key).lower(): str(value) for key, value in headers.items()}
    return 'retry-after' in normalized or normalized.get('x-ratelimit-remaining') == '0'


def deferred_receipt(error, attempt):
    """Keep sanitized cooldown evidence instead of erasing an HTTP 429 inside a batch."""
    response = getattr(error, 'response', None)
    status = getattr(response, 'status_code', None)
    headers = getattr(response, 'headers', {}) or {}
    if not is_rate_limit_response(status, headers):
        return None
    now = time.time()
    wait, source = provider_rate_limit_delay(headers, attempt + 1, now)
    return {'isError': True, 'error': {
        'code': 'BATCH_READ_DEFERRED', 'http_status': 429,
        'original_status': status, 'retry_at': round(now + wait, 3),
        'retry_source': source}, 'dispatched': getattr(error, 'dispatched', True)}


class BatchTransportWait(TimeoutError):
    """A retained read cooldown, not a newly observed HTTP response."""
    def __init__(self, receipt, retry_after_seconds):
        from types import SimpleNamespace
        super().__init__('GitHub source batch is awaiting transport recovery')
        self.retry_after_seconds = retry_after_seconds
        status = receipt.get('http_status')
        self.response = (SimpleNamespace(status_code=status, headers={'Retry-After': str(retry_after_seconds)})
                         if type(status) is int and status in {500, 502, 503, 504} else None)


def transport_deferred_receipt(error, attempt):
    """Retain only eligible read failures, including long valid Retry-After hints."""
    import requests
    response = getattr(error, 'response', None)
    status = getattr(response, 'status_code', None)
    if status not in {500, 502, 503, 504} and (status is not None or not isinstance(
            error, (TimeoutError, requests.Timeout, requests.ConnectionError, requests.exceptions.ChunkedEncodingError))):
        return None
    delay = retry_delay(error, attempt, max_retry_after=None)
    if delay is None:
        return None
    result = {'isError': True, 'error': {'code': 'BATCH_READ_TRANSPORT_DEFERRED',
              'type': type(error).__name__, 'attempts': attempt + 1,
              'retry_at': time.time() + max(5, delay), 'retry_source': 'TRANSIENT_TRANSPORT'}}
    if status is not None:
        result['error']['http_status'] = status
    # No synthetic response status or positive dispatch claim on a timeout.
    dispatched = getattr(error, 'dispatched', None)
    if type(dispatched) is bool:
        result['dispatched'] = dispatched
    return result


def failed(result):
    return not isinstance(result, dict) or result.get('isError') is True or result.get('error') is not None


def provider_rate_limit_delay(headers, attempt, now):
    """Preserve server deadlines for durable jobs, including waits longer than a worker lease."""
    headers = {key.lower(): value for key, value in headers.items()}
    hints = []
    if 'retry-after' in headers:
        value = headers['retry-after']
        try:
            seconds = float(value)
        except (TypeError, ValueError, OverflowError):
            try:
                seconds = parsedate_to_datetime(str(value)).timestamp() - now
            except (TypeError, ValueError, OverflowError, OSError):
                seconds = None
        if seconds is not None and math.isfinite(seconds):
            hints.append((max(0.0, seconds), 'RETRY_AFTER'))
    if 'x-ratelimit-reset' in headers and str(headers.get('x-ratelimit-remaining', '0')) == '0':
        try:
            epoch = float(headers['x-ratelimit-reset'])
            if epoch >= 1_000_000_000_000:
                epoch /= 1000
            if math.isfinite(epoch) and epoch >= 1_000_000_000 and epoch > now:
                hints.append((epoch - now, 'RATE_LIMIT_RESET'))
        except (TypeError, ValueError, OverflowError):
            pass
    delay, source = max(hints, default=(min(600, 30 * 2 ** min(5, max(0, attempt - 1))), 'APP_BACKOFF'))
    return max(1.0, delay) + random.uniform(0, .25), source


def retry_delay(error, attempt, *, max_retry_after=120, now=None):
    """A safe-read retry delay, or None when recovery requires explicit action.

    A server cooldown is a lower bound, not a value to clamp downward. Long
    cooldowns are handed back to the durable task rather than retried early.
    """
    import requests
    current, seen = error, set()
    while current is not None and id(current) not in seen and len(seen) < 16:
        seen.add(id(current))
        if isinstance(current, (ssl.SSLError, requests.exceptions.SSLError, requests.exceptions.ProxyError,
                                PermissionError, InterruptedError)):
            return None
        current = current.__cause__ or current.__context__
    response = getattr(error, 'response', None)
    status = getattr(response, 'status_code', None)
    if status is not None and status not in {429, 500, 502, 503, 504}:
        return None
    if status is None and not isinstance(error, (TimeoutError, requests.Timeout, requests.ConnectionError,
                                                  requests.exceptions.ChunkedEncodingError)):
        return None
    headers = getattr(response, 'headers', {}) or {}
    value = next((value for key, value in headers.items() if str(key).lower() == 'retry-after'), None)
    retry_after = 0.0
    if value is not None:
        try:
            retry_after = float(value)
        except (TypeError, ValueError, OverflowError):
            try:
                retry_after = parsedate_to_datetime(str(value)).timestamp() - (time.time() if now is None else now())
            except (TypeError, ValueError, OverflowError):
                # An unparseable explicit cooldown is not permission to guess a
                # shorter wait. Preserve the failure for an explicit refresh.
                return None
        if not math.isfinite(retry_after) or max_retry_after is not None and retry_after > max_retry_after:
            return None
        retry_after = max(0.0, retry_after)
    if isinstance(error, BatchTransportWait):
        retry_after = max(retry_after, error.retry_after_seconds)
        if max_retry_after is not None and retry_after > max_retry_after:
            return None
    return max(retry_after, min(8, .5 * 2 ** min(4, max(0, attempt))) + random.uniform(0, .25))


class BatchExecutor:
    def __init__(self, maximum=20):
        self.maximum = max(1, min(20, maximum))
        self.admission = threading.BoundedSemaphore(2)

    def execute(self, nodes, invoke, receipts=None, checkpoint=lambda results: None,
                progress=lambda value: None, cancel_event=None, *, defer_transient_reads=False):
        if not self.admission.acquire(blocking=False):
            raise TimeoutError('Batch capacity occupied')
        cancel = cancel_event if cancel_event is not None else threading.Event()
        halted = threading.Event()
        results = dict(receipts or {})
        if not set(results) <= {node['id'] for node in nodes}:
            self.admission.release()
            raise ValueError('Batch receipts do not match the plan')
        # Only timed, read-only deferrals may be removed from completed receipts.
        # Previously successful sibling reads are never redispatched on resume.
        # Transport deferral is explicitly enabled by the durable engineering owner.
        for node_id, receipt in list(results.items()):
            if deferred_read(receipt):
                retry_at = receipt['error'].get('retry_at')
                if isinstance(retry_at, (int, float)) and retry_at <= time.time():
                    del results[node_id]
        started, width, healthy = time.monotonic(), min(5, self.maximum), 0
        pending = [node for node in nodes if node['id'] not in results]
        active = {}
        def report():
            progress({'progress': len(results), 'total': len(nodes), 'active': len(active),
                      'queued': len(pending), 'concurrency': width,
                      'failed': sum(failed(value) for value in results.values()),
                      'elapsed_ms': round((time.monotonic() - started) * 1000),
                      'message': f'Batch {len(results)}/{len(nodes)} · {len(active)} running · {len(pending)} queued'})
        def stopping():
            return halted.is_set() or cancel.is_set()

        def wait_backoff(delay):
            until = time.monotonic() + delay
            while not stopping():
                remaining = until - time.monotonic()
                if remaining <= 0:
                    return False
                cancel.wait(min(.1, remaining))
            return True

        def run(node):
            before = time.monotonic()
            for attempt in range(3):
                if stopping():
                    raise InterruptedError('Batch canceled')
                try:
                    return invoke(node), (time.monotonic() - before) * 1000, attempt
                except InterruptedError:
                    halted.set()
                    raise
                except Exception as error:
                    deferred = deferred_receipt(error, attempt)
                    if deferred is not None:
                        return deferred, (time.monotonic() - before) * 1000, attempt
                    delay = retry_delay(error, attempt)
                    if delay is None or attempt == 2 or (defer_transient_reads and isinstance(error, BatchTransportWait)):
                        if defer_transient_reads:
                            deferred = transport_deferred_receipt(error, attempt)
                            if deferred is not None:
                                return deferred, (time.monotonic() - before) * 1000, attempt
                        # No source, arguments, credentials or exception text in telemetry.
                        detail = {'code': 'BATCH_READ_FAILED', 'type': type(error).__name__, 'attempts': attempt + 1}
                        status = getattr(getattr(error, 'response', None), 'status_code', None)
                        if type(status) is int and 100 <= status <= 599:
                            detail['http_status'] = status
                        return {'isError': True, 'error': detail}, (time.monotonic() - before) * 1000, attempt
                    if wait_backoff(delay):
                        raise InterruptedError('Batch canceled during retry backoff')
        try:
            pool = ThreadPoolExecutor(max_workers=self.maximum, thread_name_prefix='github-batch')
            try:
                report()
                while pending or active:
                    if stopping():
                        halted.set()
                    # Stop dispatch immediately, then drain admitted reads. A
                    # successful in-flight response still needs a durable receipt.
                    for node in pending[:] if not halted.is_set() else []:
                        if stopping():
                            halted.set()
                            break
                        if not set(node['depends_on']) <= results.keys():
                            continue
                        # An upstream cooldown is not an irrecoverable dependency
                        # failure; leave its descendants undispatched and unreceipted.
                        if any(deferred_read(results[dep]) for dep in node['depends_on']):
                            continue
                        if any(failed(results[dep]) for dep in node['depends_on']):
                            results[node['id']] = {'isError': True, 'error': {'code': 'DEPENDENCY_FAILED'}, 'dispatched': False}
                            pending.remove(node)
                            checkpoint(results)
                            continue
                        if len(active) >= width:
                            continue
                        # Identical reads in this bundle share a receipt. A dependency
                        # cannot be skipped just because another node has equal arguments.
                        key = digest([node['tool'], node['arguments']])
                        same = next((other for other in nodes if other['id'] in results and
                                     digest([other['tool'], other['arguments']]) == key and not failed(results[other['id']])), None)
                        if same:
                            results[node['id']] = results[same['id']]
                            pending.remove(node)
                            checkpoint(results)
                            continue
                        if any(digest([other['tool'], other['arguments']]) == key for other in active.values()):
                            continue
                        context = contextvars.copy_context()
                        active[pool.submit(context.run, run, node)] = node
                        pending.remove(node)
                    report()
                    if not active:
                        if halted.is_set():
                            break
                        if pending:
                            if any(any(deferred_read(results.get(dep)) for dep in node['depends_on']) for node in pending):
                                break
                            raise ValueError('Batch dependencies cannot advance')
                        break
                    done, _ = wait(active, timeout=.1, return_when=FIRST_COMPLETED)
                    for future in done:
                        node = active.pop(future)
                        try:
                            result, elapsed, retries = future.result()
                        except InterruptedError:
                            # Cancellation is not a completed read failure. Keep
                            # this node pending for an explicit resumed batch.
                            halted.set()
                            continue
                        results[node['id']] = result
                        checkpoint(results)
                        if failed(result) or retries or elapsed >= 15000:
                            width, healthy = max(1, width // 2), 0
                        else:
                            healthy += 1
                            if healthy >= width:
                                width, healthy = min(self.maximum, width + 1), 0
                        report()
            except BaseException:
                halted.set()
                raise
            finally:
                # Keep admission until actual workers exit. Releasing it while
                # reads still run would let cancellation bypass backpressure.
                pool.shutdown(wait=True, cancel_futures=True)
                for future, node in active.items():
                    if future.cancelled():
                        continue
                    try:
                        result, _, _ = future.result()
                    except InterruptedError:
                        continue  # Unobserved reads remain resumable, never failed receipts.
                    results[node['id']] = result
                    checkpoint(results)
            if stopping():
                raise InterruptedError('Batch canceled; completed receipts retained')
            return results
        finally:
            self.admission.release()


def install_batch(runtime):
    catalog, dispatch, route = runtime.get_all_mcp_tools, runtime.execute_mcp_tool, runtime.get_gateway_tool_route
    journal, executor = BatchJournal(runtime), BatchExecutor()
    runtime.gateway_batch_executor = executor
    definition = {'type': 'function', 'function': {
        'name': TOOL_NAME,
        'description': 'Retrieve 1–20 independent GitHub reads in one durable batch. Use exact advertised PC tool names and fully specified arguments. depends_on contains call IDs in this batch. Writes, client tools and approvals must use their individual tools after reading the results.',
        'parameters': {'type': 'object', 'additionalProperties': False, 'required': ['calls'], 'properties': {
            'calls': {'type': 'array', 'minItems': 1, 'maxItems': MAX_CALLS, 'items': {
                'type': 'object', 'additionalProperties': False, 'required': ['id', 'tool', 'arguments'], 'properties': {
                    'id': {'type': 'string', 'minLength': 1, 'maxLength': 64}, 'tool': {'type': 'string'},
                    'arguments': {'type': 'object'}, 'depends_on': {'type': 'array', 'items': {'type': 'string'}, 'maxItems': MAX_CALLS}}}}}}}}

    register_local_tool(runtime, definition)

    def list_tools(force_refresh=False):
        definitions = catalog(force_refresh)
        if runtime.GATEWAY_DURABLE_JOBS and any(operation_class(runtime.mcp_tool_metadata.get(item['function']['name'], {}).get('tool'), {}) != MUTATION for item in definitions):
            return definitions + [definition]
        return definitions

    def execute(name, arguments, progress_callback=None, cancel_event=None, call_id=None):
        if name != TOOL_NAME:
            return dispatch(name, arguments, progress_callback, cancel_event, call_id=call_id)
        principal, job_id = current_device.get(), current_gateway_job_id.get()
        if not principal or principal == 'unowned' or not job_id or not call_id:
            raise ValueError('Batch execution requires a trusted principal, job and call ID')
        definitions = {item['function']['name']: item for item in catalog()}
        nodes = validate_plan(arguments, definitions, runtime.mcp_tool_metadata)
        configs = runtime.load_mcp_config()
        binding = digest([configs, definitions])
        batch_id = digest(str(call_id))
        servers = {node['id']: runtime.mcp_tool_metadata[node['tool']]['server'] for node in nodes}
        check_policy = mcp_credential_guard((name, configs[name]) for name in set(servers.values()))
        saved = journal.open(principal, job_id, batch_id, nodes, binding)
        # Re-project each older result under its own binding. Keep dependency
        # keys intact and never truncate an unfiltered result into a text preview.
        credentials = {key: connection_credentials(configs[name]) for key, name in servers.items()}
        receipts = {key: tool_projection(value, credentials[key]) for key, value in saved.items() if key in credentials}
        def invoke(node):
            check_policy()
            if digest([runtime.load_mcp_config(), {item['function']['name']: item for item in catalog()}]) != binding:
                raise ValueError('Batch connection revision changed')
            return runtime._execute_mcp_tool_single(node['tool'], node['arguments'], cancel_event=cancel_event,
                                                    call_id='batch_' + digest([call_id, node['id']]))
        results = executor.execute(nodes, invoke, receipts, lambda value: journal.save(principal, job_id, batch_id, value),
                                   progress_callback or (lambda value: None), cancel_event)
        body = {'schema': 'gateway.batch.v1', 'batch_id': batch_id, 'job_id': job_id,
                'complete': not any(failed(value) for value in results.values()),
                'results': [{'id': node['id'], 'result': json.loads(bound_result(results.get(node['id'],
                    {'isError': True, 'error': {'code': 'BATCH_DEPENDENCY_DEFERRED'}, 'dispatched': False}), 16000))} for node in nodes]}
        check_policy()
        if digest([runtime.load_mcp_config(), {item['function']['name']: item for item in catalog()}]) != binding:
            raise ValueError('Batch connection revision changed while reading')
        check_policy()
        return {'content': [{'type': 'text', 'text': json.dumps(body, ensure_ascii=False)}],
                'isError': not body['complete'], 'gateway_engine_calls': len(nodes)}

    def owned_route(name, client_tool_names=None, llama_native_names=None):
        if name == TOOL_NAME and name not in set(client_tool_names or []):
            return 'gateway_mcp'
        return route(name, client_tool_names, llama_native_names)
    runtime.get_all_mcp_tools = list_tools
    runtime.execute_mcp_tool = execute
    runtime.get_gateway_tool_route = owned_route
