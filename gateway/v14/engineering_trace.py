"""Owner-scoped, bounded timing observations from committed execution receipts.

Record observations inside the transaction that owns them. Do not send source,
URLs, prompts, provider text or arbitrary identifiers to the timing projection.
"""
import hashlib
import json
import re

WINDOW = 1024
PAGE = 50


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_trace ('
               'job_id TEXT NOT NULL, sequence INTEGER NOT NULL, observation TEXT NOT NULL, '
               'PRIMARY KEY(job_id,sequence)) WITHOUT ROWID')
    db.execute('CREATE TRIGGER IF NOT EXISTS engineering_trace_retire AFTER DELETE ON engineering_jobs '
               'BEGIN DELETE FROM engineering_trace WHERE job_id=OLD.id; END')


def _append(db, job, kind, **values):
    schema(db)
    key = job['id']
    seq = db.execute('SELECT COALESCE(MAX(sequence),0)+1 FROM engineering_trace WHERE job_id=?',
                     (key,)).fetchone()[0]
    row = dict(sequence=seq, kind=kind, revision=job['revision'], phase=job['state'], **values)
    db.execute('INSERT INTO engineering_trace VALUES (?,?,?)',
               (key, seq, json.dumps(row, separators=(',', ':'))))
    if seq > WINDOW:
        db.execute('DELETE FROM engineering_trace WHERE job_id=? AND sequence<=?', (key, seq - WINDOW))


def github_intent(store, job, request_id, role, operation_id=None):
    """Commit attribution before transport. Intent alone never proves dispatch."""
    from v14.execution_binding import ExecutionBindingError
    if (not re.fullmatch('ghr_[0-9a-f]{32}', str(request_id))
            or role not in {'ACTOR_CHECK', 'LOG_DOWNLOAD', 'ARTIFACT_REDIRECT', 'ARTIFACT_DOWNLOAD', 'READ', 'WRITE'}
            or operation_id is not None and not re.fullmatch('operation_[0-9a-f]{40}', str(operation_id))):
        raise ValueError('Invalid request identity')
    def save(db):
        row = db.execute('SELECT revision, state, lease FROM engineering_jobs WHERE id=? AND principal=?',
                         (job['id'], job['principal'])).fetchone()
        if (not row or tuple(row[:2]) != (job['revision'], job['state'])
                or '_execution_lease' in job and row[2] != job['_execution_lease']):
            raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'Request ownership changed before transport.')
        if '_owner_epoch' in job:
            epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
            if not epoch or epoch[0] != job['_owner_epoch']:
                raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'Request owner was replaced.')
        _append(db, job, 'GITHUB_INTENT', physical_request_id=request_id, request_role=role,
                operation_id=operation_id, prepared_at_ms=int(store.now() * 1000))
    store.tx(save)


def github(db, job, payload, receipt):
    if (not isinstance(payload, dict) or payload.get('source') != 'github_api'
            or payload.get('job_id') != job['id'] or payload.get('revision') != job.get('revision')
            or not re.fullmatch('ghr_[0-9a-f]{32}', str(payload.get('physical_request_id')))):
        return
    times = {name: payload[name] for name in ('transport_and_decode_ms', 'queue_wait_ms',
             'preparation_ms', 'dispatch_preparation_ms', 'initial_response_headers_ms')
             if type(payload.get(name)) is int and payload[name] >= 0}
    _append(db, job, 'GITHUB', physical_request_id=payload['physical_request_id'],
            receipt_id=receipt, success=payload.get('success') is True, **times)


def model(db, job, record):
    if (not re.fullmatch('call_[0-9a-f]{32}', str(record.get('model_call_id')))
            or not re.fullmatch('attempt_[0-9a-f]{32}', str(record.get('attempt_id')))):
        return
    planning = record['role'] in {'planner', 'repository planner', 'architecture options',
                                  'design options', 'decision options'}
    duration = record.get('attempt_elapsed_us')
    _append(db, job, 'PLANNING' if planning else 'INFERENCE',
            model_call_id=record['model_call_id'], attempt_id=record['attempt_id'],
            dispatched=record.get('dispatched') is True, outcome=record['state'],
            attempt_elapsed_us=duration if type(duration) is int and duration >= 0 else None)


def checkpoint(db, job, *, prepare_us, serialize_us, write_us, saved_bytes):
    _append(db, job, 'CHECKPOINT', prepare_us=prepare_us, serialize_us=serialize_us,
            write_us=write_us, saved_bytes=saved_bytes)


