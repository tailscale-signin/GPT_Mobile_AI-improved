import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from scripts.check_device_signoff import CHECKS, validate
from scripts.check_release_scope import feature_paths

ROOT = Path(__file__).resolve().parents[2]
SHA = 'f' * 40


class ReviewQualificationTests(unittest.TestCase):
    def test_grouped_scope_never_grants_neighboring_files(self):
        def expand(folder, names):
            return list(feature_paths({"featurePaths": {folder: names}}))
        self.assertEqual(["app/studio/output.kt"], expand("app/studio", ["output.kt"]))
        for folder, names in (("app/studio", ["*"]), ("app/studio", ["../unsafe"]), ("app/studio", ["next/"]),
                              ("/tmp", ["name"]), ("app/../outside", ["extra"]), ("app/studio", [])):
            self.assertRaises(ValueError, expand, folder, names)

    def test_hardware_signoff_is_revision_specific_and_complete(self):
        sample = json.loads((ROOT / 'docs/release-device-checks.md').read_text().split('```json')[1].split('```')[0])
        self.assertEqual(set(CHECKS), set(sample['checks']))
        self.assertRaises(ValueError, validate, sample, SHA)
        signed = dict(sha=SHA, reviewer='tester', phone='Phone 16', pc='Windows 11', evidence='record-123',
                      checks=dict.fromkeys(CHECKS, True))
        validate(signed, SHA)
        self.assertRaises(ValueError, validate, signed, 'a' * 40)
        for key in CHECKS:
            for bad in (False, 1, 'true', None):
                self.assertRaises(ValueError, validate, dict(signed, checks={**signed['checks'], key: bad}), SHA)
        workflow = (ROOT / '.github/workflows/release-build.yml').read_text().split('\n  build:\n')[1]
        self.assertLess(workflow.index('python3 scripts/check_device_signoff.py'), workflow.index('Sign and verify APKs'))

    def test_both_device_shards_are_required_before_reading_test_results(self):
        script = ROOT / 'scripts/run_release0950_acceptance.sh'
        workflow = (ROOT / '.github/workflows/release-0950-acceptance.yml').read_text()
        self.assertIn('api: [34, 36]', workflow)
        self.assertIn('shard: [library, interface]', workflow)
        self.assertIn('needs: emulator', workflow)
        self.assertIn('bash scripts/run_release0950_acceptance.sh --verify', workflow)
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp) / 'app/build/acceptance-0950'
            folder.mkdir(parents=True)
            env = dict(os.environ, GITHUB_SHA=SHA, ACCEPTANCE_EMULATOR_API='36')
            def verify():
                result = subprocess.run(['bash', str(script), '--verify'], cwd=temp, env=env, text=True, capture_output=True)
                self.assertNotEqual(0, result.returncode)
                return result.stderr
            self.assertIn('library.receipt', verify())
            (folder / 'library.receipt').write_text(f'{SHA}/36/library')
            self.assertIn('interface.receipt', verify())
            (folder / 'interface.receipt').write_text(f'{SHA}/34/interface')
            self.assertNotIn('native-memory', verify())
            (folder / 'interface.receipt').write_text(f'{SHA}/36/interface')
            # Both receipts still cannot stand in for the actual per-method instrumentation output.
            (Path(temp) / 'scripts').symlink_to(ROOT / 'scripts')
            self.assertIn('native-memory', verify())

    def test_addon_workflows_cover_release_triggers_and_their_own_sources(self):
        for addon in ('document', 'image', 'maps'):
            text = (ROOT / f'.github/workflows/{addon}-companion.yml').read_text()
            push = text.split('  push:')[1].split('  pull_request:')[0]
            for required in ('paths:', 'app/build.gradle.kts', 'release-scope.json', 'plugin-api/**', addon + '-plugin/**'):
                self.assertIn(required, push)
            self.assertNotIn('docs/', push)
