"""Managed crawler behavior with real SQLite receipts and controlled transports."""
import contextlib
import os
from pathlib import Path
import sqlite3
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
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
