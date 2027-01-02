"""Bounded, principal-owned 3D jobs. Only fixed local renderers can consume a job."""
import base64
from contextlib import closing, nullcontext, suppress
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import threading
import time
import uuid

import httpx

from desktop import mesh_setup
from v14 import mesh_catalog
from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import ExecutionBindingError
from v14.image_comfy import ImageError, MIB, png_pixels, require
from v14.image_jobs import JournalQueue, TERMINAL, fingerprint
from v14.inference_scheduler import install_scheduler
from v14.model_lifecycle import WorkloadPaused, WorkloadSwitchError, WorkloadWaitExpired
from v14.mesh_blender import BlenderError, process_glb, validate_glb, validate_options
from v14.mesh_comfy import FILENAME, MAX_INPUT, MAX_OUTPUT, working_mib, OFFLINE, UUID, MeshComfy, capabilities, local_port
from v14.mesh_comfy import SMOKE_OPTIONS, SMOKE_PNG, TEST_REQUIRED, WEIGHTS, valid_mesh_model
from v14.state_lock import PhysicalStateCall

RETAIN = 24 * 3600
MAX_AGE = 1800
STORAGE_PAUSED = '3D queue paused. Check free space and Gateway storage on the PC. Updates will resume automatically.'
PUBLIC = ('id', 'operation', 'model', 'status', 'progress', 'message', 'artifacts', 'metadata',
          'created', 'expires', 'device', 'totalVramMiB', 'freeVramMiB', 'vramUsedMiB')


def parse_job(body):
    require(isinstance(body, dict) and isinstance(body.get('id'), str) and re.fullmatch(UUID, body['id']),
            'Supply a canonical lowercase UUID for this 3D job.')
    operation = body.get('operation')
    if 'unloadIdle' in body:
        require(operation in ('generate', 'smoke') and type(body['unloadIdle']) is bool, 'Invalid idle model switch.')
    if 'model' in body:
        require(operation in ('generate', 'smoke') and valid_mesh_model(body['model']), 'Select a compatible 3D model.')
    if operation == 'smoke':
        require(set(body) <= {'id', 'operation', 'input', 'options', 'model', 'unloadIdle'} and body.get('input', '') == ''
                and body.get('options', {}) == {}, 'The GPU test uses only its built-in reference image.')
        return operation, dict(SMOKE_OPTIONS), SMOKE_PNG
    fields = {'id', 'operation', 'input', 'options', 'model'}
    if operation == 'generate':
        fields.update({'texture_size', 'seed', 'faces', 'unloadIdle'})
    require(set(body) <= fields and isinstance(body.get('options', {}), dict), 'Unsupported 3D settings.')
    source = body.get('input')
    require(isinstance(source, str) and 0 < len(source) <= (MAX_INPUT + 2) // 3 * 4,
            'Provide one base64 file up to 32 MiB.', 413)
    try:
        data = base64.b64decode(source, validate=True)
    except ValueError:
        raise ImageError('Invalid base64 3D input.') from None
    require(len(data) <= MAX_INPUT, '3D input exceeds 32 MiB.', 413)
    if operation == 'generate':
        opts = dict(faces=20000, texture_size=1024, seed=42)
        nested = body.get('options', {})
        require(set(nested) <= opts.keys() and not set(nested) & body.keys(), 'Unsupported or duplicate generation settings.')
        opts.update(nested)
        opts.update({k: body[k] for k in opts if k in body})
        require(all(type(v) is int for v in opts.values()) and 100 <= opts['faces'] <= 200000
                and opts['texture_size'] in (512, 1024, 2048) and 0 <= opts['seed'] <= 2147483647,
                'Use 100–200000 faces, a 512/1024/2048 texture and a nonnegative 31-bit seed.')
        data, _ = png_pixels(data)
    else:
        opts = validate_options(operation, body.get('options'))
        validate_glb(data)
    return operation, opts, data


