"""Exercise filtered upload-pack, lazy fetching and cone verification with real local Git."""
import shutil
import unittest
from unittest.mock import patch

import test_gateway_repository_lifecycle as fixtures
from v14.repository_lifecycle import RepositoryLifecycleError, SafeGit, validate_request


class FilteredFixtureGit(fixtures.LocalFixtureGit):
    def run(self, args, cwd, token, **kwargs):
        self.calls.append(list(args))
        if args[0] in ('clone', 'checkout', 'sparse-checkout'):
            # Only these fixture commands can fetch blobs. Keep the configured
            # remote unchanged so status checks also validate source identity.
            args = ['-c', 'url.' + self.source.as_uri() + '.insteadOf=https://github.com/source/project.git', *args]
        return SafeGit.run(self, args, cwd, token, **kwargs)


@unittest.skipUnless(shutil.which('git'), 'Requires Git')
class SparseCheckoutTests(unittest.TestCase):
    setUpFixture = fixtures.RepositoryLifecycleTests.setUp
    tearDown = fixtures.RepositoryLifecycleTests.tearDown

    def setUp(self):
        self.setUpFixture()
        self.runner = FilteredFixtureGit(self.runner.root, self.source, self.destination)
        for path in ['src/main/code.kt', 'src/test/only.kt', 'src/info.txt', 'media/large.txt']:
            dest = self.source / path
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(path)
        self.commit()
        fixtures.git(self.source, 'config', 'uploadpack.allowFilter', 'true')
        fixtures.git(self.source, 'config', 'uploadpack.allowAnySHA1InWant', 'true')

    def commit(self):
        fixtures.git(self.source, 'add', '.')
        fixtures.git(self.source, 'commit', '-m', 'tree')
        self.lifecycle = fixtures.FixtureLifecycle(self.service, self.source, self.destination, self.runner)
        self.request = dict(operation='clone_repository', source_owner='source', source_repo='project',
                            source_ref='main', expected_actor_id=42, source_commit_sha=self.lifecycle.source_sha,
                            clone_mode='blobless', sparse_directories=['src/main'])

    def clone(self):
        result = self.lifecycle.submit('owner', self.request)
        self.assertEqual('VERIFIED', result['status'], result)
        self.assertTrue(result['initial_deferred_objects'] > 0)
        self.assertEqual(self.request['source_commit_sha'], result['checked_out_sha'])
        return self.runner.root / result['workspace_id'] / 'checkout', result['operation_id']

    def test_filtered_clone_skips_unselected_blobs_and_survives_reopen_without_redispatch(self):
        checkout, ident = self.clone()
        self.assertTrue((checkout / 'readme.txt').is_file())
        self.assertTrue((checkout / 'src/info.txt').is_file())
        self.assertTrue((checkout / 'src/main/code.kt').is_file())
        self.assertFalse((checkout / 'media').exists())
        self.assertFalse((checkout / 'src/test').exists())
        saved = fixtures.FixtureLifecycle(self.service, self.source, self.destination, self.runner)
        result = saved.submit('owner', self.request)
        self.assertEqual('VERIFIED', result['status'], result)
        self.assertEqual(ident, result['operation_id'])
        self.assertEqual(1, sum(args[0] == 'clone' for args in self.runner.calls))
        missing = fixtures.git(checkout, 'rev-list', '--objects', '--missing=print', '--no-object-names', 'HEAD')
        large = fixtures.git(self.source, 'rev-parse', 'HEAD:media/large.txt').strip()
        self.assertIn(b'?' + large, missing.splitlines())
        self.assertTrue(all(method == 'GET' for method, _, _ in saved.http_calls))

    def test_partial_reverification_uses_offline_reads_compatible_with_git_243(self):
        checkout, ident = self.clone()
        (checkout / 'src/main/code.kt').write_text('tracked edit')
        with patch.object(self.runner, 'run', wraps=self.runner.run) as calls:
            result = self.lifecycle.status('owner', ident)
        self.assertEqual('REPOSITORY_CLONE_CHANGED', result['error_code'], result)
        self.assertTrue({'config', 'ls-files', 'diff', 'ls-tree'} <= {call.args[0][0] for call in calls.call_args_list})
        for call in calls.call_args_list:
            self.assertNotIn('--no-lazy-fetch', call.args[0])
            self.assertTrue(call.kwargs.get('offline'))

    def test_offline_reads_deny_even_fixture_transport_only_for_that_command(self):
        checkout, _ = self.clone()
        probe = ['ls-remote', self.source.as_uri(), 'HEAD']
        with self.assertRaises(RepositoryLifecycleError) as error:
            self.runner.run(probe, checkout, 'host-fixture-token', offline=True)
        self.assertEqual('REPOSITORY_GIT_FAILED', error.exception.code)
        self.assertIn(self.request['source_commit_sha'].encode(), self.runner.run(probe, checkout, 'host-fixture-token'))

    def test_blobless_without_cone_materializes_all_current_paths_and_rejects_filter_drift(self):
        del self.request['sparse_directories']
        checkout, ident = self.clone()
        self.assertTrue((checkout / 'media/large.txt').is_file())
        fixtures.git(checkout, 'config', 'remote.origin.partialclonefilter', 'blob:limit=1')
        self.assertEqual('REPOSITORY_FILTER_UNVERIFIED', self.lifecycle.status('owner', ident)['error_code'])

    def test_saved_cone_or_index_drift_blocks_reverification(self):
        checkout, ident = self.clone()
        (checkout / 'src/main/code.kt').unlink()
        fixtures.git(checkout, 'update-index', '--skip-worktree', 'src/main/code.kt')
        self.assertEqual('REPOSITORY_CONE_CHANGED', self.lifecycle.status('owner', ident)['error_code'])

    def test_changed_sparse_selection_cannot_reuse_a_saved_receipt(self):
        checkout, ident = self.clone()
        fixtures.git(checkout, 'sparse-checkout', 'set', '--cone', 'src/main', 'other')
        self.assertEqual('REPOSITORY_CONE_CHANGED', self.lifecycle.status('owner', ident)['error_code'])

    def test_filter_ignored_by_server_is_never_reported_as_partial_success(self):
        fixtures.git(self.source, 'config', 'uploadpack.allowFilter', 'false')
        result = self.lifecycle.submit('owner', self.request)
        self.assertEqual('BLOCKED', result['status'])
        self.assertEqual('REPOSITORY_FILTER_UNVERIFIED', result['error_code'])
        self.assertFalse(any(args[0] == 'checkout' for args in self.runner.calls))

    def test_missing_directory_or_file_instead_of_tree_is_rejected(self):
        for name in ('src/missing', 'src/main/code.kt'):
            result = self.lifecycle.submit('owner', dict(self.request, sparse_directories=[name]))
            self.assertEqual('REPOSITORY_CONE_MISSING', result['error_code'])

    def test_import_unpinned_glob_alias_and_overlapping_directories_are_invalid(self):
        items = [dict(self.payload, clone_mode='blobless'), dict(self.request, clone_mode=False),
                 {k: v for k, v in self.request.items() if k != 'source_commit_sha'}]
        for paths in [[], ['--foo'], ['src/main', 'src'], ['src', 'SRC'], ['..'], ['src/.git'],
                      ['src/..'], ['src/*'], ['/abs'], ['src\nmain'], [1], [str(i) for i in range(33)]]:
            items.append(dict(self.request, sparse_directories=paths))
        for item in items:
            with self.subTest(payload=item), self.assertRaises(RepositoryLifecycleError):
                validate_request(item)

    def test_selected_lfs_pointer_does_not_trigger_full_history_download(self):
        (self.source / 'src/main/asset').write_text('version https://git-lfs.github.com/spec/v1\noid sha256:' +
                                                    'a' * 64 + '\nsize 17\n')
        self.commit()
        result = self.lifecycle.submit('owner', self.request)
        self.assertEqual('REPOSITORY_PARTIAL_LFS', result['error_code'])
        self.assertFalse(any(args[0] == 'lfs' for args in self.runner.calls))
