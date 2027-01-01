import contextlib
import io
import pathlib
import subprocess
import tempfile
import unittest
from unittest import mock

from gateway import check_gateway


class GatewayCheckTest(unittest.TestCase):
    def test_timeout_preserves_partial_diagnostics_and_is_a_failure(self):
        for output in ('test_waiting ...\nThread blocked', b'test_waiting ...\nThread blocked\xff'):
            with self.subTest(output=output), mock.patch.object(check_gateway.subprocess, 'run', side_effect=subprocess.TimeoutExpired('suite', 120, output=output)):
                captured = io.StringIO()
                with contextlib.redirect_stdout(captured):
                    passed = check_gateway.run_suite(pathlib.Path('gateway'), 'test_gateway_v14*.py')
                self.assertFalse(passed)
                self.assertIn('FAILED (suite exceeded 120s)', captured.getvalue())
                self.assertIn('test_waiting ...\nThread blocked', captured.getvalue())

    def test_a_test_failure_remains_a_failure_with_its_output(self):
        result = subprocess.CompletedProcess('suite', 1, stdout='FAIL: test_regression\nRan 1 test\nFAILED (failures=1)\n')
        with mock.patch.object(check_gateway.subprocess, 'run', return_value=result), contextlib.redirect_stdout(io.StringIO()) as captured:
            self.assertFalse(check_gateway.run_suite(pathlib.Path('gateway'), 'test_gateway_v14*.py'))
        self.assertIn('FAIL: test_regression', captured.getvalue())

    def test_required_receipt_qualification_is_scheduled_exactly_once(self):
        root = pathlib.Path(check_gateway.__file__).resolve().parent
        suites = check_gateway.suite_patterns(root)
        self.assertTrue((root / 'tests' / check_gateway.RECEIPT_QUALIFICATION_SUITE).is_file())
        self.assertEqual(1, suites.count(check_gateway.RECEIPT_QUALIFICATION_SUITE))
        for required in ('test_retrieval_local.py', 'test_retrieval_comparison.py',
                         'test_mesh_managed.py', 'test_mesh_downloads.py', 'test_mesh_blender.py',
                         'test_image_marketplace.py', 'test_image_install_recovery.py',
                         'test_image_model_discovery.py', 'test_image_tool_catalog.py',
                         'test_image_dispatch_binding.py', 'test_network_image_access.py'):
            self.assertTrue((root / 'tests' / required).is_file())
            self.assertEqual(1, suites.count(required))
        self.assertEqual(len(set(suites)), len(suites))
        self.assertEqual(check_gateway.STRESS_SUITE, suites[-1])

    def test_empty_discovery_is_a_failure_even_with_successful_process_exit(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            (root / 'tests').mkdir()
            with contextlib.redirect_stdout(io.StringIO()) as captured:
                passed = check_gateway.run_suite(root, check_gateway.RECEIPT_QUALIFICATION_SUITE)
            self.assertFalse(passed)
            self.assertIn('no executed tests reported', captured.getvalue())
            self.assertIn('Ran 0 tests', captured.getvalue())

    def test_required_receipt_suite_rejects_skips_and_expected_failures(self):
        for decorator, body in (("@unittest.skip('unqualified')", 'pass'),
                                ('@unittest.expectedFailure', 'self.fail()')):
            for include_pass in (False, True):
                with self.subTest(decorator=decorator, include_pass=include_pass), tempfile.TemporaryDirectory() as folder:
                    root = pathlib.Path(folder)
                    tests = root / 'tests'
                    tests.mkdir()
                    source = ('import unittest\nclass Example(unittest.TestCase):\n'
                              f'    {decorator}\n    def test_unqualified(self):\n        {body}\n')
                    if include_pass:
                        source += '    def test_pass(self):\n        pass\n'
                    (tests / check_gateway.RECEIPT_QUALIFICATION_SUITE).write_text(source, encoding='utf-8')
                    with contextlib.redirect_stdout(io.StringIO()) as captured:
                        passed = check_gateway.run_suite(root, check_gateway.RECEIPT_QUALIFICATION_SUITE)
                    self.assertFalse(passed)
                    self.assertIn('required receipt tests did not all pass', captured.getvalue())

    def test_required_receipt_pass_and_optional_suite_skip_keep_their_contract(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            tests = root / 'tests'
            tests.mkdir()
            (tests / check_gateway.RECEIPT_QUALIFICATION_SUITE).write_text(
                'import unittest\nclass Example(unittest.TestCase):\n    def test_pass(self):\n        pass\n',
                encoding='utf-8')
            (tests / 'test_gateway_optional.py').write_text(
                'import unittest\nclass Example(unittest.TestCase):\n'
                '    @unittest.skip("platform")\n    def test_optional(self):\n        pass\n',
                encoding='utf-8')
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertTrue(check_gateway.run_suite(root, check_gateway.RECEIPT_QUALIFICATION_SUITE))
                self.assertTrue(check_gateway.run_suite(root, 'test_gateway_optional.py'))

    def test_nonempty_real_suite_remains_successful(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            tests = root / 'tests'
            tests.mkdir()
            (tests / 'test_gateway_fixture.py').write_text(
                'import unittest\nclass Example(unittest.TestCase):\n'
                '    def test_example(self):\n        self.assertTrue(True)\n',
                encoding='utf-8')
            with contextlib.redirect_stdout(io.StringIO()) as captured:
                passed = check_gateway.run_suite(root, 'test_gateway_fixture.py')
            self.assertTrue(passed)
            self.assertIn('Ran 1 test', captured.getvalue())
