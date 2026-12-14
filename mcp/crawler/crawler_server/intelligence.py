"""Trusted crawler policy and Gateway evidence adapter; no model-owned authority."""
from __future__ import annotations

import http.client
import json
import re
import threading
import time
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit

from .contracts import CrawlerError, canonical_json, digest, require


DEFAULT_POLICY = {'schemaVersion': 1, 'strategy': 'adaptive', 'profileUid': '', 'model': '',
                  'acquisitionWorkers': 8, 'inferenceSlots': 2, 'maxPages': 100,
                  'cloudBudgetMicrousd': 500000, 'caching': True, 'verification': True,
                  'adaptiveEarlyStopping': True, 'allowCloud': False, 'fallbackProfileUid': None,
                  'maxInputTokens': 8192, 'maxOutputTokens': 1536, 'deterministicOnly': False,
                  'expectedRouteKind': 'local'}


def trusted_policy(value):
    if value is None:
        return None
    require(type(value) is dict and not value.keys() - DEFAULT_POLICY.keys(), 'Invalid trusted crawler intelligence policy.', 'PERMISSION_DENIED')
    result = dict(DEFAULT_POLICY, **value)
    require(type(result['schemaVersion']) is int and result['schemaVersion'] == 1, 'Unsupported crawler intelligence policy.', 'SCHEMA_INCOMPATIBLE')
    require(result['strategy'] in {'fast', 'adaptive', 'deep'}, 'Invalid crawler strategy.', 'PERMISSION_DENIED')
    require(result['expectedRouteKind'] in {'local', 'cloud'}, 'Invalid selected route kind.', 'PERMISSION_DENIED')
    for key in ('profileUid', 'model'):
        require(isinstance(result[key], str) and 0 <= len(result[key]) <= 256 and not any(ord(c) < 32 for c in result[key]),
                'Invalid selected crawler profile.', 'PERMISSION_DENIED')
    for key, low, high in (('acquisitionWorkers', 1, 8), ('inferenceSlots', 1, 2), ('maxPages', 1, 100),
                           ('cloudBudgetMicrousd', 0, 500000), ('maxInputTokens', 512, 262144), ('maxOutputTokens', 1, 8192)):
        require(type(result[key]) is int and low <= result[key] <= high, 'Invalid crawler allowance: ' + key, 'PERMISSION_DENIED')
    for key in ('caching', 'verification', 'adaptiveEarlyStopping', 'allowCloud', 'deterministicOnly'):
        require(type(result[key]) is bool, 'Invalid crawler policy flag.', 'PERMISSION_DENIED')
    require(result['fallbackProfileUid'] is None or isinstance(result['fallbackProfileUid'], str) and 1 <= len(result['fallbackProfileUid']) <= 256,
            'Invalid configured fallback.', 'PERMISSION_DENIED')
    return result


def http_freshness(headers, fetched_at):
    """HTTP representation limits constrain every acquisition cache reuse."""
    directives = {}
    for piece in headers.get('cache-control', '').lower().split(','):
        key, _, value = piece.strip().partition('=')
        if key:
            directives[key] = value.strip('"')
    prohibited = ('no-store' in directives or 'private' in directives or 'set-cookie' in headers)
    validation_required = 'no-cache' in directives or 'no-cache' in headers.get('pragma', '').lower()
    vary = {value.strip().lower() for value in headers.get('vary', '').split(',') if value.strip()}
    reusable = not prohibited and not validation_required and not vary - {'accept', 'accept-encoding', 'user-agent'}
    lifetime = 60.0
    try:
        age = int(headers.get('age', '0'))
        require(age >= 0, 'Malformed HTTP age.')
        date = parsedate_to_datetime(headers['date']).timestamp() if headers.get('date') else fetched_at
        age = max(age, max(0, fetched_at - date))
        if 'max-age' in directives:
            require(directives['max-age'].isascii() and directives['max-age'].isdigit() and len(directives['max-age']) < 12, 'Malformed cache lifetime.')
            lifetime = int(directives['max-age'])
        elif headers.get('expires'):
            lifetime = max(0, parsedate_to_datetime(headers['expires']).timestamp() - date)
        lifetime = max(0, min(7 * 86400, lifetime - age))
    except (ValueError, TypeError, OverflowError, CrawlerError):
        reusable, lifetime = False, 0
    return {'schemaVersion': 1, 'validatedAt': fetched_at, 'freshUntil': fetched_at + lifetime if reusable else fetched_at,
            'storable': not prohibited, 'reusable': reusable and lifetime > 0,
            'etag': headers.get('etag'), 'lastModified': headers.get('last-modified'),
            'vary': sorted(vary)}