class MeshJobs(JournalQueue):
    def __init__(self, runtime, authorized, adapter=MeshComfy, renderer=process_glb):
        self.authorized = authorized
        self.adapter = adapter
        self.renderer = renderer
        self.runtime = runtime
        self.scheduler = install_scheduler(runtime)
        self.lock = threading.Condition(threading.RLock())
        self.closing = False
        self.storage_paused = False
        self.jobs = {}
        path = self.path(runtime)
        path.parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(path, check_same_thread=False)
        try:
            self.db.execute('PRAGMA secure_delete=ON')
            self.db.execute('CREATE TABLE IF NOT EXISTS meshes (key TEXT PRIMARY KEY, state TEXT NOT NULL)')
            self.db.execute('CREATE TABLE IF NOT EXISTS files (key TEXT, part INTEGER, data TEXT, PRIMARY KEY(key,part))')
            self.db.execute('CREATE TABLE IF NOT EXISTS mesh_setup (verified TEXT)')
            empty = not self.db.execute('SELECT 1 FROM meshes LIMIT 1').fetchone()
            self.cipher = EngineeringCipher.records(self.db, create=empty)
            verified = self.db.execute('SELECT verified FROM mesh_setup').fetchone()
            stored = self.cipher.decrypt('mesh-setup', verified[0]) if verified else None
            self.qualified_models = (json.loads(stored) if stored and stored.startswith('{') else
                                     {WEIGHTS: stored} if stored else {})
            self.qualified = self.qualified_models.get(WEIGHTS)
            for key, value in self.db.execute('SELECT key,state FROM meshes ORDER BY rowid'):
                self.jobs[key] = json.loads(self.cipher.decrypt('mesh-state:' + key, value))
            worker = PhysicalStateCall(getattr(runtime, 'gateway_service', None), self._worker)
            self.thread = threading.Thread(name='gateway-3d-studio', target=worker, daemon=True)
            try:
                self.thread.start()
            except Exception:
                worker.abandon()
                raise
        except Exception:
            self.db.close()
            raise

    @staticmethod
    def path(runtime):
        return Path(runtime.GATEWAY_JOB_DB_PATH).with_name('gateway-3d.sqlite')

    def models(self):
        # Re-read the gate after slow discovery. A retest on another device can
        # revoke an earlier result while ComfyUI is enumerating nodes.
        return capabilities(self.adapter, lambda: dict(self.qualified_models))

    def stop(self):
        with self.lock:
            self.closing = True
            self.lock.notify_all()
        self.thread.join()
        self.db.close()

    def _save(self, job, data=None):
        """Inputs are replaced by the result or deleted atomically with terminal state."""
        key = job['key']
        encrypted = self.cipher.encrypt('mesh-state:' + key, json.dumps(job, allow_nan=False))
        smoke = job['operation'] == 'smoke'
        verified = job['setup'] if smoke and job['status'] == 'completed' else None
        proofs = dict(self.qualified_models)
        model = job.get('model', WEIGHTS)
        # A different GPU or graph must retire only the proof this request actually used.
        update_proofs = smoke or (job.get('proofMismatch') and proofs.get(model) == job.get('setup'))
        if update_proofs:
            if verified:
                proofs[model] = verified
            else:
                proofs.pop(model, None)
        with self.db:
            if update_proofs:
                self.db.execute('DELETE FROM mesh_setup')
                if proofs:
                    self.db.execute('INSERT INTO mesh_setup VALUES (?)', (self.cipher.encrypt('mesh-setup', json.dumps(proofs)),))
            self.db.execute('INSERT INTO meshes VALUES (?,?) ON CONFLICT(key) DO UPDATE SET state=excluded.state',
                            (key, encrypted))
            if job['status'] in TERMINAL:
                self.db.execute('DELETE FROM files WHERE key=?', (key,))
            if data:
                kind = 'result' if job['status'] == 'completed' else 'source'
                for offset in range(0, len(data), MIB):
                    chunk = base64.b64encode(data[offset:offset + MIB]).decode('ascii')
                    payload = self.cipher.encrypt(f'mesh-{kind}:{key}:{offset}', chunk)
                    self.db.execute('INSERT INTO files VALUES (?,?,?)', (key, offset, payload))

        if update_proofs:
            self.qualified_models = proofs
            self.qualified = proofs.get(WEIGHTS)

    def _file(self, job, kind, receipt):
        key = job['key']
        data = bytearray()
        for offset, blob in self.db.execute('SELECT part,data FROM files WHERE key=? ORDER BY part', (key,)):
            require(offset == len(data) and offset < MAX_OUTPUT, '3D file is incomplete.', 500)
            data.extend(base64.b64decode(self.cipher.decrypt(f'mesh-{kind}:{key}:{offset}', blob), validate=True))
        require(len(data) == receipt['bytes'] and hashlib.sha256(data).hexdigest() == receipt['sha256'],
                '3D file verification failed.', 500)
        return bytes(data)

    def _drop(self, key):
        with self.db:
            self.db.execute('DELETE FROM files WHERE key=?', (key,))
            self.db.execute('DELETE FROM meshes WHERE key=?', (key,))
        del self.jobs[key]

    def _purge(self):
        for key, job in list(self.jobs.items()):
            if job['status'] in TERMINAL and time.time() >= job['expires']:
                self._drop(key)

    def _report(self, job):
        report = {k: job[k] for k in PUBLIC if k in job}
        if self.storage_paused and job['status'] not in TERMINAL:
            report['message'] = STORAGE_PAUSED
        return report

    def submit(self, owner, body, *, managed_only=False):
        op, options, source = parse_job(body)
        key = fingerprint([owner, body['id']])
        receipt = dict(bytes=len(source), sha256=hashlib.sha256(source).hexdigest())
        model = body.get('model', WEIGHTS)
        identity = [op, options, receipt] + ([model] if model != WEIGHTS else [])
        if body.get('unloadIdle'):
            identity.append({'unloadIdle': True})
        digest = fingerprint(identity)
        setup = None
        if op in ('generate', 'smoke'):
            with self.lock:
                self._purge()
                previous = self.jobs.get(key)
                if previous:
                    require(previous['digest'] == digest, 'This ID belongs to a different 3D request.', 409, 'MESH_JOB_CONFLICT')
                    return self._report(previous)
                require(not self.storage_paused, STORAGE_PAUSED, 503, 'MESH_STORAGE_UNAVAILABLE')
            stamp = mesh_setup.installed(mesh_catalog.desktop_root(), model)
            require(stamp or not managed_only, '3D components changed. Run setup again.', 409)
            if stamp:
                port = 0
                setup = stamp if op == 'smoke' else self.qualified_models.get(model, '')
                require(setup.startswith(stamp), TEST_REQUIRED, 409, 'MESH_TEST_REQUIRED')
            else:
                port = local_port()
                try:
                    with closing(self.adapter(port)) as client:
                        model = body.get('model', WEIGHTS)
                        client.discover() if model == WEIGHTS else client.discover(model)
                        setup = client.setup
                except httpx.HTTPError:
                    raise ImageError(OFFLINE, 503) from None
        with self.lock:
            self._purge()
            previous = self.jobs.get(key)
            if previous:
                require(previous['digest'] == digest, 'This ID belongs to a different 3D request.', 409, 'MESH_JOB_CONFLICT')
                return self._report(previous)
            require(not self.closing and self.thread.is_alive() and self.authorized(owner), 'Check Gateway and reconnect.', 403)
            require(not self.storage_paused, STORAGE_PAUSED, 503, 'MESH_STORAGE_UNAVAILABLE')
            active = [job for job in self.jobs.values() if job['status'] not in TERMINAL]
            require(len(active) < 6 and sum(job['owner'] == owner for job in active) < 3,
                    '3D queue is full. Wait for a job to finish.', 429, 'MESH_QUEUE_FULL')
            retained = sum(item['bytes'] for job in self.jobs.values() for item in job['artifacts'])
            require(len(self.jobs) < 128 and retained + (1 + len(active)) * MAX_OUTPUT <= 768 * MIB,
                    'Remove older 3D jobs or wait for expiry.', 429, 'MESH_STORAGE_FULL')
            job = dict(id=body['id'], operation=op, key=key, owner=owner, digest=digest, source=receipt,
                       options=options, status='queued', progress=0, created=time.time(), cancelled=False,
                       message='Waiting for a local rendering slot', artifacts=[], metadata={})
            if op == 'smoke':
                require(not any(j['operation'] == 'smoke' for j in active), 'A local GPU test is already running.', 409)
            if op == 'generate':
                require(self.qualified_models.get(body.get('model', WEIGHTS)) == setup, TEST_REQUIRED, 409, 'MESH_TEST_REQUIRED')
            if setup:
                job.update(promptId=str(uuid.uuid4()), port=port, setup=setup, model=model, managed=bool(stamp),
                           unloadIdle=body.get('unloadIdle', False))
            self._save(job, source)
            self.jobs[key] = job
            self.lock.notify_all()
            return self._report(job)

    def read(self, owner, uid=None, action=None, name=None):
        with self.lock:
            self._purge()
            if uid is None:
                return {'jobs': [self._report(j) for j in reversed(self.jobs.values()) if j['owner'] == owner]}
            job = self.jobs.get(fingerprint([owner, uid]))
            require(job and job['owner'] == owner, 'This 3D job is unavailable or expired.', 404, 'MESH_JOB_UNKNOWN')
            if action == 'forget':
                require(job['status'] in TERMINAL, 'Cancel the 3D job before removing it.', 409)
                self._drop(job['key'])
                return {'forgotten': True}
            if action == 'cancel' and job['status'] not in TERMINAL:
                job.update(cancelled=True, message='Cancelling 3D job')
                if job['status'] == 'queued' and not job.get('leased'):
                    self._finish(job, 'cancelled', 'Cancelled before dispatch')
                else:
                    self._save(job)
            if action == 'artifact':
                entry = next((a for a in job['artifacts'] if a['name'] == name), None)
                require(job['status'] == 'completed' and entry, '3D output unavailable.', 404)
                return self._file(job, 'result', entry), entry['mime']
            return self._report(job)

    def _finish(self, job, status, message, result=None):
        with self.lock:
            if job['cancelled'] and status != 'failed_cancel':
                status, message, result = 'cancelled', '3D job cancelled', None
            state = dict(job, status='failed' if status == 'failed_cancel' else status, message=message,
                         expires=time.time() + RETAIN)
            data = None
            if result is not None:
                data, name, mime, info = result
                require(0 < len(data) <= MAX_OUTPUT and re.fullmatch(FILENAME, name) and '..' not in name,
                        'The 3D output is invalid or too large.', 502)
                receipt = dict(name=name, bytes=len(data), mime=mime, sha256=hashlib.sha256(data).hexdigest())
                state.update(progress=100, metadata=info, artifacts=[receipt])
            self._save(state, data)
            job.update(state)

    def _worker(self):
        while True:
            with self.lock:
                if self.closing or not self._journal_or_wait(self._purge):
                    return
                job = next((j for j in self.jobs.values() if j['status'] not in TERMINAL), None)
                if not job:
                    self.lock.wait(30)
                    continue
                job['leased'] = True
                if job.get('cancel_attempted'):
                    # The previous process may have stopped the prompt but lost its
                    # receipt. Never dispatch Cancel again or publish a late result.
                    message = 'Gateway restarted before confirming the stop. Check the local ComfyUI queue.'
                    if not self._journal_or_wait(lambda: self._finish(job, 'failed_cancel', message)):
                        return
                    continue
            try:
                self._process_checked(job)
                continue
            except WorkloadPaused:
                self._wait_for_resume(job)
                continue
            except WorkloadWaitExpired as exc:
                message = str(exc)
            except InterruptedError:
                if self.closing and not job['cancelled']:
                    return
                message = '3D job interrupted'
            except (ImageError, BlenderError, ExecutionBindingError, WorkloadSwitchError) as exc:
                if job.get('managed') and isinstance(exc, ImageError) and exc.code == 'MESH_TEST_REQUIRED':
                    job['proofMismatch'] = True
                message = str(exc)
            except TimeoutError:
                message = 'The GPU is busy. Wait for active models to finish.'
            except httpx.HTTPError:
                message = OFFLINE
            except sqlite3.Error:
                message = 'Could not save the 3D job. Check free space and Gateway storage on the PC before starting a new job.'
            except Exception:
                message = 'Could not complete this 3D job. Check local memory, software and storage.'
            state = 'failed'
            if (job['status'] == 'running' and job['operation'] in ('generate', 'smoke')
                    and not job.get('finished') and not job.get('managed')):
                # Record the intent before the remote mutation, including automatic
                # stops on permission loss where the user never pressed Cancel.
                with self.lock:
                    job['cancel_attempted'] = True
                    if not self._journal_or_wait(lambda: self._save(job)):
                        return
                try:
                    require(local_port() == job['port'], '3D server changed.', 409)
                    with closing(self.adapter(job['port'])) as client:
                        client.verify_renderer()
                        result = client.call('/api/jobs/' + job['promptId'] + '/cancel', json={})
                        require(isinstance(result, dict) and result.get('cancelled') is True,
                                'Local job cancellation was declined.', 502)
                except Exception:
                    detail = '' if job['cancelled'] else message + ' '
                    message = detail + 'Check the local ComfyUI queue. Stopping this specific job could not be confirmed.'
                    state = 'failed_cancel'
            with self.lock:
                if not self._journal_or_wait(lambda: self._finish(job, state, message)):
                    return

    def _process(self, job):
        generate = job['operation'] in ('generate', 'smoke')

        def cancelled():
            return self.closing or job['cancelled']

        def verify():
            if cancelled():
                raise InterruptedError()
            require(self.authorized(job['owner']), 'This device no longer has permission to run 3D jobs.', 403)
            require(time.time() - job['created'] < MAX_AGE, 'The 3D job expired. Start a new job.', 409)
            self._check_admission(job)
            if generate:
                require(job.get('managed') or local_port() == job['port'], 'The local 3D server changed. Start a new job.', 409)
                if job['operation'] == 'generate' and job['status'] == 'queued':
                    # Also checked after device discovery and immediately before
                    # uploading a personal image or dispatching the graph.
                    qualified = self.qualified_models.get(job.get('model', WEIGHTS))
                    require(qualified and job.get('setup') == qualified, TEST_REQUIRED, 409, 'MESH_TEST_REQUIRED')

        def publish(value, message, device=None, *, finished=False):
            if finished:
                with self.lock:
                    job['finished'] = True
            verify()
            with self.lock:
                if value >= job['progress'] or device:
                    job.update(status='running', progress=value, message=message, **(device or {}))
                    if device or value == 10:
                        self._save(job)

        verify()
        require(generate or job['status'] == 'queued', 'Gateway restarted during Blender processing. Start a new job.', 409)
        key = ('comfy', job['port'], job.get('model', WEIGHTS)) if generate else ('blender',)
        if job.get('managed'):
            key = ('mesh-runtime', job['model'])

        def client_context():
            if job.get('managed'):
                return mesh_setup.renderer(job, verify, self.adapter)
            return closing(self.adapter(job['port'])) if generate else nullcontext()

        with self._render_lease(job, key, cancelled, verify) as released, client_context() as client:
            ticket = self._reserve_render(job, client, cancelled, verify, kind='mesh',
                                          size=job['source']['bytes'], working_mib=working_mib(job.get('model')), released=released)
            try:
                verify()
                with self.lock:
                    source = self._file(job, 'source', job['source']) if job['status'] == 'queued' else None
                if generate:
                    result = client.generate(job, base64.b64encode(source).decode('ascii') if source else None, verify, publish)
                else:
                    publish(10, 'Processing this model in Blender')
                    callbacks = {}
                    if job['operation'] == 'turntable' and self.renderer is process_glb:
                        total = job['options']['frames']

                        def packed(count):
                            # Reserve completion for the verified, durably stored archive.
                            publish(10 + 85 * count // total, f'Turntable · {count} of {total} frames packed')

                        callbacks['on_frame'] = packed
                    result = self.renderer(source, job['operation'], job['options'],
                                           lambda: cancelled() or not self.authorized(job['owner']), **callbacks)
                verify()
                message = '3D job completed on this PC'
                if job['operation'] == 'smoke':
                    message = 'Local GPU test passed. Refresh engines to enable generation.'
                elif job['operation'] in ('render', 'turntable'):
                    # The desktop job list shows this summary even without opening the file.
                    info = result[3]
                    if info.get('device'):
                        message = f"Cycles · {info['device']} · {info['size']} px · {info['samples']} samples"
                        if info.get('frames', 1) > 1:
                            message += f" · {info['frames']} frames"
                        if info.get('fallbackReason'):
                            message += ' · ' + info['fallbackReason']
                self._finish(job, 'completed', message, result)
            finally:
                self.scheduler.release(ticket)
