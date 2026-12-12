"""Deterministic contracts for the live host runner; these never contact GitHub.

The actual runner/core are imported with a requests port so the standard-library
test suite also runs on machines that have not installed the optional live client.
"""
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import types
import unittest
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, unquote, urlsplit


SCRIPTS = Path(__file__).resolve().parents[1]
requests = types.ModuleType('requests')
requests.RequestException = type('RequestException', (Exception,), {})
requests.ConnectionError = requests.RequestException
requests.request = Mock(side_effect=AssertionError('Unexpected live HTTP request'))
requests.get = Mock(side_effect=AssertionError('Unexpected live log download'))


def load(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / (name + '.py'))
    return spec, importlib.util.module_from_spec(spec)


core_spec, core = load('github_conformance_core')
suite_spec, acceptance = load('github_capability_acceptance')
with patch.dict(sys.modules, {'requests': requests, 'github_conformance_core': core}):
    core_spec.loader.exec_module(core)
    suite_spec.loader.exec_module(acceptance)


SHA = 'a' * 40
FIXTURE_SHA = 'b' * 40
NEXT_SHA = 'c' * 40
RUN_ID = '0123456789abcdef01234567'


class Response:
    def __init__(self, status=200, body=None, headers=None, raw=None):
        self.status_code, self.headers = status, headers or {}
        self.raw = raw if raw is not None else json.dumps({} if body is None else body).encode()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def iter_content(self, size):
        yield self.raw


class Clock:
    def __init__(self):
        self.elapsed, self.sleeps = 0.0, []

    def __call__(self):
        return self.elapsed

    def sleep(self, seconds):
        self.sleeps.append(seconds)
        self.elapsed += seconds


class SequenceApi:
    def __init__(self, *responses):
        self.context = {'repository': 'owner/source', 'commit_sha': SHA}
        self.responses, self.calls = list(responses), []

    def call(self, method, path, *args, **kwargs):
        self.calls.append((method, path))
        result = self.responses.pop(0)
        if isinstance(result, BaseException):
            raise result
        return result


def response(body=None, status=200, headers=None):
    return core.ApiResponse(status, {} if body is None else body, headers or {}, 'http-test')


class FixtureApi:
    """Small stateful HTTP port; remote effects survive runner/process replacement."""
    def __init__(self):
        self.context, self.receipts, self.calls = {}, [], []
        self.source_sha, self.fixture_sha = SHA, FIXTURE_SHA
        self.account = {'id': 7, 'login': 'fixture-tester'}
        self.source_metadata = {'id': 1300192, 'full_name': 'owner/source', 'permissions': {'pull': True}}
        self.metadata = {'id': 1300193, 'full_name': 'owner/fixtures', 'private': True, 'default_branch': 'main',
                         'topics': [core.FIXTURE_TOPIC], 'permissions': {'push': True}}
        self.refs, self.labels, self.issues = {}, {}, []
        self.tags, self.files, self.commits = {}, {}, {}
        self.comments, self.pulls, self.releases = [], [], []
        self.after_effect = {}

    def call(self, method, path, body=None, operation='read', **kwargs):
        self.calls.append((method, path, body, operation))
        status, value = self.route(method, path, body)
        receipt_id = 'fake-' + str(len(self.receipts) + 1)
        self.receipts.append({'receipt_id': receipt_id, 'method': method, 'path': path,
                              'operation': operation, 'response_status': status})
        effect = self.after_effect.pop(operation, None)
        if effect:
            raise effect
        return core.ApiResponse(status, value, {}, receipt_id)

    def route(self, method, path, body):
        clean = urlsplit(path).path
        query = parse_qs(urlsplit(path).query)
        if method == 'GET':
            if clean == '/user':
                return 200, dict(self.account)
            if clean == '/repos/owner/source':
                return 200, dict(self.source_metadata)
            if clean == '/repos/owner/source/git/ref/heads/feature':
                return 200, {'object': {'sha': self.source_sha}}
            if clean == '/repos/owner/source/branches/feature':
                return 200, {'name': 'feature', 'protected': True}
            if clean == '/repos/owner/source/rules/branches/feature':
                return 200, []
            if clean == '/repos/owner/fixtures':
                return 200, self.metadata
            if clean == '/repos/owner/fixtures/git/ref/heads/main':
                return 200, {'object': {'sha': self.fixture_sha}}
        if clean.startswith('/repos/owner/fixtures/git/ref/heads/') and method == 'GET':
            name = clean.split('/git/ref/heads/', 1)[1]
            return (200, {'object': {'sha': self.refs[name]}}) if name in self.refs else (404, {})
        if clean == '/repos/owner/fixtures/git/refs' and method == 'POST':
            if body['ref'].startswith('refs/tags/'):
                self.tags[body['ref'].removeprefix('refs/tags/')] = body['sha']
            else:
                self.refs[body['ref'].removeprefix('refs/heads/')] = body['sha']
            return 201, {'object': {'sha': body['sha']}}
        if clean.startswith('/repos/owner/fixtures/git/refs/heads/') and method == 'DELETE':
            self.refs.pop(clean.split('/git/refs/heads/', 1)[1], None)
            return 204, {}
        if clean.startswith('/repos/owner/fixtures/git/ref/tags/') and method == 'GET':
            name = clean.split('/git/ref/tags/', 1)[1]
            return (200, {'object': {'sha': self.tags[name]}}) if name in self.tags else (404, {})
        if clean.startswith('/repos/owner/fixtures/git/refs/tags/') and method == 'DELETE':
            self.tags.pop(clean.split('/git/refs/tags/', 1)[1], None)
            return 204, {}
        if clean.startswith('/repos/owner/fixtures/contents/'):
            name = clean.split('/contents/', 1)[1]
            if method == 'GET':
                return (200, self.files[name]) if name in self.files else (404, {})
            if method == 'PUT':
                self.files[name] = {'content': body['content'], 'sha': 'd' * 40, 'encoding': 'base64'}
                parent = self.refs[body['branch']]
                self.commits[NEXT_SHA] = {'message': body['message'], 'parents': [{'sha': parent}]}
                self.refs[body['branch']] = NEXT_SHA
                return 201, {'content': self.files[name], 'commit': {'sha': NEXT_SHA}}
        if clean.startswith('/repos/owner/fixtures/git/commits/') and method == 'GET':
            sha = clean.rsplit('/', 1)[1]
            return (200, self.commits[sha]) if sha in self.commits else (404, {})
        if clean == '/repos/owner/fixtures/pulls':
            if method == 'GET':
                return 200, [dict(item) for item in self.pulls if query.get('state') != ['open'] or item['state'] == 'open']
            if method == 'POST':
                item = dict(body, id=201 + len(self.pulls), number=21 + len(self.pulls), state='open')
                item['head'] = {'ref': body['head'], 'sha': self.refs[body['head']]}
                item['base'] = {'ref': body['base']}
                self.pulls.append(item)
                return 201, item
        if clean.startswith('/repos/owner/fixtures/pulls/'):
            number = int(clean.rsplit('/', 1)[1])
            item = next((item for item in self.pulls if item['number'] == number), None)
            if not item:
                return 404, {}
            if method == 'PATCH':
                item.update(body)
            return 200, dict(item)
        if clean == '/repos/owner/fixtures/labels' and method == 'POST':
            item = dict(body, id=11)
            self.labels[body['name']] = item
            return 201, item
        if clean.startswith('/repos/owner/fixtures/labels/'):
            name = unquote(clean.split('/labels/', 1)[1])
            if method == 'GET':
                return (200, self.labels[name]) if name in self.labels else (404, {})
            if method == 'DELETE':
                return (204, {}) if self.labels.pop(name, None) is not None else (404, {})
        if clean == '/repos/owner/fixtures/issues':
            if method == 'GET':
                return 200, [dict(item) for item in self.issues]
            if method == 'POST':
                item = dict(body, id=100 + len(self.issues), number=1 + len(self.issues), state='open')
                self.issues.append(item)
                return 201, item
        if clean == '/repos/owner/fixtures/issues/comments' and method == 'GET':
            return 200, [dict(item) for item in self.comments]
        if clean.startswith('/repos/owner/fixtures/issues/comments/'):
            number = int(clean.rsplit('/', 1)[1])
            item = next((item for item in self.comments if item['id'] == number), None)
            if item is None:
                return 404, {}
            if method == 'DELETE':
                self.comments.remove(item)
                return 204, {}
            return 200, dict(item)
        if clean.startswith('/repos/owner/fixtures/issues/'):
            tail = clean.split('/issues/', 1)[1]
            if tail.endswith('/comments'):
                number = int(tail.split('/')[0])
                if method == 'GET':
                    return 200, [dict(item) for item in self.comments if item['issue_number'] == number]
                if method == 'POST':
                    item = dict(body, id=301 + len(self.comments), issue_number=number)
                    self.comments.append(item)
                    return 201, item
            if tail.isdigit():
                item = next((item for item in self.issues if item['number'] == int(tail)), None)
                if item is None:
                    return 404, {}
                if method == 'PATCH':
                    item.update(body)
                if method in ('GET', 'PATCH'):
                    return 200, dict(item)
        if clean == '/repos/owner/fixtures/releases':
            if method == 'GET':
                return 200, [dict(item) for item in self.releases]
            if method == 'POST':
                item = dict(body, id=401 + len(self.releases))
                self.releases.append(item)
                return 201, item
        if clean.startswith('/repos/owner/fixtures/releases/'):
            number = int(clean.rsplit('/', 1)[1])
            item = next((item for item in self.releases if item['id'] == number), None)
            if item is None:
                return 404, {}
            if method == 'DELETE':
                self.releases.remove(item)
                return 204, {}
            return 200, dict(item)
        raise AssertionError('Unexpected fake API route: ' + method + ' ' + path)


