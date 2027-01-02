"""Managed crawler behavior with real SQLite receipts and controlled transports."""
import contextlib
import os
from pathlib import Path
import sqlite3
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch
from urllib.parse import urlsplit

from v14.web_crawl_policy import LEVELS, SourceIndex, limits
from v14.web_intelligence import PublicReader, WebError, WebIntelligence, digest


class Reader:
    def __init__(self):
        self.calls = []
        self.before = lambda url, stop: None
        self.text = lambda url: "Read from " + url

    def read(self, url, deadline, stop):
        stop.reserve()
        self.calls.append(url)
        self.before(url, stop)
        return {"finalUrl": url, "title": "Test", "text": self.text(url), "backend": "http",
                "links": [], "complete": True, "contentType": "text/html"}


class ManagedCrawlTests(unittest.TestCase):
    def setUp(self):
        override = patch.dict(os.environ, {"GATEWAY_AUTOMATIC": "1"})
        override.start()
        self.addCleanup(override.stop)
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "gateway.sqlite3"
        self.reader = Reader()
        self.web = WebIntelligence(self.tx, self.reader)
        self.addCleanup(self.web.acquisition.shutdown)
        self.urls = ["https://page%d.example.org/" % n for n in range(10)]
        self.owner = "verified-owner"
        self.job = {"operation": "web_research", "rootRunId": "root", "operationId": "op",
                    "seeds": self.urls[:6], "options": {"level": "high", "maxDepth": 0}}

    def tx(self, operation):
        with contextlib.closing(sqlite3.connect(self.path)) as db:
            with db:
                return operation(db)

    def status(self, action="status", **more):
        return self.web.execute(self.owner, dict({"operation": "web_job_status", "rootRunId": "root", "action": action}, **more))

    def wait_state(self, expected):
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            result = self.status()
            if result["state"] == expected:
                return result
            time.sleep(.02)
        self.fail((expected, result))

    def test_policy_defaults_ceilings_and_disabled_host(self):
        with patch.dict(os.environ, {"GATEWAY_AUTOMATIC": "1"}):
            for level, bounds in LEVELS.items():
                result = limits({"level": level}, "web_research")
                self.assertTrue(result["automatic"])
                self.assertEqual(tuple(result[k] for k in ("maxSources", "maxPages", "maxPhysicalRequests",
                                                           "maxDepth", "timeSeconds")), bounds)
            self.assertFalse(limits({"automatic": False}, "web_research")["automatic"])
            self.assertEqual(limits({"level": "instant", "maxDepth": 5}, "web_research")["maxDepth"], 0)
        with patch.dict(os.environ, {"GATEWAY_AUTOMATIC": "0"}):
            self.assertFalse(limits({"automatic": True}, "web_research")["automatic"])
            with self.assertRaises(WebError):
                self.web.execute(self.owner, {"operation": "web_research", "query": "do not dispatch"})

    def test_all_six_managed_levels_carry_joint_limits_through_search_and_acquisition(self):
        levels = [('instant', 2, 4, 12, 0, 15), ('medium', 5, 10, 35, 1, 40),
                  ('high', 10, 20, 85, 1, 90), ('extra_high', 20, 50, 220, 2, 300),
                  ('pro', 40, 100, 500, 3, 900), ('ultra', 60, 100, 500, 4, 180)]
        visits = []
        def search(query, stop):
            visits.append((stop.level, stop.max_sources))
            stop.reserve()
            return [{'url': u} for u in self.urls[:3]]
        self.web.search = search
        for level, sources, pages, requests, depth, seconds in levels:
            result = self.web.execute(self.owner, {'operation': 'web_research', 'query': 'topic',
                                      'options': {'level': level}})
            self.assertEqual((level, sources), visits[-1])
            self.assertEqual((pages, requests, depth, seconds), tuple(result[k] for k in
                             ('maxPages', 'maxPhysicalRequests', 'maxDepth', 'timeSeconds')))
            self.assertEqual(min(3, sources), result['uniqueSources'])
            self.assertEqual(1 + min(3, sources), result['physicalRequests'])
            self.assertEqual(0, result['reservedCostMicrousd'])
            self.assertEqual(128 * 1024**2, result['maxBytes'])

            stats = result['benchmark']
            self.assertEqual(level, stats['level'])
            self.assertEqual(min(3, sources), stats['distinctHosts'])
            self.assertEqual(min(3, sources), stats['uniqueSources'])
            self.assertEqual(0, stats['duplicateRate'])
            self.assertTrue(0 <= stats['firstUsefulMs'] <= stats['elapsedMs'])
            self.assertEqual((0, 0, 0), tuple(stats[k] for k in ('downloadedBytes', 'retryCount', 'errors')))
            status = self.web.execute(self.owner, {'operation': 'web_job_status', 'jobId': result['jobId']})
            self.assertEqual(stats, status['benchmark'])

    def test_managed_filter_scope_attribution_and_duplicate_telemetry(self):
        def search(query, stop):
            self.assertEqual('public', query)
            return [dict(url=url, foundBy=['one', 'two'], publishedDate='2025-10-09',
                         providerRanks={'one': 4, 'two': 3}) for url in self.urls[:3]]
        self.web.search = search
        self.reader.text = lambda url: 'repeated body'
        policy = dict(queryOverride='public', includeDomains=['example.org'], excludeDomains=['page1.example.org'],
                      maxWorkers=1, maxPages=2, dateFrom='2025-10-09')
        result = self.web.execute(self.owner, dict(operation='web_research', query='private',
                                  options=dict(level='ultra', webFilters=policy)))
        self.assertEqual([self.urls[0], self.urls[2]], self.reader.calls)
        self.assertEqual((1, 2), (result['maxWorkers'], result['maxPages']))
        self.assertNotIn('webFilters', result)
        self.assertEqual(0.5, result['benchmark']['duplicateRate'])
        for row in result['results'] + result['receipts']:
            self.assertEqual(['one', 'two'], row['foundBy'])
            self.assertEqual({'one': 4, 'two': 3}, row['providerRanks'])
            self.assertEqual('2025-10-09', row['publishedDate'])

    def test_links_only_blocks_unlisted_urls_search_and_depth(self):
        options = {'level': 'ultra', 'maxDepth': 3, 'webFilters': {'allowedLinks': self.urls[:1]}}
        with self.assertRaisesRegex(WebError, 'WEB_SITE_EXCLUDED'):
            self.web.execute(self.owner, dict(operation='web_research', seeds=self.urls[1:2], options=options))
        with self.assertRaisesRegex(WebError, 'WEB_SEARCH_DISABLED'):
            self.web.execute(self.owner, dict(operation='web_research', query='private', options=options))
        self.assertFalse(self.reader.calls)
        result = self.web.execute(self.owner, dict(operation='web_research', seeds=self.urls[:1], options=options))
        self.assertEqual(0, result['maxDepth'])
        self.assertEqual(self.urls[:1], self.reader.calls)

    def test_malformed_filters_rejected_before_reading(self):
        for filters in [dict(extra=True), dict(dateFrom='2025-01-01', dateTo='2024-01-01'), dict(maxCostMicrousd=True),
                        dict(queryOverride=''), dict(safeSearch='strict'), dict(includeDomains=['bad url']),
                        dict(allowSearch=False, queryOverride='public'), dict(allowedLinks=['file:///private'])]:
            with self.assertRaisesRegex(WebError, 'INVALID_WEB_FILTERS'):
                self.web.execute(self.owner, dict(operation='web_read', url=self.urls[0], options=dict(webFilters=filters)))
        self.assertEqual([], self.reader.calls)

    def _managed_providers(self, *responses):
        import json
        from v14.web_discovery import search
        from v14.web_intelligence import tool_definitions
        names = ['fixture%d_web_search' % i for i in range(len(responses))]
        settings = patch.dict(os.environ, {
            'GATEWAY_EXCLUSIVE_READ_TOOLS': json.dumps(names), 'WEB_INTELLIGENCE_SEARXNG': ''})
        settings.start()
        self.addCleanup(settings.stop)
        tools = {n: {'function': dict(tool_definitions()['web_search']['function'], name=n)} for n in names}
        bound = patch('v14.web_discovery.catalog', return_value=(tools, dict.fromkeys(names, 'binding')))
        bound.start()
        self.addCleanup(bound.stop)
        runtime = Mock()
        runtime._execute_mcp_tool_single.side_effect = responses
        self.web.search = lambda query, stop: search(runtime, query, stop)
        return runtime._execute_mcp_tool_single

    def test_instant_counts_only_distinct_crawlable_pages_towards_coverage(self):
        first = [{'url': 'http://insecure.example.org/'}, {'url': self.urls[0] + '#section'},
                 {'url': self.urls[0] + '#other'}, {'url': 'https://other.example.org:8081/'}]
        dispatch = self._managed_providers(first, [{'url': self.urls[0]}, {'url': self.urls[1]}])
        result = self.web.execute(self.owner, dict(operation='web_research', query='subject',
                                  options={'level': 'instant'}))
        self.assertEqual(2, dispatch.call_count)
        self.assertEqual(self.urls[:2], [r['url'] for r in result['results']])
        self.assertEqual({'fixture0_web_search': 2, 'fixture1_web_search': 1}, result['receipts'][0]['providerRanks'])
        self.assertEqual({'fixture1_web_search': 2}, result['receipts'][1]['providerRanks'])

    def test_all_levels_keep_room_for_acquisition_in_tight_request_budget(self):
        dispatch = self._managed_providers(*([[{'url': self.urls[0]}]] * 40))
        for level in LEVELS:
            with self.subTest(level=level):
                result = self.web.execute(self.owner, dict(operation='web_research', query='subject',
                                          options=dict(level=level, maxPhysicalRequests=2)))
                self.assertEqual(1, result['searchRequests'])
                self.assertEqual(2, result['physicalRequests'])
                self.assertEqual(1, result['uniqueSources'])
        self.assertEqual(len(LEVELS), dispatch.call_count)
        blocked = self.web.execute(self.owner, dict(operation='web_research', query='subject',
                                   options=dict(level='ultra', maxPhysicalRequests=1)))
        self.assertEqual('partial', blocked['state'])
        self.assertEqual('PHYSICAL_BUDGET_EXHAUSTED', blocked['failures'][0]['code'])
        self.assertEqual(0, blocked['physicalRequests'])
        self.assertEqual(len(LEVELS), dispatch.call_count)

    def test_ultra_selects_distinct_hosts_before_combined_results_cutoff(self):
        a = [{'url': 'https://a.example.org/%d' % i} for i in range(80)]
        b = [{'url': 'https://b.example.org/%d' % i} for i in range(80)]
        b.append({'url': 'https://c.example.org/source'})
        dispatch = self._managed_providers(a, b, [{'url': 'https://d.example.org/'}])
        result = self.web.execute(self.owner, dict(operation='web_research', query='subject',
                                  options=dict(level='ultra', maxSources=3)))
        self.assertEqual(2, dispatch.call_count)
        self.assertEqual('https://c.example.org/source', result['receipts'][2]['url'])
        self.assertEqual({'fixture1_web_search': 81}, result['receipts'][2]['providerRanks'])

    def test_links_only_matches_phone_host_and_root_without_relaxing_paths_or_queries(self):
        options = {'level': 'ultra', 'webFilters': {'allowedLinks': ['https://PAGE0.example.org#frag']}}
        result = self.web.execute(self.owner, dict(operation='web_read', url=self.urls[0], options=options))
        self.assertEqual(1, result['uniqueSources'])
        for suffix in ('?utm_source=extra', 'another', '?x=1'):
            with self.assertRaisesRegex(WebError, 'WEB_SITE_EXCLUDED'):
                self.web.execute(self.owner, dict(operation='web_read', url=self.urls[0] + suffix, options=options))
        self.assertEqual(self.urls[:1], self.reader.calls)

    def test_last_two_transport_slots_leave_room_for_robots_and_a_complete_page(self):
        batches = []
        def get(url, limit, deadline, stop):
            stop.reserve()
            batches.append(stop.job['attemptedPages'])
            if url.endswith('/robots.txt'):
                return 404, {}, b''
            return 200, {'content-type': 'text/plain'}, b'Test document. ' * 30
        self.web.reader = PublicReader(destination=lambda url: None)
        self.web.reader._request = get
        result = self.web.execute(self.owner, dict(operation='web_research', seeds=self.urls[:2],
                                  options=dict(level='ultra', maxPhysicalRequests=2)))
        self.assertEqual([1, 1], batches)
        self.assertEqual(1, result['uniqueSources'])
        self.assertEqual(2, result['physicalRequests'])

    def test_filtered_redirects_do_not_resolve_or_fetch_excluded_destinations(self):
        for restrictions in [dict(allowedLinks=[self.urls[0]]),
                             dict(includeDomains=['example.org'], excludeDomains=['page1.example.org'])]:
            destinations, requests = [], []
            def get(url, limit, deadline, stop):
                stop.reserve()
                requests.append(url)
                if url.endswith('/robots.txt'):
                    return 404, {}, b''
                return 302, {'location': self.urls[1]}, b''
            self.web.reader = PublicReader(destination=destinations.append)
            self.web.reader._request = get
            result = self.web.execute(self.owner, dict(operation='web_read', url=self.urls[0],
                                      options=dict(level='high', webFilters=restrictions)))
            self.assertEqual('WEB_SITE_EXCLUDED', result['failures'][0]['code'])
            self.assertEqual([self.urls[0]], destinations)
            self.assertEqual([self.urls[0] + 'robots.txt', self.urls[0]], requests)
            self.assertEqual([], result['results'])

    def test_worker_ceiling_follows_smaller_page_source_request_and_client_limits(self):
        for level in LEVELS:
            for extra in (dict(maxPhysicalRequests=1), dict(maxSources=1), dict(maxPages=1),
                          dict(webFilters=dict(maxWorkers=1))):
                settings = limits(dict(level=level, maxWorkers=8, **extra), 'web_research')
                self.assertEqual(1, settings['maxWorkers'], (level, extra))

    def test_ultra_batch_respects_profile_limits_and_pro_ceilings(self):
        for level, requested, expected in [('pro', 8, 4), ('ultra', 8, 8), ('ultra', 2, 2)]:
            batches = []
            self.reader.before = lambda url, stop: batches.append(stop.job['attemptedPages'])
            request = {'operation': 'web_research', 'seeds': self.urls[:8],
                       'options': {'level': level, 'maxWorkers': requested, 'maxDepth': 1,
                                   'maxPhysicalRequests': 8, 'maxPages': 8, 'maxBytes': 4096, 'timeSeconds': 30}}
            result = self.web.execute(self.owner, request)
            self.assertEqual(expected, batches[0])
            self.assertEqual(expected, result['maxWorkers'])
            self.assertEqual(8, result['uniqueSources'])
            self.assertEqual(8, result['physicalRequests'])
            self.assertEqual(4096, result['maxBytes'])
            self.assertEqual(1, result['maxDepth'])
            self.assertEqual(30, result['timeSeconds'])
        for value in (True, 0, 9):
            with self.assertRaisesRegex(WebError, 'INVALID_BUDGET'):
                limits({'level': 'ultra', 'maxWorkers': value}, 'web_research')

    def test_standalone_search_charges_each_dispatch_even_on_failure(self):
        def search(query, stop):
            stop.reserve()
            stop.reserve()
            return [{"url": self.urls[0]}]
        self.web.search = search
        request = {"operation": "web_search", "query": "test", "options": {"maxPhysicalRequests": 2}}
        self.assertEqual(self.web.execute(self.owner, request)["physicalRequests"], 2)
        request["options"]["maxPhysicalRequests"] = 1
        with self.assertRaisesRegex(WebError, "PHYSICAL_BUDGET_EXHAUSTED") as raised:
            self.web.execute(self.owner, request)
        self.assertEqual(raised.exception.physical_requests, 1)

    def test_search_discovery_uses_actual_pages_and_skips_duplicate_candidates(self):
        calls = []
        def search(query, stop):
            calls.append((query, stop.level, stop.max_sources))
            stop.reserve()
            return [{"url": self.urls[0] + "?utm_medium=test", "engine": "a"},
                    {"url": self.urls[0] + "#fragment", "engine": "b"},
                    {"url": self.urls[1], "engine": "c"}, {"url": self.urls[2]},
                    {"url": "http://insecure.example.org/"}]
        self.web.search = search
        result = self.web.execute(self.owner, {"operation": "web_research", "query": "test",
                                              "options": {"level": "instant"}})
        self.assertEqual(calls, [("test", "instant", 2)])
        self.assertEqual(result["uniqueSources"], 2)
        self.assertEqual(result["physicalRequests"], 3)
        self.assertEqual(result["receipts"][0]["foundBy"], ["a", "b"])
        self.assertEqual(set(self.reader.calls), set(self.urls[:2]))
        self.assertEqual(result["results"][0]["text"], "Read from " + self.urls[0])
        self.web.execute(self.owner, dict(self.job, query="private topic"))
        self.assertEqual(len(calls), 1)

    def test_retries_rebind_neither_root_nor_owner(self):
        result = self.web.execute(self.owner, self.job)
        calls = len(self.reader.calls)
        self.assertEqual(self.web.execute(self.owner, self.job), result)
        for change in ({"operationId": "other"}, {"rootRunId": "other"}, {"seeds": self.urls[1:3]}):
            with self.assertRaisesRegex(WebError, "OPERATION_CONFLICT"):
                self.web.execute(self.owner, dict(self.job, **change))
        self.assertEqual(len(self.reader.calls), calls)
        with self.assertRaisesRegex(WebError, "NOT_FOUND"):
            self.web.execute("outsider", {"operation": "web_job_status", "jobId": result["jobId"]})
        self.assertEqual(self.status()["jobId"], result["jobId"])
        first = self.status("results")
        second = self.status("results", cursor=first["nextCursor"])
        self.assertNotIn("nextCursor", second)
        self.assertEqual([r["url"] for r in first["results"] + second["results"]], self.urls[:6])

    def test_cancel_and_revocation_discard_late_results(self):
        for mode in ("cancel", "revoke"):
            ready, release, revoked = threading.Event(), threading.Event(), threading.Event()
            self.reader.before = lambda url, stop: (ready.set(), release.wait(2))
            request = dict(self.job, operationId=mode, rootRunId=mode, seeds=self.urls[:1],
                           options={"background": True})
            def disconnected():
                return False
            disconnected.authorized = lambda: not revoked.is_set()
            result = self.web.execute(self.owner, request, disconnected)
            self.assertTrue(ready.wait(2))
            if mode == "cancel":
                self.status("cancel", rootRunId=mode)
            else:
                revoked.set()
            release.set()
            end = time.monotonic() + 3
            while time.monotonic() < end:
                status = self.status(rootRunId=mode)
                if status["state"] != "running":
                    break
                time.sleep(.02)
            self.assertEqual(status["state"], "cancelled" if mode == "cancel" else "interrupted")
            self.assertEqual(self.status("results", rootRunId=mode)["results"], [])
            self.assertEqual(status["jobId"], result["jobId"])

    def test_deadline_keeps_timely_pages_waiting_for_an_earlier_rank(self):
        fetch = self.web._fetch
        for level in LEVELS:
            with self.subTest(level=level):
                ready = threading.Event()

                def delayed_first(stop, url):
                    if url == self.urls[0]:
                        self.assertTrue(ready.wait(4))
                        stop.deadline = time.monotonic() - 1
                        return WebError("CANCELLED")
                    page = fetch(stop, url)
                    ready.set()
                    return page

                request = {"operation": "web_research", "seeds": self.urls[:2], "options": {"level": level}}
                with patch.object(self.web, "_fetch", delayed_first):
                    result = self.web.execute(self.owner, request)
                self.assertEqual(result["state"], "partial")
                self.assertEqual([page["url"] for page in result["results"]], self.urls[1:2])
                self.assertEqual(result["uniqueSources"], 1)
                self.assertEqual(result["physicalRequests"], 1)

    def test_cancel_ack_survives_a_restart_before_the_reader_drains(self):
        started, release = threading.Event(), threading.Event()
        self.reader.before = lambda url, stop: (started.set(), release.wait(8))
        self.job["options"].update(background=True, maxWorkers=1)
        self.web.execute(self.owner, self.job)
        self.assertTrue(started.wait(4))
        with contextlib.closing(sqlite3.connect(":memory:")) as snapshot:
            try:
                self.status("cancel")
                # Snapshot just after acknowledgement, before in-flight readers have stopped.
                self.tx(lambda db: db.backup(snapshot))
            finally:
                release.set()
                self.wait_state("cancelled")
            self.tx(lambda db: snapshot.backup(db))
        restarted = WebIntelligence(self.tx, self.reader)
        self.addCleanup(restarted.acquisition.shutdown)
        status = {"operation": "web_job_status", "rootRunId": "root"}
        self.assertEqual(restarted.execute(self.owner, self.job)["state"], "cancelled")
        self.assertEqual(restarted.execute(self.owner, dict(status, action="pause"))["state"], "cancelled")
        with self.assertRaisesRegex(WebError, "JOB_CANCELLED"):
            restarted.execute(self.owner, dict(status, action="resume"))
        self.assertEqual(restarted.execute(self.owner, status)["physicalRequests"], 1)
        self.assertEqual(self.reader.calls, self.urls[:1])

    def test_expired_root_cannot_be_reused_with_another_operation_id(self):
        for operation_id in (None, "first"):
            with self.subTest(operation_id=operation_id):
                root = "root-" + str(operation_id)
                request = {"operation": "web_read", "url": self.urls[0], "rootRunId": root,
                           "options": {"temporary": True}}
                if operation_id:
                    request["operationId"] = operation_id
                result = self.web.execute(self.owner, request)
                count = len(self.reader.calls)
                with patch("v14.web_intelligence.time.time", return_value=result["expiresAt"] / 1000 + 1):
                    with self.assertRaisesRegex(WebError, "OPERATION_EXPIRED"):
                        self.web.execute(self.owner, request)
                    with self.assertRaisesRegex(WebError, "OPERATION_CONFLICT"):
                        self.web.execute(self.owner, dict(request, operationId="other"))
                    self.assertEqual(len(self.reader.calls), count)
                    # Other users have an independent operation namespace.
                    self.assertEqual(self.web.execute("other-owner", request)["state"], "completed")

    def test_background_pause_lost_ack_and_resume(self):
        ready, release = threading.Event(), threading.Event()
        self.reader.before = lambda url, stop: (ready.set(), release.wait(2))
        self.job["options"]["background"] = True
        result = self.web.execute(self.owner, self.job)
        self.assertTrue(ready.wait(2))
        self.assertEqual(self.web.execute(self.owner, self.job)["jobId"], result["jobId"])
        self.status("pause")
        release.set()
        paused = self.wait_state("paused")
        self.assertLess(paused["attemptedPages"], 6)
        self.status("resume")
        complete = self.wait_state("completed")
        self.assertEqual(complete["attemptedPages"], 6)
        self.assertEqual(complete["physicalRequests"], 6)
        self.assertEqual(complete["deadlineMs"], paused["deadlineMs"])
        self.assertEqual(len(set(self.reader.calls)), 6)
        self.assertEqual(len(self.reader.calls), 6)

    def test_byte_and_request_reservations_shared_by_workers(self):
        self.job["options"].update(maxPhysicalRequests=2, maxBytes=64)
        def read(url, stop):
            credit = stop.reserve_bytes(64)
            stop.settle_bytes(credit, credit)
        self.reader.before = read
        result = self.web.execute(self.owner, self.job)
        self.assertEqual(result["physicalRequests"], 2)
        self.assertEqual(result["downloadedBytes"], 64)
        self.assertEqual(result["reservedBytes"], 0)
        self.assertEqual(result["state"], "partial")
        self.assertEqual(result["uniqueSources"], 1)
        self.status("resume")
        self.assertEqual(self.status()["physicalRequests"], 2)
        self.assertEqual(len(self.reader.calls), 2)

    def test_offset_units_and_dedup_across_entire_job(self):
        self.reader.text = lambda url: "A🦊B"
        result = self.web.execute(self.owner, self.job)
        self.assertEqual(result["uniqueSources"], 1)
        ident = result["results"][0]["sourceId"]
        self.assertEqual(result["results"][-1]["duplicateOf"], ident)
        quote = self.web.execute(self.owner, {"operation": "web_verify", "evidenceId": ident,
                                              "start": 1, "end": 2, "quote": "🦊"})
        self.assertTrue(quote["exactMatch"])
        self.assertEqual((quote["startUtf16"], quote["endUtf16"]), (1, 3))
        index = SourceIndex()
        for i in range(30):
            text = ("content in paragraph about item " + str(i) + " ") * 50
            index.classify({"evidenceId": str(i), "contentHash": digest(text), "text": text})
        near = index.classify({"evidenceId": "near", "contentHash": digest(text + "!"), "text": text + "!"})
        self.assertEqual(near, {"nearDuplicateOf": "29"})
        self.assertEqual(len(index.groups), 30)

    def test_worker_is_used_on_captured_bytes_only_and_falls_back(self):
        reader = PublicReader(destination=lambda url: (urlsplit(url), "8.8.8.8"))
        reader._policy = lambda *args: None
        body = b"<main>fallback</main>"
        seen = []
        def get(url, limit, deadline, stop):
            stop.reserve()
            seen.append(url)
            return 200, {"content-type": "text/html"}, body
        reader._request = get
        self.web.reader = reader
        reply = dict(backend="docker.trafilatura", imageId="sha256:" + "a" * 64, engines=["trafilatura"],
                     text="read by docker", links=[], title="Title", partial=False)
        with patch("v14.crawler_worker.extract", return_value=reply) as worker:
            result = self.web.execute(self.owner, {"operation": "web_read", "url": self.urls[0]})
            self.assertEqual(worker.call_args.args[0], body)
            self.assertEqual(result["receipts"][0]["backend"], reply["backend"])
            self.assertEqual(result["results"][0]["contentHash"], digest(reply["text"]))
            worker.return_value = None
            fallback = self.web.execute(self.owner, {"operation": "web_read", "url": self.urls[1]})
            self.assertEqual(fallback["results"][0]["text"], "fallback")
            self.web.execute(self.owner, {"operation": "web_read", "url": self.urls[2],
                                          "options": {"automatic": False}})
            self.assertEqual(worker.call_count, 2)
        self.assertEqual(len(seen), 3)


