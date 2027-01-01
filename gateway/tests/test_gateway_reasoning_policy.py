import concurrent.futures
import unittest

from v14.reasoning_policy import POLICIES, ReasoningLedger, ReasoningLimitError, needs_review


class ReasoningPolicyTests(unittest.TestCase):
    def test_exact_ceilings(self):
        self.assertEqual([0, 4000, 16000, 32000, 64000, 256000, 1000000],
                         [p.ceiling for p in POLICIES.values()])

    def test_reader_cap_includes_hidden_tokens_and_protects_writer(self):
        from v14.reasoning_policy import research_reader
        ledger = ReasoningLedger('ultra')
        request = dict(max_tokens=8192)
        token = research_reader.set(True)
        try:
            ledger.prepare(request, 65536)
            self.assertEqual(4096, request['max_tokens'])
            self.assertEqual(4096, ledger.reserve('reader', {'max_tokens': 65536}))
        finally:
            research_reader.reset(token)
        request = dict(max_tokens=8192)
        ledger.prepare(request, 65536)
        self.assertGreater(request['max_tokens'], 8192)
        self.assertGreater(ledger.reader_capacity(8192), 6)
        remaining = 4 * (8192 + 1000000 // 24) + 4096
        used = [{'reasoning_reserved_tokens': 1000000 - remaining}]
        ledger = ReasoningLedger('ultra', used)
        self.assertEqual(1, ledger.reader_capacity(8192))
        ledger.reserve('reader', {'max_tokens': 4096})
        self.assertEqual(0, ledger.reader_capacity(8192))

    def test_instant_disables_without_reserving(self):
        ledger = ReasoningLedger('instant')
        request = {'max_tokens': 512, 'reasoning_budget_tokens': 100}
        self.assertEqual(0, ledger.reserve('a', request))
        self.assertEqual(512, request['max_tokens'])
        self.assertFalse(request['chat_template_kwargs']['enable_thinking'])
        self.assertNotIn('reasoning_budget_tokens', request)

    def test_instant_disables_thinking_preserving_unrelated_options(self):
        request = {'max_tokens': 128, 'chat_template_kwargs': {'enable_thinking': True, 'preserve_reasoning': True},
                   'reasoning_budget_tokens': 64}
        self.assertEqual(0, ReasoningLedger('instant').reserve('a', request))
        self.assertFalse(request['chat_template_kwargs']['enable_thinking'])
        self.assertTrue(request['chat_template_kwargs']['preserve_reasoning'])
        self.assertNotIn('reasoning_budget_tokens', request)

    def test_unknown_usage_is_charged_and_reported_usage_released(self):
        ledger = ReasoningLedger('fast')
        ledger.reserve('a', {'max_tokens': 1000})
        ledger.settle('a', None)
        ledger.reserve('b', {'max_tokens': 1000})
        ledger.settle('b', 200)
        self.assertEqual(2800, ledger.remaining)
        request = {'max_tokens': 5000}
        self.assertEqual(2800, ledger.reserve('c', request))
        self.assertEqual(2800, request['max_tokens'])
        with self.assertRaises(ReasoningLimitError):
            ledger.reserve('d', {})

    def test_concurrent_reservations_share_ceiling(self):
        ledger = ReasoningLedger('fast')
        def reserve(i):
            try:
                return ledger.reserve(str(i), {'max_tokens': 500})
            except ReasoningLimitError:
                return 0
        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
            self.assertEqual(4000, sum(pool.map(reserve, range(32))))

    def test_restored_unknown_invocations_remain_charged(self):
        ledger = ReasoningLedger('fast', [{'reasoning_reserved_tokens': 1000},
                                          {'reasoning_reserved_tokens': 1000, 'reasoning_tokens': 100}])
        self.assertEqual(2900, ledger.remaining)

    def test_context_and_review_are_independent(self):
        ledger = ReasoningLedger('ultra')
        request = {'max_tokens': 512}
        ledger.prepare(request, 8192)
        self.assertLessEqual(request['max_tokens'], 8192 // 3)
        self.assertEqual(1000000, ledger.remaining)
        self.assertFalse(needs_review([{'role': 'user', 'content': 'Hello'}]))
        self.assertTrue(needs_review([{'role': 'user', 'content': 'Investigate the failure'}]))

    def test_backend_overrun_is_rejected(self):
        ledger = ReasoningLedger('fast')
        ledger.reserve('a', {'max_tokens': 100})
        with self.assertRaises(ReasoningLimitError):
            ledger.settle('a', 101)

    def test_text_review_is_selective_and_cancellable(self):
        from unittest.mock import Mock, patch
        from threading import Event
        from v14.reasoning_policy import run_text

        runtime = Mock()
        runtime.v12_delegate_model_round.return_value = (200, {
            'choices': [{'message': {'content': 'Answer'}}]})
        payload = {'messages': [{'role': 'user', 'content': 'Hello'}]}
        contract = {'level': 'ultra'}
        with patch('v14.exclusive_contract.text_round_settings', return_value={}), \
                patch('v14.exclusive_tools.verify_answer') as review:
            status, _ = run_text(runtime, payload, contract, Mock(), lambda: True, None, None, None)
            self.assertEqual(200, status)
            review.assert_not_called()
            cancelled = Event()
            cancelled.set()
            with self.assertRaises(InterruptedError):
                run_text(runtime, payload, contract, Mock(), lambda: True, cancelled, None, None)
        self.assertEqual(1, runtime.v12_delegate_model_round.call_count)

    def test_resumed_draft_skips_initial_generation(self):
        from unittest.mock import Mock, patch
        from v14.reasoning_policy import run_text
        runtime = Mock()
        draft = {'choices': [{'message': {'content': 'Saved answer'}}]}
        payload = {'messages': [{'role': 'user', 'content': 'Investigate this result'}]}
        with patch('v14.exclusive_contract.text_round_settings'), \
                patch('v14.exclusive_tools.verify_answer', return_value=(200, draft)) as verify:
            status, result = run_text(runtime, payload, {'level': 'high'}, Mock(), lambda: True,
                                      None, None, None, checkpoint=draft)
        self.assertEqual((200, draft), (status, result))
        runtime.v12_delegate_model_round.assert_not_called()
        self.assertEqual(draft, verify.call_args.args[3])

    def test_specialists_use_qualified_slots_and_preserve_context(self):
        from contextvars import ContextVar
        from threading import Barrier
        from types import SimpleNamespace
        from unittest.mock import patch
        from v14.exclusive_tools import specialist_synthesis
        marker = ContextVar('test_marker', default=None)
        barrier = Barrier(2, timeout=3)
        class Runtime:
            selected_model_scheduler = SimpleNamespace(slots=2)
            def v12_delegate_model_round(self, request, settings, *args):
                self.assert_context()
                if settings['request_role'] == 'exclusive-specialist':
                    barrier.wait()
                return 200, {'choices': [{'message': {'content': 'Reviewed'}}]}
            def assert_context(self):
                if marker.get() != 'bound':
                    raise AssertionError('Execution context was lost')
        receipts = []
        token = marker.set('bound')
        try:
            with patch('v14.exclusive_contract.text_round_settings', return_value={}):
                result = specialist_synthesis(Runtime(), {'model': 'local'}, [],
                    {'choices': [{'message': {'content': 'Draft'}}]}, {'level': 'ultra'},
                    lambda kind, value: receipts.append((kind, value)), lambda: True, None, None, None)
        finally:
            marker.reset(token)
        self.assertEqual('Reviewed', result['choices'][0]['message']['content'])
        self.assertEqual({1, 2}, {value['index'] for kind, value in receipts if kind == 'agent'})
