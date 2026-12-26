"""Request-scoped evidence at the actual chat transport boundary.

The client correlation value is never authentication. A held receipt contains
only the selected alias, installation, provider and measured counters. The
database only holds the delivery marker while a durable request is queued.
"""
from __future__ import annotations

from collections import OrderedDict
from contextvars import ContextVar
import hashlib
import math
import os
import re
import threading
import time
from urllib.parse import urlencode, urlsplit

import httpx
from gateway_security import current_device
from gateway_v13_runtime import GatewayContractError
from v14.execution_binding import ExecutionBindingError, configured_route
from v14.gateway_automatic import telemetry_caller
from v14.inference_device_memory import nvidia_host_sample
from v14.private_inference import local_backend
from v14.retrieval_local import LocalSession, _json, local_target, verify_model

TRACE = '_gateway_observation_id'
STRICT = '_gateway_local_only'
ID_HEADER = 'X-Nexus-Execution-ID'
OBSERVATION_HEADER = 'X-Nexus-Observation-Key'
LOCAL_HEADER = 'X-Nexus-Local-Only'
_ID = re.compile(r'(?:[a-fA-F0-9]{32}|[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12})')
_current = ContextVar('gateway_execution_observation', default=None)


def execution_id(headers):
    value = headers.get(ID_HEADER)
    if value is not None and (len(headers.getlist(ID_HEADER)) != 1 or not _ID.fullmatch(value)):
        raise ExecutionBindingError('EXECUTION_ID_INVALID', 'Use one fresh execution identifier.', 400)
    return value


def _receipt_key(principal, trace, peer, observation_key):
    if principal != 'network:shared':
        return trace
    # An unpaired listener is not an authenticated owner. Bind its per-turn
    # observation to the socket peer and a separate per-attempt key, never the last
    # host-wide request. Never put its IP or the raw observation key on disk.
    if not peer or not trace or not re.fullmatch(
            r'[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}', trace):
        raise ExecutionBindingError('EXECUTION_ID_INVALID', 'This connection requires a fresh UUIDv4.', 400)
    if not observation_key or not re.fullmatch(r'[0-9a-fA-F]{32}', observation_key):
        raise ExecutionBindingError('EXECUTION_OBSERVATION_KEY_REQUIRED', 'A fresh observation key is required.', 400)
    return hashlib.sha256((peer + '/' + trace + '/' + observation_key).encode()).hexdigest()


def route(runtime):
    provider = str(getattr(runtime, 'GATEWAY_INFERENCE_PROVIDER', None)
                   or os.getenv('GATEWAY_INFERENCE_PROVIDER') or 'LLAMA').upper()
    try:
        configured = configured_route(runtime, provider)
    except ExecutionBindingError:
        return 'UNKNOWN', None
    try:
        return provider, local_backend(configured['endpoint'])
    except (ValueError, TypeError):
        return provider, None


def _measurements(data):
    def count(value):
        return value if type(value) is int and 0 <= value <= 2**31 - 1 else None

    def positive(value):
        return type(value) in (float, int) and 0 < value <= 1e12 and math.isfinite(value)

    usage = data.get('usage') if isinstance(data.get('usage'), dict) else {}
    timings = data.get('timings') if isinstance(data.get('timings'), dict) else {}
    result = {}
    for key, usage_key, phase, rate_key in (
        ('inputTokens', 'prompt_tokens', 'prompt', 'promptTps'),
        ('outputTokens', 'completion_tokens', 'predicted', 'generationTps'),
    ):
        total, processed = count(usage.get(usage_key)), count(timings.get(phase + '_n'))
        if total is not None or processed is not None:
            result[key] = total if total is not None else processed
        rate, ms = timings.get(phase + '_per_second'), timings.get(phase + '_ms')
        # The total prompt can include cached tokens. Only divide newly
        # processed tokens by their measured phase time.
        if not positive(rate) and processed and positive(ms):
            rate = 1000 * processed / ms
        if positive(rate):
            result[rate_key] = round(rate, 3)
    return result


