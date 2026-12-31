"""Gateway-owned model residency leases and transient preparation for non-durable jobs."""
import threading
import time

from v14.model_preparation import prepare_model, preparation_receipt
from v14.model_preparation_states import PENDING

_transient_lock = threading.Lock()


def transient_preparation(runtime):
    with _transient_lock:
        current = getattr(runtime, 'gateway_transient_preparation', None)
        if current is None:
            current = TransientPreparation(runtime.gateway_model_preparation.capabilities)
            runtime.gateway_transient_preparation = current
        return current


class ModelResidency:
    """Keep gateway model switches outside active generations, even with models-max=1.

    The router owns GPU admission and eviction. This gate only coordinates
    requests originating in this Gateway; external clients can still evict.
    """
    def __init__(self):
        self.condition = threading.Condition()
        self.model = None
        self.users = 0
        self.waiting = []

    def acquire(self, model, deadline, cancelled, draining):
        ticket = object()
        with self.condition:
            self.waiting.append(ticket)
            try:
                while True:
                    if cancelled() or draining() or time.monotonic() >= deadline:
                        return False
                    # FIFO admission prevents a stream of one model from
                    # starving a waiting model switch.
                    if self.waiting[0] is ticket and (not self.users or self.model == model):
                        self.model = model
                        self.users += 1
                        return True
                    self.condition.wait(min(.1, max(0, deadline - time.monotonic())))
            finally:
                self.waiting.remove(ticket)
                self.condition.notify_all()

    def release(self):
        with self.condition:
            self.users -= 1
            if not self.users:
                self.model = None
            self.condition.notify_all()


class TransientPreparation:
    """Singleflight preparation when durable jobs are disabled.

    Preserve an uncertain dispatch receipt until readback resolves it.
    """
    def __init__(self, capabilities):
        self.capabilities = capabilities
        self.lock = threading.Lock()
        self.records = {}
        self.running = set()

    def prepare(self, principal, model, operation, cancelled=None, *, draining=None, dispatch_authorized=None):
        with self.lock:
            prior = self.records.get(model)
            if model in self.running:
                return dict(prior or preparation_receipt(model), state='PREPARING')
            if len(self.records) >= 128 and model not in self.records:
                from v14.execution_binding import ExecutionBindingError
                error = ExecutionBindingError('MODEL_PREPARATION_CAPACITY', 'Model preparation capacity is occupied.', 503)
                error.retryable = True
                raise error
            self.running.add(model)

        def before_dispatch(receipt):
            if ((cancelled is not None and cancelled.is_set()) or (draining and draining())
                    or (dispatch_authorized and not dispatch_authorized())):
                raise InterruptedError('Preparation cancelled')
            with self.lock:
                self.records[model] = receipt
        try:
            receipt = prepare_model(self.capabilities, model, before_dispatch=before_dispatch, prior=prior)
            with self.lock:
                if receipt['state'] in PENDING and receipt['loadRequests']:
                    self.records[model] = receipt
                else:
                    self.records.pop(model, None)
            return receipt
        finally:
            with self.lock:
                self.running.discard(model)
