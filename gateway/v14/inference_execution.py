"""Selected-only model admission and receipts at every physical POST boundary.

The context is deliberately inherited by bounded transport repairs. A logical
call may contain two physical requests; each receives its own fenced receipt.
"""
from __future__ import annotations

import copy
import hashlib
import math
import os
import time
import uuid

from requests.models import complexjson

from v14.adaptive_sampling import resolve_policy, generation_parameters
from v14.engineering_secret_scan import model_projection, require_clean_model_content
from v14.execution_binding import ExecutionBindingError, canonical, fingerprint, template_controls
from v14.inference_budget import fit_engineering_payload, plan_tokens, stage_reserves
from v14.graph_context import admitted_graph_receipt
from v14.task_context import admitted_receipt as admitted_task_context
from v14.execution_budget_receipt import receipt as budget_receipt
from v14.inference_scheduler import admission_context, bound_invocation
from v14.retrieval_local import bound_local_scope
from v14.inference_resources import admission as memory_admission, reservation as memory_reservation
from v14.prefix_cache import cache_for, cold, invalidate_unbound
from v14.debug import diagnostic_execution_event
from v14.batch import is_rate_limit_response
from gateway_v13_runtime import (GatewayContractError, limit_llama_reasoning, normalize_backend_messages,
                                 serialized_reasoning_controls)


def _check_reasoning(binding, payload):
    """Require the exact bound template and budget after each output-cap adjustment."""
    selected = binding['generation_parameters']
    expected = template_controls(binding)
    if 'reasoning_budget_tokens' in selected:
        expected['reasoning_budget_tokens'] = selected['reasoning_budget_tokens']
    expected['max_tokens'] = payload.get('max_tokens')
    limit_llama_reasoning(expected)
    expected.pop('max_tokens')
    actual = {k: payload[k] for k in ('reasoning', 'reasoning_effort', 'chat_template_kwargs',
              'reasoning_budget_tokens', 'thinking_budget_tokens') if k in payload}
    message = payload.get('reasoning_budget_message', '')
    digest = selected.get('reasoning_budget_message_sha256')
    matches = (isinstance(message, str) and hashlib.sha256(message.encode()).hexdigest() == digest
               if digest is not None else 'reasoning_budget_message' not in payload)
    # Canonical JSON keeps boolean false distinct from the integer zero.
    if not matches or canonical(actual) != canonical(expected):
        raise ExecutionBindingError('EXECUTION_PARAMETERS_CHANGED', 'A transport attempted to change the selected reasoning policy.')


def before_physical_dispatch(url, payload):
    from v14.retrieval_local import verify_local_dispatch
    verify_local_dispatch(url, payload)
    from v14.execution_telemetry import before_dispatch
    before_dispatch(url, payload)
    from v14.exclusive_contract import before_dispatch as exclusive_before_dispatch
    exclusive_before_dispatch(url, payload)
    invocation = bound_invocation.get()
    if invocation is not None:
        invocation.before_dispatch(url, payload)
    else:
        # Legacy/unbound requests have no private lease qualifying reuse.
        # They also invalidate any previous bound slot eligibility.
        invalidate_unbound()
        if isinstance(payload, dict):
            cold(payload)


def observe_physical_response(data, response):
    from v14.execution_telemetry import observe
    observe(data, final=True)
    from v14.exclusive_contract import observe_response
    observe_response(data, response)
    invocation = bound_invocation.get()
    if invocation is not None:
        invocation.observe_response(data, response)


def checkpoint_structured_stream(content):
    invocation = bound_invocation.get()
    if invocation is not None:
        invocation.checkpoint_stream(content)


def selected_dispatch_headers():
    invocation = bound_invocation.get()
    return {} if invocation is None else {
        'X-Gateway-Execution-Binding': invocation.binding['binding_id'],
        'X-Gateway-Execution-Owner': fingerprint([invocation.job['principal'], invocation.job['_owner_epoch']]),
        'X-Gateway-Execution-Attempt': invocation.current['attempt_id'],
    }


