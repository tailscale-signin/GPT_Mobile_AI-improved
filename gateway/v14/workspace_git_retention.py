"""Original-host ownership and explicit terminal deletion of native Git trees.

The journal is written before directory creation and before each physical Git
process. Only the original returning producer can retire it. A filesystem lock
after a Gateway crash is not proof that an orphaned process has stopped.
"""
from contextvars import ContextVar
import json
import os
from pathlib import Path
import re
import shutil
import stat
import uuid

from desktop.repository_validation import mirror_path
from v14.execution_binding import ExecutionBindingError, canonical, fingerprint

_owner = ContextVar('native_workspace_physical_owner', default=None)
SETTLED = {'PREPARED', 'CONFLICTED', 'AWAITING_CONTINUE', 'COMPLETED', 'ABORTED'}
_GIT_OBJECT = re.compile(r'(?:[0-9a-f]{2}/[0-9a-f]{38}|pack/pack-[0-9a-f]{40}\.(?:pack|idx|rev))')


def current_owner():
    return _owner.get()


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_native_workspaces ('
               'job_id TEXT NOT NULL, operation_id TEXT NOT NULL, payload TEXT NOT NULL, '
               'PRIMARY KEY(job_id,operation_id))')


def root_path(mirror, job, identity):
    return mirror.parent / '.gateway-native-work' / fingerprint([job['principal'], job['id'], identity])


def file_identity(path):
    value = path.lstat()
    if (not value.st_ino or not stat.S_ISDIR(value.st_mode) or stat.S_ISLNK(value.st_mode)
            or getattr(value, 'st_file_attributes', 0) & getattr(stat, 'FILE_ATTRIBUTE_REPARSE_POINT', 0)):
        raise ValueError('The original native workspace directory is unavailable')
    return [value.st_dev, value.st_ino]


def binding(job, source):
    return fingerprint([job['principal'], job['id'], job['request'].get('execution_binding_id'),
                        job['request']['repository'], job['request']['branch'], source])


def require_claim(db, job):
    row = db.execute('SELECT state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?',
                     (job['id'], job['principal'])).fetchone()
    epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
    if (not row or tuple(row) != (job['state'], job['revision'], job.get('_execution_lease')) or row[2] is None
            or not epoch or epoch[0] != job.get('_owner_epoch')):
        raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'The native workspace physical owner changed.')


