"""Local supervisor stops with original-owner fences and durable command readback.

The host does not become the admitted caller. Administrative intent is committed
before signalling an existing worker; retrying a command only reads that intent
and the original job. It never restarts work or repeats an uncertain stop.
"""
from contextlib import nullcontext
import hashlib
import json
import math
import re

JOB_ID = re.compile(r'[A-Za-z0-9_-]{1,100}')
COMMAND_ID = re.compile(r'[A-Za-z0-9_.:-]{1,128}')
TARGET_FIELDS = {'gateway_id', 'principal_id', 'job_kind', 'revision', 'generation'}
DELETE_FIELDS = TARGET_FIELDS | {'command_id', 'confirmation'}


class RetainedWorkError(ValueError):
    def __init__(self, code, message, status=409):
        super().__init__(message)
        self.code, self.status = code, status


def cancellation_outcome(kind, job):
    state = str(job.get('state') if kind != 'generation' else job.get('status', '')).upper()
    if kind == 'copilot':
        # An uncertain submission or timeout must remain visible for reconciliation.
        confirmed = bool((job.get('progress') or {}).get('remote_task_confirmed'))
        return 'already_terminal' if state == 'REJECTED' or confirmed and state in {'COMPLETED', 'FAILED', 'CANCELLED'} else 'unconfirmed'
    if state in {'CANCELLED', 'CANCELED'}:
        return 'confirmed'
    if state in {'COMPLETED', 'FAILED', 'INTERRUPTED'}:
        return 'already_terminal'
    if state == 'CANCELLING' or job.get('cancellation_requested') is True:
        return 'pending'
    return 'unconfirmed'


