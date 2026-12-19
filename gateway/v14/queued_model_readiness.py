"""Prepare the exact local model for a durably accepted generation before dispatch."""
import os
import threading
import time
import uuid

from v14.execution_binding import ExecutionBindingError
from v14.model_preparation_states import PENDING


def await_queued_model(runtime, job_id, model, principal, deadline, *, authorized, draining, cancelled,
                       expires_at=None, on_preparing=None):
    """Return a pre-dispatch outcome, or None when inference may proceed.

    The preparation service owns its durable load fence. Reusing the operation
    identity after a restart reconciles that fence without repeating the load.
    Remote providers manage their own model lifecycle.
    """
    service = getattr(runtime, 'gateway_model_preparation', None)
    provider = str(getattr(runtime, 'GATEWAY_INFERENCE_PROVIDER', None) or
                   os.getenv('GATEWAY_INFERENCE_PROVIDER') or 'LLAMA').upper()
    if service is None or provider != 'LLAMA':
        return None
    operation = uuid.uuid5(uuid.NAMESPACE_URL, 'gptmobile:queued-model:' + job_id).hex
    renewals = 0
    stop = cancelled or threading.Event()
    preparing = False
    retries = 0

    def time_left():
        remaining = deadline - time.time()
        return remaining if expires_at is None else min(remaining, expires_at - time.monotonic())

    def blocked():
        # Draining signals all workers, including those still preparing. An
        # explicit user cancellation has its own durable terminal transition.
        if draining():
            return 503, {'_gateway_deferred': True, 'error': {'code': 'gateway_restarting', 'message': 'Accepted job retained for restart'}}
        if stop.is_set():
            return 499, {'error': {'code': 'cancelled', 'message': 'Cancelled before model dispatch'}}
        if not authorized(principal):
            return 403, {'error': {'code': 'principal_revoked', 'message': 'Execution authority was revoked'}}
        if time_left() <= 0:
            return 504, {'error': {'code': 'queue_deadline_exceeded', 'message': 'Model readiness exceeded the accepted job deadline'}}
        return None

    def retry_observation():
        nonlocal retries
        remaining = time_left()
        if retries >= 5 or remaining <= 0 or stop.is_set():
            return False
        delay = min(8.0, 2.0 ** retries, remaining)
        retries += 1
        stop.wait(delay)
        return True

    def observation_failed():
        return 503, {'error': {'code': 'selected_model_readiness_unverified',
                              'message': 'The Gateway could not verify the selected model. Check the configured backend.'}}

    while True:
        if outcome := blocked():
            return outcome
        if not preparing:
            try:
                observed = service.capabilities.selected_model(model, force=True)
            except ExecutionBindingError as error:
                if outcome := blocked():
                    return outcome
                if error.retryable:
                    if retry_observation():
                        continue
                    return observation_failed()
                # Existing execution admission retains responsibility for other
                # metadata failures and backends without router load support.
                return None
            if outcome := blocked():
                return outcome
            if observed.get('retryable') is True and observed.get('modelState') not in {'LOADED', 'UNLOADED', 'SLEEPING', 'LOADING'}:
                if retry_observation():
                    continue
                return observation_failed()
            if observed.get('modelState') not in {'UNLOADED', 'SLEEPING', 'LOADING'}:
                return None
            preparing = True
            if on_preparing is not None:
                on_preparing()
            continue
        try:
            receipt = service.prepare(principal, model, operation, stop, draining=draining,
                                      dispatch_authorized=lambda: authorized(principal) and time_left() > 0)
        except ExecutionBindingError as error:
            if outcome := blocked():
                return outcome
            if error.code == 'MODEL_PREPARATION_BUSY':
                stop.wait(min(2.0, max(0.0, time_left())))
                continue
            if error.retryable and retry_observation():
                continue
            return error.status, {'error': {'code': error.code, 'message': 'The selected model could not be prepared. Check the Gateway configuration.'}}
        if outcome := blocked():
            return outcome
        state = receipt.get('state')
        if (state in {'PRECHECK_REJECTED', 'QUALIFICATION_BLOCKED'} and
                receipt.get('dispatchState') == 'NOT_DISPATCHED' and receipt.get('loadRequests') == 0):
            # These receipts are terminal and immutable. A failed router read
            # can be retried only with positive proof no load was submitted.
            failed = receipt.get('failure') or receipt.get('selectedModel') or {}
            if failed.get('retryable') is True and retry_observation():
                operation = uuid.uuid5(uuid.NAMESPACE_URL, operation + ':precheck').hex
                continue
        if state == 'METADATA_QUALIFIED' and receipt.get('modelState') == 'LOADED':
            try:
                observed = service.capabilities.selected_model(model, force=True)
            except ExecutionBindingError as error:
                if outcome := blocked():
                    return outcome
                if error.retryable and retry_observation():
                    continue
                return observation_failed()
            if outcome := blocked():
                return outcome
            if observed.get('retryable') is True and observed.get('modelState') not in {'LOADED', 'UNLOADED', 'SLEEPING', 'LOADING'}:
                if retry_observation():
                    continue
                return observation_failed()
            if observed.get('modelState') == 'LOADED' and observed.get('limitsVerified') is True:
                return None
            if observed.get('modelState') == 'LOADING':
                # A newer load is already in progress. Observe the same
                # operation until the allocation stabilizes or the job expires.
                stop.wait(min(2.0, max(0.0, time_left())))
                continue
            if observed.get('modelState') in {'UNLOADED', 'SLEEPING'} and renewals < 3:
                # A completed operation cannot load again. Derive the next
                # identity from it so restart reconciles the same sequence.
                operation = uuid.uuid5(uuid.NAMESPACE_URL, operation + ':reload').hex
                renewals += 1
                continue
            return 503, {'error': {'code': 'selected_model_readiness_unverified', 'message': 'The selected model readiness could not be confirmed.'}}
        if state not in PENDING:
            return 503, {'error': {'code': 'selected_model_preparation_failed', 'message': 'The selected model could not be qualified. Check the Gateway model configuration.'}}
        stop.wait(min(2.0, max(0.0, time_left())))
