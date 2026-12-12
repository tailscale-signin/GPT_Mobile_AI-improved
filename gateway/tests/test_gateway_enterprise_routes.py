"""Production Enterprise transport/identity behavior with controlled local responses.

These fixtures do not establish qualification against a live Enterprise server.
"""
from contextlib import nullcontext
import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from urllib.parse import urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.repository_validation import check_mirror, git_environment, repository_name
from v14.code_graph.engine import Graph, snapshot_fingerprint
from v14.code_graph.extract import extract
from v14.code_graph.hierarchy import source
from v14.code_graph.index_jobs import GraphIndexJobs
from v14.code_graph.service import GraphService
from v14.engineering import validate_request
from v14.engineering_backend import GitHubEngineeringBackend, ReadOnlyGraphGitHub, blob_sha
from v14.engineering_release_checks import download_github_artifact
from v14.engineering_source import prepare_source
from v14.github_api_governor import GitHubApiGovernor, GitHubApiRateWait
from v14.github_collection import Inventory, next_query
from v14.github_origins import GitHubOrigins, PUBLIC_GITHUB, accepts_storage_url, require_policy_origin, storage_hosts


HOST = 'git.example.test:8443'
ORIGINS = GitHubOrigins.from_endpoint(HOST)
TOKEN = 'enterprise-fixture-credential'


def response(value, status=200, headers=None):
    observed = Mock(status_code=status, headers=headers or {})
    observed.__enter__ = Mock(return_value=observed)
    observed.__exit__ = Mock(return_value=False)
    observed.iter_content.return_value = [json.dumps(value).encode()] if not isinstance(value, bytes) else [value]
    return observed


def governor():
    return SimpleNamespace(lease=lambda *args, **kwargs: nullcontext(), observe=Mock(), bind_account=Mock())


