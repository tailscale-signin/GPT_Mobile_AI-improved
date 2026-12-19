"""Verify parent-scoped inspection through the real workspace and artifact store."""
import copy
import unittest
from unittest.mock import Mock, patch

import requests

import test_gateway_github_surface as fixtures
from v14.engineering_backend import is_graphql_read
from v14.engineering_workspace import act
from v14.execution_binding import canonical, ExecutionBindingError


class WorkspaceChildrenTests(unittest.TestCase):
    setUp = fixtures.GitHubSurfaceTests.setUp
    request = fixtures.GitHubSurfaceTests.request
    execute = fixtures.GitHubSurfaceTests.execute
    graph = staticmethod(fixtures.GitHubSurfaceTests.graph)
    reopen = fixtures.GitHubSurfaceTests.reopen

    def child(self, operation, **options):
        return act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40, capture_id='child',
            operation=operation, parent_capture_id='capture', **options))

    def nested(self, parent, items, *, discussion=None, repo='repo-node', **options):
        document = self.graph(items, **options)
        source = {'repository': {'id': repo, 'nameWithOwner': 'owner/repo'}}
        if discussion:
            source = {'discussion': dict(source, number=discussion)}
        document['data']['parent'] = dict(source, id=parent, collection=document['data']['repository'].pop('collection'))
        return fixtures.response(document)

    def test_pull_request_items_reject_other_parent_and_bind_the_project(self):
        item = {'id': 'I-1', 'type': 'PULL_REQUEST', 'project': {'id': 'P-1', 'number': 7, 'title': 'Example'}}
        self.documents = [fixtures.response(self.graph([item], parent=5)), fixtures.response(self.graph([item], parent=6))]
        with self.assertRaises(ValueError):
            self.execute('pull_request_project_items', pull_request_number=6)
        result = self.execute('pull_request_project_items', pull_request_number=6)
        self.assertEqual('P-1', result['items'][0]['project']['id'])
        request = self.calls[-1][2]['json']
        self.assertIn('pullRequest(number:$number)', request['query'])
        self.assertTrue(is_graphql_read('/graphql', 'POST', request))
        self.assertEqual(6, request['variables']['number'])

    def test_milestone_membership_requires_exact_milestone_and_distinguishes_pull_requests(self):
        issue = dict(id=3, number=1, title='Issue', milestone={'id': 89, 'number': 6}, state='closed')
        self.documents = [fixtures.response([dict(issue, milestone={'number': 5})]),
                          fixtures.response([issue, dict(issue, id=4, number=2, pull_request={'url': 'private detail'})])]
        with self.assertRaises(ValueError):
            self.execute('milestone_issues', milestone_number=6)
        result = self.execute('milestone_issues', milestone_number=6)
        self.assertEqual(['ISSUE', 'PULL_REQUEST'], [row['kind'] for row in result['items']])
        self.assertNotIn('private detail', str(result))
        self.assertIn('milestone=6&state=all', self.calls[-1][1])

    def test_dependency_directions_remain_separate_from_milestone_membership(self):
        for name in ('blocking', 'blocked_by'):
            self.documents = [fixtures.response([dict(id=3, number=1, title='Issue', state='closed')])]
            result = act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40, capture_id=name,
                operation='issue_' + name, issue_number=7))
            self.assertEqual(1, result['items'][0]['number'])
            self.assertIn('/issues/7/dependencies/' + name, self.calls[-1][1])

    def test_replies_reject_wrong_discussion_or_parent_and_resume_from_an_observed_comment(self):
        comment = {'id': 'C-1', 'bodyText': 'parent'}
        reply = {'id': 'R-1', 'replyTo': {'id': 'C-1'}, 'bodyText': 'response', 'author': {'login': 'fixture'}}
        self.documents = [fixtures.response(self.graph([comment], parent=8)),
                          self.nested('C-1', [reply], discussion=9),
                          self.nested('C-1', [dict(reply, replyTo={'id': 'other'})], discussion=8),
                          self.nested('C-1', [reply], discussion=8)]
        self.execute('discussion_comments', discussion_number=8)
        self.reopen()
        for _ in range(2):
            with self.assertRaises(ValueError):
                self.child('discussion_replies', comment_id='C-1')
            self.assertNotIn('child', self.job['data']['workspace_github_captures'])
        result = self.child('discussion_replies', comment_id='C-1')
        self.assertEqual('fixture', result['items'][0]['author']['login'])
        self.assertEqual('C-1', self.calls[-1][2]['json']['variables']['node'])
        self.assertNotIn('C-1', self.calls[-1][2]['json']['query'])

    def test_package_versions_reject_unobserved_node_and_cross_repository_then_page(self):
        package = {'id': 'PK-1', 'name': 'dist', 'repository': {'nameWithOwner': 'owner/repo'}}
        version = {'id': 'V-1', 'version': '1', 'preRelease': False, 'package': {'id': 'PK-1'}}
        self.documents = [fixtures.response(self.graph([package])),
                          self.nested('PK-1', [version], repo='other'),
                          self.nested('PK-1', [version], total=2, after='next'),
                          self.nested('PK-1', [dict(version, id='V-2', version='2')], total=2)]
        self.execute('packages')
        with self.assertRaises(ValueError):
            self.child('package_versions', package_id='unknown')
        self.assertEqual(3, len(self.documents))
        with self.assertRaises(ValueError):
            self.child('package_versions', package_id='PK-1')
        first = self.child('package_versions', package_id='PK-1')
        self.reopen()
        final = self.child('package_versions', package_id='PK-1', cursor=first['next_cursor'])
        self.assertEqual(2, final['record_count'])
        self.assertEqual('2', final['items'][0]['version'])
        self.assertTrue(final['pagination_complete'])
        request = self.calls[-1][2]['json']
        self.assertTrue(is_graphql_read('/graphql', 'POST', request))
        self.assertEqual('next', request['variables']['after'])

    def test_parent_page_requires_same_credentials_and_observed_page_cursor(self):
        self.documents = [fixtures.response(self.graph([{'id': 'C-1'}], parent=8))]
        self.execute('discussion_comments', discussion_number=8)
        with self.assertRaises(ValueError):
            self.child('discussion_replies', comment_id='C-1', parent_page_cursor='f' * 64)
        self.backend.token.return_value = 'changed-fixture'
        with self.assertRaises(PermissionError):
            self.child('discussion_replies', comment_id='C-1')
        self.assertEqual(1, sum(url.endswith('/graphql') for _, url, _ in self.calls))

    def test_cached_child_pages_recheck_parent_identity_without_refetching_the_collection(self):
        self.documents = [fixtures.response(self.graph([{'id': 'PK-1', 'repository': {'nameWithOwner': 'owner/repo'}}])),
                          self.nested('PK-1', [{'id': 'V-1', 'version': '1', 'package': {'id': 'PK-1'}}])]
        self.execute('packages')
        first = self.child('package_versions', package_id='PK-1')
        self.reopen()
        self.documents = [self.nested('PK-1', []), self.nested('PK-1', [], repo='transferred-repository')]
        cached = self.child('package_versions', package_id='PK-1')
        self.assertTrue(cached['retained_page'])
        self.assertEqual(first['result_ref'], cached['result_ref'])
        query = self.calls[-1][2]['json']
        self.assertNotIn('versions(', query['query'])
        self.assertEqual({'owner': 'owner', 'repo': 'repo', 'node': 'PK-1'}, query['variables'])
        with self.assertRaisesRegex(ValueError, 'another repository'):
            self.child('package_versions', package_id='PK-1')

    def test_cached_replies_require_current_discussion_visibility_and_original_parent_capture(self):
        reply = {'id': 'R-1', 'replyTo': {'id': 'C-1'}, 'bodyText': 'Saved reply'}
        self.documents = [fixtures.response(self.graph([{'id': 'C-1'}], parent=8)),
                          self.nested('C-1', [reply], discussion=8)]
        self.execute('discussion_comments', discussion_number=8)
        first = self.child('discussion_replies', comment_id='C-1')
        self.assertEqual('C-1', first['items'][0]['replyTo']['id'])
        self.documents = [self.nested('C-1', [], discussion=9), fixtures.response({'message': 'PRIVATE_DENIAL'}, status=403)]
        with self.assertRaisesRegex(ValueError, 'another discussion'):
            self.child('discussion_replies', comment_id='C-1')
        with self.assertRaises(requests.HTTPError):
            self.child('discussion_replies', comment_id='C-1')
        self.assertNotIn('PRIVATE_DENIAL', canonical(self.receipts))
        self.job['data']['workspace_github_captures'].pop('capture')
        graph_calls = sum(url.endswith('/graphql') for _, url, _ in self.calls)
        with self.assertRaises(PermissionError):
            self.child('discussion_replies', comment_id='C-1')
        self.assertEqual(graph_calls, sum(url.endswith('/graphql') for _, url, _ in self.calls))

    def test_package_version_records_must_belong_to_the_observed_package(self):
        self.documents = [fixtures.response(self.graph([{'id': 'PK-1', 'repository': {'nameWithOwner': 'owner/repo'}}])),
                          self.nested('PK-1', [{'id': 'V-1', 'version': '1', 'package': {'id': 'other-package'}}]),
                          self.nested('PK-1', [{'id': 'V-1', 'version': '1'}]),
                          self.nested('PK-1', [{'id': 'V-1', 'version': '1', 'package': {'id': 'PK-1'},
                                               'readme': 'PRIVATE_OMITTED_VALUE'}])]
        self.execute('packages')
        for _ in range(2):
            with self.assertRaisesRegex(ValueError, 'another package'):
                self.child('package_versions', package_id='PK-1')
            self.assertNotIn('child', self.job['data']['workspace_github_captures'])
        result = self.child('package_versions', package_id='PK-1')
        self.assertEqual('PK-1', result['items'][0]['package']['id'])
        retained = self.backend.private_artifacts.json_value(self.job, result['result_ref'])
        for value in (result, retained, self.receipts):
            self.assertNotIn('PRIVATE_OMITTED_VALUE', canonical(value))

    def test_parent_page_readback_fences_retired_owner_and_changed_credentials_before_node_query(self):
        self.documents = [fixtures.response(self.graph([{'id': 'C-1'}], parent=8))]
        self.execute('discussion_comments', discussion_number=8)
        artifacts = self.backend.private_artifacts
        original = artifacts.json_value
        graph_calls = sum(url.endswith('/graphql') for _, url, _ in self.calls)
        def retire(job, reference):
            value = original(job, reference)
            self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET lease=? WHERE id=?', ('retired', job['id'])))
            return value
        with patch.object(artifacts, 'json_value', side_effect=retire), self.assertRaises(ExecutionBindingError):
            self.child('discussion_replies', comment_id='C-1')
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET lease=? WHERE id=?', ('lease', self.job['id'])))
        def rotate(job, reference):
            value = original(job, reference)
            self.backend.token.return_value = 'rotated-during-parent-read'
            return value
        with patch.object(artifacts, 'json_value', side_effect=rotate), self.assertRaises(PermissionError):
            self.child('discussion_replies', comment_id='C-1')
        self.assertEqual(graph_calls, sum(url.endswith('/graphql') for _, url, _ in self.calls))

    def test_second_parent_page_and_interrupted_child_continuation_keep_exact_cursor_ownership(self):
        self.documents = [fixtures.response(self.graph([{'id': 'C-1'}], parent=8, total=2, after='parent-cursor')),
                          fixtures.response(self.graph([{'id': 'C-2'}], parent=8, total=2))]
        first_parent = self.execute('discussion_comments', discussion_number=8)
        self.execute('discussion_comments', discussion_number=8, cursor=first_parent['next_cursor'])
        reply = {'id': 'R-1', 'replyTo': {'id': 'C-2'}}
        self.documents = [self.nested('C-2', [reply], discussion=8, total=2, after='child-cursor'),
                          requests.ConnectionError('interrupted'),
                          self.nested('C-2', [dict(reply, id='R-2')], discussion=8, total=2)]
        arguments = dict(comment_id='C-2', parent_page_cursor=first_parent['next_cursor'])
        first_child = self.child('discussion_replies', **arguments)
        original = copy.deepcopy(self.job['data']['workspace_github_captures'])
        with self.assertRaises(requests.ConnectionError):
            self.child('discussion_replies', cursor=first_child['next_cursor'], **arguments)
        self.assertEqual(original, self.job['data']['workspace_github_captures'])
        with self.assertRaises(PermissionError):
            self.child('discussion_replies', cursor=first_child['next_cursor'], comment_id='C-2')
        self.reopen()
        final = self.child('discussion_replies', cursor=first_child['next_cursor'], **arguments)
        self.assertEqual('child-cursor', self.calls[-1][2]['json']['variables']['after'])
        self.assertEqual(2, final['record_count'])
        self.assertTrue(final['pagination_complete'])

    def test_workflow_negotiates_pinned_version_and_routes_issue_steps_without_inference(self):
        self.metadata['has_issues'] = True
        self.documents = [fixtures.response(['2022-11-28', '2026-03-10']),
                          fixtures.response([dict(id=1, number=1)]), fixtures.response([]),
                          fixtures.response(self.graph([], parent=8))]
        result = self.execute('workflow', workflow='issue_review', issue_number=8)
        self.assertTrue(result['pagination_complete'])
        self.assertFalse(result['completion_authority'])
        self.assertEqual(['REST', 'REST', 'GRAPHQL'], [row['transport'] for row in result['steps']])
        self.assertEqual(3, result['pages_fetched'])
        self.assertEqual('https://api.github.com/versions', self.calls[0][1])
        self.assertIn('issues/8/dependencies/blocked_by', self.calls[3][1])
        self.assertIn('issues/8/dependencies/blocking', self.calls[5][1])
        self.assertIn('issue(number:$number)', self.calls[-1][2]['json']['query'])
        for method, url, options in self.calls:
            self.assertEqual(result['rest_version'], options['headers']['X-GitHub-Api-Version'])
            if method != 'GET':
                self.assertTrue(is_graphql_read('/graphql', method, options['json']))

    def test_workflow_and_each_retained_step_use_the_original_job_credential_owner(self):
        self.backend.job_token = Mock(return_value='synthetic-selected-credential')
        self.backend.transport_token = Mock(return_value='synthetic-selected-credential')
        self.backend.token = Mock(side_effect=AssertionError('Unscoped credential accessor must not run'))
        self.metadata['has_issues'] = True
        self.documents = [fixtures.response(['2022-11-28', '2026-03-10']),
                          fixtures.response([dict(id=1, number=1)]), fixtures.response([]),
                          fixtures.response(self.graph([], parent=8))]
        result = self.execute('workflow', workflow='issue_review', issue_number=8)
        self.assertTrue(result['pagination_complete'])
        self.assertTrue(self.backend.job_token.call_count > 3)
        self.assertTrue(all(call.args[0] is self.job for call in self.backend.job_token.call_args_list))
        self.backend.token.assert_not_called()

    def test_workflow_rejects_missing_versions_disabled_features_and_injected_steps(self):
        with self.assertRaises(ValueError):
            self.execute('workflow', workflow='delivery_inventory', steps=['other'])
        self.assertEqual([], self.calls)
        for versions in [None, ['2026-03-10'], ['2022-11-28', True]]:
            self.documents = [fixtures.response(versions)]
            with self.assertRaises(ValueError):
                self.execute('workflow', workflow='delivery_inventory')
        self.metadata['has_discussions'] = False
        self.documents = [fixtures.response(['2022-11-28'])]
        with self.assertRaises(ValueError):
            self.execute('workflow', workflow='discussion_review', discussion_number=9)
        self.assertNotIn('workspace_github_captures', self.job['data'])
        self.assertFalse(any(url.endswith('/graphql') for _, url, _ in self.calls))

    def test_workflow_continues_after_budget_at_exact_page_then_replays_zero_data_pages(self):
        self.metadata['has_issues'] = True
        self.documents = [fixtures.response(['2022-11-28'])]
        for number in range(1, 5):
            link = '<https://api.github.com/repositories/7/milestones?state=all&per_page=50&page=' + str(number + 1) + '>; rel="next"'
            self.documents.append(fixtures.response([dict(id=number, number=number)], headers={'Link': link}))
        first = self.execute('workflow', workflow='milestone_review', milestone_number=3)
        self.assertFalse(first['pagination_complete'])
        self.assertEqual(4, first['pages_fetched'])
        self.assertEqual([4, 0], [item['pages'] for item in first['steps']])
        self.reopen()
        self.documents = [fixtures.response(['2022-11-28']), fixtures.response([dict(id=5, number=5)]),
                          fixtures.response([dict(id=33, number=21, milestone={'number': 3})])]
        final = self.execute('workflow', workflow='milestone_review', milestone_number=3)
        self.assertTrue(final['pagination_complete'])
        self.assertEqual([5, 1], [item['records'] for item in final['steps']])
        self.assertIn('page=5', self.calls[-3][1])
        self.reopen()
        self.documents = [fixtures.response(['2022-11-28'])]
        replay = self.execute('workflow', workflow='milestone_review', milestone_number=3)
        self.assertEqual(0, replay['pages_fetched'])
        self.assertEqual(final['steps'], replay['steps'])

    def test_workflow_does_not_resume_under_a_different_authority_or_target(self):
        self.documents = [fixtures.response(['2022-11-28']), fixtures.response(self.graph([])),
                          fixtures.response(self.graph([], parent=2))]
        self.execute('workflow', workflow='pull_request_review', pull_request_number=2)
        self.reopen()
        self.documents = [fixtures.response(['2022-11-28'])]
        with self.assertRaises(PermissionError):
            self.execute('workflow', workflow='pull_request_review', pull_request_number=4)
        self.metadata['id'] = 99
        self.documents = [fixtures.response(['2022-11-28'])]
        with self.assertRaises(PermissionError):
            self.execute('workflow', workflow='pull_request_review', pull_request_number=2)
