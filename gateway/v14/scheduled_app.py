"""Opt-in GitHub App identity for operator-approved read schedules.

The host supplies the issuer and exact installation. No request, model output,
repository file or saved schedule can select a key or add a grant. Each reader
owns its short-lived credential for one occurrence or history observation.
"""
import base64
from contextlib import closing
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import threading
import time
import uuid
from urllib.parse import parse_qs, quote, urlsplit

import requests
from cryptography.exceptions import InvalidTag, UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from desktop.control_security import _dpapi, private_write
from desktop.control_store import require_github_credential_use
from desktop.github_setup import durable_github_governor
from desktop.repository_validation import repository_name
from v14.engineering_crypto import EngineeringCipher
from v14.engineering_backend import GitHubEngineeringBackend
from v14.github_origins import GitHubOrigins
from v14.scheduled_engineering_reads import (HEALTH_KIND, ISSUE_KIND, PR_KIND, SECURITY_KIND, SUITE_KIND,
                                              ScheduleReader, branch_name, canonical, installation, repository_record)

PROFILE = 'GATEWAY_SCHEDULE_GITHUB_APP'
OPERATIONS = {
    PR_KIND: ('pull', ('pull_requests',)),
    HEALTH_KIND: ('health', ('contents', 'checks', 'statuses')),
    ISSUE_KIND: ('issues', ('contents', 'issues')),
    SECURITY_KIND: ('security', ('contents', 'pull_requests', 'vulnerability_alerts', 'security_events', 'secret_scanning_alerts')),
    SUITE_KIND: ('validation', ('contents',)),
}
RENEW_BEFORE = 120
CONNECTION = 'GitHub App installation'


def _read_private(path):
    # An operator path is mandatory. Do not consult the checkout or cwd.
    file = Path(path)
    if not file.is_absolute() or file.is_symlink() or not file.is_file():
        raise PermissionError('A regular host credential file is required.')

    def opener(name, flags):
        return os.open(name, flags | getattr(os, 'O_NOFOLLOW', 0) | getattr(os, 'O_NONBLOCK', 0))

    with open(file, 'rb', opener=opener) as handle:
        info = os.fstat(handle.fileno())
        if (not stat.S_ISREG(info.st_mode) or
                os.name != 'nt' and (info.st_uid not in (0, os.geteuid()) or info.st_mode & 0o077)):
            raise PermissionError('Restrict the host credential file to its owner.')
        raw = handle.read(65537)
    if not 0 < len(raw) <= 65536:
        raise ValueError('Invalid credential file size.')
    return raw


def _distinct(pairs):
    result = dict(pairs)
    if len(pairs) != len(result):
        raise ValueError('Duplicate credential policy key.')
    return result


def _validate(config):
    if (not isinstance(config, dict) or set(config) != {
            'app_id', 'client_id', 'installation_id', 'account_id', 'repository', 'repository_id', 'operations'}
            or not re.fullmatch('[A-Za-z0-9_.-]{1,100}', config['client_id'])
            or any(type(config[k]) is not int or not 0 < config[k] < 2 ** 63
                   for k in ('app_id', 'installation_id', 'account_id', 'repository_id'))
            or not isinstance(config['operations'], list) or not config['operations']
            or len(set(config['operations'])) != len(config['operations'])
            or set(config['operations']) - {v[0] for v in OPERATIONS.values()}):
        raise ValueError('Invalid GitHub App schedule policy.')
    config['repository'] = repository_name(config['repository'])


def _identity(root):
    return 'github-schedule-app-v1:' + installation(root)


def _database(root):
    path = Path(root).resolve() / 'data' / 'jobs.sqlite3'
    return sqlite3.connect(path.as_uri() + '?mode=ro', uri=True, timeout=2)


def seal_profile(root, source, destination):
    """One-time host import. Never reachable via a Gateway request."""
    require_github_credential_use(root)
    owner = _identity(root)
    destination = Path(destination)
    if not destination.is_absolute():
        raise ValueError('Choose an absolute output path.')
    config = json.loads(_read_private(source), object_pairs_hook=_distinct)
    if not isinstance(config, dict) or 'key_file' not in config:
        raise ValueError('Missing host key file.')
    key_file = config.pop('key_file')
    _validate(config)
    key = _read_private(key_file)
    _signing_key(key)
    if os.name == 'nt':
        key = _dpapi(key, True)
    config['protected_key'] = base64.b64encode(key).decode('ascii')
    with closing(_database(root)) as db:
        envelope = EngineeringCipher.encrypt(db, owner, canonical(config)).encode('ascii')
    if len(envelope) > 65536:
        raise ValueError('Protected GitHub App configuration exceeds the file limit.')
    private_write(destination, envelope)


