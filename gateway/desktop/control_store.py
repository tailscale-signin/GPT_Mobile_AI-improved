"""Supervisor-owned settings, device grants and command receipts in the job journal.

The ordinary key-free inference listener never grants access to this record.
Engineering admission shares its transaction with the existing job admission table.
"""
import base64
from contextlib import closing, contextmanager, ExitStack
import hashlib
import hmac
import ipaddress
import json
from pathlib import Path
import re
import secrets
import socket
import sqlite3
import time
import unicodedata
import uuid
from urllib.parse import urlsplit

from desktop.configuration import load, public_repository_maps
from v14.engineering_batch_policy import load_policy
from v14.llama_launch import startup_limit, validate_startup

SCHEMA = 'gptmobile.gateway.settings.v1'
FIELDS = frozenset({'engineering_enabled', 'workers', 'active_chats', 'batch_mode',
                    'local_validation_workers', 'backend', 'model', 'public_repository_maps',
                    'start_at_login', 'update_mode', 'update_interval_hours', 'debug_mode',
                    'validation_profile', 'host_request'})
# Keep the original scope of existing pairing grants, including full grants.
PHONE_FIELDS = FIELDS | {'llama_startup'}
HOST_FIELDS = PHONE_FIELDS | {'github_credentials_suspended'}
CREDENTIAL_SUSPENSION_MIGRATION = 'github_credential_suspension_v1'
HOST_REQUESTS = frozenset({'Review phone network access', 'Open engineering setup', 'Review pending restart'})
RUNTIME_FIELDS = frozenset({'workers', 'active_chats', 'backend', 'model', 'public_repository_maps', 'debug_mode'})
ID = re.compile(r'[a-zA-Z0-9_-]{8,100}')
REPOSITORY = re.compile(r'[a-z0-9_.-]+/[a-z0-9_.-]+')
MAX_COMMANDS = 100000


def encoded(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False)


class ControlError(Exception):
    def __init__(self, code, status=400, message=None):
        self.code, self.status = code, status
        super().__init__(message or code)


def _credential_settings(value):
    if not isinstance(value, str) or len(value) > 65536:
        raise ValueError('Invalid credential policy document')
    def unique(pairs):
        result = {}
        for key, item in pairs:
            if key in result:
                raise ValueError('Duplicate credential policy field')
            result[key] = item
        return result
    result = json.loads(value, object_pairs_hook=unique)
    if not isinstance(result, dict):
        raise ValueError('Invalid credential policy document')
    return result


def _credential_suspension(desired, effective, *, legacy=False):
    field = 'github_credentials_suspended'
    if field not in desired and field not in effective and legacy:
        return False
    left, right = desired.get(field), effective.get(field)
    if type(left) is not bool or type(right) is not bool or left != right:
        raise ValueError('Invalid credential suspension state')
    return left


def github_credential_policy(root):
    """Read the durable host decision without creating a store or resolving a secret."""
    try:
        path = Path(root) / 'data' / 'jobs.sqlite3'
        try:
            path.stat()
        except FileNotFoundError:
            if path.is_symlink():
                raise ValueError('Unavailable credential policy journal') from None
            return False, None  # A pristine installation has no host decision yet.
        with closing(sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True, timeout=1)) as db:
            tables = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name GLOB 'gateway_control_*'")}
            if 'gateway_control_settings' not in tables:
                if tables:
                    raise ValueError('Incomplete credential policy journal')
                return False, None  # A legacy job journal may predate desktop controls.
            row = db.execute('SELECT CASE WHEN length(desired)<=65536 THEN desired END,'
                             'CASE WHEN length(effective)<=65536 THEN effective END, revision '
                             'FROM gateway_control_settings WHERE id=1').fetchone()
            if row is None:
                raise ValueError('Missing credential policy settings')
            legacy = ('gateway_control_migrations' not in tables or not db.execute(
                'SELECT 1 FROM gateway_control_migrations WHERE name=?', (CREDENTIAL_SUSPENSION_MIGRATION,)).fetchone())
            if type(row[2]) is not int or row[2] < 0:
                raise ValueError('Invalid credential policy revision')
            return _credential_suspension(_credential_settings(row[0]), _credential_settings(row[1]), legacy=legacy), row[2]
    except (OSError, sqlite3.Error, ValueError, TypeError, RecursionError):
        raise PermissionError('GITHUB_CREDENTIAL_POLICY_UNAVAILABLE') from None


def github_credentials_suspended(root):
    return github_credential_policy(root)[0]


def startup_preference(root):
    """Read the last committed preference without opening a writable journal at server startup."""
    path = Path(root) / 'data' / 'jobs.sqlite3'
    if not path.exists():
        return {}
    with closing(sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True, timeout=2)) as db:
        if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_control_settings'").fetchone():
            return {}
        row = db.execute('SELECT desired,effective FROM gateway_control_settings WHERE id=1').fetchone()
        if row is None:
            raise ValueError('Missing Gateway startup preferences.')
        desired, effective = (_credential_settings(document).get('llama_startup', {}) for document in row)
        validate_startup(desired)
        validate_startup(effective)
        if desired != effective:
            raise ValueError('Inconsistent Gateway startup preferences.')
        return effective


def require_github_credential_use(root):
    if github_credentials_suspended(root):
        raise PermissionError('GITHUB_CREDENTIALS_SUSPENDED')


def reject_self_backend(origin, listener):
    """Check the actual listener, without trusting a default port or DNS lookup."""
    host, port, authorities = listener
    target = urlsplit(origin)
    if (target.port or (443 if target.scheme == 'https' else 80)) != port:
        return
    name = target.hostname.lower().rstrip('.')
    names = {str(host).lower().rstrip('.')}
    for authority in authorities:
        parsed = urlsplit('http://' + authority.strip())
        if parsed.hostname and (parsed.port is None or parsed.port == port):
            names.add(parsed.hostname.lower().rstrip('.'))
    address = ipaddress.ip_address(host)
    address = getattr(address, 'ipv4_mapped', None) or address
    if address.is_loopback or address.is_unspecified:
        names.add('localhost')
    try:
        candidate = ipaddress.ip_address(name)
        candidate = getattr(candidate, 'ipv4_mapped', None) or candidate
    except ValueError:
        candidate = None
    same = name in names or candidate == address
    if candidate and (address.is_loopback or address.is_unspecified) and (candidate.is_loopback or candidate.is_unspecified):
        same = True
    if candidate and address.is_unspecified and not same:
        # A wildcard listener also owns each local interface. A port-zero bind
        # checks local address ownership without connecting to a candidate host.
        try:
            with socket.socket(socket.AF_INET6 if candidate.version == 6 else socket.AF_INET) as check:
                check.bind((str(candidate), 0))
            same = True
        except OSError:
            pass
    if same:
        raise ControlError('invalid_backend', message='Choose a model backend separate from this Gateway listener')