class ConformanceCase(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.clock = Clock()

    def assert_error(self, code, function, status=None):
        with self.assertRaises(core.QualificationError) as caught:
            function()
        self.assertEqual(code, caught.exception.code)
        if status:
            self.assertEqual(status, caught.exception.status)

    def make_suite(self, api=None, ready=True, **changes):
        args = types.SimpleNamespace(repository='owner/source', source_branch='feature', source_sha=SHA,
                                     pr=None, fixture_repository='owner/fixtures', allow_fixture_writes=True,
                                     output=self.directory / 'report.json', journal=self.directory / 'journal.json',
                                     run_id=RUN_ID, max_pages=10, poll_seconds=3, poll_interval=1,
                                     inaccessible_repository=None, cleanup_only=False)
        for key, value in changes.items():
            setattr(args, key, value)
        api = api or FixtureApi()
        suite = acceptance.Suite(args, api, self.clock.sleep, self.clock)
        api.receipts = suite.receipts
        if ready:
            suite.revision_lock()
            suite.permission_preflight()
        return suite, api


class ReadOnlyApi(FixtureApi):
    """Full read-mode service port; any unexpected write fails the test immediately."""
    def route(self, method, path, body):
        clean = urlsplit(path).path
        if method == 'GET':
            inventories = {
                '/repos/owner/source/issues': [{'id': 1, 'body': 'Private text must not enter a checkpoint'}],
                '/repos/owner/source/branches': [{'name': 'main'}, {'name': 'feature'}],
                '/repos/owner/source/commits': [{'sha': SHA}, {'sha': NEXT_SHA}],
                '/repos/owner/source/releases': [{'id': 21}],
                '/repos/owner/source/tags': [{'name': 'v1'}, {'name': 'v2'}],
                '/repos/owner/source/pulls': [{'id': 31, 'number': 1}],
                '/repos/owner/source/actions/workflows': {'total_count': 1, 'workflows': [{'id': 41}]},
                '/search/issues': {'total_count': 1, 'items': [{'id': 1}]},
            }
            if clean in inventories:
                return 200, inventories[clean]
            if clean.startswith(('/repos/owner/missing-', '/repos/owner/source/commits/invalid-',
                                 '/repos/owner/source/actions/workflows/missing-')):
                return 404, {}
        if method == 'POST' and clean == '/graphql':
            return 200, {'data': {'repository': {'nameWithOwner': 'owner/source'}, 'viewer': {'login': self.account['login']}}}
        if method != 'GET':
            raise AssertionError('Read-only run attempted a mutation: ' + method + ' ' + path)
        return super().route(method, path, body)


class TransportTests(ConformanceCase):
    def test_nested_receipts_and_paths_redact_entire_installation_tokens(self):
        modern = 'ghs_' + '123456_' + 'H' * 20 + '.' + 'P_-' * 140 + '.' + 'S' * 67
        for token in (modern, 'ghs_' + 'A' * 36, 'ghp_' + 'A' * 36,
                      'ghs_' + '123_' + 'A_-' * 2000 + '.' + 'B' * 20 + '.' + 'C' * 20):
            with self.subTest(length=len(token)):
                self.assertEqual({'items': [{'message': 'before [REDACTED] after'}]},
                                 core.redact({'items': [{'message': 'before ' + token + ' after'}]}))
                path = core.redact_path('/repos/owner/' + token + '?q=' + token)
                self.assertEqual('/repos/owner/[REDACTED]?q=[REDACTED]', unquote(path))

    def test_host_and_android_select_the_same_explicit_api_version(self):
        native = (SCRIPTS.parent / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt').read_text()
        self.assertIn('const val API_VERSION = "' + core.API_VERSION + '"', native)

    def test_repository_alias_binding_is_scoped_to_the_authenticated_credential(self):
        request = Mock(return_value=Response(body={'id': 1300192, 'full_name': 'owner/source'}))
        api = core.Transport('credential-a', {}, [], request)
        api.call('GET', '/repos/owner/source')
        self.assertEqual(1300192, api.repository_id('/repos/owner/source/issues'))
        self.assertIsNone(api.repository_id('/repos/owner/other/issues'))
        api.credential = 'credential-b'
        self.assertIsNone(api.repository_id('/repos/owner/source/issues'))

    def test_reads_retry_transient_http_and_record_each_attempt(self):
        request = Mock(side_effect=[Response(503), Response(200, {'id': 9}, {
            'X-GitHub-Request-ID': 'request-2', 'X-RateLimit-Remaining': '20', 'Deprecation': '@1800000000'})])
        receipts = []
        api = core.Transport('test-secret', {'commit_sha': SHA}, receipts, request, self.clock.sleep, self.clock)
        self.assertEqual(9, api.call('GET', '/user').body['id'])
        self.assertEqual([0, 1], [item['retry_count'] for item in receipts])
        self.assertEqual('request-2', receipts[-1]['github_request_id'])
        self.assertEqual('20', receipts[-1]['rate_limit']['remaining'])
        self.assertEqual('@1800000000', receipts[-1]['deprecation'])
        self.assertEqual(core.API_VERSION, request.call_args.kwargs['headers']['X-GitHub-Api-Version'])
        self.assertFalse(request.call_args.kwargs['allow_redirects'])
        self.assertNotIn('test-secret', json.dumps(receipts))

    def test_unknown_mutation_is_dispatched_once_and_diagnosed_possibly_applied(self):
        request = Mock(side_effect=requests.ConnectionError('lost response'))
        receipts = []
        api = core.Transport('credential', {}, receipts, request, self.clock.sleep, self.clock)
        self.assert_error('TRANSPORT_OUTCOME_UNKNOWN', lambda: api.call('POST', '/repos/owner/fixtures/issues', {'title': 'fixture'}), 'INCONCLUSIVE')
        self.assertEqual(1, request.call_count)
        self.assertEqual(1, len(receipts))

    def test_sensitive_query_and_nested_body_values_are_absent_from_receipts(self):
        receipts = []
        api = core.Transport('credential', {}, receipts, Mock(return_value=Response()), self.clock.sleep, self.clock)
        api.call('GET', '/user?access_token=ordinary-secret-value&client_secret=another-value&page=2',
                 {'nested': {'password': 'private-value'}, 'description': 'ghp_ABCDEFGH123'})
        serialized = json.dumps(receipts)
        for secret in ('ordinary-secret-value', 'another-value', 'private-value', 'ghp_ABCDEFGH123'):
            self.assertNotIn(secret, serialized)
        self.assertIn('page=2', serialized)

    def test_untrusted_continuations_never_receive_credentials(self):
        request = Mock()
        api = core.Transport('credential', {}, [], request)
        for path in ('https://example.invalid/page', 'https://api.github.com.evil.invalid/page',
                     'http://api.github.com/page', '//api.github.com/page', '/repos\\outside'):
            with self.subTest(path=path), self.assertRaises(core.QualificationError):
                api.call('GET', path)
        request.assert_not_called()

    def test_long_rate_limit_retains_partial_without_blocking_sleep(self):
        receipts = []
        request = Mock(return_value=Response(429, headers={'Retry-After': '120'}))
        api = core.Transport('credential', {}, receipts, request, self.clock.sleep, self.clock)
        result = api.call('GET', '/user')
        self.assert_error('RATE_LIMITED', lambda: core.accepted(result), 'PARTIAL')
        self.assertFalse(self.clock.sleeps)
        self.assertEqual(1, request.call_count)

    def test_schema_contract_accepts_additive_fields_but_not_boolean_ids(self):
        self.assertEqual(1, core.require_fields({'id': 1, 'new': []}, {'id': int})['id'])
        self.assert_error('API_CONTRACT_CHANGED', lambda: core.require_fields({'id': True}, {'id': int}), 'FAILED')
        api = core.Transport('credential', {}, [], Mock(return_value=Response(raw=b'not-json')))
        self.assert_error('API_CONTRACT_CHANGED', lambda: api.call('GET', '/user'), 'FAILED')

    def test_negative_http_outcomes_retain_authorization_absence_and_rate_distinctions(self):
        cases = [
            ('revoked token', 401, {}, 'AUTHORIZATION_DENIED', 'NOT_AUTHORIZED'),
            ('insufficient permission', 403, {}, 'AUTHORIZATION_DENIED', 'NOT_AUTHORIZED'),
            ('inaccessible private repository', 404, {}, 'RESOURCE_ABSENT_OR_INACCESSIBLE', 'BLOCKED_PREREQUISITE'),
            ('nonexistent repository', 404, {}, 'RESOURCE_ABSENT_OR_INACCESSIBLE', 'BLOCKED_PREREQUISITE'),
            ('invalid SHA', 422, {}, 'UNEXPECTED_HTTP_STATUS', 'FAILED'),
            ('protected branch denial', 403, {}, 'AUTHORIZATION_DENIED', 'NOT_AUTHORIZED'),
            ('protected branch validation', 422, {}, 'UNEXPECTED_HTTP_STATUS', 'FAILED'),
            ('missing workflow', 404, {}, 'RESOURCE_ABSENT_OR_INACCESSIBLE', 'BLOCKED_PREREQUISITE'),
            ('primary rate limit', 403, {'x-ratelimit-remaining': '0'}, 'RATE_LIMITED', 'PARTIAL'),
            ('secondary rate limit', 429, {}, 'RATE_LIMITED', 'PARTIAL'),
        ]
        for label, status, headers, code, terminal in cases:
            with self.subTest(label=label):
                self.assert_error(code, lambda: core.accepted(response(status=status, headers=headers)), terminal)


class PaginationTests(ConformanceCase):
    path = '/repos/owner/source/issues?per_page=2'
    next_url = 'https://api.github.com/repos/owner/source/issues?per_page=2&page=2'

    def test_canonical_repository_link_uses_authenticated_metadata_and_retains_page_progress(self):
        canonical = 'https://api.github.com/repositories/1300192/issues?per_page=2&page=2'
        request = Mock(side_effect=[
            Response(body=[{'id': 1}, {'id': 2}], headers={'Link': '<' + canonical + '>; rel="next"'}),
            Response(body={'id': 1300192, 'full_name': 'owner/source'}),
            Response(body=[{'id': 3}]),
        ])
        api = core.Transport('credential', {'commit_sha': SHA}, [], request)
        state = core.traverse(api, self.path)
        self.assertEqual((3, 2, 'PASSED'), (state['count'], state['pages'], state['status']))
        self.assertEqual(['https://api.github.com' + self.path, 'https://api.github.com/repos/owner/source', canonical],
                         [call.args[1] for call in request.call_args_list])
        self.assertEqual(1300192, api.repository_id(self.path))

    def test_preflight_repository_binding_avoids_an_extra_metadata_request(self):
        canonical = 'https://api.github.com/repositories/1300192/issues?per_page=2&page=2'
        request = Mock(side_effect=[Response(body={'id': 1300192, 'full_name': 'owner/source'}),
                                   Response(body=[{'id': 1}], headers={'Link': '<' + canonical + '>; rel="next"'}),
                                   Response(body=[{'id': 2}])])
        api = core.Transport('credential', {}, [], request)
        api.call('GET', '/repos/owner/source')
        self.assertTrue(core.traverse(api, self.path)['complete'])
        self.assertEqual(3, request.call_count)

    def test_wrong_repository_alias_or_unverified_metadata_keeps_first_page_without_following(self):
        canonical = 'https://api.github.com/repositories/1300192/issues?per_page=2&page=2'
        for metadata in ({'id': 999, 'full_name': 'owner/source'}, {'id': 1300192, 'full_name': 'owner/other'},
                         {'id': '1300192', 'full_name': 'owner/source'}, {'id': True, 'full_name': 'owner/source'}):
            with self.subTest(metadata=metadata):
                request = Mock(side_effect=[Response(body=[{'id': 1}], headers={'Link': '<' + canonical + '>; rel="next"'}),
                                           Response(body=metadata)])
                state = core.traverse(core.Transport('credential', {}, [], request), self.path)
                self.assertEqual((1, 1, 'PARTIAL'), (state['count'], state['pages'], state['status']))
                self.assertEqual('CONTINUATION_INVALID', state['completion_state'])
                self.assertIsNone(state['next'])
                self.assertEqual(2, request.call_count)

    def test_resuming_a_canonical_cursor_reverifies_its_repository_under_the_new_transport(self):
        canonical = 'https://api.github.com/repositories/1300192/issues?per_page=2&page=2'
        initial = Mock(side_effect=[Response(body=[{'id': 1}], headers={'Link': '<' + canonical + '>; rel="next"'}),
                                    Response(body={'id': 1300192, 'full_name': 'owner/source'})])
        state = core.traverse(core.Transport('credential', {'commit_sha': SHA}, [], initial), self.path, max_pages=1)
        resumed = Mock(side_effect=[Response(body={'id': 1300192, 'full_name': 'owner/source'}), Response(body=[{'id': 2}])])
        result = core.traverse(core.Transport('credential', {'commit_sha': SHA}, [], resumed), self.path, checkpoint=state)
        self.assertTrue(result['complete'])
        self.assertEqual((2, 2), (result['count'], result['pages']))
        self.assertEqual(['https://api.github.com/repos/owner/source', canonical], [call.args[1] for call in resumed.call_args_list])

    def test_skipped_duplicate_or_fragment_page_cursors_never_erase_observed_rows(self):
        for target in (self.next_url.replace('page=2', 'page=3'), self.next_url + '&page=2', self.next_url + '#fragment'):
            with self.subTest(target=target):
                api = SequenceApi(response([{'id': 17}], headers={'link': '<' + target + '>; rel="next"'}))
                state = core.traverse(api, self.path)
                self.assertEqual((1, 1, 'PARTIAL'), (state['count'], state['pages'], state['status']))
                self.assertEqual('CONTINUATION_INVALID', state['completion_state'])
                self.assertIsNone(state['next_cursor'])
                self.assertEqual(1, len(api.calls))

    def test_all_pages_follow_exact_next_links_and_report_final_unique_count(self):
        api = SequenceApi(response([{'id': 1}, {'id': 2}], headers={'link': '<' + self.next_url + '>; rel="next"'}),
                          response([{'id': 3}]))
        state = core.traverse(api, self.path)
        self.assertTrue(state['complete'])
        self.assertEqual((3, 2, 'PASSED'), (state['count'], state['pages'], state['status']))
        self.assertEqual(self.next_url, api.calls[1][1])

    def test_empty_page_with_next_is_unfinished_and_resumes_exact_failed_page(self):
        saved = []
        api = SequenceApi(response([], headers={'link': '<' + self.next_url + '>; rel="next"'}),
                          core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'read interrupted', 'PARTIAL'))
        state = core.traverse(api, self.path, save=lambda value: saved.append(json.loads(json.dumps(value))))
        self.assertFalse(state['complete'])
        self.assertEqual(0, state['count'])
        self.assertEqual(self.next_url, state['next'])
        resumed = SequenceApi(response([{'id': 7}]))
        result = core.traverse(resumed, self.path, checkpoint=saved[-1])
        self.assertTrue(result['complete'])
        self.assertEqual([('GET', self.next_url)], resumed.calls)
        self.assertEqual(1, result['count'])

    def test_repeated_next_cursor_and_page_ceiling_remain_partial(self):
        first = 'https://api.github.com' + self.path
        api = SequenceApi(response([{'id': 1}], headers={'link': '<' + first + '>; rel="next"'}))
        state = core.traverse(api, self.path)
        self.assertEqual('REPEATED_CURSOR', state['reason'])
        self.assertFalse(state['complete'])
        api = SequenceApi(response([], headers={'link': '<' + self.next_url + '>; rel="next"'}))
        state = core.traverse(api, self.path, max_pages=1)
        self.assertEqual('PAGE_LIMIT', state['reason'])
        self.assertEqual(self.next_url, state['next'])

    def test_cursor_cannot_change_query_scope_or_origin(self):
        for url in ('https://evil.invalid/repos/owner/source/issues?per_page=2&page=2',
                    'https://api.github.com/repos/owner/other/issues?per_page=2&page=2',
                    'https://api.github.com/repos/owner/source/issues?per_page=99&page=2'):
            with self.subTest(url=url):
                api = SequenceApi(response([], headers={'link': '<' + url + '>; rel="next"'}))
                state = core.traverse(api, self.path)
                self.assertFalse(state['complete'])
                self.assertEqual(1, len(api.calls))

    def test_malformed_cursor_fails_closed_without_followup_dispatch(self):
        api = SequenceApi(response([{'id': 17}], headers={'link': 'not-a-link'}))
        state = core.traverse(api, self.path)
        self.assertEqual('MALFORMED_PAGINATION_CURSOR', state['reason'])
        self.assertEqual('PARTIAL', state['status'])
        self.assertEqual(1, len(api.calls))
        self.assertEqual((1, 1), (state['count'], state['pages']))
        self.assertIsNone(state['next'])

    def test_overlapping_rows_never_count_as_complete_coverage(self):
        api = SequenceApi(response({'total_count': 3, 'items': [{'id': 1}, {'id': 2}]}, headers={'link': '<' + self.next_url + '>; rel="next"'}),
                          response({'total_count': 3, 'items': [{'id': 2}]}))
        state = core.traverse(api, self.path, 'items')
        self.assertEqual(2, state['count'])
        self.assertFalse(state['complete'])
        self.assertEqual('COLLECTION_CHANGED', state['reason'])

    def test_declared_total_change_invalidates_even_when_last_page_count_matches(self):
        api = SequenceApi(response({'total_count': 3, 'items': [{'id': 1}]}, headers={'link': '<' + self.next_url + '>; rel="next"'}),
                          response({'total_count': 2, 'items': [{'id': 2}]}))
        state = core.traverse(api, self.path, 'items')
        self.assertFalse(state['complete'])
        self.assertEqual('COLLECTION_CHANGED', state['reason'])

    def test_checkpoint_cannot_resume_under_another_revision(self):
        api = SequenceApi(response([], headers={'link': '<' + self.next_url + '>; rel="next"'}))
        saved = core.traverse(api, self.path, max_pages=1)
        api.context['commit_sha'] = NEXT_SHA
        self.assert_error('CONTINUATION_CONTEXT_CHANGED', lambda: core.traverse(api, self.path, checkpoint=saved))
        self.assertEqual(1, len(api.calls))

    def test_completed_checkpoint_restores_final_count_after_crash_before_summary_save(self):
        api = SequenceApi(response([{'id': 1}]))
        saves = []
        core.traverse(api, self.path, save=lambda state: saves.append(json.loads(json.dumps(state))))
        checkpoint = saves[0]  # Durable page update, before final summary fields were written.
        self.assertTrue(checkpoint['complete'])
        resumed = SequenceApi()
        result = core.traverse(resumed, self.path, checkpoint=checkpoint)
        self.assertEqual(1, result['count'])
        self.assertEqual('PASSED', result['status'])
        self.assertFalse(resumed.calls)


class JournalTests(ConformanceCase):
    def journal(self, **context):
        return core.Journal(self.directory / 'journal.json', {'repository': 'owner/fixtures', 'commit_sha': SHA, **context}, RUN_ID)

    def test_current_workflow_dispatch_success_reconciles_and_never_dispatches_twice(self):
        journal = self.journal(api_version=core.API_VERSION)
        owned = {'id': 71, 'head_sha': SHA, 'head_branch': 'codex-self-test/' + RUN_ID[:20]}
        payload = {'ref': owned['head_branch'], 'inputs': {'fixture_id': RUN_ID}}
        response_body = {'workflow_run_id': 71,
                         'run_url': 'https://api.github.com/repos/owner/fixtures/actions/runs/71',
                         'html_url': 'https://github.com/owner/fixtures/actions/runs/71'}
        send = Mock(return_value=response(response_body, status=200))
        probe = Mock(side_effect=[('ABSENT', None), ('FOUND', owned), ('FOUND', owned)])
        self.assertEqual(owned, journal.mutate('workflow_dispatch', payload, send, probe, cleanup=('run', {'marker': RUN_ID})))
        self.assertEqual(owned, journal.mutate('workflow_dispatch', payload, send, probe))
        send.assert_called_once()
        receipt = next(iter(journal.data['mutations'].values()))
        self.assertEqual((200, 'APPLIED', 1), (receipt['response_status'], receipt['state'], receipt['dispatch_count']))
        self.assertEqual('PENDING', journal.data['resources'][0]['cleanup_status'])

    def test_process_interruption_persists_intent_and_cleanup_before_dispatch(self):
        journal = self.journal()
        remote = {'exists': False}
        def reconcile():
            return ('FOUND', {'id': 41}) if remote['exists'] else ('ABSENT', None)
        def send():
            saved = json.loads(journal.path.read_text())
            self.assertEqual('POSSIBLY_APPLIED', next(iter(saved['mutations'].values()))['state'])
            self.assertEqual('PENDING', saved['resources'][0]['cleanup_status'])
            remote['exists'] = True
            raise KeyboardInterrupt('process stopped after upstream accepted write')
        with self.assertRaises(KeyboardInterrupt):
            journal.mutate('issue', {'title': 'run-owned'}, send, reconcile, cleanup=('issue', {'marker': RUN_ID}))
        resumed = self.journal()
        dispatch = Mock(side_effect=AssertionError('Duplicate write after restart'))
        self.assertEqual({'id': 41}, resumed.mutate('issue', {'title': 'run-owned'}, dispatch, reconcile))
        dispatch.assert_not_called()
        self.assertEqual(1, next(iter(resumed.data['mutations'].values()))['dispatch_count'])

    def test_unknown_transport_and_initial_absence_never_authorize_duplicate_mutation(self):
        journal = self.journal()
        send = Mock(side_effect=core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'possibly applied'))
        reconcile = lambda: ('ABSENT', None)
        self.assert_error('TRANSPORT_OUTCOME_UNKNOWN', lambda: journal.mutate('release', {}, send, reconcile))
        resumed = self.journal()
        self.assert_error('MUTATION_RECONCILIATION_REQUIRED', lambda: resumed.mutate('release', {}, send, reconcile))
        self.assertEqual(1, send.call_count)

    def test_lost_response_is_reconciled_to_single_applied_resource(self):
        journal = self.journal()
        visible = []
        def send():
            visible.append(42)
            raise core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'response lost')
        reconcile = lambda: ('FOUND', {'id': 42}) if visible else ('ABSENT', None)
        self.assertEqual({'id': 42}, journal.mutate('comment', {'body': 'fixture'}, send, reconcile))
        self.assertEqual({'id': 42}, journal.mutate('comment', {'body': 'fixture'}, send, reconcile))
        self.assertEqual([42], visible)

    def test_collision_is_never_registered_as_our_cleanup_obligation(self):
        journal = self.journal()
        send = Mock()
        self.assert_error('FIXTURE_ABSENCE_UNVERIFIED', lambda: journal.mutate('branch', {}, send,
                          lambda: ('FOUND', {'sha': SHA}), cleanup=('branch', {'name': RUN_ID})))
        send.assert_not_called()
        self.assertEqual([], journal.data['resources'])
        self.assertEqual({}, journal.data['mutations'])

    def test_payload_change_and_account_or_revision_change_cannot_reuse_journal(self):
        journal = self.journal()
        probe = Mock(side_effect=[('ABSENT', None), ('FOUND', {'id': 1})])
        journal.mutate('issue', {'title': 'one'}, lambda: response(status=201), probe)
        self.assert_error('IDEMPOTENCY_PAYLOAD_CHANGED', lambda: journal.mutate('issue', {'title': 'two'}, Mock(), Mock()))
        self.assert_error('JOURNAL_CONTEXT_CHANGED', lambda: self.journal(commit_sha=NEXT_SHA))
        self.assert_error('JOURNAL_CONTEXT_CHANGED', lambda: self.journal(authentication_identity={'account_id': 9}))

    def test_rejected_permission_preserves_authorization_status_and_proves_no_creation(self):
        journal = self.journal()
        self.assert_error('AUTHORIZATION_DENIED', lambda: journal.mutate('issue', {}, lambda: response(status=403),
                          lambda: ('ABSENT', None), cleanup=('issue', {'marker': RUN_ID})), 'NOT_AUTHORIZED')
        self.assertTrue(journal.absence_final('issue', {'marker': RUN_ID}))

    def test_failed_cleanup_persists_reverse_order_and_can_resume_without_repeating_success(self):
        journal = self.journal()
        journal.own('branch', {'name': 'fixture'})
        journal.own('issue', {'number': 4})
        order = []
        def issue(_):
            order.append('issue')
            return 'CLOSED_RETAINED'
        def branch(_):
            order.append('branch')
            raise core.QualificationError('REMOTE_UNAVAILABLE', 'retry cleanup', 'CLEANUP_FAILED')
        self.assertFalse(journal.cleanup({'branch': branch, 'issue': issue}))
        self.assertEqual(['issue', 'branch'], order)
        resumed = self.journal()
        self.assertEqual('CLEANUP_FAILED', resumed.data['resources'][0]['cleanup_status'])
        self.assertTrue(resumed.cleanup({'branch': lambda _: 'CLEANED', 'issue': Mock(side_effect=AssertionError('Repeated closed cleanup'))}))
        self.assertNotIn('cleanup_error', resumed.data['resources'][0])


