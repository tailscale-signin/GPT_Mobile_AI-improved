"""Nexus Link uploads. Only a validated job ID can reach Epic MCP."""
from __future__ import annotations

import base64
from contextlib import contextmanager, suppress
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import threading
import time

from v14.engineering_crypto import EngineeringCipher
from v14.image_comfy import ImageError, MIB, png_pixels, require
from v14.mesh_blender import validate_glb
from v14.unreal_mcp import LocalEditor, ProbeError, UUID4

CHUNK = 256 * 1024
LIMIT = 64 * MIB
FRAME = 8 * MIB
RETAIN = 24 * 3600
# Approval and import each have a ten-minute Editor deadline. Allow disk and UI lag.
DECISION_TIMEOUT = 11 * 60
SETTINGS = 'nexus-link.json'
EDITOR_STATES = {'pending', 'importing', 'review', 'saved', 'undone', 'declined', 'cancelled', 'failed', 'unknown'}
CLEANUP = ('source.glb', 'request.json', 'cancel.flag', 'approved.flag', 'result.json', 'before.png', 'after.png')
PLAN_KEYS = {'id', 'session', 'bytes', 'sha256', 'name', 'target', 'heightCm', 'collision', 'placement',
             'yaw', 'roughness', 'slot', 'shot', 'capture'}


def _object(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError('Duplicate field')
    return obj


def parse(data):
    try:
        obj = json.loads(data.decode('utf-8-sig'), object_pairs_hook=_object)
        require(isinstance(obj, dict), 'Specify an object.')
        return obj
    except (ValueError, RecursionError):
        raise ImageError('Invalid Nexus Link JSON.') from None


def settings(directory):
    path = directory / SETTINGS
    try:
        data = _read(path, 256)
    except FileNotFoundError:
        return dict(enabled=False, port=8000)
    obj = parse(data)
    require(set(obj) == {'enabled', 'port'} and type(obj['enabled']) is bool
            and type(obj['port']) is int and 1024 <= obj['port'] <= 65535,
            'Check Nexus Link settings on the PC.', 409)
    return obj


def _validate_plan(plan):
    require(set(plan) == PLAN_KEYS, 'Refresh Nexus Link and review all options.')
    for key, regex in (('id', UUID4), ('name', '[A-Za-z0-9_]{1,48}'),
                       ('sha256', '[a-f0-9]{64}'), ('session', '[a-f0-9]{32}')):
        require(isinstance(plan[key], str) and re.fullmatch(regex, plan[key]), 'Invalid Nexus Link ' + key + '.')
    for key, low, high in (('bytes', 32, LIMIT), ('heightCm', 1, 10000), ('yaw', -180, 180),
                           ('roughness', -1, 100), ('slot', -1, 255)):
        require(type(plan[key]) is int and low <= plan[key] <= high, 'Invalid Nexus Link ' + key + '.')
    require(type(plan['capture']) is bool and plan['target'] in ('desktop', 'vr', 'mobile')
            and plan['collision'] in ('hulls', 'box', 'none') and plan['shot'] in ('none', 'turntable', 'dolly')
            and plan['placement'] in ('surface', 'replace', 'origin', 'none'), 'Invalid Unreal options.')
    require(plan['placement'] != 'none' or plan['yaw'] == 0 and plan['shot'] == 'none',
            'Place the prop to set yaw or create a shot.')
    require(plan['roughness'] != -1 or plan['slot'] == -1, 'Choose a roughness value for the material slot.')


def _check_editor(status, plan):
    require(status['session'] == plan['session'], 'Editor selection changed. Review the destination again.',
            409, 'UNREAL_SESSION_CHANGED')
    require(plan['placement'] not in ('surface', 'replace') or status['selection'],
            'Select an actor in Unreal Editor first.', 409, 'UNREAL_SELECTION_REQUIRED')


def _safe(node):
    return not node.is_symlink() and not getattr(node, 'is_junction', lambda: False)()


def _read(path, limit):
    info = path.lstat()
    require(_safe(path) and stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and 0 < info.st_size <= limit,
            'Invalid Nexus Link artifact.', 409)
    with path.open('rb') as stream:
        require(os.path.samestat(info, os.fstat(stream.fileno())), 'Artifact changed.', 409)
        value = stream.read(limit + 1)
    require(len(value) == info.st_size, 'Incomplete Nexus Link artifact.', 409)
    return value


def _create(path, data):
    descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY | getattr(os, 'O_BINARY', 0), 0o600)
    with os.fdopen(descriptor, 'wb') as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())


