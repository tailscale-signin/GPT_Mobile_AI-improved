"""Dedicated crawler evidence workers on the existing selected model scheduler.

The service never starts model instances or executes tools. Background crawler
requests share the actual Gateway model's memory admission and chat priority.
"""
from __future__ import annotations

import asyncio
import copy
import json
import math
import os
import re
import threading
import time
from contextlib import asynccontextmanager
from pathlib import Path
from urllib.parse import urlsplit

from v14.crawler_contracts import (PROTOCOL, CrawlerInferenceError, accepted_request, cache_identity,
                                  canonical, digest, evidence_projection, query_terms, require, source_windows)
from v14.crawler_ledger import CrawlerLedger
from v14.inference_resources import admission
from v14.inference_scheduler import install_scheduler


def reported_tokens(value):
    return value if type(value) is int and 0 <= value <= 2 ** 31 else None


def cost_for(route, input_tokens, output_tokens):
    if route['kind'] == 'local':
        return 0
    if input_tokens is None or output_tokens is None:
        return None
    # Integer microdollars, rounded upward only after combining both prices.
    numerator = input_tokens * route['inputMicrousdPerMillion'] + output_tokens * route['outputMicrousdPerMillion']
    return (numerator + 999999) // 1000000


async def cancellable_response(awaitable, cancelled):
    """Close the actual upstream response before relinquishing its local lease."""
    task = asyncio.create_task(awaitable)
    try:
        while True:
            done, _ = await asyncio.wait({task}, timeout=.05)
            if done:
                return task.result()
            if cancelled.is_set():
                task.cancel()
                try:
                    await task
                except BaseException:
                    pass
                raise CrawlerInferenceError('CRAWLER_CANCELLED', 'The upstream crawler request was cancelled; its charge remains reserved if unconfirmed.')
    finally:
        if not task.done():
            task.cancel()
            try:
                await task
            except BaseException:
                pass


