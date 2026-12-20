"""Durable physical mutation intent and uncertainty, separate from stage leases."""
import hashlib
import json
import re
import time
from urllib.parse import quote

from v14.execution_binding import ExecutionBindingError, canonical, fingerprint


def publication_targets(request, method, path, *, queued=False):
    """The admitted request owns the host and branches, including before ref creation."""
    from v14.github_origins import GitHubOrigins
    repository = request['repository'].casefold()
    root = '/repos/' + repository
    route = path.casefold()
    merge = method == 'PUT' and re.fullmatch(re.escape(root) + r'/pulls/[1-9][0-9]*/merge', route)
    if not (merge or method == 'POST' and route in {root + '/git/refs', root + '/pulls', '/graphql'}
            or method == 'PATCH' and route.startswith(root + '/git/refs/heads/')):
        return set()
    host = GitHubOrigins.from_endpoint(request.get('github_host')).host
    branches = {request['branch']}
    if merge or queued and route == '/graphql':
        branches.add(request['base'])
    return {(host, repository, branch) for branch in branches}


def require_publication_slot(db, job, record):
    """Check and record the dispatch in the same BEGIN IMMEDIATE transaction.

    Read the original durable job and physical operation, including rows from
    older installations. A changed lease is not a reconciliation. Blob, tree
    and commit creation cannot move a branch and need no publication slot.
    """
    targets = publication_targets(job['request'], record['method'], record['path'], queued=record.get('queue_submission') is True)
    if not targets:
        return
    _phone_schema(db)
    for host, repository, _ in targets:
        if db.execute("SELECT 1 FROM engineering_phone_publications WHERE scope=? AND outcome IS NULL",
                      (publication_scope(host, repository),)).fetchone():
            raise _busy()
    _require_clear(db, lambda pending: not targets.isdisjoint(pending))


def publication_scope(host, repository):
    # No branch, account, chat, profile, or token can partition the same target.
    return hashlib.sha256(('github-publication-v1|' + host.lower() + '|' + repository.lower()).encode()).hexdigest()


def _busy():
    error = ExecutionBindingError('EXECUTION_PUBLICATION_PENDING',
        'A publication is active or unconfirmed. Verify the original outcome and refresh the branch before continuing.')
    error.dispatched = False
    return error


def _require_clear(db, conflict):
    from v14.engineering_pause import _reconciled
    pending = db.execute(
        "SELECT o.job_id,o.payload,json_extract(j.data,'$.request'),"
        "json_extract(j.data,'$.data.mutation_reconciliations') "
        "FROM engineering_operations o LEFT JOIN engineering_jobs j ON j.id=o.job_id "
        "WHERE o.state IN ('DISPATCHED','UNKNOWN_OUTCOME')")
    for owner, payload, request, proofs in pending:
        try:
            other = json.loads(payload)
            previous = json.loads(request)
            if not conflict(publication_targets(previous, other['method'], other['path'], queued=other.get('queue_submission') is True)):
                continue
            if (other['job_id'] == owner and proofs and _reconciled(
                    {'id': owner, 'data': {'mutation_reconciliations': json.loads(proofs)}}, other)):
                continue
        except (AttributeError, KeyError, TypeError, ValueError, RecursionError):
            # Corrupt or orphaned dispatch records cannot prove retirement.
            pass
        raise _busy()


def _phone_schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_phone_publications ('
               'attempt TEXT PRIMARY KEY, scope TEXT NOT NULL, owner TEXT NOT NULL, '
               'started_ms INTEGER NOT NULL, outcome INTEGER)')
    db.execute('CREATE UNIQUE INDEX IF NOT EXISTS engineering_active_phone_publications '
               'ON engineering_phone_publications(scope) WHERE outcome IS NULL')


