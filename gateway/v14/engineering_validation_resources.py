"""Physical validation ownership survives a returned stage and worker restart.

The validator owns container removal. Pause may only observe absence after the
original producer recorded that it returned; a lost dispatch receipt is not an
absence proof and never authorizes another validation attempt.
"""
from contextlib import contextmanager
from contextvars import ContextVar
import json
import re
import subprocess
import tempfile
import uuid

from v14.execution_binding import ExecutionBindingError, canonical, fingerprint
from v14.workspace_resources import WorkspaceCapacityError

_owner = ContextVar('engineering_validation_resource_owner', default=None)


@contextmanager
def owner_scope(store, job):
    token = _owner.set(ValidationResourceOwner(store, job))
    try:
        yield
    finally:
        _owner.reset(token)


def current_owner():
    return _owner.get()


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_validation_resources ('
               'id TEXT PRIMARY KEY, job_id TEXT NOT NULL, principal TEXT NOT NULL, '
               'state TEXT NOT NULL, payload TEXT NOT NULL)')
    db.execute('CREATE INDEX IF NOT EXISTS engineering_validation_resources_job '
               'ON engineering_validation_resources(job_id,state)')
    db.execute("INSERT INTO gateway_installation VALUES('engineering_validation_resources_schema','1') ON CONFLICT(key) DO NOTHING")


def identity(resource_id, name):
    if not isinstance(resource_id, str) or re.fullmatch('[a-f0-9]{32}', resource_id) is None or name != 'gpt-validation-' + resource_id:
        raise ValueError('Validation needs its original generated container identity.')


def scope(job):
    return fingerprint([job['principal'], job['request'], job.get('execution_binding'), job['deadline']])


def pending(db, job):
    return db.execute("SELECT 1 FROM engineering_validation_resources WHERE job_id=? AND state!='RETIRED' LIMIT 1", (job['id'],)).fetchone() is not None


def legacy_unconfirmed(job):
    """Older reports without a physical identity cannot be upgraded into proof."""
    report = job.get('data', {}).get('local_validation') or {}
    return (report.get('resource_admission') or {}).get('reason_code') == 'VALIDATION_CLEANUP_UNCONFIRMED'


def report_resources(job):
    report = job.get('data', {}).get('local_validation') or {}
    resources = (report.get('resource_admission') or {}).get('resource_ids', [])
    if not isinstance(resources, list) or len(resources) > 40 or any(not isinstance(value, str) or re.fullmatch('[a-f0-9]{32}', value) is None for value in resources):
        return None
    return set(resources)


def blocked(db, job):
    if pending(db, job):
        return True
    if legacy_unconfirmed(job):
        # A matching journal must prove the exact validation source was retired.
        # Merely finding a later successful run would erase the original unknown.
        report = job['data']['local_validation']
        resources = (report.get('resource_admission') or {}).get('resource_ids')
        if not isinstance(resources, list) or not resources:
            return True
        for resource_id in resources:
            row = db.execute('SELECT principal,state,payload FROM engineering_validation_resources WHERE id=? AND job_id=?',
                             (resource_id, job['id'])).fetchone()
            if row is None or row[0] != job['principal'] or row[1] != 'RETIRED':
                return True
            value = json.loads(row[2])
            if value.get('source_sha') != report.get('source_sha'):
                return True
    return False