class CrawlerInferenceService:
    def __init__(self, runtime, transaction, authorized, *, adapter=None, route_resolver=None, clock=time.time):
        self.runtime, self.authorized, self.clock = runtime, authorized, clock
        self.ledger = CrawlerLedger(transaction, clock)
        self.adapter = adapter or self._generate
        self.route_resolver = route_resolver or self._route
        self.slots = threading.BoundedSemaphore(2)
        self.guard = threading.Lock()
        self.queued = self.active = self.completed = self.cache_hits = self.model_calls = 0
        self.stopping = threading.Event()
        self.live = {}
        self.ledger.recover()

    def _registered(self):
        """Only the host's explicit profile registry can enable paid processing."""
        path = getattr(self.runtime, 'GATEWAY_CRAWLER_PROFILES_FILE', None) or os.getenv('GATEWAY_CRAWLER_PROFILES_FILE')
        if not path:
            return {}
        source = Path(path)
        require(source.is_file() and source.stat().st_size <= 64 * 1024, 'The crawler profile registry is unavailable.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
        if os.name == 'posix':
            require(source.stat().st_mode & 0o077 == 0, 'The crawler profile registry must be private to its owner.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
        try:
            value = json.loads(source.read_text(encoding='utf-8'))
        except (OSError, ValueError):
            raise CrawlerInferenceError('CRAWLER_PROFILE_UNAVAILABLE', 'The crawler profile registry is invalid.') from None
        require(type(value) is dict and value.get('schemaVersion') == 1 and type(value.get('profiles')) is list
                and len(value['profiles']) <= 64, 'Invalid crawler profile registry.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
        profiles = {}
        for profile in value['profiles']:
            require(type(profile) is dict and isinstance(profile.get('profileUid'), str) and profile['profileUid'] not in profiles,
                    'Duplicate or invalid crawler profile.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
            profiles[profile['profileUid']] = profile
        return profiles

    def _route(self, request):
        registered = self._registered().get(request['profileUid'])
        if registered is None:
            require(request['expectedRouteKind'] == 'local', 'The selected cloud profile is not registered on this Gateway.',
                    'CRAWLER_PROFILE_UNAVAILABLE', 409)
            # Unregistered profiles may use only the Gateway's verified local
            # model endpoint. The requested model is checked again before POST.
            from v14.private_inference import local_backend
            try:
                endpoint = local_backend(self.runtime.LLAMA_BASE)
            except (ValueError, AttributeError):
                raise CrawlerInferenceError('CRAWLER_PROFILE_UNAVAILABLE', 'The selected local Gateway model is unavailable.') from None
            kind = str(getattr(self.runtime, 'GATEWAY_INFERENCE_PROVIDER', None) or os.getenv('GATEWAY_INFERENCE_PROVIDER', 'LLAMA')).upper()
            require(kind in {'LLAMA', 'OLLAMA'}, 'The selected Gateway provider is unavailable.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
            value = {'kind': 'local', 'provider': kind, 'endpoint': endpoint, 'model': request['model'],
                     'profileUid': request['profileUid']}
        else:
            require(request['expectedRouteKind'] == 'cloud', 'The selected local profile cannot use a registered cloud route.',
                    'CRAWLER_PROFILE_UNAVAILABLE', 409)
            require(registered.get('enabled') is True and registered.get('model') == request['model'],
                    'The saved crawler model changed or was disabled.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
            require(registered.get('kind') == 'cloud' and registered.get('provider') == 'OPENAI_COMPATIBLE',
                    'The configured crawler provider has no metered adapter.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
            endpoint = urlsplit(str(registered.get('endpoint', '')))
            require(endpoint.scheme == 'https' and endpoint.hostname and not endpoint.username and not endpoint.password
                    and not endpoint.query and not endpoint.fragment,
                    'The configured cloud endpoint is invalid.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
            prices = registered.get('pricing')
            require(type(prices) is dict and prices.get('currency') == 'USD'
                    and type(prices.get('expiresAt')) in {int, float} and math.isfinite(prices['expiresAt'])
                    and prices['expiresAt'] > self.clock()
                    and all(type(prices.get(key)) is int and 0 <= prices[key] <= 10 ** 12
                            for key in ('inputMicrousdPerMillion', 'outputMicrousdPerMillion')),
                    'Reviewed prices are required before paid crawler processing.', 'CRAWLER_PRICING_UNKNOWN', 409)
            require(registered.get('hardOutputLimit') is True and registered.get('outputParameter') in {'max_tokens', 'max_completion_tokens'}
                    and isinstance(registered.get('tokenEnvironment'), str)
                    and re.fullmatch(r'[A-Z][A-Z0-9_]{0,127}', registered['tokenEnvironment']),
                    'The paid adapter requires a reviewed output ceiling and credential reference.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
            value = {'kind': 'cloud', 'provider': 'OPENAI_COMPATIBLE', 'endpoint': registered['endpoint'].rstrip('/'),
                     'profileUid': request['profileUid'], 'model': request['model'],
                     'tokenEnvironment': registered['tokenEnvironment'], 'outputParameter': registered['outputParameter'],
                     'inputMicrousdPerMillion': prices['inputMicrousdPerMillion'],
                     'outputMicrousdPerMillion': prices['outputMicrousdPerMillion'], 'pricingExpiresAt': prices['expiresAt']}
        value['identity'] = digest(canonical(value))
        return value

    def capabilities(self):
        return {'schemaVersion': 1, 'protocol': PROTOCOL, 'acquisitionWorkers': 8, 'inferenceSlots': 2,
                'persistentJobs': True, 'operationReconciliation': True, 'sharedResearchBudget': True,
                'supportedStrategies': ['fast', 'adaptive', 'deep'], 'defaultStrategy': 'adaptive',
                'defaultCloudBudgetMicrousd': 500000, 'maximumPages': 100, 'automaticCloudFallback': False,
                'modelSubstitution': False, 'cacheScope': 'principal_policy_credentials_model_content_query',
                'verificationMethod': 'exact_source_passage', 'factualTruthVerification': False,
                'cloudProfiles': [value['profileUid'] for value in self._registered().values() if value.get('enabled') is True],
                'progress': self.metrics()}

    def metrics(self):
        with self.guard:
            return {'activeInference': self.active, 'queuedInference': self.queued, 'completedOperations': self.completed,
                    'modelCalls': self.model_calls, 'cacheHits': self.cache_hits, 'inferenceSlots': 2}

    @asynccontextmanager
    async def _slot(self, cancelled, validate):
        with self.guard:
            require(self.queued < 32, 'Crawler inference queue is full.', 'CRAWLER_QUEUE_FULL', 429)
            self.queued += 1
        ownership = {'queued': True, 'acquired': False}
        stopped = threading.Event()
        deadline = time.monotonic() + 120
        def acquire():
            while True:
                require(not stopped.is_set(), 'Crawler queue wait was cancelled.', 'CRAWLER_CANCELLED', 409)
                validate()
                require(time.monotonic() < deadline, 'Crawler inference queue deadline reached.', 'CRAWLER_QUEUE_TIMEOUT', 429)
                if self.slots.acquire(timeout=.1):
                    with self.guard:
                        if cancelled.is_set() or stopped.is_set():
                            self.slots.release()
                            raise CrawlerInferenceError('CRAWLER_CANCELLED', 'Crawler processing was cancelled.')
                        ownership['acquired'] = True
                        self.queued -= 1
                        ownership['queued'] = False
                        self.active += 1
                    return
        waiting = asyncio.create_task(asyncio.to_thread(acquire))
        try:
            await asyncio.shield(waiting)
            validate()
            yield
        finally:
            stopped.set()
            with self.guard:
                if ownership['acquired']:
                    self.active -= 1
                    self.slots.release()
                    ownership['acquired'] = False
                if ownership['queued']:
                    self.queued -= 1
                    ownership['queued'] = False
            waiting.add_done_callback(lambda future: None if future.cancelled() else future.exception())

    @asynccontextmanager
    async def _backend_slot(self, request, messages, cancelled, validate):
        scheduler = install_scheduler(self.runtime)
        values = admission(self.runtime, len(canonical(messages).encode('utf-8')),
                           request['maxInputTokens'] + request['maxOutputTokens'])
        ownership, guard = {}, threading.Lock()
        stopped = threading.Event()
        def acquire():
            ticket = scheduler.acquire('background', timeout=120, cancelled=lambda: cancelled.is_set() or stopped.is_set(), validate=validate, **values)
            with guard:
                if cancelled.is_set() or stopped.is_set():
                    scheduler.release(ticket)
                    raise CrawlerInferenceError('CRAWLER_CANCELLED', 'Crawler processing was cancelled.')
                ownership['ticket'] = ticket
            return ticket
        waiting = asyncio.create_task(asyncio.to_thread(acquire))
        try:
            await asyncio.shield(waiting)
            validate()
            yield
        finally:
            stopped.set()
            with guard:
                ticket = ownership.pop('ticket', None)
                if ticket:
                    scheduler.release(ticket)
            waiting.add_done_callback(lambda future: None if future.cancelled() else future.exception())

    async def _generate(self, request, messages, cancelled, validate, before_dispatch, route):
        # HTTP dependencies belong to the actual provider boundary. Retained
        # source processing with injected adapters remains usable by stdlib CI.
        import httpx
        from v14.private_inference import backend_json, installed_models, installed_ollama_models

        async with httpx.AsyncClient(follow_redirects=False, trust_env=False, timeout=120) as client:
            validate()
            if route['kind'] == 'local':
                async with self._backend_slot(request, messages, cancelled, validate):
                    if route['provider'] == 'OLLAMA':
                        models = await cancellable_response(installed_ollama_models(client, route['endpoint']), cancelled)
                        require(request['model'] in models, 'The selected local model is unavailable.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
                        show = await cancellable_response(backend_json(client, 'POST', route['endpoint'] + '/api/show', {'model': request['model']}), cancelled)
                        require(not show.get('remote_model') and not show.get('remote_host')
                                and show.get('details', {}).get('format') == 'gguf'
                                and show.get('model_info', {}).get('general.architecture'),
                                'The selected model is not verified local.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
                        validate()
                        before_dispatch()
                        answer = await cancellable_response(backend_json(client, 'POST', route['endpoint'] + '/api/chat',
                                                    {'model': request['model'], 'messages': messages, 'stream': False,
                                                     'format': 'json', 'options': {'num_predict': request['maxOutputTokens'], 'temperature': 0}}), cancelled)
                        require(answer.get('model') == request['model'] and answer.get('done') is True
                                and answer.get('done_reason', 'stop') == 'stop'
                                and not answer.get('remote_host') and not answer.get('remote_model'),
                                'The selected local model did not finish the requested evidence.', 'CRAWLER_MODEL_OUTPUT_INVALID', 409)
                        message = answer.get('message', {})
                        input_tokens, output_tokens = answer.get('prompt_eval_count'), answer.get('eval_count')
                    else:
                        models = await cancellable_response(installed_models(client, route['endpoint']), cancelled)
                        require(request['model'] in models, 'The selected local model is unavailable.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
                        validate()
                        before_dispatch()
                        answer = await cancellable_response(backend_json(client, 'POST', route['endpoint'] + '/v1/chat/completions',
                                                    {'model': request['model'], 'messages': messages, 'stream': False,
                                                     'max_tokens': request['maxOutputTokens'], 'temperature': 0,
                                                     'cache_prompt': False, 'response_format': {'type': 'json_object'}}), cancelled)
                        message, input_tokens, output_tokens = self._openai_answer(answer, request['model'])
            else:
                token = os.getenv(route['tokenEnvironment'])
                require(isinstance(token, str) and bool(token), 'The registered crawler credential is unavailable.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
                payload = {'model': request['model'], 'messages': messages, 'stream': False, 'temperature': 0,
                           route['outputParameter']: request['maxOutputTokens'], 'response_format': {'type': 'json_object'}}
                validate()
                before_dispatch()
                async def cloud_response():
                    async with client.stream('POST', route['endpoint'] + '/chat/completions', json=payload,
                                             headers={'Authorization': 'Bearer ' + token}) as response:
                        response.raise_for_status()
                        from v14.private_inference import bounded_json
                        return await bounded_json(response.aiter_bytes())
                answer = await cancellable_response(cloud_response(), cancelled)
                message, input_tokens, output_tokens = self._openai_answer(answer, request['model'])
            require(isinstance(message, dict) and message.get('role', 'assistant') == 'assistant'
                    and not message.get('tool_calls') and not message.get('function_call') and isinstance(message.get('content'), str),
                    'Crawler inference must return text evidence only.', 'CRAWLER_MODEL_OUTPUT_INVALID', 409)
            return {'model': request['model'], 'text': message['content'],
                    'inputTokens': reported_tokens(input_tokens), 'outputTokens': reported_tokens(output_tokens)}

    @staticmethod
    def _openai_answer(answer, model):
        require(isinstance(answer, dict) and answer.get('model') == model,
                'The provider returned a different or unknown model.', 'CRAWLER_MODEL_IDENTITY_MISMATCH', 409)
        choices = answer.get('choices')
        require(isinstance(choices, list) and len(choices) == 1 and choices[0].get('finish_reason') == 'stop',
                'The selected model did not finish the evidence response.', 'CRAWLER_MODEL_OUTPUT_INVALID', 409)
        usage = answer.get('usage') if isinstance(answer.get('usage'), dict) else {}
        return choices[0].get('message'), usage.get('prompt_tokens'), usage.get('completion_tokens')

    @staticmethod
    def _deterministic(request, windows):
        terms = query_terms(request['query'])
        selected = [window for window in windows if not terms or any(term in window['text'].casefold() for term in terms)]
        complete = bool(terms) and len(terms) >= 3 and any(all(term in window['text'].casefold() for term in terms) for window in selected)
        use = request['deterministicOnly'] or request['strategy'] == 'fast' or request['strategy'] == 'adaptive' and complete
        if not use:
            return None
        claims = [{'claim': window['text'], 'passage': window['text'], 'kind': 'observed'} for window in selected[:4]]
        return {'relevant': bool(selected), 'claims': claims}

    async def process(self, principal, payload, cancelled=None):
        request = accepted_request(payload)
        cancelled = cancelled or threading.Event()
        def authority():
            require(not self.stopping.is_set() and not cancelled.is_set(), 'Crawler processing was cancelled.', 'CRAWLER_CANCELLED', 409)
            require(self.authorized(principal), 'Crawler permission was revoked.', 'CRAWLER_PERMISSION_REVOKED', 403)
        authority()
        previous = self.ledger.previous(principal, request)
        if previous is not None:
            authority()
            return previous
        route = self.route_resolver(request)
        require(isinstance(route, dict) and route.get('kind') in {'local', 'cloud'} and route.get('model') == request['model'],
                'The selected crawler profile has no eligible route.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
        require(route['kind'] == request['expectedRouteKind'], 'The selected route kind changed.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
        require(route['kind'] != 'cloud' or request['allowCloud'] and principal != 'network:shared',
                'Explicit cloud permission and an authenticated account are required.', 'CRAWLER_CLOUD_DENIED', 403)
        def validate():
            authority()
            require(self.route_resolver(request).get('identity') == route['identity'],
                    'The selected crawler route changed while waiting.', 'CRAWLER_PROFILE_UNAVAILABLE', 409)
        evidence_scope = digest(canonical([request['policyFingerprint'], request['credentialScope'],
                                           request['profileUid'], route['identity']]))
        prior = self.ledger.prior_evidence(principal, request, evidence_scope) if request['verification'] and request['strategy'] != 'fast' and not request['deterministicOnly'] else []
        messages, windows = source_windows(request, prior)
        # The cache is tied only to prior evidence that actually fitted inside
        # this invocation; omitted sources cannot silently alter its verdict.
        prior = json.loads(messages[1]['content'])['priorEvidence']
        key = cache_identity(principal, request, route['identity'], prior)
        cached = self.ledger.cached(principal, request, key) if request['caching'] else None
        if cached is not None:
            validate()
            self.ledger.reserve(principal, request, route['identity'], 0)
            result = self.ledger.complete(principal, request, cached, 0)
            with self.guard:
                self.cache_hits += 1
                self.completed += 1
            return result
        deterministic = self._deterministic(request, windows) if not prior or request['deterministicOnly'] else None
        if deterministic is not None:
            validate()
            self.ledger.reserve(principal, request, route['identity'], 0)
            result = evidence_projection(request, deterministic, request['model'], self.clock(), windows)
            result.update(inputTokens=0, outputTokens=0, modelCalls=0, costStatus='deterministic_no_request')
            result['analysis']['method'] = 'deterministic_source_passages'
            result['analysis']['evidenceScope'] = evidence_scope
            result = self.ledger.complete(principal, request, result, 0, key)
            with self.guard:
                self.completed += 1
            return result
        if route['kind'] == 'cloud':
            require(type(route.get('pricingExpiresAt')) in {int, float} and route['pricingExpiresAt'] > self.clock()
                    and all(type(route.get(name)) is int and route[name] >= 0
                            for name in ('inputMicrousdPerMillion', 'outputMicrousdPerMillion')),
                    'Reviewed current prices are required for paid processing.', 'CRAWLER_PRICING_UNKNOWN', 409)
        maximum = cost_for(route, request['maxInputTokens'], request['maxOutputTokens'])
        self.ledger.reserve(principal, request, route['identity'], maximum)
        with self.guard:
            self.live[(principal, request['operationId'])] = cancelled
        try:
            async with self._slot(cancelled, validate):
                def before_dispatch():
                    validate()
                    self.ledger.dispatched(principal, request['operationId'])
                    with self.guard:
                        self.model_calls += 1
                generation = asyncio.create_task(self.adapter(request, messages, cancelled, validate, before_dispatch, route))
                try:
                    answer = await asyncio.shield(generation)
                except asyncio.CancelledError:
                    # A closed HTTP consumer does not prove that model execution
                    # stopped. Retain both inference leases until the bounded
                    # physical adapter has actually retired.
                    cancelled.set()
                    try:
                        await asyncio.shield(generation)
                    except BaseException:
                        pass
                    raise
                require(answer.get('model') == request['model'], 'The response model identity changed.', 'CRAWLER_MODEL_IDENTITY_MISMATCH', 409)
                raw = answer.get('text')
                require(isinstance(raw, str) and len(raw.encode('utf-8')) <= 128 * 1024,
                        'The model output exceeds the evidence envelope.', 'CRAWLER_MODEL_OUTPUT_INVALID', 409)
                try:
                    model_output = json.loads(raw)
                except (ValueError, RecursionError):
                    raise CrawlerInferenceError('CRAWLER_MODEL_OUTPUT_INVALID', 'The model did not return valid evidence JSON.') from None
                input_tokens, output_tokens = reported_tokens(answer.get('inputTokens')), reported_tokens(answer.get('outputTokens'))
                result = evidence_projection(request, model_output, request['model'], self.clock(), windows, prior)
                actual = cost_for(route, input_tokens, output_tokens)
                result.update(inputTokens=input_tokens, outputTokens=output_tokens, modelCalls=1,
                              costStatus='local_no_cloud_charge' if route['kind'] == 'local' else
                              'unknown_charge_retained' if actual is None else 'reported_usage')
                result['analysis']['method'] = 'selected_model_source_extraction'
                result['analysis']['evidenceScope'] = evidence_scope
                result['analysis']['comparisonSources'] = len({item['contentHash'] for item in prior})
                # Revocation and cancellation fence evidence delivery/cache. The
                # reservation stays held if paid work already left the process.
                validate()
                result = self.ledger.complete(principal, request, result, actual, key)
                with self.guard:
                    self.completed += 1
                return result
        except BaseException as error:
            self.ledger.failed(principal, request['operationId'], getattr(error, 'code', 'CRAWLER_INFERENCE_INTERRUPTED'))
            raise
        finally:
            with self.guard:
                self.live.pop((principal, request['operationId']), None)

    def cancel(self, principal, operation):
        require(self.authorized(principal), 'Crawler permission is unavailable.', 'CRAWLER_PERMISSION_REVOKED', 403)
        status = self.ledger.status(principal, operation)
        with self.guard:
            event = self.live.get((principal, operation))
            if event is not None:
                event.set()
        return dict(status, cancellationRequested=True)

    def stop(self):
        self.stopping.set()
        with self.guard:
            for event in self.live.values():
                event.set()
