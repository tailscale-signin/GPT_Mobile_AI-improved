"""Exact historical Actions diagnosis through the authenticated Gateway HTTP route."""
import unittest
from unittest.mock import Mock, patch

import requests
import test_gateway_v14_engineering_http as fixture
from v14.engineering_ci_failure import diagnostic_signal, read_log


class CiAttemptTests(unittest.TestCase):
    setUp = fixture.EngineeringHTTPTests.setUp
    tearDown = fixture.EngineeringHTTPTests.tearDown

    selection = dict(repository='owner/repo', head_sha='a' * 40, run_id=17, attempt=2)

    def post(self, **changes):
        return self.client.post('/v1/gateway/engineering/ci/diagnosis', json=dict(self.selection, **changes), headers=self.headers)

    def reader(self):
        reader = Mock()
        reader.available.return_value = True
        self.run_record = dict(id=17, run_attempt=2, repository={'full_name': 'Owner/Repo'},
                               head_sha='a' * 40, status='completed', conclusion='failure')
        self.entry = dict(id=42, run_id=17, run_attempt=2, head_sha='a' * 40, name='Install',
                          conclusion='failure', steps=[dict(conclusion='failure', number=4, name='Install codec')])
        def read(path, text=False):
            if path.endswith('/attempts/2') and not text:
                return self.run_record
            self.assertEqual(('/repos/owner/repo/actions/jobs/42/logs', True), (path, text))
            return 'secret unrelated raw tail\nE: Unable to locate package ffmpeg'
        reader.api.side_effect = read
        reader.paged.return_value = [self.entry]
        return reader

    def test_historical_attempt_reports_failed_step_and_package_without_exporting_log(self):
        reader = self.reader()
        with patch.object(self.service.graph, 'backend', reader):
            response = self.post()
        self.assertEqual(200, response.status_code, response.text)
        report = response.json()
        row, = report['failure_jobs']
        self.assertEqual((1, 17, 2, 42, 4), (report['failed_job_count'], row['run_id'], row['attempt'], row['job_id'], row['step_number']))
        self.assertEqual('dependency', row['diagnosis']['category'])
        self.assertEqual('E: Unable to locate package ffmpeg', row['diagnosis']['evidence_line'])
        self.assertNotIn('secret unrelated raw tail', response.text)
        reader.paged.assert_called_once_with('/repos/owner/repo/actions/runs/17/attempts/2/jobs', 'jobs')

    def test_wrong_repository_revision_or_attempt_fails_before_log_access(self):
        for target, field, value in [('run', 'repository', {'full_name':'other/repo'}), ('run', 'head_sha', 'b' * 40),
                                     ('run', 'run_attempt', 3), ('job', 'run_id', 19), ('job', 'run_attempt', 1)]:
            reader = self.reader()
            (self.run_record if target == 'run' else self.entry)[field] = value
            with self.subTest(target=target, field=field), patch.object(self.service.graph, 'backend', reader):
                self.assertEqual(409, self.post().status_code)
                self.assertEqual(1, reader.api.call_count)
                if target == 'run':
                    reader.paged.assert_not_called()

    def test_incomplete_run_and_expired_log_preserve_observed_state(self):
        reader = self.reader()
        self.run_record.update(status='in_progress', conclusion=None)
        with patch.object(self.service.graph, 'backend', reader):
            self.assertIsNone(self.post().json()['failed_job_count'])
            reader.paged.assert_not_called()
            self.run_record.update(status='completed', conclusion='failure')
            expired = requests.HTTPError(response=requests.Response())
            expired.response.status_code = 410
            reader.api.side_effect = [self.run_record, expired]
            row, = self.post().json()['failure_jobs']
            self.assertEqual(4, row['step_number'])
            self.assertEqual(410, row['log_http_status'])
            self.assertEqual('unclassified', row['diagnosis']['category'])

    def test_first_missing_package_survives_chunk_boundary_and_long_tail(self):
        excerpt = read_log([b'2026-12-11T00:00:00Z E: Unable to loc', b'ate package ffmpeg\n',
                            b'normal build output\n' * 12000, b'Final exit code 100'])
        self.assertTrue(excerpt.startswith('E: Unable to locate package ffmpeg\n'))
        self.assertTrue(excerpt.endswith('Final exit code 100'))
        self.assertLessEqual(len(excerpt), 12000)

    def test_logged_command_is_not_an_apt_diagnostic_and_repeated_signals_keep_first_observed(self):
        self.assertEqual('unclassified', diagnostic_signal({'excerpt': 'echo E: Unable to locate package ffmpeg'})['category'])
        excerpt = read_log([b'E: Unable to locate package ffmpeg\n', b'noise\n' * 10000,
                            b'src/Dummy.kt:4: error: Test error\nE: Unable to locate package ffmpeg\n'])
        self.assertEqual('E: Unable to locate package ffmpeg', diagnostic_signal({'excerpt': excerpt})['evidence_line'])

    def test_oversized_log_preserves_failed_step_and_independent_job_evidence(self):
        reader = self.reader()
        reader.paged.return_value = [self.entry, dict(self.entry, id=43, name='Compile')]
        def read(path, text=False):
            if not text:
                return self.run_record
            if path.endswith('/42/logs'):
                # Exercise the same streaming byte limit as the production HTTP reader.
                return read_log([b'E: Unable to locate package codec\n'] + [b'x' * 65536] * 512)
            return 'src/Audio.kt:72: error: Unresolved reference: decoder'
        reader.api.side_effect = read
        with patch.object(self.service.graph, 'backend', reader):
            response = self.post()
        self.assertEqual(200, response.status_code, response.text)
        report = response.json()
        self.assertEqual(2, report['failed_job_count'])
        missing, verified = report['failure_jobs']
        self.assertEqual((42, 4, False, 'SIZE_LIMIT_EXCEEDED'),
                         (missing['job_id'], missing['step_number'], missing['log_available'], missing['log_status']))
        self.assertEqual('source', verified['diagnosis']['category'])
        self.assertNotIn('codec', missing['diagnosis'].values())
