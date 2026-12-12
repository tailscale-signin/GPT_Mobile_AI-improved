import hashlib
from pathlib import Path
import sys
import subprocess
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
from xml.sax.saxutils import quoteattr

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'validation'))
import qualify_android_engineering_restart as restart


class AndroidEngineeringRestartTest(unittest.TestCase):
    def setUp(self):
        self.args = SimpleNamespace(serial='device-1', room=7, model='local', package='app.example',
                                    command='cmd', conversation='conversation', wait_seconds=1,
                                    expected_apk_set_sha256='a' * 64)
        self.client = Mock()
        self.owner = {'principal_id': 'principal', 'gateway_id': 'gateway'}
        self.client.identity.return_value = self.owner
        self.client.request.return_value = {'server_build': 'sha256:' + hashlib.sha256(
            (restart.ROOT / 'gateway/manifest-v14.json').read_bytes()).hexdigest()}
        self.command = dict(self.owner, command_id='cmd', conversation_id='conversation', job_id='job',
                            job_kind='engineering', detach_safe=True)
        self.client.command.return_value = self.command
        self.objective = 'Check the current build'
        self.client.read.return_value = {'conversation': {'conversation_id': 'conversation', 'history_complete': True},
            'messages': [{'command_id': 'cmd', 'message_id': 'user-message', 'role': 'user', 'content': self.objective}]}
        self.initial = dict(self.command, chat_id=7, model='local', revision=2, state='PLAN', message='Planning',
                            repository='org/repo', branch='branch', base='main', task_scope='read',
                            acceptance=[{'id': 'current-build'}])
        self.advanced = dict(self.initial, state='READ', revision=3, message='Reading the current build')
        self.client.engineering_job.side_effect = lambda _: self.advanced if self.advanced_seen else self.initial
        self.advanced_seen = False
        self.pid, self.stopped_reads, self.reopened = '13', 0, False
        self.report = {}
        self.artifact = {'apkSetSha256': 'a' * 64, 'versionCode': 10}
        self.reader = patch.object(restart, 'installed_apks', return_value=self.artifact).start()
        self.addCleanup(patch.stopall)

    def adb(self, *parts):
        if parts == ('get-state',):
            return 'device'
        if parts == ('get-serialno',):
            return self.args.serial
        if parts == ('shell', 'ps', '-A'):
            if not self.pid:
                self.stopped_reads += 1
            return 'USER PID NAME\nroot 1 init' + (f'\napp {self.pid} app.example' if self.pid else '')
        if parts[:3] == ('shell', 'am', 'force-stop'):
            self.pid = None
        elif parts[:3] == ('shell', 'am', 'start'):
            self.reopened = True
            self.pid = '24'
        elif parts[0] == 'exec-out':
            msg = self.advanced['message'] if self.reopened else self.initial['message']
            return '<hierarchy>' + ''.join('<node package="app.example" text=' + quoteattr(text) + ' />'
                                          for text in (self.objective, msg, 'org/repo · branch')) + '</hierarchy>'
        return ''

    def run_qualifier(self):
        def observe(_):
            if self.stopped_reads and not self.advanced_seen:
                self.advanced_seen = True
                return self.initial
            return self.advanced if self.advanced_seen else self.initial
        self.client.engineering_job.side_effect = observe
        restart.qualify(self.args, self.client, self.adb, self.report)

    def test_reads_same_task_before_while_stopped_and_after_reopening(self):
        self.run_qualifier()
        self.assertEqual('PASSED', self.report['end_to_end_status'])
        self.assertEqual((2, 2, 3, 3), tuple(self.report[k] for k in (
            'before_revision', 'stopped_revision', 'detached_revision', 'reopened_revision')))
        self.assertGreaterEqual(self.stopped_reads, 2)
        self.assertNotIn(self.objective, str(self.report))
        self.assertTrue(all(c.args[0] == 'GET' for c in self.client.request.call_args_list))

    def test_changed_requirement_or_failed_job_does_not_qualify_and_restores_app(self):
        for changed, reason in [({'acceptance': []}, 'ORIGINAL_TASK_CHANGED'),
                                ({'state': 'FAILED'}, 'ORIGINAL_JOB_FAILED_WHILE_DETACHED')]:
            with self.subTest(changed=changed):
                self.advanced.update(changed)
                with self.assertRaisesRegex(ValueError, reason):
                    self.run_qualifier()
                self.assertTrue(self.reopened)
                self.assertNotIn('end_to_end_status', self.report)
                self.advanced.update(acceptance=self.initial['acceptance'], state='READ')
                self.reopened, self.advanced_seen, self.stopped_reads, self.pid = False, False, 0, '13'

    def test_candidate_mismatch_and_duplicate_objective_stop_before_app_shutdown(self):
        self.reader.return_value = dict(self.artifact, apkSetSha256='b' * 64)
        with self.assertRaisesRegex(ValueError, 'CANDIDATE_APK_MISMATCH'):
            self.run_qualifier()
        self.reader.return_value = self.artifact
        messages = self.client.read.return_value['messages']
        messages.append(dict(messages[0], command_id='other'))
        with self.assertRaisesRegex(ValueError, 'OBJECTIVE_NOT_DISTINCT'):
            self.run_qualifier()
        self.assertEqual('13', self.pid)
        self.assertFalse(self.reopened)

    def test_a_neighbouring_card_cannot_supply_the_selected_jobs_activity(self):
        def card(labels):
            return '<node>' + ''.join('<node package="app.example" text=' + quoteattr(label) + ' />'
                                     for label in labels) + '</node>'
        job = dict(self.initial, message='Checking files.')
        selected = card(['org/repo · branch', self.objective, 'Planning'])
        other = card(['org/repo · another', 'Second task', 'Checking files'])
        self.assertFalse(restart.visible_job('<hierarchy>' + selected + other + '</hierarchy>',
                                             self.args.package, self.objective, job))
        selected = card(['org/repo · branch', self.objective, 'Checking files'])
        self.assertTrue(restart.visible_job('<hierarchy>' + selected + other + '</hierarchy>',
                                            self.args.package, self.objective, job))

    def test_importing_qualifier_keeps_the_gateway_package_importable(self):
        subprocess.run([sys.executable, '-c',
                        'from scripts.validation import qualify_android_engineering_restart; from gateway import check_gateway'],
                       cwd=restart.ROOT, check=True)

    def test_surviving_package_worker_invalidates_process_termination(self):
        device = self.adb
        def adb(*parts):
            raw = device(*parts)
            if parts == ('shell', 'ps', '-A') and not self.pid:
                raw += '\napp 55 app.example:worker'
            return raw
        self.adb = adb
        with self.assertRaisesRegex(ValueError, 'PROCESS_STOP_NOT_OBSERVED'):
            self.run_qualifier()
        self.assertTrue(self.reopened)
        self.assertNotIn('end_to_end_status', self.report)
