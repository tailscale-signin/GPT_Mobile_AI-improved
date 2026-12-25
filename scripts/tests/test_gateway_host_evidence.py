from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import py_compile
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from scripts.check_gateway_generation import validate_host_execution
from scripts.validation import qualify_gateway_host_evidence as qualifier


class GatewayHostEvidenceTest(unittest.TestCase):
    @contextmanager
    def checkout(self, discovery=''):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            runner = root / 'scripts/validation/qualify_gateway_host_evidence.py'
            runner.parent.mkdir(parents=True)
            shutil.copyfile(qualifier.__file__, runner)
            runtime = root / 'support/runtime_fixture.py'
            runtime.parent.mkdir()
            runtime.write_text('VALUE = 1\n')
            tests = root / 'gateway/tests'
            tests.mkdir(parents=True)
            (tests / 'shared_fixture.py').write_text('from support.runtime_fixture import VALUE\n')
            test = tests / 'test_selected_fixture.py'
            test.write_text('import unittest\nimport sys\nfrom pathlib import Path\n'
                            'ROOT = Path(__file__).resolve().parents[2]\n'
                            'sys.path.insert(0, str(ROOT))\nfrom shared_fixture import VALUE\n' + discovery + '\n'
                            'class SelectedCase(unittest.TestCase):\n'
                            '    def test_value(self):\n        self.assertEqual(1, VALUE)\n')
            inputs = {str(path.relative_to(root)): hashlib.sha256(path.read_bytes()).hexdigest()
                      for path in (runtime, test)}
            row = {'test': str(test.relative_to(root)), 'case': 'test_value', 'sha256': inputs}
            ledger = root / 'docs/architecture/gateway-20-intelligence-10.json'
            ledger.parent.mkdir(parents=True)
            ledger.write_text(json.dumps({'host_evidence': {'case': row, 'same-execution': dict(row)}}))
            subprocess.run(['git', 'init', '-q'], cwd=root, check=True, capture_output=True)
            subprocess.run(['git', 'add', '.'], cwd=root, check=True, capture_output=True)
            subprocess.run(['git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                            'commit', '-qm', 'Evidence fixture'], cwd=root, check=True, capture_output=True)
            yield root, runner, runtime, ledger

    def execute(self, root, runner, *ids):
        output = root / 'result.json'
        args = [sys.executable, str(runner), '--output', str(output)]
        for key in ids or ('case',):
            args += ['--evidence-id', key]
        process = subprocess.run(args, cwd=root, text=True, capture_output=True, timeout=30)
        self.assertTrue(output.is_file(), process.stdout + process.stderr)
        return process, json.loads(output.read_text())

    def assert_cannot_promote(self, root, receipt):
        candidate = dict(receipt, outcome='PASSED')
        case = receipt['cases']['case']
        item = {'test': case['test'], 'case': case['case'], 'sha256': receipt['source_hashes']}
        with self.assertRaisesRegex(ValueError, 'successful unchanged execution'):
            validate_host_execution('case', item, candidate, lambda path: root / path)

    def test_rerun_never_overwrites_a_receipt_or_its_log_before_validation(self):
        for existing_name in ('result.json', 'result.log'):
            with self.subTest(existing_name=existing_name), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                ledger = root / 'ledger.json'
                ledger.write_text(json.dumps({'host_evidence': {'case': {}}}))
                existing = root / existing_name
                existing.write_text('retained immutable observation')
                with patch.object(qualifier, 'ROOT', root), patch.object(qualifier, 'LEDGER', ledger), \
                        patch.object(qualifier.unittest, 'TestLoader') as loader:
                    with self.assertRaisesRegex(ValueError, 'receipts are immutable'):
                        qualifier.run(['case'], root / 'result.json')
                    loader.assert_not_called()
                self.assertEqual('retained immutable observation', existing.read_text())

    def test_fresh_execution_binds_sibling_and_external_runtime_sources_once(self):
        with self.checkout() as (root, runner, runtime, ledger):
            ledger_hash = hashlib.sha256(ledger.read_bytes()).hexdigest()
            process, receipt = self.execute(root, runner, 'case', 'same-execution')
            self.assertEqual(0, process.returncode, process.stdout + process.stderr)
            self.assertEqual('PASSED', receipt['outcome'])
            self.assertEqual(1, receipt['tests_run'])
            self.assertEqual(2, len(receipt['cases']))
            self.assertEqual([], receipt['changed_inputs'])
            self.assertEqual([], receipt['unbound_repository_modules'])
            self.assertIn('gateway/tests/shared_fixture.py', receipt['source_hashes'])
            self.assertEqual(hashlib.sha256(runtime.read_bytes()).hexdigest(), receipt['source_hashes']['support/runtime_fixture.py'])
            self.assertEqual(ledger_hash, receipt['selection_ledger']['sha256'])
            self.assertNotIn(str(ledger.relative_to(root)), receipt['source_hashes'])
            self.assertEqual(receipt['source_revision'], receipt['ending_source_revision'])
            self.assertIn('External dependencies are outside this hash qualification', receipt['dependency_scope'])

    def test_source_change_during_import_cannot_certify_the_new_source(self):
        with self.checkout("(ROOT / 'support/runtime_fixture.py').write_text('VALUE = 0\\n')") as (root, runner, runtime, _):
            imported_hash = hashlib.sha256(runtime.read_bytes()).hexdigest()
            process, receipt = self.execute(root, runner)
            self.assertEqual(1, process.returncode, process.stdout + process.stderr)
            self.assertEqual('PASSED', receipt['cases']['case']['outcome'])
            self.assertEqual('FAILED', receipt['outcome'])
            self.assertEqual(['support/runtime_fixture.py'], receipt['changed_inputs'])
            self.assertEqual(imported_hash, receipt['source_hashes']['support/runtime_fixture.py'])
            self.assertNotEqual(hashlib.sha256(runtime.read_bytes()).hexdigest(), imported_hash)

    def test_repeated_run_rejects_preloaded_test_and_runtime_modules(self):
        with self.checkout() as (root, runner, _, _):
            script = '''import importlib.util
from pathlib import Path
spec = importlib.util.spec_from_file_location('evidence_runner', 'scripts/validation/qualify_gateway_host_evidence.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
assert module.run(['case'], Path('first.json')) == 0
Path('support/runtime_fixture.py').write_text('VALUE = 0\\n')
try:
    module.run(['case'], Path('second.json'))
except ValueError as error:
    assert 'already imported' in str(error), error
    assert 'test_selected_fixture' in str(error), error
    assert 'support.runtime_fixture' in str(error), error
else:
    raise AssertionError('Reused Python modules incorrectly qualified')
assert not Path('second.json').exists()
assert not Path('second.log').exists()
'''
            process = subprocess.run([sys.executable, '-c', script], cwd=root, text=True, capture_output=True, timeout=30)
            self.assertEqual(0, process.returncode, process.stdout + process.stderr)
            self.assertEqual('PASSED', json.loads((root / 'first.json').read_text())['outcome'])

    def test_new_repository_module_imported_after_snapshot_cannot_qualify(self):
        discovery = ("(ROOT / 'support/new_runtime.py').write_text('NEW_VALUE = 1\\n')\n"
                     "from support.new_runtime import NEW_VALUE\nsys.modules.pop('support.new_runtime')")
        with self.checkout(discovery) as (root, runner, _, _):
            process, receipt = self.execute(root, runner)
            self.assertEqual(1, process.returncode, process.stdout + process.stderr)
            self.assertEqual('PASSED', receipt['cases']['case']['outcome'])
            self.assertEqual('FAILED', receipt['outcome'])
            self.assertEqual(['support/new_runtime.py'], receipt['unbound_repository_modules'])
            self.assertNotIn('support/new_runtime.py', receipt['source_hashes'])
            self.assert_cannot_promote(root, receipt)

    def test_revision_change_during_import_cannot_become_the_starting_revision(self):
        discovery = ("import subprocess\nsubprocess.run(['git', '-c', 'user.name=Fixture', "
                     "'-c', 'user.email=fixture@example.invalid', 'commit', '--allow-empty', "
                     "'-qm', 'Concurrent revision'], cwd=ROOT, check=True)")
        with self.checkout(discovery) as (root, runner, _, _):
            original = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
            process, receipt = self.execute(root, runner)
            self.assertEqual(1, process.returncode, process.stdout + process.stderr)
            self.assertEqual(original, receipt['source_revision'])
            self.assertNotEqual(original, receipt['ending_source_revision'])
            self.assertEqual([], receipt['changed_inputs'])
            self.assertEqual('PASSED', receipt['cases']['case']['outcome'])
            self.assertEqual('FAILED', receipt['outcome'])
            self.assert_cannot_promote(root, receipt)

    def test_stale_bytecode_cannot_substitute_for_admitted_source(self):
        with self.checkout() as (root, runner, runtime, _):
            timestamp = runtime.stat()
            py_compile.compile(str(runtime), doraise=True)
            runtime.write_text('VALUE = 0\n')
            os.utime(runtime, ns=(timestamp.st_atime_ns, timestamp.st_mtime_ns))
            control = subprocess.run([sys.executable, '-c', 'from support.runtime_fixture import VALUE; assert VALUE == 1'],
                                     cwd=root, text=True, capture_output=True, timeout=30)
            self.assertEqual(0, control.returncode, control.stdout + control.stderr)
            process, receipt = self.execute(root, runner)
            self.assertEqual(1, process.returncode, process.stdout + process.stderr)
            self.assertEqual('FAILED', receipt['cases']['case']['outcome'])
            self.assertEqual('FAILED', receipt['outcome'])
            self.assertEqual([], receipt['changed_inputs'])

    def test_selection_ledger_change_during_discovery_is_retained_as_failed(self):
        discovery = "(ROOT / 'docs/architecture/gateway-20-intelligence-10.json').write_text('{}')"
        with self.checkout(discovery) as (root, runner, _, ledger):
            original_hash = hashlib.sha256(ledger.read_bytes()).hexdigest()
            process, receipt = self.execute(root, runner)
            self.assertEqual(1, process.returncode, process.stdout + process.stderr)
            self.assertEqual('FAILED', receipt['outcome'])
            self.assertEqual([str(ledger.relative_to(root))], receipt['changed_inputs'])
            self.assertEqual(original_hash, receipt['selection_ledger']['sha256'])
            self.assertEqual('PASSED', receipt['cases']['case']['outcome'])

    def test_discovery_failure_retains_an_unexecuted_case_and_immutable_log(self):
        with self.checkout("raise RuntimeError('discovery fixture failure')") as (root, runner, _, _):
            process, receipt = self.execute(root, runner)
            self.assertEqual(1, process.returncode, process.stdout + process.stderr)
            self.assertEqual('FAILED', receipt['outcome'])
            self.assertEqual(0, receipt['tests_run'])
            self.assertEqual('NOT_EXECUTED', receipt['cases']['case']['outcome'])
            self.assertIn('did not resolve to one executable test', receipt['discovery_error'])
            log = root / receipt['log']['path']
            self.assertEqual(receipt['log']['sha256'], hashlib.sha256(log.read_bytes()).hexdigest())
