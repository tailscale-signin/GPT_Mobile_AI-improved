"""Verify the Android wire format through real local Gateway HTTP and simulated llama.cpp."""
import copy
import importlib
import io
import json
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_capability_fixture import Backend, running_capability_gateway
from gateway_v13_runtime import (GatewayContractError, fit_context, limit_llama_reasoning,
                                 serialized_reasoning_controls, validate_chat_request)
from gateway_v13_transport import post_chat
from test_gateway_completion_recovery import Response, Session, completion


def chat(**options):
    return dict(model='fixture', messages=[{'role': 'user', 'content': 'Say hello.'}],
                stream=False, max_tokens=128, **options)


class LlamaControlsTests(unittest.TestCase):
    def test_budgets_reserve_space_with_zero_and_inherit_distinct(self):
        for key in ('reasoning_budget_tokens', 'thinking_budget_tokens'):
            for cap, budget, expected in [(128, -1, -1), (128, 0, 0), (128, 64, 64),
                                          (128, 256, 96), (1, 1, 0), (16384, 16384, 15360)]:
                data = {'max_tokens': cap, key: budget}
                limit_llama_reasoning(data)
                limit_llama_reasoning(data)
                self.assertEqual({'max_tokens': cap, key: expected}, data)
        data = {'reasoning_budget_tokens': 0, 'thinking_budget_tokens': 0}
        limit_llama_reasoning(data)
        self.assertEqual({'reasoning_budget_tokens': 0}, data)

    def test_invalid_controls_are_rejected_before_dispatch(self):
        for options in ({'reasoning_effort': []}, {'reasoning_effort': 'huge'},
                        {'gpu_layers': 'auto'}, {'parallel': 2}, {'fit_target': 512}, {'kv_unified_per_slot': 8192},
                        {'reasoning_budget_tokens': True}, {'thinking_budget_tokens': -2},
                        {'reasoning_budget_tokens': 16777217}, {'reasoning_budget_tokens': 1.5},
                        {'reasoning_budget_tokens': 0, 'thinking_budget_tokens': 42},
                        {'reasoning_budget_message': 'x' * 513}, {'reasoning_budget_message': 'secret\x00'},
                        {'chat_template_kwargs': {'enable_thinking': 'false'}},
                        {'chat_template_kwargs': {'preserve_reasoning': 1}},
                        {'chat_template_kwargs': {'enable_thinking': True, 'thinking': False}}):
            with self.subTest(keys=list(options)), self.assertRaises(GatewayContractError):
                validate_chat_request(chat(**options))

    def test_off_beats_stale_effort_and_budget(self):
        for key in ('enable_thinking', 'thinking'):
            args = {key: False, 'preserve_reasoning': False, 'other': 'intact'}
            data = chat(chat_template_kwargs=args, reasoning_effort='max',
                        reasoning_budget_tokens=256, reasoning_budget_message='private transition')
            limit_llama_reasoning(data)
            self.assertEqual(chat(chat_template_kwargs=args), data)
            self.assertEqual({'chat_template_kwargs.' + key: False,
                              'chat_template_kwargs.preserve_reasoning': False}, serialized_reasoning_controls(data))

    def test_preservation_follows_retained_turns_only_when_explicitly_enabled(self):
        data = chat()
        data['messages'][:0] = [{'role': 'user', 'content': 'earlier'},
                                {'role': 'assistant', 'content': 'answer', 'reasoning_content': 'history'}]
        for preserve in (True, False):
            body = copy.deepcopy(data)
            body['chat_template_kwargs'] = {'preserve_reasoning': preserve}
            fit_context(body, 4096, lambda _: (64, 'fixture'), emergency=True)
            self.assertEqual(preserve, 'reasoning_content' in body['messages'][1])
            self.assertEqual('answer', body['messages'][1]['content'])

    def test_repair_reclamps_to_remaining_allowance_and_redacts_transition(self):
        body = chat(chat_template_kwargs={'thinking': True, 'preserve_reasoning': True},
                    reasoning_effort='max', reasoning_budget_tokens=96, n_predict=128,
                    reasoning_budget_message='private transition')
        original = copy.deepcopy(body)
        session = Session(Response(completion('', used=64)), Response(completion('Answer')))
        data = post_chat(session, 'http://backend/v1/chat/completions', body, connect_timeout=1, idle_timeout=1,
                         deadline_seconds=5, cancelled=lambda: False, progress=lambda event: None).json()
        request = session.calls[1]['json']
        self.assertEqual(original, body)
        self.assertEqual(64, request['max_tokens'])
        self.assertEqual(64, request['n_predict'])
        self.assertEqual(48, request['reasoning_budget_tokens'])
        self.assertEqual('private transition', request['reasoning_budget_message'])
        self.assertNotIn('private transition', json.dumps(data))
        self.assertEqual(48, data['gateway_provenance']['serialized_controls']['reasoning_budget_tokens'])

    def test_terminal_synthesis_cannot_replay_without_explicit_controls(self):
        runtime = importlib.import_module('gateway_v13')
        body = chat(reasoning_budget_tokens=0, chat_template_kwargs={'thinking': False, 'preserve_reasoning': False})
        token = runtime.request_policy.set({'client_llama_controls': True})
        try:
            with patch.object(runtime, 'apply_context_guard'), patch.object(runtime, 'http_post') as post:
                post.return_value.ok = False
                post.return_value.status_code = 400
                status, _ = runtime.run_clean_terminal_synthesis(
                    'fixture', body, body['messages'], body['messages'], 'Say hello.', [])
                self.assertEqual(502, status)
                post.assert_called_once()
                self.assertEqual(0, post.call_args.kwargs['json']['reasoning_budget_tokens'])
                self.assertEqual(body['chat_template_kwargs'], post.call_args.kwargs['json']['chat_template_kwargs'])
        finally:
            runtime.request_policy.reset(token)

    @patch.dict(os.environ, {'NO_PROXY': '127.0.0.1,localhost', 'no_proxy': '127.0.0.1,localhost'})
    def test_app_controls_reach_gateway_and_exclusive_backends_without_legacy_overrides(self):
        calls = []

        class Capture(Backend):
            def do_POST(self):
                if self.path == '/v1/chat/completions':
                    raw = self.rfile.read(int(self.headers['Content-Length']))
                    calls.append(json.loads(raw))
                    if calls[-1].get('reasoning_effort') == 'xhigh':
                        error = json.dumps({'error': {'message': 'Unsupported reasoning_effort. ' +
                                                     calls[-1].get('reasoning_budget_message', '')}}).encode()
                        self.send_response(400)
                        self.send_header('Content-Type', 'application/json')
                        self.send_header('Content-Length', str(len(error)))
                        self.end_headers()
                        self.wfile.write(error)
                        return
                    self.rfile = io.BytesIO(raw)
                return super().do_POST()

        with running_capability_gateway(backend_type=Capture) as (base, _):
            url = base + '/v1/chat/completions'
            response = requests.post(url, json=chat(reasoning_budget_tokens=True), timeout=10)
            self.assertEqual(400, response.status_code)
            self.assertEqual([], calls)
            body = chat(chat_template_kwargs={'thinking': False, 'preserve_reasoning': False},
                        reasoning_budget_tokens=0)
            response = requests.post(url, json=body, headers={'X-Gateway-Reasoning-Effort': 'high',
                                     'X-Gateway-Request-Role': 'github-primary'}, timeout=15)
            self.assertEqual(200, response.status_code, response.text)
            self.assertEqual(body['chat_template_kwargs'], calls[0]['chat_template_kwargs'])
            self.assertEqual(0, calls[0]['reasoning_budget_tokens'])
            self.assertNotIn('reasoning_effort', calls[0])
            self.assertNotIn('thinking_budget_tokens', calls[0])

            for version in (2, 3):
                key = str(version)
                body = chat(chat_template_kwargs={'enable_thinking': True, 'preserve_reasoning': True},
                            reasoning_effort='max', reasoning_budget_tokens=1024,
                            reasoning_budget_message='private transition',
                            gateway={'profile_id': 'profile', 'command_id': 'command' + key,
                                     'client_conversation_id': 'chat' + key, 'store_conversation': True,
                                     'exclusive_execution': {'version': version, 'level': 'instant'}})
                response = requests.post(url, json=body, timeout=15)
                self.assertEqual(200, response.status_code, response.text)
                self.assertEqual(version, len(calls))
                # Exclusive Instant owns the reasoning policy even when stale
                # client controls request max. Ordinary chat retains its controls.
                wire = calls[-1]
                self.assertEqual({'enable_thinking': False, 'preserve_reasoning': True},
                                 wire['chat_template_kwargs'])
                self.assertEqual('none', wire['reasoning_effort'])
                self.assertIn(wire.get('reasoning_budget_tokens'), (None, 0))
                self.assertNotIn('thinking_budget_tokens', wire)
                self.assertNotIn('reasoning_budget_message', wire)
                self.assertEqual(128, wire['max_tokens'])
                saved = requests.get(base + '/gateway/jobs/' + response.headers['X-Gateway-Job-ID'] + '/result', timeout=5)
                self.assertNotIn('private transition', saved.text)
                provenance = saved.json()['job']['model_invocations'][0]['serialized_reasoning_controls']
                self.assertEqual(serialized_reasoning_controls(wire), provenance)
            # Ordinary chat must respect the same body over an old mobile header.
            body = chat(reasoning_budget_tokens=-1, chat_template_kwargs={'enable_thinking': True})
            response = requests.post(url, json=body, headers={'X-Gateway-Reasoning-Effort': 'none'}, timeout=15)
            self.assertEqual(200, response.status_code, response.text)
            self.assertEqual(4, len(calls))
            self.assertNotIn('reasoning_effort', calls[-1])
            self.assertEqual(-1, calls[-1]['reasoning_budget_tokens'])
            self.assertEqual(body['chat_template_kwargs'], calls[-1]['chat_template_kwargs'])
            for expected, options in [(422, {}), (400, {'reasoning_budget_message': 'private transition'})]:
                before = len(calls)
                response = requests.post(url, json=chat(reasoning_effort='xhigh', **options),
                                         headers={'X-Gateway-Request-Role': 'github-primary'}, timeout=15)
                self.assertEqual(expected, response.status_code, response.text)
                self.assertNotIn('private transition', response.text)
                self.assertEqual(before + 1, len(calls), 'No silent retry without requested controls')
