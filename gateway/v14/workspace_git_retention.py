"""Original-host ownership and explicit terminal deletion of native Git trees.

The journal is written before directory creation and before each physical Git
process. Only the original returning producer can retire it. A filesystem lock
after a Gateway crash is not proof that an orphaned process has stopped.
"""
from contextvars import ContextVar
import json
import os
from pathlib import Path
import shutil
import stat
import uuid

from desktop.repository_validation import mirror_path
from v14.execution_binding import ExecutionBindingError, canonical, fingerprint

_owner = ContextVar('native_workspace_physical_owner', default=None)
SETTLED = {'PREPARED', 'CONFLICTED', 'AWAITING_CONTINUE', 'COMPLETED', 'ABORTED'}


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
                    shutil.rmtree(child)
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
