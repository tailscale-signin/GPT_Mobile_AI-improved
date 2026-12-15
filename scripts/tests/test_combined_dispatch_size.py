import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from scripts.tests.test_chat_method_size import executable_fixture

SPEC = importlib.util.spec_from_file_location('dispatch_size', Path(__file__).parents[1] / 'check_research_dispatch_size.py')
SIZE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SIZE)


class CombinedDispatchSizeTest(unittest.TestCase):
    def test_restored_task_policy_and_its_continuations_respect_packaged_limit(self):
        repository = 'Ldev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl'
        required = {
            repository + ';': {'executePreparedRequest': 8},
            SIZE.COMBINED_PLANNER + ';': {'prepare': 8, 'freezeAndPersist': 8, 'persistFrozenHandoff': 8},
            'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunner;': {'executeLoop': 8},
            'Ldev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver;': {'resolve': 8},
            'Ldev/chungjungsoo/gptmobile/data/research/ResearchSourceIndexer;': {'index': 8},
            'Ldev/chungjungsoo/gptmobile/data/benchmark/BenchmarkRunner;': {'runOnce': 8},
            'Ldev/chungjungsoo/gptmobile/data/benchmark/BenchmarkCaseExecution;': {'generate': 8, 'accept': 8, 'validate': 8},
            'Ldev/chungjungsoo/gptmobile/data/agent/provider/LiteRtLmAdapter$openSession$3$streamPlannedRound$1;': {'invokeSuspend': 8},
            SIZE.COMPATIBLE_ADAPTER + '$openSession$4$streamRound$1;': {'invokeSuspend': 8},
            'Ldev/chungjungsoo/gptmobile/data/accounting/InvocationLedger$wrap$2$streamRound$1;': {'invokeSuspend': 8},
            'Ldev/chungjungsoo/gptmobile/data/accounting/InvocationRoundAccounting;': {'observe': 8, 'finish': 8},
        }
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / 'dispatch.apk'
            for owner, method in (
                (repository + '$streamPrimaryAnswer$4;', 'invokeSuspend$streamPrimaryAnswerDelivery'),
                (SIZE.COMPATIBLE_ADAPTER + ';', 'openSession$buildRoundMessages'),
                (repository + ';', 'restoreGitHubTaskExecutionPolicy'),
                (repository + ';', 'access$restoreGitHubTaskExecutionPolicy'),
                (repository + '$restoreGitHubTaskExecutionPolicy$1;', 'invokeSuspend'),
                (SIZE.COMBINED_PLANNER + ';', 'freezeAndPersistEvidence'),
                (SIZE.COMBINED_PLANNER + ';', 'freezeAndPersistSnapshot'),
                (SIZE.COMBINED_PLANNER + '$FutureExtractedPhase;', 'invokeSuspend'),
            ):
                for units, rejected in ((16382, False), (16383, True)):
                    with self.subTest(owner=owner, method=method, code_units=units):
                        definitions = {descriptor: dict(methods) for descriptor, methods in required.items()}
                        definitions.setdefault(owner, {})[method] = units
                        with ZipFile(apk, 'w') as archive:
                            archive.writestr('classes.dex', executable_fixture(definitions))
                        output = io.StringIO()
                        with patch('sys.argv', ['check_research_dispatch_size.py', str(apk)]), contextlib.redirect_stdout(output):
                            if rejected:
                                with self.assertRaisesRegex(SystemExit, 'Dispatch coroutine exceeds the code-unit gate') as raised:
                                    SIZE.main()
                                self.assertIn(method + ' (16383 units)', str(raised.exception))
                            else:
                                SIZE.main()
                        report = json.loads(output.getvalue())
                        self.assertEqual(16383, report['max_code_units'])
                        self.assertEqual({
                            'dex': 'classes.dex', 'class': owner, 'method': method,
                            'code_units': units, 'dex_instruction_bytes': units * 2,
                        }, report['methods'][0])

    def test_real_invocation_accounting_stages_are_included_and_required(self):
        ledger = 'Ldev/chungjungsoo/gptmobile/data/accounting/InvocationLedger$wrap$2$streamRound$1;'
        accounting = 'Ldev/chungjungsoo/gptmobile/data/accounting/InvocationRoundAccounting;'
        rows = [{'class': ledger, 'method': 'invokeSuspend'},
                {'class': accounting, 'method': 'observe'},
                {'class': accounting, 'method': 'finish'}]
        for row in rows:
            self.assertTrue(SIZE.is_dispatch_method(row['class'], row['method']))
        SIZE.require_invocation_accounting(rows)
        for missing in range(len(rows)):
            with self.assertRaisesRegex(ValueError, 'actual invocation accounting'):
                SIZE.require_invocation_accounting(rows[:missing] + rows[missing + 1:])

    def test_all_real_suspend_stages_are_guarded(self):
        for method in ('prepare', 'freezeAndPersist', 'persistFrozenHandoff', 'access$freezeAndPersist', 'access$persistFrozenHandoff'):
            self.assertTrue(SIZE.is_dispatch_method(SIZE.COMBINED_PLANNER + ';', method))

    def test_generated_state_machines_and_nested_lambdas_are_guarded(self):
        for stage in ('prepare', 'freezeAndPersist', 'persistFrozenHandoff'):
            self.assertTrue(SIZE.is_dispatch_method(SIZE.COMBINED_PLANNER + '$' + stage + '$1;', 'invokeSuspend'))
            self.assertTrue(SIZE.is_dispatch_method(SIZE.COMBINED_PLANNER + '$' + stage + '$assembled$1;', 'invokeSuspend'))

    def test_local_inference_planning_and_execution_are_guarded(self):
        prefix = 'Ldev/chungjungsoo/gptmobile/data/agent/provider/LiteRtLmAdapter'
        for descriptor, method in (
            (prefix + '$openSession$3$streamPlannedRound$1;', 'invokeSuspend'),
            (prefix + '$openSession$3$streamPlannedRound$1;', 'invokeSuspend$runInference'),
            (prefix + '$openSession$3$streamPlannedRound$1$runInference$2$1;', 'invokeSuspend'),
            (prefix + '$openSession$3$streamPlannedRound$1$runInference$2$1;', 'invokeSuspend$generateReply'),
        ):
            self.assertTrue(SIZE.is_dispatch_method(descriptor, method))

    def test_compatible_streaming_and_extracted_request_stages_are_guarded(self):
        for descriptor, method in (
            (SIZE.COMPATIBLE_ADAPTER + '$openSession$4$streamRound$1;', 'invokeSuspend'),
            (SIZE.COMPATIBLE_ADAPTER + ';', 'openSession$requestConfiguration'),
            (SIZE.COMPATIBLE_ADAPTER + ';', 'openSession$completionRequest'),
            (SIZE.COMPATIBLE_ADAPTER + ';', 'streamGroqAttempt'),
            (SIZE.COMPATIBLE_ADAPTER + '$streamGroqAttempt$2$1;', 'invokeSuspend'),
        ):
            self.assertTrue(SIZE.is_dispatch_method(descriptor, method))

    def test_packaged_gate_requires_the_actual_compatible_streaming_coroutine(self):
        local = {'class': 'Ldev/chungjungsoo/gptmobile/data/agent/provider/LiteRtLmAdapter$openSession$3$streamPlannedRound$1;',
                 'method': 'invokeSuspend'}
        compatible = {'class': SIZE.COMPATIBLE_ADAPTER + '$openSession$4$streamRound$1;',
                      'method': 'invokeSuspend'}
        SIZE.require_provider_coroutines([local, compatible])
        for wrapper in (
            {'class': SIZE.COMPATIBLE_ADAPTER + '$streamGroqAttempt$1;', 'method': 'invokeSuspend'},
            {'class': compatible['class'], 'method': 'invoke'},
            {'class': SIZE.COMPATIBLE_ADAPTER + ';', 'method': 'streamRound'},
        ):
            with self.assertRaisesRegex(ValueError, 'OpenAI-compatible streaming'):
                SIZE.require_provider_coroutines([local, wrapper])
        with self.assertRaisesRegex(ValueError, 'local inference planning'):
            SIZE.require_provider_coroutines([compatible])

    def test_guard_uses_art_code_units_and_does_not_match_unrelated_names(self):
        self.assertEqual(16383, SIZE.ART_CODE_UNIT_LIMIT)
        self.assertTrue(SIZE.is_dispatch_method(SIZE.COMBINED_PLANNER + ';', 'prepareFallback'))
        self.assertFalse(SIZE.is_dispatch_method('Lother/Planner;', 'prepare'))
