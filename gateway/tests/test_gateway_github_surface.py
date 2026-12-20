import copy
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import EngineeringStore
from v14.engineering_artifacts import EngineeringArtifacts
from v14.engineering_backend import GitHubEngineeringBackend, is_graphql_read
from v14.engineering_workspace import act
from v14.execution_binding import canonical
from v14.github_api_governor import GitHubApiGovernor
from v14 import workspace_github_surface as surface


def response(document, *, status=200, headers=None):
    value = requests.Response()
    value.status_code = status
    value.headers.update(headers or {})
    value._content = json.dumps(document).encode()
    value._content_consumed = True
    value.url = 'https://api.github.com/fixture'
    return value


class GitHubSurfaceTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.path = Path(temporary.name) / 'jobs.db'
        self.runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(self.path))
        self.store = EngineeringStore(self.runtime)
        self.job = {'id': 'surface-job', 'principal': 'owner', 'revision': 2, 'state': 'IMPLEMENT',
            '_execution_lease': 'lease', '_owner_epoch': 3, 'deadline': time.time() + 60,
            'request': {'repository': 'owner/repo', 'branch': 'work', 'scope': 'investigate',
                        'execution_binding_id': 'selected'},
            'data': {'head_sha': 'a' * 40, 'actor_id': 12, 'files': {}, 'plan': {}, 'tree': {},
                     'permission_revision': 5, 'admission': {'policy_sha256': 'policy'}}}
        def seed(db):
            db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)',
                (self.job['id'], 'owner', 'request', 'digest', 'IMPLEMENT', 2, 0, 'lease', canonical(self.job)))
            db.execute('INSERT INTO engineering_owner_epochs VALUES(?,?)', (self.job['id'], 3))
        self.store.tx(seed)
        self.backend = GitHubEngineeringBackend(self.runtime)
        self.backend.token = Mock(return_value='synthetic-selected-credential')
        self.backend.github_governor = GitHubApiGovernor()
        self.backend.private_artifacts = EngineeringArtifacts(self.store)
        self.receipts = []
        self.backend.record_evidence = lambda job, row: self.receipts.append(row)
        self.metadata = {'id': 7, 'full_name': 'owner/repo', 'node_id': 'repo-node'}
        self.identity = {'id': 12}
        self.documents = []
        self.calls = []
        self.get_patch = patch('requests.get', side_effect=lambda *args, **kwargs: response(self.identity))
        self.request_patch = patch('requests.request', side_effect=self.request)
        self.get_patch.start()
        self.request_patch.start()
        self.addCleanup(self.get_patch.stop)
        self.addCleanup(self.request_patch.stop)

    def request(self, method, url, **kwargs):
        self.calls.append((method, url, kwargs))
        if url == 'https://api.github.com/repos/owner/repo':
            return response(self.metadata)
        value = self.documents.pop(0)
        if isinstance(value, BaseException):
            raise value
        return value

    def execute(self, operation='environments', **kwargs):
        return act(self.backend, self.job, dict(action='github_surface', head_sha=self.job['data']['head_sha'],
            operation=operation, capture_id='capture', **kwargs))

    def reopen(self):
        self.store = EngineeringStore(self.runtime)
        self.backend.private_artifacts = EngineeringArtifacts(self.store)
        self.job = self.store.tx(lambda db: json.loads(db.execute(
            'SELECT data FROM engineering_jobs WHERE id=?', ('surface-job',)).fetchone()[0]))

    def test_native_dispatch_advertises_named_reads_without_any_http(self):
        result = act(self.backend, self.job, {'action': 'github_surface', 'head_sha': 'a' * 40, 'operation': 'capabilities'})
        self.assertEqual('READ_ONLY', result['mode'])
        self.assertIn('webhook_deliveries', [row['operation'] for row in result['operations']])
        self.assertEqual([], self.calls)
        from v14.workspace_discovery import tools, instruction
        self.assertIn('github_surface', tools(self.job)['actions'])
        self.assertIn('exact next_cursor', instruction(self.job))

    def test_enterprise_capture_continues_only_its_bound_api_root(self):
        from v14.github_origins import GitHubOrigins
        origins = GitHubOrigins.from_endpoint('git.example.test:8443')
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_HOST': origins.host}):
            backend = GitHubEngineeringBackend(self.runtime)
        backend.token = Mock(return_value='synthetic-selected-credential')
        backend.github_governor = self.backend.github_governor
        backend.private_artifacts = self.backend.private_artifacts
        backend.record_evidence = self.backend.record_evidence
        self.backend = backend
        self.job['request']['github_host'] = origins.host
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?',
            (canonical(self.job), self.job['id'])))
        link = '<' + origins.rest + '/repositories/7/milestones?state=all&per_page=50&page=2>; rel="next"'
        pages = [response([{'id': 1, 'number': 1, 'title': 'First'}], headers={'Link': link}),
                 response([{'id': 2, 'number': 2, 'title': 'Second'}])]
        urls = []
        def read(method, url, **options):
            urls.append(url)
            return response(self.metadata) if url == origins.rest + '/repos/owner/repo' else pages.pop(0)
        with patch('requests.request', side_effect=read):
            first = self.execute('milestones', state='all')
            last = self.execute('milestones', state='all', cursor=first['next_cursor'])
        self.assertFalse(first['pagination_complete'])
        self.assertTrue(last['pagination_complete'])
        self.assertEqual(2, last['record_count'])
        self.assertTrue(all(url.startswith(origins.rest + '/') for url in urls))
        self.assertTrue(urls[-1].endswith('/repos/owner/repo/milestones?state=all&per_page=50&page=2'))
        self.assertTrue(all(row['github_host'] == origins.host for row in self.receipts if row['source'] == 'github_api'))

    def test_environment_and_deployment_reads_preserve_observed_protection_and_status(self):
        self.documents = [response({'total_count': 1, 'environments': [
            {'id': 2, 'name': 'production', 'protection_rules': [{'id': 3, 'type': 'required_reviewers',
              'prevent_self_review': True, 'reviewers': [{'private': 'ignored'}]}],
             'deployment_branch_policy': {'protected_branches': True, 'custom_branch_policies': False}}]})]
        result = self.execute()
        self.assertTrue(result['pagination_complete'])
        self.assertEqual(1, result['record_count'])
        self.assertTrue(result['items'][0]['protection_rules'][0]['prevent_self_review'])
        self.assertNotIn('reviewers', result['items'][0]['protection_rules'][0])
        self.documents = [response([{'id': 9, 'state': 'failure', 'environment': 'production',
                                    'log_url': 'https://private.invalid/?token=hidden'}])]
        status = act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40,
            operation='deployment_statuses', deployment_id=8, capture_id='deployment'))
        self.assertEqual('failure', status['items'][0]['state'])
        self.assertNotIn('hidden', canonical(self.receipts))
        self.assertTrue(all(method == 'GET' for method, _, _ in self.calls))

    def test_secret_values_and_webhook_payloads_are_removed_before_any_receipt(self):
        for operation, extra, row in (
                ('secret_scanning_alerts', {}, {'number': 1, 'state': 'open', 'secret': 'PRIVATE_SECRET_VALUE',
                    'secret_type_display_name': 'Synthetic key'}),
                ('webhooks', {}, {'id': 2, 'active': True, 'events': ['push'],
                    'config': {'secret': 'PRIVATE_SECRET_VALUE', 'url': 'https://private.invalid'}}),
                ('webhook_deliveries', {'hook_id': 2}, {'id': 3, 'status_code': 500, 'status': 'failed',
                    'request': {'headers': {'Authorization': 'PRIVATE_SECRET_VALUE'}},
                    'response': {'payload': 'PRIVATE_SECRET_VALUE'}})):
            with self.subTest(operation=operation):
                self.documents = [response([row])]
                result = act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40,
                    capture_id=operation, operation=operation, **extra))
                self.assertNotIn('PRIVATE_SECRET_VALUE', canonical(result))
                self.assertNotIn('PRIVATE_SECRET_VALUE', canonical(self.receipts))
                retained = self.backend.private_artifacts.json_value(self.job, result['result_ref'])
                self.assertNotIn('PRIVATE_SECRET_VALUE', canonical(retained))

    def test_alert_diagnostics_keep_dependency_and_exact_source_location(self):
        cases = [
            ('dependabot_alerts', {'number': 1, 'state': 'open',
                'dependency': {'manifest_path': 'requirements.txt', 'package': {'name': 'pkg', 'ecosystem': 'pip'}},
                'security_vulnerability': {'severity': 'high', 'first_patched_version': {'identifier': '2.0'}},
                'security_advisory': {'ghsa_id': 'fixture', 'summary': 'Update dependency'}}, 'dependency'),
            ('code_scanning_alerts', {'number': 2, 'state': 'open', 'rule': {'id': 'rule'},
                'tool': {'name': 'CodeQL'}, 'most_recent_instance': {'commit_sha': 'b' * 40,
                    'location': {'path': 'src/app.py', 'start_line': 21, 'end_line': 22}}}, 'instance')]
        for operation, row, field in cases:
            self.documents = [response([row])]
            result = act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40,
                capture_id=operation, operation=operation))
            self.assertIn(field, result['items'][0])
        self.assertEqual(21, result['items'][0]['instance']['location']['start_line'])

    def test_reopened_capture_reuses_original_first_page_and_continues_exact_query(self):
        link = '<https://api.github.com/repositories/7/milestones?state=all&per_page=50&page=2>; rel="next"'
        self.documents = [response([{'id': 1, 'number': 1, 'title': 'First'}], headers={'Link': link}),
                          response([{'id': 2, 'number': 2, 'title': 'Second'}])]
        first = self.execute('milestones', state='all')
        self.assertFalse(first['pagination_complete'])
        self.reopen()
        original = self.execute('milestones', state='all')
        self.assertTrue(original['retained_page'])
        self.assertEqual(first['result_ref'], original['result_ref'])
        self.assertEqual(1, len(self.documents))
        last = self.execute('milestones', state='all', cursor=first['next_cursor'])
        self.assertTrue(last['pagination_complete'])
        self.assertEqual(2, last['record_count'])
        self.assertEqual(2, last['page_count'])
        self.assertEqual('/repos/owner/repo/milestones', urlsplit(self.calls[-1][1]).path)
        self.assertEqual({'state': ['all'], 'per_page': ['50'], 'page': ['2']}, parse_qs(urlsplit(self.calls[-1][1]).query))

    def repeated_model_request(self, action):
        from v14.engineering_recovery import record_workspace_progress
        self.job['request']['next_action_policy'] = 'ACTIVE'
        self.backend.identity = Mock(return_value=self.identity)
        self.backend.model = Mock(return_value={'workspace_action': action})
        for _ in range(4):
            output = self.backend.step(self.job, 'IMPLEMENT')
            self.job['data'].update(output)
            self.assertFalse(record_workspace_progress(self.job, output))
        self.assertEqual(4, self.backend.identity.call_count)
        self.assertEqual(4, self.backend.model.call_count)
        return output['workspace_receipts'][-1]

    def test_stalled_model_uses_verified_github_cursor_and_preserves_filters(self):
        link = '<https://api.github.com/repositories/7/milestones?state=all&per_page=50&page=2>; rel="next"'
        self.documents = [response([{'id': 1, 'number': 1}], headers={'Link': link}),
                          response([{'id': 2, 'number': 2}])]
        result = self.repeated_model_request(dict(action='github_surface', operation='milestones',
            capture_id='capture', head_sha=self.job['data']['head_sha'], state='all'))
        self.assertEqual(2, result['page_number'])
        self.assertTrue(result['pagination_complete'])
        self.assertFalse(result['completion_authority'])
        self.assertEqual(2, sum('/milestones?' in url for _, url, _ in self.calls))
        self.assertEqual({'state': ['all'], 'per_page': ['50'], 'page': ['2']}, parse_qs(urlsplit(self.calls[-1][1]).query))

    def test_stalled_model_consumes_local_preview_before_remote_cursor(self):
        link = '<https://api.github.com/repositories/7/milestones?per_page=50&page=2>; rel="next"'
        self.documents = [response([{'id': i, 'number': i, 'title': 'x' * 1900} for i in range(1, 21)],
                                   headers={'Link': link})]
        result = self.repeated_model_request(dict(action='github_surface', operation='milestones',
            capture_id='capture', head_sha=self.job['data']['head_sha']))
        self.assertEqual(self.job['data']['workspace_receipts'][0]['next_result_offset'], result['result_offset'])
        self.assertGreater(result['result_offset'], 0)
        self.assertTrue(result['retained_page'])
        self.assertFalse(result['pagination_complete'])
        self.assertEqual(1, sum('/milestones?' in url for _, url, _ in self.calls))

    def test_interrupted_page_preserves_cursor_and_retries_only_original_read(self):
        link = '<https://api.github.com/repos/owner/repo/environments?per_page=50&page=2>; rel="next"'
        self.documents = [response({'total_count': 2, 'environments': [{'id': 1}]}, headers={'Link': link}),
                          requests.ConnectionError('interrupted'), response({'total_count': 2, 'environments': [{'id': 2}]})]
        first = self.execute()
        original = copy.deepcopy(self.job['data']['workspace_github_captures'])
        with self.assertRaises(requests.ConnectionError):
            self.execute(cursor=first['next_cursor'])
        self.assertEqual(original, self.job['data']['workspace_github_captures'])
        self.reopen()
        last = self.execute(cursor=first['next_cursor'])
        self.assertEqual(2, last['record_count'])
        self.assertTrue(last['pagination_complete'])

    def test_changed_scope_unknown_cursors_and_mutation_arguments_never_dispatch(self):
        self.documents = [response({'total_count': 0, 'environments': []})]
        self.execute()
        count = len(self.calls)
        for parameters in ({'cursor': 'f' * 64}, {'method': 'DELETE'}, {'repository': 'other/repo'},
                           {'operation': 'delete_package'}, {'path': '/user'}, {'query': 'mutation { deleteProject }'}):
            with self.subTest(parameters=parameters), self.assertRaises((ValueError, PermissionError)):
                self.execute(**parameters)
        for key, value in (('permission_revision', 6), ('head_sha', 'b' * 40), ('actor_id', 99)):
            prior = self.job['data'][key]
            self.job['data'][key] = value
            with self.assertRaises(PermissionError):
                self.execute()
            self.job['data'][key] = prior
        self.backend.token.return_value = 'different-selected-credential'
        with self.assertRaises(PermissionError):
            self.execute()
        self.assertEqual(count, len(self.calls))

    def test_cached_page_requires_current_account_and_repository_access(self):
        self.documents = [response({'total_count': 0, 'environments': []})]
        self.execute()
        self.identity = {'id': 99}
        with self.assertRaises(PermissionError):
            self.execute()
        self.identity = {'id': 12}
        self.metadata = {'id': 8, 'full_name': 'owner/repo'}
        with self.assertRaises(PermissionError):
            self.execute()
        self.metadata = {'id': 7, 'full_name': 'other/repo'}
        with self.assertRaises(PermissionError):
            self.execute()

    def test_permission_failure_is_not_an_empty_inventory_and_drops_error_body(self):
        self.documents = [response({'message': 'PRIVATE_SECRET_VALUE'}, status=403)]
        with self.assertRaises(requests.HTTPError):
            self.execute('secret_scanning_alerts')
        self.assertNotIn('workspace_github_captures', self.job['data'])
        self.assertNotIn('PRIVATE_SECRET_VALUE', canonical(self.receipts))
        self.assertEqual('GITHUB_READ_UNAVAILABLE', self.receipts[-1]['result']['error'])
        self.assertEqual(403, self.receipts[-1]['status'])

    def test_invalid_pages_cannot_advance_the_durable_inventory(self):
        link = '<https://api.github.com/repos/owner/repo/environments?per_page=50&page=2>; rel="next"'
        self.documents = [response({'total_count': 2, 'environments': [{'id': 1}]}, headers={'Link': link})]
        first = self.execute()
        original = copy.deepcopy(self.job['data']['workspace_github_captures'])
        for document, headers in (({'total_count': 2, 'environments': [{'id': 1}]}, {}),
                                   ({'total_count': 3, 'environments': [{'id': 2}]}, {}),
                                   ({'total_count': 2, 'environments': []}, {}),
                                   ({'total_count': 2, 'environments': [{'id': 2}]}, {'Link': link}),
                                   ({'total_count': 2, 'environments': [{'id': 2}]}, {'Link': link.replace('api.github.com', 'other.invalid')})):
            with self.subTest(document=document):
                self.documents = [response(document, headers=headers)]
                with self.assertRaises(ValueError):
                    self.execute(cursor=first['next_cursor'])
                self.assertEqual(original, self.job['data']['workspace_github_captures'])

    def test_large_inventory_has_bounded_preview_and_all_rows_in_encrypted_evidence(self):
        rows = [{'id': index + 1, 'number': index + 1, 'title': 'detail-' * 150} for index in range(50)]
        self.documents = [response(rows)]
        result = self.execute('milestones')
        self.assertLessEqual(len(canonical(result).encode()), surface.MAX_PREVIEW_BYTES)
        self.assertGreater(result['omitted_items'], 0)
        self.assertFalse(result['preview_complete'])
        self.assertTrue(result['pagination_complete'])
        retained = self.backend.private_artifacts.json_value(self.job, result['result_ref'])
        self.assertEqual(50, len(retained['items']))
        self.assertFalse(result['atomic_snapshot'])
        self.assertFalse(result['completion_authority'])
        self.assertNotIn(b'detail-detail-detail', self.path.read_bytes())
        visited = [row['id'] for row in result['items']]
        while result['next_result_offset'] is not None:
            result = self.execute('milestones', result_offset=result['next_result_offset'])
            self.assertLessEqual(len(canonical(result).encode()), surface.MAX_PREVIEW_BYTES)
            visited.extend(row['id'] for row in result['items'])
        self.assertEqual(list(range(1, 51)), visited)
        self.assertEqual(1, sum('/milestones?' in url for _, url, _ in self.calls))

    def test_artifact_pins_and_cursor_roll_back_together_when_checkpoint_fails(self):
        link = '<https://api.github.com/repos/owner/repo/environments?per_page=50&page=2>; rel="next"'
        self.documents = [response({'total_count': 2, 'environments': [{'id': 1}]}, headers={'Link': link}),
                          response({'total_count': 2, 'environments': [{'id': 2}]}),
                          response({'total_count': 2, 'environments': [{'id': 2}]})]
        first = self.execute()
        def inventory():
            return self.store.tx(lambda db: [db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]
                for table in ('engineering_artifacts', 'engineering_artifact_chunks', 'engineering_artifact_pins')])
        before = inventory()
        original = copy.deepcopy(self.job['data']['workspace_github_captures'])
        with patch('v14.workspace_github_surface.save', side_effect=ValueError('injected checkpoint failure')):
            with self.assertRaises(ValueError):
                self.execute(cursor=first['next_cursor'])
        self.assertEqual(before, inventory())
        self.assertEqual(original, self.job['data']['workspace_github_captures'])
        self.reopen()
        self.assertEqual(original, self.job['data']['workspace_github_captures'])
        last = self.execute(cursor=first['next_cursor'])
        self.assertTrue(last['pagination_complete'])
        after = inventory()
        same = self.execute(cursor=first['next_cursor'])
        self.assertEqual(last['result_ref'], same['result_ref'])
        self.assertEqual(after, inventory())

    def test_multibyte_oversized_single_row_advances_preview_without_losing_private_evidence(self):
        giant = {'id': 'comment-1', 'bodyText': '\U0001f642' * 2000, 'url': '\U0001f642' * 2000,
                 'author': {'login': '\U0001f642' * 2000}}
        second = {'id': 'comment-2', 'bodyText': 'Next comment'}
        self.documents = [response(self.graph([giant, second], parent=8))]
        first = self.execute('discussion_comments', discussion_number=8)
        self.assertLessEqual(len(canonical(first).encode()), surface.MAX_PREVIEW_BYTES)
        self.assertEqual(1, first['next_result_offset'])
        self.assertEqual('comment-1', first['items'][0]['id'])
        self.assertTrue(first['items'][0]['preview_omitted'])
        self.assertEqual(0, first['items'][0]['artifact_row_index'])
        self.assertFalse(first['preview_complete'])
        retained = self.backend.private_artifacts.json_value(self.job, first['result_ref'])
        self.assertEqual(giant['bodyText'], retained['items'][0]['bodyText'])
        final = self.execute('discussion_comments', discussion_number=8, result_offset=first['next_result_offset'])
        self.assertEqual('comment-2', final['items'][0]['id'])
        self.assertIsNone(final['next_result_offset'])
        self.assertEqual(1, sum(url.endswith('/graphql') for _, url, _ in self.calls))

    def test_owner_and_credential_changes_during_artifact_readback_prevent_delivery(self):
        self.documents = [response({'total_count': 0, 'environments': []})]
        self.execute()
        artifacts = self.backend.private_artifacts
        original = artifacts.json_value
        def retire(job, ref):
            result = original(job, ref)
            self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET lease=? WHERE id=?', ('retired', job['id'])))
            return result
        from v14.execution_binding import ExecutionBindingError
        with patch.object(artifacts, 'json_value', side_effect=retire):
            with self.assertRaises(ExecutionBindingError):
                self.execute()
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET lease=? WHERE id=?', ('lease', self.job['id'])))
        def rotate(job, ref):
            result = original(job, ref)
            self.backend.token.return_value = 'changed-during-private-read'
            return result
        with patch.object(artifacts, 'json_value', side_effect=rotate):
            with self.assertRaises(PermissionError):
                self.execute()

    def test_webhook_and_security_continuations_use_the_documented_cursor_names(self):
        for operation, key, extra in (('webhook_deliveries', 'cursor', {'hook_id': 2}),
                                       ('code_scanning_alerts', 'after', {}), ('dependabot_alerts', 'after', {})):
            path = {'webhook_deliveries': '/hooks/2/deliveries', 'code_scanning_alerts': '/code-scanning/alerts',
                    'dependabot_alerts': '/dependabot/alerts'}[operation]
            link = '<https://api.github.com/repos/owner/repo' + path + '?per_page=50&' + key + '=opaque%2Bcursor>; rel="next"'
            identity = 'id' if operation == 'webhook_deliveries' else 'number'
            self.documents = [response([{identity: 1}], headers={'Link': link}), response([{identity: 2}])]
            action = dict(action='github_surface', head_sha='a' * 40, operation=operation,
                          capture_id=operation, **extra)
            first = act(self.backend, self.job, action)
            if operation in {'webhook_deliveries', 'dependabot_alerts'}:
                self.assertNotIn('page', parse_qs(urlsplit(self.calls[-1][1]).query))
            last = act(self.backend, self.job, dict(action, cursor=first['next_cursor']))
            self.assertTrue(last['pagination_complete'])
            self.assertEqual(['opaque+cursor'], parse_qs(urlsplit(self.calls[-1][1]).query)[key])
        self.documents = [response([])]
        self.execute('secret_scanning_alerts', state='open')
        self.assertEqual(['true'], parse_qs(urlsplit(self.calls[-1][1]).query)['hide_secret'])

    def test_dependabot_rejects_removed_offset_continuations_before_capture_publication(self):
        for parameter in ('page', 'first', 'last'):
            with self.subTest(parameter=parameter):
                link = '<https://api.github.com/repos/owner/repo/dependabot/alerts?per_page=50&' + parameter + '=2>; rel="next"'
                self.documents = [response([{'number': 1}], headers={'Link': link})]
                before = copy.deepcopy(self.job['data'])
                with self.assertRaisesRegex(ValueError, 'continuation changed its filters'):
                    self.execute('dependabot_alerts')
                self.assertEqual(before, self.job['data'])
                self.assertFalse(self.store.tx(lambda db: db.execute('SELECT 1 FROM engineering_artifacts LIMIT 1').fetchone()))

    def test_nonstring_operation_stops_before_account_or_source_reads(self):
        for operation in ([], {}, None, True, 1):
            with self.subTest(operation=operation), self.assertRaisesRegex(ValueError, 'advertised GitHub'):
                self.execute(operation)
        self.assertEqual([], self.calls)

    def test_thousands_of_rows_keep_exact_inventory_through_process_restore(self):
        count = 1501
        for start in range(0, count, surface.PAGE_SIZE):
            end = min(start + surface.PAGE_SIZE, count)
            page = start // surface.PAGE_SIZE + 1
            link = ('<https://api.github.com/repos/owner/repo/environments?per_page=50&page=' + str(page + 1) + '>; rel="next"') if end < count else None
            self.documents.append(response({'total_count': count, 'environments': [{'id': i + 1} for i in range(start, end)]},
                                           headers={'Link': link} if link else {}))
        result = self.execute()
        while result['next_cursor'] is not None:
            self.reopen()
            result = self.execute(cursor=result['next_cursor'])
        self.assertEqual(count, result['record_count'])
        self.assertEqual(count, result['total_count'])
        self.assertEqual(31, result['page_count'])
        self.assertTrue(result['pagination_complete'])

    @staticmethod
    def graph(rows, *, total=None, after=None, parent=None, repository='owner/repo'):
        collection = {'nodes': rows, 'totalCount': len(rows) if total is None else total,
                      'pageInfo': {'hasNextPage': after is not None, 'endCursor': after}}
        repo = {'id': 'repo-node', 'nameWithOwner': repository}
        repo.update({'collection': collection} if parent is None else {'parent': {'number': parent, 'collection': collection}})
        return {'data': {'repository': repo}}

    def test_fixed_project_queries_use_bound_variables_and_persist_graphql_continuation(self):
        self.documents = [response(self.graph([{'id': 'project-1', 'number': 2, 'title': 'Plan'}], total=2, after='graph+cursor')),
                          response(self.graph([{'id': 'project-2', 'number': 3, 'title': 'Next'}], total=2))]
        first = self.execute('projects')
        query = self.calls[-1][2]['json']
        self.assertTrue(is_graphql_read('/graphql', 'POST', query))
        self.assertEqual({'owner': 'owner', 'repo': 'repo', 'first': 50, 'after': None}, query['variables'])
        self.assertIn('projectsV2', query['query'])
        self.reopen()
        last = self.execute('projects', cursor=first['next_cursor'])
        self.assertEqual('graph+cursor', self.calls[-1][2]['json']['variables']['after'])
        self.assertEqual(2, last['record_count'])
        self.assertTrue(last['pagination_complete'])

    def test_issue_project_items_and_discussion_comments_keep_their_original_parent(self):
        cases = [('issue_project_items', 'issue_number', {'id': 'item-1', 'type': 'ISSUE', 'isArchived': False,
                    'project': {'id': 'project-1', 'number': 2, 'title': 'Plan'}}),
                 ('discussion_comments', 'discussion_number', {'id': 'comment-1', 'bodyText': 'Observation',
                    'isAnswer': True, 'author': {'login': 'author'}, 'replies': {'totalCount': 1}})]
        for operation, key, row in cases:
            with self.subTest(operation=operation):
                self.documents = [response(self.graph([row], parent=8))]
                result = act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40,
                    operation=operation, capture_id=operation, **{key: 8}))
                self.assertEqual(row['id'], result['items'][0]['id'])
                self.assertEqual(8, self.calls[-1][2]['json']['variables']['number'])
                self.assertTrue(result['pagination_complete'])
        self.assertEqual('Observation', result['items'][0]['bodyText'])
        self.assertEqual(1, result['items'][0]['replies_count'])

    def test_partial_graphql_errors_unknown_schema_and_cross_repository_data_never_become_empty_success(self):
        invalid = [dict(self.graph([]), errors=[{'message': 'PRIVATE_PROVIDER_DETAIL'}]),
                   {'data': {'repository': None}}, self.graph([], repository='other/repo'),
                   {'data': {'repository': {'id': 'repo-node', 'nameWithOwner': 'owner/repo', 'collection': None}}}]
        for document in invalid:
            self.documents = [response(document)]
            with self.assertRaises(ValueError):
                self.execute('projects')
            self.assertNotIn('workspace_github_captures', self.job['data'])
        self.assertNotIn('PRIVATE_PROVIDER_DETAIL', canonical(self.receipts))
        self.documents = [response(self.graph([], parent=9))]
        with self.assertRaises(ValueError):
            self.execute('discussion_comments', discussion_number=8)

    def test_packages_filter_by_observed_repository_identity_and_refuse_unrelated_packages(self):
        package = {'id': 'package-1', 'name': 'library', 'packageType': 'NPM',
                   'repository': {'nameWithOwner': 'owner/repo'}, 'latestVersion': {'id': 'v1', 'version': '1.0'}}
        self.documents = [response(self.graph([package]))]
        result = self.execute('packages')
        self.assertEqual('repo-node', self.calls[-1][2]['json']['variables']['repositoryId'])
        self.assertEqual('1.0', result['items'][0]['latestVersion']['version'])
        package['repository']['nameWithOwner'] = 'other/repo'
        self.documents = [response(self.graph([package]))]
        with self.assertRaises(ValueError):
            act(self.backend, self.job, dict(action='github_surface', head_sha='a' * 40,
                operation='packages', capture_id='another'))

    def test_cancellation_and_retired_execution_lease_block_readback(self):
        self.documents = [response({'total_count': 0, 'environments': []})]
        self.execute()
        count = len(self.calls)
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET lease=? WHERE id=?', ('new-owner', self.job['id'])))
        from v14.execution_binding import ExecutionBindingError
        with self.assertRaises(ExecutionBindingError):
            self.execute()
        self.backend.cancelled = lambda job_id: True
        with self.assertRaises(InterruptedError):
            self.execute()
        self.assertEqual(count, len(self.calls))


