import hashlib
import json
from pathlib import Path
import sys
import subprocess
import shlex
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
                                    expected_apk_set_sha256='a' * 64, expected_probe_apk_set_sha256='b' * 64)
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
        self.report = {'source_revision': 'a' * 40}
        self.artifact = {'apkSetSha256': 'a' * 64, 'versionCode': 10}
        self.probe_artifact = {'apkSetSha256': 'b' * 64, 'versionCode': 0}
        self.probe_calls = 0
        self.probe_transform = lambda observation: observation
        self.probe_output_transform = lambda output: output
        self.reader = patch.object(restart, 'installed_apks', side_effect=lambda _, package, **kwargs:
                                  self.artifact if package == self.args.package else self.probe_artifact).start()
        self.addCleanup(patch.stopall)

    def adb(self, *parts):
        if parts[0] == 'shell' and parts[1].startswith('am instrument '):
            command = shlex.split(parts[1])
            self.assertIn('--no-restart', command)
            values = {command[i + 1]: command[i + 2] for i, item in enumerate(command) if item == '-e'}
            self.assertEqual(restart.PROBE_CLASS, values['class'])
            self.assertEqual(self.args.command, values['gatewayGraphCommand'])
            self.probe_calls += 1
            observation = self.probe_transform({
                'schema': 'gateway.android.saved-graph-observation.v1', 'challenge': values['gatewayGraphChallenge'],
                'source_revision': values['gatewayGraphSource'], 'target_package': self.args.package,
                'probe_package': self.args.package + '.test', 'signature_match': True, 'pid': int(self.pid),
                'selection_sha256': restart.graph_selection_digest(self.args, self.initial, values['gatewayGraphNonce']),
                'owner_sha256': 'c' * 64, 'graph_sha256': 'd' * 64, 'observed_at_ms': 1234, 'stored_revision': 2,
                'requirement_count': 2, 'task_count': 2, 'graph_complete': True, 'details_complete': True,
                'source_matches_saved_job': True, 'revision_matches_saved_job': not self.reopened, 'authority_cleared': True})
            return self.probe_output_transform('INSTRUMENTATION_STATUS_CODE: 1\n'
                'INSTRUMENTATION_STATUS: gateway_workspace_graph_observation=' + json.dumps(observation) + '\n'
                'INSTRUMENTATION_STATUS_CODE: 2\nINSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1')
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
        self.assertEqual(2, self.probe_calls)
        self.assertTrue(self.report['original_graph_restored'])
        self.assertEqual('d' * 64, self.report['graph_after']['graph_sha256'])
        self.assertFalse(self.report['graph_after']['revision_matches_saved_job'])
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
        self.artifact = dict(self.artifact, apkSetSha256='b' * 64)
        with self.assertRaisesRegex(ValueError, 'CANDIDATE_APK_MISMATCH'):
            self.run_qualifier()
        self.artifact = dict(self.artifact, apkSetSha256='a' * 64)
        messages = self.client.read.return_value['messages']
        messages.append(dict(messages[0], command_id='other'))
        with self.assertRaisesRegex(ValueError, 'OBJECTIVE_NOT_DISTINCT'):
            self.run_qualifier()
        self.assertEqual('13', self.pid)
        self.assertFalse(self.reopened)

    def test_changed_or_freshly_refetched_graph_does_not_qualify(self):
        for field, value in [('graph_sha256', 'e' * 64), ('owner_sha256', 'e' * 64),
                             ('observed_at_ms', 1235), ('task_count', 3), ('stored_revision', 3)]:
            with self.subTest(field=field):
                self.pid, self.stopped_reads, self.reopened, self.advanced_seen = '13', 0, False, False
                self.probe_calls, self.report = 0, {'source_revision': 'a' * 40}
                self.probe_transform = lambda observation: dict(observation, **{field: value}) if self.probe_calls == 2 else observation
                with self.assertRaisesRegex(ValueError, 'ORIGINAL_TASK_GRAPH_CHANGED'):
                    self.run_qualifier()
                self.assertTrue(self.reopened)
                self.assertNotIn('end_to_end_status', self.report)

    def test_missing_or_skipped_probe_blocks_before_stopping(self):
        for output in ('INSTRUMENTATION_STATUS_CODE: -4\nINSTRUMENTATION_CODE: -1',
                       'INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1',
                       'INSTRUMENTATION_FAILED: target signature mismatch'):
            with self.subTest(output=output):
                self.probe_output_transform = lambda _: output
                with self.assertRaisesRegex(ValueError, 'GRAPH_PROBE_'):
                    self.run_qualifier()
                self.assertEqual('13', self.pid)
                self.assertFalse(self.reopened)
                self.assertNotIn('end_to_end_status', self.report)

    def test_invalid_observation_never_stops_or_exposes_private_text(self):
        for changed in ({'selection_sha256': 'f' * 64}, {'challenge': 'f' * 64}, {'source_revision': 'f' * 40},
                        {'signature_match': False}, {'pid': 90}, {'graph_complete': False},
                        {'requirement_count': 0}, {'authority_cleared': False}, {'objective': 'private sample'}):
            with self.subTest(changed=changed):
                self.probe_transform = lambda observation: dict(observation, **changed)
                with self.assertRaisesRegex(ValueError, 'GRAPH_PROBE_OBSERVATION_MISMATCH'):
                    self.run_qualifier()
                self.assertEqual('13', self.pid)
                self.assertFalse(self.reopened)
                self.assertNotIn('private sample', str(self.report))

    def test_probe_process_restart_is_rejected_before_deliberate_stop(self):
        def restart_process(output):
            self.pid = '90'
            return output
        self.probe_output_transform = restart_process
        with self.assertRaisesRegex(ValueError, 'GRAPH_PROBE_RESTARTED_APP'):
            self.run_qualifier()
        self.assertFalse(self.reopened)
        self.assertEqual(0, self.stopped_reads)

    def test_wrong_or_missing_probe_artifact_blocks_before_stopping(self):
        self.probe_artifact = dict(self.probe_artifact, apkSetSha256='f' * 64)
        with self.assertRaisesRegex(ValueError, 'GRAPH_PROBE_APK_MISMATCH'):
            self.run_qualifier()
        self.assertEqual(0, self.probe_calls)
        self.reader.side_effect = lambda _, package, **kwargs: self.artifact if package == self.args.package else (_ for _ in ()).throw(ValueError('unavailable'))
        with self.assertRaisesRegex(ValueError, 'GRAPH_PROBE_APK_UNAVAILABLE'):
            self.run_qualifier()
        self.assertFalse(self.reopened)

    def test_duplicate_probe_observation_is_not_a_single_measured_read(self):
        def duplicate(output):
            line = next(row for row in output.splitlines() if row.startswith('INSTRUMENTATION_STATUS: gateway_workspace_graph_observation='))
            return line + '\n' + output
        self.probe_output_transform = duplicate
        with self.assertRaisesRegex(ValueError, 'GRAPH_PROBE_OBSERVATION_UNAVAILABLE'):
            self.run_qualifier()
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
