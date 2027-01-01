"""Gateway-owned model residency leases and transient preparation for non-durable jobs."""
import os
import threading
from contextlib import contextmanager
from urllib.parse import urlsplit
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


_workload_lock = threading.Lock()


def workload_residency(runtime):
    with _workload_lock:
        gate = getattr(runtime, 'gateway_workload_residency', None)
        if gate is None:
            gate = WorkloadResidency(runtime)
            runtime.gateway_workload_residency = gate
        return gate


def text_workload(runtime, model):
    from v14.execution_binding import configured_route
    provider = str(getattr(runtime, 'GATEWAY_INFERENCE_PROVIDER', None) or
                   os.getenv('GATEWAY_INFERENCE_PROVIDER') or 'LLAMA').upper()
    if provider != 'LLAMA':
        return None
    route = configured_route(runtime, provider)
    if urlsplit(route['metadata_base']).hostname not in ('localhost', '127.0.0.1', '::1'):
        return None
    return ('text', model)


class WorkloadSwitchError(RuntimeError):
    """A previous allocation could not safely be released."""


class WorkloadResidency:
    """FIFO GPU admission across text, ComfyUI and local rendering processes."""
    def __init__(self, runtime, release_previous=None):
        self.runtime = runtime
        self.release_previous = release_previous or self._release_previous
        self.condition = threading.Condition()
        self.waiters = []
        self.current = self.last = None
        self.text_revision = None
        self.users = 0

    def _release_previous(self, key):
        if key[0] == 'comfy':
            from v14.image_comfy import Comfy
            from contextlib import closing
            with closing(Comfy(key[1])) as client:
                queue = client.call('/queue')
                if (not isinstance(queue, dict) or not isinstance(queue.get('queue_running'), list)
                        or not isinstance(queue.get('queue_pending'), list)
                        or queue['queue_running'] or queue['queue_pending']):
                    raise WorkloadSwitchError('ComfyUI is busy. Wait for its queue to finish before switching models.')
                before = client.call('/system_stats')
                client.call('/free', json={'unload_models': True, 'free_memory': True})
                # ComfyUI applies the free flag in its worker loop. Wait for
                # observable headroom before allowing another backend to load.
                def memory(stats):
                    device = next(iter(stats.get('devices') or []), {})
                    free, total = device.get('vram_free'), device.get('vram_total')
                    if type(free) is not int or type(total) is not int or not 0 <= free <= total or total == 0:
                        return None
                    # Managed Image Studio may already have released its cache. In that
                    # case other GPU users can keep total free VRAM below 80% forever.
                    reserved = device.get('torch_vram_total')
                    empty = type(reserved) is int and reserved == 0
                    return free, total, empty
                baseline = memory(before)
                deadline = time.monotonic() + 10
                while time.monotonic() < deadline:
                    time.sleep(.5)
                    observed = memory(client.call('/system_stats'))
                    if observed and (observed[2] or (baseline and observed[0] > baseline[0]) or observed[0] >= observed[1] * .8):
                        return
                raise WorkloadSwitchError('ComfyUI did not confirm free GPU memory. Check its local queue and memory.')
        elif key[0] == 'text':
            from v14.execution_binding import configured_route
            preparation = getattr(self.runtime, 'gateway_model_preparation', None)
            if preparation is None:
                raise WorkloadSwitchError('The text backend cannot be checked for safe unloading.')
            route = configured_route(self.runtime, 'LLAMA')
            root = route['metadata_base']
            if text_workload(self.runtime, key[1]) != key or route['runtime_config_revision'] != self.text_revision:
                raise WorkloadSwitchError('The previous text backend changed. Check GPU memory and restart Gateway.')
            request = preparation.capabilities._json
            from v14.backend_observation import model_state

            def state():
                catalog = request('GET', root + '/models', params={'autoload': 'false'})
                rows = catalog.get('data')
                if not isinstance(rows, list) or not all(isinstance(row, dict) and row.get('id') for row in rows):
                    raise WorkloadSwitchError('The text backend returned an invalid model catalog.')
                matches = [row for row in rows if row['id'] == key[1]]
                return model_state(matches[0]) if len(matches) == 1 else 'UNKNOWN' if matches else 'ABSENT'

            released = ('UNLOADED', 'SLEEPING', 'FAILED', 'ABSENT')
            previous = state()
            if previous in released:
                return
            if previous != 'LOADED':
                raise WorkloadSwitchError('The previous text model is still changing state.')
            slots = request('GET', root + '/slots', params={'model': key[1], 'autoload': 'false'}, expected_type=list)
            if not isinstance(slots, list) or not slots or any(
                    not isinstance(slot, dict) or slot.get('is_processing') is not False for slot in slots):
                raise WorkloadSwitchError('The text backend is busy or cannot confirm it is idle.')
            if configured_route(self.runtime, 'LLAMA')['runtime_config_revision'] != self.text_revision:
                raise WorkloadSwitchError('The text backend changed before unloading.')
            result = request('POST', root + '/models/unload', body={'model': key[1]})
            preparation.capabilities.invalidate_model(route, key[1])
            if result.get('success') is not True or state() not in released:
                raise WorkloadSwitchError('The text backend could not confirm model unloading.')
        # Blender runs in a separate process which exits before its lease ends.

    @contextmanager
    def hold(self, key, deadline, cancelled=lambda: False, draining=lambda: False):
        ticket = object()
        acquired = False
        with self.condition:
            self.waiters.append(ticket)
            try:
                while True:
                    if cancelled() or draining() or time.monotonic() >= deadline:
                        raise InterruptedError('Model switching wait ended before dispatch.')
                    if self.waiters[0] is ticket and (not self.users or self.current == key):
                        if not self.users and self.last is not None and self.last != key:
                            # This ticket stays first, so no newcomer can acquire the GPU.
                            # Other waiters can still observe cancellation while HTTP is in flight.
                            self.condition.release()
                            try:
                                self.release_previous(self.last)
                            except WorkloadSwitchError:
                                raise
                            except Exception as error:
                                raise WorkloadSwitchError('Could not safely unload the previous model. Check the Gateway backend.') from error
                            finally:
                                self.condition.acquire()
                            # The previous allocation was released even if this
                            # request ran out of time during the switch.
                            self.last = None
                            if cancelled() or draining() or time.monotonic() >= deadline:
                                raise InterruptedError('Model switching wait ended before dispatch.')
                        if key[0] == 'text' and getattr(self.runtime, 'gateway_model_preparation', None) is not None:
                            from v14.execution_binding import configured_route
                            revision = configured_route(self.runtime, 'LLAMA')['runtime_config_revision']
                            if self.users and revision != self.text_revision:
                                raise WorkloadSwitchError('Wait for the original text backend to finish.')
                            self.text_revision = revision
                        self.current = self.last = key
                        self.users += 1
                        acquired = True
                        break
                    self.condition.wait(min(.1, max(0, deadline - time.monotonic())))
            finally:
                self.waiters.remove(ticket)
                self.condition.notify_all()
        try:
            if cancelled() or draining():
                raise InterruptedError('Model switching cancelled before dispatch.')
            yield
        finally:
            if acquired:
                with self.condition:
                    self.users -= 1
                    if not self.users:
                        self.current = None
                    self.condition.notify_all()
