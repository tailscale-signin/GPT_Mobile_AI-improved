"""Runtime contract tests: no model, MCP process or network required."""
import ast
import copy
import importlib
import json
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
SOURCE = ROOT / 'gateway_v13.py'
with patch.dict(os.environ, {'MCP_PREWARM_ON_STARTUP': 'false'}):
    # Use the served module, not extracted copies of its functions.
    scope = vars(importlib.import_module('gateway_v13'))


class GatewayRuntimeContractTests(unittest.TestCase):
    def test_delegate_preserves_isolated_client_tools_and_skips_domain_routing(self):
        tool = {'type': 'function', 'function': {'name': 'benchmark_lookup',
                'parameters': {'type': 'object'}}}
        result = {'choices': [{'message': {'tool_calls': [{'id': 'call-1',
                  'function': {'name': 'benchmark_lookup', 'arguments': '{"key":"parcel"}'}}]},
                  'finish_reason': 'tool_calls'}], 'timings': {'predicted_per_second': 42}}
        response = Mock(status_code=200)
        response.json.return_value = result
        dispatch = Mock(return_value=(response, 125))
        callbacks = {
            'configure_llama_model_round': Mock(), 'post_llama_model_round': dispatch,
            'emit_progress': Mock(), 'observe_llama_prompt_cache': Mock(),
            'RECOVER_PLAINTEXT_TOOL_CALLS': True, 'apply_context_guard': Mock(),
        }
        payload = {'model': 'llama', 'messages': [{'role': 'user', 'content': 'Call benchmark_lookup'}],
                   'tools': [tool], 'max_tokens': 128,
                   '_gateway_performance': {'delegated_worker': True}}
        original = copy.deepcopy(payload)
        with patch.dict(scope, callbacks):
            status, data = scope['process_chat_payload'](payload)
        forwarded = dispatch.call_args.args[0]
        self.assertEqual(status, 200)
        self.assertEqual(data, result)
        self.assertEqual(forwarded['tools'], [tool])
        self.assertEqual(forwarded['messages'], original['messages'])
        self.assertEqual(dispatch.call_args.kwargs['job_mode'], 'delegate')
        self.assertNotIn('_gateway_performance', forwarded)
        self.assertEqual(payload, original)

    def test_repository_worker_opt_in_enters_gateway_tool_routing(self):
        isolated = scope['v12_isolated_delegate']
        self.assertTrue(isolated({'delegated_worker': True}))
        self.assertTrue(isolated({'delegated_worker': True, 'allow_gateway_local_tools': False}))
        self.assertFalse(isolated({'delegated_worker': True, 'allow_gateway_local_tools': True}))
        self.assertFalse(isolated({}))
        self.assertTrue(isolated({'delegated_worker': True, 'allow_gateway_local_tools': True, 'client_tool_choice': 'none'}))
        payload = {'model': 'llama', 'messages': [{'role': 'user', 'content': 'Read the repository'}],
                   '_gateway_performance': {'delegated_worker': True, 'allow_gateway_local_tools': True}}
        isolated_round = Mock(side_effect=AssertionError('isolated path'))
        with patch.dict(scope, {'emit_progress': Mock(side_effect=RuntimeError('entered gateway routing')),
                               'v12_delegate_model_round': isolated_round}):
            with self.assertRaisesRegex(RuntimeError, 'entered gateway routing'):
                scope['process_chat_payload'](payload)
        isolated_round.assert_not_called()

    def test_delegate_no_tools_and_plaintext_recovery_respect_supplied_names(self):
        for requested, recovered_name in [('none', 'benchmark_lookup'), ('auto', 'unknown'), ('auto', 'benchmark_lookup')]:
            message = {'content': 'tool markup'}
            response = Mock(status_code=200)
            response.json.return_value = {'choices': [{'message': message}]}
            dispatch = Mock(return_value=(response, 125))
            calls = [{'id': 'call-1', 'function': {'name': recovered_name, 'arguments': '{}'}}]
            callbacks = {'configure_llama_model_round': Mock(), 'post_llama_model_round': dispatch,
                         'emit_progress': Mock(), 'observe_llama_prompt_cache': Mock(),
                         'RECOVER_PLAINTEXT_TOOL_CALLS': True, 'apply_context_guard': Mock(),
                         'extract_plaintext_tool_calls': Mock(return_value=calls),
                         'tool_names': lambda tools: [tool['function']['name'] for tool in tools]}
            with patch.dict(scope, callbacks):
                scope['v12_delegate_model_round'](
                    {'model': 'llama', 'messages': [], 'tool_choice': requested,
                     'tools': [{'function': {'name': 'benchmark_lookup'}}]},
                    {'client_tool_choice': requested})
            self.assertEqual('tool_calls' in message, requested != 'none' and recovered_name == 'benchmark_lookup')
            if requested == 'none':
                self.assertNotIn('tools', dispatch.call_args.args[0])

    def test_buffered_sse_preserves_tools_and_backend_decode_speed(self):
        result = {'choices': [{'message': {'tool_calls': [{'id': 'a', 'function': {'name': 'lookup', 'arguments': '{}'}}]},
                              'finish_reason': 'tool_calls'}],
                  'usage': {'completion_tokens': 6}, 'timings': {'predicted_per_second': 42}}
        chunks = [json.loads(chunk[6:]) for chunk in scope['completion_to_sse'](result) if '[DONE]' not in chunk]
        self.assertTrue(any(chunk['choices'][0]['delta'].get('tool_calls') for chunk in chunks))
        self.assertEqual(chunks[-1]['timings']['predicted_per_second'], 42)
        self.assertEqual(chunks[-1]['usage']['completion_tokens'], 6)

    def test_upstream_error_survives_sse_instead_of_becoming_empty_success(self):
        chunks = list(scope['completion_to_sse']({'error': {'message': 'Software caused connection abort'}}))
        self.assertIn('connection abort', chunks[0])
        self.assertEqual(chunks[-1], 'data: [DONE]\n\n')

    def test_smallest_cap_and_no_mutation(self):
        payload = {'max_tokens': 4096, 'requestedOutputCap': 128,
                   'max_completion_tokens': 256, 'thinking_budget_tokens': 900}
        result = scope['v12_enforce_request_budget'](payload)
        self.assertEqual(result['max_tokens'], 128)
        # A quarter of the cap stays available for the visible answer.
        self.assertEqual(result['thinking_budget_tokens'], 96)
        self.assertNotIn('requestedOutputCap', result)
        self.assertEqual(payload['max_tokens'], 4096)

    def test_invalid_caps(self):
        for value in [True, False, -1, 0, None, 'invalid', float('inf')]:
            self.assertIsNone(scope['v12_positive_int'](value))

    def test_quality(self):
        quality = scope['gateway_result_quality']
        def response(message, finish='stop'):
            return {'choices': [{'message': message, 'finish_reason': finish}]}
        self.assertEqual(quality('completed', response({'content': ''})), 'empty')
        self.assertEqual(quality('completed', response({'content': 'answer'}, 'length')), 'partial')
        self.assertEqual(quality('completed', response({'reasoning_content': 'analysis'})), 'reasoning_only')
        self.assertEqual(quality('completed', response({'tool_calls': [{'id': 'a'}]})), 'tool_calls')
        self.assertEqual(quality('failed', {}), 'error')

    def test_descriptive_progress_preserves_server_message(self):
        event = {'phase': 'tool_progress', 'message': 'Reading source',
                 'tool_name': 'github_read', 'elapsed_seconds': 12,
                 'tool_args': {'path': 'src/main.py', 'token': 'secret'}}
        result = scope['v12_enrich_progress'](event)
        self.assertIn('Reading source', result['message'])
        self.assertIn('main.py', result['message'])
        self.assertIn('12s elapsed', result['message'])
        self.assertNotIn('secret', result['message'])
        self.assertTrue(result['ui']['indeterminate'])

    def test_explicit_no_reasoning_disables_qwen_thinking(self):
        for effort in ('none', 'off'):
            result = scope['v12_enforce_request_budget']({'max_tokens': 128, 'reasoning_effort': effort,
                                                          'chat_template_kwargs': {'enable_thinking': True}})
            self.assertIs(result['chat_template_kwargs']['enable_thinking'], False)

    def test_tool_choice_none_is_a_strict_gateway_fast_path(self):
        source = SOURCE.read_text(encoding="utf-8")
        self.assertIn('strict_no_tool_request = (', source)
        self.assertIn('client_tools = [] if strict_no_tool_request else early_client_tools', source)
        self.assertIn('"explicit tool_choice=none"', source)

    def test_delegated_worker_keeps_isolation_unless_local_tools_are_requested(self):
        source = SOURCE.read_text(encoding="utf-8")
        self.assertIn('headers.get("x-gateway-delegated-worker")', source)
        self.assertIn('or bool(runtime_perf.get("delegated_worker", False))', source)
        self.assertIn('delegated_worker_request = bool(', source)
        self.assertIn('"delegated worker"', source)

    def test_llama_model_dispatch_is_bounded_and_cancel_aware(self):
        source = SOURCE.read_text(encoding="utf-8")
        self.assertIn('llama_model_gate = threading.BoundedSemaphore(LLAMA_SLOT_COUNT)', source)
        self.assertIn('LLAMA_MODEL_QUEUE_TIMEOUT_SECONDS', source)
        self.assertIn('LLAMA_MODEL_READ_TIMEOUT_SECONDS', source)
        self.assertIn('_gateway_cancel_event=cancel_event', source)
        self.assertIn('_gateway_hard_cancel_event=hard_cancel_event', source)
        self.assertIn('cancelled_before_dispatch', source)

    def test_llama_model_round_does_not_use_hour_long_generic_timeout(self):
        # Read the definition itself: other suites install timing wrappers on the shared module.
        source = SOURCE.read_text(encoding='utf-8')
        node = next(item for item in ast.parse(source).body if getattr(item, 'name', None) == 'post_llama_model_round')
        model_round = ast.get_source_segment(source, node)
        self.assertNotIn('timeout=HTTP_TIMEOUT', model_round)
        self.assertIn('LLAMA_MODEL_TIMEOUT_RETRIES', model_round)
        self.assertIn('reset_http_session()', model_round)
        self.assertIn('except TimeoutError:', model_round)

    def test_long_model_work_yields_to_interactive_waiters(self):
        source = SOURCE.read_text(encoding="utf-8")
        start = source.index('def _acquire_llama_model_gate(')
        end = source.index('\ndef _release_llama_model_gate(', start)
        gate = source[start:end]
        self.assertIn('interactive_waiters', gate)
        self.assertIn('if is_long or is_background:', gate)
        self.assertIn('time.sleep(LLAMA_MODEL_GATE_POLL_SECONDS)', gate)


if __name__ == '__main__':
    unittest.main()
