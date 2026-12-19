"""The isolated integrity gate must execute every current producer-bound control."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import test_gitleaks_model_pin as controls
import test_secret_history_integrity as integrity


class SecretHistoryIntegrityInputsTest(unittest.TestCase):
    def copy_inputs(self, destination, omitted=None):
        for relative in integrity.INPUTS:
            if relative == omitted:
                continue
            target = destination / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes((integrity.ROOT / relative).read_bytes())

    def run_path_preflight(self, destination):
        environment = controls.isolated_environment()
        controls.quiet(['git', 'init', '--quiet', '--template='], destination, environment)
        controls.quiet(['git', 'add', '--all'], destination, environment)
        controls.quiet(['git', '-c', 'commit.gpgsign=false', 'commit', '--quiet',
                        '-m', 'Isolated scanner inputs'], destination, environment)
        # Ignore ambient Python paths so the real checkout cannot fill a missing
        # dependency in the isolated integrity fixture.
        return subprocess.run(
            [sys.executable, '-I', 'scripts/scan_secrets.py', '--history-paths'],
            cwd=destination, env=environment, capture_output=True, text=True, timeout=10)

    def test_isolated_inputs_execute_production_secret_path_preflight(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.copy_inputs(root)
            result = self.run_path_preflight(root)
        self.assertEqual(0, result.returncode, result.stderr)

    def test_missing_shared_scanner_dependency_fails_isolated_preflight(self):
        for omitted in ['gateway/v14/engineering_secret_scan.py', 'gateway/v14/execution_binding.py']:
            with self.subTest(path=omitted), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                self.copy_inputs(root, omitted=omitted)
                result = self.run_path_preflight(root)
                self.assertNotEqual(0, result.returncode)
                self.assertIn('ModuleNotFoundError', result.stderr)

    def test_isolated_inputs_generate_every_exact_kotlin_receipt_control(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.copy_inputs(root)
            with mock.patch.object(controls, 'ROOT', root):
                cases = controls.kotlin_api_dependency_cases('0' * 64)
            self.assertEqual(8 * len(controls.KOTLIN_API_EVIDENCE), len(cases))
            self.assertEqual({path for path, _key in controls.KOTLIN_API_EVIDENCE},
                             {case[1] for case in cases if case[3] == 0})
            self.assertEqual(len(controls.KOTLIN_API_EVIDENCE), sum(case[3] == 0 for case in cases))

    def test_omitting_any_required_receipt_cannot_generate_passing_controls(self):
        for relative, _key in controls.KOTLIN_API_EVIDENCE:
            with self.subTest(path=relative), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                self.copy_inputs(root, omitted=relative)
                with mock.patch.object(controls, 'ROOT', root), self.assertRaises(FileNotFoundError):
                    controls.kotlin_api_dependency_cases('0' * 64)

    def test_copied_receipts_still_have_to_match_the_verified_dependency_pin(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.copy_inputs(root)
            relative, key = controls.KOTLIN_API_EVIDENCE[0]
            target = root / relative
            receipt = json.loads(target.read_text())
            receipt[key][controls.KOTLIN_API_ARTIFACT] = '0' * 64
            target.write_text(json.dumps(receipt))
            with mock.patch.object(controls, 'ROOT', root), \
                    self.assertRaisesRegex(ValueError, 'kotlin_api_dependency_receipt_mismatch'):
                controls.kotlin_api_dependency_cases('0' * 64)

    def test_isolated_inputs_generate_every_pr_repair_log_label_control(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.copy_inputs(root)
            with mock.patch.object(controls, 'ROOT', root):
                cases = controls.pr_repair_log_label_cases('0' * 64)
            self.assertEqual(10, len(cases))
            self.assertEqual(1, sum(case[3] == 0 for case in cases))
            self.assertEqual(controls.PR_REPAIR_EVIDENCE_PATH, cases[0][1])

    def test_omitting_pr_repair_evidence_cannot_generate_passing_controls(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.copy_inputs(root, omitted=controls.PR_REPAIR_EVIDENCE_PATH)
            with mock.patch.object(controls, 'ROOT', root), self.assertRaises(FileNotFoundError):
                controls.pr_repair_log_label_cases('0' * 64)

    def test_pr_repair_log_label_requires_the_recorded_successful_job(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.copy_inputs(root)
            target = root / controls.PR_REPAIR_EVIDENCE_PATH
            evidence = json.loads(target.read_text())
            observations = evidence['hostedTimeoutFollowup']['uiAssemblyTimeout']['review']['observations']
            selected = next(row for row in observations if row['label'] == 'a20-apk-success')
            selected['job'] += 1
            target.write_text(json.dumps(evidence, indent=2) + '\n')
            with mock.patch.object(controls, 'ROOT', root), \
                    self.assertRaisesRegex(ValueError, 'pr_repair_log_label_provenance'):
                controls.pr_repair_log_label_cases('0' * 64)


if __name__ == '__main__':
    unittest.main()
