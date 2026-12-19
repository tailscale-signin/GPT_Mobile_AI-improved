"""Real metadata HTTP adapters feeding reservation and admission; no inference."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import sys
import threading
import time
from types import SimpleNamespace
import unittest
from urllib.parse import parse_qs, urlsplit

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.execution_binding import configured_route
from v14.inference_capabilities import InferenceCapabilities
from v14.inference_resources import admission
from v14.inference_scheduler import FairInferenceScheduler, admission_context, install_scheduler

MIB = 1024 * 1024
GIB = 1024 * MIB


class MemoryCapabilityAdapterTests(unittest.TestCase):
    def setUp(self):
        self.calls = []
        self.props = {'model_alias': 'A', 'model_sha256': 'weights-A', 'chat_template': 'fixture-template',
                      'default_generation_settings': {'n_ctx': 32768}, 'build_info': 'fixture-build'}
        self.loaded = {'model': 'A', 'digest': 'weights-A', 'context_length': 8192,
                       'size': 6 * GIB, 'size_vram': 4 * GIB}
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, body, status=200):
                raw = json.dumps(body).encode()
                self.send_response(status)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                path = urlsplit(self.path)
                fixture.calls.append(('GET', path.path, parse_qs(path.query), None))
                if path.path == '/v1/models':
                    return self.reply({'data': [{'id': 'A', 'context_length': 1048576}]})
                if path.path == '/props':
                    return self.reply(fixture.props)
                if path.path == '/api/ps':
                    return self.reply({'models': [fixture.loaded]})
                return self.reply({}, 404)

            def do_POST(self):
                path = urlsplit(self.path)
                body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
                fixture.calls.append(('POST', path.path, parse_qs(path.query), body))
                if path.path == '/api/show':
                    return self.reply({'template': 'fixture-template', 'model_info': {'llama.context_length': 1048576}})
                return self.reply({}, 404)

        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.session = requests.Session()
        self.session.trust_env = False
        self.runtime = SimpleNamespace(
            LLAMA_BASE='http://127.0.0.1:' + str(self.server.server_port),
            GATEWAY_INFERENCE_PROVIDER='LLAMA', gateway_instance_id='memory-adapter-fixture',
            http_get=self.session.get, get_http_session=lambda: self.session,
            LLAMA_SLOT_COUNT=2, GATEWAY_QUALIFIED_LOCAL_SLOTS=2,
            LLAMA_MODEL_QUEUE_TIMEOUT_SECONDS=.01,
            inference_memory_snapshot=lambda: self.headroom(),
            _acquire_llama_model_gate=lambda *args, **kwargs: None,
            _release_llama_model_gate=lambda *args: None)
        self.capabilities = InferenceCapabilities(self.runtime)

    def tearDown(self):
        self.session.close()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)

    @staticmethod
    def headroom(*, gpu=None, memory=None):
        stamp = time.monotonic()
        value = {'host': {'origin': 'MEASURED', 'available_bytes': 128 * MIB, 'reserve_bytes': 16 * MIB,
                          'observed_monotonic': stamp}, 'backend': {'origin': 'UNKNOWN'}}
        if gpu is not None and memory is not None:
            value['backend'] = dict(origin='MEASURED', available_bytes=gpu, reserve_bytes=4 * MIB,
                observed_monotonic=stamp, **{key: memory[key] for key in
                    ('backend_endpoint_identity', 'requested_model_id', 'profile_digest')})
        return value

    def observe(self, provider='LLAMA'):
        self.runtime.GATEWAY_INFERENCE_PROVIDER = provider
        return self.capabilities.inspect(configured_route(self.runtime, provider), 'A', force=True)

    def test_loaded_props_and_large_legacy_json_remain_unknown_and_serialize_in_the_installed_gate(self):
        observed = self.observe()
        self.assertEqual(32768, observed['context_tokens'])
        self.assertNotIn('memory', observed['hardware'])
        # These are the legacy wrapper's actual byte/token accounting inputs.
        # They must never invent more than 31 GiB of KV for this JSON body.
        payload = {'model': 'A', 'messages': [{'role': 'user', 'content': 'x' * 256000}], 'max_tokens': 1000}
        byte_length = len(json.dumps(payload, ensure_ascii=False).encode())
        legacy = admission(None, byte_length, byte_length + 64)
        selected = admission(self.runtime, byte_length, 32768, observed)
        for values in (legacy, selected):
            self.assertGreater(values['memory_bytes'], byte_length)
            self.assertLess(values['memory_bytes'], 16 * MIB)
            self.assertIsNone(values['memory_reservation']['backend_bytes'])
            self.assertEqual('UNKNOWN', values['memory_reservation']['backend_origin'])
            self.assertNotIn('memory_domain', values['memory_reservation'])
        scheduler = install_scheduler(self.runtime)
        marker = admission_context.set(selected)
        try:
            self.runtime._acquire_llama_model_gate('interactive')
            with self.assertRaises(TimeoutError):
                scheduler.acquire('interactive', timeout=.01, **selected)
            self.assertEqual(1, scheduler.snapshot()['active'])
        finally:
            self.runtime._release_llama_model_gate(None)
            admission_context.reset(marker)
        self.assertEqual(0, scheduler.snapshot()['active'])
        self.assertEqual([('GET', '/v1/models'), ('GET', '/props')], [(method, path) for method, path, _, _ in self.calls])
        self.assertEqual({'autoload': ['false']}, self.calls[0][2])
        self.assertEqual({'model': ['A'], 'autoload': ['false']}, self.calls[1][2])

    def test_ollama_ps_reports_resident_memory_without_inventing_new_kv_or_gpu_headroom(self):
        observed = self.observe('OLLAMA')
        self.assertEqual(8192, observed['context_tokens'])
        self.assertEqual('PROVIDER_REPORTED', observed['hardware']['memory']['origin'])
        values = admission(self.runtime, 4096, 8192, observed)
        memory = values['memory_reservation']
        self.assertEqual(6 * GIB, memory['resident_bytes'])
        self.assertEqual(4 * GIB, memory['vram_bytes'])
        self.assertLess(values['memory_bytes'], 2 * MIB)
        self.assertIsNone(memory['backend_bytes'])
        self.assertEqual('UNKNOWN', memory['backend_origin'])
        # Resident allocation is already excluded from measured free memory.
        scheduler = FairInferenceScheduler(2, memory=self.headroom)
        first = scheduler.acquire('interactive', **values)
        try:
            with self.assertRaises(TimeoutError):
                scheduler.acquire('background', timeout=.01, **values)
            self.assertEqual('UNKNOWN', scheduler.snapshot()['memory']['backend_status'])
        finally:
            scheduler.release(first)
        second = scheduler.acquire('background', **values)
        scheduler.release(second)
        self.assertEqual([('GET', '/v1/models'), ('POST', '/api/show'), ('GET', '/api/ps')],
                         [(method, path) for method, path, _, _ in self.calls])
        self.assertEqual({'model': 'A', 'verbose': False}, self.calls[1][3])

    def test_props_dynamic_and_preallocated_metadata_require_qualified_domain_evidence(self):
        for gpu, preallocated in ((False, False), (True, False), (True, True)):
            with self.subTest(gpu=gpu, preallocated=preallocated):
                self.runtime.__dict__.pop('GATEWAY_INFERENCE_MEMORY_PROFILE', None)
                self.props['memory'] = {'resident_bytes': 6 * GIB, 'vram_bytes': 4 * GIB if gpu else 0,
                                        'kv_bytes_per_token': 1024, 'kv_cache_preallocated': preallocated}
                observed = self.observe()
                self.assertEqual(self.props['memory'], observed['hardware']['memory']['value'])
                unqualified = admission(self.runtime, 4096, 8192, observed)
                self.assertIsNone(unqualified['memory_reservation']['backend_bytes'])
                self.assertEqual('UNKNOWN', unqualified['memory_reservation']['backend_origin'])
                scheduler = FairInferenceScheduler(2, memory=self.headroom)
                first = scheduler.acquire('interactive', **unqualified)
                try:
                    with self.assertRaises(TimeoutError):
                        scheduler.acquire('background', timeout=.01, **unqualified)
                finally:
                    scheduler.release(first)
                if preallocated:
                    # This metadata cannot prove zero workspace or measured
                    # headroom, and must not re-charge the loaded KV/weights.
                    self.assertLess(unqualified['memory_bytes'], 2 * MIB)
                    continue
                self.runtime.GATEWAY_INFERENCE_MEMORY_PROFILE = dict(observed, schema_version=1,
                    origin='QUALIFIED_RUNTIME_MEASUREMENT', memory_domain='DEVICE' if gpu else 'HOST',
                    kv_bytes_per_token=1024, workspace_bytes=2 * MIB)
                qualified = admission(self.runtime, 4096, 8192, observed)
                memory = qualified['memory_reservation']
                self.assertEqual(10 * MIB, memory['backend_bytes'])
                self.assertEqual(unqualified['memory_bytes'], qualified['memory_bytes'])
                scheduler = FairInferenceScheduler(2, memory=lambda: self.headroom(gpu=28 * MIB, memory=memory))
                first = scheduler.acquire('interactive', **qualified)
                try:
                    second = scheduler.acquire('background', timeout=.01, **qualified)
                    scheduler.release(second)
                finally:
                    scheduler.release(first)
                def limited():
                    value = self.headroom(gpu=memory['backend_bytes'], memory=memory)
                    if not gpu:
                        value['host']['available_bytes'] = qualified['memory_bytes']
                    return value
                constrained = FairInferenceScheduler(memory=limited)
                with self.assertRaises(TimeoutError):
                    constrained.acquire('interactive', timeout=.01, **qualified)
        self.assertTrue(all(method == 'GET' and path in {'/v1/models', '/props'} for method, path, _, _ in self.calls))


if __name__ == '__main__':
    unittest.main()
