"""Durable job controllers sharing eight acquisition and two inference workers."""
from __future__ import annotations

import concurrent.futures
import threading
import uuid
import json

from .contracts import CrawlerError, request
from .extraction import Extractor, PINS
from .network import NetworkBoundary
from .store import TERMINAL
from .intelligence import deterministic_evidence


class Coordinator:
    def __init__(self, store, network=None, extractor=None, inference=None):
        self.store = store
        self.network = network or NetworkBoundary(store)
        self.extractor = extractor or Extractor()
        self.inference = inference
        self.background = concurrent.futures.ThreadPoolExecutor(max_workers=4, thread_name_prefix="crawler-job")
        self.interactive = concurrent.futures.ThreadPoolExecutor(max_workers=2, thread_name_prefix="crawler-fetch")
        self.acquisition = concurrent.futures.ThreadPoolExecutor(max_workers=8, thread_name_prefix='crawler-acquisition')
        self.inference_workers = concurrent.futures.ThreadPoolExecutor(max_workers=2, thread_name_prefix='crawler-inference')
        self.lock = threading.RLock()
        self.running = {}

    def start(self, arguments, grant):
        accepted = request("start", arguments)
        job = self.store.start(accepted, grant)
        with self.lock:
            status = self.store.status(job, grant)
            if job not in self.running and status["state"] not in TERMINAL | {'paused'}:
                require_capacity = len(self.running) < 32
                if not require_capacity:
                    raise CrawlerError('QUEUE_FULL', 'The shared crawler job queue is full.')
                cancelled = threading.Event()
                # Publish the owner before launching; completion cannot race registration.
                self.running[job] = (cancelled, None, grant)
                future = self.background.submit(self._run, job, grant, cancelled)
                self.running[job] = (cancelled, future, grant)
                future.add_done_callback(lambda _: self._finished(job, cancelled))
        return self.store.status(job, grant)

    def _finished(self, job, cancelled):
        with self.lock:
            if self.running.get(job, (None,))[0] is cancelled:
                self.running.pop(job, None)

    def fetch(self, arguments, grant, cancelled=None, on_job=lambda job: None, measure=None):
        accepted = request("fetch", arguments)
        new_job = request("start", {"seeds": [accepted["url"]], "idempotencyKey": uuid.uuid4().hex,
                                    "sourceGoal": 1, "maxPages": 1, "maxDepth": 0, "mode": accepted["mode"],
                                    "deadlineMs": accepted["deadlineMs"], "outputTokens": accepted["outputTokens"],
                                    "outputBytes": accepted["outputBytes"], "format": accepted["format"]})
        if accepted.get('query'):
            new_job['query'] = accepted['query']
        policy = grant.intelligence or {}
        cached = None if accepted.get("refresh", False) or policy.get('caching') is False else self.store.cached_fetch(
            accepted["url"], accepted["mode"], grant, dict(PINS, utf8="1", pdftotext="system"))
        job = self.store.start(new_job, grant)
        if cached:
            try:
                self.store.reuse_cached_fetch(job, grant, cached['jobId'], accepted['url'])
            except CrawlerError as error:
                if error.code not in {'CACHE_STALE', 'RESULTS_EXPIRED'}:
                    raise
                cached = None
        cancelled = cancelled or threading.Event()
        on_job(job)
        with self.lock:
            self.running[job] = (cancelled, None, grant)
            future = self.interactive.submit(self._run, job, grant, cancelled)
            self.running[job] = (cancelled, future, grant)
            future.add_done_callback(lambda _: self._finished(job, cancelled))
        try:
            future.result(timeout=accepted["deadlineMs"] / 1000)
        except concurrent.futures.TimeoutError:
            # fetch never escapes its deadline as an invisible background crawl.
            self.store.cancel(job, grant)
            cancelled.set()
            self.network.cancel(job)
            raise CrawlerError("NETWORK_TIMEOUT", "Synchronous read deadline reached; retained job can be inspected but will not continue.", {"jobId": job}) from None
        if cancelled.is_set():
            self.store.cancel(job, grant)
            raise CrawlerError("CANCELLED", "Synchronous read cancelled; retained evidence remains inspectable.", {"jobId": job})
        status = self.store.status(job, grant)
        if not status["resultsAvailable"]:
            raise CrawlerError(status["stopReason"] or "PARSE_FAILED", "No readable evidence was acquired. Inspect component readiness and the source access condition.", {"jobId": job})
        try:
            cache = {"hit": cached is not None, **(cached or {})}
            return {"job": status, "cache": cache, "evidence": self.store.results(job, grant, accepted["format"], accepted["outputTokens"], accepted["outputBytes"],
                    measure=(lambda evidence: measure({"job": status, "cache": cache, "evidence": evidence})) if measure else None)}
        except CrawlerError as failure:
            failure.details["jobId"] = job
            raise

    def _acquire(self, claim, grant, settings, cancelled):
        try:
            response = self.network.fetch(claim['job_id'], grant, claim['generation'], claim['url'], settings['scope']['allowedHosts'], cancelled)
            document, links = self.extractor.extract(response, grant.scope, cancelled)
            query = settings.get('query', '').casefold().split()
            if query:
                links = sorted(links, key=lambda url: (-sum(term in url.casefold() for term in query), url))
            self.store.publish(claim, grant, document, response.body, links)
            return document, response.truncated
        except BaseException as error:
            self.store.fail_claim(claim, getattr(error, 'code', 'INTERNAL_ERROR'))
            raise

    def _analyse(self, job, grant, document, settings, cancelled):
        record = self.store.begin_intelligence(job, grant, document['documentRevision'])
        if record['state'] == 'completed':
            return json.loads(record['result'])
        policy = settings.get('intelligence')
        try:
            if not policy or policy.get('deterministicOnly') or not policy.get('profileUid') or not policy.get('model'):
                result = deterministic_evidence(document, settings.get('query', ''), (policy or {}).get('verification', True))
            else:
                if self.inference is None:
                    raise CrawlerError('CRAWLER_PROFILE_UNAVAILABLE', 'The configured Gateway inference connection is unavailable.', {'dispatchState': 'not_dispatched'})
                resume = record['state'] in {'dispatched', 'uncertain'}
                if not resume:
                    self.store.intelligence_dispatched(record, grant)
                result = self.inference.process(record['operation_id'], job, grant, policy, document,
                                                settings.get('query', ''), cancelled, resume=resume)
            self.store.intelligence_complete(record, grant, result)
            return result
        except CrawlerError as error:
            self.store.intelligence_failed(record, error)
            raise

    def _run(self, job, grant, cancelled):
        reason, accepting = 'frontier_exhausted', True
        acquiring, processing = {}, {}
        pending = self.store.intelligence_pending(job, grant)
        status = self.store.status(job, grant)
        settings = status['effectiveSettings']
        policy = settings.get('intelligence') or {}
        width = min(settings.get('acquisitionWorkers', 8), 2 if policy.get('strategy') == 'fast' else 8)
        current_width, successful = width, 0
        while not cancelled.is_set():
            status = self.store.status(job, grant)
            if status['state'] in TERMINAL | {'paused'}:
                break
            if policy.get('adaptiveEarlyStopping', True) and not status['intelligence']['conflictingComparisons'] and not status['progress']['failedUrls'] and not status['progress']['partialOrUnknownNewDocuments'] and status['progress']['readableNewDocuments'] >= settings['sourceGoal']:
                reason, accepting = 'source_goal', False
            while pending and len(processing) < policy.get('inferenceSlots', 2):
                document = pending.pop(0)
                future = self.inference_workers.submit(self._analyse, job, grant, document, settings, cancelled)
                processing[future] = document['documentRevision']
            while accepting and len(acquiring) < current_width and len(pending) < 16:
                try:
                    claim = self.store.claim(job, grant, lease_seconds=max(1, grant.expires_at - self.store.clock()))
                    if claim is None:
                        break
                    acquiring[self.acquisition.submit(self._acquire, claim, grant, settings, cancelled)] = claim
                except CrawlerError as error:
                    reason, accepting = error.code, False
                    break
            futures = list(acquiring) + list(processing)
            if not futures:
                if not pending:
                    break
                continue
            done, _ = concurrent.futures.wait(futures, timeout=.1, return_when=concurrent.futures.FIRST_COMPLETED)
            for future in done:
                acquisition = future in acquiring
                acquiring.pop(future, None)
                processing.pop(future, None)
                try:
                    result = future.result()
                    if acquisition:
                        document, truncated = result
                        pending.append(document)
                        successful += 1
                        if successful >= 3:
                            current_width, successful = min(width, current_width + 1), 0
                        if truncated:
                            reason, accepting = 'download_or_extraction_limit', False
                except CrawlerError as error:
                    reason = error.code
                    if acquisition:
                        current_width, successful = max(1, current_width // 2), 0
                    if error.code in {'BUDGET_EXHAUSTED', 'CANCELLED', 'ACCOUNTING_UNAVAILABLE', 'STORAGE_FULL',
                                      'CRAWLER_BUDGET_EXHAUSTED', 'CRAWLER_PERMISSION_REVOKED', 'INFERENCE_OUTCOME_UNKNOWN'}:
                        accepting = False
                except Exception:
                    reason, accepting = 'INTERNAL_ERROR', False
            if self.store.status(job, grant)['accounting']['unreconciledRequests']:
                reason, accepting = 'ACCOUNTING_UNAVAILABLE', False
        # Acquired workers retain ownership until their physical requests retire.
        # Pause/cancel already fenced source publication in the durable store.
        for future in list(acquiring) + list(processing):
            try:
                future.result()
            except Exception:
                pass
        status = self.store.status(job, grant)
        if status['state'] not in TERMINAL | {'paused'}:
            self.store.finish(job, grant, reason)

    def cancel(self, job, grant):
        # Fence publication durably before signalling running workers.
        status = self.store.cancel(job, grant)
        with self.lock:
            active = self.running.get(job)
            if active:
                active[0].set()
        self.network.cancel(job)
        if self.inference:
            self.inference.cancel(job, self._operations(job))
        return status

    def _operations(self, job):
        with self.store.lock:
            return [row[0] for row in self.store.db.execute("SELECT operation_id FROM intelligence_processing WHERE job_id=? AND state='dispatched'", (job,))]

    def pause(self, job, grant):
        status = self.store.pause(job, grant)
        with self.lock:
            active = self.running.get(job)
            if active:
                active[0].set()
        self.network.cancel(job)
        if self.inference:
            self.inference.cancel(job, self._operations(job))
        return status

    def resume(self, job, grant):
        with self.lock:
            if job in self.running:
                raise CrawlerError('JOB_BUSY', 'The paused physical workers have not retired yet.')
            self.store.resume(job, grant)
            cancelled = threading.Event()
            self.running[job] = (cancelled, None, grant)
            future = self.background.submit(self._run, job, grant, cancelled)
            self.running[job] = (cancelled, future, grant)
            future.add_done_callback(lambda _: self._finished(job, cancelled))
        return self.store.status(job, grant)

    def intelligence_health(self):
        return {'schemaVersion': 1, 'protocol': 'crawler-intelligence-v1', 'strategy': 'adaptive',
                'acquisitionWorkers': 8, 'inferenceSlots': 2, 'maxPages': 100,
                'gatewayConfigured': self.inference is not None, 'automaticCloudFallback': False,
                'verificationMethod': 'exact_source_passage', 'claimTruthVerified': False,
                'persistentProcessingCheckpoints': True}

    def close(self):
        with self.lock:
            active = list(self.running.items())
        for job, (cancelled, _, grant) in active:
            self.pause(job, grant)
        self.background.shutdown(wait=True, cancel_futures=True)
        self.interactive.shutdown(wait=True, cancel_futures=True)
        self.acquisition.shutdown(wait=True, cancel_futures=True)
        self.inference_workers.shutdown(wait=True, cancel_futures=True)
