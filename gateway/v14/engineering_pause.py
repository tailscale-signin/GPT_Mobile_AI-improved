"""Durable user intent to park an existing task at an observed safe boundary.

The control journal deliberately does not replace an active worker's revision,
lease or phase. Physical operations keep their original outcome receipts.
"""
import json
import re
from copy import deepcopy

from v14.execution_binding import ExecutionBindingError, canonical, fingerprint
from v14.engineering_scope import accepted_scope

ACTIVE = {'REQUESTED', 'PAUSED'}
TERMINAL = {'COMPLETED', 'CANCELLED', 'FAILED', 'CANCELLING'}
QUIESCENT_AGENT_STATES = {'COMPLETED', 'FAILED', 'CANCELLED'}
SCHEMA = 'gateway.engineering-pause.v1'


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_pause_controls ('
               'job_id TEXT NOT NULL, pause_id TEXT PRIMARY KEY, request_revision INTEGER NOT NULL, '
               'status TEXT NOT NULL, payload TEXT NOT NULL)')
    db.execute('CREATE INDEX IF NOT EXISTS engineering_pauses_by_job ON engineering_pause_controls(job_id)')
    db.execute("INSERT INTO gateway_installation VALUES('engineering_pause_schema','1') "
               'ON CONFLICT(key) DO NOTHING')
    from v14.engineering_validation_resources import schema as validation_resources_schema
    validation_resources_schema(db)


def latest(db, job_id):
    row = db.execute('SELECT payload FROM engineering_pause_controls WHERE job_id=? '
                     'ORDER BY rowid DESC LIMIT 1', (job_id,)).fetchone()
    return json.loads(row[0]) if row else None


def save(db, value):
    db.execute('INSERT INTO engineering_pause_controls VALUES(?,?,?,?,?) '
               'ON CONFLICT(pause_id) DO UPDATE SET status=excluded.status,payload=excluded.payload',
               (value['job_id'], value['pause_id'], value['request_revision'], value['status'], canonical(value)))


def scope(job):
    return fingerprint([job['principal'], job['request'], job.get('execution_binding'), job['deadline']])


def active(job):
    return (job.get('_pause') or {}).get('status') in ACTIVE and job['state'] not in TERMINAL


def public(job):
    value = job.get('_pause')
    if not value:
        return None
    status = 'SUPERSEDED' if job['state'] in TERMINAL else value['status']
    return dict({key: value.get(key) for key in (
        'pause_id', 'request_revision', 'requested_at', 'confirmed_revision', 'confirmed_at',
        'resumed_revision', 'resumed_at', 'phase', 'head_sha', 'reason')},
        schema=SCHEMA, status=status, job_id=job['id'], request_id=job['request']['request_id'],
        repository=job['request']['repository'], branch=job['request']['branch'],
        task_scope=accepted_scope(job['request']), checkpoint_revision=job['revision'])


def _exists(db, table):
    return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)).fetchone() is not None


def _reconciled(job, operation):
    proofs = job['data'].get('mutation_reconciliations')
    if not isinstance(operation, dict) or not isinstance(proofs, list):
        return False
    for proof in proofs:
        if (isinstance(proof, dict) and proof.get('schema') == 'gateway.mutation-reconciliation.v2'
                and proof.get('job_id') == job['id']
                and proof.get('operation_id') == operation.get('operation_id')
                and proof.get('operation_revision') == operation.get('revision')
                and proof.get('binding_sha256') == fingerprint(operation.get('binding_id'))
                and proof.get('request_ref_sha256') == fingerprint(operation.get('request_ref'))
                and proof.get('remote_state_verified') is True
                and proof.get('original_dispatch_observed') is True
                and proof.get('replay_performed') is False):
            return True
    return False


