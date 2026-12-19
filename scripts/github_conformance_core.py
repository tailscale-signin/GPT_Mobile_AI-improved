"""Bounded GitHub qualification primitives. No credential or response bodies are journaled.

REST does not provide a general idempotency-key guarantee. The local write-ahead
journal therefore permits one dispatch per intent and reconciles uncertain writes.
"""
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
import hashlib
import json
import math
import os
from pathlib import Path
import re
import time
import uuid
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

import requests


API_VERSION = '2026-03-10'
SUITE_VERSION = 'github-capability-conformance.v1'
FIXTURE_TOPIC = 'gpt-mobile-integration-fixtures'
TERMINAL = frozenset({'PASSED', 'FAILED', 'BLOCKED_PREREQUISITE', 'NOT_AUTHORIZED',
                      'SKIPPED_UNSAFE', 'INCONCLUSIVE', 'PARTIAL', 'CLEANUP_FAILED'})
SHA = re.compile(r'[a-f0-9]{40}')
REPOSITORY = re.compile(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+')
SECRET_KEY = re.compile(r'token|password|secret|authorization|cookie|credential|private.key', re.I)
TOKEN_VALUE = re.compile(r'(?i)(?:bearer\s+\S+|ghs_[A-Za-z0-9._-]+|(?:gh[pousr]_|github_pat_)[A-Za-z0-9_]+)')


def now():
    return datetime.now(timezone.utc).isoformat()


def digest(value):
    raw = value if isinstance(value, bytes) else json.dumps(value, sort_keys=True, separators=(',', ':')).encode()
    return hashlib.sha256(raw).hexdigest()


def redact(value):
    if isinstance(value, dict):
        return {str(key): '[REDACTED]' if SECRET_KEY.search(str(key)) else redact(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [redact(item) for item in value]
    if isinstance(value, str):
        return TOKEN_VALUE.sub('[REDACTED]', value)[:4096]
    return value


def redact_path(value):
    parts = urlsplit(value)
    query = urlencode([(key, '[REDACTED]' if SECRET_KEY.search(key) else redact(item))
                       for key, item in parse_qsl(parts.query, keep_blank_values=True)])
    return urlunsplit((parts.scheme, parts.netloc, redact(parts.path), query, ''))


def atomic_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + '.tmp-' + str(os.getpid()))
    flags = os.O_WRONLY | os.O_CREAT | os.O_TRUNC
    descriptor = os.open(temporary, flags, 0o600)
    try:
        with os.fdopen(descriptor, 'w') as output:
            json.dump(value, output, indent=2, sort_keys=True)
            output.write('\n')
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
        if os.name != 'nt':
            descriptor = os.open(path.parent, os.O_RDONLY)
            try:
                os.fsync(descriptor)
            finally:
                os.close(descriptor)
    finally:
        if temporary.exists():
            temporary.unlink()


@contextmanager
def exclusive_journal(path):
    """OS-released lock: a killed process does not leave an unrecoverable lock file."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.with_suffix(path.suffix + '.lock').open('a+b') as lock:
        if os.name == 'nt':
            import msvcrt
            if lock.tell() == 0:
                lock.write(b'0')
                lock.flush()
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        try:
            yield
        finally:
            if os.name == 'nt':
                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(lock, fcntl.LOCK_UN)


class QualificationError(Exception):
    def __init__(self, code, message, status='INCONCLUSIVE'):
        super().__init__(message)
        self.code, self.status = code, status


@dataclass
class ApiResponse:
    status: int
    body: object
    headers: dict
    receipt_id: str


def require_fields(value, fields, label='response'):
    if not isinstance(value, dict):
        raise QualificationError('API_CONTRACT_CHANGED', label + ' is not an object', 'FAILED')
    for key, expected in fields.items():
        item = value.get(key)
        if not isinstance(item, expected) or expected is int and isinstance(item, bool):
            raise QualificationError('API_CONTRACT_CHANGED', label + '.' + key + ' is absent or has the wrong type', 'FAILED')
    return value


class Transport:
    def __init__(self, credential, context, receipts, request=None, sleep=time.sleep, clock=time.monotonic, wall_clock=time.time):
        self.credential, self.context, self.receipts = credential, context, receipts
        self.request = request or requests.request
        self.sleep, self.clock = sleep, clock
        self.wall_clock = wall_clock
        self._repository_ids = {}

    def repository_id(self, path):
        root = _repository_root(path)
        return self._repository_ids.get((digest(self.credential), root.lower())) if root and self.credential else None

    @staticmethod
    def url(path):
        parsed = urlsplit(path)
        if parsed.fragment:
            raise QualificationError('INVALID_API_PATH', 'API paths cannot contain fragments', 'FAILED')
        if parsed.scheme or parsed.netloc:
            if parsed.scheme != 'https' or parsed.netloc != 'api.github.com' or parsed.username or parsed.password:
                raise QualificationError('UNTRUSTED_API_ORIGIN', 'Continuation must remain on api.github.com', 'FAILED')
            return path
        if not path.startswith('/') or path.startswith('//') or '\\' in path:
            raise QualificationError('INVALID_API_PATH', 'API path must be absolute and stay on its origin', 'FAILED')
        return 'https://api.github.com' + path

    def call(self, method, path, body=None, operation='read', raw=False):
        url = self.url(path)
        if not self.credential:
            raise QualificationError('CREDENTIAL_REQUIRED', 'GITHUB_ACCEPTANCE_TOKEN is absent', 'BLOCKED_PREREQUISITE')
        # All mutation retries belong to Journal.mutate, never to the HTTP layer.
        read = method == 'GET' or method == 'POST' and operation == 'graphql_read'
        attempts = 3 if read else 1
        for attempt in range(attempts):
            started = self.clock()
            headers = {}
            status = None
            receipt = {'receipt_id': 'http-' + uuid.uuid4().hex, 'operation': operation,
                       'method': method, 'path': redact_path(path), 'parameters': redact(body),
                       'context': dict(self.context), 'observed_at': now(), 'retry_count': attempt,
                       'api_version': API_VERSION, 'response_status': None, 'github_request_id': None,
                       'rate_limit': {}, 'deprecation': None, 'sunset': None}
            try:
                with self.request(method, url, json=body,
                                  headers={'Authorization': 'Bearer ' + self.credential,
                                           'Accept': 'application/vnd.github+json',
                                           'X-GitHub-Api-Version': API_VERSION},
                                  timeout=30, allow_redirects=False, stream=True) as response:
                    headers = {key.lower(): value for key, value in response.headers.items()}
                    status = response.status_code
                    data = bytearray()
                    for chunk in response.iter_content(8192):
                        if len(data) + len(chunk) > (8 * 1024 * 1024 if raw else 2 * 1024 * 1024):
                            raise QualificationError('RESPONSE_LIMIT', 'Response exceeded the declared byte budget', 'PARTIAL')
                        data.extend(chunk)
                    receipt.update(response_status=status, response_bytes=len(data), response_sha256=digest(bytes(data)))
                    if raw:
                        value = bytes(data)
                    else:
                        try:
                            value = json.loads(data) if data else {}
                        except (ValueError, UnicodeError):
                            if status not in (502, 503, 504, 429):
                                raise
                            value = {}  # Transient proxy responses may be HTML; retain HTTP status and digest.
            except (requests.RequestException, OSError) as error:
                receipt['transport_error'] = type(error).__name__
                if attempt + 1 < attempts:
                    self.sleep(min(2 ** attempt, 4))
                    continue
                raise QualificationError('TRANSPORT_OUTCOME_UNKNOWN',
                                         'Read did not complete' if method == 'GET' else 'Mutation may have been applied; reconcile before retrying',
                                         'PARTIAL' if method == 'GET' else 'INCONCLUSIVE') from error
            except (ValueError, UnicodeError) as error:
                raise QualificationError('API_CONTRACT_CHANGED', 'Response is not valid JSON', 'FAILED') from error
            finally:
                receipt['response_status'] = status
                receipt['elapsed_ms'] = round((self.clock() - started) * 1000)
                receipt['github_request_id'] = headers.get('x-github-request-id')
                receipt['rate_limit'] = {key: headers.get('x-ratelimit-' + key) for key in ('limit', 'remaining', 'used', 'reset', 'resource')}
                receipt['deprecation'], receipt['sunset'] = headers.get('deprecation'), headers.get('sunset')
                receipt['selected_api_version'] = headers.get('x-github-api-version-selected')
                receipt['accepted_permissions'] = headers.get('x-accepted-github-permissions')
                receipt['oauth_scopes'] = headers.get('x-oauth-scopes')
                receipt['organization_sso'] = headers.get('x-github-sso', '').split(';')[0] or None
                self.receipts.append(receipt)
            limited = rate_limited(status, headers, value)
            if read and (status in (502, 503, 504) or limited) and attempt + 1 < attempts:
                delay = retry_delay(headers, self.wall_clock(), limited, attempt)
                receipt['retry_after_seconds'] = delay
                if delay > 30:
                    return ApiResponse(status, value, headers, receipt['receipt_id'])
                self.sleep(delay)
                continue
            if method == 'GET' and status == 200:
                repository_id = _repository_id(path, value)
                if repository_id is not None:
                    self._repository_ids[(digest(self.credential), _repository_root(path).lower())] = repository_id
            return ApiResponse(status, value, headers, receipt['receipt_id'])
        raise AssertionError('Unreachable retry state')


def accepted(response, expected=(200,)):
    if response.status in expected:
        return response.body
    limited = rate_limited(response.status, response.headers, response.body)
    if limited:
        raise QualificationError('RATE_LIMITED', 'GitHub rate limit prevents completion; retain the current cursor', 'PARTIAL')
    if response.status in (401, 403):
        raise QualificationError('AUTHORIZATION_DENIED', 'GitHub denied this operation with HTTP ' + str(response.status), 'NOT_AUTHORIZED')
    if response.status == 404:
        raise QualificationError('RESOURCE_ABSENT_OR_INACCESSIBLE', 'Resource is absent or inaccessible; a 404 does not distinguish them', 'BLOCKED_PREREQUISITE')
    raise QualificationError('UNEXPECTED_HTTP_STATUS', 'Unexpected GitHub response ' + str(response.status), 'FAILED')


def rate_limited(status, headers, body):
    message = str(body.get('message', '')).lower() if isinstance(body, dict) else ''
    return status == 429 or status == 403 and (
        headers.get('x-ratelimit-remaining') == '0' or 'retry-after' in headers or
        'secondary rate limit' in message or 'api rate limit exceeded' in message)


def retry_delay(headers, observed_at, limited, attempt):
    """Never replace a server's lower bound with a shorter exponential delay."""
    waits = []
    if 'retry-after' in headers:
        try:
            waits.append(max(0, float(headers['retry-after'])))
        except (ValueError, TypeError):
            try:
                waits.append(max(0, parsedate_to_datetime(headers['retry-after']).timestamp() - observed_at))
            except (ValueError, TypeError, OverflowError):
                waits.append(60 if limited else 2 ** attempt)
    if headers.get('x-ratelimit-remaining') == '0':
        try:
            waits.append(max(0, float(headers['x-ratelimit-reset']) - observed_at))
        except (ValueError, TypeError, KeyError):
            waits.append(60)
    return max(waits) if waits else 60 * (2 ** attempt) if limited else 2 ** attempt


def _next_link(header):
    if not header:
        return None
    if not isinstance(header, str) or len(header) > 8192:
        raise QualificationError('MALFORMED_PAGINATION_CURSOR', 'Link header exceeds its bounded contract', 'PARTIAL')
    found = []
    for part in header.split(','):
        match = re.fullmatch(r'\s*<([^>]+)>\s*;\s*rel="([^"]+)"\s*', part)
        if not match:
            raise QualificationError('MALFORMED_PAGINATION_CURSOR', 'Link header has an invalid relation', 'PARTIAL')
        if 'next' in match.group(2).split():
            found.append(match.group(1))
    if len(found) > 1:
        raise QualificationError('MALFORMED_PAGINATION_CURSOR', 'More than one next cursor was supplied', 'PARTIAL')
    return found[0] if found else None


def _repository_root(url):
    path = urlsplit(Transport.url(url)).path
    match = re.match(r'^(/repos/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)(?:/|$)', path)
    return match.group(1) if match else None


def _repository_id(url, value):
    """Only the successful authenticated named metadata endpoint binds a numeric alias."""
    parts = urlsplit(Transport.url(url))
    root = _repository_root(url)
    if not root or parts.path != root or parts.query or not isinstance(value, dict):
        return None
    identifier, name = value.get('id'), value.get('full_name')
    if type(identifier) is int and identifier > 0 and isinstance(name, str) and name.lower() == root[len('/repos/'):].lower():
        return identifier
    return None


def _pagination_path(url, repository_path=None, repository_id=None):
    path = urlsplit(Transport.url(url)).path
    root = _repository_root(repository_path) if repository_path else None
    if repository_id and root and path.startswith(root + '/'):
        return '/repositories/' + str(repository_id) + path[len(root):]
    return path


def _page_identity(url, repository_path=None, repository_id=None):
    parts = urlsplit(Transport.url(url))
    stable = sorted((key, value) for key, value in parse_qsl(parts.query, keep_blank_values=True) if key not in ('page', 'after', 'before', 'cursor'))
    return parts.scheme, parts.netloc, _pagination_path(url, repository_path, repository_id), tuple(stable)


def _cursor_identity(url, repository_path=None, repository_id=None):
    parts = urlsplit(Transport.url(url))
    return parts.scheme, parts.netloc, _pagination_path(url, repository_path, repository_id), tuple(sorted(parse_qsl(parts.query, keep_blank_values=True)))


def _verify_pagination_alias(api, path, candidate, repository_id):
    if repository_id is not None:
        return repository_id
    root = _repository_root(path)
    requested, target = _page_identity(path), _page_identity(candidate)
    canonical = re.fullmatch(r'/repositories/([1-9][0-9]*)(/.*)', target[2])
    if not root or not canonical or requested[:2] != target[:2] or requested[3] != target[3] or requested[2][len(root):] != canonical.group(2):
        return None
    # The only additional request is to the original named repository; a Link
    # never supplies the host, credential, or metadata endpoint to authenticate.
    metadata = accepted(api.call('GET', root, operation='pagination_identity'))
    return _repository_id(root, metadata)


def _validate_page_advance(current, target):
    next_pages = [value for key, value in parse_qsl(urlsplit(target).query, keep_blank_values=True) if key == 'page']
    if not next_pages:
        return
    current_pages = [value for key, value in parse_qsl(urlsplit(current).query, keep_blank_values=True) if key == 'page'] or ['1']
    if (len(next_pages) != 1 or len(current_pages) != 1 or not next_pages[0].isdigit() or
            not current_pages[0].isdigit() or int(next_pages[0]) != int(current_pages[0]) + 1 or
            not 1 <= int(next_pages[0]) <= 10000):
        raise QualificationError('MALFORMED_PAGINATION_CURSOR', 'Next page did not advance exactly once', 'PARTIAL')


def traverse(api, path, key=None, max_pages=100, checkpoint=None, save=None, project=None,
             wall_clock=time.time, continuation_ttl=86400):
    """Follow a bounded batch, retaining the exact failed/next page across restarts.

    max_pages limits this invocation, not the lifetime of an operation. REST list
    endpoints are not snapshots: duplicates or changing totals invalidate coverage.
    """
    if not 1 <= max_pages <= 1000:
        raise ValueError('max_pages must be between 1 and 1000')
    identity = digest({'path': Transport.url(path), 'key': key, 'context': api.context})
    if checkpoint is not None and not isinstance(checkpoint, dict):
        raise QualificationError('CONTINUATION_CONTRACT_CHANGED', 'Pagination checkpoint is malformed', 'INCONCLUSIVE')
    state = json.loads(json.dumps(checkpoint)) if checkpoint else {
        'identity': identity, 'operation_id': 'pagination-' + identity,
        'items': [], 'visited': [], 'next': Transport.url(path), 'pages': 0, 'complete': False,
        'source_revision': api.context.get('commit_sha'), 'continuation_expiry': wall_clock() + continuation_ttl,
    }
    if state.get('identity') != identity or state.get('operation_id') != 'pagination-' + identity or state.get('source_revision') != api.context.get('commit_sha'):
        raise QualificationError('CONTINUATION_CONTEXT_CHANGED', 'Pagination checkpoint belongs to another query, tool or revision', 'INCONCLUSIVE')
    if (not isinstance(state.get('items'), list) or not isinstance(state.get('visited'), list) or
            type(state.get('pages')) is not int or state['pages'] < 0 or
            not isinstance(state.get('complete'), bool) or
            any(not isinstance(cursor, str) for cursor in state['visited']) or
            state['pages'] != len(state['visited']) or
            state.get('next') is not None and not isinstance(state['next'], str) or
            state['complete'] and state.get('next') is not None or
            type(state.get('continuation_expiry')) not in (int, float) or
            not math.isfinite(state['continuation_expiry'])):
        raise QualificationError('CONTINUATION_CONTRACT_CHANGED', 'Pagination checkpoint is malformed', 'INCONCLUSIVE')
    if state['continuation_expiry'] <= wall_clock():
        raise QualificationError('CONTINUATION_EXPIRED', 'Pagination checkpoint expired; begin a new inventory', 'INCONCLUSIVE')
    attempted_pages = 0
    repository_id = api.repository_id(path) if callable(getattr(api, 'repository_id', None)) else None
    state.pop('error_status', None)
    if state.get('duplicate_rows_seen') or state.get('collection_changed'):
        state.update(complete=False, reason='COLLECTION_CHANGED')
        _pagination_summary(state)
        if save:
            save(state)
        return state
    while not state['complete'] and state.get('next') and attempted_pages < max_pages:
        current = state['next']
        try:
            repository_id = _verify_pagination_alias(api, path, current, repository_id)
            if _page_identity(current, path, repository_id) != _page_identity(path, path, repository_id):
                state['reason'], state['next'] = 'CONTINUATION_QUERY_CHANGED', None
                break
            if _cursor_identity(current, path, repository_id) in {_cursor_identity(item, path, repository_id) for item in state['visited']}:
                state['reason'], state['next'] = 'REPEATED_CURSOR', None
                break
            if state['pages'] >= 10000:
                state['reason'] = 'TRAVERSAL_PAGE_LIMIT'
                break
            response = api.call('GET', current, operation='pagination')
            value = accepted(response)
            rows = value.get(key) if key and isinstance(value, dict) else value if not key else None
            if not isinstance(rows, list):
                raise QualificationError('API_CONTRACT_CHANGED', 'Paginated collection is missing', 'FAILED')
            if project:
                rows = [project(row) for row in rows]
            total = value.get('total_count') if isinstance(value, dict) else None
            if total is not None and (type(total) is not int or total < 0):
                raise QualificationError('API_CONTRACT_CHANGED', 'Invalid total_count', 'FAILED')
            if isinstance(value, dict) and 'incomplete_results' in value:
                if not isinstance(value['incomplete_results'], bool):
                    raise QualificationError('API_CONTRACT_CHANGED', 'Invalid incomplete_results flag', 'FAILED')
                state['source_incomplete'] = bool(state.get('source_incomplete') or value['incomplete_results'])
            def item_identity(item):
                if isinstance(item, dict):
                    for field in ('id', 'node_id', 'sha', 'ref', 'name', 'number'):
                        if item.get(field) is not None:
                            return field, str(item[field])
                return 'digest', digest(item)
            previous = {item_identity(item) for item in state['items']}
            duplicate = False
            for item in rows:
                item_key = item_identity(item)
                if item_key in previous:
                    duplicate = True
                else:
                    state['items'].append(item)
                    previous.add(item_key)
            state['duplicate_rows_seen'] = bool(state.get('duplicate_rows_seen') or duplicate)
            if state.get('total_count') is not None and total is not None and state['total_count'] != total:
                state['collection_changed'] = True
            state['visited'].append(current)
            state['pages'] += 1
            attempted_pages += 1
            # Retain successfully observed rows before validating the continuation.
            # Invalid headers must not discard evidence or leave an unsafe cursor.
            state['next'], state['complete'] = None, False
            if total is not None:
                state['total_count'] = total
            total = state.get('total_count')
            next_url = _next_link(response.headers.get('link'))
            if next_url:
                repository_id = _verify_pagination_alias(api, path, next_url, repository_id)
                if _page_identity(next_url, path, repository_id) != _page_identity(path, path, repository_id):
                    raise QualificationError('CONTINUATION_QUERY_CHANGED', 'Next link changed origin, resource or filters', 'PARTIAL')
                if _cursor_identity(next_url, path, repository_id) in {_cursor_identity(item, path, repository_id) for item in state['visited']}:
                    raise QualificationError('REPEATED_CURSOR', 'Next cursor already supplied a page', 'PARTIAL')
                _validate_page_advance(current, next_url)
            state['next'] = next_url
            state['complete'] = next_url is None and not state['duplicate_rows_seen'] and not state.get('collection_changed') and not state.get('source_incomplete') and (total is None or len(state['items']) == total)
            state['reason'] = None if state['complete'] else 'COLLECTION_CHANGED' if state.get('collection_changed') or state['duplicate_rows_seen'] else 'SOURCE_RESULTS_INCOMPLETE' if state.get('source_incomplete') else 'MISSING_NEXT_CURSOR' if next_url is None else 'NEXT_PAGE_PENDING'
            _pagination_summary(state)
            if save:
                save(state)
            if not next_url or state['reason'] == 'COLLECTION_CHANGED':
                break
        except QualificationError as error:
            state['reason'] = error.code
            state['page_error_status'] = error.status
            state['error_status'] = 'PARTIAL' if state['pages'] and error.status == 'FAILED' else error.status
            if error.code in ('REPEATED_CURSOR', 'MALFORMED_PAGINATION_CURSOR', 'CONTINUATION_QUERY_CHANGED', 'UNTRUSTED_API_ORIGIN', 'INVALID_API_PATH'):
                state['next'] = None
            break
    if not state['complete'] and attempted_pages >= max_pages and state.get('reason') == 'NEXT_PAGE_PENDING':
        state['reason'] = 'PAGE_LIMIT'
    _pagination_summary(state)
    if save:
        save(state)
    return state


def _pagination_summary(state):
    state['count'] = len(state['items'])
    state['status'] = 'PASSED' if state['complete'] else 'PARTIAL'
    state['next_cursor'] = state.get('next')
    state['has_more'] = not state['complete'] and state.get('next') is not None
    state['completed_pages'] = state['pages']
    state['progress'] = {'retrieved': state['count'], 'total': state.get('total_count')}
    reason = state.get('reason')
    state['completion_state'] = (
        'COMPLETED' if state['complete'] else
        'SOURCE_CHANGED' if reason == 'COLLECTION_CHANGED' else
        'CONTINUATION_OMITTED' if reason == 'MISSING_NEXT_CURSOR' else
        'PAGE_REQUEST_FAILED' if reason in ('TRANSPORT_OUTCOME_UNKNOWN', 'RATE_LIMITED', 'UNEXPECTED_HTTP_STATUS') else
        'CONTINUATION_INVALID' if reason in ('REPEATED_CURSOR', 'MALFORMED_PAGINATION_CURSOR', 'CONTINUATION_QUERY_CHANGED', 'UNTRUSTED_API_ORIGIN', 'INVALID_API_PATH') else
        'CONTINUATION_PENDING'
    )


class Journal:
    def __init__(self, path, context, run_id):
        self.path = Path(path)
        self.context = context
        if not re.fullmatch('[a-f0-9]{24}', run_id):
            raise ValueError('run_id must contain 24 lowercase hex characters')
        if self.path.exists():
            self.data = json.loads(self.path.read_text())
            if self.data.get('context') != context or self.data.get('run_id') != run_id:
                raise QualificationError('JOURNAL_CONTEXT_CHANGED', 'Journal account, repository, revision or run changed', 'INCONCLUSIVE')
            if self.data.get('schema') != SUITE_VERSION or not isinstance(self.data.get('mutations'), dict):
                raise QualificationError('JOURNAL_CONTRACT_CHANGED', 'Cannot safely resume this mutation journal', 'INCONCLUSIVE')
        else:
            self.data = {'schema': SUITE_VERSION, 'context': context, 'run_id': run_id,
                         'started_at': now(), 'mutations': {}, 'resources': [], 'pagination': {}}
            self.flush()

    def flush(self):
        atomic_json(self.path, self.data)

    def mutate(self, operation, payload, send, reconcile, cleanup=None, settle=None, *, before_intent=None):
        """reconcile returns (FOUND|ABSENT|UNKNOWN, resource). ABSENT is never retry authority."""
        key = digest({'run_id': self.data['run_id'], 'context': self.context, 'operation': operation})
        payload_digest = digest(payload)
        prior = self.data['mutations'].get(key)
        if prior and prior.get('payload_sha256') != payload_digest:
            raise QualificationError('IDEMPOTENCY_PAYLOAD_CHANGED', 'The same operation key cannot own a different mutation', 'FAILED')
        if prior:
            disposition, resource = (settle or reconcile)()
            if disposition == 'FOUND':
                prior.update(state='APPLIED', resource=resource, reconciled_at=now())
                self.flush()
                return resource
            raise QualificationError('MUTATION_RECONCILIATION_REQUIRED',
                                     'Previous dispatch may have applied; no duplicate mutation was sent', 'INCONCLUSIVE')
        disposition, _ = reconcile()
        if disposition != 'ABSENT':
            raise QualificationError('FIXTURE_ABSENCE_UNVERIFIED', 'The run-owned target is not provably absent', 'BLOCKED_PREREQUISITE')
        if before_intent is not None:
            before_intent()
        intent = {'idempotency_key': key, 'operation': operation, 'payload_sha256': payload_digest,
                  'state': 'POSSIBLY_APPLIED', 'dispatch_count': 1, 'prepared_at': now()}
        if cleanup:
            intent['cleanup'] = {'kind': cleanup[0], 'resource': cleanup[1]}
        self.data['mutations'][key] = intent
        if cleanup:
            self.own(cleanup[0], cleanup[1])
        self.flush()  # Must reach durable storage before the only network dispatch.
        error = None
        try:
            response = send()
            intent['response_status'] = response.status
            intent['receipt_id'] = response.receipt_id
            if response.status not in (200, 201, 202, 204):
                if response.status in (400, 401, 403, 404, 409, 422):
                    intent['state'] = 'REJECTED'
                try:
                    accepted(response, (200, 201, 202, 204))
                except QualificationError as caught:
                    error = caught
        except QualificationError as caught:
            error = caught
            intent['transport_code'] = caught.code
        finally:
            self.flush()
        disposition, resource = (settle or reconcile)()
        if disposition != 'FOUND':
            raise error or QualificationError('MUTATION_RECONCILIATION_REQUIRED',
                                              'Mutation result could not be verified; retain the journal', 'INCONCLUSIVE')
        intent.update(state='APPLIED', resource=resource, reconciled_at=now())
        self.flush()
        return resource

    def own(self, kind, resource):
        identity = digest({'kind': kind, 'resource': resource})
        if not any(row['identity'] == identity for row in self.data['resources']):
            self.data['resources'].append({'identity': identity, 'kind': kind, 'resource': resource,
                                           'cleanup_status': 'PENDING', 'created_at': now()})
            self.flush()

    def absence_final(self, kind, resource):
        intents = [item for item in self.data['mutations'].values()
                   if item.get('cleanup') == {'kind': kind, 'resource': resource}]
        return bool(intents) and all(item['state'] in ('APPLIED', 'REJECTED') for item in intents)

    def cleanup(self, handlers):
        # Reverse dependency order: runs/release/PR/comment before tag/issue/label/branch.
        for row in reversed(self.data['resources']):
            if row['cleanup_status'] in ('CLEANED', 'CLOSED_RETAINED'):
                continue
            try:
                result = handlers[row['kind']](row['resource'])
                if result not in ('CLEANED', 'CLOSED_RETAINED'):
                    raise QualificationError('CLEANUP_UNVERIFIED', 'Cleanup did not reach a verified final state', 'CLEANUP_FAILED')
                row['cleanup_status'] = result
                row.pop('cleanup_error', None)
            except (QualificationError, requests.RequestException, OSError, KeyError) as error:
                row['cleanup_status'] = 'CLEANUP_FAILED'
                row['cleanup_error'] = getattr(error, 'code', type(error).__name__)
            self.flush()
        return all(row['cleanup_status'] in ('CLEANED', 'CLOSED_RETAINED') for row in self.data['resources'])