class NativeWorkspaceOwner:
    def __init__(self, store, job, identity, mirror, policy_sha, *, legacy=False):
        self.store, self.identity = store, identity
        self.job = {key: job.get(key) for key in ('id', 'principal', 'state', 'revision', '_execution_lease', '_owner_epoch')}
        mirror = mirror_path(str(mirror))
        self.location = dict(schema='gateway.native-workspace.v1', mirror=str(mirror),
                             parent_identity=file_identity(mirror.parent),
                             root_name=root_path(mirror, job, identity).name,
                             binding=binding(job, job['data']['head_sha']), source_sha=job['data']['head_sha'],
                             principal=job['principal'], policy_sha256=policy_sha)
        self.legacy, self.call = legacy, uuid.uuid4().hex

    def __enter__(self):
        def register(db):
            require_claim(db, self.job)
            schema(db)
            old = db.execute('SELECT payload FROM engineering_native_workspaces WHERE job_id=? AND operation_id=?',
                             (self.job['id'], self.identity)).fetchone()
            value = json.loads(old[0]) if old else {}
            if old and (any(value.get(key) != item for key, item in self.location.items())
                        or value.get('state') != 'RETIRED' or value.get('process_state') != 'RETIRED'):
                raise ValueError('The original native workspace physical owner or location is unconfirmed')
            if not old and self.legacy:
                raise ValueError('The retained native workspace has no original physical ownership journal')
            if not old and db.execute('SELECT COUNT(*) FROM engineering_native_workspaces WHERE job_id=?',
                                       (self.job['id'],)).fetchone()[0] >= 8:
                raise ValueError('Start at most eight retained native Git operations per job')
            value.update(self.location, state='ACTIVE', call_id=self.call,
                         owner_epoch=self.job['_owner_epoch'], revision=self.job['revision'],
                         lease_sha256=fingerprint(self.job['_execution_lease']),
                         process_state='RETIRED', process_id=None)
            db.execute('INSERT INTO engineering_native_workspaces VALUES(?,?,?) '
                       'ON CONFLICT(job_id,operation_id) DO UPDATE SET payload=excluded.payload',
                       (self.job['id'], self.identity, canonical(value)))
        self.store.tx(register)
        self.token = _owner.set(self)
        return self

    def update(self, change):
        def write(db):
            row = db.execute('SELECT payload FROM engineering_native_workspaces WHERE job_id=? AND operation_id=?',
                             (self.job['id'], self.identity)).fetchone()
            value = json.loads(row[0]) if row else {}
            if (value.get('call_id') != self.call or value.get('binding') != self.location['binding']
                    or value.get('owner_epoch') != self.job['_owner_epoch'] or value.get('revision') != self.job['revision']
                    or value.get('lease_sha256') != fingerprint(self.job['_execution_lease'])):
                raise ValueError('The original native workspace producer receipt is unavailable')
            change(db, value)
            db.execute('UPDATE engineering_native_workspaces SET payload=? WHERE job_id=? AND operation_id=?',
                       (canonical(value), self.job['id'], self.identity))
        self.store.tx(write)

    def created(self, root):
        mirror_path(str(root))
        if file_identity(Path(self.location['mirror']).parent) != self.location['parent_identity']:
            raise ValueError('The original native workspace parent directory changed')
        observed = file_identity(root)
        def retain(db, value):
            require_claim(db, self.job)
            if value.get('root_identity') not in (None, observed):
                raise ValueError('The original native workspace directory changed')
            value['root_identity'] = observed
        self.update(retain)

    def process_started(self):
        identity = uuid.uuid4().hex
        def retain(db, value):
            require_claim(db, self.job)
            if value['state'] != 'ACTIVE' or value['process_state'] != 'RETIRED':
                raise ValueError('The original native Git process has not retired')
            value.update(process_state='DISPATCH_PENDING', process_id=identity)
        self.update(retain)
        return identity

    def process_retired(self, identity):
        def retain(db, value):
            if value.get('process_id') != identity:
                raise ValueError('The original native Git process receipt changed')
            value['process_state'] = 'RETIRED'
        # Original physical retirement may arrive after cancellation/lease loss.
        # It never authorizes another dispatch under that expired lease.
        self.update(retain)

    def __exit__(self, *_):
        _owner.reset(self.token)
        def retain(db, value):
            value['state'] = 'RETIRED' if value['process_state'] == 'RETIRED' else 'UNCONFIRMED'
        self.update(retain)


def cleanup_plan(db, job):
    """Freeze bounded original-host paths; never infer them from current policy."""
    schema(db)
    rows = db.execute('SELECT operation_id,payload FROM engineering_native_workspaces WHERE job_id=? ORDER BY operation_id',
                      (job['id'],)).fetchall()
    records = job.get('data', {}).get('workspace_git_operations', {})
    if not isinstance(records, dict) or len(rows) > 8 or set(records) - {row[0] for row in rows}:
        raise ValueError('Native workspace deletion lacks its original host location journal')
    result = []
    for identity, raw in rows:
        value = json.loads(raw)
        source = value.get('source_sha')
        if (value.get('schema') != 'gateway.native-workspace.v1' or value.get('principal') != job['principal']
                or value.get('binding') != binding(job, source) or value.get('state') != 'RETIRED'
                or value.get('process_state') != 'RETIRED'):
            raise ValueError('Reconcile the original native workspace physical owner before deletion')
        record = records.get(identity)
        if record and (record.get('binding') != value['binding'] or record.get('policy_sha256') != value['policy_sha256']
                       or record.get('source_sha') != source or record.get('state') not in SETTLED):
            raise ValueError('Reconcile the original native Git operation before deletion')
        mirror = mirror_path(value.get('mirror'))
        root = root_path(mirror, job, identity)
        if root.name != value.get('root_name'):
            raise ValueError('The original native workspace deletion identity changed')
        result.append(dict(operation_id=identity, root=str(root), parent=str(mirror.parent),
                           parent_identity=value['parent_identity'], root_identity=value.get('root_identity'),
                           ownership_sha256=fingerprint(value)))
    return result