def _strict_weights(root, model, provider):
    if provider == 'OLLAMA':
        verify_model(root, model, provider)
        return
    # llama.cpp router configurations expose one /props allocation per
    # selected model. A generic router catalogue alone is insufficient.
    try:
        with httpx.Client(follow_redirects=False, trust_env=False, timeout=4) as client:
            rows = _json(client, 'GET', root + '/v1/models')['data']
            selected, = [item for item in rows if item['id'] == model]
            query = urlencode({'model': model, 'autoload': 'false'})
            props = _json(client, 'GET', root + '/props?' + query)
            path = props.get('model_path')
            identity = props.get('model_alias') or props.get('model_id')
            if ((identity or len(rows) != 1) and identity != model
                    or not isinstance(path, str) or not path.lower().endswith('.gguf')
                    or '://' in path or path.startswith(('//', '\\\\'))
                    or any(item.get('remote_host') or item.get('remote_model') for item in (props, selected))):
                raise ValueError()
    except (ValueError, KeyError, TypeError, AttributeError, RecursionError, httpx.HTTPError) as error:
        raise ExecutionBindingError('EXECUTION_PRIVACY_BLOCKED',
            'Could not verify the exact selected model on a local GGUF runtime. No cloud fallback was attempted.') from error


class ExecutionTelemetry:
    def __init__(self, runtime, service, *, clock=time.monotonic):
        self.runtime, self.service, self.clock = runtime, service, clock
        self.lock = threading.Lock()
        self.receipts = OrderedDict()
        self.hardware_lock = threading.Lock()
        self.hardware = {}
        self.sample_at = -math.inf
        self.sampling = False

    def installation(self, principal=None):
        if principal != 'network:shared' and self.runtime.GATEWAY_DURABLE_JOBS:
            return self.runtime.gateway_conversations.gateway_id()
        return self.service.instance_id

    def bind(self, headers, payload, principal, peer=None):
        if TRACE in payload or STRICT in payload:
            raise ExecutionBindingError('EXECUTION_SELECTION_INVALID', 'Reserved execution metadata.', 400)
        trace = execution_id(headers)
        strict = headers.get(LOCAL_HEADER)
        if strict is not None and (len(headers.getlist(LOCAL_HEADER)) != 1 or strict != '1' or not trace):
            raise ExecutionBindingError('EXECUTION_PRIVACY_BLOCKED', 'Local-only execution requires a trace and an explicit 1.', 400)
        if not trace:
            return None
        if not telemetry_caller(principal):
            raise ExecutionBindingError('EXECUTION_IDENTITY_REQUIRED', 'A verified chat identity is required.', 403)
        model = payload.get('model')
        if (not isinstance(model, str) or not 0 < len(model) <= 256 or model.strip() != model
                or any(ord(x) < 32 or 127 <= ord(x) < 160 for x in model)):
            raise ExecutionBindingError('EXECUTION_MODEL_IDENTITY_INVALID', 'Select one explicit model.', 400)
        if strict:
            if not route(self.runtime)[1] or model.lower().endswith((':cloud', '-cloud')):
                raise ExecutionBindingError('EXECUTION_PRIVACY_BLOCKED', 'A loopback model backend is required.')
            payload[STRICT] = True
        payload[TRACE] = _receipt_key(principal.id, trace, peer, headers.get(OBSERVATION_HEADER))
        return trace

    def record(self, key, fields):
        with self.lock:
            now = self.clock()
            self.receipts[key] = (now, fields.copy())
            self.receipts.move_to_end(key)
            while len(self.receipts) > 512 or now - next(iter(self.receipts.values()))[0] > 600:
                self.receipts.popitem(last=False)

    def desktop_summary(self):
        """Recent measured rates on the local admin surface, no account or request IDs."""
        with self.lock:
            for stamp, fields in reversed(self.receipts.values()):
                if self.clock() - stamp > 30:
                    break
                if fields['state'] in ('DISPATCHED', 'VERIFIED'):
                    return {k: fields[k] for k in ('state', 'inputTokens', 'outputTokens',
                                                  'promptTps', 'generationTps') if k in fields}
        return {}

    def _sample_hardware(self):
        sample = {}
        try:
            sample = nvidia_host_sample(self.runtime)
        except Exception:
            pass  # Optional driver diagnostics must not impair chat or expose error text.
        finally:
            with self.hardware_lock:
                self.hardware = sample
                self.sample_at = self.clock()
                self.sampling = False

    def snapshot(self, principal, trace, peer=None, observation_key=None):
        key = _receipt_key(principal, trace, peer, observation_key)
        provider, root = route(self.runtime)
        result = dict(version=1, gatewayId=self.installation(principal), localBackend=bool(root), provider=provider,
                      executionId=trace, state='IDLE')
        with self.lock:
            stamp, fields = self.receipts.get((principal, key), (-math.inf, {}))
            if 0 <= self.clock() - stamp <= 600:
                result.update(fields)
        if principal != 'network:shared' and result['localBackend'] and root:
            # Coalesce observation across polling clients. Never block the
            # physical inference lock or queue while invoking the GPU driver.
            with self.hardware_lock:
                age = self.clock() - self.sample_at
                if age >= 0.75 and not self.sampling:
                    self.sampling = True
                    try:
                        threading.Thread(target=self._sample_hardware, name='gateway-gpu-observer', daemon=True).start()
                    except RuntimeError:
                        self.sampling = False
                if 0 <= age < 3:
                    result.update(self.hardware)
        return result

    def wrap(self, original):
        def monitored(payload, *args, **kwargs):
            trace = payload.get(TRACE) if isinstance(payload, dict) else None
            if not trace:
                return original(payload, *args, **kwargs)
            key = (current_device.get(), trace)
            provider, root = route(self.runtime)
            model = payload.get('model')
            local = bool(root) and not model.lower().endswith((':cloud', '-cloud'))
            fields = dict(provider=provider, model=model, localBackend=local,
                          localOnly=payload.get(STRICT) is True, state='ADMITTED')
            scope = _Observation(self, key, fields, root)
            marker = _current.set(scope)
            scope.publish()
            try:
                if fields['localOnly'] and not local:
                    raise ExecutionBindingError('EXECUTION_PRIVACY_BLOCKED', 'The local model route changed.')
                code, body = original(payload, *args, **kwargs)
                if code == 200 and fields['state'] == 'DISPATCHED' and scope.matched:
                    fields['state'] = 'VERIFIED'
                elif code == 200 and fields['state'] != 'MISMATCH':
                    fields['state'] = 'UNVERIFIED'
                if code == 200 and fields['localOnly'] and fields['state'] != 'VERIFIED':
                    raise ExecutionBindingError('EXECUTION_MODEL_IDENTITY_INVALID',
                                                'The selected local model did not return a verified response.', 502)
                return code, body
            except ExecutionBindingError as error:
                return error.status, {'error': {'code': error.code, 'message': str(error), 'retryable': False}}
            finally:
                if fields['state'] in {'ADMITTED', 'DISPATCHED'}:
                    fields['state'] = 'FAILED'
                scope.publish()
                _current.reset(marker)
                if scope.session is not None:
                    scope.session.close()
        return monitored