def phone_publication(store, principal, request):
    """One-use permission for a selected phone to hold the same durable publication slot.

    Neither a timeout nor a reboot proves a remote outcome. Receipts contain only
    opaque hashes, the server clock and terminal status. No GitHub access is granted.
    """
    if not isinstance(principal, str) or not principal.strip() or not isinstance(request, dict):
        raise ValueError('Missing publication owner')
    command = request.get('command')
    if (command not in ('acquire', 'settle') or
            set(request) != {'scope', 'attempt', 'command'} | ({'status'} if command == 'settle' else set()) or
            any(not isinstance(request.get(k), str) or not re.fullmatch(r'[0-9a-f]{64}', request[k])
                for k in ('scope', 'attempt'))):
        raise ValueError('Invalid publication identity')
    status = request.get('status')
    if command == 'settle' and (type(status) is not int or not
            (status == 0 or 200 <= status < 300 or 400 <= status < 500 and status not in (408, 499))):
        raise ValueError('Uncertain responses require reconciliation')
    scope, attempt = request['scope'], request['attempt']
    owner = hashlib.sha256(principal.encode()).hexdigest()
    def update(db):
        _phone_schema(db)
        current = db.execute('SELECT scope,owner,outcome FROM engineering_phone_publications WHERE attempt=?',
                             (attempt,)).fetchone()
        if current and tuple(current[:2]) != (scope, owner):
            raise _busy()
        if command == 'acquire':
            if current or db.execute('SELECT 1 FROM engineering_phone_publications WHERE scope=? AND outcome IS NULL',
                                     (scope,)).fetchone():
                raise _busy()
            EngineeringOperations.schema(db)
            _require_clear(db, lambda targets: any(publication_scope(host, repo) == scope for host, repo, _ in targets))
        elif current:
            if current[2] is not None and current[2] != status:
                raise _busy()
            db.execute('UPDATE engineering_phone_publications SET outcome=? WHERE attempt=? AND outcome IS NULL',
                       (status, attempt))
        elif status != 0:
            raise _busy()
        if not current:
            # A pre-send withdrawal can arrive before a delayed acquire. A tombstone
            # prevents that acquire or an old packet from ever opening a new slot.
            if db.execute('SELECT count(*) FROM engineering_phone_publications').fetchone()[0] >= 100000:
                raise ExecutionBindingError('PUBLICATION_HISTORY_FULL', 'Publication history requires operator review.')
            db.execute('INSERT INTO engineering_phone_publications VALUES(?,?,?,?,?)',
                       (attempt, scope, owner, int(store.now() * 1000), status))
        return dict(request, state='held' if command == 'acquire' else 'settled')
    return store.tx(update)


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
        db.execute("CREATE INDEX IF NOT EXISTS engineering_pending_publications ON engineering_operations(job_id) "
                   "WHERE state IN ('DISPATCHED','UNKNOWN_OUTCOME')")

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
        if method == 'POST' and path == '/graphql' and job.get('state') == 'MERGE':
            record['queue_submission'] = True
        self.save(job, record)
        return record

    def save(self, job, record):
        from v14.debug import diagnostic_execution_event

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
                identity_fields = ('job_id', 'revision', 'binding_id', 'method', 'path', 'request_ref', 'queue_submission')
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
            if state == 'DISPATCHED':
                from v14.engineering_intelligence import validate_dispatch
                validate_dispatch(db, job, self.store)
                if not self.service.authorized(job):
                    raise ExecutionBindingError('EXECUTION_AUTHORIZATION_REVOKED', 'Gateway permission changed before dispatch.', 403)
                if job['state'] == 'MERGE':
                    approval = job.get('approval') or {}
                    durable = json.loads(db.execute('SELECT data FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone()[0])
                    if (approval != durable.get('approval') or approval.get('principal') != job['principal']
                            or approval.get('repository') != job['request']['repository']
                            or approval.get('pr') != job['data'].get('pr')
                            or approval.get('head_sha') != job['data'].get('head_sha')
                            or self.store.now() >= approval.get('expires_at', 0)):
                        raise ExecutionBindingError('MERGE_APPROVAL_CHANGED', 'Refresh the exact approval before dispatch.')
                require_publication_slot(db, job, record)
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
                 'FAILED' if 400 <= status < 500 and status not in (408, 499) else 'UNKNOWN_OUTCOME')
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

    def reconciliation_operation(self, job, phase, recovered):
        """Find the exact durable publication intent, never a volatile last-operation hint.

        Intermediate tree/commit creation is not branch publication. An equivalent
        remote resource cannot settle an unrelated or explicitly failed dispatch.
        """
        if not isinstance(recovered, dict) or not recovered:
            return None
        root = '/repos/' + job['request']['repository']
        branch, base = job['request']['branch'], job['request']['base']
        data = job['data']
        head = recovered.get('head_sha') if phase == 'COMMIT' else data.get('head_sha')
        if not isinstance(head, str) or not re.fullmatch('[a-f0-9]{40}', head):
            return None
        pr = data.get('pr')
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT payload FROM engineering_operations WHERE job_id=? AND revision=? ORDER BY rowid',
                              (job['id'], job['revision'])).fetchall()
            return [json.loads(row[0]) for row in rows]
        matches = []
        for record in self.store.tx(read):
            if (record.get('job_id') != job['id'] or record.get('revision') != job['revision']
                    or record.get('binding_id') != job['request'].get('execution_binding_id')
                    or record.get('dispatched') is not True
                    or record.get('state') not in {'DISPATCHED', 'UNKNOWN_OUTCOME', 'COMPLETED'}):
                continue
            method, path = record.get('method'), record.get('path')
            candidate = (
                phase == 'COMMIT' and (method, path) in {
                    ('POST', root + '/git/refs'), ('PATCH', root + '/git/refs/heads/' + quote(branch, safe=''))}
                or phase == 'OPEN_PR' and (method, path) == ('POST', root + '/pulls')
                or phase == 'PROMOTE' and (method, path) == ('POST', '/graphql')
                or phase == 'MERGE' and type(pr) is int and pr > 0
                and (method, path) == ('PUT', root + '/pulls/' + str(pr) + '/merge')
            )
            if not candidate:
                continue
            intent = self.service.artifacts.json_value(job, record['request_ref'])
            if (not isinstance(intent, dict) or intent.get('method') != method
                    or intent.get('path') != path or not isinstance(intent.get('body'), dict)):
                continue
            body = intent['body']
            if phase == 'COMMIT':
                expected = {'ref': 'refs/heads/' + branch, 'sha': head} if method == 'POST' else {'sha': head, 'force': False}
                verified = body == expected and head != data.get('head_sha')
            elif phase == 'OPEN_PR':
                verified = (type(recovered.get('pr')) is int and recovered['pr'] > 0
                            and body.get('head') == branch and body.get('base') == base
                            and body.get('draft') is True)
            elif phase == 'PROMOTE':
                node = (data.get('readiness') or {}).get('node_id')
                query = body.get('query')
                verified = (recovered.get('promoted') is True and isinstance(node, str) and bool(node)
                            and body.get('variables') == {'id': node} and isinstance(query, str)
                            and 'markPullRequestReadyForReview' in query)
            else:
                approval = job.get('approval') or {}
                merge_sha = recovered.get('merge_sha')
                verified = (isinstance(merge_sha, str) and bool(re.fullmatch('[a-f0-9]{40}', merge_sha))
                            and body == {'sha': head, 'merge_method': data.get('merge_method', 'squash')}
                            and approval.get('head_sha') == head and approval.get('pr') == pr
                            and approval.get('repository') == job['request']['repository']
                            and approval.get('principal') == job['principal'])
            if verified:
                matches.append(record)
        return matches[0] if len(matches) == 1 else None

    def dispatched_intent(self, job, method, path):
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT payload FROM engineering_operations WHERE job_id=? AND revision=?',
                              (job['id'], job['revision'])).fetchall()
            records = [json.loads(row[0]) for row in rows]
            matches = [record for record in records if record.get('dispatched') is True
                       and record.get('state') in {'DISPATCHED', 'UNKNOWN_OUTCOME', 'COMPLETED'}
                       and record.get('job_id') == job['id'] and record.get('revision') == job['revision']
                       and record.get('method') == method and record.get('path') == path
                       and record.get('binding_id') == job['request'].get('execution_binding_id')]
            return matches[0] if len(matches) == 1 else None
        record = self.store.tx(read)
        if record:
            intent = self.service.artifacts.json_value(job, record['request_ref'])
            if isinstance(intent, dict) and intent.get('method') == method and intent.get('path') == path:
                return intent
        return None