class EnterpriseOriginTests(unittest.TestCase):
    def test_public_defaults_and_explicit_enterprise_roots_are_canonical(self):
        for configured in (None, '', 'github.com', 'https://api.github.com', 'https://github.com:443/'):
            self.assertEqual(PUBLIC_GITHUB, GitHubOrigins.from_endpoint(configured))
        for configured in (HOST, 'https://' + HOST, 'https://' + HOST + '/api/v3/'):
            selected = GitHubOrigins.from_endpoint(configured)
            self.assertEqual(ORIGINS, selected)
            self.assertEqual('https://' + HOST + '/api/v3/user', selected.api_url('/user'))
            self.assertEqual('https://' + HOST + '/api/graphql', selected.api_url('/graphql'))
            self.assertEqual('https://' + HOST + '/owner/repo.git', selected.repository_url('owner/repo'))
        self.assertEqual('git.example.test', GitHubOrigins.from_endpoint('https://GIT.EXAMPLE.TEST:443').host)

    def test_origins_reject_credential_urls_paths_and_ambiguous_authorities(self):
        for value in ('http://git.example.test', 'https://secret@git.example.test', 'https://@git.example.test',
                      'https://git.example.test?destination=other', 'https://git.example.test/#fragment',
                      'https://git.example.test/owner/repo', 'https://git.example.test:0',
                      'https://git.example.test:65536', 'https://git.example.test.', 'git.example.test\n',
                      'https://git.example.test\\@elsewhere', 'https://github.com:8443', 'https://api.github.com/api/v3'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                GitHubOrigins.from_endpoint(value)

    def test_relative_resources_cannot_escape_enterprise_api_root(self):
        for value in ('https://elsewhere.test/user', '//elsewhere.test/user', '/../../user', '/%2e%2e/user',
                      '/%252e%252e/user', '/%25252e%25252e/user', '/%2525252e%2525252e/user',
                      '/repos/owner/repo/../user', '/repos\\other', '/user#fragment', '/graphql?query=mutation',
                      '/user\r\nHeader:value', '/' + 'x' * 8192):
            with self.subTest(value=value), self.assertRaises(ValueError):
                ORIGINS.api_url(value)
        self.assertEqual(ORIGINS.rest + '/repos/owner/repo/issues?state=open', ORIGINS.api_url('/repos/owner/repo/issues?state=open'))

    def test_task_saved_identity_and_policy_must_agree_on_host(self):
        request = {'github_host': HOST}
        ORIGINS.require_request(request, {'github_host': HOST})
        for candidate, saved in (({}, {}), ({'github_host': 'other.test'}, {}), (request, {'github_host': 'github.com'})):
            with self.subTest(candidate=candidate, saved=saved), self.assertRaises(PermissionError):
                ORIGINS.require_request(candidate, saved)
        require_policy_origin({'github_host': HOST}, request)
        with self.assertRaises(ValueError):
            require_policy_origin({}, request)
        with self.assertRaises(ValueError):
            require_policy_origin({'github_host': HOST}, {})

    def test_storage_hops_require_exact_operator_origin_and_cannot_include_credentials(self):
        approved = storage_hosts('https://objects.example.test:9443')
        for target in ('https://' + HOST + '/storage/object?sig=fixture',
                       'https://objects.example.test:9443/object?sig=fixture',
                       'https://fixture.blob.core.windows.net/object'):
            self.assertTrue(accepts_storage_url(target, ORIGINS, approved), target)
        for target in ('https://objects.example.test/object', 'https://objects.example.test.attacker.invalid/object',
                       'https://@objects.example.test:9443/object', 'http://objects.example.test:9443/object',
                       'https://objects.example.test:9443/object#fragment'):
            self.assertFalse(accepts_storage_url(target, ORIGINS, approved), target)
        self.assertFalse(accepts_storage_url('https://objects.example.test:9443/object', PUBLIC_GITHUB, approved))


class EnterpriseBackendTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_HOST': HOST,
                                     'GATEWAY_ENGINEERING_GITHUB_TOKEN': TOKEN}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.configuration = {}
        self.backend = GitHubEngineeringBackend(SimpleNamespace(load_mcp_config=lambda: self.configuration))
        self.backend.github_governor = governor()
        self.job = {'id': 'eng_fixture', 'state': 'READ', 'deadline': time.time() + 60,
                    'request': {'github_host': HOST, 'repository': 'owner/repo', 'branch': 'work', 'task_scope': 'read'},
                    'data': {'head_sha': 'a' * 40}}

    def test_enterprise_credentials_are_unavailable_to_legacy_public_consumers(self):
        self.assertEqual(TOKEN, self.backend.transport_token())
        self.assertEqual(TOKEN, self.backend.job_token(self.job))
        with self.assertRaises(PermissionError):
            self.backend.token()
        with self.assertRaises(PermissionError):
            GitHubEngineeringBackend.configured_credential(lambda: {})
        with self.assertRaises(PermissionError):
            self.backend.job_token(dict(self.job, request={'repository': 'owner/repo'}))

    def test_configuration_change_cannot_retarget_a_frozen_backend(self):
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_HOST': 'other.test'}):
            with patch('v14.engineering_backend.requests.request') as send, self.assertRaises(PermissionError):
                self.backend.api('/user')
            send.assert_not_called()

    def test_mcp_enterprise_token_requires_matching_explicit_host_and_preserves_read_only(self):
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'enterprise'}):
            self.configuration['enterprise'] = {'env': {'GITHUB_TOKEN': TOKEN, 'GITHUB_HOST': 'https://' + HOST}}
            self.assertEqual(TOKEN, self.backend.transport_token())
            for host in (None, 'github.com', 'other.test'):
                self.configuration['enterprise']['env'] = {'GITHUB_TOKEN': TOKEN}
                if host is not None:
                    self.configuration['enterprise']['env']['GITHUB_HOST'] = host
                with self.subTest(host=host), self.assertRaises(ValueError):
                    self.backend.transport_token()
            self.configuration['enterprise'] = {'env': {'GITHUB_TOKEN': TOKEN}, 'args': ['--gh-host', HOST, '--read-only']}
            self.assertEqual(TOKEN, self.backend.transport_token(read_only=True))
            with self.assertRaises(ValueError):
                self.backend.transport_token()
            self.configuration['enterprise']['disabled'] = True
            with self.assertRaises(ValueError):
                self.backend.transport_token(read_only=True)

    def test_rest_and_graphql_dispatch_keep_credentials_at_the_configured_api(self):
        info = {}
        with patch('v14.engineering_backend.requests.request', side_effect=[response({'id': 7}), response({'data': {}})]) as send:
            self.assertEqual({'id': 7}, self.backend.api('/user', job=self.job, page_info=info))
            self.backend.api('/graphql', 'POST', {'query': 'query { viewer { login } }'}, job=self.job, read_only=True)
        self.assertEqual([ORIGINS.rest + '/user', ORIGINS.graphql], [call.args[1] for call in send.call_args_list])
        self.assertEqual(ORIGINS.rest, info['api_origin'])
        for call in send.call_args_list:
            self.assertEqual('Bearer ' + TOKEN, call.kwargs['headers']['Authorization'])
            self.assertFalse(call.kwargs['allow_redirects'])

    def test_job_origin_conflict_fails_before_any_physical_request(self):
        for request, data in (({'repository': 'owner/repo'}, {}),
                              (dict(self.job['request'], github_host='other.test'), {}),
                              (self.job['request'], {'github_host': 'other.test'})):
            with self.subTest(request=request, data=data), patch('v14.engineering_backend.requests.request') as send, self.assertRaises(PermissionError):
                self.backend.api('/user', job=dict(self.job, request=request, data=data))
            send.assert_not_called()

    def test_artifacts_strip_github_credentials_before_operator_approved_storage(self):
        redirect = response({}, 302, {'Location': 'https://objects.example.test:9443/archive?signature=fixture'})
        with patch('v14.engineering_release_checks.requests.get', side_effect=[redirect, response(b'archive')]) as get:
            actual = download_github_artifact(TOKEN, self.backend.github_governor, '/repos/owner/repo', 7, 32,
                threading.Event(), origins=ORIGINS, approved_storage=('https://objects.example.test:9443',))
        self.assertEqual(b'archive', actual)
        self.assertEqual(ORIGINS.rest + '/repos/owner/repo/actions/artifacts/7/zip', get.call_args_list[0].args[0])
        self.assertIn('Authorization', get.call_args_list[0].kwargs['headers'])
        self.assertNotIn('headers', get.call_args_list[1].kwargs)
        self.assertFalse(get.call_args_list[1].kwargs['allow_redirects'])
        redirect.headers['Location'] = 'https://unapproved.example.test/archive'
        with patch('v14.engineering_release_checks.requests.get', return_value=redirect) as get, self.assertRaises(ValueError):
            download_github_artifact(TOKEN, self.backend.github_governor, '/repos/owner/repo', 7, 32,
                threading.Event(), origins=ORIGINS)
        self.assertEqual(1, get.call_count)

    def test_log_redirect_to_same_enterprise_host_is_an_unauthenticated_storage_hop(self):
        redirect = response({}, 302, {'Location': 'https://' + HOST + '/signed-log?signature=fixture'})
        with patch('v14.engineering_backend.requests.request', return_value=redirect), \
                patch('v14.engineering_backend.requests.get', return_value=response(b'job log')) as get:
            self.assertEqual('job log', self.backend.api('/repos/owner/repo/actions/jobs/1/logs', text=True, job=self.job))
        self.assertNotIn('headers', get.call_args.kwargs)
        self.assertFalse(get.call_args.kwargs['allow_redirects'])

    def qualification(self, *, actor=7, viewer=7, version='3.20.1', errors=None):
        return [response({'installed_version': version}), response({'id': actor, 'login': 'engineer'}),
                response({'data': {'viewer': {'databaseId': viewer, 'login': 'engineer'}}, **({'errors': errors} if errors else {})})]

    def test_qualification_verifies_version_rest_and_graphql_account_without_mutation(self):
        with patch('v14.engineering_backend.requests.request', side_effect=self.qualification()) as send:
            receipt = self.backend.qualify_origin(self.job['request'])
        self.assertEqual([ORIGINS.rest + '/meta', ORIGINS.rest + '/user', ORIGINS.graphql], [call.args[1] for call in send.call_args_list])
        self.assertEqual(['GET', 'GET', 'POST'], [call.args[0] for call in send.call_args_list])
        self.assertTrue(send.call_args.kwargs['json']['query'].startswith('query '))
        self.assertEqual((HOST, 7, '3.20.1', False), tuple(receipt[key] for key in ('github_host', 'account_id', 'server_version', 'release_qualified')))
        self.assertNotIn(TOKEN, json.dumps(receipt))

    def test_qualification_rejects_wrong_version_account_and_graphql_errors(self):
        for change in ({'version': None}, {'version': 'arbitrary server'}, {'actor': True}, {'viewer': 8},
                       {'viewer': '7'}, {'errors': [{'message': 'unsupported'}]}):
            with self.subTest(change=change), patch('v14.engineering_backend.requests.request', side_effect=self.qualification(**change)), self.assertRaises(PermissionError):
                self.backend.qualify_origin(self.job['request'])

    def test_qualification_stops_a_mid_sequence_credential_rotation(self):
        reads = []
        def dispatch(method, url, **options):
            reads.append(url)
            os.environ['GATEWAY_ENGINEERING_GITHUB_TOKEN'] = 'changed-fixture-credential'
            return response({'installed_version': '3.20.1'})
        with patch('v14.engineering_backend.requests.request', side_effect=dispatch), self.assertRaises(PermissionError):
            self.backend.qualify_origin(self.job['request'])
        self.assertEqual([ORIGINS.rest + '/meta'], reads)

    def test_preflight_and_graph_access_execute_enterprise_qualification(self):
        proof = {'account_id': 7, 'github_host': HOST}
        with patch.object(self.backend, 'qualify_origin', return_value=proof) as qualify, \
                patch.object(self.backend, 'api', return_value={'permissions': {'pull': True}}):
            result = self.backend.preflight_access(self.job['request'])
        self.assertEqual(proof, result['github_qualification'])
        qualify.assert_called_once_with(self.job['request'])
        with patch.object(self.backend, 'qualify_origin', return_value=proof) as qualify:
            ReadOnlyGraphGitHub(self.backend).require_host(self.job['request'])
        qualify.assert_called_once_with(self.job['request'])