if __name__ == "__main__":
    unittest.main()

class ManagedLifetimeTests(unittest.TestCase):
    def test_temporary_expiry_and_replay_guard(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "capture.sqlite"
            def tx(op):
                with contextlib.closing(sqlite3.connect(path)) as db:
                    with db:
                        return op(db)
            reader = Reader()
            web = WebIntelligence(tx, reader)
            self.addCleanup(web.acquisition.shutdown)
            request = {"operation": "web_read", "url": "https://example.org/", "operationId": "once",
                       "options": {"temporary": True}}
            result = web.execute("owner", request)
            self.assertEqual(result["expiresAt"] - result["createdAt"], 3600000)
            self.assertFalse(result["allowCache"])
            self.assertEqual(web.execute("owner", request)["jobId"], result["jobId"])
            with patch("v14.web_intelligence.time.time", return_value=result["expiresAt"] / 1000 + 1):
                with self.assertRaisesRegex(WebError, "NOT_FOUND"):
                    web.load("owner", result["evidenceIds"][0], "evidence")
                with self.assertRaisesRegex(WebError, "OPERATION_EXPIRED"):
                    web.execute("owner", request)
            self.assertEqual(len(reader.calls), 1)

    def test_structured_receipt_reuses_local_model_output(self):
        with tempfile.TemporaryDirectory() as folder, contextlib.closing(
                sqlite3.connect(Path(folder) / "job.sqlite", check_same_thread=False)) as db:
            reader = Reader()
            web = WebIntelligence(lambda op: op(db), reader)
            self.addCleanup(web.acquisition.shutdown)
            request = {"operation": "web_extract", "url": "https://example.org/", "operationId": "fields", "fields": ["title"]}
            with patch("v14.web_local_adapters.extract_fields", return_value={"structured": {"title": "Read"}}) as extract:
                for _ in range(2):
                    result = web.execute("owner", request)
                    self.assertEqual(result["results"][0]["structured"]["title"], "Read")
                extract.assert_called_once()