class FixtureTests(ConformanceCase):
    def test_fixture_identity_permission_and_account_rechecked_before_write_intent(self):
        suite, api = self.make_suite()
        for values in ({'id': 9}, {'private': False}, {'topics': []}, {'permissions': {'push': False}}):
            with self.subTest(change=values), patch.dict(api.metadata, values):
                self.assert_error('FIXTURE_AUTHORITY_CHANGED', suite.fixture_label)
        with patch.dict(api.account, {'id': 51}):
            self.assert_error('FIXTURE_AUTHORITY_CHANGED', suite.fixture_label)
        self.assertFalse(suite.journal.data['mutations'])
        self.assertFalse(suite.journal.data['resources'])
        self.assertFalse(any(row[0] != 'GET' for row in api.calls))
        suite.fixture_label()
        with patch.dict(api.metadata, {'id': 9}):
            self.assert_error('OWNED_CLEANUP_PENDING', suite.cleanup)
        self.assertTrue(api.labels)
        suite.cleanup()
        self.assertFalse(api.labels)

    def test_approved_fixture_never_authorizes_changed_route_or_payload(self):
        suite, api = self.make_suite()
        for path, code in [('/repos/owner/source/issues', 'FIXTURE_TARGET_CHANGED'),
                           (suite.fixture + '/../source/issues', 'FIXTURE_TARGET_CHANGED'),
                           (suite.fixture + '/issues', 'FIXTURE_ROUTE_NOT_APPROVED'),
                           (suite.fixture + '/labels', 'FIXTURE_PAYLOAD_CHANGED')]:
            with self.subTest(path=path):
                self.assert_error(code, lambda: suite.mutate('fixture_label', {'name': 'other'},
                    'POST', path, lambda: ('ABSENT', None), 'label', {'name': 'other'}))
        self.assertFalse(any(row[0] != 'GET' for row in api.calls))
        self.assertFalse(suite.journal.data['mutations'])

    def test_alias_of_source_repository_cannot_become_a_fixture(self):
        suite, api = self.make_suite(ready=False)
        suite.revision_lock()
        api.metadata['id'] = api.source_metadata['id']
        self.assert_error('ISOLATED_FIXTURE_REPOSITORY_REQUIRED', suite.permission_preflight)
        self.assertIsNone(suite.journal)


    def test_no_created_resources_does_not_pass_cleanup_coverage(self):
        suite, _ = self.make_suite()
        with self.assertRaises(core.QualificationError) as caught:
            suite.cleanup()
        self.assertEqual('BLOCKED_PREREQUISITE', caught.exception.status)

    def test_synthetic_resource_lifecycle_survives_restart_and_cleans_all_dependencies(self):
        suite, api = self.make_suite()
        suite.fixture_branch()
        self.assertEqual(NEXT_SHA, suite.fixture_commit()['sha'])
        suite.fixture_label()
        suite.fixture_issue()
        suite.fixture_comment()
        suite.fixture_pull_request()
        suite.fixture_tag()
        suite.fixture_release()
        self.assertEqual(0, suite.duplicate_mutation()['additional_dispatches'])
        mutations_before = len([call for call in api.calls if call[0] in ('POST', 'PUT')])
        resumed, _ = self.make_suite(api)
        # The branch's head is now its owned synthetic commit, not its creation SHA.
        resumed.fixture_branch()
        resumed.fixture_commit()
        self.assertEqual(mutations_before, len([call for call in api.calls if call[0] in ('POST', 'PUT')]))
        resumed.cleanup()
        self.assertEqual({}, api.refs)
        self.assertEqual({}, api.tags)
        self.assertEqual({}, api.labels)
        self.assertEqual([], api.comments)
        self.assertEqual([], api.releases)
        self.assertTrue(all(item['state'] == 'closed' for item in api.issues + api.pulls))
        self.assertTrue(all(row['cleanup_status'] in ('CLEANED', 'CLOSED_RETAINED') for row in resumed.journal.data['resources']))
        self.assertEqual(404, resumed.negative_already_deleted()['response_status'])
        self.assertTrue(all('/repos/owner/fixtures/' in call[1] for call in api.calls if call[0] != 'GET'))

    def test_default_source_and_nonisolated_fixture_never_enable_writes(self):
        for change in ({'private': False}, {'topics': []}, {'full_name': 'owner/source'}):
            with self.subTest(change=change):
                suite, api = self.make_suite(ready=False)
                api.metadata.update(change)
                suite.revision_lock()
                self.assert_error('ISOLATED_FIXTURE_REPOSITORY_REQUIRED', suite.permission_preflight)
                self.assert_error('FIXTURE_WRITE_PREREQUISITE', suite.fixture_label)
                self.assertTrue(all(call[0] == 'GET' for call in api.calls))
        suite, api = self.make_suite(ready=False, fixture_repository='OWNER/SOURCE')
        suite.revision_lock()
        self.assert_error('ISOLATED_FIXTURE_REPOSITORY_REQUIRED', suite.permission_preflight)

    def test_write_flag_and_observed_push_permission_are_both_required(self):
        suite, api = self.make_suite(ready=False, allow_fixture_writes=False)
        suite.revision_lock()
        result = suite.permission_preflight()
        self.assertFalse(result['writes_enabled'])
        self.assert_error('FIXTURE_WRITE_PREREQUISITE', suite.fixture_label)
        self.assertFalse(any(call[0] != 'GET' for call in api.calls))

    def test_live_reconciliation_observes_new_issue_after_prior_empty_collection(self):
        suite, api = self.make_suite()
        suite.fixture_label()
        self.assertEqual(('ABSENT', None), suite.issue_probe())
        first = suite.fixture_issue()
        self.assertEqual(first['id'], suite.fixture_issue()['id'])
        writes = [call for call in api.calls if call[0] == 'POST' and call[1].endswith('/issues')]
        self.assertEqual(1, len(writes))
        self.assertEqual(1, len(api.issues))
        self.assertTrue(all('/repos/owner/fixtures/' in call[1] for call in api.calls if call[0] != 'GET'))

    def test_restart_after_accepted_lost_issue_response_reconciles_and_cleans_once(self):
        suite, api = self.make_suite()
        suite.fixture_label()
        api.after_effect['fixture_issue'] = KeyboardInterrupt('interrupted after create')
        with self.assertRaises(KeyboardInterrupt):
            suite.fixture_issue()
        resumed, _ = self.make_suite(api)
        self.assertEqual(api.issues[0]['id'], resumed.fixture_issue()['id'])
        resumed.cleanup()
        self.assertEqual('closed', api.issues[0]['state'])
        self.assertEqual({}, api.labels)
        self.assertEqual(1, sum(call[0] == 'POST' and call[1].endswith('/issues') for call in api.calls))
        self.assertEqual(['CLEANED', 'CLOSED_RETAINED'], [row['cleanup_status'] for row in resumed.journal.data['resources']])

    def test_moved_source_blocks_new_writes_but_retains_owned_cleanup(self):
        suite, api = self.make_suite()
        suite.fixture_label()
        api.source_sha = NEXT_SHA
        self.assert_error('REVISION_CHANGED', suite.fixture_issue)
        self.assertTrue(suite.invalidated)
        suite.cleanup()
        self.assertEqual({}, api.labels)
        self.assertFalse(suite.report()['complete'])

    def test_restart_after_source_and_fixture_base_move_preserves_original_cleanup_context(self):
        suite, api = self.make_suite()
        suite.fixture_branch()
        suite.fixture_label()
        original_context = json.loads(suite.args.journal.read_text())['context']
        api.source_sha, api.fixture_sha = NEXT_SHA, NEXT_SHA
        resumed, _ = self.make_suite(api, ready=False, cleanup_only=True)
        self.assert_error('REVISION_CHANGED', resumed.revision_lock)
        resumed.permission_preflight()
        self.assertTrue(resumed.invalidated)
        self.assertEqual(original_context, resumed.journal.context)
        self.assertEqual(FIXTURE_SHA, resumed.fixture_sha)
        resumed.cleanup()
        self.assertEqual({}, api.labels)
        self.assertEqual({}, api.refs)

    def test_edited_owned_issue_is_retained_for_review_instead_of_falsely_cleaned(self):
        suite, api = self.make_suite()
        suite.fixture_branch()
        suite.fixture_label()
        suite.fixture_issue()
        api.issues[0]['body'] = 'Edited by a different actor'
        self.assert_error('OWNED_CLEANUP_PENDING', suite.cleanup, 'CLEANUP_FAILED')
        self.assertEqual('open', api.issues[0]['state'])
        self.assertIn(suite.branch, api.refs)
        issue_cleanup = next(row for row in suite.journal.data['resources'] if row['kind'] == 'issue')
        self.assertEqual('FIXTURE_OWNERSHIP_UNKNOWN', issue_cleanup['cleanup_error'])

    def test_published_owned_draft_release_prevents_release_tag_and_branch_deletion(self):
        suite, api = self.make_suite()
        suite.fixture_branch()
        suite.fixture_commit()
        suite.fixture_tag()
        suite.fixture_release()
        api.releases[0]['draft'] = False
        self.assert_error('OWNED_CLEANUP_PENDING', suite.cleanup, 'CLEANUP_FAILED')
        self.assertTrue(api.releases)
        self.assertIn(suite.tag, api.tags)
        self.assertIn(suite.branch, api.refs)
        self.assertFalse(any(call[0] == 'DELETE' for call in api.calls))

    def test_cleanup_refuses_changed_authentication_identity(self):
        suite, api = self.make_suite()
        suite.fixture_label()
        api.account['id'] = 99
        before = sum(call[0] != 'GET' for call in api.calls)
        self.assert_error('CLEANUP_AUTHORITY_CHANGED', suite.cleanup)
        self.assertEqual(before, sum(call[0] != 'GET' for call in api.calls))
        self.assertIn(suite.label, api.labels)

    def test_unknown_invisible_create_retains_cleanup_and_blocks_parent_branch_deletion(self):
        suite, api = self.make_suite()
        suite.fixture_branch()
        obligation = {'marker': suite.marker}
        self.assert_error('TRANSPORT_OUTCOME_UNKNOWN', lambda: suite.journal.mutate('fixture_issue', {},
                          Mock(side_effect=core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'possibly applied')),
                          lambda: ('ABSENT', None), cleanup=('issue', obligation)))
        self.assert_error('OWNED_CLEANUP_PENDING', suite.cleanup, 'CLEANUP_FAILED')
        self.assertIn(suite.branch, api.refs)
        self.assertTrue(all(row['cleanup_status'] == 'CLEANUP_FAILED' for row in suite.journal.data['resources']))
        self.assertFalse(any(call[0] == 'DELETE' for call in api.calls))

    def test_branch_head_modified_by_another_actor_is_never_deleted(self):
        suite, api = self.make_suite()
        suite.fixture_branch()
        api.refs[suite.branch] = NEXT_SHA
        self.assert_error('OWNED_CLEANUP_PENDING', suite.cleanup)
        self.assertIn(suite.branch, api.refs)
        self.assertFalse(any(call[0] == 'DELETE' for call in api.calls))