def _label(value, bound):
    if not isinstance(value, str):
        return ''
    # Never surface absolute paths or control sequences from a local import error.
    if re.search(r'\\|[A-Za-z]:/|(?:^|[\s"\'(])/(?!Game/)', value) or any(
            not c.isprintable() and c not in '\r\n\t' for c in value):
        return 'See the local Unreal Editor for details.'
    return value[:bound]


class UnrealJobs:
    """Single Gateway state owner. Network calls always happen outside the journal lock."""
    @staticmethod
    def path(runtime):
        return Path(runtime.GATEWAY_JOB_DB_PATH).with_name('gateway-unreal.sqlite')

    def __init__(self, runtime, authorized, editor=LocalEditor):
        self.data = self.path(runtime).parent
        self.data.mkdir(parents=True, exist_ok=True)
        self.editor, self.authorized = editor, authorized
        self.lock = threading.Lock()
        self.outgoing = threading.Lock()
        self.db = sqlite3.connect(self.path(runtime), check_same_thread=False)
        try:
            self.db.execute('PRAGMA secure_delete=ON')
            self.db.execute('CREATE TABLE IF NOT EXISTS links (id TEXT PRIMARY KEY, state TEXT NOT NULL)')
            self.db.execute('CREATE TABLE IF NOT EXISTS parts (id TEXT, pos INTEGER, data TEXT, PRIMARY KEY(id,pos))')
            # Rebuild the watch list on restart, including uncertain submissions.
            self.pending = {row[0] for row in self.db.execute('SELECT id FROM links')}
            self.cipher = EngineeringCipher.records(self.db, create=not self.db.execute('SELECT 1 FROM links LIMIT 1').fetchone())
        except Exception:
            self.db.close()
            raise

    def close(self):
        with self.lock:
            self.db.close()

    def _port(self, owner, previous=None):
        require(self.authorized(owner), 'Reconnect the paired owner device.', 403, 'UNREAL_OWNER_REQUIRED')
        cfg = settings(self.data)
        require(cfg['enabled'], 'Enable Nexus Link in 3D Studio on the PC.', 409, 'UNREAL_DISABLED')
        require(previous is None or cfg['port'] == previous, 'The selected editor changed. Start a new job.', 409)
        return cfg['port']

    @contextmanager
    def _editor(self, port):
        # Epic dispatches on a single game thread. Do not overlap calls or
        # queue up additional decoded models while the editor is occupied.
        require(self.outgoing.acquire(blocking=False), 'An editor request is in progress. Try again.',
                429, 'UNREAL_BUSY')
        try:
            with self.editor(port) as client:
                yield client
        finally:
            self.outgoing.release()

    def status(self, owner):
        port = self._port(owner)
        with self._editor(port) as editor:
            reply = editor.status()
        self._port(owner, port)
        return reply

    def _load(self, uid, owner=None):
        row = self.db.execute('SELECT state FROM links WHERE id=?', (uid,)).fetchone()
        job = json.loads(self.cipher.decrypt('link:' + uid, row[0])) if row else None
        if owner is not None:
            require(job and job['owner'] == owner and time.time() < job['expires'],
                    'This Unreal job is unavailable or expired.', 404, 'UNREAL_JOB_UNKNOWN')
        return job

    def _store(self, job, *, clear=False):
        uid = job['plan']['id']
        state = self.cipher.encrypt('link:' + uid, json.dumps(job, allow_nan=False))
        self.db.execute('INSERT OR REPLACE INTO links VALUES (?,?)', (uid, state))
        if clear:
            self.db.execute('DELETE FROM parts WHERE id=?', (uid,))
        if job['staged'] and job['state'] in ('unknown', 'pending'):
            self.pending.add(uid)
        else:
            self.pending.discard(uid)

    @staticmethod
    def _folder(uid, create=False):
        root = Path(os.environ.get('LOCALAPPDATA', ''))
        require(root.is_absolute() and root.is_dir() and _safe(root)
                and not str(root).startswith(('\\\\', '//')) and re.fullmatch(UUID4, uid),
                'Run Gateway and Unreal Editor under the same local Windows user.', 409)
        for name in ('NexusLink', 'Jobs', uid):
            root = root / name
            if create:
                root.mkdir(mode=0o700, exist_ok=name != uid)
            require(_safe(root) and root.is_dir(), 'Unreal job folder unavailable.', 409)
        return root

    def _frame(self, job, key):
        require(key in ('before', 'after') and self._receipt(job)[key],
                'No frame for this job.', 404)
        folder = self._folder(job['plan']['id'])
        return png_pixels(_read(folder / (key + '.png'), FRAME))[0]

    def _receipt(self, job):
        uid = job['plan']['id']
        result = dict(id=uid, state=job['state'], message=job['message'], offset=job['offset'],
                      before=False, after=False, saved=False, report='')
        if not job['staged']:
            return result
        folder = self._folder(uid)
        try:
            output = folder / 'result.json'
            receipt = parse(_read(output, 65536))
            updated = output.lstat().st_mtime
        except FileNotFoundError:
            return self._age(result, job.get('submitted', job['expires'] - RETAIN))
        require(receipt.get('id') == uid and isinstance(receipt.get('state'), str)
                and receipt['state'] in EDITOR_STATES and type(receipt.get('saved')) is bool
                and receipt['saved'] == (receipt['state'] == 'saved'), 'Unrecognized editor receipt.', 409)
        result.update(state=receipt['state'], message=_label(receipt.get('message'), 256),
                      report=_label(receipt.get('report'), 4096), saved=receipt['saved'])
        if (job['plan']['capture'] and result['state'] in ('review', 'saved')
                and (folder / 'approved.flag').is_file() and _safe(folder / 'approved.flag')):
            for name in ('before', 'after'):
                if receipt.get(name) is not True:
                    continue
                path = folder / (name + '.png')
                with suppress(FileNotFoundError):
                    info = path.lstat()
                    result[name] = _safe(path) and stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and 0 < info.st_size <= FRAME
        return self._age(result, updated)

    @staticmethod
    def _age(result, updated):
        # A process crash can leave a pending/importing receipt on disk indefinitely.
        # Never infer a successful import, rejection or permission to dispatch again.
        if result['state'] in ('pending', 'importing') and time.time() - updated >= DECISION_TIMEOUT:
            result.update(state='unknown', message='Editor confirmation overdue. Check this transfer in Unreal before sending again.')
        return result

    @staticmethod
    def _request_cancel(folder):
        if (folder / 'approved.flag').exists():
            return False
        with suppress(FileExistsError):
            _create(folder / 'cancel.flag', b'cancel')
        return not (folder / 'approved.flag').exists()

    def watching(self):
        return bool(self.pending)

    def recheck_pending(self):
        # Closing the phone or losing its pairing cannot undo an approved Editor operation.
        # Revoke a pending proposal even when the owner no longer polls the job.
        with self.lock:
            owners = {}
            for uid in tuple(self.pending):
                try:
                    job = self._load(uid)
                    if not job or not job['staged'] or job['state'] not in ('pending', 'unknown'):
                        self.pending.discard(uid)
                        continue
                    folder = self._folder(uid)
                    if ((folder / 'approved.flag').exists() or (folder / 'cancel.flag').exists()
                            or self._receipt(job)['state'] not in ('pending', 'unknown')):
                        self.pending.discard(uid)
                        continue
                    owner = job['owner']
                    if owner not in owners:
                        try:
                            owners[owner] = self._port(owner)
                        except (ImageError, OSError):
                            owners[owner] = None
                    if owners[owner] != job['port'] or time.time() >= job['expires']:
                        self._request_cancel(folder)
                        self.pending.discard(uid)
                except (ImageError, OSError):
                    # An inaccessible handoff must not defer revocation of another one.
                    continue

    def _purge(self):
        now = time.time()
        live = []
        for uid, in self.db.execute('SELECT id FROM links').fetchall():
            job = self._load(uid)
            if now < job['expires']:
                live.append(job)
                continue
            if job['staged']:
                # Unlink only our owned, fixed artifact names. Never recursively remove arbitrary content.
                try:
                    folder = self._folder(uid)
                    for name in CLEANUP:
                        for suffix in ('', '.tmp'):
                            (folder / (name + suffix)).unlink(missing_ok=True)
                    with suppress(OSError):
                        folder.rmdir()
                except (ImageError, OSError):
                    if (Path(os.environ.get('LOCALAPPDATA', '')) / 'NexusLink' / 'Jobs' / uid).exists():
                        live.append(job)
                        continue
            with self.db:
                self.db.execute('DELETE FROM parts WHERE id=?', (uid,))
                self.db.execute('DELETE FROM links WHERE id=?', (uid,))
                self.pending.discard(uid)
        return live

    def expire(self):
        with self.lock:
            self._purge()

    def _previous(self, owner, plan):
        job = self._load(plan['id'])
        if job:
            require(job['owner'] == owner and job['plan'] == plan and job['expires'] > time.time(),
                    'This job ID is already reserved.', 409, 'UNREAL_JOB_CONFLICT')
            return self._receipt(job)

    def create(self, owner, plan):
        _validate_plan(plan)
        port = self._port(owner)
        with self.lock:
            existing = self._previous(owner, plan)
            if existing:
                return existing
        with self._editor(port) as editor:
            _check_editor(editor.status(), plan)
        with self.lock, self.db:
            self._port(owner, port)
            existing = self._previous(owner, plan)
            if existing:
                return existing
            live = self._purge()
            require(len(live) < 64 and sum(row['plan']['bytes'] for row in live) + plan['bytes'] <= 512 * MIB,
                    'The 24-hour Nexus Link workspace is full.', 429, 'UNREAL_QUEUE_FULL')
            job = dict(owner=owner, plan=plan, port=port, offset=0, state='uploading',
                       message='Ready for the model.', staged=False, expires=time.time() + RETAIN)
            self._store(job)
            return self._receipt(job)

    def chunk(self, owner, uid, body):
        require(set(body) == {'offset', 'data'} and type(body['offset']) is int and body['offset'] >= 0
                and isinstance(body['data'], str) and 0 < len(body['data']) <= (CHUNK + 2) // 3 * 4,
                'Invalid upload chunk.')
        pos, encoded = body['offset'], body['data']
        try:
            data = base64.b64decode(encoded, validate=True)
        except ValueError:
            raise ImageError('Invalid base64 upload chunk.') from None
        require(0 < len(data) <= CHUNK and base64.b64encode(data).decode() == encoded, 'Invalid upload chunk.')
        with self.lock, self.db:
            job = self._load(uid, owner)
            self._port(owner, job['port'])
            require(job['state'] == 'uploading' and pos <= job['offset']
                    and pos + len(data) <= job['plan']['bytes'], 'Check the current upload offset.', 409)
            marker = f'link:{uid}:{pos}'
            if pos < job['offset']:
                previous = self.db.execute('SELECT data FROM parts WHERE id=? AND pos=?', (uid, pos)).fetchone()
                require(previous and self.cipher.decrypt(marker, previous[0]) == encoded, 'Upload chunk conflict.', 409)
                return self._receipt(job)
            require(self.db.execute('SELECT count(*) FROM parts WHERE id=?', (uid,)).fetchone()[0] < 4096,
                    'Use larger upload chunks.', 413)
            self.db.execute('INSERT INTO parts VALUES (?,?,?)', (uid, pos, self.cipher.encrypt(marker, encoded)))
            job.update(offset=pos + len(data), message='Uploading to the paired PC.')
            self._store(job)
            return self._receipt(job)

    def _model(self, plan):
        uid, source = plan['id'], bytearray()
        for pos, encrypted in self.db.execute('SELECT pos,data FROM parts WHERE id=? ORDER BY pos', (uid,)):
            require(pos == len(source) and pos < LIMIT, 'Missing upload chunk.', 409)
            source.extend(base64.b64decode(self.cipher.decrypt(f'link:{uid}:{pos}', encrypted), validate=True))
        require(len(source) == plan['bytes'] and hashlib.sha256(source).hexdigest() == plan['sha256'],
                'GLB verification failed. Review the original model.', 409, 'UNREAL_DIGEST_MISMATCH')
        model = bytes(source)
        info = validate_glb(model)
        doc = parse(model[20:20 + int.from_bytes(model[12:16], 'little')])
        require(not doc.get('animations') and not doc.get('skins')
                and not any(p.get('targets') for m in doc['meshes'] for p in m['primitives'])
                and max(info['triangles'], info['vertices']) <= 500000,
                'Send a static GLB with at most 500,000 triangles and 500,000 vertices.')
        return model

    def submit(self, owner, uid):
        port = self._port(owner)
        with self._editor(port) as editor:
            return self._submit(owner, uid, port, editor)

    def _submit(self, owner, uid, port, editor):
        with self.lock:
            job = self._load(uid, owner)
            require(job['port'] == port, 'The selected editor changed. Start a new job.', 409)
            if job['state'] != 'uploading':
                return self._receipt(job)
            require(job['offset'] == job['plan']['bytes'], 'Finish the upload before sending.', 409)
            model = self._model(job['plan'])
        _check_editor(editor.status(), job['plan'])
        with self.lock:
            job = self._load(uid, owner)
            self._port(owner, port)
            if job['state'] != 'uploading':
                return self._receipt(job)
            folder = self._folder(uid, create=True)
            # A crash after this commit must never resend the editor mutation.
            job.update(staged=True, submitted=time.time(), state='unknown', message='Check this job in the editor before continuing.')
            with self.db:
                self._store(job, clear=True)
            try:
                _create(folder / 'source.glb', model)
                _create(folder / 'request.json', json.dumps(job['plan'], ensure_ascii=True).encode())
                self._port(owner, port)
            except (OSError, ImageError):
                job.update(state='failed', message='Studio handoff failed. Check PC access and available space.')
                with self.db:
                    self._store(job)
                raise
        try:
            accepted = editor.submit(uid, job['plan']['session'])
        except ProbeError:
            accepted = None
        with self.lock, self.db:
            job = self._load(uid, owner)
            if accepted is True:
                job.update(state='pending', message='Review this request in Unreal Editor.')
            elif accepted is False:
                job.update(state='failed', message='Editor declined the request. Check the selected project.')
            self._store(job)
            self._port(owner, port)
            return self._receipt(job)

    def read(self, owner, uid, action=None):
        with self.lock, self.db:
            job = self._load(uid, owner)
            if action in ('before', 'after'):
                self._port(owner)
                try:
                    return self._frame(job, action)
                except FileNotFoundError:
                    raise ImageError('The requested frame is unavailable.', 404) from None
            result = self._receipt(job)
            if action != 'cancel':
                return result
            if result['state'] == 'uploading':
                job.update(state='cancelled', message='Upload cancelled.')
                self._store(job, clear=True)
                return self._receipt(job)
            if result['state'] in ('pending', 'unknown'):
                folder = self._folder(uid)
                require(self._request_cancel(folder), 'Already approved. Check the editor.', 409)
                result['message'] = 'Cancellation requested. Awaiting editor confirmation.'
            return result
