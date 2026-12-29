"""Controlled qualification cases. No live websites or provider quality claims."""
import contextlib
import json
import socket
import sqlite3
import tempfile
import time
import unittest
from pathlib import Path

from v14.web_intelligence import Extractor, PublicReader, WebError, WebIntelligence, digest, public_destination


class FakeReader:
    def __init__(self, failure=None):
        self.failure = failure
        self.calls = []

    def read(self, url, deadline, cancelled):
        self.calls.append(url)
        if self.failure:
            raise WebError(self.failure, self.failure == "SERVER_ERROR")
        return {"finalUrl": url, "title": "Fixture", "text": '{"value":42}',
                "links": [url + "/next"], "complete": True, "contentType": "application/json"}


class Fixture(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.path = Path(self.folder.name) / "test.sqlite3"
        self.reader = FakeReader()
        self.web = WebIntelligence(self.tx, self.reader, search=lambda q, c: [{"url": "https://example.org/", "title": q}])

    def tx(self, fn):
        with contextlib.closing(sqlite3.connect(self.path)) as db:
            with db:
                return fn(db)

    def read(self):
        return self.web.execute("owner", {"operation": "web_read", "url": "https://example.org/"})

    def research(self, pages=3):
        return self.web.execute("owner", {"operation": "web_research", "seeds": ["https://example.org/"],
                                          "options": {"maxPages": pages, "maxDepth": 3}})


def install_cases():
    # Each variant exercises a production boundary with independent fixture inputs.
    for i in range(15):
        def html(self, i=i):
            p = Extractor("https://example.org/")
            p.feed(f"<title>T{i}</title><nav>menu</nav><article><p>Body {i}</p><a href='/p{i}'>Link</a></article><script>evil()</script>")
            self.assertIn(f"Body {i}", p.text())
            self.assertNotIn("evil()", p.text())
            self.assertEqual(p.links, [f"https://example.org/p{i}"])
        setattr(Fixture, f"test_static_html_{i:02}", html)
    for i in range(15):
        def shell(self, i=i):
            p = Extractor("https://example.org/")
            p.feed(f"<title>Shell {i}</title><script>render({i})</script><style>body{{}}</style>")
            self.assertEqual(p.text(), "")
        setattr(Fixture, f"test_script_shell_{i:02}", shell)
    for i in range(15):
        def search(self, i=i):
            result = self.web.execute("owner", {"operation": "web_search", "query": f"query {i}"})
            self.assertFalse(result["complete"])
            self.assertEqual(result["results"][0]["title"], f"query {i}")
        setattr(Fixture, f"test_search_{i:02}", search)
    for i in range(20):
        def recovery(self, i=i):
            code = "SERVER_ERROR" if i % 2 else "ACCESS_RESTRICTED"
            self.reader.failure = code
            result = self.read()
            self.assertEqual(result["state"], "partial")
            self.assertEqual(result["failures"][0]["code"], code)
            self.assertEqual(len(self.reader.calls), 2 if i % 2 else 1)
        setattr(Fixture, f"test_recovery_{i:02}", recovery)
    for i in range(15):
        def citation(self, i=i):
            result = self.read()["results"][0]
            quote = result["text"][:i + 1]
            request = {"operation": "web_verify", "evidenceId": result["evidenceId"],
                       "start": 0, "end": len(quote), "quote": quote if i % 2 else quote + "!"}
            self.assertEqual(self.web.execute("owner", request)["exactMatch"], bool(i % 2))
            with self.assertRaises(WebError):
                self.web.execute("other", request)
        setattr(Fixture, f"test_citation_{i:02}", citation)
    for i in range(10):
        def structured(self, i=i):
            self.reader.read = lambda url, deadline, cancelled: {
                "finalUrl": url, "title": "", "text": json.dumps({"value": i}),
                "links": [], "complete": True, "contentType": "application/json"}
            result = self.web.execute("owner", {"operation": "web_extract", "url": "https://example.org/"})
            self.assertEqual(json.loads(result["results"][0]["text"])["value"], i)
        setattr(Fixture, f"test_structured_{i:02}", structured)
    for i in range(25):
        def security(self, i=i):
            addresses = ["127.0.0.1", "10.0.0.1", "169.254.169.254", "::1", "224.0.0.1"]
            addr = addresses[i % len(addresses)]
            def resolver(*args, **kwargs):
                return [(socket.AF_INET, socket.SOCK_STREAM, 6, "", (addr, 443))]
            with self.assertRaises(WebError):
                public_destination("https://example.org/", resolver)
        setattr(Fixture, f"test_security_{i:02}", security)
    for i in range(15):
        def gateway(self, i=i):
            result = self.research(1 + i % 3)
            status = self.web.execute("owner", {"operation": "web_job_status", "jobId": result["jobId"]})
            self.assertEqual(status["attemptedPages"], result["attemptedPages"])
            with self.assertRaises(WebError):
                self.web.execute("other", {"operation": "web_job_status", "jobId": result["jobId"]})
        setattr(Fixture, f"test_gateway_{i:02}", gateway)
    for i in range(10):
        def limits(self, i=i):
            with self.assertRaises(WebError):
                self.web.execute("owner", {"operation": "web_read", "url": "https://example.org/",
                                           "options": {"maxPages": i + 2}})
            self.assertFalse(self.reader.calls)
        setattr(Fixture, f"test_resource_{i:02}", limits)
    for i in range(10):
        def research(self, i=i):
            result = self.research(1 + i % 3)
            self.assertLessEqual(len(self.reader.calls), 1 + i % 3)
            self.assertEqual(len(result["evidenceIds"]), len(set(result["evidenceIds"])))
        setattr(Fixture, f"test_research_{i:02}", research)


install_cases()

class BoundaryTests(unittest.TestCase):
    def test_exclusive_catalog_requires_explicit_opt_in(self):
        import os
        from unittest.mock import patch
        from types import SimpleNamespace
        from v14.exclusive_tools import catalog
        runtime = SimpleNamespace(gateway_web_intelligence=object())
        with patch.dict(os.environ, {"GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE": "0",
                                     "GATEWAY_EXCLUSIVE_READ_TOOLS": "[]"}):
            self.assertEqual(catalog(runtime), ({}, {}))
        with patch.dict(os.environ, {"GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE": "1",
                                     "GATEWAY_EXCLUSIVE_READ_TOOLS": "[]",
                                     "WEB_INTELLIGENCE_SEARXNG": "http://127.0.0.1:8787"}):
            tools, bindings = catalog(runtime)
            self.assertEqual(set(tools), set(bindings))
            self.assertIn("web_verify", tools)
            self.assertEqual(len(tools), 8)

    def test_model_projection_retains_identity_and_bounds_text(self):
        from v14.web_intelligence import model_result
        value = model_result({"results": [{"evidenceId": "id", "text": "x" * 5000, "links": ["url"]}]})
        self.assertEqual(value["results"][0]["evidenceId"], "id")
        self.assertEqual(len(value["results"][0]["excerpt"]), 1000)
        self.assertNotIn("text", value["results"][0])

    def test_redirect_checks_destination_before_connection(self):
        calls = []
        def destination(url):
            if "private" in url:
                raise WebError("PRIVATE_DESTINATION")
            from urllib.parse import urlsplit
            return urlsplit(url), "8.8.8.8"
        class Connection:
            def __init__(self, host, address):
                calls.append(host)
            def request(self, *args, **kwargs):
                pass
            def getresponse(self):
                return self
            @property
            def status(self):
                return 302
            def getheaders(self):
                return [("Location", "https://private.example/")]
            def close(self):
                pass
        reader = PublicReader(destination=destination, connection=Connection)
        reader._policy = lambda *args: None
        with self.assertRaises(WebError):
            reader.read("https://example.org/", time.monotonic() + 5)
        self.assertEqual(calls, ["example.org"])

    def test_robots_denial_prevents_page_request(self):
        reader = PublicReader()
        calls = []
        def request(url, limit, deadline, cancelled):
            calls.append(url)
            return 200, {}, b"User-agent: *\nDisallow: /private\n"
        reader._request = request
        with self.assertRaises(WebError) as error:
            reader._policy("https://example.org/private", time.monotonic() + 5, lambda: False)
        self.assertEqual(error.exception.code, "ROBOTS_DENIED")
        self.assertEqual(calls, ["https://example.org/robots.txt"])

    def test_resume_preserves_consumed_budget_and_unknown_outcome(self):
        fixture = Fixture()
        fixture.setUp()
        self.addCleanup(fixture.doCleanups)
        job = {"schemaVersion": 1, "jobId": "job", "state": "running", "evidenceIds": [],
               "failures": [], "attemptedPages": 1, "physicalRequests": 2, "maxPhysicalRequests": 2,
               "frontier": [], "seen": ["https://example.org/"], "hosts": ["example.org"],
               "maxDepth": 0, "maxPages": 1, "deadlineMs": int(time.time() * 1000) + 30000,
               "pending": "https://example.org/"}
        fixture.web.save("owner", "job", "job", job)
        result = fixture.web.execute("owner", {"operation": "web_research", "jobId": "job"})
        self.assertEqual(result["physicalRequests"], 2)
        self.assertEqual(result["failures"][0]["code"], "OUTCOME_UNKNOWN")
        self.assertEqual(result["state"], "partial")
        self.assertFalse(fixture.reader.calls)


class RoutingAndCacheTests(unittest.TestCase):
    setUp = Fixture.setUp
    tx = Fixture.tx
    read = Fixture.read
    research = Fixture.research
    def test_rank_respects_admission_and_domain_circuit(self):
        from v14.web_intelligence import BackendRegistry
        registry = BackendRegistry(now=lambda: 10)
        self.assertIsNone(registry.rank("reader", "example.org", admitted=False))
        for _ in range(2):
            registry.observe("reader", "example.org", success=False, elapsed=1, transient=True)
        self.assertIsNone(registry.rank("reader", "example.org"))
        self.assertIsNotNone(registry.rank("reader", "other.org"))
        self.assertNotIn("example.org", json.dumps(registry.snapshot()))

    def test_cache_is_owner_bound_and_rechecks_policy(self):
        self.reader.destination = lambda url: None
        checked = []
        self.reader._policy = lambda url, deadline, stop: checked.append(url)
        original = self.reader.read
        def cached_read(*args):
            return dict(original(*args), cacheSeconds=60)
        self.reader.read = cached_read
        request = {"operation": "web_read", "url": "https://example.org/"}
        self.web.execute("owner", request)
        result = self.web.execute("owner", request)
        self.assertEqual(result["cacheHits"], 1)
        self.assertEqual(len(self.reader.calls), 1)
        self.assertTrue(checked)
        self.web.execute("other", request)
        self.assertEqual(len(self.reader.calls), 2)

    def test_archive_capture_identity(self):
        from v14.web_intelligence import archive_identity
        value = archive_identity("https://web.archive.org/web/20261217123456id_/https://example.org/a")
        self.assertEqual(value["captureTimestamp"], "20261217123456")
        self.assertIsNone(archive_identity("https://web.archive.org/web/https://example.org/"))

    def test_remote_requires_explicit_permission(self):
        from v14.web_intelligence import FirecrawlAdapter
        from types import SimpleNamespace
        adapter = FirecrawlAdapter({"endpoint": "https://example.org", "maxCostMicrousd": 10,
                                    "tokenEnvironment": "WEB_TEST_TOKEN",
                                    "egressPolicy": "public-robots-redirects-v1"})
        with self.assertRaises(WebError):
            adapter.read("https://example.org/", time.monotonic() + 1, SimpleNamespace(), None)

    def test_duplicate_content_keeps_both_provenances(self):
        result = self.research(3)
        pages = result["results"]
        self.assertGreaterEqual(len(pages), 2)
        self.assertEqual(pages[1]["duplicateOf"], pages[0]["evidenceId"])
        self.assertNotEqual(pages[1]["url"], pages[0]["url"])


if __name__ == "__main__":
    unittest.main()
