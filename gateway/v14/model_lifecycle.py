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
    if provider not in ('LLAMA', 'OLLAMA'):
        return None
    route = configured_route(runtime, provider)
    if urlsplit(route['metadata_base']).hostname not in ('localhost', '127.0.0.1', '::1'):
        return None
    if provider == 'OLLAMA':
        # A local Ollama server can also advertise cloud models. Only keep
        # residency for a uniquely identified set of local GGUF weights.
        from v14.retrieval_local import local_ollama_digest
        from v14.execution_binding import ExecutionBindingError
        try:
            request = runtime.gateway_model_preparation.capabilities._json
            rows = request('GET', route['metadata_base'] + '/api/tags').get('models')
        except ExecutionBindingError:
            return None
        if not isinstance(rows, list):
            return None
        name = model
        if ':' not in model.rsplit('/', 1)[-1] and not any(isinstance(row, dict) and row.get('name') == model for row in rows):
            name = model + ':latest'
        digest = local_ollama_digest(rows, name)
        if not digest:
            return None
        return ('ollama', name, route['runtime_config_revision'], digest)
    return ('text', model)


class WorkloadSwitchError(RuntimeError):
    """A previous allocation could not safely be released."""


class BackendBusy(WorkloadSwitchError):
    """A read-only probe found active work before any unload was sent."""


class WorkloadWaitExpired(InterruptedError):
    """The work was still requested when GPU admission timed out."""


class WorkloadPaused(InterruptedError):
    """Admission stopped for maintenance before this workload could start."""


