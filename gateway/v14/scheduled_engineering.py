"""Durable, installation/account-bound operator engineering schedules.

Two independent physical lanes keep bounded reads responsive while an approved
suite runs. A lane lock outlives cancellation and expires only when its callable
retires. An orphaned occurrence is recorded as interrupted, never redispatched.
"""
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import tarfile
import threading
import time
import uuid

from cryptography.exceptions import InvalidTag
import requests

from desktop import configuration
from desktop.github_setup import DesktopGitHubRequestObserver, configured_connection
from v14.engineering_crypto import EngineeringCipher
from v14.github_api_governor import GitHubApiRateWait, GitHubTransportWait
from v14.scheduled_engineering_reads import (
    HEALTH_KIND, ISSUE_KIND, KINDS, PR_KIND, SECURITY_KIND, SUITE_KIND,
    ScheduleReader, branch_name, canonical, fingerprint, inspect, installation, pull, target,
)
from v14 import scheduled_app
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock

HISTORY_LIMIT = 10
MAX_REQUESTS = 64


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_schedule_bindings ('
               'id TEXT PRIMARY KEY REFERENCES schedule(id) ON DELETE CASCADE, owner_hash TEXT NOT NULL,'
               'binding TEXT NOT NULL, token TEXT, lease_until INTEGER NOT NULL DEFAULT 0)')
    db.execute('CREATE TABLE IF NOT EXISTS engineering_schedule_receipts ('
               'id TEXT NOT NULL REFERENCES schedule(id) ON DELETE CASCADE, due INTEGER NOT NULL,'
               'receipt TEXT NOT NULL, PRIMARY KEY(id,due))')


def _aad(key, owner, due=None):
    return 'operator-engineering-schedule:' + key + ':' + owner + (':occurrence:' + str(due) if due is not None else ':binding')


def _binding(db, row, root):
    owner = fingerprint(installation(root))
    if owner != row['owner_hash']:
        raise PermissionError('The engineering schedule belongs to another Gateway installation.')
    value = json.loads(EngineeringCipher.decrypt(db, _aad(row['id'], owner), row['binding']))
    if value.get('schema') != 'engineering.schedule.v1' or value.get('installation_id') != installation(root):
        raise PermissionError('The engineering schedule owner changed.')
    if 'kind' in row.keys() and value.get('kind') != row['kind']:
        raise PermissionError('The engineering schedule kind changed after approval.')
    return value


def _reader(root, kind, selected, observer, *, cancel=None, saved=False):
    configured = scheduled_app.PROFILE in os.environ
    if saved and configured != ('github_app' in selected):
        raise PermissionError('Reapprove this schedule after changing its authentication mode.')
    if configured:
        return scheduled_app.AppScheduleReader(root, kind, selected, cancel, observer)
    return ScheduleReader(root, cancel=cancel, observer=observer)


def admit(root, kind, requested):
    selected = target(kind, requested)
    observer = DesktopGitHubRequestObserver(root, uuid.uuid4(), selected['repository'], True)
    success = False
    try:
        reader = _reader(root, kind, selected, observer)
        metadata = reader.authorize(selected)
        binding = dict(selected, schema='engineering.schedule.v1', kind=kind,
                       installation_id=reader.installation, actor_id=reader.actor,
                       repository_id=reader.repository_id, connection=reader.connection,
                       approved_at_ms=int(time.time() * 1000), read_only_github=True,
                       execution_authority='APPROVED_VALIDATION_POLICY' if kind == SUITE_KIND else 'NONE')
        if isinstance(reader, scheduled_app.AppScheduleReader):
            binding['github_app'] = reader.github_app
        if kind == PR_KIND:
            observed = pull(reader, selected['pull_number'])
            binding['initial_head_sha'] = observed['head_sha']
        elif kind == SUITE_KIND:
            from v14.scheduled_validation import admission, approved_mirror
            _, policy_hash = admission(root, selected['repository'])
            binding['policy_sha256'] = policy_hash
            head, _ = approved_mirror(root, selected['repository'], policy_hash, reader.cancel)
            reader.verify_commit(head)
            binding['initial_head_sha'] = head
        else:
            binding['branch'] = branch_name(selected.get('branch') or metadata['default_branch'])
            binding['initial_head_sha'] = reader.source(binding['branch'])
        reader.reauthorize(binding)
        success = True
        return binding
    except (AttributeError, KeyError, TypeError, RecursionError):
        raise ValueError('GitHub did not return a valid schedule account, repository and source binding.') from None
    finally:
        observer.completed(success)


