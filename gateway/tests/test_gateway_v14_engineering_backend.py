import base64
import copy
import json
import os
import sys
import threading
import time
import unittest
from contextlib import nullcontext
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import EngineeringSupervisor
from v14.engineering_backend import GitHubEngineeringBackend, blob_sha, prepare_changes
from v14.github_api_governor import GitHubApiGovernor, GitHubApiRateWait


class EngineeringCredentialTests(unittest.TestCase):
    def setUp(self):
        self.config = {}
        self.runtime = SimpleNamespace(load_mcp_config=lambda: self.config)
        self.backend = GitHubEngineeringBackend(self.runtime)
        environment = patch.dict(os.environ, {}, clear=True)
        environment.start()
        self.addCleanup(environment.stop)

    def connection(self, token='host-github-secret', **values):
        return dict(env={'GITHUB_PERSONAL_ACCESS_TOKEN': token}, **values)

    def test_reconciles_only_disjoint_descendants_of_the_verified_pr_head(self):
        old, new = 'a' * 40, 'b' * 40
        job = {'id': 'job', 'request': {'repository': 'owner/repo', 'branch': 'work', 'acceptance': [{'paths': ['tests/test_a.py']}]},
               'data': {'head_sha': old, 'pr': 7, 'changed_paths': ['src/a.py']}}
        observed = {'head_sha': new, 'state': 'OPEN', 'pr': 7}
        comparison = {'status': 'ahead', 'merge_base_commit': {'sha': old}, 'files': [{'filename': 'docs/topic.md', 'status': 'added'}]}
        self.backend.identity = Mock()
        self.backend.ref = Mock(return_value=new)
        self.backend.api = Mock(return_value=comparison)
        accepted = self.backend.reconcile_ci_head(job, observed)
        self.assertEqual(new, accepted['head_sha'])
        self.assertFalse(accepted['remote_mutation'])
        self.backend.api.assert_called_once_with('/repos/owner/repo/compare/' + old + '...' + new, job=job)
        for files in ([{'filename': 'tests/test_a.py'}], [{'filename': 'renamed.py', 'status': 'renamed', 'previous_filename': 'src/a.py'}],
                      [{'filename': 'src/AGENTS.md'}], [{'filename': 'other.py'}] * 300):
            with self.subTest(files=files[:1]):
                self.backend.api.return_value = dict(comparison, files=files)
                self.assertIsNone(self.backend.reconcile_ci_head(job, observed))
        self.backend.api.return_value = dict(comparison, status='diverged')
        self.assertIsNone(self.backend.reconcile_ci_head(job, observed))
        self.backend.api.return_value = comparison
        self.backend.ref.return_value = 'c' * 40
        self.assertIsNone(self.backend.reconcile_ci_head(job, observed))

    def test_reconciliation_respects_review_paths_and_directory_boundaries(self):
        old, new = 'a' * 40, 'b' * 40
        job = {'id': 'job', 'request': {'repository': 'owner/repo', 'branch': 'work',
                                       'review_scope_paths': ['docs/review/', 'src/contract.py']},
               'data': {'head_sha': old, 'pr': 7, 'changed_paths': ['app.py']}}
        observed = {'head_sha': new, 'state': 'OPEN', 'pr': 7}
        comparison = {'status': 'ahead', 'merge_base_commit': {'sha': old}}
        self.backend.identity = Mock()
        self.backend.ref = Mock(return_value=new)
        self.backend.api = Mock()
        for row in (
                {'filename': 'docs/review/nested/new.md', 'status': 'added'},
                {'filename': 'docs/review', 'status': 'added'},
                {'filename': 'src', 'status': 'added'},
                {'filename': 'src/contract.py', 'status': 'modified'},
                {'filename': 'docs/review/moved.md', 'previous_filename': 'docs/moved.md', 'status': 'renamed'},
                {'filename': 'docs/moved.md', 'previous_filename': 'docs/review/moved.md', 'status': 'renamed'}):
            with self.subTest(row=row):
                self.backend.api.return_value = dict(comparison, files=[row])
                self.assertIsNone(self.backend.reconcile_ci_head(job, observed))
        self.backend.ref.assert_not_called()
        self.backend.api.return_value = dict(comparison, files=[
            {'filename': 'docs/reviewer/notes.md', 'status': 'added'},
            {'filename': 'src/contract_test.py', 'status': 'modified'}])
        adopted = self.backend.reconcile_ci_head(job, observed)
        self.assertEqual(new, adopted['head_sha'])
        self.assertEqual(2, adopted['changed_paths'])
        self.assertFalse(adopted['remote_mutation'])
        self.backend.ref.assert_called_once_with(job, 'work')

    def test_adopted_validation_uses_the_published_tree_without_reapplying_patch(self):
        head, tree = 'a' * 40, 'b' * 40
        job = {'id': 'job', 'request': {'repository': 'owner/repo'}, 'data': {
            'head_sha': head, 'pr': 7, 'changes': [{'path': 'already-published.py'}],
            'branch_reconciliation': {'schema': 'gateway.branch-reconciliation.v1', 'job_id': 'job',
                                      'pr': 7, 'head_sha': head, 'remote_mutation': False}}}
        self.backend.identity = Mock()
        self.backend.api = Mock(return_value={'sha': head, 'tree': {'sha': tree}})
        self.backend.token = Mock(return_value='fixture')
        self.backend.cancellation = Mock()
        with patch('v14.engineering_source.prepare_source') as prepare, \
                patch('v14.engineering_backend.validate_checkout', return_value={'status': 'PASSED'}) as validate:
            self.assertEqual({'status': 'PASSED'}, self.backend.validate_reconciled_head(job))
            prepare.assert_called_once_with(job, 'fixture', tree, self.backend.cancellation.return_value)
            validate.assert_called_once_with(job, [], cancel=self.backend.cancellation.return_value)
            self.backend.api.return_value['sha'] = 'c' * 40
            with self.assertRaisesRegex(ValueError, 'commit changed'):
                self.backend.validate_reconciled_head(job)
            validate.assert_called_once()

    def commit_reconciliation_fixture(self):
        parent, head = 'a' * 40, 'b' * 40
        base_tree, head_tree = 'c' * 40, 'd' * 40
        changes = [{'path': 'src/edit.py', 'expected_blob_sha': blob_sha('old'), 'content': 'new', 'mode': '100644'},
                   {'path': 'remove.txt', 'expected_blob_sha': blob_sha('remove'), 'content': None, 'mode': '100644'},
                   {'path': 'new.sh', 'expected_blob_sha': None, 'content': 'new script', 'mode': '100755'}]
        job = {'id': 'job', 'request': {'repository': 'owner/repo', 'branch': 'work'},
               'data': {'head_sha': parent, 'summary': 'Repair code', 'changes': changes, 'commits': []}}
        def row(path, content, mode='100644'):
            return {'path': path, 'type': 'blob', 'mode': mode, 'sha': blob_sha(content)}
        prefix = '/repos/owner/repo/git/'
        responses = {
            prefix + 'commits/' + parent: {'sha': parent, 'tree': {'sha': base_tree}},
            prefix + 'commits/' + head: {'sha': head, 'tree': {'sha': head_tree}, 'parents': [{'sha': parent}],
                                        'message': 'Repair code\n\n' + self.backend.marker(job)},
            prefix + 'trees/' + base_tree + '?recursive=1':
                {'sha': base_tree, 'truncated': False,
                 'tree': [row('src/edit.py', 'old'), row('remove.txt', 'remove'), row('keep.txt', 'unchanged')]},
            prefix + 'trees/' + head_tree + '?recursive=1':
                {'sha': head_tree, 'truncated': False,
                 'tree': [row('src/edit.py', 'new'), row('new.sh', 'new script', '100755'), row('keep.txt', 'unchanged')]},
        }
        self.backend.identity = Mock()
        self.backend.ref = Mock(return_value=head)
        self.backend.api = Mock(side_effect=lambda path, **kwargs: copy.deepcopy(responses[path]))
        return job, responses, prefix + 'trees/' + head_tree + '?recursive=1', prefix + 'commits/' + head

    def test_commit_reconciliation_verifies_complete_tree_and_rechecks_branch(self):
        job, _, _, _ = self.commit_reconciliation_fixture()
        result = self.backend.reconcile(job, 'COMMIT')
        self.assertEqual('b' * 40, result['head_sha'])
        proof = result['commit_reconciliation']
        self.assertTrue(proof['complete_tree_verified'])
        self.assertTrue(proof['ref_revalidated'])
        self.assertEqual(3, proof['tree_entry_count'])
        self.assertEqual(2, self.backend.ref.call_count)
        self.assertEqual(4, self.backend.api.call_count)

    def test_commit_reconciliation_rejects_unrelated_changes_and_incomplete_trees(self):
        for kind in ('extra', 'missing', 'changed', 'mode', 'duplicate', 'truncated', 'wrong-tree'):
            with self.subTest(kind=kind):
                job, responses, tree_path, _ = self.commit_reconciliation_fixture()
                tree = responses[tree_path]
                if kind == 'extra':
                    tree['tree'].append({'path': 'foreign.py', 'type': 'blob', 'mode': '100644', 'sha': blob_sha('foreign')})
                elif kind == 'missing':
                    tree['tree'].pop()
                elif kind == 'changed':
                    tree['tree'][-1]['sha'] = blob_sha('unrelated edit')
                elif kind == 'mode':
                    tree['tree'][-1]['mode'] = '100755'
                elif kind == 'duplicate':
                    tree['tree'].append(copy.deepcopy(tree['tree'][-1]))
                elif kind == 'truncated':
                    tree['truncated'] = True
                else:
                    tree['sha'] = 'e' * 40
                self.assertIsNone(self.backend.reconcile(job, 'COMMIT'))

    def test_commit_reconciliation_rejects_stale_parent_intent_and_moving_ref(self):
        job, _, _, _ = self.commit_reconciliation_fixture()
        self.backend.ref.side_effect = ['b' * 40, 'e' * 40]
        self.assertIsNone(self.backend.reconcile(job, 'COMMIT'))
        job, _, _, _ = self.commit_reconciliation_fixture()
        job['data']['changes'][0]['expected_blob_sha'] = 'e' * 40
        self.assertIsNone(self.backend.reconcile(job, 'COMMIT'))
        job, responses, _, commit_path = self.commit_reconciliation_fixture()
        responses[commit_path]['message'] += '\nUnapproved change'
        self.assertIsNone(self.backend.reconcile(job, 'COMMIT'))

    def merge_reconciliation_fixture(self, method='squash'):
        head, base, merged, tree = 'a' * 40, 'b' * 40, 'c' * 40, 'd' * 40
        job = {'id': 'job', 'principal': 'owner',
               'request': {'repository': 'owner/repo', 'branch': 'work', 'base': 'main'},
               'data': {'head_sha': head, 'pr': 7, 'merge_method': method},
               'approval': {'head_sha': head, 'base_sha': base, 'pr': 7, 'repository': 'owner/repo',
                            'principal': 'owner'}}
        pr = {'number': 7, 'state': 'closed', 'merged': True, 'merge_commit_sha': merged,
              'head': {'sha': head, 'ref': 'work', 'repo': {'full_name': 'owner/repo'}},
              'base': {'sha': merged, 'ref': 'main', 'repo': {'full_name': 'owner/repo'}}}
        commit = {'sha': merged, 'tree': {'sha': tree},
                  'parents': [{'sha': base}] + ([{'sha': head}] if method == 'merge' else [])}
        intent = {'method': 'PUT', 'path': '/repos/owner/repo/pulls/7/merge',
                  'body': {'sha': head, 'merge_method': method},
                  'context': {'base_sha': base, 'expected_tree': tree}}
        responses = {'/repos/owner/repo/pulls/7': pr, '/repos/owner/repo/git/commits/' + merged: commit}
        self.backend.identity = Mock()
        self.backend.ref = Mock(return_value=merged)
        self.backend.operations = SimpleNamespace(dispatched_intent=Mock(return_value=intent))
        self.backend.api = Mock(side_effect=lambda path, **kwargs: copy.deepcopy(responses[path]))
        return job, pr, commit, intent, responses

    def test_recovered_merge_verifies_approved_tree_and_parent_topology(self):
        for method in ('squash', 'merge'):
            with self.subTest(method=method):
                job, _, _, _, _ = self.merge_reconciliation_fixture(method)
                result = self.backend.reconcile(job, 'MERGE')
                self.assertEqual('c' * 40, result['merge_sha'])
                self.assertEqual(method, result['merge_method_receipt']['method'])
                self.assertFalse(result['merge_method_receipt']['actor_attribution_verified'])
                self.assertTrue(result['merge_reconciliation']['destination_reachable'])
                self.assertTrue(result['merge_reconciliation']['pr_revalidated'])
                self.backend.operations.dispatched_intent.assert_called_once_with(job, 'PUT', '/repos/owner/repo/pulls/7/merge')
                self.assertEqual(2, self.backend.ref.call_count)

    def test_merge_reconciliation_rejects_missing_or_contradictory_proof(self):
        for kind in ('wrong-repo', 'wrong-pr', 'wrong-head', 'wrong-tree', 'wrong-parent',
                     'missing-intent', 'wrong-approval', 'wrong-base', 'wrong-method', 'rebase'):
            with self.subTest(kind=kind):
                job, pr, commit, intent, _ = self.merge_reconciliation_fixture('rebase' if kind == 'rebase' else 'squash')
                if kind == 'wrong-repo':
                    pr['head']['repo']['full_name'] = 'other/repo'
                elif kind == 'wrong-pr':
                    pr['number'] = 8
                elif kind == 'wrong-head':
                    pr['head']['sha'] = 'e' * 40
                elif kind == 'wrong-tree':
                    commit['tree']['sha'] = 'e' * 40
                elif kind == 'wrong-parent':
                    commit['parents'] = [{'sha': 'e' * 40}]
                elif kind == 'missing-intent':
                    self.backend.operations.dispatched_intent.return_value = None
                elif kind == 'wrong-approval':
                    job['approval']['principal'] = 'other'
                elif kind == 'wrong-base':
                    intent['context']['base_sha'] = 'e' * 40
                elif kind == 'wrong-method':
                    intent['body']['merge_method'] = 'merge'
                self.assertIsNone(self.backend.reconcile(job, 'MERGE'))

    def test_recovered_merge_allows_proved_descendant_but_not_divergent_or_moving_destination(self):
        job, _, _, _, responses = self.merge_reconciliation_fixture()
        destination = 'e' * 40
        self.backend.ref.return_value = destination
        comparison = {'status': 'ahead', 'merge_base_commit': {'sha': 'c' * 40}}
        responses['/repos/owner/repo/compare/' + 'c' * 40 + '...' + destination] = comparison
        self.assertEqual(destination, self.backend.reconcile(job, 'MERGE')['merge_reconciliation']['destination_head_sha'])
        comparison['status'] = 'diverged'
        self.assertIsNone(self.backend.reconcile(job, 'MERGE'))
        comparison['status'] = 'ahead'
        self.backend.ref.side_effect = [destination, 'f' * 40]
        self.assertIsNone(self.backend.reconcile(job, 'MERGE'))

    def test_single_enabled_host_github_connection_is_the_default_and_is_reloaded(self):
        self.config['github-official'] = self.connection()
        self.assertTrue(self.backend.available())
        self.assertEqual('host-github-secret', self.backend.token())
        self.config['github-official']['env']['GITHUB_PERSONAL_ACCESS_TOKEN'] = 'rotated-host-secret'
        self.assertEqual('rotated-host-secret', self.backend.token())
        self.config['github-official']['disabled'] = True
        self.assertFalse(self.backend.available())

    def test_default_does_not_select_arbitrary_mcp_or_process_credentials(self):
        self.config['web-search'] = self.connection()
        with patch.dict(os.environ, {'GITHUB_TOKEN': 'unrelated-process-secret', 'GH_TOKEN': 'another-secret'}):
            self.assertFalse(self.backend.available())
        self.config['github-codefirst'] = {'env': {'GITHUB_TOKEN': 'configured-codefirst-secret'}}
        self.assertEqual('configured-codefirst-secret', self.backend.token())

    def test_ambiguous_default_requires_explicit_selection(self):
        self.config.update({'github-official': self.connection('first-secret'),
                            'github-codefirst': self.connection('second-secret')})
        self.assertFalse(self.backend.available())
        with self.assertRaises(ValueError) as failure:
            self.backend.token()
        self.assertNotIn('first-secret', str(failure.exception))
        self.assertNotIn('second-secret', str(failure.exception))
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-codefirst'}):
            self.assertEqual('second-secret', self.backend.token())

    def test_conflicting_credentials_do_not_choose_an_arbitrary_account(self):
        self.config['github-official'] = {'env': {'GITHUB_PERSONAL_ACCESS_TOKEN': 'first-secret',
                                                'GITHUB_TOKEN': 'second-secret'}}
        self.assertFalse(self.backend.available())
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official'}):
            self.assertFalse(self.backend.available())
        self.config['github-official']['env']['GITHUB_TOKEN'] = 'first-secret'
        self.assertEqual('first-secret', self.backend.token())

    def test_explicit_connection_wins_and_never_falls_back_when_invalid(self):
        self.config['github-official'] = self.connection('selected-secret')
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'dedicated-secret'}):
            self.assertEqual('dedicated-secret', self.backend.token())
            with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official'}):
                self.assertEqual('selected-secret', self.backend.token())
                for update in ({'disabled': True}, {'enabled': False}, {'env': {}}, {'env': []}):
                    self.config['github-official'] = dict(self.connection(), **update)
                    self.assertFalse(self.backend.available())
            with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'missing'}):
                self.assertFalse(self.backend.available())

    def test_read_only_or_lockdown_host_connection_is_not_reused_for_engineering(self):
        for name in ('GITHUB_READ_ONLY', 'GITHUB_LOCKDOWN_MODE'):
            for value in ('true', '1', True, 'invalid'):
                self.config['github-official'] = {'env': {'GITHUB_TOKEN': 'restricted-secret', name: value}}
                with self.subTest(name=name, value=value):
                    self.assertFalse(self.backend.available())
                    with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official'}):
                        self.assertFalse(self.backend.available())

    def test_inherited_or_command_line_connection_restrictions_are_preserved(self):
        self.config['github-official'] = self.connection()
        with patch.dict(os.environ, {'GITHUB_READ_ONLY': 'true'}):
            self.assertFalse(self.backend.available())
            self.config['github-official']['env']['GITHUB_READ_ONLY'] = 'false'
            self.assertTrue(self.backend.available())
        for args in (['stdio', '--read-only'], ['--lockdown-mode=true'], ['run', '-e', 'GITHUB_READ_ONLY=1', 'github-server']):
            self.config['github-official'] = self.connection(args=args)
            with self.subTest(args=args):
                self.assertFalse(self.backend.available())

    def test_enterprise_connection_credential_is_never_reused_for_public_github_api(self):
        for update in ({'env': {'GITHUB_TOKEN': 'enterprise-secret', 'GITHUB_HOST': 'https://github.example.test'}},
                       {'args': ['stdio', '--gh-host', 'https://github.example.test']},
                       {'args': ['--gh-host=https://github.example.test']},
                       {'args': ['run', '-e', 'GITHUB_HOST=https://github.example.test', 'github-server']}):
            self.config['github-official'] = dict(self.connection(), **update)
            with self.subTest(update=update):
                self.assertFalse(self.backend.available())
                with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official'}):
                    self.assertFalse(self.backend.available())
        self.config['github-official'] = self.connection()
        with patch.dict(os.environ, {'GITHUB_HOST': 'https://github.example.test'}):
            self.assertFalse(self.backend.available())
        self.config['github-official']['env']['GITHUB_HOST'] = 'https://github.com'
        self.assertTrue(self.backend.available())

    def test_invalid_or_blank_explicit_credential_is_not_replaced_by_default(self):
        self.config['github-official'] = self.connection()
        for value in ('', ' ', ' secret', 'secret\n', 'secret\t'):
            with self.subTest(value=repr(value)), patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': value}):
                self.assertFalse(self.backend.available())

    def test_malformed_connections_do_not_raise_from_readiness(self):
        for value in (None, [], 'invalid', {'env': []}, {'env': {'GITHUB_TOKEN': 123}}, {'disabled': True, 'env': {'GITHUB_TOKEN': 'secret'}}):
            self.config['github-official'] = value
            with self.subTest(value=value):
                self.assertFalse(self.backend.available())
                with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official'}):
                    self.assertFalse(self.backend.available())

    def test_graph_reader_uses_exact_read_only_host_without_enabling_engineering_writes(self):
        self.config['github-official'] = {'env': {'GITHUB_TOKEN': 'selected-read-secret', 'GITHUB_READ_ONLY': 'true'}}
        self.config['github-codefirst'] = self.connection('another-host-secret')
        reader = self.backend.graph_reader()
        self.assertFalse(reader.available())
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official'}), patch('requests.request') as request:
            response = request.return_value.__enter__.return_value
            response.status_code = 200
            response.iter_content.return_value = [b'{"id":42}']
            self.assertTrue(reader.available())
            self.assertFalse(self.backend.available())
            self.assertEqual({'id': 42}, reader.api('/user'))
            self.assertEqual('GET', request.call_args.args[0])
            self.assertEqual('https://api.github.com/user', request.call_args.args[1])
            self.assertEqual('Bearer selected-read-secret', request.call_args.kwargs['headers']['Authorization'])
            self.assertFalse(request.call_args.kwargs['allow_redirects'])
            for method in ('POST', 'PUT', 'PATCH', 'DELETE'):
                with self.subTest(method=method), self.assertRaises(PermissionError):
                    reader.api('/repos/owner/repo/issues', method, {'title': 'not authorized'})
            with self.assertRaises(PermissionError):
                reader.api('/user', body={'unexpected': True})
            with self.assertRaises(ValueError):
                self.backend.api('/repos/owner/repo/issues', 'POST', {'title': 'not authorized'})
            self.assertEqual(1, request.call_count)

    def test_graph_reader_rechecks_current_credentials_for_each_page_and_stops_after_revocation(self):
        self.config['github-official'] = {'env': {'GITHUB_TOKEN': 'first-read-secret', 'GITHUB_READ_ONLY': 'true'}}
        reader = self.backend.graph_reader()
        with patch('requests.request') as request:
            response = request.return_value.__enter__.return_value
            response.status_code = 200
            response.iter_content.return_value = [b'[]']
            response.headers = {}
            self.assertEqual([], reader.paged('/repos/owner/repo/pulls?state=open', maximum=100))
            self.assertIn('per_page=100&page=1', request.call_args.args[1])
            self.assertEqual('Bearer first-read-secret', request.call_args.kwargs['headers']['Authorization'])
            self.config['github-official']['env']['GITHUB_TOKEN'] = 'rotated-read-secret'
            self.assertEqual([], reader.paged('/repos/owner/repo/pulls?state=open', maximum=100))
            self.assertEqual('Bearer rotated-read-secret', request.call_args.kwargs['headers']['Authorization'])
            self.config['github-official']['disabled'] = True
            self.assertFalse(reader.available())
            with self.assertRaises(ValueError):
                reader.api('/user')
            self.assertEqual(2, request.call_count)

    def test_graph_sources_preserve_observed_foreground_capacity_without_blocking_status(self):
        self.config['github-official'] = self.connection('quota-scope-fixture')
        governor = GitHubApiGovernor(clock=lambda: 100.0, wall=lambda: 1_800_000_000)
        self.backend.github_governor = governor
        governor.observe('quota-scope-fixture', 200, {'X-RateLimit-Resource': 'core',
                                                  'X-RateLimit-Remaining': '100',
                                                  'X-RateLimit-Reset': '1800000600'})
        reader = self.backend.graph_reader()
        with patch('requests.request') as request:
            for path in ('/repos/owner/repo/git/blobs/' + 'a' * 40, '/repos/owner/repo/git/trees/' + 'b' * 40):
                with self.subTest(path=path), self.assertRaises(GitHubApiRateWait) as caught:
                    reader.api(path)
                self.assertEqual('FOREGROUND_RESERVE', caught.exception.reason)
            request.assert_not_called()
            response = request.return_value.__enter__.return_value
            response.status_code = 200
            response.iter_content.return_value = [b'{"id":42}']
            self.assertEqual({'id': 42}, reader.api('/user'))
            self.assertEqual({'id': 42}, self.backend.api('/repos/owner/repo'))
            self.assertEqual(2, request.call_count)

    def test_graph_owner_journals_each_physical_request_at_the_dispatch_boundary(self):
        self.config['github-official'] = self.connection('graph-receipt-credential')
        reader = self.backend.graph_reader()
        observer = SimpleNamespace(started=Mock(), finished=Mock())
        with patch('requests.request') as request, reader.physical_owner(observer):
            response = request.return_value.__enter__.return_value
            response.status_code = 200
            response.headers = {}
            response.iter_content.return_value = [b'{"id":42}']
            self.assertEqual({'id': 42}, reader.api('/repos/owner/repo'))
        request_id = observer.started.call_args.args[0]
        self.assertRegex(request_id, r'^ghr_[a-f0-9]{32}$')
        self.assertEqual('GET', observer.started.call_args.kwargs['method'])
        self.assertEqual('/repos/owner/repo', observer.started.call_args.kwargs['path'])
        observer.finished.assert_called_once()
        self.assertEqual(request_id, observer.finished.call_args.args[0])
        self.assertEqual(200, observer.finished.call_args.kwargs['status'])
        self.assertTrue(observer.finished.call_args.kwargs['success'])

        observer.started.side_effect = PermissionError('stale graph lease')
        observer.finished.reset_mock()
        with patch('requests.request') as request, reader.physical_owner(observer), self.assertRaises(PermissionError):
            reader.api('/user')
        request.assert_not_called()
        observer.finished.assert_not_called()

    def test_graph_artifact_redirect_and_storage_download_share_the_real_owner(self):
        self.config['github-official'] = self.connection('graph-artifact-credential')
        reader = self.backend.graph_reader()
        observer = SimpleNamespace(context=Mock(side_effect=lambda role, path: nullcontext({'status': None})))
        redirect = Mock(status_code=302, headers={
            'Location': 'https://fixture.blob.core.windows.net/object?private-signature=fixture'})
        redirect.__enter__ = Mock(return_value=redirect)
        redirect.__exit__ = Mock(return_value=False)
        storage = Mock(status_code=200, headers={})
        storage.iter_content.return_value = [b'graph-artifact']
        storage.__enter__ = Mock(return_value=storage)
        storage.__exit__ = Mock(return_value=False)
        with reader.physical_owner(observer), patch(
                'v14.engineering_release_checks.requests.get', side_effect=[redirect, storage]):
            self.assertEqual(b'graph-artifact', reader.download_graph_artifact('owner/repo', 7, 32))
        path = '/repos/owner/repo/actions/artifacts/7/zip'
        self.assertEqual([('ARTIFACT_REDIRECT', path), ('ARTIFACT_DOWNLOAD', path)],
                         [call.args for call in observer.context.call_args_list])

    def test_authenticated_identity_joins_rotated_credential_to_exhausted_account(self):
        self.config['github-official'] = self.connection('original-quota-credential')
        self.backend.github_governor = GitHubApiGovernor(clock=lambda: 0.0, wall=lambda: 1_800_000_000)
        with patch('requests.request') as request:
            response = request.return_value.__enter__.return_value
            response.status_code = 200
            response.iter_content.return_value = [b'{"id":42}']
            response.headers = {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '1',
                                'X-RateLimit-Reset': '1800000600'}
            self.assertEqual({'id': 42}, self.backend.api('/user'))
            self.config['github-official'] = self.connection('replacement-quota-credential')
            response.headers['X-RateLimit-Remaining'] = '0'
            self.assertEqual({'id': 42}, self.backend.api('/user'))
            request.reset_mock()
            for token in ('original-quota-credential', 'replacement-quota-credential'):
                self.config['github-official'] = self.connection(token)
                with self.assertRaises(GitHubApiRateWait) as caught:
                    self.backend.api('/repos/owner/repo')
                self.assertFalse(caught.exception.dispatched)
            request.assert_not_called()
            self.config['github-official'] = self.connection('independent-quota-credential')
            response.headers['X-RateLimit-Remaining'] = '2'
            response.iter_content.return_value = [b'{"id":99}']
            self.assertEqual({'id': 99}, self.backend.api('/user'))
            self.assertEqual({'id': 99}, self.backend.api('/repos/owner/repo'))
            self.assertEqual(2, request.call_count)

    def test_graph_reader_accepts_explicit_read_only_flags_but_preserves_lockdown_and_host_restrictions(self):
        reader = self.backend.graph_reader()
        for config in (
            {'env': {'GITHUB_TOKEN': 'read-secret', 'GITHUB_READ_ONLY': 'true'}},
            {'env': {'GITHUB_TOKEN': 'read-secret', 'GITHUB_READ_ONLY': True}},
            self.connection(args=['stdio', '--read-only']),
            self.connection(args=['--read-only=true']),
            self.connection(args=['run', '-e', 'GITHUB_READ_ONLY=1', 'github-server'])
        ):
            self.config['github-official'] = config
            with self.subTest(config=config):
                self.assertTrue(reader.available())
                self.assertFalse(self.backend.available())
        self.config['github-official'] = self.connection()
        with patch.dict(os.environ, {'GITHUB_READ_ONLY': 'true'}):
            self.assertTrue(reader.available())
            self.assertFalse(self.backend.available())
        for config in (
            {'env': {'GITHUB_TOKEN': 'read-secret', 'GITHUB_LOCKDOWN_MODE': 'true'}},
            {'env': {'GITHUB_TOKEN': 'read-secret', 'GITHUB_READ_ONLY': 'invalid'}},
            {'env': {'GITHUB_TOKEN': 'read-secret', 'GITHUB_HOST': 'https://github.enterprise.test'}},
            self.connection(args=['--lockdown-mode']),
            self.connection(args=['run', '-e', 'GITHUB_LOCKDOWN_MODE=true', 'github-server'])
        ):
            self.config['github-official'] = config
            with self.subTest(config=config):
                self.assertFalse(reader.available())
                self.assertFalse(self.backend.available())
        self.config['github-official'] = self.connection()
        with patch.dict(os.environ, {'GITHUB_LOCKDOWN_MODE': 'true'}):
            self.assertFalse(reader.available())

    def test_graph_reader_does_not_replace_missing_ambiguous_conflicting_or_disabled_selection(self):
        reader = self.backend.graph_reader()
        for configs in (
            {}, {'web-search': self.connection()},
            {'github-official': self.connection(), 'github-codefirst': self.connection('another-secret')},
            {'github-official': self.connection(disabled=True)},
            {'github-official': {'env': {'GITHUB_TOKEN': 'first', 'GITHUB_PERSONAL_ACCESS_TOKEN': 'second'}}}
        ):
            self.config.clear()
            self.config.update(configs)
            with self.subTest(configs=configs), patch('requests.request') as request:
                self.assertFalse(reader.available())
                with self.assertRaises(ValueError):
                    reader.api('/user')
                request.assert_not_called()
        self.config.clear()
        self.config['github-official'] = self.connection()
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'missing',
                                     'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'other-dedicated-secret'}):
            self.assertFalse(reader.available())


