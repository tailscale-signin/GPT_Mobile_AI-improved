import json
import sys
import unittest

import requests
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import github_collection
from v14.engineering_backend import GitHubEngineeringBackend


class RestCollectionTests(unittest.TestCase):
    def collect(self, pages, maximum=100):
        calls = []
        def read(path, job, page_info):
            calls.append(path)
            rows, link, total = pages[len(calls) - 1]
            page_info['link'] = link
            return {'items': rows, 'total_count': total}
        return github_collection.collect(read, '/repos/owner/repo/issues?state=open', 'items', None, maximum), calls

    def test_bounded_thousands_of_commits_releases_issues_files_and_checks(self):
        from urllib.parse import parse_qs, urlsplit
        job = dict(data=dict(head_sha='a' * 40, actor_id=12), request={'repository': 'owner/repo'})
        for endpoint, key, column in (('commits', None, 'sha'), ('releases', None, 'id'),
                                      ('issues', None, 'id'), ('pulls/7/files', None, 'filename'),
                                      ('commits/' + 'a' * 40 + '/check-runs', 'check_runs', 'id')):
            path = '/repos/owner/repo/' + endpoint
            def read(resource, job, page_info):
                page = int(parse_qs(urlsplit(resource).query)['page'][0])
                page_info['link'] = (f'<https://api.github.com{path}?per_page=100&page={page + 1}>; rel="next"'
                                     if page < 30 else None)
                rows = [{column: f'{i:040x}' if column == 'sha' else f'file-{i}' if column == 'filename' else i}
                        for i in range((page - 1) * 100 + 1, 100 * page + 1)]
                return {key: rows, 'total_count': 3000} if key else rows
            rows = github_collection.collect(read, path, key, job, 3000)
            self.assertEqual(3000, len(rows))
            receipt = job['data']['collection_receipts'][-1]
            self.assertEqual((30, 3000, True, False), (receipt['pages'], receipt['observed_count'],
                                                      receipt['complete'], receipt['completion_authority']))
        self.assertEqual(5, len({r['scope_sha256'] for r in job['data']['collection_receipts']}))

    def test_incomplete_reads_supersede_prior_success_without_retaining_link_values(self):
        job = dict(data={}, request={})
        path = '/repos/owner/repo/commits'
        def read(resource, job, page_info):
            page_info['link'] = link
            return [{'sha': 'a' * 40}]
        link = None
        github_collection.collect(read, path, None, job, 1)
        link = '<https://api.github.com/repos/owner/repo/commits?per_page=1&after=private-marker>; rel="next"'
        with self.assertRaisesRegex(ValueError, 'pagination bound'):
            github_collection.collect(read, path, None, job, 1)
        receipt, = job['data']['collection_receipts']
        self.assertFalse(receipt['complete'])
        self.assertEqual('PAGE_BOUND_REACHED', receipt['terminal_reason'])
        self.assertNotIn('private-marker', json.dumps(receipt))
        for index in range(40):
            link = None
            github_collection.collect(read, path + '?path=' + str(index), None, job, 1)
        self.assertEqual(32, len(job['data']['collection_receipts']))

    def test_overlapping_commit_or_file_pages_cannot_establish_completeness(self):
        for column in ('filename', 'sha'):
            job = dict(data={}, request={})
            def read(resource, job, page_info):
                page_info['link'] = ('<https://api.github.com/repos/owner/repo/commits?per_page=5&page=2>; rel="next"'
                                     if resource.endswith('page=1') else None)
                return [{column: 'same'}]
            with self.assertRaisesRegex(ValueError, 'Duplicate'):
                github_collection.collect(read, '/repos/owner/repo/commits', None, job, 5)
            self.assertFalse(job['data']['collection_receipts'][-1]['complete'])

    def test_full_terminal_page_proves_exact_bound(self):
        rows = [{'id': i} for i in range(100)]
        result, calls = self.collect([(rows, None, 100)])
        self.assertEqual(rows, result)
        self.assertEqual(1, len(calls))

    def test_short_pages_follow_links_on_original_scoped_resource(self):
        def link(query):
            return '<https://api.github.com/repositories/42/issues?state=open&per_page=100&' + query + '>; rel="next"'
        rows, calls = self.collect([([{'id': 1}], link('after=signed%2Bmarker'), 3),
                                   ([{'id': 2}], link('after=another'), 3), ([{'id': 3}], None, 3)])
        self.assertEqual([1, 2, 3], [row['id'] for row in rows])
        self.assertEqual('/repos/owner/repo/issues?state=open&per_page=100&after=signed%2Bmarker', calls[1])

    def test_changed_filters_origins_repeated_data_and_incomplete_totals_fail(self):
        base = '<https://api.github.com/repos/owner/repo/issues?state=open&per_page=100&page=2>; rel="next"'
        for changed in (base.replace('api.github.com', 'example.org'), base.replace('state=open', 'state=all'),
                        base.replace('page=2', 'page=3'), base.replace('/issues', '/pulls')):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                self.collect([([{'id': 1}], changed, 2)])
        for pages in ([([{'id': 1}], base, 2), ([{'id': 1}], None, 2)],
                      [([{'id': 1}], None, 2)], [([{'id': 1}], base, 2), ([{'id': 2}], None, 3)]):
            with self.assertRaises(ValueError):
                self.collect(pages)


