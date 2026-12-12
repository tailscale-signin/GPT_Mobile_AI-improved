"""Conservative per-GitHub-credential API pacing shared by Gateway engineering jobs.

Serializes HTTP requests across concurrent read bundles and retains rate-limit
cooldowns without holding a worker. This is not a GitHub credential manager.
"""
import hashlib
import math
import threading
import time
from contextlib import contextmanager
from email.utils import parsedate_to_datetime
from types import SimpleNamespace
from typing import NamedTuple

import requests

from v14.batch import BatchTransportWait, is_rate_limit_response, retry_delay


class GitHubApiRateWait(requests.HTTPError):
    def __init__(self, seconds, *, reason='RATE_LIMIT_COOLDOWN'):
        super().__init__('GitHub API capacity is temporarily unavailable')
        self.dispatched = False
        self.reason = reason
        self.response = SimpleNamespace(status_code=429, headers={
            'Retry-After': str(max(1, math.ceil(seconds)))})


class GitHubTransportWait(BatchTransportWait):
    """Local admission stopped before the physical GitHub request."""
    dispatched = False

    def __init__(self, seconds):
        super().__init__({}, max(1, math.ceil(seconds)))


class TransportWindow(NamedTuple):
    generation: int = 0
    failures: int = 0
    retry_at: float = 0
    probe_until: float = 0

    def admit(self, now, mutating):
        if self.failures < 3:
            return self
        remaining = max(self.retry_at, self.probe_until) - now
        if remaining > 0 or mutating:
            raise GitHubTransportWait(remaining)
        # A killed host cannot strand the half-open slot. A replacement gets a new fence.
        return self._replace(generation=self.generation + 1, probe_until=now + 120)

    def finish(self, permit, now, result):
        if permit.generation != self.generation:
            return self
        if result == 'response':
            return TransportWindow(self.generation + 1) if self.failures else self
        if result == 'transient':
            failures = min(8, self.failures + 1)
            if failures >= 3:
                return TransportWindow(self.generation + 1, failures, now + min(120, 5 * 2 ** (failures - 3)), 0)
            return self._replace(failures=failures)
        return self._replace(probe_until=0) if permit.probe_until else self


class PrimaryQuota(NamedTuple):
    remaining: int | None = None
    reset_at: float = 0

    def observe(self, remaining, reset_at, now):
        if reset_at <= now:
            return self
        if self.remaining is not None and self.reset_at > now:
            # Concurrent regions and delayed responses can report a larger
            # remaining count. Never replenish already reserved calls in an
            # active window, including when another credential reports it.
            return PrimaryQuota(min(self.remaining, remaining), max(self.reset_at, reset_at))
        return PrimaryQuota(remaining, reset_at)

    def admit(self, now, reserve):
        if self.remaining is None or self.reset_at <= now:
            return PrimaryQuota()
        if self.remaining <= reserve:
            reason = 'FOREGROUND_RESERVE' if reserve and self.remaining > 0 else 'OBSERVED_QUOTA_EXHAUSTED'
            raise GitHubApiRateWait(self.reset_at - now, reason=reason)
        # This is a conservative local admission, not an exact GitHub billing
        # count. Responses remain authoritative for costs above one request.
        return self._replace(remaining=self.remaining - 1)