def _profile(root, kind, repository):
    require_github_credential_use(root)
    try:
        if GitHubOrigins.from_endpoint(os.getenv('GATEWAY_ENGINEERING_GITHUB_HOST')).enterprise:
            raise PermissionError('GitHub App schedules require the approved github.com origin.')
        owner = _identity(root)
        envelope = _read_private(os.environ[PROFILE])
        with closing(_database(root)) as db:
            config = json.loads(EngineeringCipher.decrypt(db, owner, envelope), object_pairs_hook=_distinct)
        key = base64.b64decode(config.pop('protected_key'), validate=True)
        _validate(config)
        operation, grants = OPERATIONS[kind]
        if config['repository'] != repository or operation not in config.pop('operations'):
            raise ValueError()
        config.update(operation=operation, permissions={p: 'read' for p in ('metadata', *grants)})
        return config, _dpapi(key, False) if os.name == 'nt' else key
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RecursionError, InvalidTag, sqlite3.Error):
        raise PermissionError('GitHub App schedule configuration is unavailable or outside its approved scope.') from None


def _signing_key(pem):
    try:
        key = serialization.load_pem_private_key(pem, password=None)
        if not isinstance(key, rsa.RSAPrivateKey) or key.key_size < 2048:
            raise ValueError()
        return key
    except (UnsupportedAlgorithm, ValueError, TypeError):
        raise PermissionError('GitHub App signing key unavailable.') from None


def _jwt(policy, pem, now):
    key = _signing_key(pem)

    def encode(raw):
        return base64.urlsafe_b64encode(raw).rstrip(b'=')
    claims = {'iss': policy['client_id'], 'iat': int(now) - 60, 'exp': int(now) + 300}
    data = encode(b'{"alg":"RS256","typ":"JWT"}') + b'.' + encode(canonical(claims).encode())
    return (data + b'.' + encode(key.sign(data, padding.PKCS1v15(), hashes.SHA256()))).decode('ascii')


def _matches(value, expected):
    return type(value) is int and value == expected


def _single_repo(rows, policy):
    return (isinstance(rows, list) and len(rows) == 1 and isinstance(rows[0], dict)
            and _matches(rows[0].get('id'), policy['repository_id'])
            and str(rows[0].get('full_name', '')).casefold() == policy['repository'])


def binding_current(root, binding, digest):
    policy, key = _profile(root, binding['kind'], binding['repository'])
    return (binding['connection'] == CONNECTION and binding['installation_id'] == installation(root)
            and canonical(binding.get('github_app')) == canonical(policy)
            and hashlib.sha256(key).hexdigest() == digest)


