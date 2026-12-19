import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from render_release_notes import BODY_BYTES, DISCLOSURE, render


class ReleaseNotesTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.git('init', '-q')
        (self.root / 'app').mkdir()
        (self.root / 'app/build.gradle.kts').write_text('versionName = "1.2.3"\nversionCode = 5\n')
        self.base = self.commit('Initial source')

    def git(self, *args):
        return subprocess.check_output(['git', '-c', 'user.name=Fixture', '-c', 'user.email=test@example.invalid', *args], cwd=self.root, text=True).strip()

    def commit(self, title):
        self.git('add', '.')
        self.git('commit', '-qm', title)
        return self.git('rev-parse', 'HEAD')

    def candidate(self, notes, limits):
        manifest = {'qualification': 'scoped', 'version': '1.2.3', 'versionCode': 5, 'baseCommit': self.base,
                    'changes': ['Update the reader'], 'limitations': limits, 'requiredWorkflows': ['Build'],
                    'allowedPaths': ['release-scope.json', 'RELEASE_NOTES.md', 'reader.py']}
        (self.root / 'release-scope.json').write_text(json.dumps(manifest))
        (self.root / 'RELEASE_NOTES.md').write_text('1.2.3\n' + DISCLOSURE + '\n' + '\n'.join(limits) + '\n' + notes)
        (self.root / 'reader.py').write_text('answer = 42')
        return self.commit('Update reader')

    def test_large_unicode_notes_keep_every_limitation_and_the_exact_change_range(self):
        limits = ['Pending physical run.', 'Awaiting independent signing check.']
        candidate = self.candidate('é' * BODY_BYTES, limits)
        (self.root / 'RELEASE_NOTES.md').write_text('uncommitted replacement')
        body = render(self.root, 'owner/repo', candidate, 'v1.2.3')
        self.assertLessEqual(len(body.encode()), BODY_BYTES)
        self.assertIn('1 commit and 3 changed paths', body)
        self.assertIn(f'/compare/{self.base}...{candidate}', body)
        self.assertIn(f'/blob/{candidate}/RELEASE_NOTES.md', body)
        self.assertTrue(all(limit in body for limit in limits))
        self.assertNotIn('uncommitted', body)
        for sha, tag in [(self.base, 'v1.2.3'), (candidate, 'v1.2.4')]:
            with self.assertRaises(ValueError):
                render(self.root, 'owner/repo', sha, tag)

    def test_normal_notes_preserve_reviewed_text_and_large_limits_keep_pinned_disclosure(self):
        candidate = self.candidate('Reader now resumes.', ['Pending device.'])
        self.assertIn('Reader now resumes.', render(self.root, 'owner/repo', candidate, 'v1.2.3'))
        candidate = self.candidate('Reader now resumes.', ['é' * BODY_BYTES])
        body = render(self.root, 'owner/repo', candidate, 'v1.2.3')
        self.assertLessEqual(len(body.encode()), BODY_BYTES)
        self.assertIn(DISCLOSURE, body)
        self.assertIn(f'/blob/{candidate}/release-scope.json', body)