def save_binding(db, key, value):
    owner = fingerprint(value['installation_id'])
    encrypted = EngineeringCipher.encrypt(db, _aad(key, owner), canonical(value))
    db.execute('INSERT INTO engineering_schedule_bindings(id,owner_hash,binding) VALUES(?,?,?)', (key, owner, encrypted))


class Cancellation:
    def __init__(self, store, key, token, stop, seconds):
        self.store, self.key, self.token, self.stop = store, key, token, stop
        self.deadline = time.monotonic() + seconds
        self.next_check = 0
        self.retired = False
        self.binding = None
        self.credential = None
        self.access_changed = False

    def bind_credential(self, binding, credential):
        self.binding, self.credential = binding, credential

    def is_set(self):
        if self.retired or self.stop.is_set() or time.monotonic() >= self.deadline:
            return True
        now = time.monotonic()
        if now >= self.next_check:
            self.next_check = now + .25
            with closing(self.store.connect()) as db:
                self.retired = not db.execute('SELECT 1 FROM engineering_schedule_bindings e JOIN schedule s USING(id) '
                                              'WHERE e.id=? AND e.token=? AND s.cancel_requested=0', (self.key, self.token)).fetchone()
            if not self.retired and self.binding is not None:
                try:
                    root = self.store.directory.parent
                    if 'github_app' in self.binding:
                        self.access_changed = not scheduled_app.binding_current(root, self.binding, self.credential)
                    elif scheduled_app.PROFILE in os.environ:
                        self.access_changed = True
                    else:
                        connection, token = configured_connection(root, configuration.load(root))
                        self.access_changed = (installation(root) != self.binding['installation_id'] or
                                               connection != self.binding['connection'] or
                                               hashlib.sha256(token.encode()).hexdigest() != self.credential)
                except (OSError, ValueError, PermissionError, sqlite3.Error):
                    self.access_changed = True
        return self.retired or self.access_changed


class OccurrenceObserver:
    def __init__(self, store, key, due, token, binding):
        self.store, self.key, self.due, self.token, self.binding = store, key, due, token, binding
        self.owner = fingerprint(binding['installation_id'])

    def update(self, action, *, starting=False):
        with closing(self.store.connect()) as db, db:
            db.execute('BEGIN IMMEDIATE')
            row = db.execute('SELECT s.cancel_requested,e.token,e.owner_hash,r.receipt FROM schedule s '
                             'JOIN engineering_schedule_bindings e USING(id) JOIN engineering_schedule_receipts r USING(id) '
                             'WHERE s.id=? AND r.due=?', (self.key, self.due)).fetchone()
            if row is None or row['token'] != self.token or row['owner_hash'] != self.owner:
                raise InterruptedError('The original scheduled occurrence is no longer owned.')
            if starting and row['cancel_requested']:
                raise InterruptedError('The scheduled occurrence was cancelled before dispatch.')
            aad = _aad(self.key, self.owner, self.due)
            receipt = json.loads(EngineeringCipher.decrypt(db, aad, row['receipt']))
            if receipt.get('binding_sha256') != fingerprint(self.binding) or receipt.get('state') != 'RUNNING':
                raise ValueError('The scheduled occurrence receipt changed.')
            action(receipt)
            db.execute('UPDATE engineering_schedule_receipts SET receipt=? WHERE id=? AND due=?',
                       (EngineeringCipher.encrypt(db, aad, canonical(receipt)), self.key, self.due))

    def started(self, physical_request_id, *, method, path, preparation_ms, queue_wait_ms, dispatch_preparation_ms):
        def append(receipt):
            rows = receipt['physical_requests']
            app = self.binding.get('github_app')
            mint = (method == 'POST' and app and
                    path == '/app/installations/' + str(app['installation_id']) + '/access_tokens')
            if (method != 'GET' and not mint) or len(rows) >= MAX_REQUESTS or any(row['id'] == physical_request_id for row in rows):
                raise ValueError('The bounded scheduled-read receipt is unavailable.')
            rows.append({'id': physical_request_id, 'method': method, 'path': path,
                         'preparation_ms': preparation_ms, 'queue_wait_ms': queue_wait_ms,
                         'dispatch_preparation_ms': dispatch_preparation_ms,
                         'started_at_ms': int(time.time() * 1000), 'finished': False})
        self.update(append, starting=True)

    def finished(self, physical_request_id, *, status, success, response_headers_ms, transport_and_decode_ms):
        def finish(receipt):
            rows = [row for row in receipt['physical_requests'] if row['id'] == physical_request_id]
            if len(rows) != 1 or rows[0]['finished']:
                raise ValueError('The scheduled physical request start is unavailable.')
            rows[0].update(finished=True, status=status, success=success,
                           response_headers_ms=response_headers_ms, transport_and_decode_ms=transport_and_decode_ms,
                           finished_at_ms=int(time.time() * 1000))
        self.update(finish)

    @staticmethod
    def resource_identity(identity, name):
        if not isinstance(identity, str) or re.fullmatch('[a-f0-9]{32}', identity) is None or name != 'gpt-validation-' + identity:
            raise ValueError('Scheduled validation needs the original generated container identity.')

    def container_started(self, identity, name):
        self.resource_identity(identity, name)
        def begin(receipt):
            resources = receipt['container_resources']
            if self.binding['kind'] != SUITE_KIND or len(resources) >= 10 or any(row['id'] == identity for row in resources):
                raise ValueError('The original scheduled validation resource owner is unavailable.')
            resources.append({'id': identity, 'name': name, 'retirement_verified': False,
                              'dispatch_observed': None, 'registered_at_ms': int(time.time() * 1000)})
        self.update(begin, starting=True)

    def container_finished(self, identity, name, *, retired, dispatched):
        self.resource_identity(identity, name)
        if type(retired) is not bool or type(dispatched) is not bool:
            raise ValueError('Scheduled validation needs an observed cleanup outcome.')
        def finish(receipt):
            rows = [row for row in receipt['container_resources'] if row['id'] == identity and row['name'] == name]
            if len(rows) != 1 or rows[0]['dispatch_observed'] is not None:
                raise ValueError('The scheduled validation start receipt is missing or already finished.')
            rows[0].update(retirement_verified=retired, dispatch_observed=dispatched,
                           finished_at_ms=int(time.time() * 1000))
        self.update(finish)