def validate_changes(changes, current, *, local=False, listener=None, approved_backends=(), llama_limit=None):
    if not isinstance(changes, dict) or not changes or set(changes) - HOST_FIELDS:
        raise ControlError('unsupported_settings_fields')
    if 'github_credentials_suspended' in changes:
        if not local:
            raise ControlError('host_approval_required', 403)
        if set(changes) != {'github_credentials_suspended'}:
            raise ControlError('credential_suspension_command_required')
    if 'llama_startup' in changes:
        if llama_limit is None or 'llama_startup' not in current:
            raise ControlError('host_approval_required', 403)
        try:
            validate_startup(changes['llama_startup'], llama_limit)
        except ValueError as exc:
            raise ControlError('invalid_setting_value', message=str(exc)) from None
    result = dict(current, **changes)
    if 'host_request' in changes and (len(changes) != 1 or not isinstance(changes['host_request'], str) or changes['host_request'] not in HOST_REQUESTS):
        raise ControlError('invalid_host_request')
    if 'validation_profile' in changes and (not isinstance(changes['validation_profile'], str) or not re.fullmatch('[a-f0-9]{64}', changes['validation_profile'])):
        raise ControlError('validation_profile_not_approved', 403)
    for key in ('engineering_enabled', 'public_repository_maps', 'start_at_login', 'debug_mode', 'github_credentials_suspended'):
        if key in changes and type(changes[key]) is not bool:
            raise ControlError('invalid_setting_value', message=key + ' must be boolean')
    if changes.get('engineering_enabled') is False:
        raise ControlError('engineering_always_on', 409, 'Engineering is built into Gateway. Stop or cancel individual jobs from Jobs.')
    for key, low, high in [('workers', 1, 16), ('active_chats', 1, 64),
                           ('local_validation_workers', 1, 4), ('update_interval_hours', 1, 168)]:
        if type(result[key]) is not int or not low <= result[key] <= high:
            raise ControlError('invalid_setting_value', message=key + ' is outside its supported range')
    if result['workers'] > result['active_chats']:
        raise ControlError('invalid_setting_value', message='Workers cannot exceed active chats')
    if (not isinstance(result['batch_mode'], str) or result['batch_mode'] not in {'standard', 'smart', 'full'}
            or not isinstance(result['update_mode'], str) or result['update_mode'] not in {'off', 'notify', 'auto'}):
        raise ControlError('invalid_setting_value')
    if not isinstance(result['model'], str) or len(result['model']) > 512 or any(ord(c) < 32 for c in result['model']):
        raise ControlError('invalid_setting_value', message='Choose an exact model identifier')
    if 'backend' in changes:
        # A phone may select an existing approved route, never authorize a new
        # origin or a new executable/secret. Local route edits still undergo probe.
        if not local and changes['backend'] != current['backend'] and changes['backend'] not in approved_backends:
            raise ControlError('host_approval_required', 403, 'Approve a new backend origin on this PC')
        from desktop.configuration import validate
        try:
            validate({'backend': changes['backend'], **({'port': listener[1]} if listener else {})})
            if listener:
                reject_self_backend(changes['backend'], listener)
        except (ValueError, TypeError):
            raise ControlError('invalid_backend') from None
    return result