class DurableGitHubCooldowns:
    def __init__(self, transaction):
        self.transaction = transaction

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_github_cooldowns ('
                   'credential_hash TEXT NOT NULL, resource TEXT NOT NULL, retry_at REAL NOT NULL, '
                   'PRIMARY KEY(credential_hash,resource))')

    @staticmethod
    def primary_schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_github_accounts ('
                   'credential_hash TEXT PRIMARY KEY, account_hash TEXT NOT NULL)')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_github_primary ('
                   'quota_hash TEXT NOT NULL, resource TEXT NOT NULL, remaining INTEGER NOT NULL, '
                   'reset_at REAL NOT NULL, PRIMARY KEY(quota_hash,resource))')

    @staticmethod
    def primary_key(db, key):
        row = db.execute('SELECT account_hash FROM engineering_github_accounts WHERE credential_hash=?', (key,)).fetchone()
        return row[0] if row else key

    @staticmethod
    def primary_update(db, key, resource, transition):
        row = db.execute('SELECT remaining,reset_at FROM engineering_github_primary WHERE quota_hash=? AND resource=?',
                         (key, resource)).fetchone()
        before = PrimaryQuota(*row) if row else PrimaryQuota()
        after = transition(before)
        if after != before:
            if after.remaining is None:
                db.execute('DELETE FROM engineering_github_primary WHERE quota_hash=? AND resource=?', (key, resource))
            else:
                db.execute('INSERT OR REPLACE INTO engineering_github_primary VALUES(?,?,?,?)', (key, resource, *after))
        return after

    def primary(self, key, resource, transition):
        def update(db):
            self.primary_schema(db)
            return self.primary_update(db, self.primary_key(db, key), resource, transition)
        return self.transaction(update)

    def bind_account(self, key, account, now):
        def bind(db):
            self.primary_schema(db)
            previous = self.primary_key(db, key)
            if previous not in {key, account}:
                raise ValueError('GitHub credential account identity changed')
            self.schema(db)
            # A throttle can precede identity verification or credential
            # rotation. Join its absolute deadline without restarting the wait.
            for resource, retry_at in db.execute(
                    'SELECT resource,retry_at FROM engineering_github_cooldowns WHERE credential_hash=? AND retry_at>?',
                    (key, now)).fetchall():
                db.execute('INSERT INTO engineering_github_cooldowns VALUES(?,?,?) '
                           'ON CONFLICT(credential_hash,resource) DO UPDATE SET retry_at=MAX(retry_at,excluded.retry_at)',
                           (account, resource, retry_at))
            db.execute('DELETE FROM engineering_github_cooldowns WHERE credential_hash=?', (key,))
            if previous == account:
                return
            for resource, remaining, reset_at in db.execute(
                    'SELECT resource,remaining,reset_at FROM engineering_github_primary WHERE quota_hash=?', (key,)).fetchall():
                self.primary_update(db, account, resource, lambda window: window.observe(remaining, reset_at, now))
            db.execute('DELETE FROM engineering_github_primary WHERE quota_hash=?', (key,))
            db.execute('INSERT INTO engineering_github_accounts VALUES(?,?)', (key, account))
        self.transaction(bind)

    def transport(self, key, transition):
        def update(db):
            db.execute('CREATE TABLE IF NOT EXISTS engineering_github_transport ('
                       'credential_hash TEXT PRIMARY KEY, generation INTEGER NOT NULL, failures INTEGER NOT NULL, '
                       'retry_at REAL NOT NULL, probe_until REAL NOT NULL)')
            row = db.execute('SELECT generation,failures,retry_at,probe_until FROM engineering_github_transport '
                             'WHERE credential_hash=?', (key,)).fetchone()
            before = TransportWindow(*row) if row else TransportWindow()
            after = transition(before)
            if after != before:
                db.execute('INSERT OR REPLACE INTO engineering_github_transport VALUES(?,?,?,?,?)', (key, *after))
            return after
        return self.transaction(update)

    def load(self, key, now):
        def read(db):
            self.schema(db)
            self.primary_schema(db)
            account = self.primary_key(db, key)
            return dict(db.execute('SELECT resource,MAX(retry_at) FROM engineering_github_cooldowns '
                                   'WHERE credential_hash IN (?,?) AND retry_at>? GROUP BY resource',
                                   (key, account, now)).fetchall())
        return self.transaction(read)

    def save(self, key, deadlines, now):
        def write(db):
            self.schema(db)
            self.primary_schema(db)
            account = self.primary_key(db, key)
            db.execute('DELETE FROM engineering_github_cooldowns WHERE retry_at<=?', (now,))
            db.executemany('INSERT INTO engineering_github_cooldowns VALUES(?,?,?) '
                           'ON CONFLICT(credential_hash,resource) DO UPDATE SET retry_at=MAX(retry_at,excluded.retry_at)',
                           ((account, resource, retry_at) for resource, retry_at in deadlines.items()))
        self.transaction(write)