class WorkflowWindowTests(unittest.TestCase):
    head = 'a' * 40
    path = '/repos/owner/repo/actions/runs?head_sha=' + head

    def setUp(self):
        self.job = dict(data={'head_sha': self.head}, request={'repository': 'owner/repo'})
        self.calls = []
        self.fail = False
        self.rows = [{'head_sha': self.head, 'id': i + 1, 'created_at': github_collection._utc(1000000000 + i)}
                     for i in reversed(range(1001))]

    def read(self, path, job, page_info):
        from urllib.parse import parse_qs, urlsplit
        self.calls.append(path)
        params = parse_qs(urlsplit(path).query)
        self.assertEqual([self.head], params['head_sha'])
        rows = self.rows
        if 'created' in params:
            left, right = params['created'][0].split('..')
            rows = [row for row in rows if left <= row['created_at'] <= right]
        offset = (int(params['page'][0]) - 1) * 100
        if self.fail and offset == 100:
            raise requests.Timeout()
        return dict(workflow_runs=rows[offset:offset + 100], total_count=len(rows))

    def collect(self):
        return github_collection.collect(self.read, self.path, 'workflow_runs', self.job, 10000)

    @patch('v14.github_collection.time.time', new=lambda: 2000000700)
    @patch('v14.github_collection.time.sleep')
    def test_interrupted_partition_reuses_boundaries_but_refreshes_attempts(self, sleep):
        # The first window holds 501 records, so the timeout follows one full page.
        self.fail = True
        with self.assertRaises(requests.Timeout):
            self.collect()
        self.assertEqual([0.5, 1.0], [c.args[0] for c in sleep.call_args_list])
        self.assertEqual(1, len(set(self.calls[-3:])))
        partial = self.job['data']['collection_receipts'][-1]
        self.assertFalse(partial['complete'])
        self.assertEqual(100, partial['observed_count'])
        self.assertNotIn('created_at', json.dumps(self.job))
        self.job = json.loads(json.dumps(self.job))
        self.rows = [dict(row, run_attempt=2) for row in self.rows]
        self.fail = False
        self.calls.clear()
        result = self.collect()
        self.assertEqual(set(range(1, 1002)), {row['id'] for row in result})
        self.assertTrue(all(row['run_attempt'] == 2 for row in result))
        receipt, = self.job['data']['collection_receipts']
        self.assertTrue(receipt['complete'])
        self.assertFalse(receipt['completion_authority'])
        self.assertEqual(1001, receipt['observed_count'])

    def test_duplicate_and_off_revision_runs_never_qualify(self):
        for field, value in [('id', 1000), ('head_sha', 'b' * 40)]:
            with self.subTest(field=field):
                previous = self.rows[0]
                self.rows[0] = dict(previous, **{field: value})
                with self.assertRaises(ValueError):
                    self.collect()
                self.assertFalse(self.job['data']['collection_receipts'][-1]['complete'])
                self.rows[0] = previous

    @patch('v14.github_collection.time.time', new=lambda: 2000001546)
    @patch('v14.github_collection.time.sleep', new=lambda _: None)
    def test_checkpoint_includes_completed_newer_window(self):
        # Split at 1000000923. All 78 newer runs precede page one of the older window.
        self.fail = True
        with self.assertRaises(requests.Timeout):
            self.collect()
        partial, = self.job['data']['collection_receipts']
        self.assertEqual(178, partial['observed_count'])
        self.assertEqual(2, partial['pages'])
        self.assertFalse(partial['complete'])

    def test_new_attempt_during_traversal_invalidates_complete_pages(self):
        def changed(path, job, page_info):
            response = self.read(path, job, page_info)
            if 'created=' not in path and len(self.calls) > 1:
                response['workflow_runs'][0] = dict(response['workflow_runs'][0], run_attempt=2)
            return response
        with self.assertRaisesRegex(ValueError, 'changed during traversal'):
            github_collection.collect(changed, self.path, 'workflow_runs', self.job, 10000)
        self.assertFalse(self.job['data']['collection_receipts'][-1]['complete'])

    def test_single_second_overflow_and_explicit_bound_fail_closed(self):
        for row in self.rows:
            row['created_at'] = self.rows[0]['created_at']
        with self.assertRaisesRegex(ValueError, 'partitioned further'):
            self.collect()
        self.assertLess(len(self.calls), 80)
        with self.assertRaisesRegex(ValueError, 'pagination bound'):
            github_collection.collect(self.read, self.path, 'workflow_runs', self.job, 1000)

    def test_no_retry_for_tls_or_rate_limit(self):
        for error in (requests.exceptions.SSLError(), requests.HTTPError(response=SimpleNamespace(status_code=429))):
            read = Mock(side_effect=error)
            with self.assertRaises(type(error)):
                github_collection.collect(read, self.path, 'workflow_runs', self.job, 10000)
            read.assert_called_once()