def quiescence(db, job, value):
    """Closed reasons, based on durable owners rather than optimistic job labels."""
    if job['data'].get('pause_unconfirmed_mutation') is not None or db.execute(
            "SELECT 1 FROM engineering_receipts WHERE job_id=? AND revision=? AND status='DISPATCHING' LIMIT 1",
            (job['id'], job['revision'])).fetchone():
        return 'EXTERNAL_OUTCOME_UNCONFIRMED'
    blocker = job['data'].get('blocked_reason') or {}
    if (blocker.get('requires_reconciliation') is True
            and job['data'].get('pause_resolved_blocker_sha256') != fingerprint(blocker)):
        return 'EXTERNAL_OUTCOME_UNCONFIRMED'
    if _exists(db, 'engineering_operations'):
        for row in db.execute("SELECT payload FROM engineering_operations WHERE job_id=? AND state IN ('DISPATCHED','UNKNOWN_OUTCOME')", (job['id'],)):
            try:
                reconciled = _reconciled(job, json.loads(row[0]))
            except (ValueError, TypeError):
                reconciled = False
            if not reconciled:
                return 'EXTERNAL_OUTCOME_UNCONFIRMED'
    if _exists(db, 'engineering_agent_operations') and db.execute(
            "SELECT 1 FROM engineering_agent_operations WHERE job_id=? AND state IN ('DISPATCHED','OUTCOME_UNKNOWN') LIMIT 1", (job['id'],)).fetchone():
        return 'AGENT_OPERATION_UNCONFIRMED'
    if _exists(db, 'engineering_agent_runs'):
        for row in db.execute('SELECT payload FROM engineering_agent_runs WHERE job_id=?', (job['id'],)):
            try:
                run = json.loads(row[0])
            except (ValueError, TypeError):
                return 'AGENT_OPERATION_UNCONFIRMED'
            if not isinstance(run, dict) or not isinstance(run.get('state'), str):
                return 'AGENT_OPERATION_UNCONFIRMED'
            if run['state'] not in QUIESCENT_AGENT_STATES and not (
                    run['state'] in {'PREPARED', 'START_FAILED'} and run.get('operation_state') in {'PREPARED', 'NOT_DISPATCHED'}):
                return 'DELEGATED_WORK_ACTIVE'
    if db.execute("SELECT 1 FROM engineering_model_attempts WHERE job_id=? AND state IN ('DISPATCHED','UNKNOWN_OUTCOME') LIMIT 1", (job['id'],)).fetchone():
        return 'MODEL_OUTCOME_UNCONFIRMED'
    if db.execute("SELECT 1 FROM engineering_workspace_commands WHERE job_id=? AND status IN ('RUNNING','UNKNOWN') LIMIT 1", (job['id'],)).fetchone():
        return 'WORKSPACE_OUTCOME_UNCONFIRMED'
    if any(value.get('status') == 'DISPATCH_PENDING' for value in (job['data'].get('workspace_integrations') or {}).values()):
        return 'WORKSPACE_OUTCOME_UNCONFIRMED'
    if any(value.get('state') in {'CALL_PENDING', 'RECONCILIATION_REQUIRED'} for value in (job['data'].get('workspace_workers') or {}).values()):
        return 'WORKSPACE_OUTCOME_UNCONFIRMED'
    from v14.engineering_validation_resources import blocked as validation_blocked
    if validation_blocked(db, job):
        return 'VALIDATION_WORK_UNCONFIRMED'
    if job['data'].get('terminal_session') or job['data'].get('terminal_branches'):
        observation = job['data'].get('pause_terminal_observation') or {}
        if observation.get('pause_id') != value['pause_id'] or observation.get('quiescent') is not True:
            return 'TERMINAL_WORK_UNCONFIRMED'
    return None


def checkpoint(db, job, now):
    """Called in the same transaction after the original worker releases its CAS."""
    value = latest(db, job['id'])
    if not value or value['status'] != 'REQUESTED':
        return
    if job['state'] in TERMINAL:
        value.update(status='SUPERSEDED', reason='JOB_FINISHED')
    elif scope(job) != value['scope_sha256']:
        value.update(reason='TASK_SCOPE_CHANGED')
    else:
        reason = quiescence(db, job, value)
        value.update(reason=reason or 'CHECKPOINT_QUIESCENT')
        if reason is None:
            value.update(status='PAUSED', confirmed_at=now, confirmed_revision=job['revision'],
                         phase=job['state'], head_sha=job['data'].get('head_sha'))
    save(db, value)