class EnterpriseBindingTests(unittest.TestCase):
    def test_pagination_accepts_only_configured_enterprise_api_root_and_original_filters(self):
        original = urlsplit('/repos/owner/repo/issues?state=open')
        def continuation(url):
            return next_query('<' + url + '>; rel="next"', original, [('state', 'open')], 100, 1, api_origin=ORIGINS.rest)
        for path in ('/repos/owner/repo/issues', '/repositories/42/issues'):
            self.assertEqual(('page', '2'), continuation(ORIGINS.rest + path + '?state=open&per_page=100&page=2'))
        valid = ORIGINS.rest + '/repos/owner/repo/issues?state=open&per_page=100&page=2'
        for target in (valid.replace(HOST, 'api.github.com'), valid.replace('/api/v3/', '/'),
                       valid.replace('state=open', 'state=closed'), valid.replace('/issues', '/pulls'),
                       valid.replace(HOST, 'other.test:8443')):
            with self.subTest(target=target), self.assertRaises(ValueError):
                continuation(target)

    def test_inventory_chain_cannot_reuse_equal_repository_revision_on_another_host(self):
        public = {'request': {'repository': 'owner/repo'}, 'data': {'head_sha': 'a' * 40, 'actor_id': 7}}
        enterprise = copy.deepcopy(public)
        enterprise['request']['github_host'] = HOST
        self.assertNotEqual(Inventory('/repos/owner/repo/issues', None, 100, 100, public).binding,
                            Inventory('/repos/owner/repo/issues', None, 100, 100, enterprise).binding)

    def test_account_quota_is_partitioned_by_host_and_shared_by_rotation_on_one_host(self):
        limited = GitHubApiGovernor(clock=lambda: 100.0, wall=lambda: 1_800_000_100.0)
        other = GitHubOrigins.from_endpoint('other.test')
        first, rotated, foreign = ORIGINS.pacing_identity('first'), ORIGINS.pacing_identity('rotated'), other.pacing_identity('first')
        limited.bind_account(first, 7, host=HOST)
        limited.bind_account(rotated, 7, host=HOST)
        limited.bind_account(foreign, 7, host=other.host)
        limited.observe(first, 200, {'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': '1800000200', 'X-RateLimit-Resource': 'core'})
        with self.assertRaises(GitHubApiRateWait), limited.lease(rotated):
            pass
        with limited.lease(foreign):
            pass
        self.assertNotEqual(ORIGINS.pacing_identity(TOKEN), other.pacing_identity(TOKEN))

    def test_graph_namespace_and_background_request_retain_exact_host(self):
        public = GraphService(None, SimpleNamespace())
        enterprise = GraphService(None, SimpleNamespace(origins=ORIGINS))
        other = GraphService(None, SimpleNamespace(origins=GitHubOrigins.from_endpoint('other.test')))
        values = {service.namespace('principal', 7, 'owner/repo', 'main') for service in (public, enterprise, other)}
        self.assertEqual(3, len(values))
        request = {'repository': 'owner/repo', 'branch': 'main', 'commit_sha': 'a' * 40, 'github_host': HOST}
        self.assertEqual(request, GraphIndexJobs._request(request))
        enterprise._index_jobs = SimpleNamespace(handle=Mock())
        with self.assertRaises(PermissionError):
            enterprise.execute('principal', dict(request, github_host='other.test', action='index', background=True))
        enterprise._index_jobs.handle.assert_not_called()

    def test_graph_nodes_hierarchy_and_fingerprints_use_enterprise_source_identity(self):
        content = 'def source(): return 1\n'
        snapshot = {'schema_version': 1, 'repository': 'owner/repo', 'branch': 'main', 'sha': 'a' * 40,
                    'manifest': {'source.py': {'sha': blob_sha(content), 'size': len(content)}},
                    'fragments': {'source.py': extract('source.py', content)}}
        before = snapshot_fingerprint(snapshot)
        snapshot['github_host'] = HOST
        self.assertNotEqual(before, snapshot_fingerprint(snapshot))
        self.assertTrue(all(node['url'].startswith(ORIGINS.web + '/') for node in Graph(snapshot).nodes.values()))
        self.assertTrue(source(snapshot, 'source.py')['url'].startswith(ORIGINS.web + '/'))
        self.assertEqual(HOST, Graph(snapshot).metadata()['github_host'])

    def test_public_workflow_evidence_cannot_be_promoted_for_an_enterprise_snapshot(self):
        snapshot = {'repository': 'owner/repo', 'sha': 'a' * 40, 'github_host': HOST}
        payload = {'source': 'github_api', 'trusted': True, 'success': True, 'method': 'GET',
                   'path': '/repos/owner/repo/actions/runs/1',
                   'result': {'head_sha': 'a' * 40, 'status': 'completed', 'conclusion': 'success'}}
        note = {'receipt': {'payload': payload}}
        self.assertEqual('RECEIPT_LINKED_REVIEW_REQUIRED', GraphService.requirement_evidence(note, snapshot)['status'])
        payload['github_host'] = HOST
        self.assertEqual('LINKED_WORKFLOW_PASSED', GraphService.requirement_evidence(note, snapshot)['status'])

    def test_native_git_credentials_and_mirror_origin_are_host_bound(self):
        environment = git_environment(TOKEN, origins=ORIGINS)
        self.assertEqual('http.' + ORIGINS.web + '/.extraheader', environment['GIT_CONFIG_KEY_0'])
        self.assertNotIn(TOKEN, ORIGINS.repository_url('owner/repo'))
        self.assertEqual('owner/repo', repository_name(ORIGINS.repository_url('owner/repo'), origins=ORIGINS))
        with tempfile.TemporaryDirectory() as directory:
            mirror = Path(directory) / 'mirror.git'
            subprocess.run(['git', 'init', '--bare', '-q', str(mirror)], env=git_environment(), check=True)
            outputs = ['remote.origin.url=' + ORIGINS.repository_url('owner/repo'), 'true', ORIGINS.repository_url('owner/repo'), 'a' * 40]
            with patch('desktop.repository_validation.run', side_effect=outputs):
                check_mirror('git', 'owner/repo', mirror, origins=ORIGINS)
            outputs[2] = 'https://github.com/owner/repo.git'
            with patch('desktop.repository_validation.run', side_effect=outputs), self.assertRaises(ValueError):
                check_mirror('git', 'owner/repo', mirror, origins=ORIGINS)

    def test_source_fetch_uses_pinned_enterprise_git_url_and_scoped_auth_header(self):
        with tempfile.TemporaryDirectory() as directory:
            mirror = Path(directory) / 'mirror.git'
            mirror.mkdir()
            head, tree = 'a' * 40, 'b' * 40
            job = {'request': {'repository': 'owner/repo', 'github_host': HOST}, 'data': {'head_sha': head}, 'deadline': time.time() + 60}
            policy = ({'github_host': HOST}, mirror, None, [], [])
            with patch('v14.engineering_source.load_policy', return_value=policy), \
                    patch('v14.engineering_source.executable', return_value='git'), \
                    patch('v14.engineering_source.check_mirror') as check, \
                    patch('v14.engineering_source.run', side_effect=[ValueError('missing'), '', head, tree]) as run:
                self.assertEqual('VERIFIED', prepare_source(job, TOKEN, tree, threading.Event())['status'])
            fetch = run.call_args_list[1]
            self.assertEqual([ORIGINS.repository_url('owner/repo'), head], fetch.args[0][-2:])
            self.assertEqual('http.' + ORIGINS.web + '/.extraheader', fetch.kwargs['env']['GIT_CONFIG_KEY_0'])
            self.assertEqual(ORIGINS, check.call_args.kwargs['origins'])
            with patch('v14.engineering_source.load_policy', return_value=({}, mirror, None, [], [])), \
                    patch('v14.engineering_source.run') as run, self.assertRaises(ValueError):
                prepare_source(job, TOKEN, tree, threading.Event())
            run.assert_not_called()

    def test_request_wire_normalizes_host_without_allowing_an_unbounded_destination(self):
        request = {'repository': 'owner/repo', 'branch': 'work', 'base': 'main', 'objective': 'Read source',
                   'model': 'local', 'request_id': 'fixture', 'task_scope': 'read', 'chat_id': 1}
        accepted = validate_request(dict(request, github_host='https://' + HOST + '/api/v3'))
        self.assertEqual(HOST, accepted['github_host'])
        for host in (None, '', 'https://elsewhere.test/other-path'):
            with self.subTest(host=host), self.assertRaises(ValueError):
                validate_request(dict(request, github_host=host))


if __name__ == '__main__':
    unittest.main()
