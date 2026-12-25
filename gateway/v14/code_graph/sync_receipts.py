"""Durable physical GitHub receipts for caller-owned synchronous graph indexing."""
from contextlib import contextmanager
import hashlib
import json
import time
import uuid

from v14.engineering_crypto import EngineeringCipher


MAX_OWNERS = 1024
MAX_RECEIPTS = 4096
OWNER_LEASE_SECONDS = 300


def owner_identity(principal, request):
    return {
        'principal': principal,
        'repository': request['repository'].lower(),
        'branch': request['branch'],
        'commit_sha': request['commit_sha'],
        'sync_index_request_id': request['sync_index_request_id'],
    }


def public_owner_identity(principal, request):
    selector = {
        key: request.get(key)
        for key in ('provider', 'repository', 'commit_sha', 'action', 'path', 'blob_sha',
                    'offset', 'result_cursor')
        if request.get(key) is not None
    }
    return {
        'principal': principal,
        'provider': request['provider'],
        'repository': request['repository'].lower(),
        'commit_sha': request['commit_sha'],
        'action': request['action'],
        'public_request_id': request['public_request_id'],
        'selector_sha256': hashlib.sha256(json.dumps(
            selector, sort_keys=True, separators=(',', ':')).encode('utf-8')).hexdigest(),
    }


def identity_request(identity):
    for field in ('sync_index_request_id', 'public_request_id', 'provider_request_id'):
        if field in identity:
            return field, identity[field]
    raise ValueError('Synchronous request identity has no request id')


class SynchronousGraphRequestObserver:
    """Physical-request observer backed by a real caller-supplied request UUID."""
    def __init__(self, receipts, identity, lease_owner):
        self.receipts, self.identity = receipts, identity
        self.lease_owner = lease_owner

    def started(self, request_id, **details):
        self.receipts.started(self.identity, self.lease_owner, request_id, details)

    def finished(self, request_id, **details):
        self.receipts.finished(self.identity, self.lease_owner, request_id, details)

    def end(self):
        self.receipts.end(self.identity, self.lease_owner)

    @contextmanager
    def context(self, role, path, *, method='GET'):
        request_id = 'ghr_' + uuid.uuid4().hex
        self.started(request_id, method=method, path=path, request_role=role,
                     preparation_ms=0, queue_wait_ms=0, dispatch_preparation_ms=0)
        receipt, success, failed, started = {'status': None}, False, False, time.monotonic()
        try:
            yield receipt
            success = True
        except BaseException:
            failed = True
            raise
        finally:
            try:
                self.finished(request_id, status=receipt.get('status'), success=success,
                              response_headers_ms=None,
                              transport_and_decode_ms=max(0, int((time.monotonic() - started) * 1000)))
            except Exception:
                if not failed:
                    raise