class AppScheduleReader(ScheduleReader):
    def __init__(self, root, kind, selected, cancel=None, observer=None):
        self.root, self.kind = Path(root), kind
        self.cancel, self.observer = cancel or threading.Event(), observer
        self.installation = installation(root)
        self.repository = selected['repository']
        self.pull_number = selected.get('pull_number')
        self.branch = selected.get('branch')
        self.github_app, key = _profile(root, kind, self.repository)
        self.connection, self.actor = CONNECTION, self.github_app['account_id']
        self.repository_id = self.github_app['repository_id']
        self.credential_sha256 = hashlib.sha256(key).hexdigest()
        self.governor = durable_github_governor(root)
        self._lock = threading.Lock()
        self._bearer, self._expiry = None, 0
        self._approved = False

    def current_credential(self):
        raise PermissionError('Installation credentials cannot be exported to other operations.')

    def _guard(self):
        if self.cancel.is_set():
            raise InterruptedError('Scheduled GitHub App inspection stopped.')
        current, pem = _profile(self.root, self.kind, self.repository)
        if (current != self.github_app or self.installation != installation(self.root)
                or hashlib.sha256(pem).hexdigest() != self.credential_sha256):
            raise PermissionError('The original GitHub App schedule identity changed.')
        return pem

    def _exchange(self, path, token, expiry, *, app=False, body=None, page_info=None):
        policy = self.github_app
        mint = body is not None
        if mint:
            if (not app or path != '/app/installations/' + str(policy['installation_id']) + '/access_tokens'
                    or body != {'repository_ids': [self.repository_id], 'permissions': policy['permissions']}):
                raise PermissionError('Invalid GitHub App token request.')
        elif app:
            if path != '/repos/' + self.repository + '/installation':
                raise PermissionError('Invalid installation lookup.')
        elif path != '/installation/repositories?per_page=2' and not self._allowed(path):
            raise PermissionError('Invalid repository inspection.')
        method = 'POST' if mint else 'GET'
        # A renewal shares the original installation quota. The JWT has a
        # separate app-wide bucket. Neither pacing key is a usable credential.
        quota = ('github-app:' + str(policy['app_id']) if app else
                 'github-installation:' + str(policy['installation_id']))
        started, identifier = time.monotonic(), uuid.uuid4().hex
        with self.governor.lease(quota, mutating=mint, cancelled=self.cancel.is_set, reserve=100):
            admitted = time.monotonic()
            if self.observer:
                self.observer.started(identifier, method=method, path=path, preparation_ms=0,
                                      queue_wait_ms=int((admitted - started) * 1000), dispatch_preparation_ms=0)
            status, success, latency, safe = None, False, None, None
            try:
                self._guard()
                if time.time() >= expiry - 5:
                    raise PermissionError('The scheduled credential expired before dispatch.')
                headers = {'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
                           'X-GitHub-Api-Version': '2022-11-28'}
                with requests.request(method, 'https://api.github.com' + path, json=body, headers=headers,
                                      auth=lambda req: req, stream=True, timeout=(10, 45), allow_redirects=False) as response:
                    latency = int((time.monotonic() - admitted) * 1000)
                    status = response.status_code
                    self.governor.observe(quota, status, response.headers, mutating=mint)
                    if status != (201 if mint else 200):
                        # Never retain the request's Authorization header or upstream error body.
                        safe = requests.Response()
                        safe.status_code = status
                        for field in ('X-RateLimit-Remaining', 'Retry-After'):
                            if field in response.headers:
                                safe.headers[field] = response.headers[field]
                        raise requests.HTTPError('GitHub App request unavailable.', response=safe)
                    if page_info is not None:
                        page_info['link'] = response.headers.get('Link')
                    result = GitHubEngineeringBackend.read_response(response, False)
                    self._guard()
                    if time.time() >= expiry:
                        raise PermissionError('The scheduled credential expired during dispatch.')
                    success = True
                    return result
            except requests.HTTPError as error:
                if safe is None or error.response is not safe:
                    raise requests.RequestException('GitHub App transport failed.') from None
                raise
            except (requests.ConnectionError, requests.Timeout):
                raise requests.ConnectionError('GitHub App transport interrupted.') from None
            except requests.RequestException:
                raise requests.RequestException('GitHub App transport failed.') from None
            except (ValueError, RecursionError):
                raise ValueError('Invalid GitHub App response.') from None
            finally:
                if self.observer:
                    self.observer.finished(identifier, status=status, success=success, response_headers_ms=latency,
                                           transport_and_decode_ms=int((time.monotonic() - admitted) * 1000))

    def _renew(self):
        self._bearer, self._expiry = None, 0
        policy = self.github_app
        now = time.time()
        jwt = _jwt(policy, self._guard(), now)
        host = self._exchange('/repos/' + self.repository + '/installation', jwt, now + 300, app=True)
        if (not isinstance(host, dict) or not _matches(host.get('id'), policy['installation_id'])
                or not _matches(host.get('app_id'), policy['app_id']) or host.get('suspended_at', False) is not None
                or host.get('target_type') not in ('User', 'Organization') or not isinstance(host.get('account'), dict)
                or not _matches(host['account'].get('id'), self.actor)
                or str(host['account'].get('login', '')).casefold() != self.repository.split('/')[0]):
            raise PermissionError('GitHub App installation, account or repository authorization changed.')
        data = self._exchange('/app/installations/' + str(policy['installation_id']) + '/access_tokens',
                              jwt, now + 300, app=True, body={'repository_ids': [self.repository_id],
                                                           'permissions': dict(policy['permissions'])})
        if (not isinstance(data, dict) or data.get('permissions') != policy['permissions']
                or 'repositories' in data and not _single_repo(data['repositories'], policy)):
            raise PermissionError('The issued GitHub App permissions exceeded or differed from the request.')
        token = GitHubEngineeringBackend.valid_token(data.get('token'))
        if not token.isascii() or len(token) > 8192:
            raise PermissionError('GitHub App token format unavailable.')
        try:
            expire = datetime.fromisoformat(data['expires_at'].replace('Z', '+00:00'))
            if expire.tzinfo is None or not time.time() + RENEW_BEFORE < expire.timestamp() <= time.time() + 3660:
                raise ValueError()
        except (KeyError, ValueError, TypeError, AttributeError, OverflowError, OSError):
            raise PermissionError('GitHub App token lifetime unavailable or invalid.') from None
        expires = expire.timestamp()
        pages = {}
        observed = self._exchange('/installation/repositories?per_page=2', token, expires, page_info=pages)
        if (not isinstance(observed, dict) or not _matches(observed.get('total_count'), 1) or pages.get('link')
                or not _single_repo(observed.get('repositories'), policy)):
            raise PermissionError('The issued GitHub App token is outside the selected repository.')
        self._bearer, self._expiry = token, expires

    def _allowed(self, path):
        root = '/repos/' + self.repository
        if (not isinstance(path, str) or len(path) > 4096 or not path.startswith(root) or '#' in path
                or any(ord(c) <= 32 or ord(c) >= 127 for c in path)):
            return False
        parsed = urlsplit(path)
        if parsed.path != root and not parsed.path.startswith(root + '/'):
            return False
        suffix = parsed.path[len(root):]
        if not suffix:
            return not parsed.query
        if self.kind == PR_KIND:
            return not parsed.query and suffix == '/pulls/' + str(self.pull_number)
        if re.fullmatch('/commits/[0-9a-f]{40}', suffix):
            return not parsed.query
        if self.kind != SUITE_KIND and self.branch and suffix == '/git/ref/heads/' + quote(self.branch, safe=''):
            return not parsed.query
        if self.kind == HEALTH_KIND:
            return bool(re.fullmatch('/commits/[0-9a-f]{40}/(status|check-runs)', suffix))
        if self.kind == ISSUE_KIND:
            return suffix == '/issues'
        if self.kind == SECURITY_KIND:
            return suffix in ('/dependabot/alerts', '/code-scanning/alerts', '/pulls') or (
                suffix == '/secret-scanning/alerts' and parse_qs(parsed.query, keep_blank_values=True).get('hide_secret') == ['true'])
        return False

    def api(self, path, *, projection=None, page_info=None):
        if not self._approved or not self._allowed(path) or not callable(projection):
            raise PermissionError('The requested read is outside the authorized schedule.')
        with self._lock:
            if not self._approved:
                raise PermissionError('Scheduled GitHub App access was retired.')
            try:
                self._guard()
                if not self._bearer or time.time() + RENEW_BEFORE >= self._expiry:
                    self._renew()
                return projection(self._exchange(path, self._bearer, self._expiry, page_info=page_info))
            except requests.HTTPError as error:
                # Optional GitHub security feeds may be individually unavailable.
                # A rejected credential invalidates every read on this occurrence.
                if error.response is not None and error.response.status_code == 401:
                    self._bearer, self._expiry, self._approved = None, 0, False
                raise
            except (PermissionError, InterruptedError):
                self._bearer, self._expiry, self._approved = None, 0, False
                raise

    def authorize(self, selected, expected=None):
        self._approved = False
        if (selected.get('repository') != self.repository or selected.get('pull_number') != self.pull_number
                or expected is not None and (expected.get('kind') != self.kind
                    or expected.get('installation_id') != self.installation or expected.get('connection') != self.connection
                    or not _matches(expected.get('actor_id'), self.actor)
                    or not _matches(expected.get('repository_id'), self.repository_id)
                    or canonical(expected.get('github_app')) != canonical(self.github_app))):
            raise PermissionError('The saved schedule belongs to another GitHub App or permission scope.')
        self._approved = True
        try:
            metadata = self.api('/repos/' + self.repository, projection=repository_record)
            if (metadata['id'] != self.repository_id or metadata['full_name'].casefold() != self.repository
                    or metadata['pull'] is False):
                raise PermissionError('GitHub App repository identity changed.')
            if self.kind not in (PR_KIND, SUITE_KIND):
                self.branch = branch_name(self.branch or metadata['default_branch'])
            # Installation tokens do not always include a user permission map.
            # The exact installation inventory and explicit read grants were checked above.
            return metadata
        except BaseException:
            self._approved = False
            raise


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description='Seal a GitHub App profile for this Gateway installation.')
    parser.add_argument('--root', type=Path, required=True)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        seal_profile(args.root, args.source, args.output)
    except (OSError, ValueError, TypeError, KeyError, RecursionError, sqlite3.Error):
        parser.exit(1, 'Could not seal the schedule profile. Check the installation, private inputs and unused output path.\n')
