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

    def test_locked_audit_advisory_is_bounded_to_the_observed_package_and_version(self):
        finding = 'npm cross-spawn 6.0.6 — GHSA-ghv9-86vm-4v8m'
        signal = diagnostic_signal({'excerpt': '2026-12-07T21:58:10.0953472Z ' + finding})
        self.assertEqual(('dependency', finding), (signal['category'], signal['evidence_line']))
        other = diagnostic_signal({'excerpt': finding.replace('6.0.6', '7.0.6')})
        self.assertNotEqual(signal['fingerprint'], other['fingerprint'])
        for line in ('echo ' + finding, finding + ' extra data', '766 package versions checked, 6 package/advisory matches.'):
            self.assertEqual({'category': 'unclassified'}, diagnostic_signal({'excerpt': line}))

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

    def test_unittest_case_is_reported_without_subtest_values_or_raw_traceback(self):
        reader = self.reader()
        summary = 'FAIL: test_stream (tests.IncrementalTests.test_stream)'
        reader.api.side_effect = [self.run_record, read_log([
            b'echo FAIL: test_other (tests.IncrementalTests.test_other)\n',
            b'FAIL: test_mismatch (tests.IncrementalTests.test_other)\n',
            b'2026-12-11T15:27:33.9091129Z FAIL: test_stream (tests.IncrementalTests.',
            b'test_stream) (empty=private-value src/Decoy.py:42: error: unrelated)\r\n',
            b'normal output\n' * 10000, b'Traceback: fixture internals\n',
        ])]
        with patch.object(self.service.graph, 'backend', reader):
            response = self.post()
        self.assertEqual(200, response.status_code, response.text)
        row, = response.json()['failure_jobs']
        self.assertEqual(4, row['step_number'])
        self.assertEqual({'category': 'test', 'evidence_line': summary}, row['diagnosis'])
        self.assertNotIn('private-value', response.text)
        self.assertNotIn('fixture internals', response.text)
        self.assertEqual('test', diagnostic_signal({'excerpt': summary.replace('FAIL:', 'ERROR:')})['category'])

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

    def test_opt_in_source_location_requires_the_exact_path_digest_and_an_existing_line(self):
        import base64
        from v14.engineering_backend import blob_sha
        content = b'one\ntwo\n'
        metadata = dict(path='src/Example.kt', type='file', sha=blob_sha(content), encoding='base64',
                        size=len(content), content=base64.b64encode(content).decode())
        for overrides, line, expected in [({}, 2, 'VERIFIED'), ({'sha': 'c' * 40}, 2, 'UNVERIFIED'),
                                          ({'path': 'other.kt'}, 2, 'UNVERIFIED'), ({'type': 'symlink'}, 2, 'UNVERIFIED'),
                                          ({}, 3, 'UNVERIFIED')]:
            reader = self.reader()
            def read(path, text=False):
                if path.endswith('/attempts/2'):
                    return self.run_record
                if text:
                    return f'src/Example.kt:{line}:7: error: Compiler rejected expression'
                self.assertEqual('/repos/owner/repo/contents/src/Example.kt?ref=' + 'a' * 40, path)
                return dict(metadata, **overrides)
            reader.api.side_effect = read
            with self.subTest(line=line, overrides=overrides), patch.object(self.service.graph, 'backend', reader):
                row = self.post(verify_source=True).json()['failure_jobs'][0]
                location = row['source_location']
                self.assertEqual((expected, line, 7), (location['status'], location['line'], location['reported_column']))
                self.assertEqual(metadata['sha'] if expected == 'VERIFIED' else None, location.get('blob_sha'))
                self.assertNotIn('content', location)

    def test_default_diagnosis_and_untrusted_paths_cannot_trigger_source_reads(self):
        for source, opted_in in [('src/Foo.kt', False), ('../secrets/Foo.kt', True), ('/home/Foo.kt', True),
                                  ('src/.Git/Foo.kt', True), ('build/generated/Foo.kt', True)]:
            reader = self.reader()
            reader.api.side_effect = [self.run_record, f'{source}:1: error: Compiler rejected expression']
            with self.subTest(source=source, opted_in=opted_in), patch.object(self.service.graph, 'backend', reader):
                row = self.post(verify_source=opted_in).json()['failure_jobs'][0]
                self.assertNotIn('source_location', row)
                self.assertEqual(2, reader.api.call_count)

    def test_optional_source_quota_keeps_verified_jobs_and_stops_secondary_reads(self):
        reader = self.reader()
        reader.paged.return_value = [self.entry, dict(self.entry, id=43)]
        upstream = requests.Response()
        upstream.status_code = 429
        upstream.headers['Retry-After'] = '90'
        reader.api.side_effect = [self.run_record, 'src/One.kt:2: error: Missing value',
                                  'src/Two.kt:6: error: Missing value', requests.HTTPError(response=upstream)]
        with patch.object(self.service.graph, 'backend', reader):
            response = self.post(verify_source=True)
        self.assertEqual(200, response.status_code, response.text)
        for row in response.json()['failure_jobs']:
            self.assertEqual('source', row['diagnosis']['category'])
            self.assertEqual('SOURCE_RATE_LIMITED', row['source_location']['reason'])
            self.assertEqual(90, row['source_location']['retry_after_seconds'])
        self.assertEqual(4, reader.api.call_count)

    def test_run_conclusion_cannot_substitute_for_observed_failed_job_count(self):
        reader = self.reader()
        self.run_record.update(conclusion='success')
        with patch.object(self.service.graph, 'backend', reader):
            report = self.post().json()
            self.assertEqual('success', report['conclusion'])
            self.assertTrue(report['job_inventory_observed'])
            self.assertEqual(1, report['failed_job_count'])
            self.assertEqual(42, report['failure_jobs'][0]['job_id'])
            reader.paged.return_value = []
            self.assertEqual(0, self.post().json()['failed_job_count'])
            self.run_record.update(status='in_progress', conclusion=None)
            report = self.post().json()
            self.assertFalse(report['job_inventory_observed'])
            self.assertIsNone(report['failed_job_count'])

    def test_invalid_attempt_selections_are_rejected_before_provider_access(self):
        reader = self.reader()
        with patch.object(self.service.graph, 'backend', reader):
            for fields in ({'repository':'owner/..'}, {'run_id':True}, {'head_sha':'main'},
                           {'verify_source':'yes'}, {'unknown':True}):
                with self.subTest(fields=fields):
                    response = self.post(**fields)
                    self.assertEqual(422, response.status_code, response.text)
                    self.assertEqual('ci_attempt_selection_invalid', response.json()['error']['code'])
        reader.api.assert_not_called()
        reader.paged.assert_not_called()