class WorkflowTests(ConformanceCase):
    def workflow_suite(self, **run_changes):
        suite, api = self.make_suite()
        suite.workflow_id = 55
        suite.fixture_head = Mock(return_value=FIXTURE_SHA)
        run = dict(id=71, head_sha=FIXTURE_SHA, head_branch=suite.branch, workflow_id=55,
                   run_attempt=1, event='workflow_dispatch', status='completed', conclusion='failure')
        run.update(run_changes)
        job = dict(id=81, run_id=71, head_sha=FIXTURE_SHA, status='completed', conclusion='failure', name='controlled')
        suite.get = Mock(return_value=run)
        suite.fresh_all = Mock(return_value=[job])
        return suite, api, run, job

    def test_poll_requires_exact_run_branch_workflow_and_revision_before_reading_jobs(self):
        for changed in ({'id': 72}, {'head_sha': NEXT_SHA}, {'head_branch': 'main'}, {'workflow_id': 56}):
            with self.subTest(changed=changed):
                suite, _, _, _ = self.workflow_suite(**changed)
                self.assert_error('WORKFLOW_REVISION_MISMATCH', lambda: suite.poll(71))
                suite.fresh_all.assert_not_called()

    def test_poll_inspects_all_jobs_at_exact_attempt_and_rejects_incomplete_jobs(self):
        suite, _, run, job = self.workflow_suite()
        result = suite.poll(71, 1)
        self.assertEqual([job], result['jobs'])
        self.assertIn('/attempts/1/jobs?', suite.fresh_all.call_args.args[0])
        suite.fresh_all.return_value = [job, dict(job, id=82, head_sha=NEXT_SHA)]
        self.assert_error('WORKFLOW_JOBS_INCOMPLETE', lambda: suite.poll(71, 1), 'PARTIAL')
        run['run_attempt'] = 3
        self.assert_error('WORKFLOW_ATTEMPT_CHANGED', lambda: suite.poll(71, 2), 'INCONCLUSIVE')

    def test_poll_has_bounded_time_and_never_claims_completion_for_in_progress_run(self):
        suite, _, _, _ = self.workflow_suite(status='in_progress', conclusion=None)
        self.assert_error('WORKFLOW_POLL_LIMIT', lambda: suite.poll(71), 'PARTIAL')
        self.assertEqual(3, self.clock.elapsed)
        self.assertEqual(4, suite.get.call_count)
        suite.fresh_all.assert_not_called()

    def test_controlled_failure_retrieves_every_failure_log(self):
        suite, _, run, job = self.workflow_suite()
        suite.dispatch = Mock(return_value={'id': 71})
        suite.poll = Mock(return_value={'run': run, 'jobs': [job, dict(job, id=82), dict(job, id=83, conclusion='success')]})
        suite.failure_log = Mock(side_effect=lambda job_id: {'job_id': job_id, 'sha256': 'd' * 64})
        result = suite.workflow_failure()
        self.assertEqual([81, 82], [call.args[0] for call in suite.failure_log.call_args_list])
        self.assertEqual(3, len(result['jobs']))
        self.assertEqual(FIXTURE_SHA, result['head_sha'])

    def test_failure_log_redirect_never_forwards_github_credentials(self):
        suite, api = self.make_suite()
        signed = 'https://logs.blob.core.windows.net/job?signed=private-value'
        api.call = Mock(return_value=response(status=302, headers={'location': signed}))
        with patch.object(requests, 'get', return_value=Response(raw=b'controlled failure')) as download:
            result = suite.failure_log(81)
        self.assertEqual(len(b'controlled failure'), result['bytes'])
        self.assertNotIn('headers', download.call_args.kwargs)
        self.assertFalse(download.call_args.kwargs['allow_redirects'])
        self.assertNotIn('private-value', json.dumps(result))

    def test_untrusted_failure_log_redirect_is_not_followed(self):
        suite, api = self.make_suite()
        api.call = Mock(return_value=response(status=302, headers={'location': 'https://evil.invalid/log'}))
        with patch.object(requests, 'get') as download:
            self.assert_error('UNTRUSTED_LOG_REDIRECT', lambda: suite.failure_log(81), 'FAILED')
            download.assert_not_called()

    def test_graphql_null_data_with_errors_is_a_valid_failure_envelope(self):
        suite, _ = self.make_suite()
        for kind, code, status in [('FORBIDDEN', 'GRAPHQL_AUTHORIZATION_DENIED', 'NOT_AUTHORIZED'),
                                   ('INTERNAL', 'GRAPHQL_ERRORS', 'PARTIAL')]:
            with self.subTest(kind=kind):
                suite.api = SequenceApi(response({'data': None, 'errors': [{'type': kind, 'message': 'Request denied'}]}))
                self.assert_error(code, suite.graphql_contract, status)

    def test_graphql_optional_extensions_and_malformed_errors_have_explicit_outcomes(self):
        suite, _ = self.make_suite()
        suite.api = SequenceApi(response({'data': None, 'errors': [{'message': 'Request failed', 'extensions': None}]}))
        self.assert_error('GRAPHQL_ERRORS', suite.graphql_contract, 'PARTIAL')
        for errors in ({}, [None], [{'message': 'Request failed', 'extensions': 'invalid'}]):
            with self.subTest(errors=errors):
                suite.api = SequenceApi(response({'data': None, 'errors': errors}))
                self.assert_error('API_CONTRACT_CHANGED', suite.graphql_contract, 'FAILED')

    def test_expected_negative_endpoints_pass_only_the_explicit_status_contract(self):
        suite, _ = self.make_suite()
        cases = [('/repos/owner/missing', (404,), 404),
                 ('/repos/owner/source/commits/invalid-sha', (404, 422), 422),
                 ('/repos/owner/fixtures/actions/workflows/missing.yml', (404,), 404),
                 ('/user', (401,), 401),
                 ('/repos/owner/private', (403, 404), 404),
                 ('/repos/owner/fixtures/branches/main/protection', (403,), 403)]
        for path, expected, observed in cases:
            with self.subTest(path=path):
                api = SequenceApi(response(status=observed))
                self.assertEqual(observed, suite.expect_http(path, expected, api)['response_status'])
                self.assertEqual([('GET', path)], api.calls)
        self.assert_error('NEGATIVE_CONTRACT_FAILED', lambda: suite.expect_http('/user', (401,), SequenceApi(response(status=200))), 'FAILED')