def request(store, job_id, principal, revision, expected_head, previous_pause_id=None):
    if previous_pause_id is not None and not re.fullmatch(r'pause_[a-f0-9]{32}', str(previous_pause_id)):
        raise ExecutionBindingError('ENGINEERING_PAUSE_CHANGED', 'Refresh the prior pause control before requesting another.')
    def record(db):
        row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (job_id, principal)).fetchone()
        job = store.decode(row)
        if job is None:
            raise ExecutionBindingError('ENGINEERING_PAUSE_UNAVAILABLE', 'The saved task is unavailable.', 404)
        existing = db.execute("SELECT payload FROM engineering_pause_controls WHERE job_id=? AND request_revision=? "
                              "AND COALESCE(json_extract(payload, '$.previous_pause_id'),'')=?", (job_id, revision, previous_pause_id or '')).fetchone()
        if existing:
            original = json.loads(existing[0])
            if original['requested_head_sha'] != expected_head or original['scope_sha256'] != scope(job):
                raise ExecutionBindingError('ENGINEERING_PAUSE_CHANGED', 'Refresh the original pause request before retrying.')
            return job
        if (job['revision'] != revision or job['data'].get('head_sha') != expected_head or job['state'] in TERMINAL or active(job)
                or (job.get('_pause') or {}).get('pause_id') != previous_pause_id):
            raise ExecutionBindingError('ENGINEERING_PAUSE_CHANGED', 'Refresh the exact saved task before requesting pause.')
        value = dict(pause_id='pause_' + fingerprint([job_id, revision, previous_pause_id, scope(job)])[:32], previous_pause_id=previous_pause_id,
                     job_id=job_id, request_revision=revision, status='REQUESTED',
                     requested_head_sha=expected_head, scope_sha256=scope(job),
                     requested_at=store.now(), reason='CURRENT_STEP_ACTIVE' if row[3] else 'CHECKPOINT_PENDING')
        save(db, value)
        if row[3] is None:
            checkpoint(db, job, store.now())
            # Wake only the original task's bounded read-only observation path.
            db.execute('UPDATE engineering_jobs SET next_at=MIN(next_at,?) WHERE id=?', (store.now(), job_id))
        job['_pause'] = latest(db, job_id)
        return job
    return store.tx(record)


def resume(service, job_id, principal, revision, expected_head, pause_id):
    """Fresh authority/source checks precede the exact journal transition."""
    store = service.store
    job = store.get(job_id, principal)
    value = (job or {}).get('_pause') or {}
    if not re.fullmatch(r'pause_[a-f0-9]{32}', str(pause_id)) or value.get('pause_id') != pause_id:
        raise ExecutionBindingError('ENGINEERING_PAUSE_CHANGED', 'Select the current confirmed pause.')
    if value.get('status') in {'RESUMED', 'WITHDRAWN'} and value.get('resume_request_revision') == revision and value.get('resume_head_sha') == expected_head:
        return job  # Lost response: observe the original transition, never resume twice.
    withdrawing = value.get('status') == 'REQUESTED'
    if (value.get('status') not in ACTIVE or job['revision'] != revision
            or job['data'].get('head_sha') != expected_head or not withdrawing and value.get('head_sha') != expected_head
            or scope(job) != value.get('scope_sha256') or job['state'] in TERMINAL):
        raise ExecutionBindingError('ENGINEERING_PAUSE_CHANGED', 'Refresh the exact confirmed checkpoint before resuming.')
    from v14.engineering_intelligence import validate_checkpoint
    store.read(lambda db: validate_checkpoint(db, job))
    _resume_authority(service, job)
    frozen = scope(job)

    def transition(db):
        row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (job_id, principal)).fetchone()
        current = store.decode(row)
        saved = (current or {}).get('_pause') or {}
        if saved.get('status') in {'RESUMED', 'WITHDRAWN'} and saved.get('pause_id') == pause_id and saved.get('resume_request_revision') == revision and saved.get('resume_head_sha') == expected_head:
            return current
        if (current is None or not withdrawing and row[3] is not None or current['revision'] != revision or scope(current) != frozen
                or saved.get('pause_id') != pause_id or saved.get('status') != ('REQUESTED' if withdrawing else 'PAUSED')
                or current['data'].get('head_sha') != expected_head or current['state'] in TERMINAL):
            raise ExecutionBindingError('ENGINEERING_PAUSE_CHANGED', 'The task changed while resume was being checked.')
        validate_checkpoint(db, current)
        if not service.authorized(current) or store.now() >= current['deadline']:
            raise ExecutionBindingError('ENGINEERING_RESUME_BLOCKED', 'Current authority and the original task deadline are required.', 403)
        # Recheck revocation inside this writer transaction without opening a
        # second connection/transaction through ExecutionBindings.read.
        binding_row = db.execute('SELECT digest,revoked,payload FROM engineering_bindings WHERE id=? AND principal=?',
                                 (current['request'].get('execution_binding_id'), principal)).fetchone()
        if not binding_row or binding_row[1] or fingerprint(json.loads(binding_row[2])) != binding_row[0]:
            raise ExecutionBindingError('EXECUTION_BINDING_UNAVAILABLE', 'The original execution binding is unavailable.')
        service.assert_execution_binding(current, json.loads(binding_row[2]))
        if withdrawing:
            # Keep running withdraws intent only, including while the original
            # owner is active. Its CAS, approval, budgets and outcome fences are
            # untouched. An unresolved old mutation still uses observation-only
            # claims until its existing journal can be reconciled.
            saved.update(status='WITHDRAWN', resume_request_revision=revision, resume_head_sha=expected_head,
                         resumed_revision=revision, resumed_at=store.now(), reason='USER_WITHDREW_PAUSE')
            save(db, saved)
            current['_pause'] = saved
            return current
        if quiescence(db, current, saved) is not None:
            raise ExecutionBindingError('ENGINEERING_PAUSE_NOT_QUIESCENT', 'An external outcome still requires observation.')
        # Pausing never transports an approval across an operator decision.
        current['approval'] = None
        if current['state'] == 'MERGE':
            from v14.engineering_batch_plan import resume_revalidation
            resume_revalidation(current)
            current['state'] = 'CI'
        current.update(updated_at=store.now(), queued_at=store.now(),
                       message='Resumed the same saved task. Existing input and merge approval barriers still apply.')
        current['data'].pop('pause_terminal_observation', None)
        current.pop('_pause', None)
        payload = canonical(current)
        db.execute('UPDATE engineering_jobs SET state=?,revision=revision+1,next_at=?,data=? WHERE id=? AND revision=? AND lease IS NULL',
                   (current['state'], store.now(), payload, job_id, revision))
        saved.update(status='RESUMED', resume_request_revision=revision, resume_head_sha=expected_head,
                     resumed_revision=revision + 1, resumed_at=store.now(), reason='USER_RESUMED')
        save(db, saved)
        current.update(revision=revision + 1, _pause=saved)
        store.event(db, current, current['state'], current['revision'], store.now())
        store.conversations.engineering_projection(db, current, current['state'])
        return current
    result = store.tx(transition)
    service.wake.set()
    return result