def _changes(binding, result, previous):
    previous = previous or {}
    if binding['kind'] == PR_KIND:
        old = previous.get('source_sha', binding['initial_head_sha'])
        return {'head_changed': old != result['source_sha'], 'previous_head_sha': old,
                'state_changed': bool(previous and previous.get('pull_request', {}).get('state') != result['pull_request']['state'])}
    if binding['kind'] == ISSUE_KIND:
        before = {row['number']: row for row in previous.get('issues', {}).get('items', [])}
        current = {row['number']: row for row in result['issues']['items']}
        return {'baseline': not previous, 'newly_observed': sorted(set(current) - set(before)),
                'changed_metadata': sorted(number for number in current.keys() & before.keys() if current[number] != before[number]),
                'no_longer_in_open_inventory': sorted(set(before) - set(current)) if result['complete'] and previous.get('complete') else [],
                'absence_proves_resolution': False}
    if binding['kind'] == SECURITY_KIND:
        changed = []
        for name, section in result['collections'].items():
            before = previous.get('collections', {}).get(name)
            if before != section:
                changed.append(name)
        return {'baseline': not previous, 'changed_collections': changed}
    return {'baseline': not previous, 'source_changed': bool(previous and previous.get('source_sha') != result.get('source_sha')),
            'status_changed': bool(previous and previous.get('health', previous.get('status')) != result.get('health', result.get('status')))}


def _result_message(kind, result, changes):
    if result['status'] == 'PARTIAL':
        return 'Partial · bounded engineering observation'
    if kind == PR_KIND:
        return 'Changed · pull request head' if changes.get('head_changed') else 'Observed · pull request'
    if kind == SUITE_KIND:
        return result['status'].title() + ' · approved ' + ('benchmark suite' if result['suite'] == 'BENCHMARKS' else 'test suite')
    return 'Observed · ' + {HEALTH_KIND: 'repository health', ISSUE_KIND: 'issue triage', SECURITY_KIND: 'dependency and security updates'}[kind]


