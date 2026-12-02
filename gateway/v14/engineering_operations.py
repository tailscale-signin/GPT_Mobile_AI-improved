"""Durable physical mutation intent and uncertainty, separate from stage leases."""
import json
import time

from v14.execution_binding import ExecutionBindingError, canonical, fingerprint
from v14.debug import diagnostic_execution_event


class EngineeringOperations:
    # COMPLETED denotes an acknowledged HTTP response, not feature acceptance.
    # Reconciliation remains a separate, independently verified observation.
    TRANSITIONS = {
        None: {'PREPARED'},
        'PREPARED': {'PREPARED', 'PRECHECK_REJECTED', 'DISPATCHED'},
        'PRECHECK_REJECTED': {'PREPARED'},
        'DISPATCHED': {'COMPLETED', 'FAILED', 'UNKNOWN_OUTCOME'},
        'COMPLETED': set(),
        'FAILED': set(),
        'UNKNOWN_OUTCOME': set(),
    }

    @staticmethod
    def transition_error(previous):
        dispatched = previous is not None and previous.get('dispatched') is True
        code = ('EXECUTION_OPERATION_ALREADY_COMPLETED' if previous and previous.get('state') == 'COMPLETED'
                else 'EXECUTION_OPERATION_UNKNOWN_OUTCOME' if dispatched else 'EXECUTION_OPERATION_PHASE_INVALID')
        error = ExecutionBindingError(code, 'The durable mutation transition is no longer admissible. Retain and inspect the existing receipt; no operation was dispatched again.')
        error.dispatched = dispatched
        return error

    def __init__(self, service):
        self.service, self.store = service, service.store

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_operations (id TEXT PRIMARY KEY,job_id TEXT NOT NULL,revision INTEGER NOT NULL,state TEXT NOT NULL,payload TEXT NOT NULL)')

    def prepare(self, job, method, path, body, *, context=None):
        self.service.validate_mutation(job)
        identity = 'operation_' + fingerprint([job['id'], job['revision'], method, path, body])[:40]
        def read(db):
            self.schema(db)
            row = db.execute('SELECT payload FROM engineering_operations WHERE id=? AND job_id=?', (identity, job['id'])).fetchone()
            return json.loads(row[0]) if row else None
        existing = self.store.tx(read)
        request = {'method': method, 'path': path, 'body': body, 'context': context}
        if existing:
            # The operation ID predates contextual intent. Verify the complete
            # frozen request before returning a saved response or renewing a lease.
            if canonical(self.service.artifacts.json_value(job, existing['request_ref'])) != canonical(request):
                raise self.transition_error(existing)
            if existing['state'] == 'COMPLETED':
                return existing
            if existing['dispatched']:
                raise self.transition_error(existing)
        request_ref = self.service.artifacts.put_json(job, request, 'operation-intent')
        record = {'schema_version': 1, 'operation_id': identity, 'job_id': job['id'], 'revision': job['revision'],
                  'binding_id': job['request'].get('execution_binding_id'), 'lease_id': job['_execution_lease'],
                  'owner_epoch': job['_owner_epoch'], 'method': method, 'path': path,
                  'request_ref': request_ref, 'state': 'PREPARED', 'dispatched': False,
                  'created_at_ms': int(self.store.now() * 1000), 'reconciliation': 'Inspect the exact branch, commit, pull request or merge resource recorded by this operation; do not infer failure from lease turnover.'}
        self.save(job, record)
        return record

    def save(self, job, record):
        def write(db):
            self.schema(db)
            previous = db.execute('SELECT payload FROM engineering_operations WHERE id=?', (record['operation_id'],)).fetchone()
            previous = json.loads(previous[0]) if previous else None
            prior_state = previous['state'] if previous else None
            state = record['state']
            if state not in self.TRANSITIONS.get(prior_state, set()):
                raise self.transition_error(previous)
            # A single physical dispatch must own all subsequent response
            # receipts. A prepared record can renew its lease, but cannot
            # change its immutable request, job, revision or binding.
            if (record.get('job_id') != job['id'] or record.get('revision') != job['revision']
                    or record.get('binding_id') != job['request'].get('execution_binding_id')
                    or record.get('lease_id') != job['_execution_lease']
                    or record.get('owner_epoch') != job['_owner_epoch']
                    or record.get('dispatched') is not (state in {'DISPATCHED', 'COMPLETED', 'FAILED', 'UNKNOWN_OUTCOME'})):
                raise self.transition_error(previous)
            if previous:
                identity_fields = ('job_id', 'revision', 'binding_id', 'method', 'path', 'request_ref')
                if any(previous.get(key) != record.get(key) for key in identity_fields):
                    raise self.transition_error(previous)
                if state != 'PREPARED' and any(previous.get(key) != record.get(key) for key in ('lease_id', 'owner_epoch')):
                    raise self.transition_error(previous)
                if prior_state == 'DISPATCHED' and previous.get('dispatched_at_ms') != record.get('dispatched_at_ms'):
                    raise self.transition_error(previous)
            if state in {'PREPARED', 'DISPATCHED'}:
                row = db.execute('SELECT state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?',
                                 (job['id'], job['principal'])).fetchone()
                epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
                if not row or tuple(row) != (job['state'], job['revision'], job['_execution_lease']) or not epoch or epoch[0] != job['_owner_epoch']:
                    raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'The operation owner changed before mutation dispatch.')
            db.execute('INSERT INTO engineering_operations VALUES(?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET state=excluded.state,payload=excluded.payload',
                       (record['operation_id'], job['id'], job['revision'], record['state'], canonical(record)))
        self.store.tx(write)
        job['data']['latest_operation'] = dict(record)
        diagnostic_execution_event(self.store.runtime, job['principal'], 'GITHUB_OPERATION',
            binding_id=record.get('binding_id'), job_id=job['id'], operation_id=record['operation_id'],
            state=record['state'], dispatched=record['dispatched'], error_code=record.get('error_code'))

    def dispatch(self, job, record):
        if record.get('dispatched'):
            error = ExecutionBindingError('EXECUTION_OPERATION_UNKNOWN_OUTCOME', 'This operation already has a dispatch receipt. Reconcile it before retrying.')
            error.dispatched = True
            raise error
        try:
            self.service.validate_mutation(job)
        except Exception as error:
            rejected = dict(record, state='PRECHECK_REJECTED', dispatched=False,
                            error_code=getattr(error, 'code', type(error).__name__))
            self.save(job, rejected)
            record.update(rejected)
            raise
        # Do not change the caller's copy until the atomic transition succeeds.
        # In particular, a lost admission race must not be recorded as a
        # dispatched failure by the enclosing HTTP error handler.
        dispatched = dict(record, state='DISPATCHED', dispatched=True, dispatched_at_ms=int(time.time() * 1000))
        self.save(job, dispatched)
        record.update(dispatched)

    def finish(self, job, record, value, status):
        if record['state'] != 'DISPATCHED':
            raise self.transition_error(record)
        reference = self.service.artifacts.put_json(job, value, 'operation-result')
        state = ('COMPLETED' if 200 <= status < 300 else
                 'FAILED' if 400 <= status < 500 and status != 408 else 'UNKNOWN_OUTCOME')
        completed = dict(record, state=state, response_ref=reference, http_status=status,
                         completed_at_ms=int(time.time() * 1000))
        self.save(job, completed)
        record.update(completed)

    def failed(self, job, record, error):
        if record['state'] == 'DISPATCHED':
            unknown = dict(record, state='UNKNOWN_OUTCOME', error_code=getattr(error, 'code', type(error).__name__))
            self.save(job, unknown)
            record.update(unknown)

    def page(self, job, after=0):
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT rowid,payload FROM engineering_operations WHERE job_id=? AND rowid>? ORDER BY rowid LIMIT 51', (job['id'], after)).fetchall()
            return {'operations': [json.loads(row[1]) for row in rows[:50]], 'next_cursor': rows[min(50, len(rows)) - 1][0] if rows else after, 'has_more': len(rows) > 50}
        return self.store.tx(read)

    def dispatched(self, job):
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT payload FROM engineering_operations WHERE job_id=? AND revision=?', (job['id'], job['revision'])).fetchall()
            return any(json.loads(row[0]).get('dispatched') is True for row in rows)
        return self.store.tx(read)

    def dispatched_intent(self, job, method, path):
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT payload FROM engineering_operations WHERE job_id=? AND revision=?',
                              (job['id'], job['revision'])).fetchall()
            records = [json.loads(row[0]) for row in rows]
            matches = [record for record in records if record.get('dispatched') is True
                       and record.get('method') == method and record.get('path') == path
                       and record.get('binding_id') == job['request'].get('execution_binding_id')]
            return matches[0] if len(matches) == 1 else None
        record = self.store.tx(read)
        if record:
            return self.service.artifacts.json_value(job, record['request_ref'])
        return None
