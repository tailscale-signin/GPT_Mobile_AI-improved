"""Engine 21. Validate a single task against existing journals, never replay a job.

The original submission digest can differ from the accepted contract (preflight
normalization and explicit continuations). Anchor both in the encrypted admission.
Snapshots and diagnostic projections do not convey authority.
"""
import json
import re

from v14 import engineering_ownership
from v14.engineering_scope import accepted_scope
from v14.evidence import VERIFIED_CRITERIA, observation_failure, verification_only
from v14.execution_binding import ExecutionBindingError, configured_route, fingerprint

CONTRACT = 'gateway.task.v1'
PROGRESS = 'gateway.objectives.v1'


def contract(job, submitted_digest):
    # Mutable approval, lease, phase and budget consumption have separate CAS
    # owners. Never turn an observed remaining allowance into a new allocation.
    fields = ('id', 'principal', 'gateway_id', 'conversation_id', 'command_id',
              'request', 'execution_binding', 'deadline', 'continuation_of', 'recovery_of')
    identity = {key: job.get(key) for key in fields}
    identity['submitted_digest'] = submitted_digest
    return {'schema': CONTRACT, 'task_sha256': fingerprint(identity)}


def _invalid():
    return ExecutionBindingError('ENGINEERING_CHECKPOINT_CHANGED',
        'The saved task does not match its admission or last checkpoint. Review the retained task before continuing.')


def validate_checkpoint(db, job):
    """Bind live execution to the original encrypted receipt and journal tail.

    Old admissions have neither field. They continue through their existing
    authorization checks without being promoted to an Engine 21 receipt.
    """
    marker = job.get('intelligence_contract')
    row = None
    if engineering_ownership.present(db):
        row = db.execute('SELECT sequence,observed_at_ms,kind,substr(payload,1,?),previous_hash,hash,cumulative_bytes '
                         'FROM engineering_ownership_history WHERE job_id=? AND sequence=0',
                         (engineering_ownership.MAX_RECORD_BYTES + 1, job['id'])).fetchone()
    try:
        origin = engineering_ownership._decode(db, job['id'], row)['observation'] if row else {}
    except ValueError as error:
        raise _invalid() from error
    if 'intelligence_contract' not in job and 'intelligence_contract' not in origin and 'intelligence_checkpoint' not in job:
        return
    if (not isinstance(marker, dict) or marker.get('schema') != CONTRACT
            or origin.get('kind') != 'ADMITTED' or origin.get('intelligence_contract') != marker):
        raise _invalid()
    saved = db.execute(
        "SELECT j.request_digest, j.data, h.sequence, e.epoch "
        'FROM engineering_jobs j JOIN engineering_state_history_usage u ON u.job_id=j.id '
        'JOIN engineering_state_history h ON h.job_id=j.id AND h.sequence=u.records-1 '
        'LEFT JOIN engineering_owner_epochs e ON e.job_id=j.id '
        'WHERE j.id=? AND j.principal=? AND j.request_id=? AND j.state=? AND j.revision=? '
        'AND h.state=j.state AND h.revision=j.revision AND h.data=j.data '
        'AND h.lease_active=(j.lease IS NOT NULL) AND j.next_at=h.next_at '
        'AND h.sequence=(SELECT MAX(sequence) FROM engineering_state_history WHERE job_id=j.id)',
        (job['id'], job['principal'], job['request'].get('request_id'), job['state'], job['revision'])).fetchone()
    if not saved or '_owner_epoch' in job and job['_owner_epoch'] != saved[3]:
        raise _invalid()
    # A writer may have changed the durable request since the worker claimed
    # it. Compare both copies, even when the stored digest itself is unchanged.
    durable = json.loads(saved[1])
    if (durable.get('intelligence_contract') != marker or contract(durable, saved[0]) != marker
            or contract(job, saved[0]) != marker):
        raise _invalid()
    if 'intelligence_checkpoint' in durable or 'intelligence_checkpoint' in job:
        progress = durable.get('intelligence_checkpoint')
        if (not isinstance(progress, dict) or progress != job.get('intelligence_checkpoint')
                or progress.get('schema') != PROGRESS or type(progress.get('revision')) is not int
                or not 0 < progress['revision'] <= job['revision']):
            raise _invalid()
    return saved[2]


def validate_dispatch(db, job, store):
    """Inside the same SQLite writer transaction as a *new* dispatch intent."""
    validate_checkpoint(db, job)
    if store.now() >= job['deadline']:
        raise ExecutionBindingError('EXECUTION_DEADLINE_EXPIRED', 'No new operation can start after the accepted deadline.')
    binding_id = job['request'].get('execution_binding_id')
    row = db.execute('SELECT digest,revoked,payload FROM engineering_bindings WHERE id=? AND principal=?',
                     (binding_id, job['principal'])).fetchone()
    if not row or row[1]:
        raise ExecutionBindingError('EXECUTION_BINDING_UNAVAILABLE', 'The original execution binding is unavailable.')
    binding = json.loads(row[2])
    if (fingerprint(binding) != row[0] or binding != job.get('execution_binding')
            or binding.get('binding_id') != binding_id):
        raise ExecutionBindingError('EXECUTION_BINDING_CHANGED', 'The accepted model or execution route changed.')
    route = configured_route(store.runtime, binding['provider_kind'])
    installation = db.execute("SELECT value FROM engineering_identity WHERE name='installation'").fetchone()
    if (not installation or binding['gateway_installation_id'] != installation[0]
            or binding['backend_endpoint_identity'] != route['endpoint_identity']
            or binding['runtime_config_revision'] != route['runtime_config_revision']
            or binding['backend_connection_id'] != route['backend_connection_id']):
        raise ExecutionBindingError('EXECUTION_CONFIGURATION_CHANGED', 'The accepted backend configuration changed.')