class WorkloadResidency:
    """FIFO GPU admission across text, ComfyUI and local rendering processes."""
    def __init__(self, runtime, release_previous=None):
        self.runtime = runtime
        self.release_previous = release_previous
        self.condition = threading.Condition()
        self.waiters = []
        self.current = self.last = None
        self.text_revision = self.managed_root = None
        self.users = 0

    def _release_previous(self, key, check, deadline, before_unload, on_idle_wait):
        if key[0] == 'comfy':
            import httpx
            from v14.image_comfy import Comfy
            from contextlib import closing
            with closing(Comfy(key[1], self.managed_root)) as client:
                queue = client.call('/queue')
                if (not isinstance(queue, dict) or not isinstance(queue.get('queue_running'), list)
                        or not isinstance(queue.get('queue_pending'), list)):
                    raise WorkloadSwitchError('ComfyUI could not confirm its queue state.')
                if queue['queue_running'] or queue['queue_pending']:
                    raise BackendBusy('ComfyUI is busy. Wait for its queue to finish before switching models.')
                before = client.call('/system_stats')
                client.verify_managed(before)
                devices = before.get('devices')
                cpu_only = (isinstance(devices, list) and bool(devices)
                            and all(isinstance(device, dict) and device.get('type') == 'cpu' for device in devices))
                check()
                if before_unload and not cpu_only:
                    before_unload(key)
                    check()
                try:
                    client.call('/free', json={'unload_models': True, 'free_memory': True})
                except (httpx.ReadTimeout, httpx.ReadError, httpx.RemoteProtocolError):
                    # The renderer may already have accepted the flag. Only poll.
                    pass
                if cpu_only:
                    return  # A confirmed CPU renderer has no GPU allocation to wait for.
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
                # Finish readback even if the caller cancels after POST.
                deadline = min(deadline, time.monotonic() + 10)
                while time.monotonic() < deadline:
                    time.sleep(min(.5, max(0, deadline - time.monotonic())))
                    try:
                        stats = client.call('/system_stats')
                    except httpx.TransportError:
                        continue  # Only repeat the read within the original deadline.
                    client.verify_managed(stats)
                    observed = memory(stats)
                    if observed and (observed[2] or (baseline and observed[0] > baseline[0]) or observed[0] >= observed[1] * .8):
                        return
                raise WorkloadSwitchError('ComfyUI did not confirm free GPU memory. Check its local queue and memory.')
        elif key[0] == 'ollama':
            from v14.execution_binding import configured_route
            from v14.retrieval_local import local_ollama_digest, local_ollama_weights
            _, model, revision, digest = key
            route = configured_route(self.runtime, 'OLLAMA')
            if route['runtime_config_revision'] != revision:
                raise WorkloadSwitchError('The local Ollama server changed. Check GPU memory before switching.')
            root = route['metadata_base']
            capabilities = self.runtime.gateway_model_preparation.capabilities
            request = capabilities._json

            def resident():
                rows = request('GET', root + '/api/ps').get('models')
                if not isinstance(rows, list) or any(not isinstance(row, dict) or
                        not (row.get('model') or row.get('name')) for row in rows):
                    raise WorkloadSwitchError('Ollama could not confirm which models are loaded.')
                matches = [row for row in rows if (row.get('model') or row.get('name')) == model]
                if not matches:
                    if any(str(row.get('digest', '')).removeprefix('sha256:') == digest for row in rows):
                        raise WorkloadSwitchError('Another Ollama model name is using the same weights.')
                    return False
                if len(matches) != 1 or str(matches[0].get('digest', '')).removeprefix('sha256:') != digest:
                    raise WorkloadSwitchError('The loaded Ollama model changed. Refresh the model list.')
                return True

            if not resident():
                return
            show = request('POST', root + '/api/show', body={'model': model})
            if not local_ollama_weights(show):
                raise WorkloadSwitchError('Ollama did not confirm local model files.')
            tags = request('GET', root + '/api/tags').get('models')
            if (not isinstance(tags, list) or local_ollama_digest(tags, model) != digest or
                    configured_route(self.runtime, 'OLLAMA')['runtime_config_revision'] != revision):
                raise WorkloadSwitchError('Ollama could not confirm the original local weights.')
            check()
            # No prompt or conversation is sent. Ask Ollama to expire the
            # exact model, then observe removal without repeating the POST.
            result = request('POST', root + '/api/generate', body={'model': model, 'keep_alive': 0, 'stream': False})
            capabilities.invalidate_model(route, model)
            if result.get('done') is not True:
                raise WorkloadSwitchError('Ollama did not acknowledge the unload request.')
            stop = min(deadline, time.monotonic() + 10)
            while resident():
                remaining = stop - time.monotonic()
                if remaining <= 0:
                    raise WorkloadSwitchError('Ollama is still using the previous model.')
                time.sleep(min(.25, remaining))
        elif key[0] == 'text':
            self._release_text(key[1], self.text_revision, check, deadline, on_idle_wait=on_idle_wait,
                               before_unload=(lambda: before_unload(key)) if before_unload else None)
        # Blender runs in a separate process which exits before its lease ends.

    def release_supervised_text(self, check, deadline, before_unload):
        """After restart only a verified, idle model under the managed router directory qualifies."""
        from pathlib import Path
        from v14.backend_observation import model_state
        from v14.execution_binding import configured_route
        from v14.llama_launch import supervised_profile
        from v14.retrieval_local import local_llama_weights

        desktop = os.getenv('GATEWAY_DESKTOP_ROOT')
        preparation = getattr(self.runtime, 'gateway_model_preparation', None)
        if not desktop or not preparation:
            return
        try:
            route = configured_route(self.runtime, 'LLAMA')
            root = route['metadata_base']
            profile = supervised_profile(Path(desktop), root)
            if not profile or not profile.get('models_dir'):
                return
            request = preparation.capabilities._json
            rows = request('GET', root + '/models', params={'autoload': 'false'}).get('data')
            if not isinstance(rows, list) or not all(isinstance(r, dict) and isinstance(r.get('id'), str) for r in rows):
                return
            loaded = [r['id'] for r in rows if model_state(r) == 'LOADED']
            if len(loaded) != 1 or any(model_state(r) in ('UNKNOWN', 'LOADING') for r in rows):
                return
            model = loaded[0]
            props = request('GET', root + '/props', params={'model': model, 'autoload': 'false'})
            if not local_llama_weights(rows, model, props) or props.get('is_sleeping') is True:
                return
            weights = Path(props['model_path'])
            directory = Path(profile['models_dir']).resolve(strict=True)
            if not weights.is_absolute() or not weights.is_file() or not weights.resolve(strict=True).is_relative_to(directory):
                return
        except (OSError, ValueError, RecursionError):
            return  # Without exact local evidence only wait for memory to clear.

        def confirm():
            if supervised_profile(Path(desktop), root) != profile:
                raise WorkloadSwitchError('The managed text server changed before unloading.')
            before_unload()

        self._release_text(model, route['runtime_config_revision'], check, deadline, before_unload=confirm)

    def _release_text(self, model, revision, check, deadline, *, before_unload=None, on_idle_wait=None):
        from v14.execution_binding import ExecutionBindingError, configured_route
        preparation = getattr(self.runtime, 'gateway_model_preparation', None)
        if preparation is None:
            raise WorkloadSwitchError('The text backend cannot be checked for safe unloading.')
        route = configured_route(self.runtime, 'LLAMA')
        root = route['metadata_base']
        if text_workload(self.runtime, model) != ('text', model) or route['runtime_config_revision'] != revision:
            raise WorkloadSwitchError('The previous text backend changed. Check GPU memory and restart Gateway.')
        request = preparation.capabilities._json
        from v14.backend_observation import model_state

        def state():
            catalog = request('GET', root + '/models', params={'autoload': 'false'})
            rows = catalog.get('data')
            if not isinstance(rows, list) or not all(isinstance(row, dict) and row.get('id') for row in rows):
                raise WorkloadSwitchError('The text backend returned an invalid model catalog.')
            matches = [row for row in rows if row['id'] == model]
            if not matches:
                return 'ABSENT'
            if len(matches) != 1:
                return 'UNKNOWN'
            status = model_state(matches[0])
            if status == 'UNKNOWN' and len(rows) == 1 and matches[0].get('status') is None:
                return 'SINGLE_SERVER'
            return status

        released = ('UNLOADED', 'SLEEPING', 'FAILED', 'ABSENT')
        previous = state()
        if previous in released:
            return
        if previous == 'SINGLE_SERVER':
            # Standalone llama.cpp does not implement router unload. Never
            # autoload it to probe readiness or POST to an unknown router.
            from v14.image_jobs import memory_wait_seconds
            stop = min(deadline, time.monotonic() + memory_wait_seconds())
            intervals = 1
            while True:
                check()
                if configured_route(self.runtime, 'LLAMA')['runtime_config_revision'] != revision:
                    raise WorkloadSwitchError('The local text server changed during the wait.')
                props = request('GET', root + '/props', params={'model': model, 'autoload': 'false'})
                identity = props.get('model_alias') or props.get('model_id')
                if identity and identity != model:
                    raise WorkloadSwitchError('The local text model changed during the wait.')
                if props.get('is_sleeping') is True:
                    return
                remaining = stop - time.monotonic()
                if props.get('is_sleeping') is not False or remaining <= 0:
                    raise WorkloadSwitchError('Enable idle sleep for the local text server or unload its model before switching.')
                if on_idle_wait:
                    on_idle_wait(remaining)
                # Back off metadata reads to once every four seconds on long
                # waits. Keep checking cancellation and authority twice a second.
                for _ in range(intervals):
                    check()
                    remaining = stop - time.monotonic()
                    if remaining <= 0:
                        break
                    time.sleep(min(.5, remaining))
                intervals = min(8, intervals * 2)
        if previous == 'LOADING':
            raise BackendBusy('The previous text model is still loading.')
        if previous != 'LOADED':
            raise WorkloadSwitchError('The previous text model is still changing state.')
        slots = request('GET', root + '/slots', params={'model': model, 'autoload': 'false'}, expected_type=list)
        if not isinstance(slots, list) or not slots or any(
                not isinstance(slot, dict) or type(slot.get('is_processing')) is not bool for slot in slots):
            raise WorkloadSwitchError('The text backend cannot confirm it is idle.')
        if any(slot['is_processing'] for slot in slots):
            raise BackendBusy('The text backend is busy. Wait for it to finish before switching models.')
        if configured_route(self.runtime, 'LLAMA')['runtime_config_revision'] != revision:
            raise WorkloadSwitchError('The text backend changed before unloading.')
        check()
        if before_unload:
            before_unload()
            check()
            if configured_route(self.runtime, 'LLAMA')['runtime_config_revision'] != revision:
                raise WorkloadSwitchError('The text backend changed before unloading.')
        try:
            result = request('POST', root + '/models/unload', body={'model': model})
            if result.get('success') is not True:
                raise WorkloadSwitchError('The text backend could not confirm model unloading.')
        except ExecutionBindingError as error:
            if not error.retryable:
                raise WorkloadSwitchError('The text backend declined the unload request.') from error
            # Transport uncertainty is resolved only by reading the exact model.
        finally:
            preparation.capabilities.invalidate_model(route, model)
        stop = min(deadline, time.monotonic() + 10)
        while True:
            check()
            if configured_route(self.runtime, 'LLAMA')['runtime_config_revision'] != revision:
                raise WorkloadSwitchError('The text backend changed while unloading.')
            if state() in released:
                break
            remaining = stop - time.monotonic()
            if remaining <= 0:
                raise WorkloadSwitchError('The text backend could not confirm model unloading.')
            time.sleep(min(.25, remaining))

    def _wait_for_release(self, check, deadline, on_busy, wait_for_renderer, before_unload, on_idle_wait):
        while True:
            try:
                self._release_previous(self.last, check, deadline, before_unload, on_idle_wait)
                return
            except BackendBusy:
                check()
                if on_busy is None and not (wait_for_renderer and self.last[0] == 'comfy'):
                    raise
                if on_busy:
                    on_busy()
                time.sleep(min(.5, max(0, deadline - time.monotonic())))
                check()

    @contextmanager
    def hold(self, key, deadline, cancelled=lambda: False, draining=lambda: False, *, validate=lambda: None,
             on_busy=None, wait_for_renderer=False, before_unload=None, on_idle_wait=None):
        def check_wait():
            if cancelled():
                raise InterruptedError('Model switching wait ended before dispatch.')
            if draining():
                raise WorkloadPaused('Waiting for the Gateway to resume.')
            if time.monotonic() >= deadline:
                raise WorkloadWaitExpired('The GPU is still busy. Wait for the active job to finish and try again.')

        def check():
            validate()
            check_wait()

        ticket = object()
        acquired = False
        released = None
        announced = False
        with self.condition:
            self.waiters.append(ticket)
            try:
                while True:
                    check_wait()
                    if self.waiters[0] is ticket and (not self.users or self.current == key):
                        # Keep first place while validating authority and waiting for
                        # HTTP. Other users can finish and waiters can still cancel.
                        self.condition.release()
                        try:
                            check()
                            if self.last is not None and self.last != key:
                                try:
                                    if self.release_previous is None:
                                        self._wait_for_release(check, deadline, on_busy, wait_for_renderer,
                                                               before_unload, on_idle_wait)
                                    else:
                                        self.release_previous(self.last)
                                except (WorkloadSwitchError, InterruptedError):
                                    raise
                                except Exception as error:
                                    raise WorkloadSwitchError('Could not safely unload the previous model. Check the Gateway backend.') from error
                                released, self.last = self.last, None
                                check()
                        finally:
                            self.condition.acquire()
                        if key[0] == 'text' and getattr(self.runtime, 'gateway_model_preparation', None) is not None:
                            from v14.execution_binding import configured_route
                            revision = configured_route(self.runtime, 'LLAMA')['runtime_config_revision']
                            if self.users and revision != self.text_revision:
                                raise WorkloadSwitchError('Wait for the original text backend to finish.')
                            self.text_revision = revision
                        if key[0] == 'comfy':
                            from v14.image_jobs import settings
                            config = settings(os.getenv('GATEWAY_DESKTOP_ROOT'))
                            self.managed_root = config[1] if config and config[0] == key[1] else None
                        self.current = self.last = key
                        self.users += 1
                        acquired = True
                        break
                    if on_busy and not announced:
                        # A progress callback can take the job journal lock.
                        self.condition.release()
                        try:
                            on_busy()
                            announced = True
                        finally:
                            self.condition.acquire()
                        continue
                    self.condition.wait(min(.1, max(0, deadline - time.monotonic())))
            finally:
                self.waiters.remove(ticket)
                self.condition.notify_all()
        try:
            check_wait()
            yield released
        finally:
            if acquired:
                with self.condition:
                    self.users -= 1
                    if not self.users:
                        self.current = None
                    self.condition.notify_all()
