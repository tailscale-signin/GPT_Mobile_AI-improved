"""Provider branch creation persists dispatch before network and never replays it."""
from copy import deepcopy
import json
import os
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, patch
from urllib.parse import unquote, urlsplit
import uuid

from requests.exceptions import ConnectionError

import test_gateway_private_repository_providers as source_fixture
from desktop.configuration import environment, validate as validate_desktop
from v14.engineering import EngineeringStore
from v14.engineering_crypto import EngineeringCipher
from v14.repository_provider_access import (
    ProviderAccessError, RepositoryProviderAccess, digest, private_request, validate_config,
)
from v14.repository_provider_mutations import RepositoryProviderMutations


class ProviderMutationTests(unittest.TestCase):
    tearDown = source_fixture.PrivateRepositoryProviderTests.tearDown
    response = staticmethod(source_fixture.PrivateRepositoryProviderTests.response)
    transport = source_fixture.PrivateRepositoryProviderTests.transport

    def setUp(self):
        source_fixture.PrivateRepositoryProviderTests.setUp(self)
        for row in self.document['connections'].values():
            row['create_branch_prefix'] = 'gateway/'
        self.mutations = self.service.repository_provider_mutations
        self.branches = {}
        self.posts = []
        self.lose_response = False
        self.commit_mismatch = False
        self.post_hook = None
        self.access.request = self.read
        self.access.post = self.write

    def branch_record(self, provider, name, sha):
        return {'name': name, **({'commit': {'id': sha}} if provider == 'gitlab' else {'target': {'hash': sha}})}

    def read(self, url, **options):
        provider = 'gitlab' if url.startswith('https://gitlab.com/') else 'bitbucket'
        if url.endswith('/user'):
            return self.transport(url, **options)
        self.calls.append((url, options))
        if '/commits/' in url or '/commit/' in url:
            return self.response({'id' if provider == 'gitlab' else 'hash': 'd' * 40 if self.commit_mismatch else self.sha})
        if '/branches/' in url:
            name = unquote(urlsplit(url).path.split('/branches/', 1)[1])
            sha = self.branches.get((provider, name))
            return self.response(self.branch_record(provider, name, sha)) if sha else self.response({}, status=404)
        self.fail('Unexpected test read endpoint')

    def write(self, url, **options):
        # This assertion crosses the actual persistent database boundary while
        # the physical POST is entering the controlled transport.
        record = self.mutations.get('tailnet:owner', self.operation_id)
        self.assertEqual('DISPATCHED', record['state'])
        self.assertTrue(record['dispatched'])
        self.posts.append((url, options))
        provider = 'gitlab' if url.startswith('https://gitlab.com/') else 'bitbucket'
        body = options['json']
        name = body['branch'] if provider == 'gitlab' else body['name']
        sha = body['ref'] if provider == 'gitlab' else body['target']['hash']
        if self.post_hook:
            self.post_hook()
        if (provider, name) in self.branches:
            return self.response({}, status=400)
        self.branches[(provider, name)] = sha
        if self.lose_response:
            raise ConnectionError('response lost after accepted remote write')
        return self.response(self.branch_record(provider, name, sha), status=201)

    def mutation(self, connection='bitbucket-work', **changes):
        self.operation_id = changes.get('operation_id', str(uuid.uuid4()))
        request = dict(operation_id=self.operation_id, branch='gateway/new-feature', commit_sha=self.sha,
                       connection_revision=digest([connection, self.document['connections'][connection]]))
        request.update(changes)
        return request

    def post(self, connection='bitbucket-work', **changes):
        return self.client.post(self.path + '/' + connection + '/branches', headers=self.headers,
                                json=self.mutation(connection, **changes))

    def reconcile(self, connection='bitbucket-work'):
        return self.client.post(self.path + '/' + connection + '/operations/' + self.operation_id + '/reconcile',
                                headers=self.headers, json={'request_id': str(uuid.uuid4()),
                                'connection_revision': digest([connection, self.document['connections'][connection]])})

    def test_bitbucket_branch_creation_is_opt_in_fenced_and_independently_verified(self):
        response = self.post()
        self.assertEqual(200, response.status_code, response.text)
        value = response.json()
        self.assertEqual('VERIFIED', value['state'])
        self.assertTrue(value['remote_state_verified'])
        self.assertTrue(value['acknowledged'])
        self.assertFalse(value['replay_permitted'])
        self.assertEqual('CREATE_BRANCH_ONLY', value['completion_scope'])
        self.assertEqual(1, len(self.posts))
        url, options = self.posts[0]
        self.assertEqual('https://api.bitbucket.org/2.0/repositories/org/repo/refs/branches', url)
        self.assertEqual({'name': 'gateway/new-feature', 'target': {'hash': self.sha}}, options['json'])
        self.assertFalse(options['allow_redirects'])
        self.assertIn('POST', [r['started']['method'] for r in value['request_receipts']['requests']])
        cached = self.client.get(self.path + '/bitbucket-work/operations/' + self.operation_id, headers=self.headers).json()
        self.assertEqual('VERIFIED', cached['state'])
        self.assertFalse(cached['remote_state_verified'])
        self.assertTrue(cached['last_observation_verified'])

    def test_gitlab_branch_creation_uses_native_project_and_ref_contract(self):
        response = self.post('gitlab-work')
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual('VERIFIED', response.json()['state'])
        url, options = self.posts[0]
        self.assertEqual('https://gitlab.com/api/v4/projects/org%2Fsub%2Frepo/repository/branches', url)
        self.assertEqual({'branch': 'gateway/new-feature', 'ref': self.sha}, options['json'])
        self.assertEqual({'PRIVATE-TOKEN': self.environment['GITLAB_TEST_ACCESS']}, options['headers'])

    def test_read_only_connection_and_outside_prefix_cannot_create(self):
        for row in self.document['connections'].values():
            row.pop('create_branch_prefix')
        self.assertEqual(403, self.post().status_code)
        self.document['connections']['bitbucket-work']['create_branch_prefix'] = 'gateway/'
        self.assertEqual(403, self.post(branch='main').status_code)
        self.assertFalse(self.calls)
        self.assertFalse(self.posts)

    def test_existing_branch_and_wrong_commit_block_before_mutation(self):
        self.branches[('bitbucket', 'gateway/new-feature')] = self.sha
        response = self.post()
        self.assertEqual('BLOCKED', response.json()['state'])
        self.assertEqual('PROVIDER_BRANCH_ALREADY_EXISTS', response.json()['error_code'])
        self.branches.clear()
        self.commit_mismatch = True
        response = self.post()
        self.assertEqual('BLOCKED', response.json()['state'])
        self.assertEqual('PROVIDER_COMMIT_CHANGED', response.json()['error_code'])
        self.assertFalse(self.posts)

    def test_repeated_success_and_changed_body_cannot_dispatch_twice(self):
        operation_id = str(uuid.uuid4())
        self.assertEqual('VERIFIED', self.post(operation_id=operation_id).json()['state'])
        count = len(self.calls)
        repeated = self.post(operation_id=operation_id)
        self.assertEqual(200, repeated.status_code, repeated.text)
        self.assertFalse(repeated.json()['observation_current'])
        self.assertEqual(count, len(self.calls))
        self.assertEqual(409, self.post(operation_id=operation_id, branch='gateway/different').status_code)
        self.assertEqual(1, len(self.posts))

    def test_lost_post_response_is_durable_and_reconciles_read_only_after_store_reopen(self):
        self.lose_response = True
        original = self.mutation()
        response = self.client.post(self.path + '/bitbucket-work/branches', headers=self.headers, json=original)
        self.assertEqual('UNKNOWN', response.json()['state'])
        self.assertTrue(response.json()['dispatched'])
        self.assertFalse(response.json()['acknowledged'])
        reopened_store = EngineeringStore(self.runtime, lambda: self.time)
        reopened_service = SimpleNamespace(store=reopened_store, authorized=self.service.authorized, stop=self.service.stop)
        reopened_access = RepositoryProviderAccess(reopened_service, config=lambda: deepcopy(self.document),
                                                  environment=self.environment, request=self.read, post=self.write)
        reopened = RepositoryProviderMutations(reopened_access)
        repeated = reopened.submit('tailnet:owner', 'bitbucket-work', original)
        self.assertEqual('UNKNOWN', repeated['state'])
        restored = reopened.reconcile('tailnet:owner', 'bitbucket-work', self.operation_id,
                                      {'request_id': str(uuid.uuid4()), 'connection_revision': original['connection_revision']})
        self.assertEqual('VERIFIED', restored['state'])
        self.assertTrue(restored['remote_state_verified'])
        self.assertFalse(restored['acknowledged'])
        self.assertEqual(1, len(self.posts))

    def test_unknown_response_with_absent_or_changed_branch_never_replays(self):
        self.lose_response = True
        self.post()
        for observed in (None, 'e' * 40):
            if observed is None:
                self.branches.clear()
            else:
                self.branches[('bitbucket', 'gateway/new-feature')] = observed
            response = self.reconcile()
            self.assertEqual('UNKNOWN', response.json()['state'])
            self.assertFalse(response.json()['remote_state_verified'])
        self.assertEqual(1, len(self.posts))

    def test_concurrent_branch_creation_cannot_overwrite_winner(self):
        self.post_hook = lambda: self.branches.update({('bitbucket', 'gateway/new-feature'): 'e' * 40})
        response = self.post()
        self.assertEqual('UNKNOWN', response.json()['state'])
        self.assertEqual('e' * 40, self.branches[('bitbucket', 'gateway/new-feature')])
        self.assertEqual(1, len(self.posts))
        self.assertFalse(self.reconcile().json()['remote_state_verified'])

    def test_prepared_dispatch_race_has_single_atomic_winner(self):
        request = self.mutation()
        self.lose_response = True
        self.mutations.submit('tailnet:owner', 'bitbucket-work', request)
        retained = self.mutations.get('tailnet:owner', self.operation_id)
        with self.assertRaises(ProviderAccessError):
            self.mutations.save(retained, 'DISPATCHED', dispatched=True)
        self.assertEqual(1, len(self.posts))

    def test_provider_operation_records_are_encrypted_and_missing_key_is_not_replaced(self):
        self.post()
        retained = self.store.tx(lambda db: db.execute('SELECT payload FROM repository_provider_operations').fetchone()[0])
        self.assertNotIn('gateway/new-feature', retained)
        self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], retained)
        path = self.store.tx(EngineeringCipher.key_path)
        path.unlink()
        with self.assertRaises(ValueError):
            self.store.tx(lambda db: EngineeringCipher.key(db, create=True))
        self.assertFalse(path.exists())

    def test_current_verification_is_invalidated_when_branch_changes(self):
        self.post()
        self.branches[('bitbucket', 'gateway/new-feature')] = 'e' * 40
        response = self.reconcile()
        self.assertEqual('UNKNOWN', response.json()['state'])
        self.assertFalse(response.json()['remote_state_verified'])
        self.assertEqual(1, len(self.posts))


