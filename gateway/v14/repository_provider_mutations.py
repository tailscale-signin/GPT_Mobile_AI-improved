"""Durable provider-native branches, commits and draft proposals under one owner.

GitHub task leases/bindings are not reused for another provider. The existing
SQLite transaction and authenticated record cipher retain the exact intent and
one dispatch fence. Inspection/reconciliation can never execute a second POST.
"""
import json
import re
import time
import uuid

from v14.engineering_crypto import EngineeringCipher
from v14.repository_provider_access import (
    PrivateProviderSource, ProviderAccessError, REQUEST_ID, branch_name, digest,
)


MAX_OPERATIONS = 4096


class RepositoryProviderMutations:
    def __init__(self, access):
        self.access, self.store = access, access.store
        self.instance = uuid.uuid4().hex
        from v14.repository_provider_git import NativeProviderCandidate
        self.native_factory = NativeProviderCandidate

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS repository_provider_operations ('
                   'id TEXT PRIMARY KEY,principal TEXT NOT NULL,state TEXT NOT NULL,revision INTEGER NOT NULL,payload TEXT NOT NULL)')

    def tx(self, operation):
        def run(db):
            self.schema(db)
            return operation(db)
        return self.store.tx(run)

    @staticmethod
    def decode(db, operation_id, raw):
        return json.loads(EngineeringCipher.decrypt(db, 'provider-operation:' + operation_id, raw))

    def get(self, principal, operation_id):
        if not isinstance(operation_id, str) or not REQUEST_ID.fullmatch(operation_id):
            raise ProviderAccessError('PROVIDER_OPERATION_UNKNOWN', 404)
        self.access.authorized(principal)
        def read(db):
            row = db.execute('SELECT payload FROM repository_provider_operations WHERE id=? AND principal=?',
                             (operation_id, digest(principal))).fetchone()
            if row is None:
                raise ProviderAccessError('PROVIDER_OPERATION_UNKNOWN', 404)
            return self.decode(db, operation_id, row[0])
        return self.tx(read)

    @staticmethod
    def public(record, *, observed_now=False):
        keys = {'schema', 'operation_id', 'connection_id', 'connection_revision', 'provider', 'repository', 'account_id',
                'branch', 'commit_sha', 'state', 'revision', 'dispatched', 'acknowledged', 'remote_state_verified',
                'observed_at_ms', 'verified_at_ms', 'error_code', 'request_receipts', 'operation', 'candidate_sha',
                'candidate_tree_sha', 'changes_sha256', 'proposal_id', 'proposal_url', 'draft',
                'repository_id', 'target_branch', 'base_sha'}
        result = {key: value for key, value in record.items() if key in keys}
        scope = {'commit_changes': 'COMMIT_ONLY', 'open_draft_proposal': 'DRAFT_PROPOSAL_ONLY'}.get(
            record.get('operation'), 'CREATE_BRANCH_ONLY')
        result.update(completion_scope=scope, replay_permitted=False,
                      last_observation_verified=record['remote_state_verified'],
                      remote_state_verified=record['remote_state_verified'] and observed_now,
                      observation_current=observed_now)
        return result

    def save(self, record, state, **fields):
        transitions = {'PREPARED': {'BUILT', 'DISPATCHED', 'BLOCKED'}, 'BUILT': {'DISPATCHED', 'BLOCKED'},
                       'DISPATCHED': {'ACKNOWLEDGED', 'VERIFIED', 'UNKNOWN'},
                       'ACKNOWLEDGED': {'VERIFIED', 'UNKNOWN'},
                       'UNKNOWN': {'VERIFIED', 'UNKNOWN'}, 'VERIFIED': {'VERIFIED', 'UNKNOWN'}, 'BLOCKED': set()}
        if state not in transitions[record['state']]:
            raise ProviderAccessError('PROVIDER_OPERATION_STATE_CHANGED', 409)
        updated = dict(record, **fields, state=state, revision=record['revision'] + 1,
                       observed_at_ms=int(time.time() * 1000))
        def write(db):
            row = db.execute('SELECT state,revision,payload FROM repository_provider_operations WHERE id=? AND principal=?',
                             (record['operation_id'], digest(record['principal']))).fetchone()
            if row is None or row[0] != record['state'] or row[1] != record['revision']:
                raise ProviderAccessError('PROVIDER_OPERATION_STATE_CHANGED', 409)
            previous = self.decode(db, record['operation_id'], row[2])
            if previous != record or state == 'DISPATCHED' and previous['owner_instance'] != self.instance:
                raise ProviderAccessError('PROVIDER_OPERATION_OWNER_CHANGED', 409)
            payload = EngineeringCipher.encrypt(db, 'provider-operation:' + record['operation_id'], json.dumps(updated, sort_keys=True))
            db.execute('UPDATE repository_provider_operations SET state=?,revision=?,payload=? WHERE id=?',
                       (state, updated['revision'], payload, record['operation_id']))
        self.tx(write)
        record.update(updated)

    def claim(self, record):
        def accept(db):
            existing = db.execute('SELECT principal,payload FROM repository_provider_operations WHERE id=?',
                                  (record['operation_id'],)).fetchone()
            if existing:
                if existing[0] != digest(record['principal']):
                    raise ProviderAccessError('PROVIDER_OPERATION_UNKNOWN', 404)
                retained = self.decode(db, record['operation_id'], existing[1])
                if retained['request_digest'] != record['request_digest']:
                    raise ProviderAccessError('PROVIDER_OPERATION_IDENTITY_CHANGED', 409)
                return retained, False
            if db.execute('SELECT COUNT(*) FROM repository_provider_operations').fetchone()[0] >= MAX_OPERATIONS:
                raise ProviderAccessError('PROVIDER_OPERATION_JOURNAL_FULL', 503)
            encoded = EngineeringCipher.encrypt(db, 'provider-operation:' + record['operation_id'], json.dumps(record, sort_keys=True))
            db.execute('INSERT INTO repository_provider_operations VALUES(?,?,?,?,?)',
                       (record['operation_id'], digest(record['principal']), record['state'], 0, encoded))
            return record, True
        return self.tx(accept)

    def submit(self, principal, connection_id, request):
        if (not isinstance(request, dict) or set(request) != {'operation_id', 'connection_revision', 'branch', 'commit_sha'}
                or not isinstance(request['operation_id'], str) or not REQUEST_ID.fullmatch(request['operation_id'])
                or not branch_name(request['branch']) or not isinstance(request['commit_sha'], str)
                or not re.fullmatch(r'[a-f0-9]{40}', request['commit_sha'])):
            raise ProviderAccessError('PROVIDER_MUTATION_INVALID', 400)
        row, revision, token, guard = self.access.bind(principal, connection_id, request['connection_revision'])
        prefix = row.get('create_branch_prefix')
        if not prefix or not request['branch'].startswith(prefix):
            raise ProviderAccessError('PROVIDER_MUTATION_NOT_GRANTED', 403)
        record = {'schema': 'gateway.repository-provider-operation.v1', 'operation_id': request['operation_id'],
                  'operation': 'create_branch',
                  'principal': principal, 'connection_id': connection_id, 'connection_revision': revision,
                  'provider': row['provider'], 'repository': row['repository'], 'account_id': row['account_id'],
                  'branch': request['branch'], 'commit_sha': request['commit_sha'],
                  'request_digest': digest([principal, connection_id, request]), 'owner_instance': self.instance,
                  'state': 'PREPARED', 'revision': 0, 'dispatched': False, 'acknowledged': False,
                  'remote_state_verified': False, 'observed_at_ms': int(time.time() * 1000)}
        if not self.access.admission.acquire(blocking=False):
            raise ProviderAccessError('PROVIDER_CAPACITY_OCCUPIED', 429)
        try:
            record, created = self.claim(record)
            if not created:
                guard()
                return self.public(record)
            selected = dict(provider=row['provider'], repository=row['repository'], commit_sha=request['commit_sha'],
                            action='create_branch', path=request['branch'], provider_request_id=request['operation_id'])
            observer = None
            try:
                observer = self.access.receipts.begin_provider(principal, selected, digest([principal, connection_id, revision]))
                reader = PrivateProviderSource(row, guard, observer, token, self.access.request)
                reader.verify_account()
                reader.verify_commit(request['commit_sha'])
                if reader.branch(request['branch'], missing_ok=True) is not None:
                    raise ProviderAccessError('PROVIDER_BRANCH_ALREADY_EXISTS', 409)
                def dispatch():
                    guard()
                    self.save(record, 'DISPATCHED', dispatched=True)
                reader.create_branch(request['branch'], request['commit_sha'], dispatch, post=self.access.post)
                self.save(record, 'ACKNOWLEDGED', acknowledged=True)
                # Acknowledgement is kept separately from the independent remote
                # state observation. Neither promotes the containing feature/task.
                if reader.branch(request['branch']) != request['commit_sha']:
                    raise ProviderAccessError('PROVIDER_BRANCH_CHANGED', 409)
                reader.verify_account()
                guard()
                self.save(record, 'VERIFIED', acknowledged=True, remote_state_verified=True,
                          verified_at_ms=int(time.time() * 1000),
                          request_receipts=self.access.receipts.page(observer.identity, 0, 100))
            except BaseException as error:
                code = error.code if isinstance(error, ProviderAccessError) else 'PROVIDER_OPERATION_UNCONFIRMED'
                if record['state'] in {'PREPARED', 'DISPATCHED', 'ACKNOWLEDGED'}:
                    self.save(record, 'UNKNOWN' if record['dispatched'] else 'BLOCKED',
                              remote_state_verified=False, error_code=code)
                if not isinstance(error, Exception):
                    raise
            finally:
                if observer is not None:
                    observer.end()
            guard()
            return self.public(record, observed_now=record['state'] == 'VERIFIED')
        finally:
            self.access.admission.release()

    def commit(self, principal, connection_id, request):
        from v14.repository_provider_git import changes
        fields = {'operation_id', 'connection_revision', 'branch', 'commit_sha', 'changes', 'message'}
        if (not isinstance(request, dict) or set(request) != fields
                or not isinstance(request['operation_id'], str) or not REQUEST_ID.fullmatch(request['operation_id'])
                or not branch_name(request['branch']) or not isinstance(request['commit_sha'], str)
                or not re.fullmatch(r'[a-f0-9]{40}', request['commit_sha'])):
            raise ProviderAccessError('PROVIDER_MUTATION_INVALID', 400)
        scan = changes(request)
        row, revision, token, guard = self.access.bind(principal, connection_id, request['connection_revision'])
        prefix = row.get('commit_branch_prefix')
        if not prefix or not request['branch'].startswith(prefix):
            raise ProviderAccessError('PROVIDER_MUTATION_NOT_GRANTED', 403)
        record = {'schema': 'gateway.repository-provider-operation.v1', 'operation': 'commit_changes',
                  'operation_id': request['operation_id'], 'principal': principal, 'connection_id': connection_id,
                  'connection_revision': revision, 'provider': row['provider'], 'repository': row['repository'],
                  'account_id': row['account_id'], 'branch': request['branch'], 'commit_sha': request['commit_sha'],
                  'request_digest': digest([principal, connection_id, 'commit_changes', request]), 'request': request,
                  'owner_instance': self.instance, 'state': 'PREPARED', 'revision': 0, 'dispatched': False,
                  'acknowledged': False, 'remote_state_verified': False, 'secret_scan': scan,
                  'observed_at_ms': int(time.time() * 1000)}
        if not self.access.admission.acquire(blocking=False):
            raise ProviderAccessError('PROVIDER_CAPACITY_OCCUPIED', 429)
        try:
            record, created = self.claim(record)
            if not created:
                guard()
                return self.public(record)
            observer = None
            try:
                selected = dict(provider=row['provider'], repository=row['repository'], commit_sha=request['commit_sha'],
                                action='commit_changes', path=request['branch'], provider_request_id=request['operation_id'])
                observer = self.access.receipts.begin_provider(principal, selected, digest([principal, connection_id, revision]))
                reader = PrivateProviderSource(row, guard, observer, token, self.access.request)
                reader.verify_account()
                if reader.branch(request['branch']) != request['commit_sha']:
                    raise ProviderAccessError('PROVIDER_BRANCH_CHANGED', 409)
                root = self.store.tx(lambda db: EngineeringCipher.key_path(db).parent / 'provider-candidates')
                with self.native_factory(root, row, token, guard) as candidate:
                    with observer.context('PRIVATE_PROVIDER_GIT_FETCH', '/' + row['repository'], method='GIT_FETCH'):
                        built = candidate.build(request)
                    self.save(record, 'BUILT', **built)
                    reader.verify_account()
                    if reader.branch(request['branch']) != request['commit_sha']:
                        raise ProviderAccessError('PROVIDER_BRANCH_CHANGED', 409)
                    def dispatch():
                        guard()
                        self.save(record, 'DISPATCHED', dispatched=True)
                    with observer.context('PRIVATE_PROVIDER_GIT_PUSH', '/' + row['repository'], method='GIT_PUSH'):
                        candidate.push(request['branch'], request['commit_sha'], built['candidate_sha'], dispatch)
                    self.save(record, 'ACKNOWLEDGED', acknowledged=True)
                if reader.branch(request['branch']) != record['candidate_sha']:
                    raise ProviderAccessError('PROVIDER_BRANCH_CHANGED', 409)
                reader.verify_account()
                guard()
                self.save(record, 'VERIFIED', remote_state_verified=True, verified_at_ms=int(time.time() * 1000),
                          request_receipts=self.access.receipts.page(observer.identity, 0, 100))
            except BaseException as error:
                code = error.code if isinstance(error, ProviderAccessError) else 'PROVIDER_OPERATION_UNCONFIRMED'
                if record['state'] in {'PREPARED', 'BUILT', 'DISPATCHED', 'ACKNOWLEDGED'}:
                    self.save(record, 'UNKNOWN' if record['dispatched'] else 'BLOCKED',
                              remote_state_verified=False, error_code=code)
                if not isinstance(error, Exception):
                    raise
            finally:
                if observer is not None:
                    observer.end()
            guard()
            return self.public(record, observed_now=record['state'] == 'VERIFIED')
        finally:
            self.access.admission.release()

    def status(self, principal, connection_id, operation_id):
        record = self.get(principal, operation_id)
        if record['connection_id'] != connection_id:
            raise ProviderAccessError('PROVIDER_OPERATION_UNKNOWN', 404)
        self.access.bind(principal, connection_id, record['connection_revision'])
        return self.public(record)

    def propose(self, principal, connection_id, request):
        from v14.repository_provider_proposals import ProviderProposals, proposal_request
        fields = {'operation_id', 'connection_revision', 'branch', 'commit_sha', 'target_branch',
                  'base_sha', 'title', 'description'}
        if (not isinstance(request, dict) or set(request) != fields
                or not isinstance(request['operation_id'], str) or not REQUEST_ID.fullmatch(request['operation_id'])
                or not branch_name(request['branch']) or not isinstance(request['commit_sha'], str)
                or not re.fullmatch(r'[a-f0-9]{40}', request['commit_sha'])):
            raise ProviderAccessError('PROVIDER_MUTATION_INVALID', 400)
        proposal_request(request)
        row, revision, token, guard = self.access.bind(principal, connection_id, request['connection_revision'])
        prefix = row.get('proposal_branch_prefix')
        if (not prefix or not request['branch'].startswith(prefix)
                or request['target_branch'] not in row['proposal_target_branches']):
            raise ProviderAccessError('PROVIDER_MUTATION_NOT_GRANTED', 403)
        record = {'schema': 'gateway.repository-provider-operation.v1', 'operation': 'open_draft_proposal',
                  'operation_id': request['operation_id'], 'principal': principal, 'connection_id': connection_id,
                  'connection_revision': revision, 'provider': row['provider'], 'repository': row['repository'],
                  'account_id': row['account_id'], 'branch': request['branch'], 'commit_sha': request['commit_sha'],
                  'target_branch': request['target_branch'], 'base_sha': request['base_sha'],
                  'request_digest': digest([principal, connection_id, 'open_draft_proposal', request]), 'request': request,
                  'owner_instance': self.instance, 'state': 'PREPARED', 'revision': 0, 'dispatched': False,
                  'acknowledged': False, 'remote_state_verified': False, 'observed_at_ms': int(time.time() * 1000)}
        if not self.access.admission.acquire(blocking=False):
            raise ProviderAccessError('PROVIDER_CAPACITY_OCCUPIED', 429)
        try:
            record, created = self.claim(record)
            if not created:
                guard()
                return self.public(record)
            observer = None
            try:
                selected = dict(provider=row['provider'], repository=row['repository'], commit_sha=request['commit_sha'],
                                action='open_draft_proposal', path=request['branch'], provider_request_id=request['operation_id'])
                observer = self.access.receipts.begin_provider(principal, selected, digest([principal, connection_id, revision]))
                reader = ProviderProposals(row, guard, observer, token, self.access.request)
                reader.verify_account()
                repository_id = reader.repository_id()
                reader.verify_refs(request)
                if reader.find(request, repository_id) is not None:
                    raise ProviderAccessError('PROVIDER_PROPOSAL_ALREADY_EXISTS', 409)
                self.save(record, 'BUILT', repository_id=repository_id)
                reader.verify_account()
                reader.verify_refs(request)
                if reader.repository_id() != repository_id:
                    raise ProviderAccessError('PROVIDER_REPOSITORY_CHANGED', 409)
                def dispatch():
                    guard()
                    self.save(record, 'DISPATCHED', dispatched=True)
                result = reader.create(request, repository_id, dispatch, post=self.access.post)
                self.save(record, 'ACKNOWLEDGED', acknowledged=True, **result)
                result = reader.get(result['proposal_id'], request, repository_id)
                reader.verify_refs(request)
                reader.verify_account()
                if reader.repository_id() != repository_id:
                    raise ProviderAccessError('PROVIDER_REPOSITORY_CHANGED', 409)
                guard()
                self.save(record, 'VERIFIED', remote_state_verified=True, verified_at_ms=int(time.time() * 1000),
                          request_receipts=self.access.receipts.page(observer.identity, 0, 100), **result)
            except BaseException as error:
                code = error.code if isinstance(error, ProviderAccessError) else 'PROVIDER_OPERATION_UNCONFIRMED'
                if record['state'] in {'PREPARED', 'BUILT', 'DISPATCHED', 'ACKNOWLEDGED'}:
                    self.save(record, 'UNKNOWN' if record['dispatched'] else 'BLOCKED',
                              remote_state_verified=False, error_code=code)
                if not isinstance(error, Exception):
                    raise
            finally:
                if observer is not None:
                    observer.end()
            guard()
            return self.public(record, observed_now=record['state'] == 'VERIFIED')
        finally:
            self.access.admission.release()

    def reconcile(self, principal, connection_id, operation_id, request):
        if (not isinstance(request, dict) or set(request) != {'request_id', 'connection_revision'}
                or not isinstance(request['request_id'], str) or not REQUEST_ID.fullmatch(request['request_id'])):
            raise ProviderAccessError('PROVIDER_REQUEST_INVALID', 400)
        record = self.get(principal, operation_id)
        if record['connection_id'] != connection_id or request['connection_revision'] != record['connection_revision']:
            raise ProviderAccessError('PROVIDER_OPERATION_IDENTITY_CHANGED', 409)
        row, revision, token, guard = self.access.bind(principal, connection_id, record['connection_revision'])
        if not record['dispatched']:
            raise ProviderAccessError('PROVIDER_OPERATION_NOT_DISPATCHED', 409)
        if not self.access.admission.acquire(blocking=False):
            raise ProviderAccessError('PROVIDER_CAPACITY_OCCUPIED', 429)
        try:
            selected = dict(provider=row['provider'], repository=row['repository'], commit_sha=record['commit_sha'],
                            action='reconcile_branch', path=record['branch'], provider_request_id=request['request_id'])
            observer = self.access.receipts.begin_provider(principal, selected, digest([principal, connection_id, revision]))
            try:
                from v14.repository_provider_proposals import ProviderProposals
                proposal = record.get('operation') == 'open_draft_proposal'
                reader_class = ProviderProposals if proposal else PrivateProviderSource
                reader = reader_class(row, guard, observer, token, self.access.request)
                reader.verify_account()
                if proposal:
                    if reader.repository_id() != record['repository_id']:
                        raise ProviderAccessError('PROVIDER_REPOSITORY_CHANGED', 409)
                    reader.verify_refs(record['request'])
                    observed = reader.find(record['request'], record['repository_id'])
                    if observed:
                        observed = reader.get(observed['proposal_id'], record['request'], record['repository_id'])
                    reader.verify_refs(record['request'])
                    if reader.repository_id() != record['repository_id']:
                        raise ProviderAccessError('PROVIDER_REPOSITORY_CHANGED', 409)
                else:
                    observed = reader.branch(record['branch'], missing_ok=True)
                reader.verify_account()
                guard()
                expected = record.get('candidate_sha') if record.get('operation') == 'commit_changes' else record['commit_sha']
                if observed is not None and (proposal or observed == expected):
                    self.save(record, 'VERIFIED', remote_state_verified=True, verified_at_ms=int(time.time() * 1000),
                              error_code=None, request_receipts=self.access.receipts.page(observer.identity, 0, 100),
                              **(observed if proposal else {}))
                else:
                    self.save(record, 'UNKNOWN', remote_state_verified=False,
                              error_code='PROVIDER_PROPOSAL_CHANGED' if proposal else 'PROVIDER_BRANCH_CHANGED')
                # Missing or changed remote state is never evidence that a lost
                # mutation failed. Keep its fence; there is no replay transition.
                return self.public(record, observed_now=True)
            except BaseException as error:
                code = error.code if isinstance(error, ProviderAccessError) else 'PROVIDER_OPERATION_UNCONFIRMED'
                if record['state'] in {'DISPATCHED', 'ACKNOWLEDGED', 'UNKNOWN', 'VERIFIED'}:
                    self.save(record, 'UNKNOWN', remote_state_verified=False, error_code=code)
                if not isinstance(error, Exception):
                    raise
                guard()
                return self.public(record, observed_now=True)
            finally:
                observer.end()
        finally:
            self.access.admission.release()
