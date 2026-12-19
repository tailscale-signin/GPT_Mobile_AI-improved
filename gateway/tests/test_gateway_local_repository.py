"""Production Git reads from temporary approved mirrors. No remote services."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import local_repository as local
from desktop.repository_validation import git_environment
from desktop.validation_policy import SETTING, save_policy_path
from v14.scheduled_validation import signature


@unittest.skipUnless(shutil.which('git'), 'Local workflow requires Git')
class LocalRepositoryTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.source, self.mirror = self.root / 'work', self.root / 'approved.git'
        self.source.mkdir()
        self.git('init', '-q')
        (self.source / 'from').mkdir()
        (self.source / 'from/a.py').write_text('private file content')
        self.base = self.commit()
        (self.source / 'to').mkdir()
        (self.source / 'from/a.py').rename(self.source / 'to/a.py')
        (self.source / 'to/test_a.py').write_text('test')
        self.head = self.commit()
        self.git('clone', '-q', '--mirror', str(self.source), str(self.mirror))
        self.git('--git-dir=' + str(self.mirror), 'remote', 'set-url', 'origin', 'https://github.com/owner/repo.git')
        self.config = {'mirror': str(self.mirror), 'image': 'example/build@sha256:' + 'f' * 64,
                       'commands': [['private-test-command']]}
        self.pins = {'head': self.head, 'policy_sha256': signature(self.config)}
        self.policy = self.root / 'approved.json'
        self.policy.write_text(json.dumps({'owner/repo': self.config}))
        save_policy_path(self.root, str(self.policy))
        env = patch.dict(os.environ, {SETTING: str(self.policy)})
        env.start()
        self.addCleanup(env.stop)

    def git(self, *args):
        return subprocess.check_output(['git', *args], cwd=self.source, env=git_environment(), text=True).strip()

    def commit(self):
        self.git('add', '-A')
        self.git('-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                 '-c', 'commit.gpgsign=false', 'commit', '-qm', 'fixture')
        return self.git('rev-parse', 'HEAD')

    def cli(self, *args, code=0):
        result = subprocess.run([sys.executable, local.__file__, *args, '--gateway-root', str(self.root),
                                 '--repository', 'Owner/Repo'], env=dict(os.environ, **{SETTING: ''}),
                                capture_output=True, text=True, timeout=30)
        self.assertEqual(code, result.returncode, result.stderr or result.stdout)
        self.assertNotIn('private', result.stdout)
        self.assertNotIn(str(self.root), result.stdout)
        return json.loads(result.stdout)

    def test_operator_cli_reviews_real_local_git_renames_without_a_checkout_or_network(self):
        original = self.git('--git-dir=' + str(self.mirror), 'show-ref')
        pin = self.cli('pin')
        self.assertEqual(self.head, pin['head_sha'])
        self.assertEqual(self.pins['policy_sha256'], pin['policy_sha256'])
        args = ['review', '--head', self.head, '--base', self.base, '--policy-sha256', pin['policy_sha256']]
        outside = self.cli(*args, '--scope', 'to/', code=2)
        self.assertEqual('OUTSIDE_SCOPE', outside['status'])
        self.assertEqual([{'path': 'to/a.py', 'previous_path': 'from/a.py'}], outside['review']['scope_review']['examples'])
        inside = self.cli(*args, '--scope', 'from/', '--scope', 'to/')
        self.assertEqual('REVIEWED', inside['status'])
        self.assertEqual(2, inside['review']['observed_files'])
        self.assertEqual(1, inside['rename_count'])
        self.assertFalse(inside['remote_readiness_verified'])
        self.assertEqual(outside['inventory_sha256'], inside['inventory_sha256'])
        self.assertEqual(original, self.git('--git-dir=' + str(self.mirror), 'show-ref'))

    def test_expired_or_rebound_mirror_policy_and_incomplete_history_are_blocked(self):
        with patch.object(local, 'approved_suite') as dispatch:
            for pins in [dict(self.pins, head=self.base), dict(self.pins, policy_sha256='0' * 64)]:
                with self.assertRaises(PermissionError):
                    local.run(self.root, 'owner/repo', 'validate', **pins)
            with self.assertRaises(ValueError):
                local.run(self.root, 'unselected/repo', 'pin')
            with self.assertRaises(ValueError):
                local.run(self.root, 'owner/repo', 'review', **self.pins, base='HEAD', scope=['../'])
            (self.mirror / 'shallow').write_text(self.head + '\n')
            with self.assertRaisesRegex(ValueError, 'complete history'):
                local.run(self.root, 'owner/repo', 'review', **self.pins, base=self.base)
            self.git('--git-dir=' + str(self.mirror), 'remote', 'set-url', 'origin', 'https://github.com/other/repo.git')
            with self.assertRaises(ValueError):
                local.run(self.root, 'owner/repo', 'validate', **self.pins)
            self.assertFalse(dispatch.called)
        save_policy_path(self.root, '')
        self.assertEqual('BLOCKED', self.cli('pin', code=2)['status'])

    def test_validation_requires_complete_pinned_observations_and_post_run_authority(self):
        def check():
            return local.run(self.root, 'owner/repo', 'validate', **self.pins)
        report = {'source_sha': self.head, 'network': 'disabled', 'complete_validation': True, 'status': 'PASSED',
                  'commands': [{'exit_code': 0, 'elapsed_ms': 70, 'output_sha256': 'b' * 64, 'output_tail': 'private'}]}
        with patch('v14.scheduled_validation.validate') as isolate:
            for key, replacement in [('source_sha', self.base), ('network', 'unknown'), ('complete_validation', False),
                                     ('commands', [])]:
                isolate.return_value = dict(report, **{key: replacement})
                self.assertEqual('UNVERIFIED', check()['status'])
            isolate.return_value = report
            result = check()
            self.assertEqual('PASSED', result['status'])
            self.assertNotIn('private', json.dumps(result))
            self.assertEqual([], isolate.call_args.args[1])
            self.assertEqual(self.head, isolate.call_args.args[0]['data']['head_sha'])

            def revoke(*args):
                save_policy_path(self.root, '')
                return report
            isolate.side_effect = revoke
            with self.assertRaises((PermissionError, ValueError)):
                check()

    def test_cancelled_operator_workflow_never_starts_validation(self):
        stop = threading.Event()
        stop.set()
        with patch.object(local, 'approved_suite') as dispatch, self.assertRaises(InterruptedError):
            local.run(self.root, 'owner/repo', 'validate', cancel=stop, **self.pins)
        self.assertFalse(dispatch.called)

    def test_partial_mirrors_and_packed_replacements_are_rejected_before_reading_head(self):
        directory = '--git-dir=' + str(self.mirror)
        with patch.object(local, 'approved_mirror') as check:
            self.git(directory, 'config', 'remote.origin.promisor', 'true')
            with self.assertRaises(PermissionError):
                local.run(self.root, 'owner/repo', 'pin')
            self.git(directory, 'config', '--unset', 'remote.origin.promisor')
            self.git(directory, 'replace', self.head, self.base)
            self.git(directory, 'pack-refs', '--all', '--prune')
            with self.assertRaises(PermissionError):
                local.run(self.root, 'owner/repo', 'pin')
            self.assertFalse(check.called)