class EngineeringBackendTests(unittest.TestCase):
    def test_no_content_response_and_disjoint_observed_timing_are_retained(self):
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = Mock(return_value='fixture-token')
        backend.record_evidence = Mock(return_value='receipt-id')
        with patch('v14.engineering_backend.requests.request') as request:
            response = request.return_value.__enter__.return_value
            response.status_code = 204
            response.headers = {}
            self.assertIsNone(backend.api('/repos/owner/repo/subscription', job=self.job))
            response.iter_content.assert_not_called()
        observed = backend.record_evidence.call_args.args[1]
        self.assertTrue(observed['success'])
        self.assertIsNone(observed['result'])
        for key in ('queue_wait_ms', 'preparation_ms', 'dispatch_preparation_ms', 'transport_and_decode_ms'):
            self.assertGreaterEqual(observed[key], 0)
        self.assertEqual(self.job['id'], observed['job_id'])

    def test_dispatched_transport_failures_keep_job_timing_and_observed_http_status(self):
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = Mock(return_value='fixture-token')
        backend.record_evidence = Mock(return_value='receipt-id')
        path = '/repos/owner/repo'
        for status, failure, code in (
            (None, requests.Timeout('signed-url-private-fixture'), 'GITHUB_TRANSPORT_TIMEOUT'),
            (200, requests.exceptions.ChunkedEncodingError('signed-url-private-fixture'), 'GITHUB_TRANSPORT_INTERRUPTED'),
        ):
            with self.subTest(status=status), patch('v14.engineering_backend.requests.request') as request:
                backend.record_evidence.reset_mock()
                if status is None:
                    request.side_effect = failure
                else:
                    response = request.return_value.__enter__.return_value
                    response.status_code = status
                    response.headers = {}
                    response.iter_content.side_effect = failure
                with self.assertRaises(type(failure)) as error:
                    backend.api(path, job=self.job)
                self.assertIs(failure, error.exception)
                request.assert_called_once()
                backend.record_evidence.assert_called_once()
                received_job, receipt = backend.record_evidence.call_args.args
                self.assertIs(self.job, received_job)
                self.assertEqual((self.job['id'], self.job['revision'], path, status, False),
                                 tuple(receipt[key] for key in ('job_id', 'revision', 'path', 'status', 'success')))
                self.assertEqual({'transport_error': code}, receipt['result'])
                self.assertNotIn('signed-url-private-fixture', json.dumps(receipt))
                for key in ('queue_wait_ms', 'preparation_ms', 'dispatch_preparation_ms', 'transport_and_decode_ms'):
                    self.assertGreaterEqual(receipt[key], 0)

    def test_transport_evidence_storage_failure_preserves_the_original_network_error(self):
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = Mock(return_value='fixture-token')
        backend.record_evidence = Mock(side_effect=ValueError('Job evidence capacity reached'))
        failure = requests.Timeout('unavailable')
        with patch('v14.engineering_backend.requests.request', side_effect=failure), \
                self.assertLogs('v14.engineering_backend', level='WARNING'), self.assertRaises(requests.Timeout) as error:
            backend.api('/repos/owner/repo', job=self.job)
        self.assertIs(failure, error.exception)

    def test_unusable_physical_responses_keep_private_safe_timing_and_distinct_identities(self):
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = Mock(return_value='fixture-token')
        backend.record_evidence = Mock(return_value='receipt-id')
        identifiers = set()
        for payload in ([b'not-json private-content-fixture'], [b'large-private-content' * 300000]):
            with self.subTest(oversized=len(payload[0]) > 4 * 1024 * 1024), \
                    patch('v14.engineering_backend.requests.request') as request:
                backend.record_evidence.reset_mock()
                response = request.return_value.__enter__.return_value
                response.status_code = 200
                response.headers = {}
                response.iter_content.return_value = payload
                with self.assertRaises(ValueError):
                    backend.api('/repos/owner/repo', job=self.job)
                backend.record_evidence.assert_called_once()
                receipt = backend.record_evidence.call_args.args[1]
                self.assertEqual({'response_error': 'GITHUB_RESPONSE_UNUSABLE'}, receipt['result'])
                self.assertEqual((self.job['id'], 200, False),
                                 tuple(receipt[key] for key in ('job_id', 'status', 'success')))
                self.assertRegex(receipt['physical_request_id'], r'^ghr_[a-f0-9]{32}$')
                identifiers.add(receipt['physical_request_id'])
                for key in ('queue_wait_ms', 'preparation_ms', 'dispatch_preparation_ms', 'transport_and_decode_ms'):
                    self.assertGreaterEqual(receipt[key], 0)
                self.assertNotIn('private-content', json.dumps(receipt))
        self.assertEqual(2, len(identifiers))

    def test_api_waiter_cannot_dispatch_after_its_job_deadline(self):
        backend = GitHubEngineeringBackend(SimpleNamespace(LLAMA_BASE='http://localhost:8080'))
        backend.token = lambda: 'queue-deadline-fixture'
        backend.record_evidence = Mock()
        waiting = threading.Event()
        backend.github_governor = GitHubApiGovernor(clock=lambda: (waiting.set(), time.monotonic())[1])
        now = [1000.0]
        job = {'id': 'deadline-test', 'state': 'READ', 'deadline': 1001.0, 'data': {},
               'request': {'repository': 'owner/repo'}}
        with patch('v14.engineering_backend.time.time', side_effect=lambda: now[0]), \
                patch('v14.engineering_backend.requests.request') as request, ThreadPoolExecutor(max_workers=1) as pool:
            response = request.return_value.__enter__.return_value
            response.status_code = 200
            response.iter_content.return_value = [b'{}']
            with backend.github_governor.lease('queue-deadline-fixture'):
                waiting.clear()
                future = pool.submit(backend.api, '/repos/owner/repo', 'GET', None, job)
                self.assertTrue(waiting.wait(2), 'request must reach the account queue')
                now[0] = 1002.0
            with self.assertRaises(InterruptedError):
                future.result(timeout=2)
            request.assert_not_called()
            backend.record_evidence.assert_not_called()

    def setUp(self):
        self.runtime = SimpleNamespace(LLAMA_BASE='http://localhost:8080')
        self.backend = GitHubEngineeringBackend(self.runtime)
        self.backend.identity = lambda job: {'id': 1, 'login': 'owner'}
        self.job = {'id': 'eng_test', 'principal': 'owner', 'revision': 1, 'state': 'CI', 'deadline': time.time() + 1000,
                    'created_at': 1000, 'request': {'repository': 'owner/repo', 'branch': 'feature/job', 'base': 'main', 'model': 'local', 'objective': 'Fix tests'},
                    'data': {'pr': 7, 'head_sha': 'a' * 40, 'actor_id': 1}}
        self.check = {'name': 'Required verification', 'status': 'COMPLETED', 'conclusion': 'SUCCESS', 'isRequired': True}
        self.pr = {'id': 'PR_7', 'state': 'OPEN', 'mergeQueue': None, 'mergeQueueEntry': None, 'isInMergeQueue': False, 'headRefOid': 'a' * 40, 'baseRefOid': 'b' * 40,
                   'headRefName': 'feature/job', 'baseRefName': 'main', 'headRepository': {'nameWithOwner': 'owner/repo'},
                   'isDraft': False, 'mergeable': 'MERGEABLE', 'mergeStateStatus': 'CLEAN', 'reviewDecision': 'APPROVED'}
        self.rules = []
        self.pages = [[self.check]]
        self.requests = []
        self.backend.api = self.api

    def api(self, path, method='GET', body=None, job=None, text=False, *, page_info=None):
        self.requests.append((path, method, body))
        if path == '/repos/owner/repo':
            return {'permissions': {'pull': True, 'push': True}}
        if path.startswith('/repos/owner/repo/rules/branches/main?'):
            return self.rules
        if path == '/graphql':
            page = int(body['variables']['after'] or 0)
            pr = copy.deepcopy(self.pr)
            pr['baseRef'] = {'name': pr['baseRefName'], 'target': {'oid': pr['baseRefOid']},
                             'branchProtectionRule': pr.pop('classic', None)}
            nodes = [dict({'id': str(page * 100 + i), '__typename': 'CheckRun'}, **row)
                     for i, row in enumerate(self.pages[page])]
            pr['commits'] = {'nodes': [{'commit': {'oid': pr['headRefOid'], 'statusCheckRollup': {'contexts': {
                'totalCount': sum(map(len, self.pages)), 'nodes': nodes,
                'pageInfo': {'hasNextPage': page < len(self.pages) - 1, 'endCursor': str(page + 1)}}}}}]}
            return {'data': {'repository': {'pullRequest': pr, 'viewerPermission': 'ADMIN'}}}
        if '/files?' in path:
            return [{'filename': 'earlier_fix.kt'}, {'filename': 'current_fix.kt'}]
        if path.endswith('/pulls/7'):
            return {'head': {'sha': self.pr['headRefOid']}, 'base': {'sha': self.pr['baseRefOid'], 'ref': self.pr['baseRefName']}, 'state': 'open', 'changed_files': 2}
        raise AssertionError(path)

    def test_shared_android_gateway_check_contract(self):
        fixture = json.loads((Path(__file__).resolve().parents[1] / 'contracts/github-ci-eligibility-v1.json').read_text())
        for case in fixture['cases']:
            with self.subTest(case=case['name']):
                self.pages = [{key: value for key, value in case.items() if key != 'passed'}]
                self.pages = [self.pages + [dict(self.check, name="baseline")]]
                self.backend.failure_logs = Mock(return_value=[])
                result = self.backend.inspect(self.job)
                self.assertEqual(case['passed'], result['requested_validation_passed'])
                self.assertTrue(result['github_permits_merging'])

    def test_terminal_ci_blockers_are_not_polled_as_pending(self):
        for conclusion in ('STARTUP_FAILURE', 'ACTION_REQUIRED', 'SKIPPED', 'NEUTRAL'):
            with self.subTest(conclusion=conclusion):
                self.pages = [[dict(self.check, conclusion=conclusion)]]
                observed = self.backend.inspect(self.job)
                self.assertEqual('BLOCKED', observed['ci_verdict'])
                self.assertTrue(observed['checks_blocked'])
                self.assertFalse(observed['checks_passed'])

    def test_token_rotation_preserves_account_memory_namespace(self):
        backend = GitHubEngineeringBackend(self.runtime)
        backend.api = Mock(return_value={'id': 42, 'login': 'owner'})
        backend.token = Mock(return_value='first')
        self.job['data']['actor_id'] = 42
        backend.identity(self.job)
        original = self.job['data']['permission_scope']
        backend.token = Mock(return_value='rotated')
        backend.identity(self.job)
        self.assertEqual(original, self.job['data']['permission_scope'])

    def test_actual_policy_parser_paginates_and_includes_whole_pr_diff(self):
        self.pages = [[dict(self.check, name='check_' + str(i)) for i in range(100)], [self.check]]
        result = self.backend.inspect(self.job)
        self.assertTrue(EngineeringSupervisor.readiness(result))
        self.assertEqual(101, len(result['checks']))
        self.assertEqual(['earlier_fix.kt', 'current_fix.kt'], result['changed_files'])
        self.assertEqual(3, sum(path == '/graphql' for path, _, _ in self.requests))

    def test_inspection_returns_revision_bound_change_review(self):
        self.job['request']['review_scope_paths'] = ['current_fix.kt']
        observed = self.backend.inspect(self.job)
        review = observed['change_review']
        self.assertEqual(observed['head_sha'], review['head_sha'])
        self.assertEqual(2, review['observed_files'])
        self.assertEqual(2, review['subsystems'][0]['files'])
        self.assertEqual([{'path': 'earlier_fix.kt'}], review['scope_review']['examples'])

    def test_ten_thousand_checks_bind_terminal_producer_and_public_receipt(self):
        from v14.engineering_check_inventory import public_inventory_receipt

        self.rules = [{'type': 'required_status_checks', 'parameters': {
            'required_status_checks': [{'context': self.check['name'], 'integration_id': 17}]}}]
        self.pages = [[dict(self.check, name=f'optional-{page}-{i}', isRequired=False)
                       for i in range(100)] for page in range(100)]
        self.pages[-1][-1] = dict(self.check, checkSuite={'app': {'databaseId': 29}})
        self.assertFalse(EngineeringSupervisor.readiness(self.backend.inspect(self.job)))
        self.pages[-1][-1] = dict(self.check, checkSuite={'app': {'databaseId': 17}})
        result = self.backend.inspect(self.job)
        self.assertTrue(EngineeringSupervisor.readiness(result))
        self.job['data']['readiness'] = result
        inventory = result['check_inventory']
        receipt = public_inventory_receipt(self.job)
        self.assertEqual((10000, 100), (receipt['observed_count'], receipt['pages']))
        self.assertEqual(128, len(result['checks']))
        for field, value in [('context_count', 9999), ('graphql_pages', 99)]:
            with patch.dict(inventory, {field: value}):
                self.assertIsNone(public_inventory_receipt(self.job))
        inventory.pop('graphql_pages')
        inventory['completeness']['pages'] = 99
        self.assertIsNone(public_inventory_receipt(self.job))
        self.pages.append([self.check])
        with self.assertRaisesRegex(ValueError, 'Invalid or changing check inventory'):
            self.backend.inspect(self.job)

    def test_accepted_check_outside_preview_invalidates_earlier_success(self):
        name = self.check['name']
        self.job['request']['acceptance'] = [{'checks': [name]}]
        for status, conclusion, field in [('IN_PROGRESS', 'SUCCESS', 'pending_names'),
                                          ('COMPLETED', 'FAILURE', 'rejected_names'),
                                          ('COMPLETED', 'ACTION_REQUIRED', 'rejected_names')]:
            with self.subTest(status=status, conclusion=conclusion):
                self.pages = [[dict(self.check, name=f'optional-{page}-{i}', isRequired=False)
                               for i in range(100)] for page in range(2)]
                self.pages.append([self.check, dict(self.check, status=status, conclusion=conclusion)])
                with patch.object(self.backend, "failure_logs", return_value=[]):
                    result = self.backend.inspect(self.job)
                self.assertFalse(result['checks_passed'])
                self.assertEqual([name], result['check_inventory'][field])
                self.assertNotIn(name, [row['name'] for row in result['checks']])

    def test_1001_checks_preserve_last_page_acceptance_with_bounded_preview(self):
        self.pages = [[dict(self.check, name=f'optional-{page}-{i}', isRequired=False)
                       for i in range(100)] for page in range(10)] + [[self.check]]
        self.job['request']['acceptance'] = [{'checks': ['Required verification']}]
        result = self.backend.inspect(self.job)
        self.assertTrue(EngineeringSupervisor.readiness(result))
        self.assertEqual(1001, result['check_inventory']['context_count'])
        self.assertEqual(11, result['check_inventory']['graphql_pages'])
        self.assertEqual(129, len(result['checks']))
        self.assertEqual('Required verification', result['checks'][-1]['name'])
        receipt = result['check_inventory']['completeness']
        self.assertEqual('COMPLETE', receipt['status'])
        self.assertEqual(('owner/repo', 7, result['head_sha'], result['base_sha']),
                         tuple(receipt[key] for key in ('repository', 'pr', 'head_sha', 'base_sha')))
        self.assertEqual((1001, 1001, 11), tuple(receipt[key] for key in ('expected_count', 'observed_count', 'pages')))
        self.assertRegex(receipt['contexts_sha256'], r'^[0-9a-f]{64}$')
        self.pages[-2][-1] = dict(self.pages[-2][-1], name='changed-outside-the-preview')
        changed = self.backend.inspect(self.job)
        self.assertEqual(result['checks'], changed['checks'])
        self.assertNotEqual(receipt['contexts_sha256'], changed['check_inventory']['completeness']['contexts_sha256'])
        self.pages[-1] = [dict(self.check, conclusion='FAILURE')]
        self.backend.failure_logs = Mock(return_value=[])
        self.assertEqual('FAILED', self.backend.inspect(self.job)['ci_verdict'])

    def test_explicit_aggregate_state_cannot_be_overridden_by_green_rows(self):
        from v14.engineering_check_inventory import collect

        api = self.api
        state = 'FAILURE'

        def with_rollup_state(path, *args, **kwargs):
            result = api(path, *args, **kwargs)
            if path == '/graphql':
                result['data']['repository']['pullRequest']['commits']['nodes'][0]['commit']['statusCheckRollup']['state'] = state
            return result

        self.backend.api = with_rollup_state
        # The contradiction must be retained even when the selected check is
        # outside the bounded preview.
        self.pages = [[dict(self.check, name=f'optional-{page}-{i}', isRequired=False)
                       for i in range(100)] for page in range(10)] + [[self.check]]
        for state in ('FAILURE', 'ERROR', 'PENDING', 'EXPECTED'):
            with self.subTest(state=state):
                _, inventory = collect(self.backend, self.job)
                self.assertEqual(1001, inventory['context_count'])
                self.assertEqual(state, inventory['rollup_state'])
                self.assertTrue(inventory['aggregate_conflict'])
                self.assertFalse(inventory['checks_passed'])
        state = 'SUCCESS'
        _, inventory = collect(self.backend, self.job)
        self.assertFalse(inventory['aggregate_conflict'])
        self.assertTrue(inventory['checks_passed'])
        state = 'PENDING'
        observed = self.backend.inspect(self.job)
        self.assertEqual('PENDING', observed['ci_verdict'])
        self.assertEqual('REVALIDATE_EXACT_PR_CI', observed['recovery_action'])
        self.assertFalse(observed['requested_validation_passed'])
        self.assertFalse(EngineeringSupervisor.readiness(observed))
        state = 'UNRECOGNIZED'
        with self.assertRaisesRegex(ValueError, 'Unrecognized CI aggregate state'):
            collect(self.backend, self.job)

    def test_in_progress_check_does_not_project_or_repair_old_conclusion(self):
        from v14.engineering_check_inventory import collect

        for conclusion in ('SUCCESS', 'FAILURE', 'CANCELLED', 'STARTUP_FAILURE'):
            with self.subTest(conclusion=conclusion):
                self.pages = [[dict(self.check, status='IN_PROGRESS', conclusion=conclusion)]]
                _, inventory = collect(self.backend, self.job)
                self.assertFalse(inventory['checks_passed'])
                self.assertEqual('IN_PROGRESS', inventory['checks'][0]['status'])
                self.assertEqual([], inventory['failed_names'])
                self.assertEqual(0, inventory['blocked_count'])
        self.job['request']['acceptance'] = [{'checks': [self.check['name']]}]
        self.pages = [[dict(self.check, name=f'optional-{page}-{i}', isRequired=False)
                       for i in range(100)] for page in range(2)] + [
                           [dict(self.check, status='IN_PROGRESS', conclusion='SUCCESS')]]
        _, inventory = collect(self.backend, self.job)
        self.assertFalse(inventory['checks_passed'])
        self.assertEqual(128, len(inventory['checks']))
        self.assertNotIn(self.check['name'], [row['name'] for row in inventory['checks']])

    def test_expected_status_context_remains_pending(self):
        from v14.engineering_check_inventory import collect

        self.pages = [[{'__typename': 'StatusContext', 'context': self.check['name'],
                        'state': 'EXPECTED', 'isRequired': True}]]
        _, inventory = collect(self.backend, self.job)
        self.assertFalse(inventory['checks_passed'])
        self.assertEqual(0, inventory['blocked_count'])
        self.assertEqual(1, inventory['required_check_policy']['counts']['pending'])
        self.assertEqual('EXPECTED', inventory['checks'][0]['status'])

    def test_empty_check_inventory_differs_from_unavailable_rollup(self):
        self.pages = [[]]
        empty = self.backend.inspect(self.job)['check_inventory']['completeness']
        self.assertEqual('COMPLETE', empty['status'])
        self.assertEqual((0, 0, 1), tuple(empty[key] for key in ('expected_count', 'observed_count', 'pages')))
        api = self.api

        def missing(path, *args, **kwargs):
            value = api(path, *args, **kwargs)
            if path == '/graphql':
                value['data']['repository']['pullRequest']['commits']['nodes'][0]['commit']['statusCheckRollup'] = None
            return value

        self.backend.api = missing
        unknown = self.backend.inspect(self.job)['check_inventory']['completeness']
        self.assertEqual('ROLLUP_UNAVAILABLE', unknown['status'])
        self.assertIsNone(unknown['expected_count'])
        self.assertIsNone(unknown['contexts_sha256'])

    def test_rules_and_classic_producers_must_each_have_matching_success(self):
        name = self.check['name']
        self.rules = [{'type': 'required_status_checks', 'parameters': {
            'required_status_checks': [{'context': name, 'integration_id': 17}]}}]
        self.pr['classic'] = {'id': 'classic', 'requiresStatusChecks': True,
                              'requiredStatusChecks': [{'context': name, 'app': {'databaseId': 29}}]}
        self.pages = [[dict(self.check, checkSuite={'app': {'databaseId': 29}})]]
        result = self.backend.inspect(self.job)
        self.assertFalse(EngineeringSupervisor.readiness(result))
        self.assertEqual([{'name': name, 'app_id': 17}], result['check_inventory']['unsatisfied_requirements'])
        self.pages[0].append(dict(self.check, checkSuite={'app': {'databaseId': 17}}))
        self.assertTrue(EngineeringSupervisor.readiness(self.backend.inspect(self.job)))

    def test_hidden_classic_policy_cannot_be_overridden_by_empty_visible_rules(self):
        from v14.engineering_check_inventory import PublicationPolicyUnavailable, require_current_draft
        self.pr['isDraft'] = True
        calls = []

        def limited(path, *args, **kwargs):
            calls.append(path)
            if path.endswith('/protection'):
                response = requests.Response()
                response.status_code = 403
                raise requests.HTTPError(response=response)
            result = self.api(path, *args, **kwargs)
            if path == '/graphql':
                result['data']['repository']['viewerPermission'] = 'READ'
            return result

        self.backend.api = limited
        snapshot = self.backend.inspect(self.job)
        self.assertEqual('RESTORE_BRANCH_POLICY_VISIBILITY', snapshot['recovery_action'])
        self.assertFalse(EngineeringSupervisor.readiness(snapshot))
        with self.assertRaises(PublicationPolicyUnavailable):
            require_current_draft(self.backend, self.job, snapshot)
        self.assertEqual(2, sum('/rules/branches/main?' in path for path in calls))
        self.assertEqual(2, sum(path.endswith('/branches/main/protection') for path in calls))
        self.assertFalse(any('/files?' in path for path in calls))

    def test_unobservable_policy_keeps_clean_pr_blocked(self):
        api = self.api
        def denied(path, *args, **kwargs):
            if '/rules/branches/' in path:
                response = requests.Response()
                response.status_code = 403
                raise requests.HTTPError(response=response)
            return api(path, *args, **kwargs)
        self.backend.api = denied
        result = self.backend.inspect(self.job)
        self.assertFalse(EngineeringSupervisor.readiness(result))
        self.assertEqual('RESTORE_BRANCH_POLICY_VISIBILITY', result['recovery_action'])

    def test_single_page_green_checks_block_when_rules_visibility_is_lost(self):
        api = self.api
        policy_reads = []

        def loses_access(path, *args, **kwargs):
            if '/rules/branches/' in path:
                policy_reads.append(path)
                if len(policy_reads) == 2:
                    response = requests.Response()
                    response.status_code = 403
                    raise requests.HTTPError(response=response)
            return api(path, *args, **kwargs)

        self.backend.api = loses_access
        result = self.backend.inspect(self.job)
        self.assertEqual(2, len(policy_reads))
        self.assertEqual(1, result['check_inventory']['graphql_pages'])
        self.assertTrue(result['check_inventory']['first_page_revalidated'])
        self.assertFalse(result['check_inventory']['policy_observed'])
        self.assertFalse(EngineeringSupervisor.readiness(result))
        self.assertEqual('RESTORE_BRANCH_POLICY_VISIBILITY', result['recovery_action'])
        self.assertFalse(any('/files?' in path for path, _, _ in self.requests))

    def test_successful_required_check_with_an_unidentified_producer_blocks_promotion(self):
        name = self.check['name']
        self.rules = [{'type': 'required_status_checks', 'parameters': {
            'required_status_checks': [{'context': name, 'integration_id': 17}]}}]
        self.pages = [[dict(self.check, checkSuite={'app': {'databaseId': 17}}), self.check]]
        self.pr['isDraft'] = True
        result = self.backend.inspect(self.job)
        self.assertEqual('UNOBSERVED', result['check_inventory']['required_check_policy']['state'])
        self.assertEqual('BLOCKED', result['ci_verdict'])
        self.assertEqual('RESTORE_BRANCH_POLICY_VISIBILITY', result['recovery_action'])
        self.assertFalse(result['checks_passed'])
        self.assertFalse(any('/files?' in path for path, _, _ in self.requests))

    def test_draft_promotion_rereads_exact_revisions_and_policy_before_dispatch(self):
        self.pr['isDraft'] = True
        self.job['data']['readiness'] = self.backend.inspect(self.job)
        writes = []
        denied = False
        baseline = dict(self.pr)

        def observe_or_promote(path, method='GET', body=None, job=None, **kwargs):
            if denied and '/rules/branches/' in path:
                response = requests.Response()
                response.status_code = 403
                raise requests.HTTPError(response=response)
            if path == '/graphql' and body['query'].startswith('mutation'):
                writes.append(body['variables'])
                return {'data': {'markPullRequestReadyForReview': {'pullRequest': {'isDraft': False}}}}
            return self.api(path, method, body, job, **kwargs)

        self.backend.api = observe_or_promote
        denied = True
        with self.assertRaisesRegex(ValueError, 'verified branch policy'):
            self.backend.step(self.job, 'PROMOTE')
        denied = False
        for changed in ({'headRefOid': 'c' * 40}, {'baseRefOid': 'd' * 40}, {'id': 'other'},
                        {'state': 'CLOSED'}, {'isDraft': False}):
            self.pr = dict(baseline, **changed)
            with self.subTest(changed=changed), self.assertRaisesRegex(ValueError, 'same open draft'):
                self.backend.step(self.job, 'PROMOTE')
        self.assertEqual([], writes)
        self.pr = baseline
        self.assertEqual({'promoted': True}, self.backend.step(self.job, 'PROMOTE'))
        self.assertEqual([{'id': 'PR_7'}], writes)

    def test_duplicate_check_identity_and_disappearing_rollup_fail_closed(self):
        self.pages = [[dict(self.check, id='same')], [dict(self.check, id='same')]]
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            self.backend.inspect(self.job)
        def missing(path, *args, **kwargs):
            response = self.api(path, *args, **kwargs)
            if path == '/graphql' and args[1]['variables']['after']:
                response['data']['repository']['pullRequest']['commits']['nodes'][0]['commit']['statusCheckRollup'] = None
            return response
        self.backend.api = missing
        with self.assertRaisesRegex(ValueError, 'disappeared'):
            self.backend.inspect(self.job)

    def test_offline_changed_files_do_not_grant_merge_readiness(self):
        with patch('v14.pull_file_inventory.collect', return_value=(['one', 'two'], {
                'observed_unique': 2, 'expected': 2, 'complete': False, 'base_sha': self.pr['baseRefOid'], 'head_sha': self.pr['headRefOid'],
                'remote_revision_revalidated': False, 'local_inventory_complete': True,
                'source': 'APPROVED_GIT_MIRROR_OFFLINE'})):
            result = self.backend.inspect(self.job)
        self.assertFalse(EngineeringSupervisor.readiness(result))
        self.assertEqual('REVALIDATE_EXACT_PR_WHEN_GITHUB_RETURNS', result['recovery_action'])
        self.assertIn('merge remains blocked', result['message'])
        self.assertEqual(['one', 'two'], result['changed_files'])

    def test_repository_policy_and_requested_validation_remain_independent(self):
        name = self.check['name']
        self.rules = [{'type': 'required_status_checks', 'parameters': {
            'required_status_checks': [{'context': name, 'integration_id': 17}]}}]
        required = dict(self.check, checkSuite={'app': {'databaseId': 17}})
        optional = dict(self.check, name='notification', isRequired=False, conclusion='CANCELLED')
        self.backend.failure_logs = Mock(return_value=[])
        for conclusion in ('SUCCESS', 'SKIPPED', 'NEUTRAL'):
            with self.subTest(conclusion=conclusion):
                self.pages = [[optional, dict(required, conclusion=conclusion)]]
                observed = self.backend.inspect(self.job)
                policy = observed['check_inventory']['required_check_policy']
                self.assertEqual(('SATISFIED', 1, 0, []), (policy['state'], policy['counts']['accepted'],
                                 policy['missing_count'], policy['blockers']))
                self.assertFalse(observed['requested_validation_passed'])
                self.assertFalse(EngineeringSupervisor.readiness(observed))
        self.pages = [[dict(required, checkSuite={'app': {'databaseId': 19}})]]
        policy = self.backend.inspect(self.job)['check_inventory']['required_check_policy']
        self.assertEqual(('PENDING', [{'name': name, 'app_id': 17}]), (policy['state'], policy['missing']))
        self.pages = [[required, dict(required, conclusion='FAILURE', checkSuite={'app': {'databaseId': 19}})]]
        observed = self.backend.inspect(self.job)
        policy = observed['check_inventory']['required_check_policy']
        self.assertEqual(('SATISFIED', 1, 0), (policy['state'], policy['counts']['accepted'], policy['counts']['failed']))
        self.assertFalse(observed['requested_validation_passed'])
        self.pages = [[dict(required, conclusion='FAILURE')]]
        policy = self.backend.inspect(self.job)['check_inventory']['required_check_policy']
        self.assertEqual(('FAILED', 1, name), (policy['state'], policy['counts']['failed'], policy['blockers'][0]['name']))

    def test_missing_skipped_unknown_and_pending_checks_never_grant_readiness(self):
        for checks in ([], [dict(self.check, conclusion='SKIPPED')], [dict(self.check, isRequired=None)], [dict(self.check, conclusion=None, status='IN_PROGRESS')]):
            with self.subTest(checks=checks):
                self.pages = [checks]
                self.assertFalse(EngineeringSupervisor.readiness(self.backend.inspect(self.job)))
        self.pages = [[self.check]]
        for key, value in [('mergeStateStatus', 'BLOCKED'), ('reviewDecision', 'REVIEW_REQUIRED'), ('isDraft', True), ('mergeable', 'CONFLICTING')]:
            with self.subTest(key=key):
                old = self.pr[key]
                self.pr[key] = value
                self.assertFalse(EngineeringSupervisor.readiness(self.backend.inspect(self.job)))
                self.pr[key] = old

    def test_retargeted_pr_or_changed_head_during_paging_is_rejected(self):
        for key, value in [('baseRefName', 'another'), ('headRefName', 'another'), ('headRepository', {'nameWithOwner': 'someone/fork'})]:
            original = self.pr[key]
            self.pr[key] = value
            with self.assertRaises(ValueError):
                self.backend.inspect(self.job)
            self.pr[key] = original
        self.pages = [[self.check], [self.check]]
        def moved(*args, **kwargs):
            if any(path == '/graphql' for path, _, _ in self.requests):
                self.pr['headRefOid'] = 'c' * 40
            return self.api(*args, **kwargs)
        self.requests.clear()
        self.backend.api = moved
        with self.assertRaises(ValueError):
            self.backend.inspect(self.job)

    def queue_fixture(self):
        self.backend.api = self.api
        from v14.engineering import approval_evidence
        self.rules = [{'type': 'merge_queue'}]
        self.pr.update(mergeQueue={'id': 'q', 'configuration': {'mergeMethod': 'SQUASH'}})
        evidence = self.backend.inspect(self.job)
        self.assertTrue(EngineeringSupervisor.readiness(evidence))
        self.assertFalse(evidence['github_permits_merging'])
        self.job.update(state='MERGE', approval={'principal': 'owner', 'repository': 'owner/repo', 'pr': 7,
            'head_sha': 'a' * 40, 'base_sha': 'b' * 40, 'evidence_digest': approval_evidence(evidence)})
        self.rest = {'number': 7, 'node_id': 'PR_7', 'draft': False, 'state': 'open', 'merged': False,
                     'head': {'sha': 'a' * 40, 'ref': 'feature/job', 'repo': {'full_name': 'owner/repo'}},
                     'base': {'sha': 'b' * 40, 'ref': 'main', 'repo': {'full_name': 'owner/repo'}}}
        self.entry = {'id': 'entry', 'state': 'QUEUED', 'mergeQueue': {'id': 'q'},
                      'pullRequest': {'id': 'PR_7', 'headRefOid': 'a' * 40}}
        self.backend.api = Mock(side_effect=[self.rest, {'data': {'enqueuePullRequest': {'mergeQueueEntry': self.entry}}}])
        return evidence

    def test_queue_submission_observes_exact_entry_then_confirms_destination(self):
        from v14.engineering_merge_queue import submit, observe
        receipt = submit(self.backend, self.job, self.queue_fixture())
        self.assertNotIn('merge_sha', receipt)
        self.assertEqual(2, self.backend.api.call_count)
        path, method, body, _ = self.backend.api.call_args.args
        self.assertEqual(('/graphql', 'POST', {'id': 'PR_7', 'head': 'a' * 40}), (path, method, body['variables']))
        self.assertIn('expectedHeadOid:$head', body['query'])
        self.job['data'].update(receipt)
        self.pr.update(isInMergeQueue=True, mergeQueueEntry=self.entry)
        self.backend.api = self.api
        current = self.backend.inspect(self.job)
        self.backend.inspect = Mock(return_value=current)
        self.backend.api = Mock(return_value=self.rest)
        self.assertEqual({'queue_state': 'QUEUED'}, observe(self.backend, self.job))
        self.rest.update(state='closed', merged=True, merge_commit_sha='c' * 40)
        self.backend.ref = Mock(return_value='c' * 40)
        self.assertEqual('c' * 40, observe(self.backend, self.job)['merge_sha'])
        self.assertTrue(all(len(call.args) == 1 for call in self.backend.api.call_args_list))

    def test_queue_refuses_retargeting_changed_approval_and_foreign_entry(self):
        from v14.engineering_merge_queue import submit
        evidence = self.queue_fixture()
        self.job['approval']['head_sha'] = 'f' * 40
        with self.assertRaises(ValueError):
            submit(self.backend, self.job, evidence)
        self.backend.api.assert_not_called()
        evidence = self.queue_fixture()
        self.rest['base']['sha'] = 'f' * 40
        with self.assertRaises(ValueError):
            submit(self.backend, self.job, evidence)
        self.assertEqual(1, self.backend.api.call_count)
        evidence = self.queue_fixture()
        self.entry['mergeQueue']['id'] = 'other'
        with self.assertRaises(ValueError):
            submit(self.backend, self.job, evidence)
        self.assertEqual(2, self.backend.api.call_count)

    def test_queue_never_replays_a_disappeared_entry_or_accepts_unreachable_merge(self):
        from v14.engineering_merge_queue import submit, observe
        receipt = submit(self.backend, self.job, self.queue_fixture())
        self.job['data'].update(receipt)
        self.backend.api = Mock(return_value=self.rest)
        self.backend.inspect = Mock(return_value={'check_inventory': {'merge_queue': {'status': 'REQUIRED'}}})
        with self.assertRaisesRegex(ValueError, 'resubmission'):
            observe(self.backend, self.job)
        self.rest.update(state='closed', merged=True, merge_commit_sha='c' * 40)
        self.backend.ref = Mock(return_value='e' * 40)
        with self.assertRaisesRegex(ValueError, 'destination'):
            observe(self.backend, self.job)
        self.assertTrue(all(len(call.args) == 1 for call in self.backend.api.call_args_list))

    def test_queue_required_by_ruleset_blocks_direct_merge_after_successful_checks(self):
        self.pages = [[self.check]]
        self.rules = [{'type': 'merge_queue'}]
        observed = self.backend.inspect(self.job)
        self.assertTrue(observed['requested_validation_passed'])
        self.assertEqual('REQUIRED', observed['check_inventory']['merge_queue']['status'])
        self.assertEqual('USE_CONFIGURED_MERGE_QUEUE', observed['recovery_action'])
        self.assertFalse(EngineeringSupervisor.readiness(observed))
        self.backend.api = Mock(side_effect=AssertionError('No direct mutation allowed'))
        with self.assertRaises(ValueError):
            self.backend.merge(self.job, observed)
        self.backend.api.assert_not_called()

    def test_legacy_or_mismatched_queue_receipt_cannot_reach_mutation(self):
        self.pages = [[self.check]]
        observed = self.backend.inspect(self.job)
        queue = observed['check_inventory']['merge_queue']
        self.assertTrue(queue['direct_merge_permitted'])
        with patch.object(self.backend, 'identity', side_effect=AssertionError('Dispatched with invalid evidence')):
            for invalid in [None, dict(queue, base_sha='f' * 40), dict(queue, status='ENQUEUED')]:
                with self.subTest(receipt=invalid), self.assertRaises(ValueError):
                    self.backend.merge(self.job, dict(observed, check_inventory={'merge_queue': invalid}))

    def test_queue_receipt_requires_matching_queue_pr_and_head(self):
        self.pages = [[self.check]]
        queue = {'id': 'queue-main'}
        entry = {'id': 'entry', 'state': 'AWAITING_CHECKS', 'mergeQueue': queue,
                 'pullRequest': {'id': self.pr['id'], 'headRefOid': self.pr['headRefOid']}}
        self.pr.update(mergeQueue=queue, mergeQueueEntry=entry, isInMergeQueue=True)
        observed = self.backend.inspect(self.job)
        self.assertEqual('OBSERVE_MERGE_QUEUE', observed['recovery_action'])
        self.assertEqual('AWAITING_CHECKS', observed['check_inventory']['merge_queue']['entry_state'])
        entry['pullRequest']['headRefOid'] = 'c' * 40
        changed = self.backend.inspect(self.job)
        self.assertEqual('UNOBSERVED', changed['check_inventory']['merge_queue']['status'])
        self.assertFalse(changed['policy_verified'])

    def test_failed_checks_use_real_logs_for_the_exact_head(self):
        self.pages = [[dict(self.check, conclusion='FAILURE')]]
        self.backend.failure_logs = Mock(return_value=[{'run_id': 1, 'job_id': 2, 'excerpt': 'compiler error'}])
        result = self.backend.inspect(self.job)
        self.assertTrue(result['checks_failed'])
        self.assertFalse(result['checks_passed'])
        self.assertEqual('compiler error', result['failure_logs'][0]['excerpt'])
        self.backend.failure_logs.assert_called_once_with(self.job, [])

    def test_lost_diagnostic_log_access_preserves_verified_failed_check(self):
        self.pages = [[dict(self.check, conclusion='FAILURE')]]
        response = requests.Response()
        response.status_code = 404
        self.backend.failure_logs = Mock(side_effect=requests.HTTPError(response=response))
        result = self.backend.inspect(self.job)
        self.assertTrue(result['checks_failed'])
        self.assertFalse(result['checks_passed'])
        self.assertEqual([], result['failure_logs'])
        self.assertEqual(404, result['failure_log_http_status'])

    def test_branch_race_prevents_ref_write_and_unapproved_patch_cannot_publish(self):
        self.job['state'] = 'COMMIT'
        self.job['data'].update(review={'approved': False}, changes=[], summary='Fix')
        with self.assertRaises(ValueError):
            self.backend.step(self.job, 'COMMIT')
        self.job['data']['review']['approved'] = True
        self.backend.ref = Mock(return_value='d' * 40)
        with self.assertRaises(ValueError):
            self.backend.step(self.job, 'COMMIT')
        self.assertFalse(any(method != 'GET' for _, method, _ in self.requests))

    def test_model_context_includes_only_exact_pins_and_matching_ci_runs(self):
        self.backend.model_executor = Mock(return_value={'choices': [{'finish_reason': 'stop',
            'message': {'content': '{"approved":true,"issues":[]}'}}]})
        self.job['data'].update(base_sha='b' * 40, ci={'head_sha': 'a' * 40,
            'failure_logs': [{'run_id': 19}, {'run_id': 19}, {'run_id': 0}]})
        self.backend.model(self.job, 'independent reviewer', {'diff': 'change'})
        payload = self.backend.model_executor.call_args[0][2]
        context = json.loads(payload['messages'][1]['content'])['repository_context']
        self.assertEqual(('owner/repo', 'b' * 40, 'a' * 40, 7, 19),
            tuple(context[key] for key in ('repository', 'base_sha', 'head_sha', 'pull_number', 'workflow_run_id')))
        self.job['data']['ci']['head_sha'] = 'c' * 40
        self.backend.model(self.job, 'independent reviewer', {'diff': 'change'})
        context = json.loads(self.backend.model_executor.call_args[0][2]['messages'][1]['content'])['repository_context']
        self.assertIsNone(context['workflow_run_id'])
        self.assertEqual([], context['workflow_run_ids'])

    def test_inference_reuses_gateway_admission_and_has_no_tools_or_merge_authority(self):
        self.backend.model_executor = Mock(return_value={'choices': [{'finish_reason': 'stop', 'message': {'content': '{"approved":true,"issues":[]}'}}]})
        self.backend.model(self.job, 'independent reviewer', {'diff': 'change'})
        args, _ = self.backend.model_executor.call_args
        self.assertEqual('selected-model reviewer', args[1])
        self.assertFalse(args[3].is_set())
        self.assertNotIn('tools', args[2])
        self.assertFalse(args[2]['cache_prompt'])
        self.assertNotIn('max_tokens', args[2])
        self.backend.cancelled = lambda job_id: True
        self.assertTrue(args[3].is_set())

    def test_read_retry_backoff_observes_job_cancellation_and_deadline(self):
        for stop in ('cancel', 'deadline'):
            with self.subTest(stop=stop):
                backend = GitHubEngineeringBackend(self.runtime)
                backend.identity = Mock(return_value={'id': 1})
                job = copy.deepcopy(self.job)
                job['data']['plan'] = {'paths': ['file.py']}
                backend.tree = Mock(return_value={'file.py': {'sha': 'a' * 40, 'mode': '100644'}})
                backend.journal = SimpleNamespace(open=Mock(return_value={}), save=Mock())
                cancelled = threading.Event()
                backend.cancelled = lambda job_id: cancelled.is_set()
                attempts = []
                def read(*args, **kwargs):
                    self.assertIn('/git/blobs/', args[0])
                    attempts.append(1)
                    if stop == 'cancel':
                        cancelled.set()
                    else:
                        job['deadline'] = time.time() - 1
                    raise TimeoutError('injected transport failure')
                backend.api = read
                with patch('v14.batch.retry_delay', return_value=120), ThreadPoolExecutor(1) as pool:
                    result = pool.submit(backend.step, job, 'READ')
                    try:
                        with self.assertRaises(InterruptedError):
                            result.result(timeout=2)
                    finally:
                        backend.stopping.set()
                self.assertEqual([1], attempts)
                backend.journal.save.assert_not_called()

    def test_read_cooldown_reuses_the_saved_batch_after_the_job_revision_changes(self):
        contents = {'first.py': 'already read', 'second.py': 'temporarily limited'}
        tree = {path: {'sha': blob_sha(value), 'mode': '100644'} for path, value in contents.items()}
        by_sha = {tree[path]['sha']: value for path, value in contents.items()}
        receipts = {}
        journal = SimpleNamespace(
            open=lambda principal, job_id, batch_id, plan, binding: copy.deepcopy(receipts.get(batch_id, {})),
            save=lambda principal, job_id, batch_id, value: receipts.update({batch_id: copy.deepcopy(value)})
        )
        job = copy.deepcopy(self.job)
        job['state'] = 'READ'
        job['request']['source_sha'] = job['data']['head_sha']
        job['data'].update(plan={'paths': ['outdated.py']}, ci={'checks_failed': True})
        limited_sha = tree['second.py']['sha']
        calls = []

        def backend(waiting):
            client = GitHubEngineeringBackend(self.runtime)
            client.identity = Mock(return_value={'id': job['data']['actor_id']})
            client.tree = Mock(return_value=tree)
            client.model = Mock(return_value={'paths': list(contents)})
            client.journal = journal

            def read(path, **kwargs):
                sha = path.rsplit('/', 1)[1]
                calls.append(sha)
                if waiting and sha == limited_sha:
                    response = requests.Response()
                    response.status_code = 429
                    response.headers['Retry-After'] = '600'
                    raise requests.HTTPError('fixture cooldown', response=response)
                content = by_sha[sha].encode()
                return {'encoding': 'base64', 'size': len(content), 'content': base64.b64encode(content).decode()}

            client.api = read
            return client

        first = backend(waiting=True)
        with self.assertRaises(requests.HTTPError) as failure:
            first.step(job, 'READ')
        self.assertEqual(429, failure.exception.response.status_code)
        first.model.assert_called_once()
        progress = job['data']['source_read_progress']
        self.assertEqual('WAITING', progress['state'])
        self.assertEqual(1, progress['completed_count'])
        self.assertEqual(1, progress['remaining_count'])
        self.assertEqual(['first.py'], progress['completed_paths'])
        self.assertEqual('second.py', progress['deferred_reads'][0]['path'])
        self.assertEqual(429, progress['deferred_reads'][0]['http_status'])
        self.assertEqual({'first.py'}, set(job['data']['files']))
        batch_id, saved = next(iter(receipts.items()))
        saved['1']['error']['retry_at'] = 0

        resumed = json.loads(json.dumps(job))
        resumed['revision'] += 1
        second = backend(waiting=False)
        result = second.step(resumed, 'READ')
        second.model.assert_not_called()
        self.assertEqual([batch_id], list(receipts))
        self.assertEqual(1, calls.count(tree['first.py']['sha']))
        self.assertEqual(2, calls.count(limited_sha))
        self.assertEqual(contents, {path: value['content'] for path, value in result['files'].items()})
        self.assertEqual(2, result['initial_source_acquisitions'])
        from v14.batch import digest
        self.assertEqual({digest([job['request']['source_sha'], path]) for path in contents}, set(result['initial_source_paths']))

    def test_source_transport_cooldown_resumes_exact_batch_without_forging_rate_limit(self):
        from v14.batch import BatchTransportWait
        contents = {'good.py': 'already verified', 'slow.py': 'transient source'}
        tree = {path: {'sha': blob_sha(value), 'mode': '100644'} for path, value in contents.items()}
        by_sha = {tree[path]['sha']: value for path, value in contents.items()}
        job = copy.deepcopy(self.job)
        job['state'] = 'READ'
        job['data']['plan'] = {'paths': list(contents)}
        saved, calls = {}, []
        def client(failing):
            backend = GitHubEngineeringBackend(self.runtime)
            backend.identity = Mock(return_value={'id': 1})
            backend.tree = Mock(return_value=tree)
            backend.journal = SimpleNamespace(
                open=lambda principal, job_id, batch_id, plan, binding: copy.deepcopy(saved.get(batch_id, {})),
                save=lambda principal, job_id, batch_id, value: saved.update({batch_id: copy.deepcopy(value)}))
            def read(path, **kwargs):
                sha = path.rsplit('/', 1)[1]
                calls.append(sha)
                if failing and sha == tree['slow.py']['sha']:
                    response = requests.Response()
                    response.status_code = 503
                    response.headers['Retry-After'] = '600'
                    raise requests.HTTPError(response=response)
                raw = by_sha[sha].encode()
                return {'encoding': 'base64', 'size': len(raw), 'content': base64.b64encode(raw).decode()}
            backend.api = read
            # Keep the test focused on batch recovery, without requiring a
            # live local mirror or permission endpoint after the source failure.
            backend.local_source_fallback = lambda job, error, *args, **kwargs: (_ for _ in ()).throw(error)
            return backend
        with self.assertRaises(BatchTransportWait) as caught:
            client(True).step(job, 'READ')
        self.assertEqual(503, caught.exception.response.status_code)
        self.assertGreaterEqual(caught.exception.retry_after_seconds, 590)
        progress = job['data']['source_read_progress']
        self.assertEqual('WAITING', progress['state'])
        self.assertEqual(['good.py'], progress['completed_paths'])
        self.assertEqual(503, progress['deferred_reads'][0]['http_status'])
        self.assertEqual(1, progress['remaining_count'])
        batch_id, rows = next(iter(saved.items()))
        self.assertEqual('BATCH_READ_TRANSPORT_DEFERRED', rows['1']['error']['code'])
        rows['1']['error']['retry_at'] = 0
        resumed = json.loads(json.dumps(job))
        resumed['revision'] += 1
        result = client(False).step(resumed, 'READ')
        self.assertEqual([batch_id], list(saved))
        self.assertEqual(contents, {path: row['content'] for path, row in result['files'].items()})
        self.assertEqual(1, calls.count(tree['good.py']['sha']))
        self.assertEqual(2, calls.count(tree['slow.py']['sha']))
        self.assertEqual('COMPLETE', result['source_read_progress']['state'])

    def test_authorization_denial_blocks_synthesis_and_transport_retry_with_partial_receipts(self):
        contents = {'good.py': 'observed', 'denied.py': 'denied', 'slow.py': 'retry later'}
        tree = {path: {'sha': blob_sha(value), 'mode': '100644'} for path, value in contents.items()}
        by_sha = {tree[path]['sha']: value for path, value in contents.items()}
        backend = GitHubEngineeringBackend(self.runtime)
        backend.identity = Mock(return_value={'id': 1})
        backend.tree = Mock(return_value=tree)
        backend.journal = SimpleNamespace(open=Mock(return_value={}), save=Mock())
        backend.model = Mock()
        job = copy.deepcopy(self.job)
        job['state'] = 'READ'
        job['request']['task_scope'] = 'read'
        job['data']['plan'] = {'paths': list(contents)}
        def read(path, **kwargs):
            sha = path.rsplit('/', 1)[1]
            if sha == tree['good.py']['sha']:
                raw = by_sha[sha].encode()
                return {'encoding': 'base64', 'size': len(raw), 'content': base64.b64encode(raw).decode()}
            response = requests.Response()
            response.status_code = 403 if sha == tree['denied.py']['sha'] else 503
            if response.status_code == 503:
                response.headers['Retry-After'] = '600'
            raise requests.HTTPError(response=response)
        backend.api = read
        backend.local_source_fallback = lambda job, error, *args, **kwargs: (_ for _ in ()).throw(error)
        result = backend.step(job, 'READ')
        self.assertTrue(result['source_read_blocked'])
        progress = result['source_read_progress']
        self.assertEqual('PARTIAL', progress['state'])
        self.assertEqual(1, progress['completed_count'])
        self.assertEqual(2, progress['remaining_count'])
        self.assertEqual(403, progress['failed_reads'][0]['http_status'])
        self.assertEqual(503, progress['deferred_reads'][0]['http_status'])
        self.assertFalse(result['scope_verification']['delivered'])
        backend.model.assert_not_called()

    def test_log_excerpt_keeps_actual_failure_tail_with_a_download_bound(self):
        response = Mock()
        response.iter_content.return_value = iter([b'old lines\n' * 40000, b'ACTUAL BUILD FAILURE'])
        text = self.backend.read_response(response, True)
        self.assertTrue(text.endswith('ACTUAL BUILD FAILURE'))
        self.assertLess(len(text), 257 * 1024)

    def test_existing_symlink_cannot_be_overwritten_as_a_new_text_file(self):
        tree = {'linked': {'sha': 'f' * 40, 'mode': '120000'}}
        with self.assertRaises(ValueError):
            prepare_changes({'changes': [{'path': 'linked', 'content': 'replacement', 'expected_blob_sha': None}]}, {}, tree)

    def test_token_account_change_blocks_mutation_before_dispatch(self):
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = lambda: 'not-a-real-token'
        backend.record_evidence = Mock()
        response = Mock(status_code=200, headers={})
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        response.iter_content.return_value = iter([json.dumps({'id': 99}).encode()])
        with patch('v14.engineering_backend.requests.get', return_value=response), patch('v14.engineering_backend.requests.request') as write:
            with self.assertRaisesRegex(ValueError, 'account changed'):
                backend.api('/repos/owner/repo/git/refs', 'POST', {}, self.job)
            write.assert_not_called()
        backend.record_evidence.assert_called_once()
        observed = backend.record_evidence.call_args.args[1]
        self.assertEqual(('ACTOR_CHECK', '/user', 200, False, self.job['id']),
                         tuple(observed[key] for key in ('request_role', 'path', 'status', 'success', 'job_id')))
        self.assertGreaterEqual(observed['transport_and_decode_ms'], 0)
        self.assertNotIn('result', observed)
        self.assertNotIn('latest_evidence', self.job['data'])
