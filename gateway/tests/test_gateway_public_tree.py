"""Public source pagination, transport and quota through the engineering HTTP endpoint."""
import base64
import hashlib
import json
import unittest
import uuid
from contextlib import contextmanager
from unittest.mock import patch

from requests import Response
from requests.exceptions import ChunkedEncodingError, ConnectionError

import test_gateway_v14_engineering_http as http_fixture
from v14.code_graph.public_github import PublicGitHubReader
from v14.code_graph.service import GraphService
from v14.engineering_backend import blob_sha
from v14.repository_providers import TREE_PAGE_SIZE


class PublicTreeTests(unittest.TestCase):
    setUp = http_fixture.EngineeringHTTPTests.setUp
    tearDown = http_fixture.EngineeringHTTPTests.tearDown

    def enable_public(self):
        reader = PublicGitHubReader()
        self.addCleanup(reader.close)
        self.service.public_graph = GraphService(self.store, reader, public=True)

    def post(self, **fields):
        return self.client.post('/v1/gateway/engineering/graph', headers=self.headers,
                                json=dict({'action': 'public_tree', 'repository': 'org/repo',
                                           'commit_sha': 'c' * 40,
                                           'public_request_id': str(uuid.uuid4())}, **fields))

    def test_public_provider_physical_request_has_durable_owner_receipt_without_job_identity(self):
        self.enable_public()
        request_id = '31f76ca6-419d-4aa4-98ba-c7acd5019db6'
        source = b'print("provider receipt")\n'
        record = {'file_path': 'code.py', 'commit_id': 'c' * 40, 'encoding': 'base64',
                  'size': len(source), 'blob_id': blob_sha(source),
                  'content_sha256': hashlib.sha256(source).hexdigest(),
                  'content': base64.b64encode(source).decode()}
        upstream = Response()
        upstream.status_code = 200
        upstream.headers = {}
        upstream._content = json.dumps(record).encode()
        upstream._content_consumed = True
        fields = dict(provider='gitlab', action='public_source', path='code.py',
                      public_request_id=request_id)
        with patch('v14.repository_providers.anonymous_get', return_value=upstream) as get:
            response = self.post(**fields)
            self.assertEqual(200, response.status_code, response.text)
            page = response.json()['public_request_receipts']
            self.assertEqual('gateway.public-provider-requests.v1', page['schema'])
            self.assertEqual(request_id, page['public_request_id'])
            self.assertEqual(['PUBLIC_PROVIDER_API'],
                             [row['started']['request_role'] for row in page['requests']])
            self.assertTrue(page['requests'][0]['finished']['success'])
            self.assertFalse(page['completion_authority'])
            self.assertNotIn('job_id', json.dumps(page))
            self.assertNotIn('completion_authority": true', json.dumps(page).lower())
            self.assertEqual(1, get.call_count)
            # A caller UUID is a durable selector identity, not replay authority.
            self.assertEqual(403, self.post(**fields).status_code)
            self.assertEqual(1, get.call_count)

    def test_public_provider_rejects_missing_request_identity_before_dispatch(self):
        self.enable_public()
        payload = {'action': 'public_source', 'provider': 'github', 'repository': 'org/repo',
                   'commit_sha': 'c' * 40, 'path': 'code.py'}
        with patch('v14.repository_providers.anonymous_get') as get:
            response = self.client.post('/v1/gateway/engineering/graph', headers=self.headers,
                                        json=payload)
        self.assertEqual(409, response.status_code, response.text)
        get.assert_not_called()

    def test_gitlab_lists_nested_projects_and_rejects_changed_cursor_scope_before_dispatch(self):
        entry = lambda p, kind, mode: dict(path='src/' + p, type=kind, mode=mode, id='a' * 40)
        rows = [entry('pkg', 'tree', '040000'), entry('hello.py', 'blob', '100644'), entry('link.py', 'blob', '120000')]
        fields = dict(provider='gitlab', repository='org/sub/project', path='src')
        self.service.public_graph = None
        self.assertEqual(412, self.post(**fields).status_code)
        self.enable_public()
        with patch('v14.repository_providers.fetch') as fetch, patch.object(self.service.graph, 'execute') as private:
            def page(url, maximum, *, page_info):
                self.assertIn('org%2Fsub%2Fproject/repository/tree?', url)
                self.assertIn('ref=' + 'c' * 40, url)
                self.assertIn('path=src', url)
                if 'page=2&' in url:
                    page_info['next'] = ''
                    return json.dumps([entry('finish.py', 'blob', '100755')])
                page_info['next'] = '2'
                return json.dumps(rows)
            fetch.side_effect = page
            result = self.post(**fields)
            self.assertEqual(200, result.status_code, result.text)
            first = result.json()
            self.assertEqual(['directory', 'file'], [r['kind'] for r in first['entries']])
            self.assertEqual('a' * 40, first['entries'][1]['object_sha'])
            self.assertEqual(1, first['omitted_entries'])
            second = self.post(**fields, result_cursor=first['next_cursor']).json()
            self.assertIsNone(second['next_cursor'])
            self.assertEqual('src/finish.py', second['entries'][0]['path'])
            for change in ({'commit_sha': 'd' * 40}, {'path': ''}, {'repository': 'else/where'}, {'provider': 'bitbucket', 'repository': 'org/repo'},
                           {'path': '../src'}, {'path': 'dist'}, {'result_cursor': {}}):
                altered = {**fields, 'result_cursor': first['next_cursor'], **change}
                self.assertEqual(409, self.post(**altered).status_code)
            self.assertEqual(2, fetch.call_count)
            private.assert_not_called()

    def test_bitbucket_accepts_only_same_directory_continuation_and_pinned_children(self):
        self.enable_public()
        sha = 'c' * 40
        base = f'https://api.bitbucket.org/2.0/repositories/org/repo/src/{sha}/'
        row = {'path': 'main.py', 'type': 'commit_file', 'commit': {'hash': sha}, 'attributes': []}
        with patch('v14.repository_providers.fetch') as fetch:
            fetch.return_value = json.dumps({'values': [row], 'next': base + '?page=opaque123&pagelen=' + str(TREE_PAGE_SIZE)})
            first = self.post(provider='bitbucket')
            self.assertEqual(200, first.status_code, first.text)
            self.assertEqual(base + '?pagelen=' + str(TREE_PAGE_SIZE), fetch.call_args.args[0])
            self.assertEqual([{'kind': 'file', 'path': 'main.py'}], first.json()['entries'])
            fetch.return_value = json.dumps({'values': []})
            self.assertIsNone(self.post(provider='bitbucket', result_cursor=first.json()['next_cursor']).json()['next_cursor'])
            self.assertTrue(fetch.call_args.args[0].startswith(base + '?page=opaque123&'))
            for invalid in ({'next': 'https://elsewhere.invalid/?page=2'}, {'next': base + '?pagelen=20'},
                            {'values': [dict(row, commit={'hash': 'b' * 40})]}, {'values': [dict(row, path='other/main.py')]},
                            {'values': [row, row]}):
                fetch.return_value = json.dumps(dict({'values': [row]}, **invalid))
                self.assertEqual(409, self.post(provider='bitbucket').status_code)

    def test_github_public_file_distinguishes_primary_quota_from_forbidden(self):
        self.enable_public()
        with patch('v14.repository_providers.anonymous_get') as get:
            for remaining, expected_status in [('0', 429), ('20', 404)]:
                upstream = Response()
                upstream.status_code = 403
                upstream.headers.update({'X-RateLimit-Remaining': remaining, 'X-RateLimit-Reset': '1800000900'})
                upstream._content_consumed = True
                get.return_value = upstream
                with patch('v14.engineering_routes.time.time', return_value=1_800_000_000):
                    response = self.post(provider='github', action='public_source', path='code.py')
                self.assertEqual(expected_status, response.status_code, response.text)
                if remaining == '0':
                    self.assertEqual('900', response.headers['Retry-After'])
                    self.assertEqual('GITHUB_PRIMARY_RATE_LIMITED', response.json()['error']['code'])
                else:
                    self.assertNotIn('Retry-After', response.headers)
            self.assertEqual(2, get.call_count)

    def test_anonymous_graph_retry_journals_each_physical_attempt_under_the_real_owner(self):
        reader = PublicGitHubReader()
        self.addCleanup(reader.close)
        receipts = []

        class Observer:
            @contextmanager
            def context(self, role, path):
                receipt = {'role': role, 'path': path, 'status': None, 'success': False}
                receipts.append(receipt)
                try:
                    yield receipt
                    receipt['success'] = True
                finally:
                    receipt['finished'] = True

        complete = Response()
        complete.status_code = 200
        complete.headers = {}
        complete._content = b'{"id": 42}'
        complete._content_consumed = True
        with patch('v14.code_graph.public_github.requests.get',
                   side_effect=[ConnectionError('interrupted before headers'), complete]) as get, \
                reader.physical_owner(Observer()):
            self.assertEqual({'id': 42}, reader.api('/repos/org/repo'))
        self.assertEqual(2, get.call_count)
        self.assertEqual(['ANONYMOUS_GRAPH_API'] * 2, [item['role'] for item in receipts])
        self.assertEqual(['/repos/org/repo'] * 2, [item['path'] for item in receipts])
        self.assertEqual([None, 200], [item['status'] for item in receipts])
        self.assertEqual([False, True], [item['success'] for item in receipts])
        self.assertTrue(all(item['finished'] for item in receipts))

        class RetiredOwner:
            @contextmanager
            def context(self, _role, _path):
                raise PermissionError('retired graph owner')
                yield

        with patch('v14.code_graph.public_github.requests.get') as get, \
                reader.physical_owner(RetiredOwner()), self.assertRaises(PermissionError):
            reader.api('/repos/org/repo')
        get.assert_not_called()

    def test_synchronous_public_index_retains_owner_bound_api_archive_and_source_receipts(self):
        reader = PublicGitHubReader()
        self.addCleanup(reader.close)
        service = GraphService(self.store, reader, public=True)
        commit = 'c' * 40
        source = b'def public_value(): return 7\n'
        blob = blob_sha(source)

        def response(status, body=b''):
            value = Response()
            value.status_code = status
            value.headers = {}
            value._content = body
            value._content_consumed = True
            return value

        def read(url, **_kwargs):
            if url == 'https://api.github.com/repos/org/repo':
                return response(200, json.dumps({'private': False, 'visibility': 'public',
                                                 'full_name': 'org/repo'}).encode())
            if url.endswith('/git/ref/heads/feature'):
                return response(200, json.dumps({'object': {'sha': commit}}).encode())
            if url.endswith('/git/trees/' + commit + '?recursive=1'):
                return response(200, json.dumps({'sha': commit, 'truncated': False, 'tree': [
                    {'path': 'public.py', 'type': 'blob', 'mode': '100644',
                     'sha': blob, 'size': len(source)}]}).encode())
            if url == f'https://codeload.github.com/org/repo/zip/{commit}':
                return response(404, b'not available')
            if url == f'https://raw.githubusercontent.com/org/repo/{commit}/public.py':
                return response(200, source)
            raise AssertionError(url)

        request_id = 'd9f76ca6-419d-4aa4-98ba-c7acd5019db6'
        request = {'action': 'index', 'repository': 'org/repo', 'branch': 'feature',
                   'commit_sha': commit, 'sync_index_request_id': request_id,
                   'budget_bytes': 64000}
        with patch('v14.code_graph.public_github.requests.get', side_effect=read):
            indexed = service.execute('principal', request)
            self.assertFalse(indexed['has_more'])
            status = service.execute('principal', {
                **{key: value for key, value in request.items() if key != 'sync_index_request_id'},
                'action': 'status', 'confirm_sync_index_request_id': request_id,
                'sync_request_receipt_after': 0, 'sync_request_receipt_limit': 100})
        page = status['sync_request_receipts']
        self.assertEqual(request_id, page['sync_index_request_id'])
        roles = [row['started']['request_role'] for row in page['requests']]
        self.assertGreaterEqual(roles.count('ANONYMOUS_GRAPH_API'), 3)
        self.assertIn('ANONYMOUS_GRAPH_ARCHIVE', roles)
        self.assertIn('ANONYMOUS_GRAPH_SOURCE', roles)
        self.assertTrue(all(row['finished'] is not None for row in page['requests']))
        self.assertFalse(page['completion_authority'])
        self.assertNotIn('job_id', json.dumps(page))

    def test_public_file_retries_interrupted_body_at_the_same_revision_and_offset(self):
        self.enable_public()
        source = b'# trusted source\n' * 600
        blob = blob_sha(source)
        wire = json.dumps({'type': 'file', 'path': 'code.py', 'encoding': 'base64', 'size': len(source),
                           'sha': blob, 'content': base64.b64encode(source).decode()}).encode()
        interrupted = Response()
        interrupted.status_code = 200
        interrupted._content_consumed = True

        def interrupted_chunks(_size):
            yield wire[:100]
            raise ChunkedEncodingError('Interrupted test response')

        interrupted.iter_content = interrupted_chunks
        complete = Response()
        complete.status_code = 200
        complete._content = wire
        complete._content_consumed = True
        with patch('v14.repository_providers.anonymous_get', side_effect=[interrupted, complete]) as get, \
                patch('v14.repository_providers.time.sleep') as sleep:
            result = self.post(provider='github', action='public_source', path='code.py', blob_sha=blob, offset=8192)
        self.assertEqual(200, result.status_code, result.text)
        self.assertEqual(8192, result.json()['offset'])
        self.assertEqual(blob, result.json()['blob_sha'])
        self.assertEqual(source[8192:], base64.b64decode(result.json()['content']))
        self.assertEqual(2, get.call_count)
        self.assertEqual(get.call_args_list[0], get.call_args_list[1])
        self.assertIn('ref=' + 'c' * 40, get.call_args.args[0])
        self.assertIs(get.call_args.kwargs['retry'], False)
        sleep.assert_called_once()

    def test_public_file_keeps_long_upstream_cooldown_out_of_the_immediate_retry(self):
        self.enable_public()
        unavailable = Response()
        unavailable.status_code = 503
        unavailable.headers['Retry-After'] = '30'
        unavailable._content_consumed = True
        with patch('v14.repository_providers.anonymous_get', return_value=unavailable) as get, \
                patch('v14.repository_providers.time.sleep') as sleep:
            result = self.post(provider='github', action='public_source', path='code.py')
        self.assertEqual(503, result.status_code, result.text)
        get.assert_called_once()
        sleep.assert_not_called()

    def test_directory_rate_waits_retain_provider_deadlines(self):
        self.enable_public()
        for provider in ('gitlab', 'bitbucket'):
            upstream = Response()
            upstream.status_code = 429
            upstream._content_consumed = True
            upstream.headers['Retry-After'] = '25'
            with patch('v14.repository_providers.anonymous_get', return_value=upstream):
                response = self.post(provider=provider)
            self.assertEqual(429, response.status_code)
            self.assertEqual('25', response.headers['Retry-After'])
            self.assertEqual(25000, response.json()['error']['retry_after_ms'])