class RetainedWorkControl:
    def __init__(self, runtime, engineering):
        self.runtime, self.engineering = runtime, engineering

    @property
    def store(self):
        return self.engineering.store

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS gateway_job_admin_commands ('
                   'command_id TEXT PRIMARY KEY, job_id TEXT NOT NULL, fingerprint TEXT NOT NULL, receipt_json TEXT NOT NULL)')
        # Deletion receipts deliberately retain no raw task, owner or job identity.
        # They make an exact explicit retry idempotent without recreating deleted work.
        db.execute('CREATE TABLE IF NOT EXISTS gateway_job_deletion_receipts ('
                   'command_id TEXT PRIMARY KEY, job_hash TEXT NOT NULL, fingerprint TEXT NOT NULL, receipt_json TEXT NOT NULL)')
        # An interrupted filesystem cleanup retains its exact plan and task.
        # Successful purge removes this private intent with the other job rows.
        db.execute('CREATE TABLE IF NOT EXISTS gateway_job_deletion_intents ('
                   'command_id TEXT PRIMARY KEY, job_id TEXT NOT NULL UNIQUE, fingerprint TEXT NOT NULL, '
                   'plan_json TEXT NOT NULL, status TEXT NOT NULL)')

    @staticmethod
    def validate_id(job_id):
        if not isinstance(job_id, str) or not JOB_ID.fullmatch(job_id):
            raise RetainedWorkError('retained_work_not_found', 'The original job is not retained.', 404)

    def generation_owner(self, job_id, public, db=None):
        owners = {public['principal_id']} if isinstance(public.get('principal_id'), str) and public['principal_id'] else set()
        if db is not None and db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_generation_admissions'").fetchone():
            row = db.execute('SELECT principal FROM gateway_generation_admissions WHERE job_id=?', (job_id,)).fetchone()
            if row:
                owners.add(row[0])
        ownership = getattr(self.runtime, 'device_store', None)
        if ownership is not None:
            with ownership.connect() as saved:
                row = saved.execute('SELECT device_id FROM ownership WHERE job_id=?', (job_id,)).fetchone()
            if row:
                owners.add(row[0])
        return next(iter(owners)) if len(owners) == 1 else None

    @staticmethod
    def _retention_policy(db):
        row = db.execute("SELECT value FROM gateway_installation WHERE key='engineering_retention'").fetchone()
        if row is None:
            return dict(revision=0, hold=False, minimum_days=0)
        try:
            policy = json.loads(row[0])
            if (not isinstance(policy, dict) or set(policy) != {'revision', 'hold', 'minimum_days'}
                    or type(policy['revision']) is not int or policy['revision'] < 1
                    or type(policy['hold']) is not bool or type(policy['minimum_days']) is not int
                    or not 0 <= policy['minimum_days'] <= 36500):
                raise ValueError()
            return policy
        except (ValueError, TypeError, RecursionError) as error:
            raise RetainedWorkError('retention_policy_unavailable', 'The saved retention policy cannot be verified.') from error

    def retention_policy(self):
        def read(db):
            return dict(self._retention_policy(db), gateway_id=self.store.conversations.identity(db))
        return self.store.conversations.read(read)

    def set_retention_policy(self, payload):
        fields = {'gateway_id', 'expected_revision', 'hold', 'minimum_days', 'confirmation'}
        if (not isinstance(payload, dict) or set(payload) != fields
                or payload['confirmation'] != 'set-engineering-retention'
                or type(payload['expected_revision']) is not int or payload['expected_revision'] < 0
                or type(payload['hold']) is not bool or type(payload['minimum_days']) is not int
                or not 0 <= payload['minimum_days'] <= 36500):
            raise RetainedWorkError('invalid_retention_policy', 'Confirm a hold and a minimum age in whole days.', 400)

        def update(db):
            gateway = self.store.conversations.identity(db)
            current = self._retention_policy(db)
            if gateway != payload['gateway_id'] or current['revision'] != payload['expected_revision']:
                raise RetainedWorkError('retention_policy_changed', 'Refresh the policy for this Gateway before changing it.')
            value = dict(revision=current['revision'] + 1, minimum_days=payload['minimum_days'], hold=payload['hold'])
            db.execute("INSERT INTO gateway_installation VALUES('engineering_retention',?) "
                       "ON CONFLICT(key) DO UPDATE SET value=excluded.value", (json.dumps(value),))
            return dict(value, gateway_id=gateway)
        return self.store.tx(update)

    @staticmethod
    def _retention(policy, job, now):
        # Age starts at the last terminal update, never at task submission.
        result = dict(policy, blocked=False, eligible_at=None)
        if policy['hold']:
            return dict(result, blocked=True, reason='retention_hold')
        if policy['minimum_days']:
            stamps = [job[key] for key in ('updated_at', 'finished_at') if key in job]
            if not stamps or any(type(v) not in (int, float) or not 0 <= v <= 253402300799 for v in stamps):
                return dict(result, blocked=True, reason='retention_time_unknown')
            result['eligible_at'] = max(stamps) + policy['minimum_days'] * 86400
            if not math.isfinite(now) or now < result['eligible_at']:
                return dict(result, blocked=True, reason='minimum_retention_period')
        return result

    def read(self, job_id):
        self.validate_id(job_id)
        gateway = self.store.conversations.gateway_id()
        if re.fullmatch(r'eng_[a-f0-9]{32}', job_id):
            task = self.store.get(job_id)
            if task is None:
                return None
            kind, principal = 'engineering', task['principal']
            job = self.engineering.job_response(task)
            revision, generation = task.get('revision'), None
        elif re.fullmatch(r'cp_[a-f0-9]{32}', job_id):
            task = self.engineering.copilot.get(job_id)
            if task is None:
                return None
            kind, principal = 'copilot', task['principal']
            job = self.engineering.copilot.public(task)
            revision, generation = task.get('revision'), None
        else:
            def saved(db):
                if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_jobs'").fetchone():
                    return None
                row = db.execute('SELECT public_json,status FROM gateway_jobs WHERE job_id=?', (job_id,)).fetchone()
                if row is None:
                    return None
                public = json.loads(row[0])
                if public.get('job_id', job_id) != job_id:
                    raise RetainedWorkError('retained_work_identity_changed', 'The retained job identity cannot be verified.')
                public.update(job_id=job_id, status=row[1])
                public.pop('result_preview', None)
                return public, self.generation_owner(job_id, public, db)
            retained = self.store.conversations.read(saved)
            if retained is None:
                return None
            job, principal = retained
            kind, revision, generation = 'generation', job.get('last_sequence', 0), job.get('generation')
        target = None
        if (kind != 'copilot' and principal and type(revision) is int and revision >= 0 and
                (kind == 'engineering' or isinstance(generation, str) and 0 < len(generation) <= 128)):
            target = dict(gateway_id=gateway, principal_id=principal, job_kind=kind, revision=revision, generation=generation)
        outcome = cancellation_outcome(kind, job)
        reconcile = kind == 'generation' and bool(job.get('pending_client_tool_call_ids'))
        retention = None
        removal_cleanup = None
        if kind == 'engineering' and hasattr(self.store.conversations, 'read'):
            def uncertain(db):
                tables = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
                unresolved = 'engineering_operations' in tables and db.execute(
                    "SELECT 1 FROM engineering_operations WHERE job_id=? AND state!='COMPLETED' AND json_extract(payload,'$.dispatched')=1 LIMIT 1", (job_id,)).fetchone() is not None
                if 'engineering_native_workspaces' in tables:
                    unresolved |= db.execute("SELECT 1 FROM engineering_native_workspaces WHERE job_id=? AND "
                                             "(json_extract(payload,'$.state')!='RETIRED' OR "
                                             "json_extract(payload,'$.process_state')!='RETIRED') LIMIT 1", (job_id,)).fetchone() is not None
                if 'engineering_validation_resources' in tables:
                    from v14.engineering_validation_resources import blocked
                    unresolved |= blocked(db, task)
                deletion = db.execute('SELECT command_id,plan_json,status FROM gateway_job_deletion_intents WHERE job_id=?',
                                      (job_id,)).fetchone() if 'gateway_job_deletion_intents' in tables else None
                cleanup = dict(command_id=deletion[0], state=deletion[2], registered_workspaces=len(json.loads(deletion[1])),
                               logical_rows_removed=False) if deletion else None
                return unresolved, cleanup
            reconcile, removal_cleanup = self.store.conversations.read(uncertain)
            if outcome in {'confirmed', 'already_terminal'}:
                retention = self._retention(self.retention_policy(), task, self.store.now())
        return dict(gateway_id=gateway, principal_id=principal, job_kind=kind, job=job, read_only=True,
                    control_target=target, cancel_available=target is not None and outcome == 'unconfirmed',
                    removal_available=outcome in {'confirmed', 'already_terminal'} and not (retention or {}).get('blocked', False),
                    retention=retention, cancellation_outcome=outcome,
                    removal_cleanup=removal_cleanup,
                    cancellation_scope='local_execution' if kind != 'copilot' else 'unsupported',
                    reconciliation_required=reconcile,
                    reconciliation_action=('Inspect the original client-tool handoff and its tool result receipts; stopping local continuation does not cancel or reverse a remote tool.' if kind == 'generation' else
                                           'Inspect the original operation outcomes and physical-process retirement receipts before deleting this task.') if reconcile else None)

    def listing(self, cursor=None, limit=100):
        """Bounded active-first pages across owners, with complete observed counts."""
        from v14.job_catalog import generation_summary, engineering_summary, copilot_summary
        if type(limit) is not int or not 1 <= limit <= 100:
            raise RetainedWorkError('invalid_retained_work_page', 'Use a bounded retained-work page.', 400)
        now = self.store.now()
        def read(db):
            gateway = self.store.conversations.identity(db)
            policy = self._retention_policy(db)
            scope = [gateway, 'local:manager', 'retained-work', policy['revision']]
            upper = db.execute('SELECT COALESCE(MAX(sequence),0) FROM gateway_catalog_keys').fetchone()[0]
            anchor = None
            if cursor:
                value = self.store.conversations.decode_cursor(db, cursor)
                anchor = value.get('anchor')
                if (value.get('scope') != scope or type(value.get('upper')) is not int or value['upper'] < 0 or
                        not isinstance(anchor, list) or len(anchor) != 2 or type(anchor[0]) is not int or anchor[0] not in (0, 1) or
                        type(anchor[1]) is not int or anchor[1] < 1):
                    raise RetainedWorkError('invalid_retained_work_page', 'Refresh this Gateway before reading more jobs.', 400)
                upper = value['upper']
            state_counts = dict.fromkeys(('running', 'queued', 'needs_attention', 'completed', 'failed', 'cancelled', 'other'), 0)
            def count(state, amount=1):
                state_counts[state if state in state_counts else 'other'] += amount
            items = []
            definitions = (
                ('generation', 'gateway_jobs', 'job_id', 'public_json', "LOWER(COALESCE(j.status,'')) NOT IN ('completed','failed','cancelled','canceled','interrupted')"),
                ('engineering', 'engineering_jobs', 'id', 'data', "j.state NOT IN ('COMPLETED','CANCELLED','FAILED')"),
                ('copilot', 'engineering_copilot_tasks', 'id', 'data', "j.state NOT IN ('COMPLETED','FAILED','CANCELLED','REJECTED')"))
            for kind, table, key, data, active in definitions:
                if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)).fetchone():
                    continue
                if kind == 'generation':
                    for row in db.execute("SELECT status,json_extract(public_json,'$.scheduling_state'),COUNT(*) FROM gateway_jobs GROUP BY 1,2"):
                        count(generation_summary(dict(job_id='', status=row[0], scheduling_state=row[1]), now)['state'], row[2])
                    extra = ',j.status,j.job_id'
                elif kind == 'engineering':
                    for row in db.execute("SELECT state,lease,json_extract(data,'$.provider_wait.retry_at') FROM engineering_jobs"):
                        phase, lease, retry = row
                        waiting = type(retry) in (int, float) and retry > now
                        state = ('completed' if phase == 'COMPLETED' else 'cancelled' if phase == 'CANCELLED' else 'failed' if phase == 'FAILED' else
                                 'needs_attention' if phase in {'NEEDS_INPUT', 'MERGE_READY', 'CANCELLING'} else 'running' if lease and not waiting else 'queued')
                        count(state)
                    extra = ',j.state,j.revision,j.lease'
                else:
                    for phase, amount in db.execute('SELECT state,COUNT(*) FROM engineering_copilot_tasks GROUP BY state'):
                        count({'ACCEPTED': 'queued', 'QUEUED': 'queued', 'IN_PROGRESS': 'running', 'DISPATCHING': 'running',
                               'COMPLETED': 'completed', 'CANCELLED': 'cancelled', 'FAILED': 'failed', 'TIMED_OUT': 'failed',
                               'REJECTED': 'failed'}.get(phase, 'needs_attention'), amount)
                    extra = ''
                query = ('SELECT j.' + data + ',c.sequence,(' + active + ')' + extra + ' FROM ' + table + ' j '
                         'JOIN gateway_catalog_keys c ON c.job_kind=? AND c.job_id=j.' + key + ' WHERE c.sequence<=?')
                params = [kind, upper]
                if anchor:
                    query += ' AND ((' + active + '),c.sequence)<(?,?)'
                    params.extend(anchor)
                query += ' ORDER BY (' + active + ') DESC,c.sequence DESC LIMIT ?'
                params.append(limit + 1)
                for row in db.execute(query, params):
                    saved = json.loads(row[0])
                    if kind == 'generation':
                        if saved.setdefault('job_id', row[4]) != row[4]:
                            raise RetainedWorkError('retained_work_identity_changed', 'The retained job identity cannot be verified.')
                        saved['status'] = row[3]
                        saved['principal_id'] = self.generation_owner(saved['job_id'], saved, db)
                        item = generation_summary(saved, now)
                        item['title'] = str(saved.get('model') or 'Chat')[:160]
                    elif kind == 'engineering':
                        from v14.engineering_cold_history import job_payload
                        saved = job_payload(db, row[0])
                        saved.update(state=row[3], revision=row[4])
                        item = engineering_summary(saved, row[5], now)
                        item['title'] = saved['request']['repository']
                        if not row[2]:
                            item['retention'] = self._retention(policy, saved, now)
                    else:
                        item = copilot_summary(saved, now)
                    # This list is observation, never a transferable approval or
                    # an adopted client identity. Stop requires a fresh target.
                    item['allowed_actions'] = ['open'] + (['cancel'] if kind != 'copilot' and row[2] and item.get('principal_id') and not item.get('cancellation_requested') else [])
                    item.update(read_only=True, _order=[row[2], row[1]])
                    items.append(item)
            items.sort(key=lambda item: item['_order'], reverse=True)
            more, page = len(items) > limit, items[:limit]
            next_cursor = self.store.conversations.encode_cursor(db, dict(scope=scope, upper=upper, anchor=page[-1]['_order'])) if more else None
            for item in page:
                item.pop('_order')
            return dict(gateway_id=gateway, scope='local_supervisor', items=page, has_more=more, next_cursor=next_cursor,
                        counts_complete=True, state_counts=state_counts, server_now=now, retention_policy=policy)
        return self.store.conversations.read(read)

    def _receipt(self, command_id):
        def read(db):
            if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_job_admin_commands'").fetchone():
                return None
            row = db.execute('SELECT job_id,fingerprint,receipt_json FROM gateway_job_admin_commands WHERE command_id=?', (command_id,)).fetchone()
            return (row[0], row[1], json.loads(row[2])) if row else None
        return self.store.conversations.read(read)

    def _record(self, receipt, fingerprint):
        def record(db):
            self.schema(db)
            old = db.execute('SELECT job_id,fingerprint,receipt_json FROM gateway_job_admin_commands WHERE command_id=?', (receipt['command_id'],)).fetchone()
            if old:
                if tuple(old[:2]) != (receipt['job_id'], fingerprint):
                    raise RetainedWorkError('cancel_command_changed', 'A cancellation command cannot change its original job target.')
                return json.loads(old[2])
            db.execute('INSERT INTO gateway_job_admin_commands VALUES(?,?,?,?)',
                       (receipt['command_id'], receipt['job_id'], fingerprint, json.dumps(receipt)))
            return None
        return self.store.tx(record)

    def _settle(self, receipt, fingerprint):
        # Only the first dispatcher may settle its intent. Repeated commands and
        # rejected targets cannot overwrite a previously retained outcome.
        self.store.tx(lambda db: db.execute("UPDATE gateway_job_admin_commands SET receipt_json=? WHERE command_id=? AND fingerprint=? AND json_extract(receipt_json,'$.status')='INTENT_RECORDED'",
                                           (json.dumps(receipt), receipt['command_id'], fingerprint)))

    def response(self, receipt):
        current = self.read(receipt['job_id'])
        target = receipt['target']
        bound = current and all(current.get(key) == target[key] for key in ('gateway_id', 'principal_id', 'job_kind'))
        if bound and target['job_kind'] == 'generation':
            bound = current['job'].get('generation') == target['generation']
        return dict(gateway_id=target['gateway_id'], principal_id=target['principal_id'],
                    job_id=receipt['job_id'], job_kind=target['job_kind'], command_id=receipt['command_id'],
                    dispatch_state=receipt.get('dispatch_state', 'unconfirmed'),
                    cancellation_outcome=current['cancellation_outcome'] if bound else 'unconfirmed',
                    removal_available=current['removal_available'] if bound else False,
                    cancellation_scope='local_execution', reconciliation_required=current['reconciliation_required'] if bound else True,
                    reconciliation_action=current['reconciliation_action'] if bound else 'Read the original job and operation receipts before another action.',
                    job=current['job'] if bound else None, receipt=receipt)

    def receipt(self, job_id, command_id):
        self.validate_id(job_id)
        if not isinstance(command_id, str) or not COMMAND_ID.fullmatch(command_id):
            raise RetainedWorkError('invalid_cancel_command', 'Choose the original cancellation command.', 400)
        record = self._receipt(command_id)
        if record is None or record[0] != job_id:
            raise RetainedWorkError('cancel_command_not_found', 'This cancellation command is not retained.', 404)
        return self.response(record[2])

    def cancel(self, job_id, payload):
        self.validate_id(job_id)
        if not isinstance(payload, dict) or set(payload) != TARGET_FIELDS | {'command_id'}:
            raise RetainedWorkError('invalid_cancel_command', 'Read the exact retained job before stopping it.', 400)
        command = payload['command_id']
        target = {key: payload[key] for key in TARGET_FIELDS}
        if (not isinstance(command, str) or not COMMAND_ID.fullmatch(command) or
                any(not isinstance(target[key], str) or not target[key] or len(target[key]) > 512 for key in ('gateway_id', 'principal_id')) or
                target['job_kind'] not in {'engineering', 'generation'} or type(target['revision']) is not int or target['revision'] < 0 or
                (target['job_kind'] == 'engineering' and target['generation'] is not None) or
                (target['job_kind'] == 'generation' and (not isinstance(target['generation'], str) or not 0 < len(target['generation']) <= 128))):
            raise RetainedWorkError('invalid_cancel_command', 'Read the exact retained job before stopping it.', 400)
        if target['gateway_id'] != self.store.conversations.gateway_id():
            raise RetainedWorkError('retained_work_identity_changed', 'The selected Gateway installation changed.')
        fingerprint = hashlib.sha256(json.dumps([job_id, target], sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        old = self._receipt(command)
        if old is not None:
            if old[:2] != (job_id, fingerprint):
                raise RetainedWorkError('cancel_command_changed', 'A cancellation command cannot change its original job target.')
            return self.response(old[2])
        intent = dict(schema_version=1, actor='local:manager', command_id=command, job_id=job_id,
                      target=target, status='INTENT_RECORDED', dispatch_state='unconfirmed', cancellation_outcome='unconfirmed',
                      accepted_at=self.store.now())
        def reject(code, message, status=409, *, recorded=False):
            refused = dict(intent, status='NOT_DISPATCHED', dispatch_state='not_dispatched',
                           error_code=code, message=message, observed_at=self.store.now())
            if recorded:
                self._settle(refused, fingerprint)
            else:
                old = self._record(refused, fingerprint)
                if old is not None:
                    return self.response(old)
            raise RetainedWorkError(code, message, status)
        kind = 'engineering' if re.fullmatch(r'eng_[a-f0-9]{32}', job_id) else 'copilot' if re.fullmatch(r'cp_[a-f0-9]{32}', job_id) else 'generation'
        if target['job_kind'] != kind:
            return reject('retained_work_changed', 'The original job kind changed. Read it before confirming Stop.')
        # Generation progress and worker replacement use this same lock. Never
        # signal a different generation between target verification and Stop.
        lock = self.runtime.job_registry_lock if target['job_kind'] == 'generation' else nullcontext()
        with lock:
            if target['job_kind'] == 'generation':
                self.runtime.ensure_gateway_job_loaded(job_id)
            observed = self.read(job_id)
            if observed is None:
                return reject('retained_work_not_found', 'The original job is not retained.', 404)
            if observed['control_target'] != target:
                return reject('retained_work_changed', 'The original job changed. Read it before confirming Stop.')
            if target['job_kind'] == 'generation':
                live = self.runtime.job_registry.get(job_id)
                if not live or live.get('generation') != target['generation']:
                    return reject('retained_work_changed', 'The original worker generation changed.')
            repeated = self._record(intent, fingerprint)
            if repeated is not None:
                return self.response(repeated)
            if observed['cancellation_outcome'] == 'unconfirmed':
                if target['job_kind'] == 'engineering':
                    from v14.engineering import EngineeringControlRejected
                    try:
                        self.store.control(job_id, target['principal_id'], 'cancel', target['revision'])
                    except EngineeringControlRejected:
                        return reject('retained_work_changed', 'The original job changed before Stop was applied. Read it before confirming again.', recorded=True)
                else:
                    self.runtime.cancel_gateway_job(job_id)
            current = self.response(intent)
            final = dict(intent, status='OBSERVED', cancellation_outcome=current['cancellation_outcome'],
                         observed_state=(current['job'] or {}).get('state', (current['job'] or {}).get('status')),
                         observed_at=self.store.now())
            self._settle(final, fingerprint)
            return self.response(final)

    def require_unused_intent_source(self, db, job_id, principal):
        """Keep accepted restrictions until every dependent task has stopped.

        Only active jobs for this original owner are roots. Their bounded source
        chains are read through the normal authenticated cold-history owner; raw
        tombstones cannot prove that an earlier restriction is no longer used.
        """
        from v14.engineering_intent import local_lineage, MAX_LINEAGE_DEPTH
        roots = db.execute("SELECT id FROM engineering_jobs WHERE principal=? AND id<>? "
                           "AND (state NOT IN ('COMPLETED','CANCELLED','FAILED') OR lease IS NOT NULL)",
                           (principal, job_id)).fetchall()
        if len(roots) > 32:
            raise RetainedWorkError('retained_work_dependency_unverified',
                                    'Active task dependencies exceed the retained admission bound. Stop them before deleting history.')
        for root in roots:
            current_id, visited = root[0], set()
            try:
                while current_id is not None:
                    if current_id == job_id:
                        raise RetainedWorkError('retained_work_dependency_active',
                                                'A continuing task still needs this accepted intent. Finish or stop that task before deleting its history.')
                    if current_id in visited or len(visited) > MAX_LINEAGE_DEPTH:
                        raise ValueError('Invalid accepted-intent ancestry')
                    visited.add(current_id)
                    current = self.store.get_in_transaction(db, current_id, principal)
                    if current is None:
                        raise ValueError('Missing accepted-intent source')
                    if len(visited) == 1:
                        self.store._verify_intent_lineage(db, current)
                    lineage = local_lineage(current)
                    current_id = lineage['source_job_id'] if lineage else None
            except RetainedWorkError:
                raise
            except Exception as error:
                raise RetainedWorkError('retained_work_dependency_unverified',
                                        'The accepted intent needed by an active task could not be verified. Stop that task before deleting history.') from error

    def remove(self, job_id, payload):
        """Purge one confirmed terminal engineering task from the local journal.

        This is a local-supervisor action, not task authority. It refuses active,
        leased, uncertain-operation and non-engineering work. The retained receipt
        contains hashes and counts only, so a successful retry cannot resurrect or
        disclose the deleted task identity.
        """
        self.validate_id(job_id)
        if not isinstance(payload, dict) or set(payload) != DELETE_FIELDS:
            raise RetainedWorkError('invalid_removal_command', 'Read the exact terminal task before confirming deletion.', 400)
        command = payload['command_id']
        target = {key: payload[key] for key in TARGET_FIELDS}
        if (not isinstance(command, str) or not COMMAND_ID.fullmatch(command) or
                payload['confirmation'] != 'delete-terminal-task' or
                target['job_kind'] != 'engineering' or target['generation'] is not None or
                any(not isinstance(target[key], str) or not target[key] or len(target[key]) > 512
                    for key in ('gateway_id', 'principal_id')) or
                type(target['revision']) is not int or target['revision'] < 0):
            raise RetainedWorkError('invalid_removal_command', 'Read the exact terminal task before confirming deletion.', 400)
        if target['gateway_id'] != self.store.conversations.gateway_id():
            raise RetainedWorkError('retained_work_identity_changed', 'The selected Gateway installation changed.')
        job_hash = hashlib.sha256(job_id.encode()).hexdigest()
        fingerprint = hashlib.sha256(json.dumps([job_hash, target], sort_keys=True, separators=(',', ':')).encode()).hexdigest()

        def prior_receipt(db):
            self.schema(db)
            old = db.execute('SELECT job_hash,fingerprint,receipt_json FROM gateway_job_deletion_receipts WHERE command_id=?',
                             (command,)).fetchone()
            if old:
                if tuple(old[:2]) != (job_hash, fingerprint):
                    raise RetainedWorkError('removal_command_changed', 'A deletion command cannot change its original task target.')
                return json.loads(old[2])

        def terminal(db):
            row = db.execute('SELECT principal,state,revision,lease,data FROM engineering_jobs WHERE id=?', (job_id,)).fetchone()
            if row is None:
                raise RetainedWorkError('retained_work_not_found', 'The original task is not retained.', 404)
            if (row['principal'], row['revision']) != (target['principal_id'], target['revision']):
                raise RetainedWorkError('retained_work_changed', 'The terminal task changed. Read it before confirming deletion.')
            if row['state'] not in {'COMPLETED', 'CANCELLED', 'FAILED'} or row['lease'] is not None:
                raise RetainedWorkError('retained_work_not_terminal', 'Stop the task and confirm its terminal state before deletion.')
            # A hold or extension may have been installed after the supervisor's
            # preview or after the cleanup intent committed. Read the policy and
            # terminal timestamps in both admission and physical-purge transactions.
            if self.store.conversations.identity(db) != target['gateway_id']:
                raise RetainedWorkError('retained_work_identity_changed', 'The selected Gateway installation changed.')
            task = json.loads(row['data'])
            retention = self._retention(self._retention_policy(db), task, self.store.now())
            if retention['blocked']:
                raise RetainedWorkError(retention['reason'], 'The local retention policy prevents removing this task.')
            self.require_unused_intent_source(db, job_id, row['principal'])
            operations = db.execute(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='engineering_operations'"
            ).fetchone()
            if operations and db.execute(
                    "SELECT 1 FROM engineering_operations WHERE job_id=? AND state!='COMPLETED' LIMIT 1",
                    (job_id,)).fetchone():
                raise RetainedWorkError('retained_work_reconciliation_required',
                                        'Reconcile every dispatched operation before deleting this task.')
            task = self.store.get_in_transaction(db, job_id, row['principal'])
            from v14.engineering_validation_resources import blocked
            if blocked(db, task):
                raise RetainedWorkError('retained_work_reconciliation_required',
                                        'Confirm the original physical validation resources retired before deleting this task.')
            if (not isinstance(task.get('conversation_id'), str) or not task['conversation_id'] or
                    not isinstance(task.get('command_id'), str) or not task['command_id']):
                raise RetainedWorkError('retained_work_removal_incomplete',
                                        'The task conversation identity cannot be safely removed.')
            return row, task, retention

        def prepare(db):
            old = prior_receipt(db)
            if old:
                return
            _, task, _ = terminal(db)
            from v14.workspace_git_retention import cleanup_plan
            try:
                plan = cleanup_plan(db, task)
            except (ValueError, OSError) as error:
                raise RetainedWorkError('retained_work_native_cleanup_unconfirmed',
                                        'Native workspace ownership or retirement is unconfirmed. The task is retained.') from error
            previous = db.execute('SELECT command_id,job_id,fingerprint,plan_json FROM gateway_job_deletion_intents '
                                  'WHERE command_id=? OR job_id=?', (command, job_id)).fetchall()
            raw = json.dumps(plan, sort_keys=True, separators=(',', ':'))
            if previous:
                if len(previous) != 1 or tuple(previous[0]) != (command, job_id, fingerprint, raw):
                    raise RetainedWorkError('removal_command_changed',
                                            'Retry the original deletion command and its unchanged task target.')
                return
            db.execute('INSERT INTO gateway_job_deletion_intents VALUES(?,?,?,?,?)',
                       (command, job_id, fingerprint, raw, 'PENDING'))

        # Commit the exact private cleanup plan before touching any checkout.
        # A crash during removal leaves the original task and plan retryable.
        self.store.tx(prepare)

        def purge(db):
            old = prior_receipt(db)
            if old:
                return old
            row, task, retention = terminal(db)
            from v14.workspace_git_retention import cleanup_plan, remove_workspaces
            intent = db.execute('SELECT fingerprint,plan_json FROM gateway_job_deletion_intents '
                                'WHERE command_id=? AND job_id=?', (command, job_id)).fetchone()
            if not intent or intent[0] != fingerprint:
                raise RetainedWorkError('removal_command_changed', 'The original deletion intent is unavailable.')
            plan = json.loads(intent[1])
            try:
                if cleanup_plan(db, task) != plan:
                    raise ValueError('Native workspace ownership changed during deletion')
                physical_cleanup = remove_workspaces(plan)
            except (ValueError, OSError) as error:
                # Commit failure status without deleting any logical evidence.
                # Partial filesystem removal is idempotent under the same plan.
                db.execute("UPDATE gateway_job_deletion_intents SET status='FAILED' WHERE command_id=?", (command,))
                return {'native_cleanup_failed': True}

            db.execute('PRAGMA secure_delete=ON')
            artifact_ids = [item[0] for item in db.execute('SELECT id FROM engineering_artifacts WHERE job_id=?', (job_id,))]
            # Append-only guards protect normal execution. This exact local purge
            # removes their rows in the same transaction, then restores the guards.
            db.execute('DROP TRIGGER IF EXISTS engineering_evidence_no_delete')
            db.execute('DROP TRIGGER IF EXISTS engineering_ownership_no_delete')
            removed = 0
            conversation_id, command_id = task.get('conversation_id'), task.get('command_id')
            if (not isinstance(conversation_id, str) or not conversation_id or
                    not isinstance(command_id, str) or not command_id):
                raise RetainedWorkError('retained_work_removal_incomplete',
                                        'The task conversation identity cannot be safely removed.')
            other_commands = db.execute(
                'SELECT 1 FROM gateway_commands WHERE conversation_id=? AND job_id<>? LIMIT 1',
                (conversation_id, job_id)).fetchone()
            if other_commands is None:
                message_ids = [item[0] for item in db.execute(
                    'SELECT id FROM gateway_messages WHERE conversation_id=?', (conversation_id,))]
                # Remove every conversation-scoped projection only when no other
                # accepted task shares it. This includes metadata added by newer
                # schemas without teaching this version each table name.
                for table_row in db.execute(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").fetchall():
                    table = table_row[0]
                    columns = {column[1] for column in db.execute(
                        'PRAGMA table_info("' + table.replace('"', '""') + '")')}
                    if 'conversation_id' in columns:
                        quoted = '"' + table.replace('"', '""') + '"'
                        removed += db.execute('DELETE FROM ' + quoted + ' WHERE conversation_id=?',
                                              (conversation_id,)).rowcount
                removed += db.execute('DELETE FROM gateway_conversation_catalog WHERE conversation_id=?',
                                      (conversation_id,)).rowcount
                removed += db.execute('DELETE FROM gateway_conversations WHERE id=?',
                                      (conversation_id,)).rowcount
            else:
                message_ids = [item[0] for item in db.execute(
                    'SELECT id FROM gateway_messages WHERE conversation_id=? AND turn_id=?',
                    (conversation_id, command_id))]
                removed += db.execute(
                    'DELETE FROM gateway_pending_instructions WHERE conversation_id=? AND command_id=?',
                    (conversation_id, command_id)).rowcount
                # A first task may have supplied the conversation title. Do not
                # retain that deleted objective when later tasks share the thread.
                db.execute("UPDATE gateway_conversations SET title='Retained conversation',active_kind=NULL,"
                           "active_job=NULL,history_complete=0,history_limitation='task_deleted' WHERE id=?",
                           (conversation_id,))
            for message_id in message_ids:
                removed += db.execute('DELETE FROM gateway_message_parts WHERE message_id=?', (message_id,)).rowcount
                removed += db.execute('DELETE FROM gateway_message_publications WHERE message_id=?', (message_id,)).rowcount
                removed += db.execute('DELETE FROM gateway_messages WHERE id=?', (message_id,)).rowcount
            for table_row in db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").fetchall():
                table = table_row[0]
                if table == 'gateway_job_deletion_receipts':
                    continue
                columns = {column[1] for column in db.execute('PRAGMA table_info("' + table.replace('"', '""') + '")')}
                quoted = '"' + table.replace('"', '""') + '"'
                if 'job_id' in columns:
                    removed += db.execute('DELETE FROM ' + quoted + ' WHERE job_id=?', (job_id,)).rowcount
                if {'parent_job_id', 'child_job_id'} & columns:
                    clauses = [name + '=?' for name in ('parent_job_id', 'child_job_id') if name in columns]
                    removed += db.execute('DELETE FROM ' + quoted + ' WHERE ' + ' OR '.join(clauses),
                                          tuple(job_id for _ in clauses)).rowcount
            for artifact_id in artifact_ids:
                removed += db.execute('DELETE FROM engineering_artifact_chunks WHERE artifact_id=?', (artifact_id,)).rowcount
            db.execute("UPDATE gateway_conversations SET active_kind=NULL,active_job=NULL,history_complete=0,"
                       "history_limitation='task_deleted' WHERE active_kind='engineering' AND active_job=?", (job_id,))
            removed += db.execute('DELETE FROM engineering_jobs WHERE id=?', (job_id,)).rowcount
            from v14.evidence import EvidenceLedger
            from v14.engineering_ownership import schema as ownership_schema
            EvidenceLedger.schema(db)
            ownership_schema(db)
            # Older databases already carry the ownership schema marker, so its
            # idempotent installer may return before restoring the purge guard.
            db.execute("CREATE TRIGGER IF NOT EXISTS engineering_ownership_no_delete "
                       "BEFORE DELETE ON engineering_ownership_history "
                       "BEGIN SELECT RAISE(ABORT,'Retain ownership history with its job'); END")
            remaining = 0
            for table_row in db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").fetchall():
                table = table_row[0]
                columns = {column[1] for column in db.execute('PRAGMA table_info("' + table.replace('"', '""') + '")')}
                if 'job_id' in columns and table != 'gateway_job_deletion_receipts':
                    quoted = '"' + table.replace('"', '""') + '"'
                    remaining += db.execute('SELECT COUNT(*) FROM ' + quoted + ' WHERE job_id=?', (job_id,)).fetchone()[0]
            if remaining:
                raise RetainedWorkError('retained_work_removal_incomplete', 'Task deletion left retained job rows.')
            receipt = {'schema_version': 1, 'actor': 'local:manager', 'command_id': command,
                       'job_id_sha256': job_hash, 'principal_sha256': hashlib.sha256(target['principal_id'].encode()).hexdigest(),
                       'terminal_state': row['state'], 'terminal_revision': row['revision'],
                       'deleted_at': self.store.now(), 'deleted_rows': removed,
                       'logical_rows_removed': True, 'sqlite_secure_delete': True,
                       'retention_revision': retention['revision'], 'minimum_days': retention['minimum_days'],
                       'native_workspace_cleanup': physical_cleanup,
                       'database_compaction': 'PENDING', 'wal_cleanup': 'PENDING',
                       'storage_media_erasure_guaranteed': False,
                       'external_backups_covered': False}
            db.execute('INSERT INTO gateway_job_deletion_receipts VALUES(?,?,?,?)',
                       (command, job_hash, fingerprint, json.dumps(receipt)))
            return receipt

        receipt = self.store.tx(purge)
        if receipt.get('native_cleanup_failed'):
            raise RetainedWorkError('retained_work_native_cleanup_incomplete',
                                    'Native workspace cleanup failed. The task and original deletion command are retained for retry.')
        # Rebuild pages that may contain superseded pre-deletion task revisions,
        # then remove their WAL frames. A retry repeats this bounded cleanup even
        # when only the hash-only deletion receipt remains.
        with self.runtime.durable_job_lock:
            db = self.runtime._durable_connect()
            try:
                db.execute('PRAGMA secure_delete=ON')
                db.execute('VACUUM')
                checkpoint = db.execute('PRAGMA wal_checkpoint(TRUNCATE)').fetchone()
            finally:
                db.close()
        result = dict(receipt, database_compaction='COMPLETE',
                      wal_cleanup='COMPLETE' if checkpoint and checkpoint[0] == 0 else 'PENDING')
        result.setdefault('native_workspace_cleanup', dict(state='NOT_RECORDED', registered_workspaces=None,
                          absent_workspaces=None, original_host_paths_only=True, storage_media_erasure_guaranteed=False))
        return {'deleted': True, 'job_id': job_id, 'receipt': result}