def _remove_windows_readonly_object(root, identity, target):
    """Delete a proven private Git object through one non-following Win32 handle.

    Git index-pack and merge create read-only object files. The terminal journal
    and workspace locks already belong to the caller. Pin every directory name
    before inspecting the next child, then mark that same exclusive regular-file
    handle for deletion while preserving its attributes. No path chmod, ACL
    change, hard-link metadata mutation or repository-selected cleanup command.
    """
    import ctypes as c
    target = Path(target)
    relative = target.relative_to(root)
    if (os.name != 'nt' or relative.parts[:3] != ('checkout', '.git', 'objects')
            or not _GIT_OBJECT.fullmatch('/'.join(relative.parts[3:]))
            or file_identity(root) != identity):
        raise ValueError('Read-only cleanup is limited to the original private Git object store')
    before = target.lstat()
    if (not stat.S_ISREG(before.st_mode) or not before.st_ino or before.st_nlink != 1
            or getattr(before, 'st_file_attributes', 0) & 0x400):
        raise ValueError('Read-only cleanup requires one original regular Git object')

    class Information(c.Structure):
        _fields_ = [('attributes', c.c_uint32), ('times', c.c_uint32 * 6),
                    ('volume', c.c_uint32), ('size_high', c.c_uint32), ('size_low', c.c_uint32),
                    ('links', c.c_uint32), ('index_high', c.c_uint32), ('index_low', c.c_uint32)]
    class Identity(c.Structure):
        _fields_ = [('volume', c.c_uint64), ('file_id', c.c_ubyte * 16)]

    kernel = c.WinDLL('kernel32', use_last_error=True)
    kernel.CreateFileW.argtypes = [c.c_wchar_p, c.c_uint32, c.c_uint32, c.c_void_p,
                                  c.c_uint32, c.c_uint32, c.c_void_p]
    kernel.CreateFileW.restype = c.c_void_p
    kernel.GetFileInformationByHandle.argtypes = [c.c_void_p, c.POINTER(Information)]
    kernel.GetFileInformationByHandle.restype = c.c_int
    kernel.GetFileInformationByHandleEx.argtypes = [c.c_void_p, c.c_int, c.c_void_p, c.c_uint32]
    kernel.GetFileInformationByHandleEx.restype = c.c_int
    kernel.GetFileType.argtypes = [c.c_void_p]
    kernel.GetFileType.restype = c.c_uint32
    kernel.SetFileInformationByHandle.argtypes = [c.c_void_p, c.c_int, c.c_void_p, c.c_uint32]
    kernel.SetFileInformationByHandle.restype = c.c_int
    kernel.CloseHandle.argtypes = [c.c_void_p]
    kernel.CloseHandle.restype = c.c_int
    handles = []

    def opened(path, *, directory):
        # FILE_READ_ATTRIBUTES; files additionally need DELETE, never
        # WRITE_ATTRIBUTES. Exclude FILE_SHARE_DELETE to pin the opened names.
        access = 0x80 if directory else 0x80 | 0x10000
        flags = 0x00200000 | (0x02000000 if directory else 0)  # OPEN_REPARSE_POINT / BACKUP_SEMANTICS
        handle = kernel.CreateFileW(str(path), access, 3 if directory else 0, None, 3, flags, None)
        if handle in (None, c.c_void_p(-1).value):
            raise c.WinError(c.get_last_error())
        handles.append(handle)
        info = Information()
        if not kernel.GetFileInformationByHandle(handle, c.byref(info)) or kernel.GetFileType(handle) != 1:
            raise OSError('The native Git cleanup handle could not be verified')
        if info.attributes & 0x400 or bool(info.attributes & 0x10) != directory:
            raise ValueError('Read-only cleanup cannot follow a reparse point or changed file kind')
        native = Identity()
        if not kernel.GetFileInformationByHandleEx(handle, 18, c.byref(native), c.sizeof(native)):
            raise OSError('The native Git cleanup file identity is unavailable')
        # CPython 3.12+ maps this volume/128-bit FileId to st_dev/st_ino.
        # Refuse unavailable identities, rather than truncating or reopening an
        # exclusively held file by path to obtain another stat result.
        observed = [native.volume, int.from_bytes(native.file_id, 'little')]
        if not observed[1]:
            raise ValueError('The native Git cleanup file identity is unavailable')
        return handle, info, observed

    try:
        # Ancestors outside the owned root receive read-only handles only; no
        # attributes outside the verified Git object are ever modified.
        for directory in reversed(target.parents):
            observed = file_identity(directory)
            _, _, pinned = opened(directory, directory=True)
            if pinned != observed or directory == root and pinned != identity:
                raise ValueError('A native Git cleanup ancestor changed while opening')
        handle, info, pinned = opened(target, directory=False)
        if (pinned != [before.st_dev, before.st_ino] or info.links != 1 or not info.attributes & 0x1):
            raise ValueError('Only an unchanged unshared read-only Git object may be repaired')
        # FileDispositionInfoEx: DELETE | IGNORE_READONLY_ATTRIBUTE. Clearing
        # READONLY would mutate any link created concurrently through an
        # attribute-only handle, which Windows sharing modes do not exclude.
        # Requires Windows 10 1809+ and filesystem support. Unsupported
        # capabilities remain failed cleanup; never fall back to changing
        # permissions or using POSIX deletion semantics.
        disposition = c.c_uint32(0x11)
        if not kernel.SetFileInformationByHandle(handle, 21, c.byref(disposition), c.sizeof(disposition)):
            raise c.WinError(c.get_last_error())
    finally:
        # Retire the owned file handle before releasing ancestor pins. Another
        # metadata handle may delay deletion; rmtree and the final absence
        # check still require actual physical cleanup before a success receipt.
        close_failed = False
        for handle in reversed(handles):
            close_failed = not kernel.CloseHandle(handle) or close_failed
        if close_failed:
            raise OSError('The native Git cleanup handle did not retire')