class ReportTests(ConformanceCase):
    def test_attempted_rejected_unknown_and_observed_mutations_have_distinct_change_claims(self):
        suite, _ = self.make_suite()
        report = suite.report()
        self.assertFalse(report['fixture_mutations_attempted'])
        self.assertFalse(report['fixture_changes_made'])
        self.assert_error('AUTHORIZATION_DENIED', lambda: suite.journal.mutate('denied', {},
                          lambda: response(status=403), lambda: ('ABSENT', None)))
        report = suite.report()
        self.assertTrue(report['fixture_mutations_attempted'])
        self.assertFalse(report['fixture_changes_made'])
        self.assertEqual('NOT_OBSERVED', report['fixture_change_state'])
        self.assert_error('TRANSPORT_OUTCOME_UNKNOWN', lambda: suite.journal.mutate('uncertain', {},
                          Mock(side_effect=core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'possibly applied')),
                          lambda: ('ABSENT', None)))
        report = suite.report()
        self.assertIsNone(report['fixture_changes_made'])
        self.assertEqual('POSSIBLY_APPLIED', report['fixture_change_state'])
        suite.fixture_label()
        report = suite.report()
        self.assertTrue(report['fixture_changes_made'])
        self.assertEqual('OBSERVED', report['fixture_change_state'])
        self.assertFalse(report['source_changes_made'])

    def test_resume_preserves_prior_operation_receipts_and_adds_new_unique_receipts(self):
        suite, api = self.make_suite()
        suite.case('fixture_label', suite.fixture_label)
        original = suite.report()
        original_ids = {row['receipt_id'] for row in original['receipts']}
        resumed, _ = self.make_suite(api)
        retained = next(row for row in resumed.results if row['operation'] == 'fixture_label')
        self.assertEqual(original['results'][0], retained)
        resumed.case('fixture_issue', resumed.fixture_issue)
        report = resumed.report()
        ids = [row['receipt_id'] for row in report['receipts']]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertTrue(original_ids.issubset(ids))
        all_references = [key for row in report['results'] for key in row['receipt_ids']]
        self.assertTrue(set(all_references).issubset(ids))

    def test_pending_or_blocked_capabilities_never_report_all_passed(self):
        suite, _ = self.make_suite()
        suite.results = [{'operation': acceptance.MATRIX[0][0], 'status': 'PASSED'}]
        report = suite.report()
        self.assertFalse(report['all_requested_terminal'])
        self.assertFalse(report['complete'])
        self.assertIsNone(report['ended_at'])
        suite.results = [{'operation': name, 'status': 'BLOCKED_PREREQUISITE', 'cause': 'UNAVAILABLE'} for name, *_ in acceptance.MATRIX]
        report = suite.report()
        self.assertTrue(report['all_requested_terminal'])
        self.assertFalse(report['complete'])
        self.assertEqual(len(acceptance.MATRIX), report['counts']['BLOCKED_PREREQUISITE'])
        self.assertEqual(len(acceptance.MATRIX), len(report['untested_capabilities']))
        self.assertFalse(report['source_changes_made'])
        self.assertFalse(report['android_execution_verified'])

    def test_revision_invalidation_overrides_otherwise_passed_rows(self):
        suite, _ = self.make_suite()
        suite.results = [{'operation': name, 'status': 'PASSED'} for name, *_ in acceptance.MATRIX]
        suite.invalidated = True
        report = suite.report()
        self.assertTrue(report['all_requested_terminal'])
        self.assertFalse(report['complete'])
        self.assertTrue(report['revision_invalidated'])

    def test_successful_mutation_claim_links_resource_and_exact_http_receipts(self):
        suite, _ = self.make_suite()
        suite.case('fixture_label', suite.fixture_label)
        row = suite.report()['results'][-1]
        self.assertEqual('PASSED', row['status'])
        self.assertTrue(row['created_resource'])
        self.assertEqual(suite.label, row['created_resource']['name'])
        receipts = {item['receipt_id']: item for item in suite.receipts}
        self.assertTrue(row['receipt_ids'])
        self.assertTrue(all(receipt_id in receipts for receipt_id in row['receipt_ids']))
        self.assertTrue(any(receipts[key]['method'] == 'POST' for key in row['receipt_ids']))

    def test_interrupt_emits_terminal_rows_and_attempts_owned_cleanup(self):
        suite, _ = self.make_suite()
        suite.revision_lock = Mock(side_effect=KeyboardInterrupt('operator interrupted'))
        suite.cleanup = Mock(return_value={'resources': []})
        suite.negative_already_deleted = Mock(side_effect=core.QualificationError('DELETED_FIXTURE_REQUIRED', 'No fixture', 'BLOCKED_PREREQUISITE'))
        suite.final_revision = Mock(return_value={'revision_valid': True})
        with self.assertRaises(KeyboardInterrupt):
            suite.run()
        report = json.loads(suite.args.output.read_text())
        suite.cleanup.assert_called_once()
        self.assertTrue(report['all_requested_terminal'])
        self.assertEqual(len(acceptance.MATRIX), len(report['results']))
        self.assertTrue(all(row['status'] in core.TERMINAL for row in report['results']))
        self.assertFalse(report['complete'])

    def test_missing_credential_cli_reports_every_host_capability_as_terminal(self):
        output = self.directory / 'cli-report.json'
        with patch.dict(os.environ, {}, clear=True):
            code = acceptance.main(['--repository', 'owner/source', '--source-branch', 'feature', '--source-sha', SHA,
                                    '--output', str(output)])
        self.assertEqual(2, code)
        report = json.loads(output.read_text())
        self.assertTrue(report['all_requested_terminal'])
        self.assertEqual(len(acceptance.MATRIX), len(report['results']))
        self.assertFalse(report['complete'])
        self.assertFalse(report['fixture_changes_made'])


