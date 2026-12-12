"""Private provider source access through the authenticated Gateway HTTP owner."""
import base64
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import unittest
import uuid

from requests import Response
from requests.exceptions import ConnectionError

import test_gateway_v14_engineering_http as http_fixture
from v14.engineering_backend import blob_sha
from v14.repository_provider_access import (
    ProviderAccessError, PrivateProviderSource, digest, load_config, validate_config,
)


class PrivateRepositoryProviderTests(unittest.TestCase):
    tearDown = http_fixture.EngineeringHTTPTests.tearDown

    def setUp(self):
        http_fixture.EngineeringHTTPTests.setUp(self)
        self.sha = 'c' * 40
        self.source = b'print("private repository")\n'
        self.document = {'schema_version': 1, 'connections': {
            'bitbucket-work': {'provider': 'bitbucket', 'repository': 'org/repo', 'account_id': '{account-one}',
                               'principals': ['tailnet:owner'], 'credential_reference': 'env:BITBUCKET_TEST_ACCESS', 'enabled': True},
            'gitlab-work': {'provider': 'gitlab', 'repository': 'org/sub/repo', 'account_id': '17',
                            'principals': ['tailnet:owner'], 'credential_reference': 'env:GITLAB_TEST_ACCESS', 'enabled': True},
        }}
        self.environment = {'BITBUCKET_TEST_ACCESS': 'opaque-test-value-one', 'GITLAB_TEST_ACCESS': 'opaque-test-value-two'}
        self.access = self.service.repository_provider_access
        self.access.load = lambda: deepcopy(self.document)
        self.access.environment = self.environment
        self.calls = []
        self.response_hook = None
        self.failure = None
        self.access.request = self.transport
        self.path = '/v1/gateway/engineering/repository-providers'

    @staticmethod
    def response(value, status=200, headers=None):
        response = Response()
        response.status_code = status
        response.headers.update(headers or {})
        response._content = value if isinstance(value, bytes) else json.dumps(value).encode()
        response._content_consumed = True
        return response

    def transport(self, url, **kwargs):
        self.calls.append((url, kwargs))
        if self.failure is not None:
            raise self.failure
        if self.response_hook:
            result = self.response_hook(url, kwargs)
            if result is not None:
                return result
        if url == 'https://api.bitbucket.org/2.0/user':
            return self.response({'uuid': '{account-one}'})
        if url == 'https://gitlab.com/api/v4/user':
            return self.response({'id': 17})
        if '/repository/files/' in url:
            return self.response({'file_path': 'src/main.py', 'commit_id': self.sha, 'encoding': 'base64',
                                  'size': len(self.source), 'blob_id': blob_sha(self.source),
                                  'content_sha256': hashlib.sha256(self.source).hexdigest(),
                                  'content': base64.b64encode(self.source).decode()})
        if url.endswith('?format=meta'):
            return self.response({'type': 'commit_file', 'path': 'src/main.py', 'commit': {'hash': self.sha},
                                  'attributes': [], 'size': len(self.source)})
        if url.endswith('/src/main.py'):
            return self.response(self.source)
        self.fail('Unexpected test transport endpoint: ' + url)

    def selection(self, connection='bitbucket-work', **fields):
        return dict({'action': 'file', 'commit_sha': self.sha, 'path': 'src/main.py',
                     'request_id': str(uuid.uuid4()),
                     'connection_revision': digest([connection, self.document['connections'][connection]])}, **fields)

    def post(self, connection='bitbucket-work', headers=None, **fields):
        return self.client.post(self.path + '/' + connection + '/source',
                                headers=headers or self.headers, json=self.selection(connection, **fields))

    def test_bitbucket_private_http_read_checks_account_and_records_every_physical_request(self):
        response = self.post()
        self.assertEqual(200, response.status_code, response.text)
        result = response.json()
        self.assertEqual(self.source, base64.b64decode(result['content']))
        self.assertTrue(result['private'])
        self.assertFalse(result['mutations_supported'])
        self.assertEqual('no-store', response.headers['cache-control'])
        self.assertEqual('gateway.private-provider-requests.v1', result['request_receipts']['schema'])
        self.assertEqual(4, len(result['request_receipts']['requests']))
        self.assertTrue(all(row['finished']['success'] for row in result['request_receipts']['requests']))
        for url, options in self.calls:
            self.assertTrue(url.startswith('https://api.bitbucket.org/'))
            self.assertEqual({'Authorization': 'Bearer ' + self.environment['BITBUCKET_TEST_ACCESS']}, options['headers'])
            self.assertFalse(options['allow_redirects'])
            marker = object()
            self.assertIs(marker, options['auth'](marker))
            self.assertEqual((5, 12), options['timeout'])
        self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], response.text)
        ciphertext = self.store.tx(lambda db: str(db.execute('SELECT payload FROM code_graph_sync_request_owners').fetchall())
                                   + str(db.execute('SELECT started,finished FROM code_graph_sync_request_receipts').fetchall()))
        self.assertNotIn('org/repo', ciphertext)
        self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], ciphertext)

    def test_private_provider_cannot_forward_a_release_signing_reference(self):
        self.document['connections']['bitbucket-work']['credential_reference'] = 'env:KEYSTORE_PASSWORD'
        self.environment['KEYSTORE_PASSWORD'] = 'release-signing-fixture'
        response = self.post()
        self.assertEqual(403, response.status_code)
        self.assertEqual([], self.calls)
        self.assertNotIn('release-signing-fixture', response.text)

    def test_private_provider_rechecks_release_value_alias_after_ordinary_token_rotation(self):
        self.assertEqual(200, self.post().status_code)
        self.calls.clear()
        self.environment['KEYSTORE_PASSWORD'] = 'release-signing-fixture'
        self.environment['BITBUCKET_TEST_ACCESS'] = self.environment['KEYSTORE_PASSWORD']
        response = self.post()
        self.assertEqual(403, response.status_code)
        self.assertEqual([], self.calls)
        self.assertNotIn('release-signing-fixture', response.text)

    def test_gitlab_nested_private_project_retains_commit_blob_and_content_digests(self):
        response = self.post('gitlab-work')
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual(blob_sha(self.source), response.json()['blob_sha'])
        self.assertEqual(3, len(self.calls))
        self.assertIn('/projects/org%2Fsub%2Frepo/repository/files/src%2Fmain.py?ref=' + self.sha, self.calls[1][0])
        self.assertTrue(all(c[1]['headers'] == {'PRIVATE-TOKEN': self.environment['GITLAB_TEST_ACCESS']} for c in self.calls))

    def test_catalog_has_exact_account_scope_and_no_credential_reference_or_value(self):
        response = self.client.get(self.path, headers=self.headers)
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual({'bitbucket-work', 'gitlab-work'}, {c['connection_id'] for c in response.json()['connections']})
        self.assertNotIn('credential', response.text)
        self.assertNotIn('ACCESS', response.text)
        self.assertFalse(self.calls)
        other = self.client.get(self.path, headers={'Tailscale-User-Login': 'other@example.test'})
        self.assertEqual([], other.json()['connections'])

    def test_reader_or_different_engineering_principal_cannot_use_host_connection(self):
        for identity in ('reader', 'other'):
            with self.subTest(identity=identity):
                response = self.post(headers={'Tailscale-User-Login': identity + '@example.test'})
                self.assertEqual(403, response.status_code, response.text)
        self.assertFalse(self.calls)

    def test_request_cannot_select_host_credentials_repository_or_mutation(self):
        for changes in ({'credential_reference': 'env:OTHER'}, {'token': 'unsafe'}, {'origin': 'https://elsewhere.test'},
                        {'repository': 'other/repo'}, {'provider': 'gitlab'}, {'action': 'commit'}, {'request_id': ''},
                        {'path': '../main.py'}, {'path': '.git/config'}, {'commit_sha': 'main'}, {'offset': -1}):
            with self.subTest(changes=changes):
                self.assertIn(self.post(**changes).status_code, {400, 409})
        self.assertFalse(self.calls)

    def test_disabled_or_stale_connection_never_dispatches(self):
        for changes in ({'enabled': False}, {'account_id': '{changed-account}'}):
            with self.subTest(changes=changes):
                old = self.selection()
                saved = deepcopy(self.document)
                self.document['connections']['bitbucket-work'].update(changes)
                response = self.client.post(self.path + '/bitbucket-work/source', headers=self.headers, json=old)
                self.assertIn(response.status_code, {403, 409})
                self.document = saved
        self.assertFalse(self.calls)

    def test_reused_read_uuid_is_not_permission_to_dispatch_again(self):
        request_id = str(uuid.uuid4())
        self.assertEqual(200, self.post(request_id=request_id).status_code)
        self.assertEqual(403, self.post(request_id=request_id).status_code)
        self.assertEqual(4, len(self.calls))

    def test_wrong_provider_account_cannot_read_source(self):
        self.response_hook = lambda url, _: self.response({'uuid': '{another-account}'})
        response = self.post()
        self.assertEqual(403, response.status_code)
        self.assertEqual('PROVIDER_ACCOUNT_CHANGED', response.json()['error']['code'])
        self.assertEqual(1, len(self.calls))

    def test_account_change_after_read_withholds_private_content(self):
        self.response_hook = lambda url, _: self.response({'uuid': '{another-account}'}) if len(self.calls) == 4 else None
        response = self.post()
        self.assertEqual(403, response.status_code)
        self.assertNotIn(base64.b64encode(self.source).decode(), response.text)
        self.assertEqual(4, len(self.calls))

    def test_credential_rotation_between_metadata_and_bytes_withholds_next_request(self):
        def rotate(url, _):
            if url.endswith('?format=meta'):
                self.environment['BITBUCKET_TEST_ACCESS'] = 'opaque-test-replacement'
        self.response_hook = rotate
        response = self.post()
        self.assertEqual(409, response.status_code, response.text)
        self.assertEqual('PROVIDER_CONNECTION_CHANGED', response.json()['error']['code'])
        self.assertEqual(2, len(self.calls))

    def test_principal_revocation_during_account_check_stops_source_dispatch(self):
        def revoke(_url, _options):
            self.service.authorized = lambda job: False
        self.response_hook = revoke
        response = self.post()
        self.assertEqual(403, response.status_code, response.text)
        self.assertEqual(1, len(self.calls))

    def test_host_configuration_change_during_content_read_withholds_result(self):
        def change(url, _):
            if url.endswith('/src/main.py'):
                self.document['connections']['bitbucket-work']['enabled'] = False
        self.response_hook = change
        response = self.post()
        self.assertEqual(409, response.status_code)
        self.assertNotIn(base64.b64encode(self.source).decode(), response.text)
        self.assertEqual(3, len(self.calls))

    def test_redirect_and_provider_error_text_are_not_followed_or_exposed(self):
        for status in (302, 401, 403, 404, 429, 500):
            with self.subTest(status=status):
                self.calls.clear()
                self.response_hook = lambda *_: self.response(self.environment['BITBUCKET_TEST_ACCESS'].encode(),
                                                              status, {'Location': 'https://elsewhere.test/'})
                response = self.post()
                self.assertIn(response.status_code, {404, 429, 503})
                self.assertEqual(1, len(self.calls))
                self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], response.text)

    def test_transport_failure_is_source_free_and_has_no_silent_retry(self):
        self.failure = ConnectionError('private provider rejected ' + self.environment['BITBUCKET_TEST_ACCESS'])
        response = self.post()
        self.assertEqual(503, response.status_code)
        self.assertEqual('PROVIDER_TRANSPORT_UNAVAILABLE', response.json()['error']['code'])
        self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], response.text)
        self.assertEqual(1, len(self.calls))

    def test_private_directory_cursor_binds_connection_account_principal_and_credential(self):
        root = 'https://api.bitbucket.org/2.0/repositories/org/repo/src/' + self.sha + '/src'
        row = {'path': 'src/main.py', 'type': 'commit_file', 'commit': {'hash': self.sha}, 'attributes': []}
        def listing(url, _):
            if url.startswith(root + '?'):
                return self.response({'values': [row], **({'next': root + '?page=second&pagelen=20'}
                                                          if 'page=second' not in url else {})})
        self.response_hook = listing
        first = self.post(action='directory', path='src')
        self.assertEqual(200, first.status_code, first.text)
        cursor = first.json()['next_cursor']
        self.assertTrue(cursor)
        second = self.post(action='directory', path='src', result_cursor=cursor)
        self.assertEqual(200, second.status_code, second.text)
        self.assertIsNone(second.json()['next_cursor'])
        count = len(self.calls)
        for bad in (cursor.split('.', 1)[1], '0' * 64 + '.' + cursor.split('.', 1)[1]):
            self.assertEqual(409, self.post(action='directory', path='src', result_cursor=bad).status_code)
        self.environment['BITBUCKET_TEST_ACCESS'] = 'opaque-test-replacement'
        self.assertEqual(409, self.post(action='directory', path='src', result_cursor=cursor).status_code)
        self.assertEqual(count, len(self.calls))

    def test_gitlab_tree_does_not_follow_a_foreign_continuation(self):
        def listing(url, _):
            if '/repository/tree?' in url:
                return self.response([], headers={'X-Next-Page': 'https://elsewhere.test/'})
        self.response_hook = listing
        response = self.post('gitlab-work', action='directory', path='')
        self.assertEqual(409, response.status_code)
        self.assertEqual(2, len(self.calls))

    def test_transport_rejects_foreign_host_and_other_repository_before_resolving_auth(self):
        row = self.document['connections']['bitbucket-work']
        source = PrivateProviderSource(row, lambda: self.fail('Guard should not run'), None, 'opaque', self.transport)
        for url in ('https://api.bitbucket.org.evil.test/2.0/user', 'https://api.bitbucket.org/2.0/repositories/other/repo/src/x',
                    'https://user@api.bitbucket.org/2.0/user', 'http://api.bitbucket.org/2.0/user',
                    'https://api.bitbucket.org/2.0/user#fragment'):
            with self.subTest(url=url), self.assertRaises(ProviderAccessError):
                source.fetch(url, 1024)
        self.assertFalse(self.calls)

    def test_configuration_accepts_only_secret_references_and_exact_host_scopes(self):
        for changes in ({'credential_reference': 'raw-value'}, {'origin': 'https://elsewhere.test'},
                        {'principals': ['*']}, {'principals': ['network:shared']}, {'repository': 'org/../repo'},
                        {'enabled': 1}, {'provider': 'github'}):
            value = deepcopy(self.document)
            value['connections']['bitbucket-work'].update(changes)
            with self.subTest(changes=changes), self.assertRaises(ProviderAccessError):
                validate_config(value)

    def test_configuration_file_is_bounded_and_symlinks_are_rejected(self):
        file = Path(self.temp.name) / 'provider-connections.json'
        file.write_text(json.dumps(self.document))
        self.assertEqual(self.document, load_config(file))
        file.write_text(' ' * 65537)
        with self.assertRaises(ProviderAccessError):
            load_config(file)
        link = file.with_name('provider-link.json')
        try:
            link.symlink_to(file)
        except OSError:
            return  # Windows CI may not grant developer-mode symlink creation.
        with self.assertRaises(ProviderAccessError):
            load_config(link)


if __name__ == '__main__':
    unittest.main()