def _readonly_object_failure(root, identity, function, path, error_info):
    error = error_info[1]
    if (function not in {os.unlink, os.remove} or not isinstance(error, PermissionError)
            or getattr(error, 'winerror', None) != 5):
        raise error
    _remove_windows_readonly_object(root, identity, path)


def remove_workspaces(plan):
    """Remove only exact captured roots, after every root passes its safety fence.

    Caller holds the terminal-task database fence. No active/uncertain callable
    can be admitted while this executes; acquiring the OS lock is an additional
    check, never a substitute for the original producer's retirement receipt.
    """
    from contextlib import ExitStack
    from v14.workspace_git import _locked
    with ExitStack() as locks:
        present = []
        for item in plan:
            root, parent = Path(item['root']), Path(item['parent'])
            mirror_path(str(root))
            if file_identity(parent) != item['parent_identity']:
                raise ValueError('The original native workspace parent directory changed')
            if not root.exists():
                continue
            if item['root_identity'] is None or file_identity(root) != item['root_identity']:
                raise ValueError('The original native workspace directory changed')
            mirror_path(str(root / '.gateway-v14.lock'))
            locks.enter_context(_locked(root))
            present.append((root, item['root_identity']))
        # Keep every lock until all payloads are gone. rmtree unlinks symlinks
        # inside a checkout; it does not traverse their external targets.
        for root, identity in present:
            mirror_path(str(root))
            if file_identity(root) != identity:
                raise ValueError('The original native workspace directory changed')
            for child in root.iterdir():
                if child.name == '.gateway-v14.lock':
                    continue
                if child.is_symlink():
                    child.unlink()
                elif child.is_dir():
                    shutil.rmtree(child, onerror=lambda function, path, error:
                                  _readonly_object_failure(root, identity, function, path, error))
                else:
                    child.unlink()
    # Windows cannot unlink an open lock file. The terminal database fence and
    # retired callable journal remain held after closing those physical locks.
    for root, identity in present:
        mirror_path(str(root))
        if file_identity(root) != identity:
            raise ValueError('The original native workspace directory changed')
        (root / '.gateway-v14.lock').unlink(missing_ok=True)
        root.rmdir()
    if any(os.path.lexists(item['root']) for item in plan):
        raise ValueError('A retained native workspace is still present')
    return dict(state='COMPLETE', registered_workspaces=len(plan), absent_workspaces=len(plan),
                original_host_paths_only=True, storage_media_erasure_guaranteed=False)