class _Observation:
    def __init__(self, telemetry, key, fields, root):
        self.telemetry, self.key, self.fields, self.root = telemetry, key, fields, root
        self.matched = False
        self.session = LocalSession(root) if root else None

    def publish(self):
        self.telemetry.record(self.key, self.fields)


def strict_http_session():
    scope = _current.get()
    return scope.session if scope and scope.fields['localOnly'] else None


def model_session(default):
    scope = _current.get()
    return scope.session if scope and scope.session is not None else default()


def before_dispatch(url, payload):
    scope = _current.get()
    if scope is None:
        return
    fields = scope.fields
    provider, root = route(scope.telemetry.runtime)
    origin = urlsplit(root) if root else None
    target = local_target(url) if origin else None
    if ((provider, root) != (fields['provider'], scope.root) or not isinstance(payload, dict)
            or payload.get('model') != fields['model']
            or origin and ((target.scheme, target.netloc) != (origin.scheme, origin.netloc)
                           or target.query or target.fragment or target.path not in {'/v1/chat/completions', '/chat/completions'})):
        fields['state'] = 'MISMATCH'
        raise GatewayContractError('The selected inference route changed.', 'EXECUTION_MODEL_MISMATCH', 409)
    if fields['localOnly']:
        try:
            _strict_weights(root, fields['model'], provider)
        except ExecutionBindingError as error:
            raise GatewayContractError(str(error), 'EXECUTION_PRIVACY_BLOCKED', 409) from error
    if root and provider == 'LLAMA' and payload.get('stream'):
        payload['timings_per_token'] = True
    for key in ('inputTokens', 'outputTokens', 'promptTps', 'generationTps'):
        fields.pop(key, None)
    scope.matched = False
    fields['state'] = 'DISPATCHED'
    scope.publish()


def observe(data, *, final=False):
    scope = _current.get()
    if scope is None or not isinstance(data, dict):
        return
    fields = scope.fields
    actual = data.get('model')
    remote = bool(data.get('remote_host') or data.get('remote_model'))
    if (actual is not None and actual != fields['model']) or remote:
        fields['state'] = 'MISMATCH'
        if remote:
            fields['localBackend'] = False
        scope.publish()
        if fields['localOnly']:
            raise GatewayContractError('The backend reported a different model or remote execution.',
                                       'EXECUTION_MODEL_MISMATCH', 502)
        # A permissive provider may report an expanded alias. Keep the
        # original response usable, but never qualify that identity.
        return
    if final:
        scope.matched = actual == fields['model']
    values = _measurements(data)
    if values and any(fields.get(k) != v for k, v in values.items()):
        fields.update(values)
        scope.publish()
