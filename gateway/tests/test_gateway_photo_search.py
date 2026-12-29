"""Controlled photo search transport and permission tests. No live provider calls."""
import base64
import io
import json
import os
import time
import unittest
from types import SimpleNamespace
from unittest.mock import patch
from urllib.parse import urlsplit
from uuid import uuid4

import httpx
from fastapi import FastAPI
from fastapi.testclient import TestClient

from v14 import photo_search as photos
from v14.web_crawl_policy import WebError
from v14.web_intelligence import tool_definitions
from v14.web_intelligence_routes import install_web_intelligence


ENGINE_HOSTS = {
    "brave.images": "imgs.search.brave.com",
    "google images": "encrypted-tbn0.gstatic.com",
    "bing images": "tse1.mm.bing.net",
    "duckduckgo images": "external-content.duckduckgo.com",
    "google cse images": "encrypted-tbn1.gstatic.com",
    "qwant images": "s1.qwant.com",
}
LOCAL = "http://127.0.0.1:8787"
PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/w8AAgMBApW1X9sAAAAASUVORK5CYII=")


def payload(engine="brave.images", **extra):
    return {"operation": "photo_search", "operationId": str(uuid4()), "schemaVersion": 1,
            "engine": engine, "query": "Toronto skyline", **extra}


def row(engine, n=0):
    return {"engine": engine, "url": f"https://publisher.example/view/{n}", "title": "<b>Skyline</b>",
            "thumbnail_src": f"https://{ENGINE_HOSTS[engine]}/images/{n}",
            "img_src": "https://publisher.example/original.jpg"}


def registry(**changes):
    return {"engines": [dict({"name": name, "enabled": True, "categories": ["images"],
                              "safesearch": True}, **changes) for name in ENGINE_HOSTS]}


def never():
    return False