def _resume_authority(service, job):
    if not service.authorized(job) or service.store.now() >= job['deadline']:
        raise ExecutionBindingError('ENGINEERING_RESUME_BLOCKED', 'Current authority and the original task deadline are required.', 403)
    binding, _, _ = service.bindings.validate(job['principal'], job['request'].get('execution_binding_id'), force=True)
    service.assert_execution_binding(job, binding)
    inspection = deepcopy(job)
    service.backend.identity(inspection)
    metadata = service.backend.api(service.backend.root(inspection), job=inspection)
    permission = 'push' if accepted_scope(job['request']) == 'implement' else 'pull'
    if metadata.get('archived') or metadata.get('permissions', {}).get(permission) is not True:
        raise ExecutionBindingError('ENGINEERING_RESUME_AUTHORITY_CHANGED', 'Current repository permission is required to resume.', 403)
    head = job['data'].get('head_sha') or job['request'].get('source_sha')
    if head:
        observed = service.backend.ref(inspection, job['request']['branch'])
        if observed is None and not job['data'].get('pr') and job['state'] in {'PLAN', 'READ', 'IMPLEMENT', 'REVIEW', 'COMMIT'}:
            observed = service.backend.ref(inspection, job['request'].get('source_branch') or job['request']['base'])
        if observed != head:
            raise ExecutionBindingError('ENGINEERING_RESUME_SOURCE_CHANGED', 'The original source moved. Resume did not adopt a different revision.')