class OrchestrationRecoveryTests(ConformanceCase):
    def test_read_only_run_keeps_unreported_source_permissions_unknown(self):
        api = ReadOnlyApi()
        api.source_metadata.pop('permissions')
        suite, _ = self.make_suite(api, ready=False, fixture_repository=None,
                                   allow_fixture_writes=False, mode='read-only')
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(0, suite.run())
            report = suite.report()
        self.assertTrue(report['selected_mode_complete'])
        self.assertFalse(report['complete'])
        self.assertEqual('UNKNOWN', report['permission_preflight']['source']['permissions'])
        self.assertEqual(0, report['mode_counts']['read_only']['blocked'])
        self.assertFalse(report['fixture_mutations_attempted'])
        self.assertFalse(any(method != 'GET' and operation != 'graphql_read' for method, _, _, operation in api.calls))

    def test_optional_source_permissions_still_reject_malformed_values(self):
        for permissions in (None, [], 'UNKNOWN', True):
            with self.subTest(permissions=permissions):
                api = FixtureApi()
                api.source_metadata['permissions'] = permissions
                suite, _ = self.make_suite(api, ready=False, fixture_repository=None,
                                           allow_fixture_writes=False, mode='read-only')
                suite.revision_lock()
                self.assert_error('API_CONTRACT_CHANGED', suite.permission_preflight, 'FAILED')
                self.assertFalse(suite.fixture_ready)
                self.assertTrue(all(call[0] == 'GET' for call in api.calls))

    def test_unknown_source_permissions_never_substitute_for_fixture_push_proof(self):
        api = FixtureApi()
        api.source_metadata.pop('permissions')
        api.metadata['permissions'] = {'pull': True}
        suite, _ = self.make_suite(api)
        self.assertEqual('UNKNOWN', suite.preflight['source']['permissions'])
        self.assertTrue(suite.fixture_approved)
        self.assertFalse(suite.fixture_ready)
        self.assert_error('FIXTURE_WRITE_PREREQUISITE', suite.fixture_label, 'BLOCKED_PREREQUISITE')
        self.assertTrue(all(call[0] == 'GET' for call in api.calls))

    def test_read_only_run_qualifies_reads_without_configuring_or_dispatching_fixtures(self):
        suite, api = self.make_suite(ReadOnlyApi(), ready=False, fixture_repository=None,
                                     allow_fixture_writes=False, mode='read-only')
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(0, suite.run())
            report = suite.report()
        self.assertTrue(report['selected_mode_complete'])
        self.assertFalse(report['complete'])
        self.assertEqual('VERIFIED', report['status_summary']['read_only_integration'])
        self.assertEqual('VERIFIED', report['health_dimensions']['pagination']['status'])
        self.assertEqual('NOT_MEASURED', report['overall_integration_health'])
        self.assertEqual('NOT_MEASURED', report['health_dimensions']['ci_execution']['status'])
        self.assertEqual('NOT_MEASURED', report['health_dimensions']['gateway_source_map']['status'])
        self.assertFalse(report['fixture_mutations_attempted'])
        self.assertFalse(any(method != 'GET' and operation != 'graphql_read' for method, _, _, operation in api.calls))
        self.assertTrue(suite.read_journal_path.exists())
        self.assertFalse(suite.args.journal.exists())
        self.assertNotIn('Private text', suite.read_journal_path.read_text())
        self.assertEqual(8, len(report['pagination_progress']))
        for operation in ('branch_pagination', 'commit_pagination', 'tag_pagination'):
            self.assertEqual(2, next(row for row in report['results'] if row['operation'] == operation)['evidence']['count'])
        populations = report['mode_counts'].values()
        self.assertEqual(len(acceptance.MATRIX), sum(row['catalog'] for row in populations))
        self.assertEqual(0, report['mode_counts']['read_only']['blocked'])
        self.assertGreater(report['mode_counts']['fixture_dependent']['excluded'], 0)

    def test_read_only_resume_restores_the_failed_page_without_a_fixture_journal(self):
        suite, _ = self.make_suite(ReadOnlyApi(), fixture_repository=None, allow_fixture_writes=False, mode='read-only')
        first = core.Transport.url('/repos/owner/source/issues?per_page=2')
        next_page = first + '&page=2'
        api = SequenceApi(response([{'id': 1}], headers={'link': '<' + next_page + '>; rel="next"'}),
                          core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'interrupted', 'PARTIAL'))
        api.context = dict(suite.context)
        suite.api = api
        self.assert_error('TRANSPORT_OUTCOME_UNKNOWN', lambda: suite.all(first))
        saved = json.loads(suite.read_journal_path.read_text())['pagination']
        self.assertEqual(next_page, next(iter(saved.values()))['next_cursor'])
        resumed, _ = self.make_suite(ReadOnlyApi(), fixture_repository=None, allow_fixture_writes=False, mode='read-only')
        continuation = SequenceApi(response([{'id': 2}]))
        continuation.context = dict(resumed.context)
        resumed.api = continuation
        self.assertEqual([{'id': 1}, {'id': 2}], resumed.all(first))
        self.assertEqual([('GET', next_page)], continuation.calls)
        self.assertFalse(suite.args.journal.exists())

    def test_same_page_budget_can_advance_a_resumed_traversal(self):
        first = '/repos/owner/source/issues?per_page=2'
        next_page = 'https://api.github.com' + first + '&page=2'
        api = SequenceApi(response([{'id': 1}, {'id': 2}], headers={'link': '<' + next_page + '>; rel="next"'}))
        saved = core.traverse(api, first, max_pages=1)
        self.assertEqual('PAGE_LIMIT', saved['reason'])
        resumed = SequenceApi(response([{'id': 3}]))
        final = core.traverse(resumed, first, max_pages=1, checkpoint=saved)
        self.assertTrue(final['complete'])
        self.assertEqual(2, final['completed_pages'])
        self.assertEqual({'retrieved': 3, 'total': None}, final['progress'])
        self.assertEqual(saved['operation_id'], final['operation_id'])
        self.assertEqual('COMPLETED', final['completion_state'])
        self.assertEqual([('GET', next_page)], resumed.calls)

    def test_expired_or_malformed_continuations_do_not_dispatch(self):
        first = '/repos/owner/source/issues?per_page=2'
        next_page = 'https://api.github.com' + first + '&page=2'
        saved = core.traverse(SequenceApi(response([], headers={'link': '<' + next_page + '>; rel="next"'})),
                              first, max_pages=1, wall_clock=lambda: 100, continuation_ttl=20)
        api = SequenceApi()
        self.assert_error('CONTINUATION_EXPIRED', lambda: core.traverse(api, first, checkpoint=saved, wall_clock=lambda: 121))
        for changed in ({'next': {}}, {'pages': -1}, {'pages': 99}, {'complete': True}, {'continuation_expiry': float('nan')}):
            with self.subTest(changed=changed):
                self.assert_error('CONTINUATION_CONTRACT_CHANGED', lambda: core.traverse(api, first, checkpoint=dict(saved, **changed), wall_clock=lambda: 110))
        self.assertFalse(api.calls)

    def test_missing_final_total_does_not_erase_known_incomplete_coverage(self):
        first = '/repos/owner/source/issues?per_page=2'
        next_page = 'https://api.github.com' + first + '&page=2'
        api = SequenceApi(response({'total_count': 4, 'items': [{'id': 1}]}, headers={'link': '<' + next_page + '>; rel="next"'}),
                          response({'items': [{'id': 2}]}))
        state = core.traverse(api, first, key='items')
        self.assertEqual({'retrieved': 2, 'total': 4}, state['progress'])
        self.assertEqual('CONTINUATION_OMITTED', state['completion_state'])
        self.assertFalse(state['complete'])

    def test_changed_collection_cannot_be_promoted_by_resuming_remaining_pages(self):
        first = '/repos/owner/source/issues?per_page=2'
        next_page = 'https://api.github.com' + first + '&page=2'
        third = 'https://api.github.com' + first + '&page=3'
        api = SequenceApi(response([{'id': 1}], headers={'link': '<' + next_page + '>; rel="next"'}),
                          response([{'id': 1}], headers={'link': '<' + third + '>; rel="next"'}))
        state = core.traverse(api, first)
        resumed = SequenceApi()
        result = core.traverse(resumed, first, checkpoint=state)
        self.assertEqual('SOURCE_CHANGED', result['completion_state'])
        self.assertFalse(resumed.calls)

    def test_search_incomplete_results_cannot_pass_even_when_returned_count_matches(self):
        state = core.traverse(SequenceApi(response({'total_count': 1, 'incomplete_results': True, 'items': [{'id': 1}]})),
                              '/search/issues?q=repo%3Aowner%2Fsource', key='items')
        self.assertFalse(state['complete'])
        self.assertEqual('SOURCE_RESULTS_INCOMPLETE', state['reason'])
        self.assertEqual(1, state['count'])

    def test_failed_later_page_preserves_partial_operation_and_specific_page_error(self):
        first = '/repos/owner/source/issues?per_page=2'
        next_page = 'https://api.github.com' + first + '&page=2'
        api = SequenceApi(response([{'id': 1}], headers={'link': '<' + next_page + '>; rel="next"'}), response(status=503))
        state = core.traverse(api, first)
        self.assertEqual('PARTIAL', state['error_status'])
        self.assertEqual('FAILED', state['page_error_status'])
        self.assertEqual('PAGE_REQUEST_FAILED', state['completion_state'])
        self.assertEqual(next_page, state['next_cursor'])
        self.assertEqual(1, state['completed_pages'])

    def test_primary_reset_and_secondary_limits_are_not_retried_before_server_allowance(self):
        for headers, body in (({'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': '220'}, {}),
                              ({}, {'message': 'You have exceeded a secondary rate limit'}),
                              ({'Retry-After': 'invalid'}, {})):
            with self.subTest(headers=headers):
                request = Mock(return_value=Response(403, body, headers))
                api = core.Transport('credential', {}, [], request, self.clock.sleep, self.clock, wall_clock=lambda: 100)
                result = api.call('GET', '/user')
                self.assert_error('RATE_LIMITED', lambda: core.accepted(result), 'PARTIAL')
                self.assertEqual(1, request.call_count)
        self.assertFalse(self.clock.sleeps)

    def test_retry_honors_the_later_of_retry_after_and_reset(self):
        request = Mock(side_effect=[Response(403, headers={'Retry-After': '1', 'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': '105'}),
                                    Response(200, {'id': 1})])
        api = core.Transport('credential', {}, [], request, self.clock.sleep, self.clock, wall_clock=lambda: 100)
        self.assertEqual(200, api.call('GET', '/user').status)
        self.assertEqual([5], self.clock.sleeps)

    def test_proxy_html_and_graphql_read_failures_keep_bounded_read_retries(self):
        request = Mock(side_effect=[Response(503, raw=b'<html>temporarily unavailable</html>'), Response(200, {'data': {}})])
        receipts = []
        api = core.Transport('credential', {}, receipts, request, self.clock.sleep, self.clock)
        self.assertEqual(200, api.call('POST', '/graphql', {'query': 'query{viewer{login}}'}, operation='graphql_read').status)
        self.assertEqual(2, request.call_count)
        self.assertEqual([0, 1], [row['retry_count'] for row in receipts])

    def test_transport_receipt_ids_remain_unique_when_a_report_is_recreated(self):
        original, replacement = [], []
        for receipts in (original, replacement):
            core.Transport('credential', {}, receipts, Mock(return_value=Response())).call('GET', '/user')
        self.assertNotEqual(original[0]['receipt_id'], replacement[0]['receipt_id'])

    def test_mutation_plan_requires_exact_approval_then_retains_it_across_restart(self):
        suite, api = self.make_suite(mode='mutation', allow_fixture_writes=True, plan_only=True)
        plan = suite.approval_plan
        self.assertFalse(suite.fixture_ready)
        self.assertFalse(plan['approved'])
        self.assertTrue(plan['disposable'])
        self.assertEqual(['fixtures/' + RUN_ID + '.txt'], plan['files'])
        self.assertEqual('owner/fixtures', plan['repository'])
        self.assertIn('workflow_rerun', [row['operation'] for row in plan['operations']])
        self.assert_error('MUTATION_PLAN_APPROVAL_REQUIRED', lambda: suite.dispatch('fail-first-attempt'))
        self.assertTrue(all(call[0] == 'GET' for call in api.calls))
        wrong, _ = self.make_suite(api, mode='mutation', allow_fixture_writes=False, approve_plan='0' * 64)
        self.assertFalse(wrong.fixture_ready)
        approved, _ = self.make_suite(api, mode='mutation', allow_fixture_writes=False, approve_plan=plan['plan_sha256'])
        self.assertTrue(approved.mutation_approved)
        approved.fixture_branch()
        resumed, _ = self.make_suite(api, mode='mutation', allow_fixture_writes=False)
        self.assertTrue(resumed.fixture_approved)
        self.assertEqual('RETAINED_APPROVAL', resumed.approval_plan['approval_source'])
        resumed.cleanup()
        self.assertFalse(api.refs)

    def test_fixture_approval_does_not_authorize_workflow_mutations_or_changed_plan(self):
        suite, api = self.make_suite(mode='fixture')
        original = suite.approval_plan['plan_sha256']
        self.assertTrue(suite.fixture_approved)
        self.assertFalse(suite.mutation_approved)
        self.assert_error('MUTATION_PLAN_APPROVAL_REQUIRED', lambda: suite.dispatch('fail-first-attempt'))
        changed, _ = self.make_suite(api, mode='mutation', approve_plan=original)
        self.assertFalse(changed.fixture_ready)
        self.assertNotEqual(original, changed.approval_plan['plan_sha256'])
        self.assertTrue(all(call[0] == 'GET' for call in api.calls))
        self.assertEqual(original, changed.journal.data['approval']['plan_sha256'])
        restored, _ = self.make_suite(api, mode='fixture', allow_fixture_writes=False)
        self.assertTrue(restored.fixture_approved)
        self.assertEqual(original, restored.approval_plan['plan_sha256'])

    def test_changing_output_path_cannot_reset_an_uncertain_journaled_write(self):
        suite, api = self.make_suite(mode='fixture')
        payload = {'name': suite.label, 'description': suite.marker, 'color': '808080'}
        self.assert_error('TRANSPORT_OUTCOME_UNKNOWN', lambda: suite.journal.mutate('fixture_label', payload,
                          Mock(side_effect=core.QualificationError('TRANSPORT_OUTCOME_UNKNOWN', 'response lost')),
                          lambda: ('ABSENT', None), cleanup=('label', {'name': suite.label})))
        resumed, _ = self.make_suite(api, mode='fixture', allow_fixture_writes=False,
                                     output=self.directory / 'replacement-report.json')
        before = len(api.calls)
        self.assert_error('MUTATION_RECONCILIATION_REQUIRED', resumed.fixture_label)
        self.assertTrue(all(call[0] == 'GET' for call in api.calls[before:]))
        self.assertEqual(1, next(iter(resumed.journal.data['mutations'].values()))['dispatch_count'])

    def test_preflight_blocks_dependent_dispatch_without_mislabeling_authorization(self):
        suite, api = self.make_suite()
        function = Mock(side_effect=AssertionError('Dependent operation must not execute'))
        suite.case('fixture_commit', function, enforce_readiness=True)
        function.assert_not_called()
        row = suite.results[-1]
        self.assertEqual('BLOCKED', row['outcome'])
        self.assertEqual('DEPENDENCY_REQUIRED', row['cause'])
        self.assertEqual(['fixture_branch'], row['readiness']['missing_dependencies'])
        self.assertFalse(row['executed'])
        self.assertEqual([], row['receipt_ids'])
        self.assertEqual(0, suite.report()['counts']['NOT_AUTHORIZED'])

    def test_plan_only_persists_reviewable_plan_and_never_creates_resources(self):
        suite, api = self.make_suite(ready=False, mode='fixture', plan_only=True)
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(2, suite.run())
        report = json.loads(suite.args.output.read_text())
        self.assertIsNotNone(report['approval_plan'])
        self.assertFalse(report['approval_plan']['approved'])
        self.assertTrue(report['all_requested_terminal'])
        self.assertFalse(report['fixture_mutations_attempted'])
        self.assertTrue(all(call[0] == 'GET' for call in api.calls))
        self.assertTrue(all(row['readiness'] != 'READY_NOW' for row in report['readiness_plan'] if row['group'] in ('fixture_dependent', 'mutation')))

    def test_cleanup_only_reuses_original_approval_without_requesting_new_write_consent(self):
        suite, api = self.make_suite(mode='fixture')
        suite.fixture_label()
        resumed, _ = self.make_suite(api, mode=None, allow_fixture_writes=False, cleanup_only=True)
        self.assertEqual('fixture', resumed.mode)
        self.assertTrue(resumed.fixture_approved)
        before = len(api.calls)
        resumed.cleanup()
        self.assertFalse(api.labels)
        self.assertEqual('EXCLUDED_BY_MODE', resumed.readiness('negative_already_deleted')['readiness'])
        self.assertFalse(any(method in ('POST', 'PUT') for method, *_ in api.calls[before:]))

    def test_pending_rows_keep_population_denominators_and_health_unqualified(self):
        suite, _ = self.make_suite(ReadOnlyApi(), fixture_repository=None, allow_fixture_writes=False, mode='read-only')
        suite.case('rest_pagination', suite.rest_pagination)
        with patch.dict(os.environ, {}, clear=True):
            report = suite.report()
        self.assertEqual(len(acceptance.MATRIX), sum(group['catalog'] for group in report['mode_counts'].values()))
        self.assertGreater(report['mode_counts']['read_only']['pending'], 0)
        self.assertEqual('PARTIALLY_VERIFIED', report['health_dimensions']['pagination']['status'])
        self.assertFalse(report['complete'])


if __name__ == '__main__':
    unittest.main()