class ProviderHostBoundaryTests(unittest.TestCase):
    def document(self):
        return {'schema_version': 1, 'connections': {'work': {'provider': 'gitlab', 'repository': 'org/repo',
                'account_id': '17', 'principals': ['local:single-user'], 'enabled': True,
                'credential_reference': 'env:GATEWAY_PROVIDER_CREDENTIAL_WORK'}}}

    def test_non_string_and_malformed_host_config_types_fail_with_closed_provider_error(self):
        for field in ('provider', 'repository', 'account_id', 'principals', 'credential_reference', 'enabled'):
            for invalid in (None, [], {}, 1):
                document = self.document()
                document['connections']['work'][field] = invalid
                with self.subTest(field=field, invalid=invalid), self.assertRaises(ProviderAccessError):
                    validate_config(document)
        document = self.document()
        document['connections']['work']['credential_reference'] = 'env:GATEWAY_AUTH_MODE'
        with self.assertRaises(ProviderAccessError):
            validate_config(document)

    def test_credential_transport_disables_ambient_proxy_netrc_and_environment(self):
        session = MagicMock()
        session.request.return_value.__enter__.return_value = object()
        factory = MagicMock()
        factory.__enter__.return_value = session
        with patch('v14.repository_provider_access.requests.Session', return_value=factory):
            with private_request('GET', 'https://gitlab.com/api/v4/user', headers={'PRIVATE-TOKEN': 'opaque'}):
                self.assertIs(False, session.trust_env)
        session.request.assert_called_once()
        factory.__exit__.assert_called_once()

    def test_managed_environment_reapplies_provider_config_and_only_scoped_gateway_secret_refs(self):
        import tempfile
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'data').mkdir()
            config = root / 'data' / 'repository-providers.json'
            config.write_text(json.dumps(self.document()))
            inherited = {'GATEWAY_PROVIDER_CREDENTIAL_WORK': 'opaque-test-value', 'GATEWAY_HOST': '0.0.0.0',
                         'GATEWAY_REPOSITORY_PROVIDER_CONFIG': '/unselected/provider.json',
                         'GATEWAY_PROVIDER_CREDENTIAL_UNSELECTED': 'unused-test-value'}
            with patch.dict(os.environ, inherited):
                supervisor = environment(root, validate_desktop({}))
            with patch.dict(os.environ, supervisor, clear=True):
                engine = environment(root, validate_desktop({}))
            for result in (supervisor, engine):
                self.assertEqual(str(config.resolve()), result['GATEWAY_REPOSITORY_PROVIDER_CONFIG'])
                self.assertEqual('opaque-test-value', result['GATEWAY_PROVIDER_CREDENTIAL_WORK'])
                self.assertNotIn('GATEWAY_PROVIDER_CREDENTIAL_UNSELECTED', result)
                self.assertEqual('127.0.0.1', result['GATEWAY_HOST'])

    def test_invalid_managed_config_remains_selected_without_retaining_secret_override(self):
        import tempfile
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'data').mkdir()
            config = root / 'data' / 'repository-providers.json'
            config.write_text('{"broken": true}')
            with patch.dict(os.environ, {'GATEWAY_PROVIDER_CREDENTIAL_WORK': 'opaque'}):
                result = environment(root, validate_desktop({}))
            self.assertEqual(str(config.resolve()), result['GATEWAY_REPOSITORY_PROVIDER_CONFIG'])
            self.assertNotIn('GATEWAY_PROVIDER_CREDENTIAL_WORK', result)


if __name__ == '__main__':
    unittest.main()