def observe(service, job, lease, recovering):
    """Drain observations only. No new execution, cancellation or write retry."""
    phase, output = job['state'], {}
    try:
        service.artifacts.restore_stage(job)
        if not service.authorized(job):
            raise ExecutionBindingError('EXECUTION_AUTHORIZATION_REVOKED', 'Observation authority was revoked.', 403)
        service.store.assert_claim(job)
        from v14.engineering_validation_resources import observe as observe_validation
        observe_validation(service.store, job)
        # An interrupted publication can be resolved by the original GET-only
        # reconciliation owner. Its immutable operation receipt is retained.
        original = _unconfirmed_publication(service, job, recovering)
        if original is not None:
            original_phase, original_revision = original
            job['data']['pause_unconfirmed_mutation'] = {'phase': original_phase, 'revision': original_revision}
            inspection = dict(job, state=original_phase, revision=original_revision)
            recovered = service.reconcile_mutation(inspection, original_phase)
            if recovered is not None:
                output['mutation_reconciliation'] = recovered
                job['data'].update(recovered)
                job['data'].pop('pause_unconfirmed_mutation', None)
                blocker = job['data'].get('blocked_reason') or {}
                if blocker.get('requires_reconciliation') is True and blocker.get('failed_stage') == original_phase:
                    # Retain the original barrier and uncertainty receipt. This
                    # read permits a quiescence label, not new execution authority.
                    job['data']['pause_resolved_blocker_sha256'] = fingerprint(blocker)
                if phase == original_phase:
                    phase = {'COMMIT': 'OPEN_PR', 'OPEN_PR': 'CI', 'PROMOTE': 'CI', 'MERGE': 'VERIFY'}[phase]
            else:
                job['data']['pause_unconfirmed_mutation'] = {'phase': original_phase, 'revision': original_revision}
        # AgentRuns.advance also cancels on deadline; a user Pause must only
        # observe, including a remote run that may outlive the parent's deadline.
        from v14.agent_config import AgentError
        for run in sorted(service.agent_runs.rows(job), key=lambda row: row.get('next_at', 0)):
            if run['state'] in QUIESCENT_AGENT_STATES and run.get('operation_state') not in {'DISPATCHED', 'OUTCOME_UNKNOWN'}:
                continue
            if run.get('next_at', 0) > service.store.now():
                continue
            try:
                service.agent_runs.observe(job, run)
            except (AgentError, ValueError, OSError) as error:
                service.agent_runs.save(job, run, error_code=getattr(error, 'code', 'AGENT_OBSERVATION_UNAVAILABLE'), next_at=service.store.now() + 30)
            break
        if job['data'].get('terminal_session') or job['data'].get('terminal_branches'):
            from v14.workspace_terminal import observe_quiescence
            job['data']['pause_terminal_observation'] = dict(observe_quiescence(job), pause_id=job['_pause']['pause_id'])
    except (ExecutionBindingError, ValueError, OSError) as error:
        output['observation_error'] = getattr(error, 'code', 'PAUSE_OBSERVATION_UNAVAILABLE')
    job['message'] = ('Pause requested. Waiting for the current task and external outcomes to reach an observed checkpoint.'
                      if (job.get('_pause') or {}).get('status') == 'REQUESTED'
                      else 'The pause request was withdrawn. An existing write is being observed without replaying it.')
    service.store.complete(job, lease, phase, dict(output, pause_observation=True), delay=30)


def _unconfirmed_publication(service, job, recovering):
    """The old physical revision is a read scope, never a renewed dispatch lease."""
    retained = job['data'].get('pause_unconfirmed_mutation')
    if isinstance(retained, dict) and retained.get('phase') in {'COMMIT', 'OPEN_PR', 'PROMOTE', 'MERGE'} and type(retained.get('revision')) is int:
        return retained['phase'], retained['revision']
    def find(db):
        if not _exists(db, 'engineering_operations'):
            return None
        for row in db.execute("SELECT payload,revision FROM engineering_operations WHERE job_id=? AND state IN ('DISPATCHED','UNKNOWN_OUTCOME') ORDER BY rowid", (job['id'],)):
            if _reconciled(job, json.loads(row[0])):
                continue
            receipt = db.execute('SELECT phase FROM engineering_receipts WHERE job_id=? AND revision=?', (job['id'], row[1])).fetchone()
            if receipt and receipt[0] in {'COMMIT', 'OPEN_PR', 'PROMOTE', 'MERGE'}:
                return receipt[0], row[1]
        return None
    original = service.store.read(find)
    if original is not None:
        return original
    blocker = job['data'].get('blocked_reason') or {}
    if (blocker.get('requires_reconciliation') is True and blocker.get('failed_stage') in {'COMMIT', 'OPEN_PR', 'PROMOTE', 'MERGE'}
            and job['data'].get('pause_resolved_blocker_sha256') != fingerprint(blocker)):
        receipt = service.store.read(lambda db: db.execute(
            "SELECT revision FROM engineering_receipts WHERE job_id=? AND phase=? AND json_extract(output_json,'$.error_code')=? ORDER BY revision DESC LIMIT 1",
            (job['id'], blocker['failed_stage'], 'EXECUTION_OPERATION_UNKNOWN_OUTCOME')).fetchone())
        if receipt:
            return blocker['failed_stage'], receipt[0]
    if recovering and job['state'] in {'COMMIT', 'OPEN_PR', 'PROMOTE', 'MERGE'} and job.get('_legacy_dispatch_receipt'):
        return job['state'], job['revision']
    return None