def interrupted_inference(db, job):
    # A lost response can already be billable. Never infer from a new lease
    # that the original physical model request was not delivered.
    return db.execute("SELECT 1 FROM engineering_model_attempts WHERE job_id=? AND revision=? "
                      "AND dispatched=1 AND state IN ('DISPATCHED','UNKNOWN_OUTCOME') LIMIT 1",
                      (job['id'], job['revision'])).fetchone() is not None


def hold_inference(job):
    job['message'] = 'The prior model request has no confirmed response. Inspect its saved attempt before continuing.'
    reason = {'code': 'EXECUTION_MODEL_OUTCOME_UNKNOWN', 'failed_stage': job['state'],
              'retryable': False, 'requires_reconciliation': True, 'request_replay_allowed': False,
              'resume_allowed': False, 'recovery_action': 'REVIEW_RETAINED_EVIDENCE'}
    job['data']['blocked_reason'] = reason
    return {'error_code': reason['code'], 'retryable': False, 'requires_reconciliation': True,
            'recovery_action': reason['recovery_action']}


def objectives(job):
    """A bounded, content-free projection of independently verified objectives."""
    data, state = job['data'], job['state']
    blocked = data.get('blocked_reason') or {}
    wait = ('RECONCILIATION_REQUIRED' if blocked.get('requires_reconciliation') is True
            or data.get('pause_unconfirmed_mutation') is not None else
            'CANCELLED' if state == 'CANCELLED' else
            'AWAITING_INPUT' if state in ('MERGE_READY', 'NEEDS_INPUT') else
            'TEMPORARILY_UNAVAILABLE' if state == 'FAILED' or job.get('provider_wait') else
            'PARTIAL' if state == 'COMPLETED' else 'IN_PROGRESS')
    scope = accepted_scope(job['request'])
    head = data.get('head_sha')
    source = isinstance(head, str) and bool(re.fullmatch('[a-f0-9]{40}', head))
    criteria = job['request'].get('acceptance', [])
    rows = []
    if scope in ('read', 'plan'):
        receipt = data.get('scope_verification') or {}
        complete = (source and state == 'COMPLETED' and receipt.get('scope') == scope
                    and receipt.get('head_sha') == head and receipt.get('delivered') is True
                    and receipt.get('source_coverage_complete') is True
                    and receipt.get('repository_mutations') == 0 and receipt.get('execution_integrity') == 'VERIFIED'
                    and isinstance(data.get('answer'), str) and bool(data['answer'].strip()))
        rows.append({'index': 0, 'outcome': 'VERIFIED' if complete else wait})
    else:
        gate = data.get('completion_verification') or {}
        readiness = data.get('readiness') or {}
        bound = (source and gate.get('schema') == 'github.completion.v2'
                 and gate.get('head_sha') == readiness.get('head_sha') == head
                 and type(data.get('pr')) is int and readiness.get('pr') == data['pr']
                 and observation_failure(readiness, job) is None)
        digest = fingerprint(readiness) if bound else None
        proofs = data.get('criterion_receipts') or {}
        results = {item['id']: item for item in gate.get('requirements', []) if isinstance(item, dict) and 'id' in item}
        for index, item in enumerate(criteria):
            key = item['id']
            result = results.get(key, {})
            proof = proofs.get(key, {})
            status = result.get('status')
            valid = (bound and status in VERIFIED_CRITERIA and result.get('head_sha') == proof.get('source_sha') == head
                     and result.get('receipt_ids') and proof.get('status') == status
                     and (proof.get('receipt') or {}).get('receipt_id')
                     and all(result.get(k) == v for k, v in item.items())
                     and proof.get('identity') == fingerprint(dict(result, source_sha=head, evidence_digest=digest,
                                                                 merged=bool(data.get('merge_sha')))))
            rows.append({'index': index, 'outcome': 'VERIFIED' if valid else wait})
        merge_sha = data.get('merge_sha')
        merged, post = data.get('result') or {}, data.get('post_merge') or {}
        verified_merge = (isinstance(merge_sha, str) and re.fullmatch('[a-f0-9]{40}', merge_sha)
                          and merged.get('merged') is True and merged.get('merge_sha') == merge_sha
                          and post.get('status') == 'PASSED' and post.get('merge_sha', merge_sha) == merge_sha)
        complete = (state == 'COMPLETED' and gate.get('passed') is True and not gate.get('failures')
                    and (verification_only(job['request']) or verified_merge))
    verified = sum(row['outcome'] == 'VERIFIED' for row in rows)
    done = bool(complete and rows and verified == len(rows) and wait != 'RECONCILIATION_REQUIRED')
    return {'schema': PROGRESS, 'revision': job['revision'], 'outcome': 'VERIFIED' if done else wait,
            'objectives': rows, 'verified': verified, 'total': len(rows),
            'observation_only': True, 'grants_execution_authority': False}
