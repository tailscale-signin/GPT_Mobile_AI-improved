"""Shared crawler resource ownership, signed policy and checkpoint regressions."""
import concurrent.futures
import dataclasses
import hmac
import json
import tempfile
import threading
import time
import unittest
from pathlib import Path

from crawler_server.contracts import CrawlerError, WorkGrant, canonical_json, digest, grant_payload, request
from crawler_server.coordinator import Coordinator
from crawler_server.intelligence import DEFAULT_POLICY, GatewayEvidenceAdapter, deterministic_evidence, http_freshness
from crawler_server.network import CapturedResponse
from crawler_server.server import sign_grant, verify_grant
from crawler_server.store import Store


class ControlledNetwork:
    decoded_limit = 1024 * 1024
    def __init__(self, store, limit=8):
        self.store = store
        self.lock = threading.RLock()
        self.release, self.occupied = threading.Event(), threading.Event()
        self.active = self.peak = self.calls = 0
        self.limit = limit
        self.headers = {'content-type': 'text/plain'}

    def fetch(self, job, grant, generation, url, hosts, cancelled):
        attempt = self.store.reserve_request(job, grant, generation, url)
        with self.lock:
            self.active += 1
            self.calls += 1
            self.peak = max(self.peak, self.active)
            if self.active >= self.limit:
                self.occupied.set()
        try:
            while not self.release.wait(.01):
                if cancelled.is_set():
                    self.store.finish_attempt(attempt, 'cancelled')
                    raise CrawlerError('CANCELLED', 'Fixture cancelled.')
            body = ('Retained evidence from ' + url).encode()
            self.store.record_bytes(attempt, len(body), len(body))
            self.store.finish_attempt(attempt)
            return CapturedResponse(url, url, 200, dict(self.headers), body, (attempt,))
        finally:
            with self.lock:
                self.active -= 1

    def cancel(self, job):
        pass


class ControlledInference:
    def __init__(self):
        self.lock = threading.RLock()
        self.release, self.occupied = threading.Event(), threading.Event()
        self.active = self.peak = self.calls = 0
        self.operations = []

    def process(self, operation, job, grant, policy, document, query, cancelled, resume=False):
        with self.lock:
            self.active += 1
            self.peak = max(self.peak, self.active)
            self.calls += 1
            self.operations.append((operation, resume))
            if self.active == 2:
                self.occupied.set()
        try:
            while not self.release.wait(.01):
                if cancelled.is_set():
                    raise CrawlerError('CANCELLED', 'Fixture generation cancelled.')
            result = deterministic_evidence(document, query)
            result.update(operationId=operation, profileUid=policy['profileUid'], model=policy['model'], modelCalls=1)
            return result
        finally:
            with self.lock:
                self.active -= 1

    def cancel(self, job, operations=()):
        pass


class CrawlerIntelligencePipelineTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.path = Path(self.directory.name) / 'crawler.sqlite'
        self.store = Store(self.path)
        self.grant = WorkGrant('owner', 'grant', 'research-root', 'work', 'policy', 1, 200, 1_000_000,
                               time.time() + 120, intelligence=dict(DEFAULT_POLICY))
        self.network = ControlledNetwork(self.store)
        self.coordinator = Coordinator(self.store, network=self.network)

    def tearDown(self):
        self.network.release.set()
        if self.coordinator.inference:
            self.coordinator.inference.release.set()
        self.coordinator.close()
        self.store.close()
        self.directory.cleanup()

    def start(self, name, count=16, grant=None, **changes):
        return self.coordinator.start({'seeds': ['https://example.org/' + name + '/' + str(index) for index in range(count)],
                                       'idempotencyKey': name, 'sourceGoal': count, 'maxPages': count,
                                       'query': 'Retained evidence', **changes}, grant or self.grant)['jobId']

    def finished(self, job, grant=None, timeout=4):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            result = self.store.status(job, grant or self.grant)
            if result['state'] in {'completed', 'failed', 'cancelled'}:
                return result
            time.sleep(.01)
        self.fail('Crawler fixture did not finish: ' + repr(self.store.status(job, grant or self.grant)))

    def test_many_jobs_share_eight_acquisition_workers_instead_of_multiplying_pools(self):
        jobs = [self.start('job' + str(index)) for index in range(4)]
        self.assertTrue(self.network.occupied.wait(2))
        self.assertEqual(8, self.network.peak)
        self.network.release.set()
        results = [self.finished(job) for job in jobs]
        self.assertTrue(all(result['state'] == 'completed' for result in results))
        self.assertEqual(64, self.network.calls)
        self.assertLessEqual(self.network.peak, 8)
        self.assertTrue(all(result['intelligence']['modelCalls'] == 0 for result in results))

    def test_acquisition_continues_while_two_shared_inference_workers_are_busy(self):
        inference = ControlledInference()
        self.coordinator.inference = inference
        self.grant = dataclasses.replace(self.grant, intelligence=dict(DEFAULT_POLICY, profileUid='gateway', model='selected'))
        job = self.start('pipeline', 16)
        self.assertTrue(self.network.occupied.wait(2))
        self.network.release.set()
        self.assertTrue(inference.occupied.wait(2))
        deadline = time.monotonic() + 2
        while self.network.calls < 16 and time.monotonic() < deadline:
            time.sleep(.01)
        self.assertEqual(16, self.network.calls)
        self.assertEqual(2, inference.peak)
        inference.release.set()
        status = self.finished(job)
        self.assertEqual(16, status['intelligence']['modelCalls'])
        self.assertEqual(16, status['progress']['newDocuments'])
        self.assertLessEqual(inference.peak, 2)
        self.assertEqual(16, len(set(operation for operation, _ in inference.operations)))

    def test_completed_page_and_processing_checkpoint_survive_pause_and_restart(self):
        self.network.release.set()
        first = self.start('original', 1)
        self.finished(first)
        # A queued second page belongs to this same accepted job/allowance.
        with self.store.transaction() as db:
            effective = json.loads(db.execute('SELECT effective FROM jobs WHERE id=?', (first,)).fetchone()[0])
            effective['sourceGoal'] = 2
            effective['maxPages'] = 2
            db.execute("UPDATE jobs SET state='queued',effective=? WHERE id=?", (canonical_json(effective), first))
            db.execute("INSERT INTO frontier (job_id,url,depth) VALUES (?, 'https://example.org/next',0)", (first,))
        self.store.pause(first, self.grant)
        self.coordinator.close()
        self.store.close()
        self.store = Store(self.path)
        self.store.recover()
        self.network = ControlledNetwork(self.store)
        self.network.release.set()
        self.coordinator = Coordinator(self.store, network=self.network)
        self.coordinator.resume(first, self.grant)
        status = self.finished(first)
        self.assertEqual(1, self.network.calls)
        self.assertEqual(2, status['progress']['newDocuments'])
        self.assertEqual(2, status['accounting']['physicalRequests'])
        self.assertEqual(0, status['intelligence']['pendingInference'])

    def test_new_jobs_cannot_multiply_a_signed_research_page_ceiling(self):
        policy = dict(DEFAULT_POLICY, maxPages=3)
        self.grant = dataclasses.replace(self.grant, intelligence=policy)
        self.network.release.set()
        first = self.start('first', 3)
        second = self.start('second', 3)
        one, two = self.finished(first), self.finished(second)
        self.assertEqual(3, self.network.calls)
        self.assertLessEqual(one['progress']['newDocuments'] + two['progress']['newDocuments'], 3)
        self.assertIn('BUDGET_EXHAUSTED', {one['stopReason'], two['stopReason']})

    def test_parallel_body_reads_atomically_reserve_shared_byte_capacity(self):
        grant = dataclasses.replace(self.grant, max_downloaded_bytes=60)
        jobs = [self.store.start(request('start', {'seeds': ['https://example.org/' + str(i)], 'idempotencyKey': str(i)}), grant) for i in range(2)]
        attempts = [self.store.reserve_request(job, grant, 0, 'https://example.org/' + str(i)) for i, job in enumerate(jobs)]
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            values = list(pool.map(lambda attempt: self.store.reserve_response_bytes(attempt, grant, 0, 50), attempts))
        self.assertEqual(60, sum(values))
        for attempt, count in zip(attempts, values):
            self.store.release_response_bytes(attempt, count)
            self.store.finish_attempt(attempt)
        self.assertEqual(60, self.store.db.execute('SELECT downloaded FROM grants').fetchone()[0])
        self.assertEqual(0, self.store.remaining_bytes(jobs[0], grant, 0))

    def test_signed_nested_policy_rejects_modified_cloud_budget_and_retains_legacy_signatures(self):
        key = b'public fixture signing key - no access' * 2
        signed = sign_grant(self.grant, key)
        self.assertEqual(self.grant, verify_grant(signed, key))
        signed['payload']['intelligence']['cloudBudgetMicrousd'] = 1000000
        with self.assertRaises(CrawlerError):
            verify_grant(signed, key)
        legacy = dataclasses.replace(self.grant, intelligence=None)
        signed = sign_grant(legacy, key)
        self.assertNotIn('intelligence', signed['payload'])
        self.assertEqual(hmac.digest(key, canonical_json(grant_payload(legacy)).encode(), 'sha256').hex(), signed['signature'])

    def test_missing_gateway_does_not_invoke_any_replacement_profile(self):
        self.grant = dataclasses.replace(self.grant, intelligence=dict(DEFAULT_POLICY, profileUid='missing', model='selected'))
        self.network.release.set()
        job = self.start('no-gateway', 1)
        result = self.finished(job)
        self.assertEqual('CRAWLER_PROFILE_UNAVAILABLE', result['intelligence']['lastError'])
        self.assertEqual(0, result['intelligence']['modelCalls'])
        self.assertEqual(1, result['progress']['newDocuments'])

    def test_managed_acquisition_only_never_dispatches_selected_inference(self):
        inference = ControlledInference()
        self.coordinator.inference = inference
        self.grant = dataclasses.replace(self.grant, intelligence=dict(DEFAULT_POLICY,
            profileUid='configured-profile', model='configured-model', deterministicOnly=True))
        self.network.release.set()
        status = self.finished(self.start('acquisition-only', 2))
        self.assertEqual(0, inference.calls)
        self.assertEqual(0, status['intelligence']['modelComparisons'])
        self.assertEqual(2, status['progress']['newDocuments'])

    def test_reusing_fresh_raw_evidence_for_a_new_query_recomputes_processing(self):
        self.network.release.set()
        first = self.coordinator.fetch({'url': 'https://example.org/cache', 'query': 'Retained'}, self.grant)
        second = self.coordinator.fetch({'url': 'https://example.org/cache', 'query': 'unrelated missing terms'}, self.grant)
        self.assertEqual(1, self.network.calls)
        self.assertTrue(second['cache']['hit'])
        self.assertNotEqual(first['job']['jobId'], second['job']['jobId'])
        self.assertEqual('unrelated missing terms', second['job']['effectiveSettings']['query'])
        self.assertEqual(0, second['job']['accounting']['physicalRequests'])
        self.assertTrue(first['evidence']['intelligenceEvidence'][0]['claims'])
        self.assertEqual([], second['evidence']['intelligenceEvidence'][0]['claims'])

    def test_http_no_store_forces_a_new_physical_acquisition(self):
        self.network.headers['cache-control'] = 'no-store'
        self.network.release.set()
        for _ in range(2):
            value = self.coordinator.fetch({'url': 'https://example.org/no-store'}, self.grant)
            self.assertFalse(value['cache']['hit'])
            self.assertFalse(value['evidence']['chunks'][0]['document']['httpCache']['reusable'])
        self.assertEqual(2, self.network.calls)

    def test_http_freshness_and_gateway_reconciliation_preserve_no_reuse(self):
        fresh = http_freshness({'cache-control': 'max-age=120', 'age': '100'}, 1000)
        self.assertEqual(1020, fresh['freshUntil'])
        for headers in ({'cache-control': 'private'}, {'cache-control': 'no-cache'},
                        {'vary': 'Cookie'}, {'set-cookie': 'synthetic=fixture'}, {'age': 'bad'}):
            self.assertFalse(http_freshness(headers, 1000)['reusable'])
        document = {'text': 'Retained source.', 'sourceId': 'source', 'contentHash': digest('Retained source.'),
                    'resolvedUrl': 'https://example.org/source', 'httpCache': http_freshness({'cache-control': 'no-store'}, time.time())}
        policy = dict(DEFAULT_POLICY, profileUid='selected', model='model')
        answer = deterministic_evidence(document, 'Retained')
        answer.update(operationId='operation', profileUid='selected', model='model')
        calls = []
        class Adapter(GatewayEvidenceAdapter):
            def _request(self, method, path, payload, cancelled, job, **kwargs):
                calls.append((method, payload))
                return answer
        adapter = Adapter('http://127.0.0.1:17860')
        self.assertEqual(answer, adapter.process('operation', 'job', self.grant, policy, document, 'Retained', threading.Event()))
        self.assertFalse(calls[0][1]['caching'])
        self.assertEqual(0, calls[0][1]['freshnessSeconds'])
        self.assertEqual(answer, adapter.process('operation', 'job', self.grant, policy, document, 'Retained', threading.Event(), resume=True))
        self.assertEqual('GET', calls[1][0])


if __name__ == '__main__':
    unittest.main()