def _workspace_trace(job_id, request_id, revision, rows):
    """Join the latest provider observations to the Android request without echoing it."""
    # Use only generated request/attempt identifiers. A GitHub intent without
    # an observed response must not be represented as a completed request.
    latest = {}
    for row in reversed(rows):
        kind = row['kind']
        if kind in latest or kind not in ('GITHUB', 'PLANNING', 'INFERENCE'):
            continue
        if kind == 'GITHUB':
            ref = row['physical_request_id']
            if not re.fullmatch('ghr_[0-9a-f]{32}', ref):
                continue
            fields = {'request': ref, 'outcome': 'RECEIVED' if row['success'] else 'FAILED'}
        else:
            if (not re.fullmatch('call_[0-9a-f]{32}', row['model_call_id'])
                    or not re.fullmatch('attempt_[0-9a-f]{32}', row['attempt_id'])):
                continue
            outcome = row['outcome']
            fields = {'call': row['model_call_id'], 'attempt': row['attempt_id'],
                      'outcome': outcome if outcome in {'DISPATCHED', 'COMPLETED', 'FAILED', 'PRECHECK_REJECTED'} else 'UNKNOWN_OUTCOME'}
        latest[kind] = dict(fields, kind=kind, sequence=row['sequence'], revision=row['revision'])
        if len(latest) == 3:
            break
    return {'schema': 'gateway.workspace-trace.v1', 'revision': revision,
            'task_sha256': hashlib.sha256((job_id + '\n' + request_id).encode()).hexdigest(),
            'latest': list(reversed(latest.values())), 'completion_authority': False}


def history(store, principal, job_id, after=0, *, summary_only=False):
    if type(after) is not int or not 0 <= after < 2**63:
        raise ValueError('Invalid trace cursor')

    def read(db):
        owner = db.execute('SELECT request_id,revision FROM engineering_jobs WHERE id=? AND principal=?',
                           (job_id, principal)).fetchone()
        if not owner:
            return None
        schema(db)
        rows = [json.loads(row[0]) for row in db.execute(
            'SELECT observation FROM engineering_trace WHERE job_id=? ORDER BY sequence DESC LIMIT ?',
            (job_id, WINDOW))][::-1]
        start = rows[0]['sequence'] if rows else 1
        end = rows[-1]['sequence'] if rows else 0
        # Dispatch events with no observed response stay unresolved. A later
        # response may outlive its dispatch in the rolling window.
        attempts = {r['attempt_id']: r for r in rows if 'attempt_id' in r}
        finished = [r for r in attempts.values() if r['outcome'] != 'DISPATCHED']
        requests = [r for r in rows if r['kind'] == 'GITHUB']
        intents = {r['physical_request_id'] for r in rows if r['kind'] == 'GITHUB_INTENT'}
        observed = {r['physical_request_id'] for r in requests}
        saves = [r for r in rows if r['kind'] == 'CHECKPOINT']
        def measured(items, field):
            samples = [r[field] for r in items if type(r.get(field)) is int]
            return {'count': len(samples), 'total': sum(samples) if samples else None}
        summary = {
            'observations': len(rows), 'evicted': start - 1,
            'github_unresolved_intents': len(intents - observed),
            'github_requests': len(requests), 'github_failures': sum(not r['success'] for r in requests),
            'github_transport_ms': measured(requests, 'transport_and_decode_ms'),
            'planner_attempt_us': measured([r for r in finished if r['kind'] == 'PLANNING'], 'attempt_elapsed_us'),
            'inference_attempt_us': measured([r for r in finished if r['kind'] == 'INFERENCE'], 'attempt_elapsed_us'),
            'model_failures': sum(r['outcome'] in {'PRECHECK_REJECTED', 'FAILED'} for r in finished),
            'model_unresolved': sum(r['outcome'] in {'DISPATCHED', 'UNKNOWN_OUTCOME'} for r in attempts.values()),
            'checkpoint_prepare_us': measured(saves, 'prepare_us'),
            'checkpoint_serialize_us': measured(saves, 'serialize_us'),
            'checkpoint_write_us': measured(saves, 'write_us')}
        if summary_only:
            summary['correlation'] = _workspace_trace(job_id, owner[0], owner[1], rows)
            return summary
        page = [r for r in rows if r['sequence'] > after][:PAGE]
        cursor = page[-1]['sequence'] if page else after
        return {'schema': 'gateway.execution-trace.v1', 'job_id': job_id, 'request_id': owner[0],
                'revision': owner[1], 'events': page, 'next_cursor': cursor, 'has_more': cursor < end,
                'omitted_before_page': max(0, start - after - 1), 'window': summary,
                'completion_authority': False}
    return store.tx(read)