def _decode_receipt(db, key, due, owner, envelope, binding):
    result = json.loads(EngineeringCipher.decrypt(db, _aad(key, owner, due), envelope))
    if (result.get('schema') != 'engineering.schedule-occurrence.v1' or result.get('schedule_id') != key
            or result.get('due') != due or result.get('binding_sha256') != fingerprint(binding)):
        raise ValueError('Retained schedule evidence belongs to another occurrence.')
    return result


def _retire_orphans(store, db, lane):
    # The exclusive physical lane lock is already held. A token left by its
    # previous owner is not a live worker and cannot be replayed at the old due.
    rows = db.execute('SELECT s.*,e.owner_hash,e.binding,e.token FROM schedule s JOIN engineering_schedule_bindings e USING(id) '
                      'WHERE e.token IS NOT NULL AND (s.kind=?)=?', (SUITE_KIND, int(lane == 'validation'))).fetchall()
    for row in rows:
        try:
            binding = _binding(db, row, store.directory.parent)
        except (OSError, ValueError, PermissionError, sqlite3.Error, InvalidTag):
            db.execute('UPDATE engineering_schedule_bindings SET token=NULL,lease_until=0 WHERE id=? AND token=?', (row['id'], row['token']))
            message = 'Blocked · original scheduled evidence unavailable'
            db.execute('UPDATE schedule SET result=? WHERE id=?', (message, row['id']))
            if row['last_due'] is not None:
                store.record_occurrence(db, row['id'], row['last_due'], 'UNVERIFIED', message)
                store.notify(db, row['id'], row['last_due'], message)
            continue
        saved = db.execute('SELECT receipt FROM engineering_schedule_receipts WHERE id=? AND due=?', (row['id'], row['last_due'])).fetchone()
        if saved:
            try:
                receipt = _decode_receipt(db, row['id'], row['last_due'], row['owner_hash'], saved[0], binding)
                receipt.update(state='CANCELLED' if row['cancel_requested'] else 'INTERRUPTED', finished_at_ms=int(store.now() * 1000),
                               reason='ORIGINAL_OWNER_RETIRED_WITHOUT_VERIFIED_RESULT')
                db.execute('UPDATE engineering_schedule_receipts SET receipt=? WHERE id=? AND due=?',
                           (EngineeringCipher.encrypt(db, _aad(row['id'], row['owner_hash'], row['last_due']), canonical(receipt)), row['id'], row['last_due']))
            except (ValueError, InvalidTag):
                # Retain damaged ciphertext for repair; it cannot become proof
                # or a reason to repeat the retired physical occurrence.
                pass
        message = 'Cancelled · scheduled work stopped' if row['cancel_requested'] else 'Interrupted · engineering outcome unverified'
        db.execute('UPDATE engineering_schedule_bindings SET token=NULL,lease_until=0 WHERE id=? AND token=?', (row['id'], row['token']))
        db.execute('UPDATE schedule SET result=? WHERE id=?', (message, row['id']))
        if row['last_due'] is not None:
            store.record_occurrence(db, row['id'], row['last_due'], 'CANCELLED' if row['cancel_requested'] else 'INTERRUPTED', message)
            store.notify(db, row['id'], row['last_due'], message)


