import copy
import importlib.util
import json
import subprocess
import sys
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
def module(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'scripts' / (name + '.py'))
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value
scope = module('check_release_scope')
checks = module('await_release_checks')

class ReleaseScopeTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        (self.root / 'app').mkdir()
        (self.root / 'app/build.gradle.kts').write_text('versionName = "1.2.3"\nversionCode = 5\n')
        (self.root / 'RELEASE_NOTES.md').write_text('1.2.3\nUnified Reliability v2 is not complete\nDevice evidence unavailable')
        self.manifest = dict(version='1.2.3', versionCode=5, qualification='scoped', baseCommit='a'*40, changes=['UI repair'], limitations=['Device evidence unavailable'], requiredWorkflows=['Build'], allowedPaths=['app/', 'RELEASE_NOTES.md'])

    def test_valid_scope_does_not_claim_full_qualification(self):
        self.assertEqual('scoped', scope.validate(self.root, self.manifest, ['app/main.kt']))

    def test_full_release_keeps_exact_commit_checks_without_scoped_metadata(self):
        self.assertEqual('full', scope.validate(self.root, dict(version='1.2.3', versionCode=5, qualification='full'), []))
        self.assertEqual(list(checks.REQUIRED_WORKFLOWS), checks.required_workflows({}))
        self.assertEqual([*checks.REQUIRED_WORKFLOWS, 'Extra'], checks.required_workflows({'requiredWorkflows': ['Extra']}))

    def test_mismatched_versions_missing_disclosure_and_unscoped_files_fail(self):
        for field, value in [('version', 'old'), ('versionCode', 4), ('limitations', []), ('allowedPaths', ['*']), ('baseCommit', 'main')]:
            manifest = {**self.manifest, field: value}
            with self.subTest(field=field), self.assertRaises(ValueError):
                scope.validate(self.root, manifest, ['app/main.kt'])
        with self.assertRaises(ValueError):
            scope.validate(self.root, self.manifest, ['unexpected/private.txt'])
        (self.root / 'RELEASE_NOTES.md').write_text('1.2.3 all complete')
        with self.assertRaises(ValueError):
            scope.validate(self.root, self.manifest, [])

    def test_git_inventory_includes_renamed_origin_and_exact_unusual_paths(self):
        def git(*args):
            return subprocess.check_output(['git', *args], cwd=self.root)
        git('init', '-q')
        git('config', 'user.name', 'Fixture')
        git('config', 'user.email', 'fixture@example.test')
        source = 'outside original.txt'
        target = 'app/approved.txt'
        (self.root / source).write_text('retained content')
        git('add', '.')
        git('commit', '-qm', 'base')
        base = git('rev-parse', 'HEAD').decode().strip()
        git('mv', source, target)
        unusual = 'space and café.txt'
        (self.root / unusual).write_text('additional change')
        git('add', '--', unusual)
        git('commit', '-qm', 'candidate')
        changed = scope.changed_paths(self.root, base)
        self.assertCountEqual([source, target, unusual], changed)
        manifest = dict(self.manifest, baseCommit=base, allowedPaths=['app/', unusual])
        with self.assertRaisesRegex(ValueError, 'outside original'):
            scope.validate(self.root, manifest, changed)
        manifest['allowedPaths'].append(source)
        self.assertEqual('scoped', scope.validate(self.root, manifest, changed))
        with self.assertRaisesRegex(ValueError, 'exact base commit'):
            scope.changed_paths(self.root, 'HEAD')

    def test_staged_and_committed_candidates_use_their_own_manifests_notes_and_paths(self):
        def git(*args):
            return subprocess.check_output(['git', *args], cwd=self.root).decode().strip()
        def verify(*args):
            return subprocess.run([sys.executable, scope.__file__, *args], cwd=self.root, capture_output=True, text=True)
        git('init', '-q')
        git('config', 'user.name', 'Fixture')
        git('config', 'user.email', 'fixture@example.test')
        git('add', '.')
        git('commit', '-qm', 'base')
        base = git('rev-parse', 'HEAD')
        path = self.root / 'release-scope.json'
        path.write_text(json.dumps(dict(self.manifest, baseCommit=base, allowedPaths=['release-scope.json'])))
        git('add', 'release-scope.json')
        git('commit', '-qm', 'candidate')
        head = git('rev-parse', 'HEAD')
        (self.root / 'extra.txt').write_text('new scoped input')
        git('add', 'extra.txt')
        self.assertIn('extra.txt', verify('--staged').stderr)
        path.unlink()
        (self.root / 'RELEASE_NOTES.md').write_text('uncommitted notes')
        (self.root / 'app/build.gradle.kts').write_text('uncommitted build')
        self.assertEqual('scoped', verify('--commit', head).stdout.strip())
        path.write_text(json.dumps(dict(self.manifest, baseCommit=base, allowedPaths=['release-scope.json', 'extra.txt', 'RELEASE_NOTES.md'])))
        git('add', 'release-scope.json')
        self.assertEqual('scoped', verify('--staged').stdout.strip())
        git('add', 'RELEASE_NOTES.md')
        self.assertIn('disclose', verify('--staged').stderr)
        self.assertIn('Checkout does not match', verify('--commit', base).stderr)

    def test_checks_require_exact_commit_success_and_do_not_accept_skips(self):
        success = dict(id=1, name='Build', head_sha='candidate', event='push', status='completed', conclusion='success')
        self.assertEqual(([], []), checks.conclusions([success], 'candidate', ['Build']))
        self.assertEqual(([], ['Build']), checks.conclusions([success], 'different', ['Build']))
        self.assertEqual((['Build'], []), checks.conclusions([{**success, 'conclusion': 'skipped'}], 'candidate', ['Build']))
        self.assertEqual(([], ['Build']), checks.conclusions([success, {**success, 'id': 2, 'status': 'in_progress'}], 'candidate', ['Build']))

    def test_canonical_validation_cannot_be_omitted_by_a_scoped_manifest(self):
        required = checks.required_workflows({'requiredWorkflows': ['Build Android APK']})
        runs = [dict(id=index, name=name, head_sha='candidate', event='push',
                     status='completed', conclusion='success')
                for index, name in enumerate(required) if name != 'PR Validation']
        self.assertEqual(([], ['PR Validation']), checks.conclusions(runs, 'candidate', required))
        canonical = dict(id=100, name='PR Validation', head_sha='candidate', event='push',
                         status='completed', conclusion='success')
        for conclusion in ('failure', 'cancelled', 'skipped', 'timed_out'):
            with self.subTest(conclusion=conclusion):
                self.assertEqual((['PR Validation'], []), checks.conclusions(
                    [*runs, {**canonical, 'conclusion': conclusion}], 'candidate', required))
        self.assertEqual(([], []), checks.conclusions([*runs, canonical], 'candidate', required))

    def test_pull_request_validation_does_not_qualify_the_release_commit(self):
        required = checks.required_workflows({})
        runs = [dict(id=index, name=name, head_sha='candidate', event='push',
                     status='completed', conclusion='success')
                for index, name in enumerate(required) if name != 'PR Validation']
        canonical = dict(id=100, name='PR Validation', head_sha='candidate', event='pull_request',
                         status='completed', conclusion='success')
        self.assertEqual(([], ['PR Validation']), checks.conclusions([*runs, canonical], 'candidate', required))

    def test_design_spec_scope_is_explicit_without_general_docs_expansion(self):
        design = 'docs/design/github-chat-rich-evidence-summaries-2026-11-16.md'
        manifest = {**self.manifest, 'allowedPaths': [*self.manifest['allowedPaths'], design]}
        self.assertEqual('scoped', scope.validate(self.root, manifest, [design]))
        with self.assertRaisesRegex(ValueError, 'Changes outside release scope'):
            scope.validate(self.root, manifest, ['docs/design/unreviewed.md'])
        live = json.loads((ROOT / 'release-scope.json').read_text())
        # Later releases use their own reviewed base and exact changed paths.
        # The historical design fixture must not force unrelated files into them.
        self.assertNotIn('docs/', live['allowedPaths'])
        self.assertNotIn('docs/design/', live['allowedPaths'])
        content = (ROOT / design).read_text()
        self.assertFalse(any(line.endswith((' ', '\t')) for line in content.splitlines()))
