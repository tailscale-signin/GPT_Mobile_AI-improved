"""Shared inference scheduling, encrypted ordinary jobs and volatile private results."""
import base64
from contextlib import contextmanager, suppress
import hashlib
import json
import math
import os
from pathlib import Path
import sqlite3
import threading
import time
import uuid

import httpx
from v14.engineering_crypto import EngineeringCipher
from v14.image_comfy import (Comfy, ImageError, MIB, UploadMemoryChanged, confirmed_memory_failure,
                             frame_update, parse_job, png_pixels, require, workflow)
from v14.image_model_capabilities import tiled_vae
from v14.image_tools import LocalTools, tool_settings
from v14.inference_scheduler import install_scheduler
from v14.llama_launch import DEFAULT_SLEEP_IDLE_SECONDS
from v14.model_lifecycle import BackendBusy, workload_residency, WorkloadPaused, WorkloadSwitchError, WorkloadWaitExpired
from v14.state_lock import PhysicalStateCall

TERMINAL = {'completed', 'cancelled', 'failed'}
STORAGE_PAUSED = 'Image queue paused. Check free space and Gateway storage on the PC. Updates will resume automatically.'
STOPPED = 'Image Studio is disabled. Open Marketplace → Image Studio on the PC.'
UNAVAILABLE = 'Start ComfyUI on the PC and check Image Studio in Gateway Marketplace.'


def settings(root):
    if root:
        path = Path(root) / 'data' / 'image-studio.json'
        try:
            if not path.is_file() or path.is_symlink() or path.stat().st_size > 8192:
                return None
            selection = json.loads(path.read_text(encoding='utf-8'))
            mode = selection.get('mode') if isinstance(selection, dict) else None
            if mode == 'tools':
                return tool_settings(selection.get('tools'))
            if mode == 'managed':
                return 8198, Path(root) / 'image-studio' / 'scratch'
            if mode == 'external':
                return 8188, None
        except (OSError, ValueError, RecursionError):
            return None  # A partial or invalid profile must never activate another renderer.
    elif os.getenv('GATEWAY_IMAGE_STUDIO') == '1':
        return 8188, None
    return None


def memory_wait_seconds():
    # Give a locally configured llama.cpp idle timer a chance to release VRAM.
    # Never change a chat profile or unload a model belonging to another client.
    root = os.getenv('GATEWAY_DESKTOP_ROOT')
    if root:
        path = Path(root) / 'data' / 'llama-server.json'
        try:
            if path.is_file() and not path.is_symlink() and path.stat().st_size <= 65536:
                profile = json.loads(path.read_text(encoding='utf-8-sig'))
                idle = profile.get('sleep_idle_seconds', DEFAULT_SLEEP_IDLE_SECONDS) if isinstance(profile, dict) else None
                if type(idle) is int and idle > 0:
                    return min(320, idle + 10)
        except (ValueError, OSError, RecursionError):
            pass
    return 12


def sampler_eta(first, current):
    """Estimate sampling time after two distinct measurements, excluding model load time."""
    if first is None or current[0] - first[0] < .25 or not first[1] < current[1] < 99:
        return None
    seconds = (current[0] - first[0]) * (100 - current[1]) / (current[1] - first[1])
    return math.ceil(seconds) if seconds <= 1800 else None


def fingerprint(raw):
    return hashlib.sha256(json.dumps(raw, sort_keys=True, allow_nan=False, separators=(',', ':')).encode()).hexdigest()


def dispatch_model(selected, models, request):
    """Bind accepted work to the same weights without freezing discovery diagnostics."""
    matches = [model for model in models if model.get('id') == selected['id']]
    require(len(matches) == 1, 'Model changed on the PC. Select the model again.', 409)
    current = matches[0]
    # Keep the graph accepted at submission. New labels or capability observations
    # may be added later, but an existing exact file/variant binding cannot change.
    identity = ('id', 'family', 'weights', 'encoder', 'vae', 'upsampler', 'architecture', 'variant')
    require(all(current.get(field) == selected[field] for field in identity if field in selected),
            'Model files or configuration changed on the PC. Select the model again.', 409)
    require(current.get('compatibility') != 'unsupported',
            'The selected model needs a compatible renderer on the PC. Refresh Image Studio.',
            409, 'IMAGE_WORKFLOW_UNSUPPORTED')
    require(request['count'] <= current.get('maxCount', 4)
            and request['steps'] <= current.get('maxSteps', 50)
            and len(request['references']) <= current['maxReferences']
            and ('mask' not in request or current.get('mask'))
            and (not request.get('negative') or current.get('negative')),
            'The model capabilities changed. Select the model and settings again.', 409)
    # Cutout/upscale output sizes follow the validated source, not generation limits.
    if current['family'] not in ('rembg', 'withoutbg', 'realesrgan'):
        require(max(request['width'], request['height']) <= current.get('maxSize', 1536),
                'The selected model no longer supports this image size.', 409)
    for field, catalog in (('lora', 'loras'), ('controlNet', 'controlNets')):
        require(field not in request or request[field] in current.get(catalog, []),
                'A selected image adapter changed or is unavailable. Select it again.', 409)
    return current


