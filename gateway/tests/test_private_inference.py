import asyncio
import time
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import httpx
from fastapi import FastAPI
from fastapi.testclient import TestClient
from v14.activity import ActivityMiddleware, ActivityTracker
from v14.config import Config
from v14.identity import Admission, Principal
from v14.private_inference import BASE, ROUTE_HEADER, backend_json, install_private_inference, local_backend, text_request, private_model_lease
from v14.inference_scheduler import install_scheduler
from v14.model_lifecycle import ModelResidency, WorkloadResidency, WorkloadSwitchError


class PrivateInferenceTest(unittest.TestCase):
    def test_backend_allows_only_fixed_loopback_model_server(self):
        for value in ("https://cloud.example/v1", "http://localhost.evil.test", "http://127.0.0.1/relay",
                      "http://user@127.0.0.1", "http://127.0.0.1?upstream=cloud", "http://10.0.0.2"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                local_backend(value)
        self.assertEqual(local_backend("http://localhost:8080/v1"), "http://127.0.0.1:8080")
        self.assertEqual(local_backend("http://[::1]:8080"), "http://[::1]:8080")

    def setUp(self):
        self.app = FastAPI()
        self.runtime = SimpleNamespace(LLAMA_BASE="http://localhost:8080")
        # Exercise the real residency gate with a verified, already-loaded model.
        capabilities = SimpleNamespace(selected_model=lambda model, force: {
            "modelState": "LOADED", "limitsVerified": True
        })
        self.runtime.gateway_model_residency = ModelResidency()
        self.runtime.gateway_model_preparation = SimpleNamespace(capabilities=capabilities)
        install_private_inference(self.app, self.runtime)
        self.tracker = ActivityTracker()
        self.app.add_middleware(ActivityMiddleware, tracker=self.tracker)
        self.app.add_middleware(Admission, config=Config().validate())
        self.client = TestClient(self.app, base_url="http://127.0.0.1:8090", client=("127.0.0.1", 1234))

        @self.app.post("/chat/completions")
        async def ordinary():
            raise AssertionError("Bound private submission reached the ordinary route")

        self.message = {"model": "test", "max_tokens": 50, "messages": [{"role": "user", "content": "private text"}]}

    def responses(self, model="test"):
        return [{"model_path": "D:/Models/local.gguf"}, {"data": [{"id": model}]}]

    def headers(self):
        catalog = self.client.get(BASE).json()
        self.assertEqual("private-local-text-v2", catalog["protocol"])
        self.assertEqual("LLAMA", catalog["provider_kind"])
        self.assertEqual(["test"], catalog["models"])
        self.assertNotIn("local.gguf", str(catalog))
        self.assertRegex(catalog["bindings"]["test"], "^[0-9a-f]{64}$")
        return {ROUTE_HEADER: catalog["bindings"]["test"]}

    def test_catalog_then_stateless_text(self):
        with patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
            upstream.side_effect = self.responses() * 4 + [{"choices": [{"message": {"content": "ok"}}]}]
            result = self.client.post(BASE, json=self.message, headers=self.headers())
            self.assertEqual(result.json(), {"text": "ok"})
            self.assertEqual("no-store", result.headers["cache-control"])
            self.assertEqual(0, self.tracker.requests)
            self.assertFalse(self.tracker.devices)
            body = upstream.await_args.args[-1]
            self.assertEqual(body, dict(self.message, stream=False, cache_prompt=False))

    def test_private_text_switches_after_mesh_before_scheduler_and_reuses_same_weights(self):
        scheduler = install_scheduler(self.runtime)
        released = []
        def release(key):
            released.append((key, scheduler.snapshot()['active']))
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime, release)
        mesh = ('comfy', 8198, 'test.safetensors')
        with gate.hold(mesh, time.monotonic() + 1):
            pass
        for _ in range(2):
            replies = iter(self.responses() * 4 + [{"choices": [{"message": {"content": "ok"}}]}])
            async def send(client, method, url, *args):
                if method == 'POST':
                    self.assertEqual(('text', 'test'), gate.current)
                    self.assertEqual(1, scheduler.snapshot()['active'])
                return next(replies)
            with patch('v14.private_inference.backend_json', side_effect=send):
                result = self.client.post(BASE, json=self.message, headers=self.headers())
                self.assertEqual(result.json(), {'text': 'ok'})
            self.assertEqual(0, gate.users)
            self.assertEqual(0, scheduler.snapshot()['active'])
        self.assertEqual([(mesh, 0)], released)
        self.assertEqual(('text', 'test'), gate.last)

    def test_private_chat_waits_for_queued_render_and_recovers_lost_memory_readback(self):
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime)
        with gate.hold(('comfy', 8188, 'mesh'), time.monotonic() + 2):
            pass
        with patch('v14.image_comfy.Comfy') as backend, patch(
                'v14.private_inference.backend_json', new_callable=AsyncMock) as upstream:
            upstream.side_effect = self.responses() * 4 + [{'choices': [{'message': {'content': 'ok'}}]}]
            request = backend.return_value.call
            request.side_effect = [dict(queue_running=[['other']], queue_pending=[]),
                dict(queue_running=[], queue_pending=[]), dict(devices=[dict(vram_free=250, vram_total=16000)]),
                {}, httpx.ReadError('temporary disconnect'), dict(devices=[dict(vram_free=14900, vram_total=16000)])]
            result = self.client.post(BASE, json=self.message, headers=self.headers())
        self.assertEqual({'text': 'ok'}, result.json())
        self.assertEqual(['/queue', '/queue', '/system_stats', '/free', '/system_stats', '/system_stats'],
                         [entry.args[0] for entry in request.call_args_list])
        self.assertEqual(1, sum(call.args[1] == 'POST' for call in upstream.await_args_list))
        self.assertEqual(0, gate.users)

    def test_failed_mesh_release_blocks_private_dispatch_without_exposing_backend(self):
        def busy(key):
            raise WorkloadSwitchError('sensitive backend details')
        gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime, busy)
        with gate.hold(('comfy', 8198, 'mesh'), time.monotonic() + 1):
            pass
        with patch('v14.private_inference.backend_json', new_callable=AsyncMock) as upstream:
            upstream.side_effect = self.responses() * 2
            result = self.client.post(BASE, json=self.message, headers=self.headers())
            self.assertEqual(409, result.status_code)
            self.assertEqual({'error': 'PRIVATE_LOCAL_ROUTE_UNAVAILABLE'}, result.json())
            self.assertTrue(all(call.args[1] == 'GET' for call in upstream.await_args_list))
        self.assertEqual(0, gate.users)
        self.assertEqual(('comfy', 8198, 'mesh'), gate.last)

    def test_private_gpu_wait_neither_claims_capacity_nor_evicts_after_cancellation(self):
        async def run():
            scheduler = install_scheduler(self.runtime)
            released = []
            gate = self.runtime.gateway_workload_residency = WorkloadResidency(self.runtime, released.append)
            async def request():
                async with private_model_lease(self.runtime, self.message):
                    self.fail('cancelled request ran')
            async def wait_for_queue(expected):
                while len(gate.waiters) != expected:
                    await asyncio.sleep(.005)
            with gate.hold(('comfy', 8198, 'mesh'), time.monotonic() + 1):
                task = asyncio.create_task(request())
                await asyncio.wait_for(wait_for_queue(1), 1)
                self.assertEqual(0, scheduler.snapshot()['active'])
                self.assertEqual(0, scheduler.snapshot()['queued'])
                task.cancel()
                with self.assertRaises(asyncio.CancelledError):
                    await task
                await asyncio.wait_for(wait_for_queue(0), 1)
            self.assertEqual([], released)
            self.assertEqual(0, gate.users)
        asyncio.run(run())

    def test_retrieval_and_verification_use_the_existing_qualified_scheduler(self):
        scheduler = install_scheduler(self.runtime)
        for mode, expected in ((None, 'interactive'), ('retrieval', 'background'), ('search', 'background'),
                               ('crawl', 'background'), ('verification', 'verification')):
            with self.subTest(mode=mode), patch('v14.private_inference.backend_json', new_callable=AsyncMock) as upstream:
                upstream.side_effect = self.responses() * 4 + [{'choices': [{'message': {'content': 'ok'}}]}]
                tickets = []
                original = scheduler.acquire
                def acquire(*args, **kwargs):
                    ticket = original(*args, **kwargs)
                    tickets.append(ticket)
                    return ticket
                with patch.object(scheduler, 'acquire', side_effect=acquire):
                    headers = self.headers()
                    if mode:
                        headers["X-Melo-Workload"] = mode
                    result = self.client.post(BASE, json=self.message, headers=headers)
                self.assertEqual(200, result.status_code)
                self.assertEqual([expected], [ticket.lane for ticket in tickets])
                self.assertEqual(0, scheduler.snapshot()['active'])
                self.assertEqual(1, scheduler.slots)
                self.assertEqual(dict(self.message, stream=False, cache_prompt=False), upstream.await_args.args[-1])

    def test_unrecognized_workload_cannot_dispatch_or_be_forwarded(self):
        with patch('v14.private_inference.backend_json', new_callable=AsyncMock) as upstream:
            self.assertEqual(409, self.client.post(BASE, json=self.message, headers={ROUTE_HEADER: 'a' * 64, 'X-Melo-Workload': 'unbounded'}).status_code)
            upstream.assert_not_awaited()

    def test_changed_model_incomplete_generation_and_non_public_payloads_are_withheld(self):
        choice = {"finish_reason": "stop", "message": {"role": "assistant", "content": "answer"}}
        cases = [{"model": "other", "choices": [choice]},
                 {"model": "test", "choices": [dict(choice, finish_reason="length")]},
                 {"choices": [dict(choice, message={"role": "tool", "content": "private"})]},
                 {"choices": [dict(choice, message={"content": "   "})]}]
        for reply in cases:
            with self.subTest(reply=reply), patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
                upstream.side_effect = self.responses() * 4 + [reply]
                result = self.client.post(BASE, json=self.message, headers=self.headers())
                self.assertEqual(409, result.status_code)
                self.assertEqual({"error": "PRIVATE_LOCAL_ROUTE_UNAVAILABLE"}, result.json())

    def test_revoked_or_substituted_route_never_submits_content(self):
        with patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
            upstream.side_effect = self.responses() + self.responses(model="changed")
            headers = self.headers()
            self.assertEqual(self.client.post(BASE, json=self.message, headers=headers).status_code, 409)
            self.assertTrue(all(call.args[1] == "GET" for call in upstream.await_args_list))
            self.runtime.LLAMA_BASE = "https://external.example"
            self.assertEqual(self.client.post(BASE, json=self.message, headers=headers).status_code, 409)
            self.assertEqual(upstream.await_count, 4)

    def test_ollama_requires_local_weights_and_refuses_remote_aliases(self):
        self.runtime.GATEWAY_INFERENCE_PROVIDER = "OLLAMA"
        local = {"name": "test", "digest": "a" * 64, "size": 100, "details": {"format": "gguf"}}
        catalog = {"models": [local, dict(local, name="hidden-relay", remote_host="https://cloud.example")]}
        with patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
            upstream.side_effect = [catalog, catalog, {"remote_model": "cloud", "details": {"format": "gguf"}}]
            verified = self.client.get(BASE).json()
            self.assertEqual(verified["models"], ["test"])
            headers = {ROUTE_HEADER: verified["bindings"]["test"]}
            self.assertEqual(self.client.post(BASE, json=self.message, headers=headers).status_code, 409)
            self.assertTrue(all(call.args[2].endswith(("/api/tags", "/api/show")) for call in upstream.await_args_list))

    def test_model_replaced_during_private_queue_cannot_receive_the_prompt(self):
        with patch('v14.private_inference.backend_json', new_callable=AsyncMock) as upstream:
            upstream.side_effect = self.responses() * 2 + self.responses(model='replaced')
            self.assertEqual(409, self.client.post(BASE, json=self.message, headers=self.headers()).status_code)
            self.assertEqual(6, upstream.await_count)
            self.assertTrue(all(call.args[1] == 'GET' for call in upstream.await_args_list))

    def test_unbound_duplicate_or_misdirected_private_requests_do_not_dispatch(self):
        token = "a" * 64
        with patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
            for headers in ({}, {ROUTE_HEADER: "unverified"}, [(ROUTE_HEADER, token), (ROUTE_HEADER, token)],
                            {ROUTE_HEADER: token, "X-Gateway-Conversation-Retention": "full"},
                            {ROUTE_HEADER: token, "X-Gateway-Delegated-Worker": "true"},
                            {ROUTE_HEADER: token, "X-Gateway-Allow-Local-Tools": "true"}):
                self.assertGreaterEqual(self.client.post(BASE, json=self.message, headers=headers).status_code, 400)
            for path in ("/chat/completions", "/v1/chat/completions", "/gateway/crawler/inference",
                         "/gateway/engineering/jobs", "/gateway/conversations/id/messages"):
                rejection = self.client.post(path, json=self.message, headers={ROUTE_HEADER: token})
                self.assertEqual(403, rejection.status_code)
                self.assertEqual("PRIVACY_SERVICE_UNVERIFIED", rejection.json()["error"]["code"])
            upstream.assert_not_awaited()

    def test_matching_label_does_not_authorize_a_new_backend_or_local_artifact(self):
        for change in ("port", "gguf", "remote", "wrong_receipt"):
            with self.subTest(change=change), patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
                self.runtime.LLAMA_BASE = "http://127.0.0.1:8080"
                last = self.responses()
                if change == "gguf":
                    last[0]["model_path"] = "D:/Models/replaced.gguf"
                if change == "remote":
                    last[1]["data"][0]["remote_host"] = "https://external.example"
                upstream.side_effect = self.responses() * 2 + last
                headers = self.headers()
                if change == "port":
                    self.runtime.LLAMA_BASE = "http://127.0.0.1:8081"
                if change == "wrong_receipt":
                    headers[ROUTE_HEADER] = "0" * 64
                self.assertEqual(409, self.client.post(BASE, json=self.message, headers=headers).status_code)
                self.assertTrue(all(call.args[1] == "GET" for call in upstream.await_args_list))
                self.assertEqual(0, install_scheduler(self.runtime).snapshot()["active"])

    def test_authority_revocation_and_changed_owner_block_the_final_dispatch(self):
        principal = Principal("approved", frozenset({"chat"}))
        other = Principal("other", frozenset({"chat"}))
        for owners in ([principal, principal, None], [principal, other], [principal, principal, other]):
            with self.subTest(owners=owners), patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
                upstream.side_effect = self.responses() * 3
                with patch("v14.identity.PrincipalResolver.resolve", new_callable=AsyncMock, side_effect=owners):
                    result = self.client.post(BASE, json=self.message, headers=self.headers())
                self.assertEqual(409, result.status_code)
                self.assertTrue(all(call.args[1] == "GET" for call in upstream.await_args_list))

    def test_ollama_digest_swap_after_show_refuses_inference_and_unchanged_local_route_works(self):
        self.runtime.GATEWAY_INFERENCE_PROVIDER = "OLLAMA"
        local = {"name": "test", "digest": "a" * 64, "size": 100, "details": {"format": "gguf"}}
        catalog = {"models": [local]}
        show = {"details": local["details"], "model_info": {"general.architecture": "llama"}}
        response = {"message": {"content": "ok"}, "done": True, "model": "test"}
        for admitted in (False, True):
            with self.subTest(admitted=admitted), patch("v14.private_inference.backend_json", new_callable=AsyncMock) as upstream:
                last = catalog if admitted else {"models": [dict(local, digest="b" * 64)]}
                upstream.side_effect = [catalog, catalog, show, last, response]
                headers = {ROUTE_HEADER: self.client.get(BASE).json()["bindings"]["test"]}
                result = self.client.post(BASE, json=self.message, headers=headers)
                self.assertEqual(200 if admitted else 409, result.status_code)
                self.assertEqual(admitted, any(call.args[2].endswith("/api/chat") for call in upstream.await_args_list))
                if admitted:
                    self.assertEqual({"text": "ok"}, result.json())
                    self.assertEqual(0, upstream.await_args.args[-1]['keep_alive'])

    def test_plugins_and_nontext_content_rejected(self):
        for key in ("tools", "provider", "models", "store", "plugins", "gateway", "stream"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                text_request(dict(self.message, **{key: True}), ["test"])
        with self.assertRaises(ValueError):
            text_request(dict(self.message, messages=[{"role": "user", "content": [{"type": "image_url"}]}]), ["test"])

    def test_redirect_response_stops_before_second_host(self):
        async def run():
            calls = []
            def handler(request):
                calls.append(str(request.url))
                return httpx.Response(307, headers={"Location": "https://external.example/model"})
            async with httpx.AsyncClient(transport=httpx.MockTransport(handler), follow_redirects=False) as client:
                with self.assertRaises(httpx.HTTPStatusError):
                    await backend_json(client, "POST", "http://127.0.0.1/v1/chat/completions", self.message)
            self.assertEqual(calls, ["http://127.0.0.1/v1/chat/completions"])
        asyncio.run(run())

    def test_cancelled_private_waiter_releases_capacity_without_a_job_or_prompt_store(self):
        async def run():
            scheduler = install_scheduler(self.runtime)
            first = scheduler.acquire('interactive')
            async def waiting():
                async with private_model_lease(self.runtime, self.message):
                    self.fail('Cancelled private request entered inference')
            task = asyncio.create_task(waiting())
            try:
                async def queued():
                    while scheduler.snapshot()['queued'] == 0:
                        await asyncio.sleep(.005)
                await asyncio.wait_for(queued(), 1)
                task.cancel()
                with self.assertRaises(asyncio.CancelledError):
                    await task
                async def removed():
                    while scheduler.snapshot()['queued']:
                        await asyncio.sleep(.005)
                await asyncio.wait_for(removed(), 1)
                self.assertEqual(1, scheduler.snapshot()['active'])
            finally:
                scheduler.release(first)
            self.assertEqual(0, scheduler.snapshot()['active'])
            self.assertFalse(hasattr(self.runtime, 'engineering_service'))
        asyncio.run(run())