class GitHubReadProjectionTests(unittest.TestCase):
    def test_read_classifier_rejects_mutation_operation_in_a_query_document(self):
        for query in ('mutation($id:ID!){remove(id:$id)}', 'query Read {viewer {login}} mutation Write {remove}',
                      'query Read {viewer {login}} subscription Live {events}', '{viewer {login}}'):
            self.assertFalse(is_graphql_read('/graphql', 'POST', {'query': query}))
        self.assertTrue(is_graphql_read('/graphql', 'POST', {'query': 'query Read {repository(name:"mutation", owner:"owner") {id}}'}))
        self.assertTrue(is_graphql_read('/graphql', 'POST', {'query': '# mutation is a comment\nquery{viewer{id}}'}))
        self.assertFalse(is_graphql_read('/graphql', 'PATCH', {'query': 'query{viewer{id}}'}))

    def test_read_only_query_uses_the_read_credential_and_projection_before_evidence(self):
        backend = GitHubEngineeringBackend(SimpleNamespace())
        backend.token = Mock(return_value='synthetic-query-credential')
        backend.github_governor = GitHubApiGovernor()
        job = {'id': 'read', 'state': 'VERIFY', 'request': {'repository': 'owner/repo'}, 'data': {}}
        recorded = []
        backend.record_evidence = lambda job, value: recorded.append(value)
        with patch('requests.request', return_value=response({'data': {'safe': 1, 'secret': 'PRIVATE_SECRET_VALUE'}})) as send:
            result = backend.api('/graphql', 'POST', {'query': 'query{viewer{id}}'}, job, read_only=True,
                                 result_projection=lambda value: {'value': value['data']['safe']})
        self.assertEqual({'value': 1}, result)
        backend.token.assert_called_once_with(read_only=True)
        self.assertEqual('POST', send.call_args.args[0])
        self.assertNotIn('PRIVATE_SECRET_VALUE', canonical(recorded))
        self.assertEqual('POST', recorded[0]['method'])
        self.assertEqual(200, recorded[0]['initial_http_status'])
        self.assertTrue(recorded[0]['physical_request_id'].startswith('ghr_'))

    def test_read_projection_cannot_reclassify_or_dispatch_a_mutation(self):
        backend = GitHubEngineeringBackend(SimpleNamespace())
        backend.token = Mock()
        for path, method, body in (('/repos/owner/repo', 'DELETE', None),
                ('/graphql', 'POST', {'query': 'query Read{viewer{id}} mutation Delete{remove}', 'operationName': 'Delete'})):
            with self.assertRaises(PermissionError):
                backend.api(path, method, body, read_only=True, result_projection=lambda value: {})
            with self.assertRaises(ValueError):
                backend.api(path, method, body, result_projection=lambda value: {})
        backend.token.assert_not_called()


if __name__ == '__main__':
    unittest.main()
