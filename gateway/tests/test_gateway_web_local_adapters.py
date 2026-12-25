import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
import sys
import threading
import time
import unittest
from unittest.mock import Mock, patch

from v14 import web_local_adapters as adapters


BODY = (b'<html><p data-token="secret">Known text</p><img src="https://private.invalid">'
        b'<script>secret</script><a href="http://private.invalid">visible</a></html>')
CONFIG = "WEB_INTELLIGENCE_LOCAL_ADAPTERS"


class LocalAdapterTests(unittest.TestCase):
    def setUp(self):
        self.env = patch.dict(os.environ, {CONFIG: "", "GATEWAY_AUTOMATIC": "1",
                                          "HTTP_PROXY": "http://unreachable.invalid"})
        self.env.start()
        self.addCleanup(self.env.stop)
        self.requests = []
        self.answer = {"data": {"content": "Known text"}}
        self.status = 200
        case = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                case.requests.append((self.path, self.headers, body))
                self.send_response(case.status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Location", "/forbidden")
                self.end_headers()
                self.wfile.write(json.dumps(case.answer).encode())

            def log_message(self, *_):
                pass

        server = HTTPServer(("127.0.0.1", 0), Handler)
        self.port = server.server_port
        thread = threading.Thread(target=server.serve_forever, args=(.01,), daemon=True)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)

    def enable(self, name):
        os.environ[CONFIG] = json.dumps({"egress": "isolated-local-only-v1", name: self.port})

    def read(self, **kwargs):
        settings = dict(mime="text/html", deadline=time.monotonic() + 3, cancelled=lambda: False)
        settings.update(kwargs)
        return adapters.read_snapshot(BODY, **settings)

    def test_no_implicit_or_remote_endpoint(self):
        with patch.object(adapters, "_post", side_effect=AssertionError()):
            for raw in ("", "{", "null", '{"jina":8081}', '{"egress":"isolated-local-only-v1","jina":true}',
                        '{"egress":"isolated-local-only-v1","jina":80}',
                        '{"egress":"isolated-local-only-v1","jina":"https://example.org"}'):
                os.environ[CONFIG] = raw
                self.assertIsNone(self.read())
            self.enable("jina")
            self.assertIsNone(self.read(cancelled=lambda: True))
            self.assertIsNone(self.read(deadline=0))
            self.assertIsNone(self.read(mime="application/pdf"))
            os.environ["GATEWAY_AUTOMATIC"] = "0"
            self.assertIsNone(self.read())

    def test_jina_posts_only_inert_inline_body(self):
        self.enable("jina")
        result = self.read()
        path, headers, body = self.requests[0]
        self.assertEqual(path, "/")
        self.assertEqual(headers["Host"], f"127.0.0.1:{self.port}")
        self.assertNotIn("Authorization", headers)
        self.assertNotIn("Cookie", headers)
        self.assertEqual(json.loads(body), {"html": "<html><p>Known text</p>visible</html>"})
        self.assertEqual(result["artifactHash"], hashlib.sha256(BODY).hexdigest())
        self.assertEqual(result["text"], "Known text")
        self.assertTrue(result["partial"])

    def test_firecrawl_parse_only(self):
        self.enable("firecrawl")
        self.answer = {"success": True, "data": {"markdown": "Known text", "metadata": {"sourceURL": "fake"}}}
        result = self.read()
        self.assertEqual(result["backend"], "local_firecrawl")
        self.assertNotIn("url", result)
        path, headers, body = self.requests[0]
        self.assertEqual(path, "/v2/parse")
        self.assertIn("multipart/form-data", headers["Content-Type"])
        self.assertIn(b'filename="snapshot.html"', body)
        self.assertIn(b"Known text", body)
        self.assertNotIn(b"private.invalid", body)
        self.assertNotIn(b"secret", body)

    def test_fail_closed_on_redirects_unsupported_and_invalid_output(self):
        self.enable("jina")
        for status in (302, 307, 404):
            self.status = status
            self.assertIsNone(self.read())
        self.status = 200
        for answer in (["bad"], {"data": {"content": 123}}, {"data": {"content": "x" * 300000}}):
            self.answer = answer
            self.assertIsNone(self.read())
        self.assertEqual([p for p, _, _ in self.requests], ["/"] * 6)

    def test_only_verbatim_requested_fields_from_supplied_text(self):
        self.enable("scrapegraph")
        self.answer = {"name": "Café", "amount": "123", "another": "Café", "late": "end quote"}
        text = "🌿 Café " + "a" * 9000 + "end quote"
        deadline = time.monotonic() + 2
        result = adapters.extract_fields(text, ["name", "amount", "late"], deadline=deadline, cancelled=lambda: False)
        self.assertEqual(result["structured"], {"name": "Café"})
        self.assertEqual(result["structuredEvidence"]["name"], {"start": 2, "end": 6, "quote": "Café"})
        self.assertEqual(self.requests[0][0], "/extract")
        self.assertNotIn("end quote", json.loads(self.requests[0][2])["text"])
        for fields in ([], ["name", "name"], ["run script!"], ["a"] * 17):
            self.assertEqual(adapters.extract_fields(text, fields, deadline=deadline, cancelled=lambda: False), {})
        self.assertEqual(len(self.requests), 1)

    def test_graph_forces_local_source_and_model(self):
        llm, graph = Mock(), Mock()
        graph.return_value.input_key = "local_dir"
        graph.return_value.run.return_value = {"name": "Known", "age": "unknown"}
        with patch.dict(sys.modules, {"langchain_ollama": Mock(ChatOllama=llm),
                                     "scrapegraphai.graphs": Mock(SmartScraperGraph=graph)}):
            answer = adapters._graph("https://example.org <script> Known", ["name", "age"], "local-model")
            self.assertEqual(answer, {"name": "Known"})
            self.assertEqual(llm.call_args.kwargs["base_url"], "http://127.0.0.1:11434")
            self.assertFalse(llm.call_args.kwargs["client_kwargs"]["trust_env"])
            self.assertTrue(graph.call_args.kwargs["source"].startswith("<html>"))
            self.assertNotIn("<script>", graph.call_args.kwargs["source"])
            graph.return_value.input_key = "url"
            self.assertEqual(adapters._graph("https://example.org", ["name"], "local-model"), {})
            graph.return_value.run.assert_called_once()