class GitHubApiGovernor:
    def __init__(self, clock=time.monotonic, wall=time.time, cooldowns=None):
        self.clock, self.wall = clock, wall
        self.cooldowns = cooldowns
        self.condition = threading.Condition(threading.RLock())
        self.accounts = {}
        self.local = threading.local()
        self.verified_accounts = {}
        self.primary_windows = {}
        self.primary_clock_origin, self.primary_wall_origin = self.clock(), self.wall()

    def _primary_now(self):
        # An adjusted wall clock cannot extend a wait already measured by this
        # process. Durable records still use absolute epochs across restarts.
        return max(self.wall(), self.primary_wall_origin + self.clock() - self.primary_clock_origin)

    def _primary(self, key, resource, transition):
        if self.cooldowns is not None:
            return self.cooldowns.primary(key, resource, transition)
        identity = (self.verified_accounts.get(key, key), resource)
        result = transition(self.primary_windows.get(identity, PrimaryQuota()))
        self.primary_windows[identity] = result
        return result

    def _cooldown_record(self, key, record):
        account = self.verified_accounts.get(key)
        return self._record(account) if self.cooldowns is None and account is not None else record

    def bind_account(self, token, actor_id, *, host='api.github.com'):
        """Bind pacing only after the captured credential's authenticated /user response.

        This does not grant authorization or infer installation identity. Tokens
        without a verified user continue to have isolated credential quotas.
        """
        if type(actor_id) is not int or actor_id <= 0:
            raise ValueError('A verified GitHub account is required for shared capacity')
        from v14.github_origins import GitHubOrigins
        origins = GitHubOrigins.from_endpoint(host)
        authority = origins.host if origins.enterprise else 'api.github.com'
        key = self._identity(token)
        account = hashlib.sha256((authority + ':user:' + str(actor_id)).encode()).hexdigest()
        with self.condition:
            now = self._primary_now()
            if self.cooldowns is not None:
                self.cooldowns.bind_account(key, account, now)
            else:
                previous = self.verified_accounts.get(key)
                if previous is not None and previous != account:
                    raise ValueError('GitHub credential account identity changed')
                for (owner, resource), window in list(self.primary_windows.items()):
                    if owner == key:
                        identity = (account, resource)
                        self.primary_windows[identity] = self.primary_windows.get(identity, PrimaryQuota()).observe(
                            window.remaining, window.reset_at, now)
                        del self.primary_windows[(owner, resource)]
                record = self.accounts.get(key)
                if record is not None:
                    shared = self._record(account)['cooldowns']
                    for resource, deadline in record['cooldowns'].items():
                        shared[resource] = max(shared.get(resource, 0), deadline)
                self.verified_accounts[key] = account
            self.condition.notify_all()

    def _transport(self, key, record, transition):
        if self.cooldowns is not None:
            return self.cooldowns.transport(key, transition)
        state = transition(record.get('transport', TransportWindow()))
        record['transport'] = state
        return state

    @staticmethod
    def _identity(token):
        if not isinstance(token, str) or not token:
            raise ValueError('GitHub account credential is unavailable')
        return hashlib.sha256(token.encode('utf-8')).hexdigest()

    def _record(self, key):
        if key not in self.accounts:
            self.accounts[key] = {'active': False, 'next_mutation': 0.0,
                                  'cooldowns': {}, 'durable_deadlines': {}}
        return self.accounts[key]

    def _refresh_cooldowns(self, key, record, now):
        if self.cooldowns is None:
            return
        wall_now = self.wall()
        for resource, retry_at in self.cooldowns.load(key, wall_now).items():
            # Convert each newly observed durable deadline once. An unchanged
            # wall-clock value must not extend an already elapsed monotonic wait.
            if retry_at > record['durable_deadlines'].get(resource, 0):
                record['durable_deadlines'][resource] = retry_at
                record['cooldowns'][resource] = max(record['cooldowns'].get(resource, 0),
                                                   now + retry_at - wall_now)

    @contextmanager
    def lease(self, token, *, mutating=False, cancelled=lambda: False, resource='core', reserve=0):
        key = self._identity(token)
        with self.condition:
            while True:
                if cancelled():
                    raise InterruptedError('GitHub request stopped before dispatch')
                record = self._record(key)
                quota_record = self._cooldown_record(key, record)
                now = self.clock()
                if not record['active'] and (not mutating or now >= record['next_mutation']):
                    self._refresh_cooldowns(key, quota_record, now)
                account_until = quota_record['cooldowns'].get('account', 0)
                resource_until = quota_record['cooldowns'].get(resource, 0)
                until = max(account_until, resource_until)
                if until > now:
                    # Hand the authoritative wait back to the durable job journal.
                    reason = 'OBSERVED_QUOTA_EXHAUSTED' if resource_until > account_until else 'RATE_LIMIT_COOLDOWN'
                    raise GitHubApiRateWait(until - now, reason=reason)
                if not record['active'] and (not mutating or now >= record['next_mutation']):
                    permit = self._transport(key, record, lambda window: window.admit(self.wall(), mutating))
                    try:
                        # Spend observed capacity atomically across jobs and
                        # Gateway processes. Verified credentials of the same
                        # user share it, including after credential rotation.
                        self._primary(key, resource, lambda window: window.admit(
                            self._primary_now(), reserve if resource == 'core' else 0))
                    except BaseException:
                        if permit.probe_until:
                            self._transport(key, record, lambda window: window.finish(permit, self.wall(), None))
                        raise
                    record['active'] = True
                    break
                self.condition.wait(timeout=.1)
        prior = getattr(self.local, 'observation', None)
        observation = {'key': key, 'result': None}
        self.local.observation = observation
        try:
            yield
        except (requests.ConnectionError, requests.Timeout, TimeoutError) as error:
            if observation['result'] is None and not isinstance(error, GitHubTransportWait) and retry_delay(error, 0) is not None:
                observation['result'] = 'transient'
            raise
        finally:
            self.local.observation = prior
            with self.condition:
                record = self.accounts[key]
                record['active'] = False
                if mutating:
                    record['next_mutation'] = max(record['next_mutation'], self.clock() + 1.0)
                self.condition.notify_all()
                if observation['result'] is not None or permit.probe_until:
                    self._transport(key, record, lambda window: window.finish(permit, self.wall(), observation['result']))

    @staticmethod
    def _retry_after(headers, wall_now):
        raw = headers.get('retry-after')
        if raw is not None:
            try:
                value = float(raw)
            except (TypeError, ValueError, OverflowError):
                try:
                    value = parsedate_to_datetime(str(raw)).timestamp() - wall_now
                except (TypeError, ValueError, OverflowError, OSError):
                    value = None
            if value is not None and math.isfinite(value):
                return max(0.0, value)
        return None

    @staticmethod
    def _headers(headers):
        # Response test doubles and adapter-specific responses may not expose a
        # mapping. Treat absent metadata as an ordinary response instead of
        # breaking the request path after a successful HTTP exchange.
        items = headers.items() if callable(getattr(headers, 'items', None)) else ()
        try:
            return {str(key).lower(): value for key, value in items}
        except TypeError:
            return {}

    @staticmethod
    def _reset(headers):
        try:
            reset = float(headers.get('x-ratelimit-reset'))
            if reset >= 1_000_000_000_000:
                reset /= 1000
            return reset if 1_000_000_000 <= reset < 100_000_000_000 else None
        except (TypeError, ValueError, OverflowError):
            return None

    @classmethod
    def retry_delay(cls, status, headers, wall_now):
        """Bounded metadata-only classification; a bare forbidden response is not throttling."""
        headers = cls._headers(headers)
        if not is_rate_limit_response(status, headers):
            return None
        cooldown = cls._retry_after(headers, wall_now)
        if cooldown is None:
            cooldown = 60.0
        reset = cls._reset(headers)
        if reset is not None and str(headers.get('x-ratelimit-remaining')) == '0':
            cooldown = max(cooldown, reset - wall_now)
        return max(1.0, cooldown)

    def observe(self, token, status, headers, *, mutating=False):
        headers = self._headers(headers)
        wall_now = self.wall()
        cooldown = self.retry_delay(status, headers, wall_now)
        key = self._identity(token)
        observation = getattr(self.local, 'observation', None)
        if observation is not None and observation['key'] == key and type(status) is int and 100 <= status <= 599:
            observation['result'] = 'transient' if status in {500, 502, 503, 504} else 'response'
        with self.condition:
            record = self._record(key)
            now = self.clock()
            reset = self._reset(headers)
            remaining = str(headers.get('x-ratelimit-remaining', ''))
            resource = headers.get('x-ratelimit-resource')
            if (resource in ('core', 'search', 'graphql', 'code_search', 'integration_manifest')
                    and 1 <= len(remaining) <= 12 and remaining.isascii() and remaining.isdecimal()
                    and reset is not None and reset > wall_now):
                self._primary(key, resource, lambda window: window.observe(int(remaining), reset, self._primary_now()))
            primary_exhausted = remaining == '0' and reset is not None and reset > wall_now
            waits = {}
            if primary_exhausted and resource in ('core', 'search', 'graphql', 'code_search', 'integration_manifest'):
                # A throttled response can carry an explicit wait as well as
                # quota metadata. Honor that wait across this credential without
                # turning the resource reset into a credential-wide deadline.
                explicit_wait = self._retry_after(headers, wall_now) if cooldown is not None else None
                waits[resource] = max(reset - wall_now, (cooldown or 0) if explicit_wait is None else 0)
                if explicit_wait is not None:
                    waits['account'] = max(1.0, explicit_wait)
            elif cooldown is not None:
                waits['account'] = cooldown
            self._defer(key, self._cooldown_record(key, record), waits, now, wall_now)
            self.condition.notify_all()

    def _defer(self, key, record, waits, now, wall_now):
        cooldowns = record['cooldowns']
        extended = {resource: seconds for resource, seconds in waits.items()
                    if now + seconds > cooldowns.get(resource, 0)}
        cooldowns.update({resource: now + seconds for resource, seconds in extended.items()})
        if extended and self.cooldowns is not None:
            self.cooldowns.save(key, {resource: wall_now + seconds for resource, seconds in extended.items()}, wall_now)


GLOBAL_GITHUB_GOVERNOR = GitHubApiGovernor()