def deterministic_evidence(document, query, verification=True):
    terms = sorted({word for word in re.findall(r'[^\W_]{3,}', query.casefold())})[:64]
    spans = []
    for start in range(0, len(document['text']), 1200):
        passage = document['text'][start:start + 1200]
        score = sum(term in passage.casefold() for term in terms)
        spans.append((score, start, passage))
    spans.sort(key=lambda entry: (-entry[0], entry[1]))
    claims = []
    for score, start, passage in spans[:4]:
        if terms and not score:
            continue
        claims.append({'claim': passage, 'passage': passage, 'startOffset': start, 'endOffset': start + len(passage),
                       'offsetUnit': 'UNICODE_CODE_POINT_V1', 'sourceId': document['sourceId'],
                       'url': document['resolvedUrl'], 'contentHash': document['contentHash'], 'passageHash': digest(passage),
                       'kind': 'observed', 'verification': 'source_passage_match' if verification else 'unverified',
                       'claimTruthVerified': False, 'fetchedAt': document.get('fetchedAt')})
    covered = [term for term in terms if any(term in claim['passage'].casefold() for claim in claims)]
    return {'schemaVersion': 1, 'method': 'deterministic_source_passages', 'sourceId': document['sourceId'],
            'contentHash': document['contentHash'], 'claims': claims, 'modelCalls': 0, 'cacheHit': False,
            'inputTokens': 0, 'outputTokens': 0, 'spentCloudMicrousd': 0, 'reservedCloudMicrousd': 0,
            'coverage': {'method': 'lexical_query_terms', 'coveredTerms': covered,
                         'missingTerms': sorted(set(terms) - set(covered)), 'semanticCoverageVerified': False},
            'verificationEnabled': verification, 'costStatus': 'deterministic_no_request'}


