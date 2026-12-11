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


class DurableGitHubCooldowns:
    def __init__(self, transaction):
        self.transaction = transaction

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_github_cooldowns ('
                   'credential_hash TEXT NOT NULL, resource TEXT NOT NULL, retry_at REAL NOT NULL, '
                   'PRIMARY KEY(credential_hash,resource))')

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
            return dict(db.execute('SELECT resource,retry_at FROM engineering_github_cooldowns '
                                   'WHERE credential_hash=? AND retry_at>?', (key, now)).fetchall())
        return self.transaction(read)

    def save(self, key, deadlines, now):
        def write(db):
            self.schema(db)
            db.execute('DELETE FROM engineering_github_cooldowns WHERE retry_at<=?', (now,))
            db.executemany('INSERT INTO engineering_github_cooldowns VALUES(?,?,?) '
                           'ON CONFLICT(credential_hash,resource) DO UPDATE SET retry_at=MAX(retry_at,excluded.retry_at)',
                           ((key, resource, retry_at) for resource, retry_at in deadlines.items()))
        self.transaction(write)


class GitHubApiGovernor:
    def __init__(self, clock=time.monotonic, wall=time.time, cooldowns=None):
        self.clock, self.wall = clock, wall
        self.cooldowns = cooldowns
        self.condition = threading.Condition(threading.RLock())
        self.accounts = {}
        self.local = threading.local()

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
                now = self.clock()
                if not record['active'] and (not mutating or now >= record['next_mutation']):
                    self._refresh_cooldowns(key, record, now)
                account_until = record['cooldowns'].get('account', 0)
                resource_until = record['cooldowns'].get(resource, 0)
                until = max(account_until, resource_until)
                if until > now:
                    # Hand the authoritative wait back to the durable job journal.
                    reason = 'OBSERVED_QUOTA_EXHAUSTED' if resource_until > account_until else 'RATE_LIMIT_COOLDOWN'
                    raise GitHubApiRateWait(until - now, reason=reason)
                # Source indexing shares the credential with foreground work.
                # A reserve is local policy, never an assumed GitHub quota. Only
                # an observed core remaining/reset pair can defer a source read.
                if resource == 'core' and record.get('core_reset_at', 0) > now:
                    remaining = record.get('core_remaining')
                    if remaining is not None and remaining <= reserve:
                        reason = 'FOREGROUND_RESERVE' if reserve and remaining > 0 else 'OBSERVED_QUOTA_EXHAUSTED'
                        raise GitHubApiRateWait(record['core_reset_at'] - now, reason=reason)
                if not record['active'] and (not mutating or now >= record['next_mutation']):
                    permit = self._transport(key, record, lambda window: window.admit(self.wall(), mutating))
                    record['active'] = True
                    if resource == 'core' and record.get('core_reset_at', 0) > now and record.get('core_remaining') is not None:
                        # Spend the admission atomically even if the next response
                        # lacks quota headers or its connection is interrupted.
                        record['core_remaining'] = max(0, record['core_remaining'] - 1)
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
            if headers.get('x-ratelimit-resource') == 'core' and 1 <= len(remaining) <= 12 and remaining.isascii() and remaining.isdecimal() and reset is not None and reset > wall_now:
                record.update(core_remaining=int(remaining), core_reset_at=now + reset - wall_now)
            resource = headers.get('x-ratelimit-resource')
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
            self._defer(key, record, waits, now, wall_now)
            self.condition.notify_all()

    def _defer(self, key, record, waits, now, wall_now):
        cooldowns = record['cooldowns']
        extended = {resource: seconds for resource, seconds in waits.items()
                    if now + seconds > cooldowns.get(resource, 0)}
        cooldowns.update({resource: now + seconds for resource, seconds in extended.items()})
        if extended and self.cooldowns is not None:
            self.cooldowns.save(key, {resource: wall_now + seconds for resource, seconds in extended.items()}, wall_now)


GLOBAL_GITHUB_GOVERNOR = GitHubApiGovernor()
