"""The isolated integrity gate must execute every current producer-bound control."""
import json
from pathlib import Path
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


if __name__ == '__main__':
    unittest.main()