class SynchronousGraphReceipts:
    def __init__(self, store, *, now=time.time):
        self.store, self.now = store, now

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_sync_request_owners ('
                   'request_id TEXT PRIMARY KEY, owner TEXT, lease_until REAL NOT NULL, updated REAL NOT NULL, payload TEXT NOT NULL)')
        db.execute('CREATE TABLE IF NOT EXISTS code_graph_sync_request_receipts ('
                   'physical_id TEXT PRIMARY KEY, request_id TEXT NOT NULL, started TEXT NOT NULL, finished TEXT)')

    def _transaction(self, operation):
        def transact(db):
            self.schema(db)
            return operation(db)
        return self.store.tx(transact)

    @staticmethod
    def _read_owner(db, request_id):
        row = db.execute('SELECT owner,lease_until,payload FROM code_graph_sync_request_owners WHERE request_id=?',
                         (request_id,)).fetchone()
        if not row:
            return None
        return row[0], row[1], json.loads(EngineeringCipher.decrypt(
            db, 'graph-sync-owner:' + request_id, row[2]))

    def begin(self, principal, request):
        return self._begin(owner_identity(principal, request))

    def begin_public(self, principal, request):
        return self._begin(public_owner_identity(principal, request))

    def begin_provider(self, principal, request, connection_binding):
        identity = public_owner_identity(principal, dict(request, public_request_id=request['provider_request_id']))
        identity['provider_request_id'] = identity.pop('public_request_id')
        identity['connection_binding'] = connection_binding
        return self._begin(identity)

    def _begin(self, identity):
        _, request_id = identity_request(identity)
        lease_owner = uuid.uuid4().hex

        def save(db):
            current = self._read_owner(db, request_id)
            if current and current[2] != identity:
                raise PermissionError('Synchronous graph request identity changed')
            if current and {'public_request_id', 'provider_request_id'} & identity.keys():
                raise PermissionError('Public provider request identity is already consumed')
            if current and current[0] and current[1] > self.now():
                raise PermissionError('Synchronous graph request is already active')
            if not current:
                count = db.execute('SELECT COUNT(*) FROM code_graph_sync_request_owners').fetchone()[0]
                if count >= MAX_OWNERS:
                    retired = db.execute('SELECT request_id FROM code_graph_sync_request_owners '
                                         'WHERE owner IS NULL OR lease_until<=? ORDER BY updated LIMIT 1',
                                         (self.now(),)).fetchone()
                    if not retired:
                        raise ValueError('Synchronous graph request owner capacity reached')
                    db.execute('DELETE FROM code_graph_sync_request_receipts WHERE request_id=?', retired)
                    db.execute('DELETE FROM code_graph_sync_request_owners WHERE request_id=?', retired)
            payload = EngineeringCipher.encrypt(
                db, 'graph-sync-owner:' + request_id,
                json.dumps(identity, sort_keys=True, separators=(',', ':')))
            db.execute('INSERT OR REPLACE INTO code_graph_sync_request_owners VALUES(?,?,?,?,?)',
                       (request_id, lease_owner, self.now() + OWNER_LEASE_SECONDS, self.now(), payload))
        self._transaction(save)
        return SynchronousGraphRequestObserver(self, identity, lease_owner)

    def end(self, identity, lease_owner):
        _, request_id = identity_request(identity)

        def save(db):
            current = self._read_owner(db, request_id)
            if not current or current[2] != identity or current[0] != lease_owner:
                raise PermissionError('Synchronous graph request owner changed before completion')
            db.execute('UPDATE code_graph_sync_request_owners SET owner=NULL,lease_until=0,updated=? '
                       'WHERE request_id=?', (self.now(), request_id))
        self._transaction(save)

    def started(self, identity, lease_owner, physical_id, details):
        request_field, request_id = identity_request(identity)

        def save(db):
            current = self._read_owner(db, request_id)
            if (not current or current[0] != lease_owner or current[1] <= self.now()
                    or current[2] != identity):
                raise PermissionError('Synchronous graph request owner changed before dispatch')
            db.execute('UPDATE code_graph_sync_request_owners SET lease_until=?,updated=? WHERE request_id=?',
                       (self.now() + OWNER_LEASE_SECONDS, self.now(), request_id))
            count = db.execute('SELECT COUNT(*) FROM code_graph_sync_request_receipts WHERE request_id=?',
                               (request_id,)).fetchone()[0]
            if count >= MAX_RECEIPTS:
                raise ValueError('Synchronous graph request receipt capacity reached')
            value = {
                'physical_request_id': physical_id,
                request_field: request_id,
                '_lease_owner': lease_owner,
                'request_role': details.get('request_role', 'GRAPH_API'),
                'method': details['method'], 'path': details['path'],
                'preparation_ms': details.get('preparation_ms', 0),
                'queue_wait_ms': details.get('queue_wait_ms', 0),
                'dispatch_preparation_ms': details.get('dispatch_preparation_ms', 0),
                'observed_at_ms': int(self.now() * 1000), 'completion_authority': False,
            }
            existing = db.execute('SELECT 1 FROM code_graph_sync_request_receipts LIMIT 1').fetchone()
            encoded = EngineeringCipher.records(db, create=existing is None).encrypt(
                'graph-sync-request:' + physical_id + ':started',
                json.dumps(value, sort_keys=True, separators=(',', ':')))
            db.execute('INSERT INTO code_graph_sync_request_receipts VALUES(?,?,?,NULL)',
                       (physical_id, request_id, encoded))
        self._transaction(save)

    def finished(self, identity, lease_owner, physical_id, details):
        request_field, request_id = identity_request(identity)
        value = {
            'physical_request_id': physical_id, request_field: request_id,
            'status': details.get('status'), 'success': details.get('success') is True,
            'response_headers_ms': details.get('response_headers_ms'),
            'transport_and_decode_ms': details.get('transport_and_decode_ms', 0),
            'observed_at_ms': int(self.now() * 1000), 'completion_authority': False,
        }

        def save(db):
            current = self._read_owner(db, request_id)
            if not current or current[0] != lease_owner or current[2] != identity:
                raise PermissionError('Synchronous graph request owner changed before receipt completion')
            row = db.execute('SELECT started FROM code_graph_sync_request_receipts '
                             'WHERE physical_id=? AND request_id=? AND finished IS NULL',
                             (physical_id, request_id)).fetchone()
            if not row:
                raise ValueError('Synchronous graph request receipt could not be retained')
            cipher = EngineeringCipher.records(db)
            admission = json.loads(cipher.decrypt('graph-sync-request:' + physical_id + ':started', row[0]))
            if (admission.get('_lease_owner') != lease_owner
                    or admission.get('physical_request_id') != physical_id
                    or admission.get(request_field) != request_id):
                raise PermissionError('Synchronous graph physical request admission changed')
            encoded = cipher.encrypt(
                'graph-sync-request:' + physical_id + ':finished',
                json.dumps(value, sort_keys=True, separators=(',', ':')))
            changed = db.execute('UPDATE code_graph_sync_request_receipts SET finished=? '
                                 'WHERE physical_id=? AND request_id=? AND finished IS NULL',
                                 (encoded, physical_id, request_id)).rowcount
            if changed != 1:
                raise ValueError('Synchronous graph request receipt could not be retained')
        self._transaction(save)

    def page(self, identity, after, limit):
        request_field, request_id = identity_request(identity)

        def read(db):
            current = self._read_owner(db, request_id)
            if not current or current[2] != identity:
                raise PermissionError('Synchronous graph request identity changed')
            rows = db.execute('SELECT rowid,physical_id,started,finished '
                              'FROM code_graph_sync_request_receipts WHERE request_id=? AND rowid>? '
                              'ORDER BY rowid LIMIT ?', (request_id, after, limit + 1)).fetchall()
            cipher = EngineeringCipher.records(db) if rows else None
            receipts = []
            for sequence, physical_id, started, finished in rows[:limit]:
                admission = json.loads(cipher.decrypt('graph-sync-request:' + physical_id + ':started', started))
                result = json.loads(cipher.decrypt('graph-sync-request:' + physical_id + ':finished', finished)) if finished else None
                if (admission.get('physical_request_id') != physical_id
                        or admission.get(request_field) != request_id
                        or result is not None and (result.get('physical_request_id') != physical_id
                                                   or result.get(request_field) != request_id)):
                    raise ValueError('Synchronous graph request receipt identity changed')
                admission.pop('_lease_owner', None)
                receipts.append({'sequence': sequence, 'started': admission, 'finished': result,
                                 'completion_authority': False})
            return {'schema': ('github.graph-sync-requests.v1' if request_field == 'sync_index_request_id'
                               else 'gateway.private-provider-requests.v1' if request_field == 'provider_request_id'
                               else 'gateway.public-provider-requests.v1'), request_field: request_id,
                    'requests': receipts, 'after': rows[min(limit, len(rows)) - 1][0] if rows else after,
                    'has_more': len(rows) > limit, 'completion_authority': False}
        return self._transaction(read)
