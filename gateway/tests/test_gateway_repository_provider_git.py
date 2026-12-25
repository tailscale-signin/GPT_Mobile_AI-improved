"""Real native Git objects and push leases with a local test transport substrate."""
from copy import deepcopy
import os
from pathlib import Path
import subprocess
import unittest
import uuid

import test_gateway_repository_provider_mutations as mutation_fixture
from desktop.repository_validation import run
from v14.engineering_backend import blob_sha
from v14.repository_provider_access import digest
from v14.repository_provider_git import NativeProviderCandidate, git_environment, remote_url


class ProviderGitTests(unittest.TestCase):
    tearDown = mutation_fixture.ProviderMutationTests.tearDown
    response = staticmethod(mutation_fixture.ProviderMutationTests.response)
    transport = mutation_fixture.ProviderMutationTests.transport
    branch_record = mutation_fixture.ProviderMutationTests.branch_record
    write = mutation_fixture.ProviderMutationTests.write
    read = mutation_fixture.ProviderMutationTests.read

    def setUp(self):
        mutation_fixture.ProviderMutationTests.setUp(self)
        self.source_root = Path(self.temp.name) / 'seed'
        self.source_root.mkdir()
        self.remote = Path(self.temp.name) / 'remote.git'
        self.git(['init', '--quiet', str(self.source_root)])
        (self.source_root / 'src').mkdir()
        # Expected Git blob identities describe exact bytes on every host.
        (self.source_root / 'src' / 'main.py').write_bytes(b'print("before")\n')
        self.git(['-C', str(self.source_root), 'add', '.'])
        self.git(['-C', str(self.source_root), '-c', 'user.name=Fixture', '-c', 'user.email=fixture@localhost',
                  'commit', '--quiet', '-m', 'fixture parent'])
        self.git(['-C', str(self.source_root), 'branch', '-M', 'gateway/feature'])
        self.git(['clone', '--quiet', '--bare', str(self.source_root), str(self.remote)])
        self.sha = self.remote_head()
        for row in self.document['connections'].values():
            row['commit_branch_prefix'] = 'gateway/'
        self.access.request = self.provider_read
        self.mutations.native_factory = lambda root, row, token, guard: NativeProviderCandidate(root, row, token, guard,
                                                                                             runner=self.native_run)
        self.native_calls = []
        self.pushes = 0
        self.lose_push = False
        self.concurrent_push = False

    @staticmethod
    def git(args):
        result = subprocess.run(['git', *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                env=dict(os.environ, GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull), check=True)
        return result.stdout.decode().strip()

    def remote_head(self):
        return self.git(['--git-dir=' + str(self.remote), 'rev-parse', 'refs/heads/gateway/feature'])

    def provider_read(self, url, **kwargs):
        if url.endswith('/user'):
            return self.transport(url, **kwargs)
        self.calls.append((url, kwargs))
        if '/branches/' in url:
            provider = 'gitlab' if url.startswith('https://gitlab.com/') else 'bitbucket'
            return self.response(self.branch_record(provider, 'gateway/feature', self.remote_head()))
        self.fail('Unexpected provider Git HTTP read')

    def native_run(self, argv, **options):
        self.native_calls.append((list(argv), deepcopy(options['env'])))
        self.assertNotIn(self.environment['BITBUCKET_TEST_ACCESS'], str(argv))
        self.assertNotIn(self.environment['GITLAB_TEST_ACCESS'], str(argv))
        rewritten = [str(self.remote) if item.startswith(('https://bitbucket.org/', 'https://gitlab.com/')) else item
                     for item in argv]
        rewritten[1:1] = ['-c', 'protocol.file.allow=always']  # Only this test adapter permits its local repository.
        if 'push' in argv:
            self.pushes += 1
            self.assertEqual('DISPATCHED', self.mutations.get('tailnet:owner', self.operation_id)['state'])
            if self.concurrent_push:
                parent = self.remote_head()
                tree = self.git(['--git-dir=' + str(self.remote), 'rev-parse', parent + '^{tree}'])
                newer = self.git(['--git-dir=' + str(self.remote), '-c', 'user.name=Other', '-c', 'user.email=other@localhost',
                                  'commit-tree', tree, '-p', parent, '-m', 'concurrent worker'])
                self.git(['--git-dir=' + str(self.remote), 'update-ref', 'refs/heads/gateway/feature', newer, parent])
                self.other_head = newer
        result = run(rewritten, **options)
        if 'push' in argv and self.lose_push:
            raise ValueError('Simulated lost push result after the remote accepted it')
        return result

    def commit(self, connection='bitbucket-work', **fields):
        self.operation_id = fields.get('operation_id', str(uuid.uuid4()))
        request = dict(operation_id=self.operation_id, connection_revision=digest([connection, self.document['connections'][connection]]),
                       branch='gateway/feature', commit_sha=self.sha, message='Update the fixture',
                       changes=[{'path': 'src/main.py', 'content': 'print("after")\n',
                                 'expected_blob_sha': blob_sha('print("before")\n')}])
        request.update(fields)
        return self.client.post(self.path + '/' + connection + '/commits', headers=self.headers, json=request)

    def reconcile(self, connection='bitbucket-work'):
        return mutation_fixture.ProviderMutationTests.reconcile(self, connection)

    def test_bitbucket_native_commit_preserves_parent_and_exact_outgoing_blob(self):
        response = self.commit()
        self.assertEqual(200, response.status_code, response.text)
        value = response.json()
        self.assertEqual('VERIFIED', value['state'], value)
        self.assertEqual('COMMIT_ONLY', value['completion_scope'])
        self.assertEqual(value['candidate_sha'], self.remote_head())
        self.assertEqual(self.sha, self.git(['--git-dir=' + str(self.remote), 'rev-parse', self.remote_head() + '^']))
        self.assertEqual('print("after")', self.git(['--git-dir=' + str(self.remote), 'show', self.remote_head() + ':src/main.py']))
        self.assertEqual(1, self.pushes)
        push = next(argv for argv, _ in self.native_calls if 'push' in argv)
        self.assertIn('--force-with-lease=refs/heads/gateway/feature:' + self.sha, push)
        self.assertIn('--atomic', push)
        self.assertFalse(list((Path(self.temp.name) / 'provider-candidates').iterdir()))

    def test_gitlab_uses_its_own_native_origin_and_account_credential(self):
        response = self.commit('gitlab-work')
        self.assertEqual('VERIFIED', response.json()['state'], response.text)
        networks = [(argv, env) for argv, env in self.native_calls if 'fetch' in argv or 'push' in argv]
        self.assertTrue(networks)
        for argv, env in networks:
            self.assertIn('https://gitlab.com/org/sub/repo.git', argv)
            self.assertEqual('http.https://gitlab.com/org/sub/repo.git.extraheader', env['GIT_CONFIG_KEY_0'])
            self.assertNotIn('GIT_CONFIG_VALUE_0', {key: value for key, value in env.items() if key.startswith('GITHUB')})

    def test_real_concurrent_native_push_preserves_other_worker_commit(self):
        self.concurrent_push = True
        response = self.commit()
        self.assertEqual('UNKNOWN', response.json()['state'], response.text)
        self.assertEqual(self.other_head, self.remote_head())
        self.assertFalse(self.reconcile().json()['remote_state_verified'])
        self.assertEqual(1, self.pushes)

    def test_lost_native_push_result_reconciles_without_reexecuting_git(self):
        self.lose_push = True
        response = self.commit()
        value = response.json()
        self.assertEqual('UNKNOWN', value['state'], value)
        self.assertEqual(value['candidate_sha'], self.remote_head())
        calls = len(self.native_calls)
        reconciled = self.reconcile().json()
        self.assertEqual('VERIFIED', reconciled['state'], reconciled)
        self.assertTrue(reconciled['remote_state_verified'])
        self.assertFalse(reconciled['acknowledged'])
        self.assertEqual(calls, len(self.native_calls))
        self.assertEqual(1, self.pushes)

    def test_changed_blob_cannot_publish_even_when_branch_matches(self):
        response = self.commit(changes=[{'path': 'src/main.py', 'content': 'print("new")\n', 'expected_blob_sha': 'f' * 40}])
        self.assertEqual('BLOCKED', response.json()['state'], response.text)
        self.assertEqual('PROVIDER_SOURCE_IDENTITY_CHANGED', response.json()['error_code'])
        self.assertEqual(self.sha, self.remote_head())
        self.assertEqual(0, self.pushes)

    def test_create_and_delete_text_files_have_explicit_expected_source_identities(self):
        response = self.commit(changes=[{'path': 'src/main.py', 'content': None, 'expected_blob_sha': blob_sha('print("before")\n')},
                                       {'path': 'README.md', 'content': 'New source\n', 'expected_blob_sha': None}])
        self.assertEqual('VERIFIED', response.json()['state'], response.text)
        self.assertEqual('README.md', self.git(['--git-dir=' + str(self.remote), 'ls-tree', '--name-only', self.remote_head()]))

    def test_private_files_unsafe_paths_and_selected_token_are_not_published(self):
        for path in ('.env', '../outside.py', '.GIT/config'):
            with self.subTest(path=path):
                response = self.commit(changes=[{'path': path, 'content': 'private', 'expected_blob_sha': None}])
                self.assertIn(response.status_code, {400, 409})
        response = self.commit(changes=[{'path': 'src/main.py', 'content': self.environment['BITBUCKET_TEST_ACCESS'],
                                       'expected_blob_sha': blob_sha('print("before")\n')}])
        self.assertEqual('BLOCKED', response.json()['state'])
        self.assertEqual('PROVIDER_GENERATED_CREDENTIAL', response.json()['error_code'])
        self.assertEqual(0, self.pushes)

    def test_child_git_environment_contains_only_its_exact_repository_credential(self):
        row = self.document['connections']['bitbucket-work']
        with unittest.mock.patch.dict(os.environ, {'HTTP_PROXY': 'https://proxy.invalid', 'GIT_SSH_COMMAND': 'untrusted',
                                                  'UNRELATED_SECRET': 'unrelated'}):
            env = git_environment(Path(self.temp.name), row, self.environment['BITBUCKET_TEST_ACCESS'])
        self.assertNotIn('HTTP_PROXY', env)
        self.assertNotIn('GIT_SSH_COMMAND', env)
        self.assertNotIn('UNRELATED_SECRET', env)
        self.assertEqual('http.' + remote_url(row) + '.extraheader', env['GIT_CONFIG_KEY_0'])
        self.assertEqual(1, int(env['GIT_CONFIG_COUNT']))

    def test_native_commit_requires_specific_host_prefix_grant_before_git_or_http(self):
        self.assertEqual(403, self.commit(branch='main').status_code)
        self.document['connections']['bitbucket-work'].pop('commit_branch_prefix')
        self.assertEqual(403, self.commit().status_code)
        self.assertFalse(self.native_calls)
        self.assertFalse(self.calls)

    def test_same_commit_operation_never_rebuilds_or_repushes_after_success(self):
        operation_id = str(uuid.uuid4())
        first = self.commit(operation_id=operation_id).json()
        self.assertEqual('VERIFIED', first['state'], first)
        count = len(self.native_calls)
        repeated = self.commit(operation_id=operation_id).json()
        self.assertEqual(first['candidate_sha'], repeated['candidate_sha'])
        self.assertFalse(repeated['remote_state_verified'])
        self.assertEqual(count, len(self.native_calls))
        self.assertEqual(409, self.commit(operation_id=operation_id, message='Changed intent').status_code)
        self.assertEqual(1, self.pushes)


if __name__ == '__main__':
    unittest.main()