def _reconcile_validation_resources(store):
    """A new physical lane may stop only containers named by its sealed receipts.

One bounded cleanup runs outside any SQLite transaction. Until every original
resource has verified retirement, the token and no-overlap claim remain held.
"""
    root = store.directory.parent
    with closing(store.connect()) as db:
        rows = db.execute('SELECT s.id,s.kind,s.last_due,e.owner_hash,e.binding,e.token,r.receipt '
                          'FROM schedule s JOIN engineering_schedule_bindings e USING(id) '
                          'LEFT JOIN engineering_schedule_receipts r ON r.id=s.id AND r.due=s.last_due '
                          'WHERE e.token IS NOT NULL AND s.kind=? ORDER BY s.last_due,s.id', (SUITE_KIND,)).fetchall()
        pending = []
        for row in rows:
            binding = _binding(db, row, root)
            if row['receipt'] is None:
                raise ValueError('Original validation resource telemetry is unavailable; retain its ownership.')
            receipt = _decode_receipt(db, row['id'], row['last_due'], row['owner_hash'], row['receipt'], binding)
            resources = receipt.get('container_resources')
            if not isinstance(resources, list) or len(resources) > 10 or any(not isinstance(item, dict) for item in resources):
                raise ValueError('Original validation resource telemetry is unavailable; retain its ownership.')
            for resource in resources:
                OccurrenceObserver.resource_identity(resource.get('id'), resource.get('name'))
                if type(resource.get('retirement_verified')) is not bool or resource.get('dispatch_observed') is not None and type(resource['dispatch_observed']) is not bool:
                    raise ValueError('Original validation cleanup evidence is invalid; retain its ownership.')
                if resource.get('retirement_verified') is not True:
                    pending.append((row, binding, resource))
    if not pending:
        return True
    row, binding, resource = pending[0]
    from v14.engineering_validation import remove_validation_container
    if remove_validation_container(resource['name'], resource['id']) is not True:
        return False
    with closing(store.connect()) as db, db:
        db.execute('BEGIN IMMEDIATE')
        current = db.execute('SELECT e.token,r.receipt FROM engineering_schedule_bindings e JOIN engineering_schedule_receipts r USING(id) '
                             'WHERE e.id=? AND r.due=?', (row['id'], row['last_due'])).fetchone()
        if current is None or current['token'] != row['token']:
            return False
        receipt = _decode_receipt(db, row['id'], row['last_due'], row['owner_hash'], current['receipt'], binding)
        matches = [item for item in receipt.get('container_resources', []) if item['id'] == resource['id'] and item['name'] == resource['name']]
        if len(matches) != 1:
            raise ValueError('The original validation cleanup owner changed.')
        matches[0].update(retirement_verified=True, reconciled_at_ms=int(time.time() * 1000))
        db.execute('UPDATE engineering_schedule_receipts SET receipt=? WHERE id=? AND due=?',
                   (EngineeringCipher.encrypt(db, _aad(row['id'], row['owner_hash'], row['last_due']), canonical(receipt)), row['id'], row['last_due']))
    return len(pending) == 1


def run_scheduled(store, stop, lane='read'):
    if lane not in {'read', 'validation'}:
        raise ValueError('Choose a supported engineering scheduler lane.')
    if stop.is_set() or not store.path.exists():
        return
    lock = StateDirectoryLock(store.directory / ('engineering-schedule-' + lane) / 'owner')
    try:
        lock.acquire()
    except StateDirectoryAlreadyOwned:
        return
    try:
        try:
            if lane == 'validation' and not _reconcile_validation_resources(store):
                return
            _run_owned(store, stop, lane)
        except (ValueError, PermissionError, InvalidTag):
            # A damaged or revoked protected store cannot stop the other lane.
            # An already-claimed call is reconciled as interrupted on the next
            # physical owner; no exception here grants a repeated dispatch.
            return
    finally:
        lock.release()