class BoundModelInvocation:
    def __init__(self, service, job, role):
        self.service, self.job, self.role = service, job, role
        self.runtime, self.store = service.store.runtime, service.store
        self.binding, self.route, self.capability = service.validate_execution(job)
        self.local_only = 'LOCAL_ONLY' in self.binding['required_capability_policy']
        self.current, self.ticket, self.cancellation = None, None, None
        self.model_call_id = 'call_' + uuid.uuid4().hex
        self.physical_count, self.observed_count = 0, 0
        self.initial_budget = self.compaction = None
        self.graph_retrieval = None
        self.task_context, self.dispatched_request = None, None
        self.budget_receipt = job['data'].get('execution_budget_receipt')
        self.stream_checkpoint_size = 0
        self.memory_reservation = None
        self.started = time.monotonic()
        self.sampling_policy = resolve_policy(job['request'], role)
        self.prefix_cache, self.cache_plan = cache_for(self.runtime), None

    def stopped(self):
        return self.cancellation is not None and self.cancellation.is_set()

    def validate_queue(self):
        if self.stopped():
            raise InterruptedError('Engineering inference cancelled before admission')
        if self.role not in {'final summary', 'final report'} and self.store.now() >= self.job['deadline'] - self.job['request'].get('execution_budget', {}).get('final_seconds', 30):
            raise ExecutionBindingError('EXECUTION_FINAL_TIME_RESERVED', 'The remaining execution time is reserved for durable verification and reporting.')
        self.binding, self.route, self.capability = self.service.validate_execution(self.job, force=True)
        self.validate_memory_reservation()

    def validate_memory_reservation(self):
        admitted = self.memory_reservation
        if admitted is None:
            return
        current = memory_reservation(self.runtime, admitted['byte_length'], admitted['tokens'], self.capability)
        # Runtime profiles and allocation metadata can change without changing
        # the selected model or its capability revision. The queued ticket was
        # qualified for the original evidence, so it cannot silently inherit a
        # new allocation/domain or downgrade from a known to an unknown bound.
        if current != admitted['memory_reservation']:
            error = ExecutionBindingError('EXECUTION_MEMORY_REQUIREMENT_CHANGED',
                'The selected backend allocation changed after admission. Refresh its metadata and resume the retained job; no model request was sent.', 409)
            error.retryable = True
            raise error

    def queue_receipt(self, ticket, scheduler):
        self.ticket = ticket
        self.job['data']['inference_queue'] = {'ticket_id': ticket.id, 'lane': ticket.lane,
            'wait_ms': max(0, int((time.monotonic() - ticket.created) * 1000)),
            'state': ticket.state, 'memory': scheduler.snapshot()['memory_observation'],
            'memory_reservation': copy.deepcopy(ticket.memory_reservation)}

    def new_receipt(self):
        self.attempt_started = time.perf_counter_ns()
        rejected_override = os.getenv('GATEWAY_ENGINEERING_REVIEW_MODEL')
        return {'schema_version': 1, 'attempt_id': 'attempt_' + uuid.uuid4().hex, 'model_call_id': self.model_call_id,
                'job_id': self.job['id'], 'binding_id': self.binding['binding_id'],
                'sampling_policy': copy.deepcopy(self.sampling_policy),
                'graph_retrieval': copy.deepcopy(self.graph_retrieval),
                'task_context': copy.deepcopy(self.task_context),
                'binding_revision': fingerprint(self.binding), 'role': self.role,
                'phase': self.job['state'], 'job_revision': self.job['revision'],
                'boot_id': self.service.bindings.boot_id, 'owner_epoch': self.job['_owner_epoch'],
                'lease_id': self.job['_execution_lease'], 'state': 'PRECHECK', 'dispatched': False,
                'requested_model_id': self.binding['requested_model_id'], 'observed_model_id': None,
                'provider_kind': self.binding['provider_kind'],
                'local_only': self.local_only,
                'backend_endpoint_identity': self.binding['backend_endpoint_identity'],
                'identity_status': 'UNAVAILABLE', 'observed_at_ms': int(time.time() * 1000),
                'capability_revision': self.capability['capability_revision'],
                'hardware': self.capability.get('hardware') or {'status': 'NOT_MEASURED'},
                'memory_reservation': copy.deepcopy(self.ticket.memory_reservation) if self.ticket else None,
                'backend_build': self.capability.get('backend_build'),
                'model_revision': self.capability.get('model_revision'),
                'template_digest': self.capability.get('template_digest'),
                'cache': {'enabled': False, 'reason': 'PRIVATE_NAMESPACE_NOT_QUALIFIED',
                          'identity': fingerprint([self.binding, self.job['principal'], self.capability.get('template_digest')])},
                'rejected_configuration': 'SELECTED_PROFILE_OVERRIDE_REJECTED' if rejected_override and rejected_override != self.binding['requested_model_id'] else None}

    def persist(self):
        if self.current['state'] != 'DISPATCHED':
            self.current.setdefault('attempt_elapsed_us', (time.perf_counter_ns() - self.attempt_started) // 1000)
        self.current = model_projection(self.current)
        self.store.record_model_attempt(self.job, self.current)
        self.job['data']['latest_execution_receipt'] = copy.deepcopy(self.current)
        diagnostic_execution_event(self.runtime, self.job['principal'], 'MODEL_EXECUTION',
            binding_id=self.binding['binding_id'], job_id=self.job['id'], state=self.current['state'],
            error_code=self.current.get('error_code'), dispatched=self.current['dispatched'],
            local_duration_ms=max(0, int((time.monotonic() - self.started) * 1000)),
            bounded_attributes={'model_digest': fingerprint(self.binding['requested_model_id']),
                                'endpoint_digest': self.binding['backend_endpoint_identity'],
                                'capability_digest': self.capability['capability_revision']})

    def before_dispatch(self, url, payload):
        self.current = self.new_receipt()
        try:
            self.validate_queue()
            if url != self.route['completion_url'] or payload.get('model') != self.binding['requested_model_id']:
                raise ExecutionBindingError('EXECUTION_DESTINATION_MISMATCH', 'The physical inference destination differs from the accepted selection.')
            if payload.get('tools'):
                raise ExecutionBindingError('EXECUTION_OWNER_MISMATCH', 'Bounded engineering inference cannot dispatch delegated tools.')
            # Cache controls belong to this physical owner. A caller/transport
            # cannot grant cache authority by carrying optimization flags.
            cold(payload)
            if resolve_policy(self.job['request'], self.role) != self.sampling_policy:
                raise ExecutionBindingError('EXECUTION_PARAMETERS_CHANGED', 'The accepted sampling policy changed.')
            selected = generation_parameters(self.binding['generation_parameters'], self.sampling_policy)
            if self.sampling_policy is not None and payload.get('top_p') is not None:
                raise ExecutionBindingError('EXECUTION_PARAMETERS_CHANGED', 'Adaptive sampling varies temperature alone.')
            for key in ('temperature', 'top_p', 'top_k', 'repeat_penalty', 'seed'):
                if key in selected and payload.get(key) != selected[key]:
                    raise ExecutionBindingError('EXECUTION_PARAMETERS_CHANGED', 'A transport attempted to replace a selected generation parameter.')
            _check_reasoning(self.binding, payload)
            # Each transport retry is a new boundary, before cache and tokenizer access.
            require_clean_model_content(payload)
            self.cache_plan = self.prefix_cache.prepare(self, payload)
            self.current['cache'] = copy.deepcopy(self.cache_plan['receipt'])
            budget = plan_tokens(payload, self.capability, lambda request: self.service.capabilities.count(request, self.capability), **stage_reserves(self.capability))
            if self.ticket is not None:
                memory = memory_reservation(self.runtime, len(canonical(payload).encode()), budget['input_tokens'] + budget['output_tokens'], self.capability)
                self.service.scheduler.reserve(self.ticket, memory)
                self.current['memory_reservation'] = copy.deepcopy(memory)
                self.job['data']['inference_queue']['memory_reservation'] = copy.deepcopy(memory)
            self.budget_receipt = budget_receipt(payload, budget, self.binding, self.capability,
                parent=self.budget_receipt, stage=self.role)
            self.job['data']['execution_budget_receipt'] = self.budget_receipt
            # Match requests' JSON writer after normalization and cache selection.
            wire = complexjson.dumps(payload, allow_nan=False).encode('utf-8')
            self.current['request_body'] = {'forecast_bytes': len(wire), 'sha256': hashlib.sha256(wire).hexdigest()}
            controls = ('temperature', 'top_k', 'top_p', 'repeat_penalty', 'max_tokens', 'seed')
            serialized = {key: payload[key] for key in controls if key in payload}
            serialized.update(serialized_reasoning_controls(payload))
            reasoning = (payload.get('chat_template_kwargs') or {}).get(self.binding.get('reasoning_parameter', 'enable_thinking'))
            if type(reasoning) is bool:
                serialized['reasoning'] = reasoning
            self.current['generation_settings'] = {
                'requested': {key: value for key, value in self.binding['generation_parameters'].items()
                              if key in (*controls, 'reasoning', 'reasoning_effort', 'reasoning_budget_tokens', 'preserve_reasoning')},
                'serialized': serialized, 'transmitted': None, 'provider_reported': None}
            self.current.update(execution_budget_receipt=self.budget_receipt, budget=budget, capability_revision=self.capability['capability_revision'],
                                state='DISPATCHED', dispatched=True,
                                reserved_tokens=budget['input_tokens'] + budget['output_tokens'])
            if self.graph_retrieval is not None:
                self.graph_retrieval = admitted_graph_receipt(self.graph_retrieval, payload, dispatched=True)
                self.current['graph_retrieval'] = copy.deepcopy(self.graph_retrieval)
                self.job['data']['graph_retrieval'] = copy.deepcopy(self.graph_retrieval)
            if self.task_context is not None:
                self.task_context = admitted_task_context(self.task_context, payload, state='DISPATCH_INTENT')
                self.current['task_context'] = copy.deepcopy(self.task_context)
                self.job['data']['task_context_receipt'] = copy.deepcopy(self.task_context)
            # The store checks the same lease and total run budget in the write
            # transaction. Persist intent before the socket can send bytes.
            self.persist()
            self.dispatched_request = copy.deepcopy(payload)
            self.physical_count += 1
            if self.ticket is not None:
                self.service.scheduler.transition(self.ticket, 'PREFILL')
        except Exception as error:
            self.prefix_cache.invalidate(self.cache_plan['token'] if self.cache_plan else None)
            self.current.update(state='PRECHECK_REJECTED', dispatched=False,
                                error_code=getattr(error, 'code', type(error).__name__))
            self.persist()
            raise

    def checkpoint_stream(self, content):
        if not isinstance(content, str) or self.current is None or not self.current.get('dispatched'):
            return
        size = len(content.encode())
        if size < self.stream_checkpoint_size + 8192 or size > 512 * 1024:
            return
        if self.stopped():
            raise InterruptedError('Engineering stream cancelled')
        if model_projection(content) != content:
            return
        reference = self.service.artifacts.put_json(self.job, {'protocol_version': 1, 'content': content,
            'complete': False, 'executable': False, 'head_sha': self.job['data'].get('head_sha')}, 'structured-action-partial')
        self.current['partial_action'] = {'reference': reference, 'bytes': size, 'executable': False}
        self.stream_checkpoint_size = size
        self.persist()

    def check_local_response(self, data):
        if not self.local_only or not isinstance(data, dict):
            return
        observed = data.get('model')
        if (data.get('remote_host') or data.get('remote_model')
                or observed is not None and observed != self.binding['requested_model_id']):
            self.job['data']['execution_integrity'] = 'CONTRADICTED'
            self.current.update(state='FAILED', identity_status='CONTRADICTED',
                                error_code='EXECUTION_RESPONSE_IDENTITY_CONTRADICTED',
                                completed_at_ms=int(time.time() * 1000))
            self.persist()
            error = ExecutionBindingError(self.current['error_code'],
                'The selected local model response reported a different model or remote execution. Dependent writes are paused.')
            error.dispatched = True
            raise error

    def observe_response(self, data, response):
        if self.current is None or not self.current['dispatched']:
            raise ExecutionBindingError('EXECUTION_RECEIPT_MISSING', 'No fenced physical dispatch receipt exists for this response.')
        self.check_local_response(data)
        observed = data.get('model') if isinstance(data, dict) else None
        self.current.update(observed_model_id=observed if isinstance(observed, str) and len(observed) <= 256 else None,
                            http_status=getattr(response, 'status_code', None),
                            state='COMPLETED', completed_at_ms=int(time.time() * 1000))
        body = getattr(getattr(response, 'request', None), 'body', None)
        if isinstance(body, bytes):
            wire = self.current['request_body']
            wire.update(observed_bytes=len(body), matches_forecast=hashlib.sha256(body).hexdigest() == wire['sha256'])
            if wire['matches_forecast']:
                self.current['generation_settings']['transmitted'] = self.current['generation_settings']['serialized']
        reported = data.get('generation_settings') if isinstance(data, dict) else None
        if isinstance(reported, dict):
            values = {k: reported[k] for k in self.current['generation_settings']['serialized']
                      if k in reported and (type(reported[k]) is bool or
                          type(reported[k]) is int and reported[k].bit_length() <= 64 or
                          type(reported[k]) is float and math.isfinite(reported[k]))}
            self.current['generation_settings']['provider_reported'] = values or None
        allowed = {self.binding['requested_model_id']}
        aliases = self.binding.get('approved_alias_mapping') or {}
        if aliases.get(self.binding['requested_model_id']) and self.binding['requested_model_id'] in (self.capability.get('model_aliases') or []):
            allowed.add(aliases[self.binding['requested_model_id']])
        self.current['identity_status'] = 'VERIFIED' if isinstance(observed, str) and observed in allowed else 'UNAVAILABLE' if not observed else 'CONTRADICTED'
        usage = data.get('usage') if isinstance(data, dict) else None
        if isinstance(usage, dict):
            self.current['usage'] = {key: value for key, value in usage.items() if key in {'prompt_tokens', 'completion_tokens', 'total_tokens'} and type(value) is int and 0 <= value <= 16777216}
            counts = self.current['usage']
            invalid_total = 'total_tokens' in usage and 'total_tokens' not in counts
            self.current['usage_origin'] = 'PROVIDER_REPORTED' if counts and not invalid_total else 'UNAVAILABLE'
        self.observed_count += 1
        if self.current['identity_status'] != 'VERIFIED':
            self.job['data']['execution_integrity'] = self.current['identity_status']
            self.current.update(state='FAILED', error_code='EXECUTION_RESPONSE_IDENTITY_' + self.current['identity_status'])
            self.persist()
            error = ExecutionBindingError(self.current['error_code'], 'The backend response does not prove the accepted model identity. Dependent writes are paused.')
            error.dispatched = True
            raise error
        try:
            # Never convert an answer that carries a Gateway sign-in into an executable patch.
            require_clean_model_content(data)
            cache_slot = self.prefix_cache.observe(self, self.cache_plan, data)
            if self.cache_plan:
                self.current['cache'] = copy.deepcopy(self.cache_plan['receipt'])
            response_reference = self.service.artifacts.put_json(self.job, data, 'model-response')
        except Exception as error:
            self.prefix_cache.invalidate(self.cache_plan['token'] if self.cache_plan else None)
            if self.cache_plan:
                self.current['cache'] = copy.deepcopy(self.cache_plan['receipt'])
            self.current.update(state='FAILED', error_code=getattr(error, 'code', 'EXECUTION_RESPONSE_PERSISTENCE_FAILED'))
            self.persist()
            raise
        self.current['response_ref'] = response_reference
        self.job['data']['execution_integrity'] = 'VERIFIED'
        self.persist()
        self.prefix_cache.completed(self.cache_plan, cache_slot)
        if self.ticket is not None:
            self.service.scheduler.transition(self.ticket, 'DECODING')

    def execute(self, payload, cancellation):
        with bound_local_scope(self.route, self.binding):
            return self._execute(payload, cancellation)

    def _execute(self, payload, cancellation):
        self.cancellation = cancellation
        if getattr(self.runtime, 'SELECTED_ONLY_PHYSICAL_GUARDS', False) is not True:
            raise ExecutionBindingError('SELECTED_ONLY_TRANSPORT_UNSUPPORTED', 'This backend transport cannot enforce a binding at each physical request.')
        request = copy.deepcopy(payload)
        request['messages'] = normalize_backend_messages(request.get('messages', []))
        request.update(model=self.binding['requested_model_id'])
        cold(request)
        selected = generation_parameters(self.binding['generation_parameters'], self.sampling_policy)
        if self.sampling_policy is not None:
            request.pop('top_p', None)
        for key in ('temperature', 'top_p', 'top_k', 'repeat_penalty', 'max_tokens', 'seed'):
            if key in selected:
                request[key] = selected[key]
        if 'context_tokens' in selected and selected['context_tokens'] != self.capability['context_tokens']:
            raise ExecutionBindingError('EXECUTION_CONTEXT_CONFIGURATION_CHANGED', 'The selected context allocation differs from the running model allocation.')
        request.update(template_controls(self.binding))
        if 'json_schema' in self.capability.get('structured_output_formats', []):
            request['response_format'] = {'type': 'json_schema', 'json_schema': {'name': 'engineering_action_v1', 'strict': False,
                'schema': {'type': 'object', 'required': ['protocol_version', 'head_sha'],
                    'properties': {'protocol_version': {'type': 'integer', 'const': 1},
                                   'head_sha': {'type': 'string', 'const': self.job['data'].get('head_sha')}},
                    'additionalProperties': True}}}
        if self.role not in {'coding agent', 'workspace specialist'}:
            request['messages'] = model_projection(request['messages'])
        # Source exposure for edits requires exact bytes. Never authorize a
        # placeholder as a read of the original file. Preserve selection fields.
        require_clean_model_content(request)
        source_reference = self.service.artifacts.put_json(self.job, request, 'model-input')
        self.job['data']['latest_model_input'] = source_reference
        request, self.initial_budget, self.compaction = fit_engineering_payload(request, self.capability, lambda value: self.service.capabilities.count(value, self.capability))
        if isinstance(self.job['data'].get('graph_retrieval'), dict):
            self.graph_retrieval = admitted_graph_receipt(self.job['data']['graph_retrieval'], request)
            self.job['data']['graph_retrieval'] = copy.deepcopy(self.graph_retrieval)
        if isinstance(self.job['data'].get('task_context_receipt'), dict):
            self.task_context = admitted_task_context(self.job['data']['task_context_receipt'], request)
            self.job['data']['task_context_receipt'] = copy.deepcopy(self.task_context)
        request['max_tokens'] = self.initial_budget['output_tokens']
        if 'reasoning_budget_tokens' in selected:
            request['reasoning_budget_tokens'] = selected['reasoning_budget_tokens']
        if 'reasoning_budget_message_sha256' in selected:
            request['reasoning_budget_message'] = self.service.bindings.reasoning_message(self.job['principal'], self.binding)
        limit_llama_reasoning(request)
        self.budget_receipt = budget_receipt(request, self.initial_budget, self.binding, self.capability,
            parent=self.budget_receipt, stage='admission')
        if self.compaction:
            self.compaction['source_reference'] = source_reference
            self.job['data']['context_compaction'] = self.compaction
        self.memory_reservation = memory_admission(self.runtime, len(canonical(request).encode()),
            self.initial_budget['input_tokens'] + self.initial_budget['output_tokens'], self.capability)
        marker = bound_invocation.set(self)
        admission = admission_context.set(self.memory_reservation)
        response = None
        try:
            response = self.runtime.http_post(self.route['completion_url'], json=request,
                _gateway_job_mode='background', _gateway_cancel_event=cancellation)
            response.raise_for_status()
            data = response.json()
            require_clean_model_content(data)
            if self.physical_count == 0 or self.observed_count != self.physical_count:
                raise ExecutionBindingError('EXECUTION_RECEIPT_MISSING', 'The transport returned without a verified receipt for every physical model request.')
            if self.stopped():
                raise InterruptedError('Engineering inference cancelled before accepting its result')
            if self.task_context is not None:
                self.task_context = admitted_task_context(self.task_context, self.dispatched_request, state='VERIFIED_RESPONSE', response=data)
                self.current['task_context'] = copy.deepcopy(self.task_context)
                self.job['data']['task_context_receipt'] = copy.deepcopy(self.task_context)
                self.persist()
            if self.role in {'coding agent', 'workspace specialist'}:
                from v14.engineering_workspace import record_model_exposure
                record_model_exposure(self.job['data'], self.dispatched_request)
            return data
        except Exception as error:
            self.prefix_cache.invalidate(self.cache_plan['token'] if self.cache_plan else None)
            if self.current is None:
                self.current = self.new_receipt()
            if self.current['state'] in {'PRECHECK', 'DISPATCHED'}:
                error_response = getattr(error, 'response', None)
                http_status = getattr(error_response, 'status_code', None)
                headers = getattr(error_response, 'headers', {}) or {}
                rate_limited = self.current['dispatched'] and is_rate_limit_response(http_status, headers)
                rejected = rate_limited or isinstance(error, GatewayContractError) and error.details.get('dispatch_state') == 'backend_rejected'
                self.current.update(state='FAILED' if rejected else 'UNKNOWN_OUTCOME' if self.current['dispatched'] else 'PRECHECK_REJECTED',
                                    error_code='PROVIDER_RATE_LIMITED' if rate_limited else getattr(error, 'code', type(error).__name__))
                if rate_limited:
                    self.current.update(http_status=http_status, reserved_tokens=0, completed_at_ms=int(time.time() * 1000),
                                        failure_details={'dispatch_state': 'backend_rejected', 'retryable': True})
                elif rejected:
                    self.current.update(failure_details=copy.deepcopy(error.details), completed_at_ms=int(time.time() * 1000))
                self.persist()
            if isinstance(error, ExecutionBindingError):
                error.dispatched = self.current['dispatched']
            raise
        finally:
            if response is not None:
                response.close()
            admission_context.reset(admission)
            bound_invocation.reset(marker)
