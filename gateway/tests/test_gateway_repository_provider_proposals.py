"""Draft provider proposals cross the retained dispatch fence and read-only recovery."""
from copy import deepcopy
from types import SimpleNamespace
import unittest
from urllib.parse import parse_qs, urlsplit
import uuid

from requests.exceptions import ConnectionError

import test_gateway_repository_provider_mutations as mutation_fixture
from v14.engineering import EngineeringStore
from v14.repository_provider_access import RepositoryProviderAccess, digest, validate_config, ProviderAccessError
from v14.repository_provider_mutations import RepositoryProviderMutations
from v14.repository_provider_proposals import description, title


class ProviderProposalTests(unittest.TestCase):
    tearDown = mutation_fixture.ProviderMutationTests.tearDown
    response = staticmethod(mutation_fixture.ProviderMutationTests.response)
    transport = mutation_fixture.ProviderMutationTests.transport
    branch_record = mutation_fixture.ProviderMutationTests.branch_record
    read = mutation_fixture.ProviderMutationTests.read
    write = mutation_fixture.ProviderMutationTests.write

    def setUp(self):
        mutation_fixture.ProviderMutationTests.setUp(self)
        self.base = 'b' * 40
        self.proposals = {'bitbucket': [], 'gitlab': []}
        self.proposal_hook = None
        self.repository_changed = False
        self.next_link = None
        self.reads_after_post = []
        for row in self.document['connections'].values():
            row.update(proposal_branch_prefix='gateway/', proposal_target_branches=['main'])
            self.branches[(row['provider'], 'gateway/feature')] = self.sha
            self.branches[(row['provider'], 'main')] = self.base
        self.access.request = self.proposal_read
        self.access.post = self.proposal_write

    @staticmethod
    def provider(url):
        return 'gitlab' if url.startswith('https://gitlab.com/') else 'bitbucket'

    def proposal_read(self, url, **options):
        provider = self.provider(url)
        if self.posts:
            self.reads_after_post.append(url)
        if '/user' == urlsplit(url).path[-5:] or '/branches/' in url:
            return self.read(url, **options)
        self.calls.append((url, options))
        suffix = '/merge_requests' if provider == 'gitlab' else '/pullrequests'
        parsed = urlsplit(url)
        if suffix not in parsed.path:
            return self.response({'id': 321, 'path_with_namespace': 'changed/repository' if self.repository_changed else 'org/sub/repo'}
                                 if provider == 'gitlab' else {'uuid': '{repository-one}', 'full_name':
                                 'changed/repository' if self.repository_changed else 'org/repo'})
        if parsed.path.endswith(suffix):
            self.assertEqual(['gateway/feature'], parse_qs(parsed.query).get('source_branch', ['gateway/feature']))
            rows = self.proposals[provider]
            return self.response(rows, headers={'X-Next-Page': self.next_link or ''}) if provider == 'gitlab' else self.response(
                {'values': rows, **({'next': self.next_link} if self.next_link else {})})
        identifier = int(parsed.path.rsplit('/', 1)[1])
        for row in self.proposals[provider]:
            if row.get('iid' if provider == 'gitlab' else 'id') == identifier:
                return self.response(row)
        return self.response({}, status=404)

    def proposal_value(self, provider, request, identifier=3):
        row = self.document['connections'][provider + '-work']
        common = {'draft': True, 'title': title(row, request), 'description': description(request)}
        if provider == 'gitlab':
            return dict(common, iid=identifier, state='opened', author={'id': 17}, sha=request['commit_sha'],
                        source_branch=request['branch'], target_branch=request['target_branch'],
                        source_project_id=321, target_project_id=321)
        def ref(branch, sha):
            return {'branch': {'name': branch}, 'commit': {'hash': sha},
                    'repository': {'uuid': '{repository-one}', 'full_name': 'org/repo'}}
        return dict(common, id=identifier, state='OPEN', author={'uuid': '{account-one}'},
                    source=ref(request['branch'], request['commit_sha']), destination=ref(request['target_branch'], request['base_sha']))

    def proposal_write(self, url, **options):
        retained = self.mutations.get('tailnet:owner', self.operation_id)
        self.assertEqual('DISPATCHED', retained['state'])
        self.assertTrue(retained['dispatched'])
        self.posts.append((url, options))
        provider = self.provider(url)
        row = self.proposal_value(provider, retained['request'], 3 + len(self.proposals[provider]))
        self.proposals[provider].append(row)
        if self.proposal_hook:
            self.proposal_hook(row)
        if self.lose_response:
            raise ConnectionError('lost response after remote proposal creation')
        return self.response(row, status=201)

    def proposal_request(self, connection='bitbucket-work', **fields):
        self.operation_id = fields.get('operation_id', str(uuid.uuid4()))
        request = dict(operation_id=self.operation_id, connection_revision=digest([connection, self.document['connections'][connection]]),
                       branch='gateway/feature', commit_sha=self.sha, target_branch='main', base_sha=self.base,
                       title='Review the provider change', description='Behavior and verification for review.')
        request.update(fields)
        return request

    def propose(self, connection='bitbucket-work', **fields):
        return self.client.post(self.path + '/' + connection + '/proposals', headers=self.headers,
                                json=self.proposal_request(connection, **fields))

    def reconcile(self, connection='bitbucket-work'):
        return mutation_fixture.ProviderMutationTests.reconcile(self, connection)

    def test_bitbucket_native_draft_is_retained_then_independently_read_back(self):
        response = self.propose()
        self.assertEqual(200, response.status_code, response.text)
        value = response.json()
        self.assertEqual('VERIFIED', value['state'], value)
        self.assertTrue(value['draft'])
        self.assertTrue(value['remote_state_verified'])
        self.assertEqual('DRAFT_PROPOSAL_ONLY', value['completion_scope'])
        self.assertEqual('https://bitbucket.org/org/repo/pull-requests/3', value['proposal_url'])
        url, options = self.posts[0]
        self.assertEqual('https://api.bitbucket.org/2.0/repositories/org/repo/pullrequests', url)
        self.assertTrue(options['json']['draft'])
        self.assertFalse(options['json']['close_source_branch'])
        self.assertEqual(self.sha, options['json']['source']['commit']['hash'])
        self.assertEqual(self.base, options['json']['destination']['commit']['hash'])
        self.assertIn(url + '/3', self.reads_after_post)
        self.assertNotIn('description', value)
        self.assertEqual('no-store', response.headers['cache-control'])

    def test_gitlab_uses_native_project_identity_and_draft_title(self):
        response = self.propose('gitlab-work')
        self.assertEqual('VERIFIED', response.json()['state'], response.text)
        self.assertEqual('https://gitlab.com/org/sub/repo/-/merge_requests/3', response.json()['proposal_url'])
        url, options = self.posts[0]
        self.assertEqual('https://gitlab.com/api/v4/projects/org%2Fsub%2Frepo/merge_requests', url)
        self.assertEqual('Draft: Review the provider change', options['json']['title'])
        self.assertFalse(options['json']['remove_source_branch'])
        self.assertEqual({'PRIVATE-TOKEN': self.environment['GITLAB_TEST_ACCESS']}, options['headers'])
        self.assertIn(url + '/3', self.reads_after_post)

    def test_host_must_grant_source_prefix_and_each_exact_target_branch(self):
        self.assertEqual(403, self.propose(branch='other/feature').status_code)
        self.assertEqual(403, self.propose(target_branch='release').status_code)
        self.document['connections']['bitbucket-work'].pop('proposal_branch_prefix')
        self.document['connections']['bitbucket-work'].pop('proposal_target_branches')
        self.assertEqual(403, self.propose().status_code)
        self.assertFalse(self.calls)
        self.assertFalse(self.posts)

    def test_lost_creation_response_reconciles_after_database_reopen_without_second_post(self):
        self.lose_response = True
        request = self.proposal_request()
        response = self.client.post(self.path + '/bitbucket-work/proposals', headers=self.headers, json=request)
        self.assertEqual('UNKNOWN', response.json()['state'], response.text)
        self.assertFalse(response.json()['acknowledged'])
        reopened_store = EngineeringStore(self.runtime, lambda: self.time)
        reopened_service = SimpleNamespace(store=reopened_store, authorized=self.service.authorized, stop=self.service.stop)
        reopened_access = RepositoryProviderAccess(reopened_service, config=lambda: deepcopy(self.document),
                                                  environment=self.environment, request=self.proposal_read, post=self.proposal_write)
        reopened = RepositoryProviderMutations(reopened_access)
        self.assertEqual('UNKNOWN', reopened.propose('tailnet:owner', 'bitbucket-work', request)['state'])
        restored = reopened.reconcile('tailnet:owner', 'bitbucket-work', self.operation_id,
                   {'request_id': str(uuid.uuid4()), 'connection_revision': request['connection_revision']})
        self.assertEqual('VERIFIED', restored['state'], restored)
        self.assertTrue(restored['remote_state_verified'])
        self.assertFalse(restored['acknowledged'])
        self.assertEqual(1, len(self.posts))

    def test_gitlab_lost_creation_response_uses_exact_marker_and_readback(self):
        self.lose_response = True
        self.assertEqual('UNKNOWN', self.propose('gitlab-work').json()['state'])
        result = self.reconcile('gitlab-work').json()
        self.assertEqual('VERIFIED', result['state'], result)
        self.assertEqual(1, len(self.posts))

    def test_repeated_operation_only_returns_historical_observation_and_changed_request_conflicts(self):
        operation_id = str(uuid.uuid4())
        self.assertEqual('VERIFIED', self.propose(operation_id=operation_id).json()['state'])
        count = len(self.calls)
        cached = self.propose(operation_id=operation_id).json()
        self.assertEqual('VERIFIED', cached['state'])
        self.assertFalse(cached['remote_state_verified'])
        self.assertFalse(cached['replay_permitted'])
        self.assertEqual(count, len(self.calls))
        self.assertEqual(409, self.propose(operation_id=operation_id, title='Different intent').status_code)
        self.assertEqual(1, len(self.posts))

    def test_wrong_draft_author_repository_or_source_cannot_be_verified(self):
        changes = [lambda row: row.update(draft=False), lambda row: row.update(author={'uuid': '{another-user}'}),
                   lambda row: row['source']['commit'].update(hash='e' * 40),
                   lambda row: row['destination']['repository'].update(uuid='{another-repository}')]
        for hook in changes:
            with self.subTest(hook=hook):
                self.proposal_hook = hook
                response = self.propose()
                self.assertEqual('UNKNOWN', response.json()['state'], response.text)
                self.assertFalse(response.json()['remote_state_verified'])

    def test_changed_source_or_target_blocks_dispatch_and_invalidates_existing_verification(self):
        self.branches[('bitbucket', 'main')] = 'e' * 40
        response = self.propose()
        self.assertEqual('BLOCKED', response.json()['state'], response.text)
        self.assertFalse(self.posts)
        self.branches[('bitbucket', 'main')] = self.base
        self.assertEqual('VERIFIED', self.propose().json()['state'])
        self.branches[('bitbucket', 'gateway/feature')] = 'e' * 40
        reconciled = self.reconcile().json()
        self.assertEqual('UNKNOWN', reconciled['state'], reconciled)
        self.assertEqual('PROVIDER_PROPOSAL_REFS_CHANGED', reconciled['error_code'])
        self.assertFalse(reconciled['remote_state_verified'])
        self.assertEqual(1, len(self.posts))

    def test_changed_repository_after_creation_cannot_satisfy_original_binding(self):
        self.proposal_hook = lambda _: setattr(self, 'repository_changed', True)
        value = self.propose().json()
        self.assertEqual('UNKNOWN', value['state'], value)
        self.assertTrue(value['acknowledged'])
        self.assertEqual('PROVIDER_REPOSITORY_CHANGED', value['error_code'])

    def test_recovery_requires_one_exact_marker_and_never_selects_an_ambiguous_proposal(self):
        self.lose_response = True
        self.propose()
        duplicate = deepcopy(self.proposals['bitbucket'][0])
        duplicate['id'] = 4
        self.proposals['bitbucket'].append(duplicate)
        result = self.reconcile().json()
        self.assertEqual('UNKNOWN', result['state'], result)
        self.assertEqual('PROVIDER_PROPOSAL_AMBIGUOUS', result['error_code'])
        self.assertEqual(1, len(self.posts))

    def test_foreign_pagination_link_is_not_followed_with_private_credentials(self):
        self.next_link = 'https://foreign.example/pullrequests?page=2'
        result = self.propose().json()
        self.assertEqual('BLOCKED', result['state'], result)
        self.assertEqual('PROVIDER_PROPOSAL_INVENTORY_CHANGED', result['error_code'])
        self.assertFalse(self.posts)
        self.assertTrue(all('foreign.example' not in url for url, _ in self.calls))

    def test_selected_credential_in_generated_proposal_is_rejected_before_post(self):
        result = self.propose(description=self.environment['BITBUCKET_TEST_ACCESS']).json()
        self.assertEqual('BLOCKED', result['state'], result)
        self.assertEqual('PROVIDER_GENERATED_CREDENTIAL', result['error_code'])
        self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], str(result))
        self.assertFalse(self.posts)

    def test_proposal_grant_shape_is_validated_before_any_provider_activity(self):
        for values in ({'proposal_target_branches': None}, {'proposal_target_branches': [None]},
                       {'proposal_target_branches': ['main', 'main']}, {'proposal_branch_prefix': None}):
            document = deepcopy(self.document)
            document['connections']['bitbucket-work'].update(values)
            with self.subTest(values=values), self.assertRaises(ProviderAccessError):
                validate_config(document)
        catalog = self.client.get(self.path, headers=self.headers).json()['connections']
        self.assertTrue(all('open_draft_proposal' in row['actions'] and row['proposal_target_branches'] == ['main'] for row in catalog))


if __name__ == '__main__':
    unittest.main()