def _run_owned(store, stop, lane):
    now, token = int(store.now()), uuid.uuid4().hex
    with closing(store.connect()) as db, db:
        db.execute('BEGIN IMMEDIATE')
        _retire_orphans(store, db, lane)
        row = db.execute('SELECT s.*,e.owner_hash,e.binding FROM schedule s JOIN engineering_schedule_bindings e USING(id) '
                         'WHERE s.enabled=1 AND s.cancel_requested=0 AND s.due<=? AND e.token IS NULL AND (s.kind=?)=? '
                         'ORDER BY s.due,s.id LIMIT 1', (now, SUITE_KIND, int(lane == 'validation'))).fetchone()
        if row is None or store.skip_missed(db, row, now):
            return
        try:
            binding = _binding(db, row, store.directory.parent)
        except (OSError, ValueError, PermissionError, sqlite3.Error, InvalidTag):
            message = 'Blocked · original schedule authorization unavailable'
            db.execute('UPDATE schedule SET due=?,last_due=?,result=? WHERE id=?',
                       (store.next_due(row, now), row['due'], message, row['id']))
            store.record_occurrence(db, row['id'], row['due'], 'BLOCKED', message)
            store.notify(db, row['id'], row['due'], message)
            return
        seconds = 1900 if lane == 'validation' else 300
        receipt = {'schema': 'engineering.schedule-occurrence.v1', 'schedule_id': row['id'], 'due': row['due'],
                   'binding_sha256': fingerprint(binding), 'binding': binding, 'state': 'RUNNING',
                   'started_at_ms': int(store.now() * 1000), 'physical_requests': [],
                   'container_resources': [],
                   'physical_scope': ('APP_AUTHENTICATION_AND_REPOSITORY_READS' if 'github_app' in binding else
                                      'PRIMARY_GITHUB_READS; TRANSPORT_ACCOUNT_RECHECKS_EXCLUDED'),
                   'github_mutations': False, 'model_requests': 0}
        db.execute('INSERT INTO engineering_schedule_receipts VALUES(?,?,?)',
                   (row['id'], row['due'], EngineeringCipher.encrypt(db, _aad(row['id'], row['owner_hash'], row['due']), canonical(receipt))))
        db.execute('DELETE FROM engineering_schedule_receipts WHERE id=? AND due NOT IN '
                   '(SELECT due FROM engineering_schedule_receipts WHERE id=? ORDER BY due DESC LIMIT ?)', (row['id'], row['id'], HISTORY_LIMIT))
        db.execute('UPDATE engineering_schedule_bindings SET token=?,lease_until=? WHERE id=?', (token, now + seconds + 120, row['id']))
        db.execute("UPDATE schedule SET due=?,last_due=?,result='Running · authorized engineering schedule' WHERE id=?",
                   (store.next_due(row, now), row['due'], row['id']))
        store.record_occurrence(db, row['id'], row['due'], 'RUNNING', token=token)
    cancel = Cancellation(store, row['id'], token, stop, seconds)
    observer = OccurrenceObserver(store, row['id'], row['due'], token, binding)
    result, state, reason = None, 'UNVERIFIED', 'OBSERVATION_UNAVAILABLE'
    try:
        if cancel.is_set():
            raise InterruptedError('Scheduled engineering stopped.')
        reader = _reader(store.directory.parent, binding['kind'], binding, observer, cancel=cancel, saved=True)
        cancel.bind_credential(binding, reader.credential_sha256)
        result = inspect(reader, binding, cancel)
        if cancel.is_set():
            raise InterruptedError('Scheduled engineering stopped before retaining its result.')
        state, reason = result['status'], None
    except (GitHubApiRateWait, GitHubTransportWait):
        state, reason = 'DEFERRED', 'GITHUB_CAPACITY_UNAVAILABLE'
    except PermissionError:
        state, reason = 'BLOCKED', 'ORIGINAL_AUTHORIZATION_UNAVAILABLE'
    except InterruptedError:
        state, reason = 'INTERRUPTED', 'ACCESS_CHANGED' if cancel.access_changed else 'OCCURRENCE_STOPPED'
    except requests.HTTPError as error:
        status = error.response.status_code if error.response is not None else None
        headers = error.response.headers if error.response is not None else {}
        if status == 429 or status == 403 and (headers.get('X-RateLimit-Remaining') == '0' or 'Retry-After' in headers):
            state, reason = 'DEFERRED', 'GITHUB_CAPACITY_UNAVAILABLE'
        elif status in {401, 403, 404}:
            state, reason = 'BLOCKED', 'ORIGINAL_AUTHORIZATION_UNAVAILABLE'
    except (requests.RequestException, OSError, ValueError, KeyError, TypeError, AttributeError, RecursionError, sqlite3.Error, InvalidTag,
            subprocess.SubprocessError, tarfile.TarError):
        state, reason = 'UNVERIFIED', 'OBSERVATION_UNAVAILABLE'
    with closing(store.connect()) as db, db:
        db.execute('BEGIN IMMEDIATE')
        current = db.execute('SELECT s.cancel_requested,e.token,r.receipt FROM schedule s JOIN engineering_schedule_bindings e USING(id) '
                             'JOIN engineering_schedule_receipts r USING(id) WHERE s.id=? AND r.due=?', (row['id'], row['due'])).fetchone()
        if current is None or current['token'] != token:
            return
        receipt = _decode_receipt(db, row['id'], row['due'], row['owner_hash'], current['receipt'], binding)
        cleanup_pending = any(item.get('retirement_verified') is not True for item in receipt['container_resources'])
        if cleanup_pending:
            result, state, reason = None, 'CLEANUP_PENDING', 'PHYSICAL_RETIREMENT_UNCONFIRMED'
        elif current['cancel_requested']:
            result, state, reason = None, 'CANCELLED', 'OPERATOR_CANCELLED'
        elif result is not None and (state in {'BLOCKED', 'INTERRUPTED', 'UNVERIFIED', 'DEFERRED'} or cancel.is_set()):
            result = None
            if reason is None:
                state, reason = 'INTERRUPTED', 'ACCESS_CHANGED' if cancel.access_changed else 'OCCURRENCE_STOPPED'
        changes = {}
        if result is not None:
            previous = None
            for item in db.execute('SELECT due,receipt FROM engineering_schedule_receipts WHERE id=? AND due<? ORDER BY due DESC LIMIT ?',
                                   (row['id'], row['due'], HISTORY_LIMIT)):
                candidate = _decode_receipt(db, row['id'], item['due'], row['owner_hash'], item['receipt'], binding)
                if candidate.get('result') is not None:
                    previous = candidate['result']
                    break
            changes = _changes(binding, result, previous)
            receipt.update(result=result, changes=changes, result_sha256=fingerprint(result))
        receipt.update(state=state, reason=reason, finished_at_ms=int(store.now() * 1000))
        message = ('Unverified · original validation cleanup pending' if cleanup_pending else
                   _result_message(binding['kind'], result, changes) if result is not None else
                   state.title() + ' · ' + ('scheduled work stopped' if state == 'CANCELLED' else 'engineering result unavailable'))
        db.execute('UPDATE engineering_schedule_receipts SET receipt=? WHERE id=? AND due=?',
                   (EngineeringCipher.encrypt(db, _aad(row['id'], row['owner_hash'], row['due']), canonical(receipt)), row['id'], row['due']))
        db.execute('UPDATE engineering_schedule_bindings SET token=?,lease_until=0 WHERE id=? AND token=?',
                   (token if cleanup_pending else None, row['id'], token))
        db.execute('UPDATE schedule SET result=? WHERE id=?', (message, row['id']))
        store.record_occurrence(db, row['id'], row['due'], state, message)
        if state not in {'OBSERVED', 'PASSED'} or changes.get('head_changed') or changes.get('state_changed') or changes.get('changed_metadata') or changes.get('newly_observed') or changes.get('changed_collections') or result and result.get('health') == 'ATTENTION':
            store.notify(db, row['id'], row['due'], message)