class PhotoSearchTests(unittest.TestCase):
    def setUp(self):
        self.enter_env = patch.dict(os.environ, {
            "WEB_INTELLIGENCE_SEARXNG": LOCAL, "GATEWAY_AUTOMATIC": "1",
            "GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE": "1", "WEB_INTELLIGENCE_SEARCH_LIMITS": "{}",
            "GATEWAY_EXCLUSIVE_READ_TOOLS": "[]",
        })
        self.enter_env.start()
        self.addCleanup(self.enter_env.stop)

    def test_all_six_single_engine_strict_and_thumbnail_only(self):
        self.assertEqual(set(ENGINE_HOSTS), set(photos.HOSTS))
        for engine, host in ENGINE_HOSTS.items():
            with self.subTest(engine=engine), patch.object(photos, "_json", side_effect=[
                    registry(), {"results": [row(engine), row(engine)]}]) as local, \
                    patch.object(photos, "public_destination") as destination, \
                    patch.object(photos, "_PinnedHTTPS") as factory:
                destination.return_value = (urlsplit(row(engine)["thumbnail_src"]), "8.8.8.8")
                response = factory.return_value.getresponse.return_value
                response.status = 200
                response.getheader.side_effect = {"Content-Type": "image/png"}.get
                response.read1.side_effect = io.BytesIO(PNG).read
                data = photos.execute(payload(engine), never)
                self.assertEqual(local.call_count, 2)
                self.assertEqual(local.call_args.args[0], LOCAL + "/search")
                self.assertEqual(local.call_args.args[3], {
                    "q": "Toronto skyline", "engines": engine, "format": "json", "safesearch": "2"})
                destination.assert_called_once_with(row(engine)["thumbnail_src"])
                factory.assert_called_once_with(host, "8.8.8.8")
                factory.return_value.close.assert_called_once()
                self.assertEqual(data["engine"], engine)
                self.assertEqual(len(data["results"]), 1)
                self.assertEqual(data["results"][0]["title"], "Skyline")
                self.assertEqual(base64.b64decode(data["results"][0]["preview"]), PNG)
                self.assertNotIn("original.jpg", json.dumps(data))

    def test_engine_outage_is_not_an_empty_search_or_an_automatic_retry(self):
        engine = "qwant images"
        unavailable = [[engine, "private provider response"]]
        with patch.object(photos, "_json", side_effect=[
                registry(), {"results": [], "unresponsive_engines": unavailable}]) as local:
            with self.assertRaises(WebError) as caught:
                photos.execute(payload(engine), never)
            self.assertEqual(caught.exception.code, "PHOTO_ENGINE_UNAVAILABLE")
            self.assertFalse(caught.exception.retryable)
            self.assertNotIn("private", str(caught.exception))
            self.assertEqual(local.call_count, 2)
        for errors in ([], [["bing images", "timeout"]], [None, [], [engine]], None):
            with self.subTest(errors=errors), patch.object(photos, "_json", side_effect=[
                    registry(), {"results": [], "unresponsive_engines": errors}]):
                self.assertEqual(photos.execute(payload(engine), never)["results"], [])
        with patch.object(photos, "_json", side_effect=[
                registry(), {"results": [row(engine)], "unresponsive_engines": unavailable}]), \
                patch.object(photos, "_preview", return_value=base64.b64encode(PNG).decode()):
            self.assertEqual(len(photos.execute(payload(engine), never)["results"]), 1)

    def test_refusal_stops_thumbnail_requests_and_preserves_completed_previews(self):
        engine = "bing images"
        rows = [row(engine, i) for i in range(4)]
        for status, headers in [(403, {}), (429, {}), (503, {}), (200, {"cf-mitigated": "challenge"})]:
            with self.subTest(status=status), patch.object(photos, "_json", side_effect=[
                    registry(), {"results": rows}]), patch.object(photos, "public_destination") as destination, \
                    patch.object(photos, "_PinnedHTTPS") as factory:
                destination.return_value = (urlsplit(rows[0]["thumbnail_src"]), "8.8.8.8")
                response = factory.return_value.getresponse.return_value
                response.status = status
                response.getheader.side_effect = headers.get
                with self.assertRaises(WebError) as caught:
                    photos.execute(payload(engine), never)
                self.assertEqual(caught.exception.code, "PHOTO_ENGINE_UNAVAILABLE")
                self.assertFalse(caught.exception.retryable)
                destination.assert_called_once_with(rows[0]["thumbnail_src"])
                factory.return_value.close.assert_called_once()
                response.read1.assert_not_called()

        preview = base64.b64encode(PNG).decode()
        with patch.object(photos, "_json", side_effect=[registry(), {"results": rows}]), \
                patch.object(photos, "_preview", side_effect=[preview, WebError("PHOTO_ENGINE_UNAVAILABLE")]) as fetch:
            result = photos.execute(payload(engine), never)
            self.assertEqual([item["preview"] for item in result["results"]], [preview])
            self.assertIs(result["engineUnavailable"], True)
            self.assertEqual(fetch.call_count, 2)

    def test_protocol_relative_previews_stay_on_the_selected_engine_over_https(self):
        engine = "bing images"
        urls = ["//tse1.mm.bing.net.other.example/x", "//tse1.mm.bing.net@other.example/x",
                "//encrypted-tbn0.gstatic.com/x", "///tse1.mm.bing.net/x", "//tse1.mm.bing.net/th?id=1"]
        rows = [dict(row(engine, i), thumbnail_src=url) for i, url in enumerate(urls)]
        with patch.object(photos, "_json", side_effect=[registry(), {"results": rows}]), \
                patch.object(photos, "_preview", return_value=base64.b64encode(PNG).decode()) as fetch:
            result = photos.execute(payload(engine), never)
            self.assertEqual([item["thumbnail_src"] for item in result["results"]], ["https:" + urls[-1]])
            self.assertEqual(fetch.call_count, 1)
            self.assertEqual(fetch.call_args.args[0], "https:" + urls[-1])

    def test_unknown_or_disabled_provider_and_unsafe_input_fail_closed(self):
        with patch.object(photos, "_json") as local:
            for request in (payload("brave"), payload("google images,bing images"), payload(query="!go cats"),
                            payload(query="https://localhost/"), payload(operationId=""),
                            payload(maxPreviews=0), payload(maxPreviews=True), payload(maxPreviews=7),
                            payload(schemaVersion=True), payload(options={"safeSearch": "OFF"}),
                            payload(endpoint="http://localhost"), payload(query="x" * 241)):
                with self.assertRaises(WebError):
                    photos.execute(request, never)
            local.assert_not_called()
            for config in (registry(enabled=False), registry(safesearch=False), registry(categories=["general"]),
                           {"engines": []}):
                local.return_value = config
                self.assertEqual(photos.available(never), [])
                with self.assertRaisesRegex(WebError, "PHOTO_ENGINE_DISABLED"):
                    photos.execute(payload(), never)
            self.assertTrue(all(len(c.args) == 3 for c in local.call_args_list))

    def test_publisher_policy_applies_before_any_preview(self):
        for fields in ({"excludeDomains": ["publisher.example"]}, {"includeDomains": ["different.example"]}):
            with patch.object(photos, "_json", side_effect=[registry(), {"results": [row("brave.images")]}]), \
                    patch.object(photos, "_preview") as preview:
                self.assertEqual(photos.execute(payload(**fields), never)["results"], [])
                preview.assert_not_called()
        with patch.object(photos, "_json") as local, self.assertRaises(WebError):
            photos.execute(payload(includeDomains="not a list"), never)
        local.assert_not_called()

    def test_wrong_hosts_and_mixed_engines_do_not_reach_dns(self):
        entry = row("brave.images")
        urls = ("http://imgs.search.brave.com/a", "https://imgs.search.brave.com.phish.example/x",
                "https://127.0.0.1/a", "https://imgs.search.brave.com@attacker.example/a",
                "https://imgs.search.brave.com:8443/a", "https://imgs.search.brave.com//attacker",
                "https://encrypted-tbn0.gstatic.com/a", "data:image/jpeg;base64,AA==")
        rows = [dict(entry, thumbnail_src=value) for value in urls]
        rows.extend([dict(entry, engine="google images"), dict(entry, url="https://localhost/"),
                     dict(entry, url="https://127.0.0.1/a"), dict(entry, url="http://example.com/")])
        with patch.object(photos, "_json", side_effect=[registry(), {"results": rows}]), \
                patch.object(photos, "public_destination") as destination:
            self.assertFalse(photos.execute(payload(), never)["results"])
            destination.assert_not_called()

    def test_no_redirect_or_incorrect_bytes(self):
        url = row("brave.images")["thumbnail_src"]
        with patch.object(photos, "public_destination", return_value=(urlsplit(url), "8.8.8.8")), \
                patch.object(photos, "_PinnedHTTPS") as factory:
            response = factory.return_value.getresponse.return_value
            for status, mime, data in [(302, "image/png", PNG), (200, "text/html", PNG),
                                       (200, "image/jpeg", PNG), (200, "image/png", b"A" * 307201)]:
                response.status = status
                response.getheader.side_effect = {"Content-Type": mime}.get
                response.read1.side_effect = io.BytesIO(data).read
                self.assertIsNone(photos._preview(url, never, time.monotonic() + 10))
            self.assertEqual(factory.call_count, 4)

    def test_cancellation_and_web_disable_prevent_io(self):
        with patch("httpx.Client") as client:
            with self.assertRaisesRegex(WebError, "CANCELLED"):
                photos.execute(payload(), lambda: True)
            for key, value in (("GATEWAY_AUTOMATIC", "0"), ("GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE", "0"),
                               ("WEB_INTELLIGENCE_SEARXNG", "http://192.168.1.11:8787")):
                with patch.dict(os.environ, {key: value}), self.assertRaises(WebError):
                    photos.execute(payload(), never)
            client.assert_not_called()

    def test_transport_bounds_and_no_redirects(self):
        for status, body in ((301, b"{}"), (200, b"not JSON"), (200, b"x" * (1024 * 1024 + 1))):
            response = httpx.Response(status, content=body, headers={"Content-Type": "application/json"})
            with patch("httpx.Client") as client:
                client.return_value.__enter__.return_value.stream.return_value.__enter__.return_value = response
                with self.assertRaises(WebError):
                    photos._json(LOCAL + "/search", never, time.monotonic() + 5)
                self.assertFalse(client.call_args.kwargs["trust_env"])
                self.assertFalse(client.call_args.kwargs["follow_redirects"])

    def test_preview_limit_stops_downloads_when_requested_slots_are_full(self):
        for limit in (1, 2, 3, 4):
            with self.subTest(limit=limit), patch.object(photos, "_json", side_effect=[registry(), {
                    "results": [row("bing images", i) for i in range(10)]}]), \
                    patch.object(photos, "_preview", return_value=base64.b64encode(PNG).decode()) as preview:
                result = photos.execute(payload("bing images", maxPreviews=limit), never)
                self.assertEqual(len(result["results"]), limit)
                self.assertEqual(preview.call_count, limit)

    def test_total_and_count_caps(self):
        for size, expected in ((300 * 1024, 4), (256, 6)):
            with patch.object(photos, "_json", side_effect=[registry(), {
                    "results": [row("brave.images", i) for i in range(20)]}]), \
                    patch.object(photos, "_preview", return_value=base64.b64encode(bytes(size)).decode()):
                result = photos.execute(payload(), never)
                self.assertEqual(len(result["results"]), expected)
                self.assertLess(len(json.dumps(result)), 1_900_000)

    def test_gateway_route_binds_verified_owner_and_is_not_a_model_tool(self):
        app = FastAPI()
        principal = SimpleNamespace(id="paired:one", scopes={"chat", "tools", "owner"})
        headers = {"X-Gateway-Installation-ID": "id1", "X-Gateway-Principal-ID": principal.id}

        @app.middleware("http")
        async def identity(request, call_next):
            request.state.principal = principal
            return await call_next(request)

        runtime = SimpleNamespace(gateway_conversations=SimpleNamespace(gateway_id=lambda: "id1"))
        self.assertNotIn("photo_search", tool_definitions())
        with patch("v14.crawler_worker.readiness", return_value={}), \
                patch.object(photos, "_json", return_value=registry()), \
                patch.object(photos, "execute", return_value={"engine": "brave.images", "results": []}) as handler:
            install_web_intelligence(app, runtime, lambda _: self.fail("must not persist"), lambda _: True)
            path = "/gateway/web-intelligence/execute"
            with TestClient(app) as client:
                caps = client.get("/gateway/web-intelligence/capabilities").json()
                self.assertTrue(caps["photoSearchV1"])
                self.assertEqual(set(caps["photoSearchEngines"]), set(ENGINE_HOSTS))
                self.assertNotIn("photo_search", caps["operations"])
                self.assertEqual(client.post(path, json=payload()).status_code, 400)
                wrong = dict(headers, **{"X-Gateway-Principal-ID": "paired:other"})
                self.assertEqual(client.post(path, json=payload(), headers=wrong).status_code, 409)
                with patch.dict(os.environ, {"GATEWAY_AUTOMATIC": "0"}):
                    self.assertEqual(client.post(path, json=payload(), headers=headers).status_code, 400)
                handler.assert_not_called()
                self.assertEqual(client.post(path, json=payload(), headers=headers).status_code, 200)
                principal.scopes.remove("owner")
                self.assertEqual(client.post(path, json=payload(), headers=headers).status_code, 403)
                handler.assert_called_once()
