"""Bounded GitHub qualification primitives. No credential or response bodies are journaled.

REST does not provide a general idempotency-key guarantee. The local write-ahead
journal therefore permits one dispatch per intent and reconciles uncertain writes.
"""
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import time
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

import requests


API_VERSION = '2022-11-28'
SUITE_VERSION = 'github-capability-conformance.v1'
FIXTURE_TOPIC = 'gpt-mobile-integration-fixtures'
TERMINAL = frozenset({'PASSED', 'FAILED', 'BLOCKED_PREREQUISITE', 'NOT_AUTHORIZED',
                      'SKIPPED_UNSAFE', 'INCONCLUSIVE', 'PARTIAL', 'CLEANUP_FAILED'})
SHA = re.compile(r'[a-f0-9]{40}')
REPOSITORY = re.compile(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+')
SECRET_KEY = re.compile(r'token|password|secret|authorization|cookie|credential|private.key', re.I)
TOKEN_VALUE = re.compile(r'(?i)(?:bearer\s+\S+|(?:gh[pousr]_|github_pat_)[A-Za-z0-9_]+)')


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
    def __init__(self, credential, context, receipts, request=None, sleep=time.sleep, clock=time.monotonic):
        self.credential, self.context, self.receipts = credential, context, receipts
        self.request = request or requests.request
        self.sleep, self.clock = sleep, clock

    @staticmethod
    def url(path):
        parsed = urlsplit(path)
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
        attempts = 3 if method == 'GET' or method == 'POST' and operation == 'graphql_read' else 1
        for attempt in range(attempts):
            started = self.clock()
            headers = {}
            status = None
            receipt = {'receipt_id': 'http-' + str(len(self.receipts) + 1), 'operation': operation,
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
                    value = bytes(data) if raw else json.loads(data) if data else {}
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
            limited = status == 429 or status == 403 and (headers.get('x-ratelimit-remaining') == '0' or 'retry-after' in headers)
            if method == 'GET' and (status in (502, 503, 504) or limited) and attempt + 1 < attempts:
                retry = headers.get('retry-after', str(2 ** attempt))
                try:
                    delay = max(0, float(retry))
                except ValueError:
                    delay = 1
                if delay > 30:
                    return ApiResponse(status, value, headers, receipt['receipt_id'])
                self.sleep(delay)
                continue
            return ApiResponse(status, value, headers, receipt['receipt_id'])
        raise AssertionError('Unreachable retry state')


def accepted(response, expected=(200,)):
    if response.status in expected:
        return response.body
    limited = response.status == 429 or response.status == 403 and (
        response.headers.get('x-ratelimit-remaining') == '0' or 'retry-after' in response.headers)
    if limited:
        raise QualificationError('RATE_LIMITED', 'GitHub rate limit prevents completion; retain the current cursor', 'PARTIAL')
    if response.status in (401, 403):
        raise QualificationError('AUTHORIZATION_DENIED', 'GitHub denied this operation with HTTP ' + str(response.status), 'NOT_AUTHORIZED')
    if response.status == 404:
        raise QualificationError('RESOURCE_ABSENT_OR_INACCESSIBLE', 'Resource is absent or inaccessible; a 404 does not distinguish them', 'BLOCKED_PREREQUISITE')
    raise QualificationError('UNEXPECTED_HTTP_STATUS', 'Unexpected GitHub response ' + str(response.status), 'FAILED')


def _next_link(header):
    if not header:
        return None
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


def _page_identity(url):
    parts = urlsplit(Transport.url(url))
    stable = sorted((key, value) for key, value in parse_qsl(parts.query, keep_blank_values=True) if key not in ('page', 'after', 'before', 'cursor'))
    return parts.scheme, parts.netloc, parts.path, tuple(stable)


def traverse(api, path, key=None, max_pages=100, checkpoint=None, save=None, project=None):
    """One bounded iterator for REST links; failed pages are resumable, never empty success."""
    if not 1 <= max_pages <= 1000:
        raise ValueError('max_pages must be between 1 and 1000')
    state = dict(checkpoint or {})
    identity = digest({'path': Transport.url(path), 'key': key, 'context': api.context})
    if state and state.get('identity') != identity:
        raise QualificationError('CONTINUATION_CONTEXT_CHANGED', 'Pagination checkpoint belongs to another query or revision', 'INCONCLUSIVE')
    state.setdefault('identity', identity)
    state.setdefault('items', [])
    state.setdefault('visited', [])
    state.setdefault('next', Transport.url(path))
    state.setdefault('pages', 0)
    state.setdefault('complete', False)
    if not isinstance(state['items'], list) or not isinstance(state['visited'], list) or type(state['pages']) is not int or not isinstance(state['complete'], bool):
        raise QualificationError('CONTINUATION_CONTRACT_CHANGED', 'Pagination checkpoint is malformed', 'INCONCLUSIVE')
    if state['complete']:
        state['count'] = len(state['items'])
        state['status'] = 'PASSED'
        return state
    while state['next'] and state['pages'] < max_pages:
        current = state['next']
        if _page_identity(current) != _page_identity(path):
            state['reason'] = 'CONTINUATION_QUERY_CHANGED'
            break
        if current in state['visited']:
            state['reason'] = 'REPEATED_CURSOR'
            break
        try:
            response = api.call('GET', current, operation='pagination')
            value = accepted(response)
            rows = value.get(key) if key and isinstance(value, dict) else value if not key else None
            if not isinstance(rows, list):
                raise QualificationError('API_CONTRACT_CHANGED', 'Paginated collection is missing', 'FAILED')
            if project:
                rows = [project(row) for row in rows]
            next_url = _next_link(response.headers.get('link'))
            if next_url and _page_identity(next_url) != _page_identity(path):
                raise QualificationError('CONTINUATION_QUERY_CHANGED', 'Next link changed origin, resource or filters', 'PARTIAL')
            total = value.get('total_count') if isinstance(value, dict) else None
            if total is not None and (type(total) is not int or total < 0):
                raise QualificationError('API_CONTRACT_CHANGED', 'Invalid total_count', 'FAILED')
            def item_identity(item):
                if isinstance(item, dict):
                    for field in ('id', 'node_id', 'sha', 'ref', 'name'):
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
            state['visited'] += [current]
            state['pages'] += 1
            state['next'] = next_url
            state['total_count'] = total
            state['complete'] = next_url is None and not state['duplicate_rows_seen'] and not state.get('collection_changed') and (total is None or len(state['items']) == total)
            state['reason'] = None if state['complete'] else 'COLLECTION_CHANGED' if state.get('collection_changed') or state['duplicate_rows_seen'] else 'MISSING_NEXT_CURSOR' if next_url is None else 'NEXT_PAGE_PENDING'
            if save:
                save(state)
            if not next_url:
                break
        except QualificationError as error:
            state['reason'] = error.code
            state['error_status'] = error.status
            break
    if not state['complete'] and state['pages'] >= max_pages:
        state['reason'] = 'PAGE_LIMIT'
    state['count'] = len(state['items'])
    state['status'] = 'PASSED' if state['complete'] else 'PARTIAL'
    if save:
        save(state)
    return state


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

    def mutate(self, operation, payload, send, reconcile, cleanup=None, settle=None):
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