class JournalQueue:
    """Shared worker recovery. Replay only local transactions, never GPU requests."""
    def _journal_or_wait(self, write):
        """Worker holds the condition. Retry only cleanup and state writes, never a renderer or its output."""
        delay = 1
        while True:
            try:
                write()
                self.storage_paused = False
                return True
            except sqlite3.Error:
                self.storage_paused = True
            # Release the lock for reads, cancellation and shutdown. Only shutdown
            # may cut the wait short, even when clients repeatedly reconnect.
            if self.lock.wait_for(lambda: self.closing, timeout=delay):
                return False
            delay = min(30, delay * 2)

    def _process_checked(self, job):
        # Discovery can take several seconds. Only restart read-only preparation
        # before the first upload. Both GPU leases unwind before another check.
        while True:
            try:
                return self._process(job)
            except UploadMemoryChanged:
                with self.lock:
                    if self.closing or job['cancelled']:
                        raise InterruptedError()
                    checks = job.get('memoryRechecks', 0)
                    require(job['status'] == 'queued' and checks < 2,
                            'GPU memory keeps changing. Wait for other work to finish and try again.', 409)
                    queued = dict(job, memoryRechecks=checks + 1,
                                  message='Checking GPU memory again before uploading.')
                    queued.pop('freeVramMiB', None)
                    self._save(queued)
                    job.clear()
                    job.update(queued)

    def _stats(self, client, job, *, observed=None):
        stats = client.stats() if observed is None else observed
        with self.lock:
            if 'vramUsedMiB' in stats:
                stats['vramUsedMiB'] = max(job.get('vramUsedMiB', 0), stats['vramUsedMiB'])
            job.pop('freeVramMiB', None)
            job.update(stats)

    def _check_admission(self, job):
        if job['status'] == 'queued' and getattr(self.runtime, 'gateway_draining', False):
            raise WorkloadPaused('Waiting for the Gateway to resume.')

    def _wait_for_resume(self, job):
        # All GPU and scheduler leases have unwound. Let cancellation and
        # shutdown wake this worker even if the PC remains paused.
        with self.lock:
            if not job['cancelled']:
                job['message'] = 'Waiting for the Gateway to resume.'
            self.lock.wait_for(lambda: self.closing or job['cancelled']
                               or not getattr(self.runtime, 'gateway_draining', False), timeout=.5)

    def _record_release(self, job, field, check):
        # Persist before the mutation, even when switching a known previous
        # allocation before the renderer has obtained a scheduler ticket.
        with self.lock:
            check()
            state = dict(job, message='Freeing GPU memory on the Gateway.', **{field: True})
            self._save(state)
            job.update(state)
        check()

    def _render_lease(self, job, key, cancelled, verify):
        def waiting():
            with self.lock:
                if not cancelled():
                    job['message'] = 'Waiting for the active model to finish on the Gateway.'

        def idle_wait(remaining):
            seconds = math.ceil(remaining)
            duration = '1 second' if seconds == 1 else f'{seconds} seconds'
            with self.lock:
                if not cancelled() and job['status'] == 'queued':
                    job['message'] = (f'Waiting for the chat model to sleep. Up to {duration} left. '
                                      'Rendering starts when ready.')

        def before_unload(previous):
            if job['status'] != 'queued' or key[0] != 'comfy':
                return
            if previous[:2] == key[:2]:
                self._record_release(job, 'releaseAttempted', verify)
            elif previous[0] == 'text':
                self._record_release(job, 'routerReleaseAttempted', verify)

        # Leave room beyond the standalone server's configured sleep timer.
        deadline = time.monotonic() + max(300, memory_wait_seconds() + 5)
        return workload_residency(self.runtime).hold(key, deadline, cancelled,
                lambda: self.closing or getattr(self.runtime, 'gateway_draining', False),
                validate=verify, on_busy=waiting, before_unload=before_unload, on_idle_wait=idle_wait)

    def _reserve_render(self, job, client, cancelled, verify, *, kind, size, working_mib, released):
        """Only retry observation. A queued render can ask for one idle release."""
        deadline = None
        waiting_for_queue = False
        already_freed = released is not None and released[:2] == ('comfy', job.get('port'))
        requested = job.get('unloadIdle', False)
        check_router = (requested and not job.get('routerReleaseAttempted')
                        and (released is None or released[0] == 'comfy'))

        def check():
            verify()
            if time.monotonic() >= deadline:
                if waiting_for_queue:
                    raise ImageError('The renderer is still busy. Wait for the active job to finish and try again.', 409)
                raise ImageError('The Gateway still needs more GPU memory. Free GPU memory on the PC and try again.', 409)

        def before_release(field='releaseAttempted'):
            self._record_release(job, field, check)

        while True:
            if deadline is not None:
                check()
            timeout = 300 if deadline is None else min(300, max(.001, deadline - time.monotonic()))
            ticket = self.scheduler.acquire('background', timeout=timeout, cancelled=cancelled, validate=verify,
                                            job_id=job['key'], job_kind=kind, byte_length=size)
            try:
                verify()
                if job['status'] == 'running' or client is None or isinstance(client, LocalTools):
                    return ticket
                needs_readback = job.get('releaseAttempted') or job.get('tiledRetry') or job.get('memoryRechecks')
                if requested:
                    client.expected_gpu = job.get('gpuIdentity')
                try:
                    self._stats(client, job)
                    free = job.get('freeVramMiB')
                    if requested and client.gpu_identity is not None:
                        with self.lock:
                            job['gpuIdentity'] = client.expected_gpu = client.gpu_identity
                except httpx.TransportError:
                    if not (needs_readback or requested):
                        raise
                    # An interrupted read after /free proves neither failure nor
                    # success. Never let a stale sample authorize a new upload.
                    with self.lock:
                        job.pop('freeVramMiB', None)
                    free = None
                if free is None:
                    # CPU renderers can omit VRAM. Missing telemetry after a low
                    # reading cannot establish that GPU memory became available.
                    if (deadline is None and not needs_readback and not job.get('gpuIdentity')
                            and (not requested or (kind == 'image' and client.cpu_only))):
                        return ticket
                elif free >= working_mib:
                    if requested:
                        with self.lock:
                            if not cancelled():
                                label = '3D' if kind == 'mesh' else 'image'
                                job['message'] = f'Preparing the selected {label} model on the Gateway.'
                    return ticket
                if deadline is None:
                    # The queue and memory release are separate waits. A busy
                    # renderer cannot begin freeing memory until it is idle.
                    waiting_for_queue = True
                    deadline = time.monotonic() + 300
                check()
                busy = False
                recovered = False
                if free is not None and not already_freed and not job.get('releaseAttempted'):
                    result = client.free_if_idle(requested=requested,
                                                 before_release=before_release, working_mib=working_mib)
                    busy = result == 'busy'
                    recovered = result == 'recovered'
                    if result == 'unknown':
                        free = None
                if waiting_for_queue and not busy:
                    deadline = time.monotonic() + memory_wait_seconds()
                    waiting_for_queue = False
                elif not busy and check_router and free is not None and (already_freed or job.get('releaseAttempted')):
                    # The renderer is clear but the supervised router may have
                    # survived a Gateway restart. Only retry known busy probes.
                    try:
                        workload_residency(self.runtime).release_supervised_text(
                            check, deadline, lambda: before_release('routerReleaseAttempted'))
                        check_router = False
                    except BackendBusy:
                        pass
            except BaseException:
                self.scheduler.release(ticket)
                raise
            self.scheduler.release(ticket)
            with self.lock:
                if not cancelled():
                    if busy:
                        job['message'] = 'Waiting for the active render to finish on the Gateway.'
                    elif free is None or recovered:
                        job['message'] = 'Checking available GPU memory on the Gateway.'
                    else:
                        job['message'] = f'Waiting for GPU memory on the Gateway. {free} MiB free, {working_mib} MiB to start.'
                # Leave time for a final read instead of waking at the deadline
                # and trying to obtain a scheduler slot with no time left.
                remaining = max(0, deadline - time.monotonic())
                self.lock.wait_for(cancelled, timeout=min(.1 if recovered else 1, remaining, max(.1, remaining / 2)))
            verify()