class ControlStore:
    def __init__(self, root, now=time.time, *, listener=None, connected_account=None):
        self.root, self.now = Path(root), now
        self.listener = listener
        self.connected_account = connected_account
        self.path = self.root / 'data' / 'jobs.sqlite3'

    @contextmanager
    def tx(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(self.path, timeout=10)
        db.row_factory = sqlite3.Row
        try:
            db.execute('PRAGMA busy_timeout=10000')
            db.execute('BEGIN IMMEDIATE')
            self.schema(db)
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    def schema(self, db):
        # The last completed migration also records that all preceding schema
        # setup committed. Advance this marker when adding a schema migration.
        migration = 'engineering_always_on_v1'
        db.execute('CREATE TABLE IF NOT EXISTS gateway_control_migrations (name TEXT PRIMARY KEY)')
        installed = {row[0] for row in db.execute('SELECT name FROM gateway_control_migrations WHERE name IN (?,?)',
                                                (migration, CREDENTIAL_SUSPENSION_MIGRATION))}
        if migration in installed:
            if CREDENTIAL_SUSPENSION_MIGRATION not in installed:
                self._credential_suspension_schema(db)
            return
        statements = [
            'CREATE TABLE IF NOT EXISTS gateway_control_settings (id INTEGER PRIMARY KEY, revision INTEGER NOT NULL, desired TEXT NOT NULL, effective TEXT NOT NULL, pending TEXT NOT NULL, author TEXT NOT NULL, changed REAL NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_commands (principal TEXT NOT NULL, id TEXT NOT NULL, digest TEXT NOT NULL, revision INTEGER NOT NULL, changes TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY(principal,id))',
            'CREATE TABLE IF NOT EXISTS gateway_control_rejections (principal TEXT NOT NULL, id TEXT NOT NULL, digest TEXT NOT NULL, receipt TEXT NOT NULL, PRIMARY KEY(principal,id))',
            'CREATE TABLE IF NOT EXISTS gateway_control_devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, public_key TEXT NOT NULL, token_hash TEXT UNIQUE NOT NULL, role TEXT NOT NULL, fields TEXT NOT NULL, repositories TEXT NOT NULL, revoked INTEGER NOT NULL, created REAL NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_pairing (id TEXT PRIMARY KEY, code_hash TEXT UNIQUE NOT NULL, name TEXT NOT NULL, expires REAL NOT NULL, state TEXT NOT NULL, device_id TEXT, public_key TEXT, fields TEXT NOT NULL, repositories TEXT NOT NULL, role TEXT NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_account_address_keys (device_id TEXT PRIMARY KEY, generation TEXT NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_address_devices (device_id TEXT PRIMARY KEY)',
            'CREATE TABLE IF NOT EXISTS gateway_control_nonces (principal TEXT NOT NULL, nonce TEXT NOT NULL, expires REAL NOT NULL, PRIMARY KEY(principal,nonce))',
            'CREATE TABLE IF NOT EXISTS engineering_admission_settings (principal TEXT PRIMARY KEY, enabled INTEGER NOT NULL, revision INTEGER NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_runtime (id INTEGER PRIMARY KEY, observed REAL NOT NULL, ready INTEGER NOT NULL, prerequisites TEXT NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_validation_profiles (id TEXT PRIMARY KEY, label TEXT NOT NULL, document TEXT NOT NULL, repositories TEXT NOT NULL, created REAL NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_policy_intent (id INTEGER PRIMARY KEY, profile TEXT NOT NULL, expected_revision TEXT NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_policy_observation (id INTEGER PRIMARY KEY, revision TEXT NOT NULL, profile TEXT NOT NULL)',
            'CREATE TABLE IF NOT EXISTS gateway_control_host_requests (principal TEXT NOT NULL, id TEXT NOT NULL, request TEXT NOT NULL, state TEXT NOT NULL, created REAL NOT NULL, reviewed REAL, PRIMARY KEY(principal,id))',
            'CREATE TABLE IF NOT EXISTS gateway_control_backends (origin TEXT PRIMARY KEY, approved REAL NOT NULL)',
        ]
        for sql in statements:
            db.execute(sql)
        if not db.execute('SELECT 1 FROM gateway_control_settings WHERE id=1').fetchone():
            cfg = load(self.root)
            batch = load_policy(self.root / 'data' / 'execution-policy.json')
            initial = {key: cfg[key] for key in ('workers', 'active_chats', 'backend', 'start_at_login', 'update_mode', 'update_interval_hours', 'debug_mode')}
            initial.update(model='', public_repository_maps=public_repository_maps(self.root),
                           batch_mode=batch['default_mode'], local_validation_workers=batch['local_validation_workers'])
            db.execute('INSERT INTO gateway_control_settings VALUES (1,0,?,?,?, ?,?)',
                       (encoded(initial), encoded(initial), '[]', 'migration', self.now()))
        row = db.execute('SELECT desired,effective FROM gateway_control_settings WHERE id=1').fetchone()
        try:
            desired, effective = _credential_settings(row['desired']), _credential_settings(row['effective'])
            _credential_suspension(desired, effective, legacy=True)
        except (ValueError, TypeError, RecursionError):
            raise ControlError('github_credential_policy_unavailable', 503) from None
        if 'validation_profile' not in desired:
            from desktop.phone_policies import state
            policy = state(self.root)
            desired['validation_profile'] = policy['profile_id']
            effective['validation_profile'] = policy['profile_id']
            db.execute('UPDATE gateway_control_settings SET desired=?,effective=? WHERE id=1', (encoded(desired), encoded(effective)))
            db.execute('INSERT OR REPLACE INTO gateway_control_policy_observation VALUES (1,?,?)', (policy['revision'], policy['profile_id']))

        # Engineering is built in for verified owners, including installations
        # with an old feature pause. Viewer and revoked-device grants stay intact.
        changed = db.execute("""
            INSERT INTO engineering_admission_settings(principal,enabled,revision)
            SELECT 'paired:' || id, 1, 1 FROM gateway_control_devices
            WHERE role='owner' AND revoked=0
            ON CONFLICT(principal) DO UPDATE SET enabled=1,revision=engineering_admission_settings.revision+1
            WHERE engineering_admission_settings.enabled=0
        """).rowcount
        if changed:
            db.execute('UPDATE gateway_control_settings SET revision=revision+1,author=?,changed=? WHERE id=1',
                       ('migration:owner-job-admission', self.now()))
        db.execute('INSERT INTO gateway_control_migrations VALUES (?)', (migration,))
        if CREDENTIAL_SUSPENSION_MIGRATION not in installed:
            self._credential_suspension_schema(db)

    @staticmethod
    def _credential_suspension_schema(db):
        row = db.execute('SELECT desired,effective FROM gateway_control_settings WHERE id=1').fetchone()
        try:
            if row is None:
                raise ValueError('Missing credential policy settings')
            desired, effective = _credential_settings(row[0]), _credential_settings(row[1])
            suspended = _credential_suspension(desired, effective, legacy=True)
        except (ValueError, TypeError, RecursionError):
            raise ControlError('github_credential_policy_unavailable', 503) from None
        desired['github_credentials_suspended'] = effective['github_credentials_suspended'] = suspended
        db.execute('UPDATE gateway_control_settings SET desired=?,effective=? WHERE id=1', (encoded(desired), encoded(effective)))
        db.execute('INSERT INTO gateway_control_migrations VALUES (?)', (CREDENTIAL_SUSPENSION_MIGRATION,))

    def _sync_host_policy(self, db):
        from desktop.phone_policies import state
        policy = state(self.root)
        old = db.execute('SELECT revision FROM gateway_control_policy_observation WHERE id=1').fetchone()
        if old and old[0] == policy['revision']:
            return policy
        repos = sorted(policy['repositories']) if policy['state'] == 'READY' else []
        db.execute('UPDATE gateway_control_devices SET repositories=? WHERE revoked=0 AND id IN '
                   '(SELECT device_id FROM gateway_control_address_devices)', (encoded(repos),))
        if old:
            row = db.execute('SELECT desired,effective,pending FROM gateway_control_settings WHERE id=1').fetchone()
            try:
                desired, effective = _credential_settings(row['desired']), _credential_settings(row['effective'])
                _credential_suspension(desired, effective)
            except (ValueError, TypeError, RecursionError):
                raise ControlError('github_credential_policy_unavailable', 503) from None
            desired['validation_profile'] = policy['profile_id']
            pending = [item for item in json.loads(row['pending']) if item['field'] != 'validation_profile']
            if effective.get('validation_profile') != policy['profile_id']:
                pending.append({'field': 'validation_profile', 'reason': 'awaiting_supervisor', 'blocking_jobs': []})
            # A separate, explicit host editor action supersedes an older phone
            # selection and advances the same revision seen by both clients.
            db.execute('UPDATE gateway_control_settings SET revision=revision+1,desired=?,pending=?,author=?,changed=? WHERE id=1',
                       (encoded(desired), encoded(pending), 'local:validation-policy', self.now()))
            db.execute('DELETE FROM gateway_control_policy_intent')
        db.execute('INSERT OR REPLACE INTO gateway_control_policy_observation VALUES (1,?,?)', (policy['revision'], policy['profile_id']))
        return policy

    @staticmethod
    def installation(db):
        # The established installation identity also owns every saved job.
        try:
            row = db.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
        except sqlite3.OperationalError:
            row = None
        if not row:
            raise ControlError('gateway_not_ready', 503, 'Start Gateway before pairing or editing shared settings')
        return row[0]

    @staticmethod
    def device(db, principal):
        if not principal.startswith('paired:'):
            return None
        row = db.execute('SELECT * FROM gateway_control_devices WHERE id=? AND revoked=0', (principal[7:],)).fetchone()
        return valid_account_device(db, row)

    def grant(self, principal):
        with self.tx() as db:
            return self.device(db, principal)

    def _snapshot(self, db, principal, local=False):
        self._sync_host_policy(db)
        row = db.execute('SELECT * FROM gateway_control_settings WHERE id=1').fetchone()
        grant = self.device(db, principal)
        account = self.connected_account is not None and principal == self.connected_account
        if not local and not grant and not account:
            raise ControlError('access_revoked', 401)
        enabled = not grant or grant['role'] == 'owner'
        try:
            desired, effective = _credential_settings(row['desired']), _credential_settings(row['effective'])
            _credential_suspension(desired, effective)
        except (ValueError, TypeError, RecursionError):
            raise ControlError('github_credential_policy_unavailable', 503) from None
        desired['engineering_enabled'] = effective['engineering_enabled'] = enabled
        pending = json.loads(row['pending'])
        runtime = db.execute('SELECT * FROM gateway_control_runtime WHERE id=1').fetchone()
        prerequisites = json.loads(runtime['prerequisites']) if runtime and self.now() - runtime['observed'] <= 60 else ['runtime_observation_required']
        if grant and (grant['role'] != 'owner' or not json.loads(grant['repositories'])):
            prerequisites.append('repository_owner_permission')
        if enabled and (prerequisites or not runtime or self.now() - runtime['observed'] > 60 or not runtime['ready']):
            effective['engineering_enabled'] = False
            pending.append({'field': 'engineering_enabled', 'reason': 'setup_required', 'blocking_jobs': [], 'prerequisites': prerequisites})
        from desktop.phone_policies import choices
        repositories = json.loads(grant['repositories']) if grant else []
        capabilities = {'controlSettings.v1': True, 'engineeringAlwaysOn.v1': True}
        if grant and db.execute('SELECT 1 FROM gateway_control_address_devices WHERE device_id=?', (grant['id'],)).fetchone():
            capabilities['privateAddress.v1'] = True
        if account or capabilities.get('privateAddress.v1') and grant['role'] == 'owner':
            capabilities['connectionSettings.v1'] = True
        writable = set(HOST_FIELDS if local else PHONE_FIELDS if account else
                       PHONE_FIELDS.intersection(json.loads(grant['fields'])) if grant['role'] == 'owner' else ())
        if 'update_mode' in writable and (account or grant and grant['role'] == 'owner'):
            capabilities['marketplace.v1'] = True
            capabilities['marketplace.verify.v1'] = True
            capabilities['marketplace.plugins.v1'] = True
            capabilities['marketplace.install_enable.v1'] = True
        if 'llama_startup' in writable and startup_limit(self.root, desired['backend']) is not None:
            # Legacy journals have no preference. Never project the local profile or its paths.
            desired.setdefault('llama_startup', {})
            effective.setdefault('llama_startup', {})
            capabilities['llamaStartup.v1'] = True
        else:
            writable.discard('llama_startup')
            desired.pop('llama_startup', None)
            effective.pop('llama_startup', None)
        return {'schema': SCHEMA, 'installation_id': self.installation(db), 'principal_id': principal,
                'revision': row['revision'], 'observed_at': self.now(), 'changed_at': row['changed'], 'changed_by': row['author'],
                'desired': desired, 'effective': effective, 'pending': pending,
                'writable_fields': sorted(writable),
                'role': 'owner' if local or account else grant['role'],
                'capabilities': capabilities,
                'repositories': repositories,
                'validation_profiles': choices(db, None if local or account else repositories),
                'approved_backends': self._backend_options(db, desired['backend']),
                'host_requests': self._host_requests(db, principal),
                'engineering_prerequisites': prerequisites}

    def snapshot(self, principal='local:single-user', local=False):
        with self.tx() as db:
            return self._snapshot(db, principal, local)

    def patch(self, principal, payload, *, local=False):
        if (not isinstance(payload, dict) or set(payload) != {'installation_id', 'expected_revision', 'command_id', 'changes'}
                or not isinstance(payload['command_id'], str) or not ID.fullmatch(payload['command_id'])
                or type(payload['expected_revision']) is not int or payload['expected_revision'] < 0):
            raise ControlError('invalid_settings_command')
        digest = hashlib.sha256(encoded(payload).encode()).hexdigest()
        with self.tx() as db:
            snapshot = self._snapshot(db, principal, local)
            if payload['installation_id'] != snapshot['installation_id']:
                raise ControlError('installation_changed', 409)
            previous = db.execute('SELECT * FROM gateway_control_commands WHERE principal=? AND id=?', (principal, payload['command_id'])).fetchone()
            rejected = db.execute('SELECT * FROM gateway_control_rejections WHERE principal=? AND id=?', (principal, payload['command_id'])).fetchone()
            if rejected:
                if rejected['digest'] != digest:
                    raise ControlError('command_identity_conflict', 409)
                return self._visible_rejection(rejected['receipt'], snapshot)
            if previous:
                if previous['digest'] != digest:
                    raise ControlError('command_identity_conflict', 409)
                return self._receipt(db, principal, payload['command_id'], local)
            count = db.execute('SELECT (SELECT COUNT(*) FROM gateway_control_commands) + '
                               '(SELECT COUNT(*) FROM gateway_control_rejections)').fetchone()[0]
            if count >= MAX_COMMANDS:
                raise ControlError('command_journal_full', 503)
            if payload['expected_revision'] != snapshot['revision']:
                return self._rejection(db, principal, payload, digest, snapshot, ControlError('settings_changed_elsewhere', 409))
            changes = payload['changes']
            if not isinstance(changes, dict) or set(changes) - set(snapshot['writable_fields']):
                return self._rejection(db, principal, payload, digest, snapshot, ControlError('field_permission_required', 403))
            try:
                listener = None
                if 'backend' in changes:
                    if self.listener:
                        listener = self.listener()
                    else:
                        cfg = load(self.root)
                        listener = (cfg['bind_host'], cfg['port'], cfg['network_hostnames'].split(',') + [socket.gethostname()])
                limit = (startup_limit(self.root, changes.get('backend', snapshot['desired']['backend']))
                         if 'llama_startup' in changes else None)
                updated = validate_changes(changes, snapshot['desired'], local=local, listener=listener,
                                           approved_backends=snapshot['approved_backends'], llama_limit=limit)
                if 'validation_profile' in changes:
                    from desktop.phone_policies import approved, state
                    approved(db, changes['validation_profile'])
                    if changes['validation_profile'] not in snapshot['validation_profiles']:
                        raise ControlError('repository_permission_required', 403)
                    policy = state(self.root)
                    observed = db.execute('SELECT revision FROM gateway_control_policy_observation WHERE id=1').fetchone()
                    if not observed or observed[0] != policy['revision']:
                        return self._rejection(db, principal, payload, digest, self._snapshot(db, principal, local), ControlError('settings_changed_elsewhere', 409))
                if 'host_request' in changes and db.execute("SELECT 1 FROM gateway_control_host_requests WHERE principal=? AND state='waiting_pc'", (principal,)).fetchone():
                    raise ControlError('host_request_pending', 409)
            except ControlError as error:
                return self._rejection(db, principal, payload, digest, snapshot, error)
            if 'validation_profile' in changes:
                db.execute('INSERT OR REPLACE INTO gateway_control_policy_intent VALUES (1,?,?)', (changes['validation_profile'], policy['revision']))
            if 'host_request' in changes:
                db.execute("INSERT INTO gateway_control_host_requests VALUES (?,?,?,'waiting_pc',?,NULL)",
                           (principal, payload['command_id'], changes['host_request'], self.now()))
                updated.pop('host_request')
            if 'engineering_enabled' in changes:
                current = db.execute('SELECT revision FROM engineering_admission_settings WHERE principal=?', (principal,)).fetchone()
                db.execute('INSERT OR REPLACE INTO engineering_admission_settings VALUES (?,?,?)',
                           (principal, changes['engineering_enabled'], (current[0] if current else 0) + 1))
            updated.pop('engineering_enabled')
            effective = dict(snapshot['effective'])
            effective.pop('engineering_enabled')
            if 'github_credentials_suspended' in changes:
                # This host decision is effective in the committing transaction,
                # independently of runtime readiness or deferred worker settings.
                effective['github_credentials_suspended'] = updated['github_credentials_suspended']
            # This preference becomes effective for the next explicit desktop launch only.
            # A scoped edit or host opt-out must not erase a previously saved preference.
            if 'llama_startup' not in updated:
                stored = json.loads(db.execute('SELECT desired FROM gateway_control_settings WHERE id=1').fetchone()[0])
                if 'llama_startup' in stored:
                    updated['llama_startup'] = stored['llama_startup']
            if 'llama_startup' in updated:
                effective['llama_startup'] = updated['llama_startup']
            pending = [item for item in snapshot['pending'] if item['field'] not in changes and item['field'] != 'engineering_enabled']
            for field in changes:
                if field not in {'engineering_enabled', 'host_request'} and updated[field] != effective[field]:
                    pending.append({'field': field, 'reason': 'awaiting_supervisor', 'blocking_jobs': []})
            revision = snapshot['revision'] + 1
            db.execute('UPDATE gateway_control_settings SET revision=?,desired=?,effective=?,pending=?,author=?,changed=? WHERE id=1',
                       (revision, encoded(updated), encoded(effective), encoded(pending), principal, self.now()))
            db.execute('INSERT INTO gateway_control_commands VALUES (?,?,?,?,?,?)',
                       (principal, payload['command_id'], digest, revision, encoded(changes), self.now()))
            return self._receipt(db, principal, payload['command_id'], local)

    @staticmethod
    def _rejection(db, principal, payload, digest, snapshot, error):
        receipt = {'schema': 'gptmobile.gateway.command.v1', 'command_id': payload['command_id'],
                   'installation_id': snapshot['installation_id'], 'principal_id': principal,
                   'revision': snapshot['revision'], 'status': 'rejected', 'dispatch_state': 'not_dispatched',
                   'http_status': error.status, 'error': {'code': error.code, 'message': str(error)}, 'snapshot': snapshot}
        db.execute('INSERT INTO gateway_control_rejections VALUES (?,?,?,?)', (principal, payload['command_id'], digest, encoded(receipt)))
        return receipt

    @staticmethod
    def _visible_rejection(document, current):
        receipt = json.loads(document)
        if 'llama_startup' not in current['writable_fields']:
            # Replaying a rejected command cannot restore a withdrawn field in the phone UI.
            previous = receipt['snapshot']
            for state in ('desired', 'effective'):
                previous[state].pop('llama_startup', None)
            previous['writable_fields'] = [key for key in previous['writable_fields'] if key != 'llama_startup']
            previous['capabilities'].pop('llamaStartup.v1', None)
        return receipt

    def _receipt(self, db, principal, command_id, local=False):
        row = db.execute('SELECT * FROM gateway_control_commands WHERE principal=? AND id=?', (principal, command_id)).fetchone()
        if not row:
            rejected = db.execute('SELECT receipt FROM gateway_control_rejections WHERE principal=? AND id=?', (principal, command_id)).fetchone()
            if rejected:
                return self._visible_rejection(rejected[0], self._snapshot(db, principal, local))
            raise ControlError('command_not_found', 404)
        snapshot = self._snapshot(db, principal, local)
        fields = set(json.loads(row['changes']))
        pending = [item for item in snapshot['pending'] if item['field'] in fields]
        status = 'setup_required' if any(x['reason'] in {'probe_failed', 'invalid_backend', 'host_action_required', 'runtime_unavailable', 'setup_required', 'validation_policy_changed', 'validation_profile_changed', 'validation_profile_setup_required'} for x in pending) else 'waiting_for_jobs' if pending else 'applied'
        if 'host_request' in fields:
            status = db.execute('SELECT state FROM gateway_control_host_requests WHERE principal=? AND id=?', (principal, command_id)).fetchone()[0]
        elif any(snapshot['desired'].get(key) != value for key, value in json.loads(row['changes']).items()):
            status = 'superseded'
        return {'schema': 'gptmobile.gateway.command.v1', 'command_id': command_id,
                'installation_id': snapshot['installation_id'], 'principal_id': principal,
                'revision': row['revision'], 'status': status, 'requested': json.loads(row['changes']), 'snapshot': snapshot}

    @staticmethod
    def _host_requests(db, principal=None):
        where, parameters = (' WHERE principal=?', (principal,)) if principal is not None else ('', ())
        rows = db.execute('SELECT * FROM gateway_control_host_requests' + where +
                          " ORDER BY (state='waiting_pc') DESC,created DESC LIMIT " + ('16' if principal else '128'), parameters)
        return [{'command_id': row['id'], 'principal_id': row['principal'], 'request': row['request'],
                 'status': row['state'], 'created_at': row['created'], 'reviewed_at': row['reviewed']} for row in rows]

    def host_requests(self):
        with self.tx() as db:
            return {'items': self._host_requests(db)}

    def review_host_request(self, payload):
        if (not isinstance(payload, dict) or set(payload) != {'installation_id', 'principal_id', 'command_id'}
                or not isinstance(payload['principal_id'], str) or len(payload['principal_id']) > 256
                or not isinstance(payload['command_id'], str) or not ID.fullmatch(payload['command_id'])):
            raise ControlError('invalid_host_request')
        with self.tx() as db:
            if payload['installation_id'] != self.installation(db):
                raise ControlError('installation_changed', 409)
            row = db.execute('SELECT state FROM gateway_control_host_requests WHERE principal=? AND id=?', (payload['principal_id'], payload['command_id'])).fetchone()
            if not row:
                raise ControlError('command_not_found', 404)
            db.execute("UPDATE gateway_control_host_requests SET state='reviewed',reviewed=COALESCE(reviewed,?) WHERE principal=? AND id=?",
                       (self.now(), payload['principal_id'], payload['command_id']))
            return self._receipt(db, payload['principal_id'], payload['command_id'], local=True)

    @staticmethod
    def _backend_options(db, current):
        # Reserve one slot for the currently host-selected route. Approval is
        # bounded and never imports the old prototype's broader grants.
        return list(dict.fromkeys([current, *(row[0] for row in db.execute(
            'SELECT origin FROM gateway_control_backends ORDER BY approved,origin LIMIT 15'))]))

    def approve_backend(self, origin):
        with self.tx() as db:
            current = self._snapshot(db, 'local:single-user', local=True)['desired']
            cfg = load(self.root)
            listener = self.listener() if self.listener else (cfg['bind_host'], cfg['port'], cfg['network_hostnames'].split(',') + [socket.gethostname()])
            validate_changes({'backend': origin}, current, local=True, listener=listener)
            if (not db.execute('SELECT 1 FROM gateway_control_backends WHERE origin=?', (origin,)).fetchone()
                    and db.execute('SELECT COUNT(*) FROM gateway_control_backends').fetchone()[0] >= 15):
                raise ControlError('approved_backends_full', 409)
            db.execute('INSERT OR IGNORE INTO gateway_control_backends VALUES (?,?)', (origin, self.now()))
            return {'backend': origin, 'approved': True}

    def observe_runtime(self, ready, prerequisites):
        with self.tx() as db:
            db.execute('INSERT INTO gateway_control_runtime VALUES (1,?,?,?) ON CONFLICT(id) DO UPDATE SET '
                       'observed=excluded.observed, ready=excluded.ready, prerequisites=excluded.prerequisites '
                       'WHERE ready != excluded.ready OR prerequisites != excluded.prerequisites '
                       'OR observed > excluded.observed OR observed <= excluded.observed-30',
                       (self.now(), bool(ready), encoded(prerequisites)))

    def receipt(self, principal, command_id, local=False):
        with self.tx() as db:
            return self._receipt(db, principal, command_id, local)

    def apply_observed(self, revision, effective, pending):
        with self.tx() as db:
            row = db.execute('SELECT revision,desired,effective,pending FROM gateway_control_settings WHERE id=1').fetchone()
            if row['revision'] != revision:
                return False
            try:
                stored = _credential_settings(row['desired'])
                suspended = _credential_suspension(stored, _credential_settings(row['effective']))
            except (ValueError, TypeError, RecursionError):
                raise ControlError('github_credential_policy_unavailable', 503) from None
            # Runtime observation cannot grant credential authority or defer a
            # decision that the local host already committed synchronously.
            effective = dict(effective, github_credentials_suspended=suspended)
            # Runtime observations never set or clear preferences for an external process.
            effective.pop('llama_startup', None)
            if 'llama_startup' in stored:
                effective['llama_startup'] = stored['llama_startup']
            pending = [item for item in pending if item['field'] not in {'github_credentials_suspended', 'llama_startup'}]
            values = encoded(effective), encoded(pending)
            if values != (row['effective'], row['pending']):
                db.execute('UPDATE gateway_control_settings SET effective=?,pending=? WHERE id=1', values)
            return True

    @staticmethod
    def digest(value):
        return hashlib.sha256(value.encode()).hexdigest()

    def pairing_create(self, payload, *, connect=False, address=False):
        name = payload.get('name', 'Android phone')
        fields = payload.get('fields', sorted(FIELDS))
        repositories = payload.get('repositories', [])
        role = payload.get('role', 'owner')
        allowed = self._owner_fields() if role == 'owner' and not connect else FIELDS
        if 'fields' not in payload or address and fields == sorted(FIELDS):
            fields = sorted(allowed)
        if (not isinstance(name, str) or not 1 <= len(name) <= 100 or any(ord(c) < 32 for c in name)
                or role not in {'owner', 'viewer'} or not isinstance(fields, list) or any(x not in allowed for x in fields)
                or not isinstance(repositories, list) or len(repositories) > 256
                or any(not isinstance(x, str) or not REPOSITORY.fullmatch(x) for x in repositories)):
            raise ControlError('invalid_pairing_scope')
        # A PC-issued connection link grants exactly one named repository. Wider
        # management grants continue through the fingerprint-confirmation flow.
        if connect and (role != 'owner' or fields != ['engineering_enabled'] or len(repositories) != 1):
            raise ControlError('invalid_connection_scope')
        code, ident = secrets.token_urlsafe(32), uuid.uuid4().hex
        with self.tx() as db:
            installation = self.installation(db)
            db.execute('DELETE FROM gateway_control_pairing WHERE expires<=?', (self.now(),))
            if db.execute('SELECT COUNT(*) FROM gateway_control_pairing').fetchone()[0] >= 16:
                raise ControlError('too_many_pairing_invitations', 429)
            expires = int(self.now()) + (120 if connect else 300)
            state = 'address_ready' if address else 'connect_ready' if connect else 'unused'
            db.execute('INSERT INTO gateway_control_pairing VALUES (?,?,?,?,?,NULL,NULL,?,?,?)',
                       (ident, self.digest(code), name, expires, state, encoded(sorted(set(fields))), encoded(sorted(set(repositories))), role))
        return {'pairing_id': ident, 'code': code, 'installation_id': installation, 'expires_at': expires}

    def _approval_scope(self):
        from desktop.phone_policies import state
        policy = state(self.root)
        repositories = sorted(policy['repositories']) if policy['state'] == 'READY' else []
        return encoded(sorted(self._owner_fields())), encoded(repositories)

    def retire_superseded_requests(self):
        # The supervisor has generated a new management secret. Old nearby
        # proofs can no longer be finished. Keep invitations and issued grants.
        if self.path.is_file():
            try:
                with self.tx() as db:
                    db.execute("DELETE FROM gateway_control_pairing WHERE id GLOB 'ask_*'")
            except sqlite3.Error:
                raise ControlError('pairing_storage_unavailable', 503) from None

    def _request_approval(self, db, code, name, public_key, expires, peer, popup):
        # Only the signed claim can create a pending request. Discovery never
        # writes to storage. Leave room for PC-created recovery invitations.
        now = self.now()
        if not peer or expires <= now:
            raise ControlError('approval_unavailable', 401)
        if db.execute('SELECT 1 FROM gateway_control_devices WHERE public_key=? AND revoked=1', (public_key,)).fetchone():
            raise ControlError('access_revoked', 401)
        prefix = 'ask_' + self.digest(peer)[:16] + '_'
        db.execute('DELETE FROM gateway_control_pairing WHERE expires<=?', (now,))
        peer_requests = db.execute('SELECT state FROM gateway_control_pairing WHERE id GLOB ?', (prefix + '*',)).fetchall()
        if (db.execute('SELECT COUNT(*) FROM gateway_control_pairing').fetchone()[0] >= 12
                or len(peer_requests) >= 2 or (popup and any(x['state'] == 'awaiting_confirmation' for x in peer_requests))):
            raise ControlError('too_many_approval_requests', 429)
        fields, repos = self._approval_scope()
        # Preserve the peer prefix and existing code-based IDs. A separate
        # marker distinguishes phone requests without changing stored grants.
        ident = prefix + uuid.uuid4().hex + ('_popup' if popup else '')
        db.execute('INSERT INTO gateway_control_pairing VALUES (?,?,?,?,?,?,?,?,?,?)',
                   (ident, self.digest(code), name, expires, 'awaiting_confirmation',
                    uuid.uuid4().hex, public_key, fields, repos, 'owner'))

    def pairing_claim(self, code, payload, *, approval_expiry=None, peer='', challenge=None):
        from desktop.phone_approval import popup_available, signal_request_change
        supplied = None
        popup = created = False
        if isinstance(payload, dict) and approval_expiry is not None:
            payload = dict(payload)
            if 'request_approval' in payload:
                if payload.pop('request_approval') is not True or 'pairing_code' in payload:
                    raise ControlError('invalid_pairing_claim')
                popup = True
            supplied = payload.pop('pairing_code', None)
        if not isinstance(payload, dict) or set(payload) != {'installation_id', 'device_name', 'public_key'}:
            raise ControlError('invalid_pairing_claim')
        name = payload['device_name']
        if (not isinstance(name, str) or len(name) > 100 or not name.strip()
                or any(unicodedata.category(c) in {'Cc', 'Cf', 'Cs', 'Zl', 'Zp'} for c in name)):
            raise ControlError('invalid_device_name')
        # Commit the new claim before consuming a valid fallback code. A full
        # queue, revoked key or failed write must not strand the owner's code.
        with ExitStack() as admission, self.tx() as db:
            if payload['installation_id'] != self.installation(db):
                raise ControlError('installation_changed', 409)
            row = db.execute('SELECT * FROM gateway_control_pairing WHERE code_hash=? AND expires>?', (self.digest(code), self.now())).fetchone()
            if not row and approval_expiry is not None:
                # Discovery and recovery cannot create a popup. Only a signed
                # request explicitly choosing the live desktop or a valid code can.
                if popup:
                    if not popup_available(self.root):
                        raise ControlError('pairing_popup_unavailable', 409)
                else:
                    if challenge is None:
                        raise ControlError('pairing_code_required', 401)
                    admission.enter_context(challenge.reserve(supplied))
                self._request_approval(db, code, name, payload['public_key'], approval_expiry, peer, popup)
                created = True
                row = db.execute('SELECT * FROM gateway_control_pairing WHERE code_hash=?', (self.digest(code),)).fetchone()
            if not row or row['public_key'] and row['public_key'] != payload['public_key']:
                raise ControlError('pairing_expired_or_used', 401)
            self._check_pairing_state(row)
            state = row['state']
            if state in {'unused', 'connect_ready'}:
                state = 'connect_approved' if state == 'connect_ready' else 'awaiting_confirmation'
                db.execute("UPDATE gateway_control_pairing SET name=?,state=?,device_id=?,public_key=? WHERE id=?",
                           (name, state, uuid.uuid4().hex, payload['public_key'], row['id']))
            result = {'pairing_id': row['id'], 'state': 'approved' if state == 'connect_approved' else state, 'expires_at': int(row['expires'])}
            if created:
                # The local list also takes tx(), so it cannot race the insert.
                # Roll back a new popup if the notification cannot be queued.
                signal_request_change(self.root, required=popup)
            return result

    @staticmethod
    def _check_pairing_state(row):
        if row['state'] == 'cancelled':
            raise ControlError('pairing_cancelled', 409)
        if row['state'] == 'denied':
            if row['id'].endswith('_popup'):
                raise ControlError('pairing_denied', 403)
            raise ControlError('pairing_expired_or_used', 401)

    def pairing_key_allowed(self, code, public_key):
        # Refuse unknown invitations before consuming replay-cache entries for
        # an unauthenticated public key.
        with self.tx() as db:
            row = db.execute('SELECT id,public_key,state FROM gateway_control_pairing WHERE code_hash=? AND expires>?',
                             (self.digest(code), self.now())).fetchone()
            if (not row or row['public_key'] and row['public_key'] != public_key
                    or row['state'] == 'denied' and not row['id'].endswith('_popup')):
                raise ControlError('pairing_expired_or_used', 401)

    def pairings(self, fingerprint=''):
        from desktop.phone_approval import match_text
        with self.tx() as db:
            installation = self.installation(db)
            rows = db.execute('SELECT * FROM gateway_control_pairing WHERE expires>? ORDER BY expires', (self.now(),)).fetchall()
            return [{'pairing_id': x['id'], 'device_name': x['name'], 'state': x['state'], 'expires_at': x['expires'],
                     'device_id': x['device_id'] if x['id'].startswith('ask_') else None,
                     'key_fingerprint': self.digest(x['public_key']) if x['public_key'] else None,
                     'phone_request': x['id'].endswith('_popup'),
                     'code_claimed': x['id'].startswith('ask_') and not x['id'].endswith('_popup'),
                     'approval_match': match_text(installation, fingerprint, x['code_hash'], x['public_key'])
                     if fingerprint and x['id'].startswith('ask_') else None,
                     'fields': json.loads(x['fields']), 'repositories': json.loads(x['repositories']), 'role': x['role']} for x in rows]

    def pairing_confirm(self, pairing_id, approved):
        if type(approved) is not bool:
            raise ControlError('invalid_pairing_confirmation')
        with self.tx() as db:
            row = db.execute('SELECT * FROM gateway_control_pairing WHERE id=? AND expires>?', (pairing_id, self.now())).fetchone()
            # A stale dialog must never revoke a trusted phone. Nearby code
            # and popup requests both consume the owner's first decision.
            if (not row or row['state'] not in {'awaiting_confirmation', 'approved'}
                    or row['id'].startswith('ask_') and row['state'] != 'awaiting_confirmation'):
                raise ControlError('pairing_not_pending', 409)
            db.execute('UPDATE gateway_control_pairing SET state=? WHERE id=?', ('approved' if approved else 'denied', pairing_id))
            if not approved and row['device_id']:
                db.execute('UPDATE gateway_control_devices SET revoked=1 WHERE id=?', (row['device_id'],))
        return {'pairing_id': pairing_id, 'state': 'approved' if approved else 'denied'}

    def _claimed_pairing(self, db, code, payload):
        if (not isinstance(payload, dict) or set(payload) != {'pairing_id', 'public_key'}
                or not isinstance(payload['pairing_id'], str)):
            raise ControlError('invalid_pairing_finish')
        row = db.execute('SELECT * FROM gateway_control_pairing WHERE id=? AND code_hash=? AND expires>?',
                         (payload['pairing_id'], self.digest(code), self.now())).fetchone()
        if not row or row['public_key'] != payload['public_key']:
            raise ControlError('pairing_expired_or_used', 401)
        return row

    def pairing_cancel(self, code, payload):
        from desktop.phone_approval import signal_request_change
        with self.tx() as db:
            row = self._claimed_pairing(db, code, payload)
            if not row['id'].startswith('ask_'):
                raise ControlError('invalid_pairing_cancellation')
            result = {'pairing_id': row['id'], 'state': 'cancelled'}
            if row['state'] == 'cancelled':
                return result
            self._check_pairing_state(row)
            if db.execute('SELECT 1 FROM gateway_control_devices WHERE id=?', (row['device_id'],)).fetchone():
                raise ControlError('pairing_already_completed', 409)
            # Keep a tombstone until ticket expiry. A delayed retry cannot
            # redisplay the request or consume a second slot after cancellation.
            db.execute("UPDATE gateway_control_pairing SET state='cancelled' WHERE id=?", (row['id'],))
        signal_request_change(self.root)
        return result

    def pairing_finish(self, code, payload, secret):
        with self.tx() as db:
            row = self._claimed_pairing(db, code, payload)
            self._check_pairing_state(row)
            if row['state'] not in {'approved', 'connect_approved'}:
                return {'pairing_id': row['id'], 'state': 'awaiting_confirmation'}, 202
            if row['id'].startswith('ask_'):
                if (row['fields'], row['repositories']) != self._approval_scope():
                    raise ControlError('approval_scope_changed', 409)
                if db.execute('SELECT 1 FROM gateway_control_devices WHERE public_key=? AND revoked=1',
                              (row['public_key'],)).fetchone():
                    raise ControlError('access_revoked', 401)
                result = self._issue_device(db, row, secret, True)
                db.execute('INSERT OR IGNORE INTO gateway_control_address_devices VALUES (?)', (row['device_id'],))
                return result, 200
            return self._issue_device(db, row, secret, row['state'] == 'connect_approved'), 200

    def _owner_fields(self):
        return PHONE_FIELDS if startup_limit(self.root, load(self.root)['backend']) is not None else FIELDS

    def connect_account_key(self, public_key, generation, secret):
        from desktop.phone_policies import state
        from desktop.account_address import tag, credential_key
        with self.tx() as db:
            installation = self.installation(db)
            key = credential_key(self.root)
            if key is None or not hmac.compare_digest(generation, tag(key, 'credential generation', installation)):
                raise ControlError('account_connection_changed', 403)
            # Bind revocation to the device key, including after a host credential rotation.
            device_id = tag(secret, 'account device', installation, public_key)[:32]
            if not db.execute('SELECT 1 FROM gateway_account_address_keys WHERE device_id=?', (device_id,)).fetchone():
                if db.execute('SELECT COUNT(*) FROM gateway_account_address_keys').fetchone()[0] >= 128:
                    raise ControlError('account_device_limit', 429)
            policy = state(self.root)
            repos = sorted(policy['repositories']) if policy['state'] == 'READY' else []
            row = dict(device_id=device_id, name='Android · GitHub credential', public_key=public_key,
                       role='owner', fields=encoded(sorted(self._owner_fields())), repositories=encoded(repos))
            db.execute('INSERT OR REPLACE INTO gateway_account_address_keys VALUES (?,?)', (device_id, generation))
            receipt = self._issue_device(db, row, secret, True)
            db.execute('INSERT OR IGNORE INTO gateway_control_address_devices VALUES (?)', (device_id,))
            db.execute('UPDATE gateway_control_devices SET repositories=? WHERE id=?', (encoded(repos), device_id))
            return receipt

    def connect_address(self, code, public_key, secret):
        with self.tx() as db:
            row = db.execute('SELECT * FROM gateway_control_pairing WHERE code_hash=? AND expires>?',
                             (self.digest(code), self.now())).fetchone()
            if not row or row['state'] not in {'address_ready', 'address_connected'}:
                raise ControlError('address_expired', 401)
            if row['state'] == 'address_ready':
                db.execute("UPDATE gateway_control_pairing SET state='address_connected',device_id=?,public_key=? WHERE id=?",
                           (uuid.uuid4().hex, public_key, row['id']))
                row = db.execute('SELECT * FROM gateway_control_pairing WHERE id=?', (row['id'],)).fetchone()
            if row['public_key'] != public_key:
                raise ControlError('address_already_used', 403)
            result = self._issue_device(db, row, secret, True)
            db.execute('INSERT OR IGNORE INTO gateway_control_address_devices VALUES (?)', (row['device_id'],))
            from desktop.phone_policies import state
            policy = state(self.root)
            repos = sorted(policy['repositories']) if policy['state'] == 'READY' else []
            db.execute('UPDATE gateway_control_devices SET repositories=? WHERE id=?', (encoded(repos), row['device_id']))
            return result

    def _issue_device(self, db, row, secret, quick):
        # Reconstruct the same response after a lost delivery. Only its hash
        # is stored; the server secret is protected separately from exports.
        token = base64.urlsafe_b64encode(hmac.new(secret, ('control-device:' + row['device_id']).encode(), hashlib.sha256).digest()).decode().rstrip('=')
        db.execute('INSERT OR IGNORE INTO gateway_control_devices VALUES (?,?,?,?,?,?,?,0,?)',
                   (row['device_id'], row['name'], row['public_key'], self.digest(token), row['role'], row['fields'], row['repositories'], self.now()))
        device = self.device(db, 'paired:' + row['device_id'])
        if not device:
            raise ControlError('access_revoked', 401)
        db.execute('INSERT OR IGNORE INTO engineering_admission_settings VALUES (?,?,0)', ('paired:' + row['device_id'], int(device['role'] == 'owner')))
        return {'token': token, 'installation_id': self.installation(db), 'principal_id': 'paired:' + row['device_id'],
                'device_id': row['device_id'], 'role': row['role'], 'engineering_connection': quick}

    def authenticate(self, token):
        if not token or len(token) > 256:
            raise ControlError('device_credential_required', 401)
        with self.tx() as db:
            row = db.execute('SELECT * FROM gateway_control_devices WHERE token_hash=? AND revoked=0', (self.digest(token),)).fetchone()
            device = valid_account_device(db, row)
            if not device:
                raise ControlError('access_revoked', 401)
            return device

    def nonce(self, principal, nonce, timestamp):
        if not isinstance(nonce, str) or not re.fullmatch('[a-fA-F0-9-]{16,64}', nonce) or abs(self.now() - timestamp) > 90:
            raise ControlError('signature_expired', 401)
        with self.tx() as db:
            db.execute('DELETE FROM gateway_control_nonces WHERE expires<=?', (self.now(),))
            if db.execute('SELECT COUNT(*) FROM gateway_control_nonces').fetchone()[0] >= 20000:
                raise ControlError('replay_cache_full', 429)
            try:
                db.execute('INSERT INTO gateway_control_nonces VALUES (?,?,?)', (principal, nonce, self.now() + 180))
            except sqlite3.IntegrityError:
                raise ControlError('request_replayed', 401) from None

    def devices(self):
        with self.tx() as db:
            return [{'device_id': x['id'], 'principal_id': 'paired:' + x['id'], 'name': x['name'], 'role': x['role'],
                     'fields': json.loads(x['fields']), 'repositories': json.loads(x['repositories']),
                     'revoked': bool(x['revoked']), 'key_fingerprint': self.digest(x['public_key'])}
                    for x in db.execute('SELECT * FROM gateway_control_devices ORDER BY created DESC')]

    def revoke(self, device_id):
        with self.tx() as db:
            db.execute('UPDATE gateway_control_devices SET revoked=1 WHERE id=?', (device_id,))
        return {'device_id': device_id, 'revoked': True}


def valid_account_device(db, row):
    if not row:
        return None
    if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_account_address_keys'").fetchone():
        binding = db.execute('SELECT generation FROM gateway_account_address_keys WHERE device_id=?', (row['id'],)).fetchone()
        if binding:
            from desktop.account_address import tag, credential_key
            root = Path(db.execute('PRAGMA database_list').fetchone()[2]).parent.parent
            key = credential_key(root)
            if key is None or not hmac.compare_digest(binding[0], tag(key, 'credential generation', ControlStore.installation(db))):
                return None
    return dict(row)


def retained_device_grant(path, principal):
    """Read-only runtime recheck; never initialize tables or grant a shared user."""
    if not principal.startswith('paired:'):
        return None
    try:
        db = sqlite3.connect(Path(path).resolve().as_uri() + '?mode=ro', uri=True, timeout=2)
        try:
            db.row_factory = sqlite3.Row
            row = db.execute('SELECT * FROM gateway_control_devices WHERE id=? AND revoked=0', (principal[7:],)).fetchone()
            return valid_account_device(db, row)
        finally:
            db.close()
    except (OSError, sqlite3.Error):
        return None