class FailureLogTests(unittest.TestCase):
    def setUp(self):
        self.backend = GitHubEngineeringBackend(SimpleNamespace())
        self.sha = 'a' * 40
        self.job = {'id': 'eng_fixture', 'revision': 3, 'state': 'VERIFY',
                    'request': {'repository': 'owner/repo', 'branch': 'work'}, 'data': {'head_sha': self.sha}}
        self.run = dict(id=7, workflow_id=11, event='push', head_branch='work', head_sha=self.sha,
                        run_attempt=2, conclusion='failure', status='completed')
        self.entry = dict(id=20, name='Build', run_id=7, run_attempt=2, head_sha=self.sha, conclusion='failure',
                          steps=[dict(number=3, name='cleanup', conclusion='failure'),
                                 dict(number=2, name='compile', conclusion='failure')])
        self.details = [{'detailsUrl': 'https://github.com/owner/repo/actions/runs/7/job/20'}]

    def test_linked_job_uses_exact_attempt_and_first_failed_step(self):
        self.backend.api = Mock(side_effect=[self.run, 'password: String ' + 'ghs_' + 'v' * 36 + '\nCompilation failed'])
        self.backend.paged = Mock(return_value=[dict(self.entry, run_attempt=1), dict(self.entry, head_sha='b'*40),
                                                dict(self.entry, id=19), self.entry])
        result = self.backend.failure_logs(self.job, self.details)
        self.assertEqual([(7, 2, 20, 'compile')], [(r['run_id'], r['attempt'], r['job_id'], r['step_name']) for r in result])
        self.backend.paged.assert_called_once_with('/repos/owner/repo/actions/runs/7/attempts/2/jobs', 'jobs', self.job)
        self.assertEqual('password: String [redacted]\nCompilation failed', result[0]['excerpt'])
        self.assertEqual('/repos/owner/repo/actions/jobs/20/logs', self.backend.api.call_args.args[0])

    def test_current_success_or_new_pending_attempt_suppresses_historical_failure(self):
        for updated in (dict(self.run, id=9, conclusion='success'), dict(self.run, run_attempt=3, status='in_progress')):
            self.backend.paged = Mock(return_value=[self.run, updated])
            self.backend.api = Mock()
            self.assertEqual([], self.backend.failure_logs(self.job))
            self.backend.api.assert_not_called()
            self.assertEqual(1, self.backend.paged.call_count)

    def test_failure_groups_use_explicit_diagnostic_evidence(self):
        from v14.engineering_ci_failure import diagnostic_signal
        signals = [diagnostic_signal({'excerpt': line}) for line in (
            'job 71: no space left on device in /tmp/a', 'job 99: no space left on device in /tmp/b',
            'src/Main.kt:42: error: Unresolved reference: compile', 'process exited with code 1')]
        self.assertEqual(['infrastructure', 'infrastructure', 'source', 'unclassified'], [item['category'] for item in signals])
        self.assertEqual(signals[0]['fingerprint'], signals[1]['fingerprint'])
        self.assertNotEqual(signals[0]['fingerprint'], signals[2]['fingerprint'])
        self.assertNotIn('fingerprint', signals[3])

    def test_log_transport_retains_split_early_compiler_signal_and_tail_before_persistence(self):
        response = Mock(status_code=200, headers={})
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        response.iter_content.return_value = [b'compile\nsrc/Foo.kt:12: err', b'or: Unresolved reference: run Bearer content-fixture fixture-gateway-sign-in\n',
                                             b'noise\n' * 60000, b'Final tool exit 1']
        receipts = []
        self.backend.record_evidence = lambda job, row: receipts.append(row)
        self.backend.token = lambda: self.backend.valid_token('fixture-gateway-sign-in')
        with patch('requests.request', return_value=response), patch('v14.engineering_secret_scan._held', {}):
            text = self.backend.api('/repos/owner/repo/actions/jobs/20/logs', job=self.job, text=True)
        self.assertEqual(text, receipts[0]['result'])
        self.assertLessEqual(len(text), 12000)
        self.assertIn('src/Foo.kt:12: error: Unresolved reference: run', text)
        self.assertTrue(text.endswith('Final tool exit 1'))
        self.assertIn('Bearer content-fixture [redacted]', text)
        self.assertNotIn('fixture-gateway-sign-in', text)

    def test_equivalent_failures_retain_bound_run_attempt_job_and_step(self):
        from v14.engineering_ci_failure import diagnostic_signal, equivalent_failures
        def observed(run, job, text):
            return dict(run_id=run, attempt=2, job_id=job, head_sha=self.job['data']['head_sha'],
                        step_number=3, diagnosis=diagnostic_signal({'excerpt': text}))
        rows = [observed(7, 10, 'no space left on device in temp'),
                observed(7, 11, 'worker stopped'), observed(8, 23, 'no space left on device in build'),
                observed(9, 35, 'src/Foo.kt:12: error: Unresolved reference x')]
        groups = equivalent_failures(rows)
        self.assertEqual(['infrastructure'], [group['category'] for group in groups])
        self.assertEqual([(7, 2, 10, 3), (8, 2, 23, 3)],
                         [(j['run_id'], j['attempt'], j['job_id'], j['step_number']) for j in groups[0]['jobs']])
        self.assertTrue(all(j['head_sha'] == self.job['data']['head_sha'] for j in groups[0]['jobs']))

    def test_signed_ci_log_redirect_has_separate_receipt_and_no_signed_url(self):
        self.backend.token = lambda: 'fixture-token'
        self.backend.record_evidence = Mock(side_effect=[{'receipt_id': 'download'}, {'receipt_id': 'primary'}])
        path = '/repos/owner/repo/actions/jobs/20/logs'
        signed = 'https://fixtures.blob.core.windows.net/logs?private-signature=fixture-value'
        for payload_error in (None, requests.HTTPError('signed-download-private-detail')):
            with self.subTest(payload_error=bool(payload_error)), patch('requests.request') as request, patch('requests.get') as get:
                self.backend.record_evidence.reset_mock(side_effect=True)
                self.backend.record_evidence.side_effect = [{'receipt_id': 'download'}, {'receipt_id': 'primary'}]
                response = request.return_value.__enter__.return_value
                response.status_code = 302
                response.headers = {'Location': signed}
                download = get.return_value.__enter__.return_value
                download.status_code = 200 if payload_error is None else 403
                download.raise_for_status.side_effect = payload_error
                download.iter_content.return_value = [b'build diagnostic']
                if payload_error is None:
                    self.assertEqual('build diagnostic', self.backend.api(path, job=self.job, text=True))
                else:
                    with self.assertRaises(requests.HTTPError) as error:
                        self.backend.api(path, job=self.job, text=True)
                    self.assertIs(payload_error, error.exception)
                get.assert_called_once_with(signed, timeout=(10, 30), allow_redirects=False, stream=True)
                aux, primary = [call.args[1] for call in self.backend.record_evidence.call_args_list]
                self.assertEqual(('LOG_DOWNLOAD', path, download.status_code, payload_error is None, self.job['id']),
                                 tuple(aux[key] for key in ('request_role', 'path', 'status', 'success', 'job_id')))
                self.assertGreaterEqual(aux['transport_and_decode_ms'], 0)
                self.assertGreaterEqual(primary['initial_response_headers_ms'], 0)
                self.assertEqual(302, primary['initial_http_status'])
                self.assertEqual(payload_error is None, primary['success'])
                self.assertEqual({'receipt_id': 'primary'}, self.job['data']['latest_evidence'])
                self.assertNotIn('result', aux)
                self.assertNotIn('fixture-value', json.dumps([aux, primary]))
                self.assertNotIn('signed-download-private-detail', json.dumps([aux, primary]))

    def test_transport_bounds_ci_text_and_removes_its_own_sign_in_before_persisting(self):
        response = Mock(status_code=200, headers={})
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        response.iter_content.return_value = [b'x' * 16000 + b' Bearer content-fixture fixture-gateway-sign-in']
        receipts = []
        self.backend.record_evidence = lambda job, row: receipts.append(row)
        self.backend.token = lambda: self.backend.valid_token('fixture-gateway-sign-in')
        with patch('requests.request', return_value=response), patch('v14.engineering_secret_scan._held', {}):
            text = self.backend.api('/repos/owner/repo/actions/jobs/20/logs', job=self.job, text=True)
        self.assertEqual(12000, len(text))
        self.assertEqual(text, receipts[0]['result'])
        self.assertTrue(text.endswith(' Bearer content-fixture [redacted]'))
        self.assertNotIn('fixture-gateway-sign-in', json.dumps(receipts))

    def test_dotted_installation_token_is_fully_redacted_across_log_chunks(self):
        token = 'ghs_' + '123456_' + 'H' * 20 + '.' + 'P_-' * 140 + '.' + 'S' * 67
        response = Mock(status_code=200, headers={})
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        response.iter_content.return_value = [b'x' * 16000 + b' ', token[:41].encode(), token[41:300].encode(), token[300:].encode()]
        receipts = []
        self.backend.record_evidence = lambda job, row: receipts.append(row)
        self.backend.token = lambda: 'fixture'
        with patch('requests.request', return_value=response):
            text = self.backend.api('/repos/owner/repo/actions/jobs/20/logs', job=self.job, text=True)
        self.assertEqual(12000, len(text))
        self.assertTrue(text.endswith(' [redacted]'))
        self.assertEqual(text, receipts[0]['result'])
        for fragment in token.split('.'):
            self.assertNotIn(fragment, json.dumps(receipts))
