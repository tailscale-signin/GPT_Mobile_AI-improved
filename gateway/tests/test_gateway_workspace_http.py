import base64
import hashlib
import unittest
from threading import Event
from unittest.mock import Mock

import test_gateway_v14_engineering_http as http_fixtures
from v14.engineering_backend import blob_sha


class WorkspaceHTTPTests(unittest.TestCase):
    setUp = http_fixtures.EngineeringHTTPTests.setUp
    tearDown = http_fixtures.EngineeringHTTPTests.tearDown

    def workspace(self):
        created = self.client.post('/gateway/engineering/jobs', json=self.request, headers=self.headers)
        self.assertEqual(202, created.status_code, created.text)
        job, lease, _ = self.store.claim(created.json()['id'])
        self.content = 'answer = 42\n'
        job['data'].update(head_sha='a' * 40, tree={'file': {'sha': blob_sha(self.content), 'mode': '100644'}}, files={}, plan={})
        self.store.complete(job, lease, 'IMPLEMENT', {})
        self.backend.stopping = Event()
        self.backend.cancelled = lambda job_id: False
        self.backend.root = lambda job: '/repos/owner/repo'
        self.backend.identity = Mock(return_value={'id': 73, 'login': 'fixture-owner'})
        self.backend.api = Mock(side_effect=lambda path, **kwargs: {
            'permissions': {'pull': True}} if path == '/repos/owner/repo' else {
            'encoding': 'base64', 'size': len(self.content), 'content': base64.b64encode(self.content.encode()).decode()})
        self.job = self.store.get(job['id'])
        return '/gateway/engineering/jobs/' + job['id'] + '/workspace'

    def payload(self):
        return {'command_id': 'workspace-http-1', 'head_sha': 'a' * 40, 'revision': self.job['revision'],
                'action': 'review_draft', 'arguments': {'draft_id': 'private-note', 'body': 'Exact source review'}}

    def test_workspace_trace_joins_only_owned_github_and_model_observations(self):
        from v14 import engineering_trace as trace
        path = self.workspace()
        def record(db):
            for index in range(2):
                trace.github(db, self.job, dict(source='github_api', job_id=self.job['id'],
                    revision=self.job['revision'], physical_request_id='ghr_' + str(index) * 32,
                    success=True, body='private-body'), 'private-receipt')
            for role, state, value in [('planner', 'COMPLETED', 'a'), ('coding agent', 'DISPATCHED', 'b')]:
                trace.model(db, self.job, dict(model_call_id='call_' + value * 32,
                    attempt_id='attempt_' + value * 32, role=role, state=state, prompt='private-prompt'))
        self.store.tx(record)
        trace.github_intent(self.store, self.job, 'ghr_' + 'f' * 32, 'READ')
        board = self.client.get(path, headers=self.headers).json()
        summary = board['performance_history']
        linked = summary['correlation']
        expected = hashlib.sha256((self.job['id'] + '\n' + self.request['request_id']).encode()).hexdigest()
        self.assertEqual(expected, linked['task_sha256'])
        self.assertEqual(board['revision'], linked['revision'])
        self.assertFalse(linked['completion_authority'])
        github, planner, model = linked['latest']
        self.assertEqual(['GITHUB', 'PLANNING', 'INFERENCE'], [row['kind'] for row in linked['latest']])
        self.assertEqual('ghr_' + '1' * 32, github['request'])
        self.assertEqual('call_' + 'a' * 32, planner['call'])
        self.assertEqual('attempt_' + 'b' * 32, model['attempt'])
        self.assertEqual('DISPATCHED', model['outcome'])
        self.assertEqual(1, summary['github_unresolved_intents'])
        self.assertEqual(1, summary['model_unresolved'])
        self.assertNotIn('private-', str(linked))
        self.assertNotIn('request_id', linked)
        self.assertIsNone(trace.history(self.store, 'another-user', self.job['id'], summary_only=True))

    def test_authenticated_board_source_and_queue_are_reachable_in_both_routes(self):
        path = self.workspace()
        for prefix in ('', '/v1'):
            board = self.client.get(prefix + path, headers=self.headers)
            self.assertEqual(200, board.status_code, board.text)
            self.assertEqual(self.job['id'], board.json()['job_id'])
            self.assertIsInstance(board.json()['agents'], list)
            self.assertEqual('GATEWAY', board.json()['execution_owner'])
        header = dict(self.headers, **{'X-Gateway-User-Action': 'workspace-command'})
        saved = self.client.post(path, headers=header, json=self.payload())
        self.assertEqual(200, saved.status_code, saved.text)
        self.assertEqual('COMPLETED', saved.json()['status'])
        observed = self.client.get(path + '/commands/workspace-http-1', headers=self.headers)
        self.assertEqual('COMPLETED', observed.json()['status'])
        self.assertEqual('Exact source review', observed.json()['result']['body'])
        tree = self.client.get(path + '/tree', headers=self.headers, params={'head_sha': 'a' * 40}).json()
        source = self.client.get(path + '/source', headers=self.headers,
                                 params={'head_sha': 'a' * 40, 'path': 'file'}).json()
        self.assertEqual(tree['paths'][0]['blob_sha'], source['blob_sha'])
        self.assertEqual(self.content, source['content'])

    def test_conditional_pages_require_the_exact_rendered_result(self):
        path = self.workspace()
        suffix = '?head_sha=' + 'a' * 40
        tree = path + '/tree' + suffix
        source = path + '/source' + suffix + '&path=file'
        for url in (tree, source):
            result = self.client.get(url, headers=self.headers)
            self.assertEqual(200, result.status_code)
            tag = '"' + hashlib.sha256(result.content).hexdigest() + '"'
            self.assertEqual(tag, result.headers['etag'])
            self.assertIn('no-store', result.headers['cache-control'])
            conditional = dict(self.headers, **{'If-None-Match': tag})
            same = self.client.get('/v1' + url, headers=conditional)
            self.assertEqual(304, same.status_code)
            self.assertEqual(b'', same.content)
            self.assertEqual(tag, same.headers['etag'])
            self.assertIn('no-store', same.headers['cache-control'])
            for invalid in ('*', 'W/' + tag, tag + ', ' + tag):
                prior = dict(self.headers, **{'If-None-Match': invalid})
                self.assertEqual(result.content, self.client.get(url, headers=prior).content)
        changed = self.client.get(tree, headers=conditional)
        self.assertEqual(200, changed.status_code)
        self.assertNotEqual(tag, changed.headers['etag'])

    def test_conditional_reads_still_check_principal_revision_and_repository_access(self):
        url = self.workspace() + '/source?head_sha=' + 'a' * 40 + '&path=file'
        prior = self.client.get(url, headers=self.headers)
        conditional = dict(self.headers, **{'If-None-Match': prior.headers['etag']})
        other = dict(conditional, **{'Tailscale-User-Login': 'other@example.test'})
        self.assertEqual(403, self.client.get(url, headers=other).status_code)
        wrong = self.client.get(url.replace('a' * 40, 'b' * 40), headers=conditional)
        self.assertIn(wrong.status_code, (400, 409))
        self.backend.api.side_effect = None
        self.backend.api.return_value = {'permissions': {'pull': False}}
        denied = self.client.get(url, headers=conditional)
        self.assertEqual(403, denied.status_code)
        self.assertNotIn('etag', denied.headers)

    def test_missing_action_marker_foreign_principal_and_stale_source_do_not_write(self):
        path = self.workspace()
        self.assertEqual(403, self.client.post(path, headers=self.headers, json=self.payload()).status_code)
        foreign = {'Tailscale-User-Login': 'other@example.test', 'X-Gateway-User-Action': 'workspace-command'}
        self.assertEqual(403, self.client.post(path, headers=foreign, json=self.payload()).status_code)
        self.assertEqual(403, self.client.get(path, headers=foreign).status_code)
        header = dict(self.headers, **{'X-Gateway-User-Action': 'workspace-command'})
        self.assertEqual(409, self.client.post(path, headers=header, json=dict(self.payload(), head_sha='b' * 40)).status_code)
        self.assertEqual([], self.service.workspace_commands.list(self.job))
        absent = self.client.get(path + '/commands/workspace-http-1', headers=self.headers).json()
        self.assertEqual('NOT_FOUND', absent['status'])
        self.assertTrue(absent['confirmed_absent'])

    def test_repository_revocation_blocks_saved_source_and_draft_readback(self):
        path = self.workspace()
        self.backend.api.return_value = {'permissions': {'pull': False}}
        self.backend.api.side_effect = None
        for suffix in ('', '/tree?head_sha=' + 'a' * 40, '/source?head_sha=' + 'a' * 40 + '&path=file', '/commands/workspace-http-1'):
            self.assertEqual(403, self.client.get(path + suffix, headers=self.headers).status_code)


if __name__ == '__main__':
    unittest.main()