def _read_binding(store, key):
    with closing(store.connect()) as db:
        row = db.execute('SELECT id,owner_hash,binding FROM engineering_schedule_bindings WHERE id=?', (key,)).fetchone()
        if row is None:
            return None
        return _binding(db, row, store.directory.parent), row['owner_hash']


def history(store, key, *, due=None):
    saved = _read_binding(store, key)
    if saved is None:
        return []
    binding, owner = saved
    observer = DesktopGitHubRequestObserver(store.directory.parent, uuid.uuid4(), binding['repository'], True)
    success = False
    try:
        reader = _reader(store.directory.parent, binding['kind'], binding, observer, saved=True)
        reader.reauthorize(binding)
        with closing(store.connect()) as db:
            rows = db.execute('SELECT due,receipt FROM engineering_schedule_receipts WHERE id=? ' +
                              ('AND due=? ' if due is not None else '') + 'ORDER BY due DESC LIMIT ?',
                              (key, due, 1) if due is not None else (key, HISTORY_LIMIT)).fetchall()
            results = [_decode_receipt(db, key, row['due'], owner, row['receipt'], binding) for row in rows]
        reader.reauthorize(binding)
        success = True
        return results
    finally:
        observer.completed(success)


def preview_history(store, key):
    results = history(store, key)
    for receipt in results:
        def compact(value):
            if isinstance(value, dict):
                for name, child in list(value.items()):
                    if name == 'items' and isinstance(child, list):
                        value[name] = child[:12]
                        value['preview_omitted_items'] = max(0, len(child) - 12)
                    else:
                        compact(child)
            elif isinstance(value, list):
                for child in value:
                    compact(child)
        compact(receipt)
        physical = receipt.get('physical_requests', [])
        receipt['physical_requests'] = physical[:8]
        receipt['preview_omitted_physical_requests'] = max(0, len(physical) - 8)
        for request in receipt['physical_requests']:
            if len(request.get('path', '')) > 300:
                request['path_sha256'] = hashlib.sha256(request['path'].encode()).hexdigest()
                request['path'] = request['path'][:300]
                request['path_truncated'] = True
        if len(canonical(receipt).encode()) > 48 * 1024:
            receipt.pop('result', None)
            receipt['preview_result_omitted'] = True
        receipt['full_receipt_available'] = True
    return results