class ValidationResourceOwner:
    def __init__(self, store, job, *, attempt=None):
        self.store = store
        self.claim = {key: job.get(key) for key in ('id', 'principal', 'state', 'revision', '_execution_lease', '_owner_epoch')}
        self.task_scope = scope(job)
        self.head = job.get('data', {}).get('head_sha')
        self.attempt = attempt or uuid.uuid4().hex
        self.protected_resources = report_resources(job)

    def __deepcopy__(self, memo):
        return self

    def for_validation(self, job):
        # Parallel approved commands share this attempt, while a second suite
        # cannot overlap an unresolved earlier suite from the same worker.
        result = object.__new__(ValidationResourceOwner)
        result.store, result.claim, result.task_scope = self.store, self.claim, self.task_scope
        result.head, result.attempt = job.get('data', {}).get('head_sha'), uuid.uuid4().hex
        result.protected_resources = report_resources(job)
        return result

    def resource_ids(self):
        return self.store.read(lambda db: [row[0] for row in db.execute(
            "SELECT id FROM engineering_validation_resources WHERE job_id=? AND json_extract(payload,'$.attempt')=? ORDER BY rowid",
            (self.claim['id'], self.attempt))])

    def container_started(self, resource_id, name):
        identity(resource_id, name)
        def record(db):
            job = self.claim
            row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?',
                             (job['id'], job['principal'])).fetchone()
            epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
            current = self.store.decode(row, db) if row else None
            if (not row or tuple(row[1:]) != (job['state'], job['revision'], job['_execution_lease']) or row[3] is None
                    or not epoch or epoch[0] != job['_owner_epoch'] or scope(current) != self.task_scope):
                raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'Validation ownership changed before physical dispatch.')
            unresolved = db.execute("SELECT state,payload FROM engineering_validation_resources WHERE job_id=? AND state!='RETIRED'", (job['id'],)).fetchall()
            if any(state != 'DISPATCH_PENDING' or json.loads(payload).get('attempt') != self.attempt for state, payload in unresolved):
                raise WorkspaceCapacityError('PRIOR_VALIDATION_OUTCOME_UNCONFIRMED')
            if len(unresolved) >= 40:
                raise WorkspaceCapacityError('VALIDATION_RESOURCE_JOURNAL_FULL', retryable=False)
            retained = report_resources(current)
            if retained is not None and self.protected_resources is not None:
                protected = sorted(retained | self.protected_resources)
                # A current report may still cite an older cleanup proof after
                # many exploratory suites. Pruning it must not recreate doubt.
                db.execute("DELETE FROM engineering_validation_resources WHERE job_id=? AND state='RETIRED' AND rowid NOT IN "
                           "(SELECT rowid FROM engineering_validation_resources WHERE job_id=? ORDER BY rowid DESC LIMIT 128)" +
                           (' AND id NOT IN (' + ','.join('?' for _ in protected) + ')' if protected else ''),
                           (job['id'], job['id'], *protected))
            value = dict(schema='gateway.validation-resource.v1', resource_id=resource_id, name=name,
                         job_id=job['id'], principal=job['principal'], attempt=self.attempt,
                         scope_sha256=self.task_scope, owner_epoch=job['_owner_epoch'], revision=job['revision'],
                         source_sha=self.head, producer_returned=False, registered_at=self.store.now())
            db.execute('INSERT INTO engineering_validation_resources VALUES(?,?,?,?,?)',
                       (resource_id, job['id'], job['principal'], 'DISPATCH_PENDING', canonical(value)))
        self.store.tx(record)

    def container_finished(self, resource_id, name, *, retired, dispatched):
        identity(resource_id, name)
        if type(retired) is not bool or type(dispatched) is not bool or not dispatched and not retired:
            raise ValueError('Validation needs an observed physical retirement result.')
        def record(db):
            row = db.execute('SELECT state,payload FROM engineering_validation_resources WHERE id=? AND job_id=? AND principal=?',
                             (resource_id, self.claim['id'], self.claim['principal'])).fetchone()
            value = json.loads(row[1]) if row else {}
            if (not row or value.get('attempt') != self.attempt or value.get('name') != name
                    or value.get('scope_sha256') != self.task_scope or value.get('owner_epoch') != self.claim['_owner_epoch']):
                raise ValueError('The original validation resource owner is unavailable.')
            if value.get('producer_returned') and value.get('dispatched') != dispatched:
                raise ValueError('The physical validation dispatch observation changed.')
            if row[0] == 'RETIRED':
                return  # A duplicate finish never revives an already retired resource.
            value.update(producer_returned=True, dispatched=dispatched, finished_at=self.store.now(),
                         retirement_verified=retired, retirement_source='ORIGINAL_PRODUCER' if retired else None)
            db.execute('UPDATE engineering_validation_resources SET state=?,payload=? WHERE id=?',
                       ('RETIRED' if retired else 'CLEANUP_PENDING', canonical(value), resource_id))
        # The original physical producer may retire after cancellation or lease
        # expiry. Its exact receipt is evidence, never a new dispatch authority.
        self.store.tx(record)


def container_absent(name, resource_id):
    """One bounded, read-only inventory; it never removes or starts a container."""
    identity(resource_id, name)
    from v14.validation_host import command, environment
    try:
        with tempfile.TemporaryDirectory(prefix='validation-observation-') as root:
            with command(['docker', 'ps', '-aq', '--no-trunc', '--filter', 'name=^/' + name + '$']) as approved:
                result = subprocess.run(approved, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                        stderr=subprocess.DEVNULL, timeout=10, check=False, env=environment(root))
        return result.returncode == 0 and len(result.stdout) <= 4096 and result.stdout.strip() == b''
    except (OSError, ValueError, subprocess.SubprocessError):
        return False


def observe(store, job):
    row = store.read(lambda db: db.execute("SELECT id,principal,payload FROM engineering_validation_resources WHERE job_id=? "
                                          "AND state='CLEANUP_PENDING' ORDER BY rowid LIMIT 1", (job['id'],)).fetchone())
    if row is None:
        return False
    value = json.loads(row[2])
    if (row[1] != job['principal'] or value.get('job_id') != job['id'] or value.get('principal') != job['principal']
            or value.get('schema') != 'gateway.validation-resource.v1' or value.get('resource_id') != row[0]
            or value.get('producer_returned') is not True or value.get('dispatched') is not True):
        raise ValueError('The original validation retirement receipt is unavailable.')
    if not container_absent(value.get('name'), row[0]):
        return False
    def retain(db):
        current = db.execute('SELECT state,payload FROM engineering_validation_resources WHERE id=? AND job_id=? AND principal=?',
                             (row[0], job['id'], job['principal'])).fetchone()
        if current is None or tuple(current) != ('CLEANUP_PENDING', row[2]):
            return False
        value.update(retirement_verified=True, retirement_source='EXACT_CONTAINER_ABSENCE', observed_at=store.now())
        db.execute("UPDATE engineering_validation_resources SET state='RETIRED',payload=? WHERE id=?", (canonical(value), row[0]))
        return True
    return store.tx(retain)