class _TiledAttemptQueued(Exception):
    """Unwind the original renderer and both leases before taking new work."""


class ImageJobs(JournalQueue):
    """One worker per Gateway installation. No network calls while the journal lock is held."""
    def __init__(self, runtime, authorized, *, configuration=None, adapter=Comfy):
        self.authorized, self.adapter = authorized, adapter
        self.configuration = configuration or (lambda: settings(os.getenv('GATEWAY_DESKTOP_ROOT')))
        self.runtime = runtime
        self.scheduler = install_scheduler(runtime)
        self.state = getattr(runtime, 'gateway_service', None)
        self.model_admission = threading.RLock()
        self.lock = threading.Condition(threading.RLock())
        self.closing = False
        self.storage_paused = False
        self.preview, self.jobs = {}, {}
        path = self.path(runtime)
        path.parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.execute('PRAGMA secure_delete=ON')
        self.db.execute('CREATE TABLE IF NOT EXISTS images (key TEXT PRIMARY KEY, state TEXT, request TEXT)')
        self.db.execute('CREATE TABLE IF NOT EXISTS results (key TEXT, idx INTEGER, data TEXT, PRIMARY KEY(key, idx))')
        self.db.execute('ATTACH DATABASE ":memory:" AS volatile')
        self.db.execute('CREATE TABLE volatile.results (key TEXT, idx INTEGER, data BLOB, PRIMARY KEY(key, idx))')
        self.cipher = EngineeringCipher.records(self.db, create=not self.db.execute('SELECT 1 FROM images LIMIT 1').fetchone())
        for key, encrypted in self.db.execute('SELECT key,state FROM images'):
            self.jobs[key] = json.loads(self.cipher.decrypt('image-state:' + key, encrypted))
        physical = PhysicalStateCall(self.state, self._worker)
        self.thread = threading.Thread(target=physical, name='gateway-image-studio', daemon=True)
        try:
            self.thread.start()
        except Exception:
            physical.abandon()
            self.db.close()
            raise

    @staticmethod
    def path(runtime):
        return Path(runtime.GATEWAY_JOB_DB_PATH).with_name('gateway-images.sqlite')

    @contextmanager
    def renderer(self, expected=None):
        config = self.configuration()
        require(config, STOPPED, 409, 'IMAGE_PLUGIN_DISABLED')
        require(expected is None or config[0] == expected, 'The renderer changed. Select the model again.', 409)
        client = LocalTools(*config) if len(config) == 3 else self.adapter(*config)
        try:
            yield client
        finally:
            client.close()

    def models(self):
        with self.renderer() as client:
            models = [{k: v for k, v in entry.items() if k not in {'weights', 'encoder', 'vae', 'upsampler'}}
                      for entry in client.models()]
            return dict(schemaVersion=1, models=models, supportsIdleModelSwitch=not isinstance(client, LocalTools),
                        **client.stats())

    def stop(self):
        with self.lock:
            self.closing = True
            self.lock.notify_all()
        self.thread.join()
        self.db.close()

    def _save(self, job, request=None, *, results=()):
        # The final state and all outputs become visible in a single transaction.
        key = job['key']
        with self.db:
            for idx, image in enumerate(results):
                if job['private']:
                    self.db.execute('INSERT INTO volatile.results VALUES(?,?,?)', (key, idx, image))
                else:
                    payload = self.cipher.encrypt(f'image:{key}:{idx}', base64.b64encode(image).decode('ascii'))
                    self.db.execute('INSERT OR REPLACE INTO results VALUES(?,?,?)', (key, idx, payload))
            if job['private']:
                return
            state = self.cipher.encrypt('image-state:' + key, json.dumps(job))
            if request is not None:
                payload = self.cipher.encrypt('image-request:' + key, json.dumps(request))
                self.db.execute('INSERT INTO images VALUES(?,?,?)', (key, state, payload))
            else:
                self.db.execute('UPDATE images SET state=? WHERE key=?', (state, key))
                if job['status'] in TERMINAL:
                    self.db.execute('UPDATE images SET request=NULL WHERE key=?', (key,))

    def _drop(self, key):
        with self.db:
            self.db.execute('DELETE FROM images WHERE key=?', (key,))
            self.db.execute('DELETE FROM results WHERE key=?', (key,))
            self.db.execute('DELETE FROM volatile.results WHERE key=?', (key,))
        self.preview.pop(key, None)
        self.jobs.pop(key, None)

    def _purge(self):
        for key, job in list(self.jobs.items()):
            if job['status'] in TERMINAL and time.time() >= job['expires']:
                self._drop(key)

    def _report(self, job):
        report = {name: job[name] for name in ('id', 'status', 'message', 'progress', 'count', 'model', 'width', 'height',
                 'seed', 'device', 'durationMs', 'vramUsedMiB', 'expires', 'previewVersion', 'etaSeconds') if name in job}
        if self.storage_paused and job['status'] not in TERMINAL:
            report['message'] = STORAGE_PAUSED
        return report

    def submit(self, owner, raw):
        # Discovery and durable acceptance must describe the same model storage.
        # Keep network calls outside the journal lock while excluding removal.
        with self.model_admission:
            return self._submit(owner, raw)

    @contextmanager
    def idle_model_removal(self):
        """Fence storage removal against accepted jobs and concurrent admission."""
        # Order: model admission -> journal -> shared scheduler. Worker and stop()
        # never acquire model_admission while holding either inner lock.
        with self.model_admission, self.lock:
            require(not self.closing and not self.storage_paused,
                    STORAGE_PAUSED, 503, 'IMAGE_STORAGE_UNAVAILABLE')
            message = 'Wait for Gateway work to finish before removing a model.'
            require(not any(job['status'] not in TERMINAL for job in self.jobs.values()),
                    message, 409, 'IMAGE_MODEL_IN_USE')
            with self.scheduler.condition:
                require(not self.scheduler.active and not self.scheduler._queued(),
                        message, 409, 'IMAGE_MODEL_IN_USE')
                yield

    def _submit(self, owner, raw):
        require(isinstance(raw, dict) and isinstance(raw.get('id'), str), 'Supply an image job ID.')
        key, digest = fingerprint([owner, raw['id']]), fingerprint(raw)

        def duplicate():
            prior = self.jobs.get(key)
            if prior and (prior['status'] not in TERMINAL or prior['expires'] > time.time()):
                require(prior['digest'] == digest, 'This ID belongs to a different image request.', 409, 'IMAGE_JOB_CONFLICT')
                return self._report(prior)

        with self.lock:
            if not self.storage_paused:
                self._purge()
            existing = duplicate()
            if existing:
                return existing
            require(not self.storage_paused, STORAGE_PAUSED, 503, 'IMAGE_STORAGE_UNAVAILABLE')
        with self.renderer() as client:
            models = client.models(str(raw.get('model')).partition('/')[0]) if isinstance(client, LocalTools) else client.models()
            model = next((x for x in models if x['id'] == raw.get('model')), None)
            request = parse_job(raw, model)
            require(not request.get('unloadIdle') or not isinstance(client, LocalTools),
                    'This renderer does not support idle model switching.')
            require(not request['private'] or client.managed_root, 'Private images require the managed renderer on this PC.', 409)
            port = client.port
        with self.lock:
            existing = duplicate()
            if existing:
                return existing
            require(not self.storage_paused, STORAGE_PAUSED, 503, 'IMAGE_STORAGE_UNAVAILABLE')
            active = [item for item in self.jobs.values() if item['status'] not in TERMINAL]
            require(not self.closing and self.thread.is_alive() and self.authorized(owner), 'Check Gateway and reconnect.', 403)
            require(len(active) < 8 and sum(item['owner'] == owner for item in active) < 4,
                    'Rendering queue full. Wait for a render to finish.', 429, 'IMAGE_QUEUE_FULL')
            require(len(self.jobs) < 256 and sum(item.get('bytes', 0) for item in self.jobs.values()) < 512 * MIB,
                    'Clear older image results or wait for expiry.', 429, 'IMAGE_STORAGE_FULL')
            job = {field: request[field] for field in ('id', 'count', 'model', 'width', 'height', 'seed', 'private')}
            job.update(key=key, digest=digest, owner=owner, weights=model, port=port, created=time.time(),
                       unloadIdle=request.get('unloadIdle', False),
                       promptId=str(uuid.uuid4()), clientId=uuid.uuid4().hex, status='queued', progress=None,
                       message='Waiting for a local rendering slot', cancelled=False)
            if job['private']:
                job['request'] = request
            self._save(job, request)
            self.jobs[key] = job
            self.lock.notify_all()
            return self._report(job)

    def _get(self, owner, uid):
        if not self.storage_paused:
            self._purge()
        job = self.jobs.get(fingerprint([owner, uid]))
        require(job and job['owner'] == owner and (job['status'] not in TERMINAL or job['expires'] > time.time()), 'This image job is unavailable or expired.', 404, 'IMAGE_JOB_UNKNOWN')
        return job

    def read(self, owner, uid, command=None):
        with self.lock:
            job = self._get(owner, uid)
            if command == 'forget':
                require(job['status'] in TERMINAL, 'Cancel the image job before removing it.', 409)
                self._drop(job['key'])
                return {'forgotten': True}
            if command == 'cancel' and job['status'] not in TERMINAL:
                job.update(cancelled=True, message='Cancelling rendering')
                if job['status'] == 'queued' and not job.get('leased'):
                    self._finish(job, 'cancelled', 'Cancelled before dispatch')
                else:
                    self._save(job)
            return self._report(job)

    def data(self, owner, uid, index=None):
        with self.lock:
            job = self._get(owner, uid)
            key = job['key']
            if index is None:
                return self.preview.get(key)
            require(job['status'] == 'completed' and 0 <= index < job['count'], 'The requested result is unavailable.', 404)
            table = 'volatile.results' if job['private'] else 'results'
            row = self.db.execute(f'SELECT data FROM {table} WHERE key=? AND idx=?', (key, index)).fetchone()
            require(row, 'The requested image expired.', 404)
            return row[0] if job['private'] else base64.b64decode(self.cipher.decrypt(f'image:{key}:{index}', row[0]))

    def _finish(self, job, status, message, results=()):
        key = job['key']
        with self.lock:
            if job['cancelled']:
                status, message, results = 'cancelled', 'Image generation cancelled', ()
            state = dict(job, status=status, message=message, expires=time.time() + (600 if job['private'] else 86400))
            if results:
                state.update(progress=100, bytes=sum(map(len, results)))
            if 'started' in job:
                state['durationMs'] = max(0, int((time.time() - job['started']) * 1000))
            state.pop('request', None)
            state.pop('etaSeconds', None)
            self._save(state, results=results)
            self.preview.pop(key, None)
            job.clear()
            job.update(state)

    def _worker(self):
        while True:
            with self.lock:
                if self.closing or not self._journal_or_wait(self._purge):
                    return
                job = next((v for v in self.jobs.values() if v['status'] not in TERMINAL), None)
                if job is None:
                    self.lock.wait(30)
                    continue
                job['leased'] = True
            state = 'failed'
            try:
                self._process_checked(job)
                continue
            except _TiledAttemptQueued:
                continue
            except WorkloadPaused:
                self._wait_for_resume(job)
                continue
            except WorkloadWaitExpired as error:
                message = str(error)
            except InterruptedError:
                if self.closing and not job['private'] and not job['cancelled']:
                    return  # Recover by exact prompt ID. Never resubmit an uncertain mutation.
                state, message = 'cancelled', 'Image generation cancelled'
            except (ImageError, WorkloadSwitchError) as error:
                message = str(error)
            except TimeoutError:
                message = 'Local GPU busy. Wait for the active model to finish and try a new render.'
            except httpx.HTTPError:
                message = UNAVAILABLE
            except sqlite3.Error:
                message = 'Could not save the image job. Check free space and Gateway storage on the PC.'
            except Exception:
                message = 'Could not finish this render. Check ComfyUI, memory and the selected model on your PC.'
            with self.lock:
                if job['status'] in TERMINAL:
                    continue  # A late cleanup error must not overwrite a committed result.
                if not self._journal_or_wait(lambda: self._finish(job, state, message)):
                    return

    def _process(self, job):
        key = job['key']

        def cancelled():
            return self.closing or job['cancelled']

        def verify():
            if cancelled():
                raise InterruptedError()
            require(time.time() - job['created'] < 1800, 'Image job expired. Start a new render.', 409)
            require(self.authorized(job['owner']), 'This device no longer has permission to render.', 403)
            self._check_admission(job)
            config = self.configuration()
            require(config and config[0] == job['port'], 'Rendering was disabled or changed on the PC.', 409)

        verify()
        with self.lock:
            if job['private']:
                request = job['request']
            else:
                row = self.db.execute('SELECT request FROM images WHERE key=?', (key,)).fetchone()
                request = json.loads(self.cipher.decrypt('image-request:' + key, row[0]))
        backend = 'comfy' if isinstance(job['port'], int) else 'local_tools'
        allocation = (backend, job['port'], job['weights']['id'])
        with self._render_lease(job, allocation, cancelled, verify) as released:
            with self.renderer(job['port']) as client:
                frames = math.ceil(request['width'] * request['height'] / 1048576)
                working_mib = 512 + 256 * request['count'] * frames
                ticket = self._reserve_render(job, client, cancelled, verify, kind='image', size=len(json.dumps(request)),
                                              working_mib=working_mib, released=released)
                try:
                    with self._render(job, request, client, verify, working_mib=working_mib) as result:
                        self.scheduler.release(ticket)
                        ticket = None
                        with self.lock:
                            def save():
                                verify()  # A paused write can outlive this device's grant.
                                self._finish(job, 'completed', 'Rendered on this PC', result)
                            if not self._journal_or_wait(save):
                                raise InterruptedError()
                finally:
                    if ticket is not None:
                        self.scheduler.release(ticket)

    def _queue_tiled_attempt(self, job, key, node_type, verify):
        # Only a definitive, output-free failure reaches here. The Android ID,
        # encrypted request, seed, binding and original expiry all stay in place.
        with self.lock:
            verify()
            queued = dict(job, status='queued', tiledRetry=dict(key=key, node=node_type), promptId=str(uuid.uuid4()),
                          clientId=uuid.uuid4().hex, progress=None,
                          message='Retrying in smaller sections to save GPU memory.')
            queued.pop('etaSeconds', None)
            self._save(queued)
            self.preview.pop(job['key'], None)
            job.clear()
            job.update(queued)
        raise _TiledAttemptQueued()

    def _mark_running(self, job, verify, *, message='Rendering on this PC', **details):
        with self.lock:
            verify()
            running = dict(job, status='running', started=job.get('started', time.time()), message=message, **details)
            self._save(running)
            job.update(running)

    @contextmanager
    def _render(self, job, request, client, verify, *, working_mib=0):
        if isinstance(client, LocalTools):
            # Synchronous APIs have no recoverable server job ID. A lost response is terminal.
            require(job['status'] != 'running', 'The local tool was interrupted. Check the PC before starting a new job.', 409)
            model = dispatch_model(job['weights'], client.models(job['weights']['family']), request)
            self._mark_running(job, verify, device=model['name'])
            result = client.render(model, request)
            verify()
            yield [result]
            return
        uid = job['promptId']
        sources = request['references'] + ([request['mask']] if 'mask' in request else [])
        inputs = [f"nexus_{job['clientId']}_{i}.png" for i in range(len(sources))]
        graph, output = workflow(job['weights'], request, inputs)
        outputs = []
        resumed = submitted = job['status'] == 'running'
        cleanup = submitted
        retry = job.get('tiledRetry')
        adaptive = (job.get('unloadIdle') is True and max(job['width'], job['height']) > 512
                    and type(job.get('freeVramMiB')) is int)
        completed = committed = False
        try:
            with client.observe(job['clientId']) as read:
                if not submitted:
                    dispatch_model(job['weights'], client.models(), request)
                    require(not request['private'] or client.managed_root,
                            'Private images require the managed renderer on this PC.', 409)
                    if job.get('unloadIdle') and 'freeVramMiB' in job:
                        self._stats(client, job, observed=client.upload_stats(job, working_mib, verify))
                    cleanup = True
                    message = 'Rendering on this PC'
                    if retry:
                        require(adaptive and graph.get(retry['key'], {}).get('class_type') == retry['node'],
                                'The image workflow changed. Select the model again.', 409)
                    if retry or (adaptive and job['freeVramMiB'] < 2 * working_mib):
                        # One extra working set is a heuristic, not a model-size estimate.
                        alternative = tiled_vae(graph, client.node_schema(), only=retry['key'] if retry else None)
                        if alternative != graph:
                            graph = alternative
                            message = 'Rendering in smaller sections to save GPU memory.'
                        elif retry:
                            raise ImageError('The renderer no longer supports the memory-saving workflow.', 409)
                    client.validate_workflow(graph)
                    for data, name in zip(sources, inputs):
                        verify()
                        client.upload(data, name)
                    self._mark_running(job, verify, message=message)
                    submitted = True
                    try:
                        receipt = client.call('/prompt', json={'prompt': graph, 'client_id': job['clientId'], 'prompt_id': uid})
                        require(receipt.get('prompt_id') == uid, 'Use ComfyUI with client-assigned prompt IDs.', 409)
                    except httpx.HTTPError:
                        pass  # Lost acknowledgement. Read by prompt ID only.
                first_progress = None
                next_sample, last_contact = 0, time.monotonic()
                while time.time() - job['created'] < 1800:
                    verify()
                    try:
                        history = client.call('/history/' + uid).get(uid)
                        if history:
                            failed = confirmed_memory_failure(history, uid, graph)
                            if failed is not None:
                                completed = True  # Confirmed terminal. Never cancel this prompt.
                                if (adaptive and not retry and not resumed and not job['private']
                                        and tiled_vae(graph, client.node_schema(), only=failed) != graph):
                                    self._queue_tiled_attempt(job, failed, graph[failed]['class_type'], verify)
                                raise ImageError('The model ran out of GPU memory. Try one image at a smaller size.',
                                                 409, 'IMAGE_GPU_MEMORY')
                            require(history.get('status', {}).get('status_str') == 'success',
                                    'ComfyUI could not render this image. Check its model, memory and workflow.', 502)
                            entries = history.get('outputs', {}).get(output, {}).get('images', [])
                            require(len(entries) == job['count'], 'ComfyUI returned an incomplete result.', 502)
                            outputs = [item['filename'] for item in entries]
                            result = [client.output(item) for item in entries]
                            if job['weights']['family'] == 'realesrgan':
                                require(png_pixels(result[0])[1] == (request['width'], request['height']),
                                        'Real-ESRGAN did not return an image at double the source size.', 502)
                                require(result[0][25] in (4, 6), 'The upscaler did not return the alpha channel.', 502)
                            with suppress(httpx.HTTPError, ImageError):
                                self._stats(client, job)
                            verify()
                            completed = True  # Never cancel a prompt that has already returned pixels.
                            if client.managed_root:
                                with suppress(Exception):
                                    client.free_if_idle(before_release=verify)
                            yield result
                            committed = True
                            return
                        if time.monotonic() >= next_sample:
                            self._stats(client, job)
                            next_sample = time.monotonic() + 2
                        last_contact = time.monotonic()
                    except httpx.HTTPError:
                        require(time.monotonic() - last_contact <= 60, 'Lost the renderer. Check ComfyUI before retrying.', 503)
                    deadline = time.monotonic() + 0.8
                    while time.monotonic() < deadline:
                        frame = read(max(0, deadline - time.monotonic()))
                        if frame is None:
                            time.sleep(max(0, deadline - time.monotonic()))
                            break
                        with suppress(ValueError, TypeError, AttributeError, OverflowError):
                            update = frame_update(frame, uid)
                            with self.lock:
                                if 'progress' in update:
                                    sample = (time.monotonic(), update['progress'])
                                    first_progress = first_progress or sample
                                    update['etaSeconds'] = sampler_eta(first_progress, sample)
                                if 'preview' in update:
                                    self.preview[job['key']] = update.pop('preview')
                                    job['previewVersion'] = job.get('previewVersion', 0) + 1
                                job.update(update)
                raise ImageError('Rendering timed out. Check the PC queue before retrying.', 504)
        finally:
            if cleanup and not (self.closing and not job['private'] and submitted and not committed and not job['cancelled']):
                if submitted and not completed:
                    with suppress(Exception):
                        client.call('/api/jobs/' + uid + '/cancel', json={})
                with suppress(Exception):
                    client.cleanup(uid, inputs, outputs)
                if client.managed_root and submitted and not completed:
                    with suppress(Exception):
                        client.free_if_idle(before_release=verify)