class GatewayEvidenceAdapter:
    """Owner-configured Gateway endpoint. Redirects and model substitution are refused."""
    def __init__(self, endpoint, token=None, timeout=120):
        parsed = urlsplit(endpoint.rstrip('/'))
        require(parsed.scheme in {'http', 'https'} and parsed.hostname and not parsed.username and not parsed.password
                and not parsed.query and not parsed.fragment and parsed.path.rstrip('/') in {'', '/v1'},
                'Configure one Gateway HTTP(S) origin.')
        self.endpoint, self.token, self.timeout = parsed, token, timeout
        self.lock, self.active = threading.RLock(), {}

    def _request(self, method, path, payload, cancelled, job, *, observe=False, timeout=None):
        require(not cancelled.is_set() or observe, 'Crawler inference cancelled.', 'CANCELLED')
        cls = http.client.HTTPSConnection if self.endpoint.scheme == 'https' else http.client.HTTPConnection
        connection = cls(self.endpoint.hostname, self.endpoint.port, timeout=self.timeout if timeout is None else timeout)
        with self.lock:
            self.active.setdefault(job, set()).add(connection)
        try:
            headers = {'Accept': 'application/json', 'Content-Type': 'application/json'}
            if self.token:
                headers['Authorization'] = 'Bearer ' + self.token
            data = None if payload is None else canonical_json(payload).encode('utf-8')
            connection.request(method, self.endpoint.path.rstrip('/') + path, data, headers)
            reply = connection.getresponse()
            raw = reply.read(256 * 1024 + 1)
            require(len(raw) <= 256 * 1024, 'Gateway evidence exceeds its envelope.', 'INFERENCE_OUTCOME_UNKNOWN')
            value = json.loads(raw)
            if not 200 <= reply.status < 300:
                error = value.get('error', {}) if isinstance(value, dict) else {}
                raise CrawlerError(error.get('code', 'INFERENCE_OUTCOME_UNKNOWN'),
                                   'Gateway crawler processing did not complete.', {'dispatchState': error.get('dispatchState', 'unknown')})
            return value
        except (OSError, http.client.HTTPException, ValueError, RecursionError):
            raise CrawlerError('INFERENCE_OUTCOME_UNKNOWN', 'The Gateway response was interrupted; reconcile the original operation.') from None
        finally:
            connection.close()
            with self.lock:
                self.active.get(job, set()).discard(connection)

    def process(self, operation, job, grant, policy, document, query, cancelled, resume=False):
        freshness = document.get('httpCache') or {}
        remaining = max(0, min(7 * 86400, int(freshness.get('freshUntil', 0) - time.time())))
        reuse = policy['caching'] and freshness.get('reusable') is True and remaining > 0
        payload = {'schemaVersion': 1, 'operationId': operation, 'rootRunId': grant.root_run_id,
                   'policyFingerprint': grant.policy_fingerprint, 'credentialScope': grant.credential_scope,
                   'profileUid': policy['profileUid'], 'model': policy['model'], 'strategy': policy['strategy'],
                   'query': query, 'source': {'url': document['resolvedUrl'], 'sourceId': document['sourceId'],
                   'contentHash': document['contentHash'], 'text': document['text'], 'fetchedAt': document.get('fetchedAt')},
                   'maxInputTokens': policy['maxInputTokens'], 'maxOutputTokens': policy['maxOutputTokens'],
                   'cloudBudgetMicrousd': policy['cloudBudgetMicrousd'], 'allowCloud': policy['allowCloud'],
                   'caching': reuse, 'freshnessSeconds': remaining if reuse else 0, 'verification': policy['verification'],
                   'expectedRouteKind': policy['expectedRouteKind']}
        if resume:
            value = self._request('GET', '/gateway/crawler/inference/' + operation, None, cancelled, job)
            if isinstance(value, dict) and value.get('state') == 'completed':
                value = value.get('result', value)
            elif not isinstance(value, dict) or 'state' in value:
                raise CrawlerError('INFERENCE_OUTCOME_UNKNOWN', 'The original Gateway operation is not confirmed complete.')
        else:
            value = self._request('POST', '/gateway/crawler/inference', payload, cancelled, job)
        require(type(value) is dict and value.get('schemaVersion') == 1 and value.get('operationId') == operation
                and all(value.get(key) == payload.get(key) for key in ('profileUid', 'model'))
                and value.get('sourceId') == document['sourceId'] and value.get('contentHash') == document['contentHash'],
                'Gateway evidence identity changed.', 'INFERENCE_OUTCOME_UNKNOWN')
        claims = value.get('claims')
        require(type(claims) is list and len(claims) <= 32, 'Gateway claims are invalid.', 'INFERENCE_OUTCOME_UNKNOWN')
        for claim in claims:
            require(type(claim) is dict and type(claim.get('startOffset')) is int and type(claim.get('endOffset')) is int
                    and 0 <= claim['startOffset'] < claim['endOffset'] <= len(document['text'])
                    and document['text'][claim['startOffset']:claim['endOffset']] == claim.get('passage')
                    and claim.get('offsetUnit', 'UNICODE_CODE_POINT_V1') == 'UNICODE_CODE_POINT_V1',
                    'Gateway evidence does not match retained source text.', 'INFERENCE_OUTCOME_UNKNOWN')
        amounts = [value.get(key) for key in ('spentCloudMicrousd', 'reservedCloudMicrousd')]
        require(all(type(amount) is int and amount >= 0 for amount in amounts) and sum(amounts) <= policy['cloudBudgetMicrousd'],
                'Gateway spending evidence exceeds the accepted allowance.', 'INFERENCE_OUTCOME_UNKNOWN')
        return value

    def cancel(self, job, operations=()):
        # Ask the original server to cancel before closing local observation.
        for operation in operations:
            try:
                self._request('POST', '/gateway/crawler/inference/' + operation + '/cancel', {}, threading.Event(), job, observe=True, timeout=3)
            except CrawlerError:
                pass
        with self.lock:
            connections = list(self.active.get(job, ()))
        for connection in connections:
            try:
                connection.close()
            except OSError:
                pass
