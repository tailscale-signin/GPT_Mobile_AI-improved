"""Read-only comparison of real local Git trees. No GitHub connection or checkout is needed."""
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from v14 import mirror_comparison as comparison
from v14.github_origins import PUBLIC_GITHUB
from v14.repository_provider_access import ProviderAccessError


class FramingTests(unittest.TestCase):
    def test_arbitrary_boundaries_truncation_duplicate_and_divergence(self):
        for bad in (b'A\0half', b'R100\0one\0', b'M\0dup\0M\0dup\0', b'R999\0a\0b\0', b'A\0../escape\0'):
            with self.subTest(bad=bad), self.assertRaises((ValueError, sqlite3.IntegrityError)):
                self.scan(bad)
        with self.assertRaisesRegex(ValueError, 'Conflicting'):
            self.scan(b'A\0one\0', b':000000 100644 ' + b'0' * 40 + b' ' + b'5' * 40 + b' A\0two\0')
        with self.assertRaisesRegex(ValueError, 'Truncated'):
            self.scan(b'A\0one\0', b'')

    def scan(self, data, second=None):
        db = sqlite3.connect(':memory:')
        self.addCleanup(db.close)
        index = comparison.Index(db, 'all')

        def git(args, *, destination, maximum):
            for byte in args:
                destination.write(bytes([byte]))
            return {'output_sha256': 'f' * 64}

        index.stream(git, data, False)
        if second is not None:
            index.stream(git, second, True)


@unittest.skipUnless(shutil.which('git'), 'Git required')
class MirrorTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.mirror = self.root / 'source.git'
        self.git('init', '--bare', '--quiet', '--initial-branch=main', str(self.mirror))
        self.git('remote', 'add', 'origin', 'https://github.com/owner/repo.git')
        self.a = self.blob(b'old file\n')
        self.b = self.blob(b'unrelated content\n')
        self.trees = {}
        self.ancestor = self.commit({'seed': self.a})
        self.git('update-ref', 'refs/heads/main', self.ancestor)

    def git(self, *args, data=None):
        return subprocess.check_output(['git', '-c', 'user.name=Fixture', '-c', 'user.email=test@example.invalid',
                                        *args], cwd=self.mirror if self.mirror.exists() else self.root,
                                       input=data).decode().strip()

    def blob(self, data):
        return self.git('hash-object', '-w', '--stdin', data=data)

    def commit(self, paths, parent=None):
        self.git('read-tree', '--empty')
        lines = []
        for path, entry in paths.items():
            mode, sha = entry if isinstance(entry, tuple) else ('100644', entry)
            lines.append(f'{mode} {sha}\t{path}\0')
        self.git('update-index', '-z', '--index-info', data=''.join(lines).encode())
        tree = self.git('write-tree')
        commit = self.git('commit-tree', tree, *(['-p', parent] if parent else []), '-m', 'fixture')
        self.trees[commit] = tree
        return commit

    def compare(self, base, head, **opts):
        return comparison.compare(self.mirror, 'owner/repo', PUBLIC_GITHUB, base, head, self.trees,
                                  threading.Event(), time.time() + 60, **opts)

    def test_large_inventory_is_complete_and_each_page_is_bounded_and_bound(self):
        head = self.commit({'seed': self.a, **{f'src/p{i:04}.txt': self.b for i in range(8150)}}, self.ancestor)
        result = self.compare(self.ancestor, head)
        self.assertEqual((8150, 100, 100), (result['files_total'], len(result['files']), result['next_offset']))
        self.assertFalse(result['files_complete'])
        self.assertTrue(result['inventory_complete'])
        self.assertNotIn('content', result)
        self.assertEqual('src/p0000.txt', result['files'][0]['filename'])
        last = self.compare(self.ancestor, head, offset=8100, expected_manifest=result['manifest_sha256'])
        self.assertEqual(50, len(last['files']))
        self.assertEqual('src/p8149.txt', last['files'][-1]['filename'])
        self.assertIsNone(last['next_offset'])
        self.assertEqual(result['manifest_sha256'], last['manifest_sha256'])
        self.assertNotEqual(result['page_sha256'], last['page_sha256'])
        with self.assertRaisesRegex(ValueError, 'identity changed'):
            self.compare(self.ancestor, head, offset=100, prefix='other', expected_manifest=result['manifest_sha256'])
        with self.assertRaises(ValueError):
            self.compare(self.ancestor, head, offset=100)
        with self.assertRaisesRegex(ValueError, 'bounded tree'):
            self.compare(self.ancestor, head, prefix='src', detail='tree')

    def test_diverged_histories_direct_and_pr_modes_and_tree_and_patch(self):
        base = self.commit({'seed': self.a, 'base-only': self.b}, self.ancestor)
        head = self.commit({'seed': self.a, 'src/name\nwith tab\t.txt': self.blob(b'fresh addition')}, self.ancestor)
        result = self.compare(base, head, detail='tree')
        self.assertEqual(self.ancestor, result['merge_base_sha'])
        self.assertEqual(['src/name\nwith tab\t.txt'], [r['filename'] for r in result['files']])
        self.assertEqual({'seed', 'src'}, {row['path'] for row in result['tree']})
        self.assertFalse(result['recursive'])
        direct = self.compare(base, head, mode='direct', detail='patch')
        self.assertIsNone(direct['merge_base_sha'])
        self.assertEqual('D', direct['files'][0]['status'])
        self.assertIn('-unrelated content', direct['content'])
        self.assertNotEqual(result['manifest_sha256'], direct['manifest_sha256'])
        self.assertFalse(direct['count_comparable'])
        single = self.compare(base, head, mode='direct', prefix='src', detail='stat')
        self.assertEqual(1, single['files_total'])
        self.assertIn('1 file changed', single['content'])
        self.assertEqual(0, self.compare(head, head)['files_total'])

    def test_retained_counts_only_compare_identical_full_pull_scope(self):
        head = self.commit({'seed': self.b}, self.ancestor)
        result = self.compare(self.ancestor, head)
        coverage = dict(base_sha=self.ancestor, head_sha=head, remote_revision_revalidated=True, expected=2)
        job = dict(data=dict(pr=7, readiness=dict(pr=7, base_sha=self.ancestor, head_sha=head, changed_file_coverage=coverage)))
        comparison.reconcile_count(result, job)
        self.assertTrue(result['count_comparable'])
        self.assertFalse(result['retained_count_matches'])
        self.assertFalse(result['live_pr_verified'])
        for selection in [dict(mode='direct'), dict(prefix='seed'), dict(scope='exclude_generated')]:
            scoped = self.compare(self.ancestor, head, **selection)
            comparison.reconcile_count(scoped, job)
            self.assertIsNone(scoped['retained_count_matches'])
        coverage['base_sha'] = 'a' * 40
        comparison.reconcile_count(result, job)
        self.assertFalse(result['count_comparable'])
        self.assertIsNone(result['retained_pr_count'])

    def test_modes_rename_copy_lfs_and_generated_files(self):
        pointer = self.blob(b'version https://git-lfs.github.com/spec/v1\noid sha256:' + b'3' * 64 + b'\nsize 4500000\n')
        base = self.commit({'seed': self.a, 'old': self.b, 'type': self.blob(b'will change')}, self.ancestor)
        head = self.commit({'seed': self.a, 'copy': self.a, 'new': self.b,
                            'type': ('120000', self.blob(b'path')), 'module': ('160000', 'c' * 40),
                            'generated/data': pointer}, base)
        result = self.compare(base, head)
        rows = {row['filename']: row for row in result['files']}
        self.assertEqual(('C', 'seed'), (rows['copy']['status'], rows['copy']['previous_filename']))
        self.assertEqual(('R', 'old'), (rows['new']['status'], rows['new']['previous_filename']))
        self.assertEqual(('T', 'symlink'), (rows['type']['status'], rows['type']['after']['kind']))
        self.assertEqual('submodule', rows['module']['after']['kind'])
        large = rows['generated/data']['after']
        self.assertEqual(('lfs_pointer', 4500000, False), (large['kind'], large['lfs_bytes'], large['downloaded']))
        self.assertEqual(1, self.compare(base, head, scope='generated')['files_total'])
        self.assertEqual(4, self.compare(base, head, scope='exclude_generated')['files_total'])

    def test_unavailable_unpinned_mismatched_and_missing_objects_cannot_succeed(self):
        head = self.commit({'seed': self.b}, self.ancestor)
        with self.assertRaises(ValueError):
            self.compare('main', head)
        self.trees['d' * 40] = 'a' * 40
        with self.assertRaises(ValueError):
            self.compare(self.ancestor, 'd' * 40)
        with patch.dict(self.trees, {head: 'e' * 40}), self.assertRaises(PermissionError):
            self.compare(self.ancestor, head)
        unrelated = self.commit({'new': self.b})
        with self.assertRaises(ValueError):
            self.compare(self.ancestor, unrelated)
        self.assertEqual(2, self.compare(self.ancestor, unrelated, mode='direct')['files_total'])
        (self.mirror / 'objects' / self.b[:2] / self.b[2:]).unlink()
        with self.assertRaises(ValueError):
            self.compare(self.ancestor, head)

    def test_no_external_driver_or_network_and_denied_origin(self):
        head = self.commit({'seed': self.b}, self.ancestor)
        marker = self.root / 'unwanted'
        self.git('config', 'diff.external', 'touch ' + str(marker))
        with patch.dict(os.environ, {'GIT_EXTERNAL_DIFF': 'touch ' + str(marker)}):
            self.compare(self.ancestor, head, detail='patch')
        self.assertFalse(marker.exists())
        self.git('remote', 'set-url', 'origin', 'https://github.com/wrong/repository')
        with self.assertRaisesRegex(ValueError, 'different repository'):
            self.compare(self.ancestor, head)

    def test_only_verified_contents_and_current_actor_admit_private_reads(self):
        from v14.engineering_backend import GitHubEngineeringBackend
        head = self.commit({'seed': self.b}, self.ancestor)
        job = dict(id='job', principal='owner', request=dict(repository='owner/repo'),
                   data=dict(actor_id=3, base_sha=self.ancestor, head_sha=head), _evidence_inspection=True)
        backend = Mock()
        backend.root.return_value = '/repos/owner/repo'

        def read(path, **kwargs):
            self.assertTrue(kwargs['read_only'])
            self.assertEqual(3, kwargs['expected_actor'])
            self.assertEqual('bound', kwargs['expected_credential_digest'])
            if path == '/repos/owner/repo':
                return {'full_name': 'owner/repo', 'permissions': {'pull': True}, 'private': True}
            sha = path.split('/')[-1].split('?')[0]
            return {'sha': sha, 'commit': {'tree': {'sha': self.trees[sha]}}}

        backend.api.side_effect = read
        verified = GitHubEngineeringBackend.require_local_source_access(backend, job, [self.ancestor, head], 3, 'bound')
        self.assertEqual(self.trees, verified)
        backend.api.side_effect = lambda *a, **kw: {'full_name': 'owner/repo', 'permissions': {'pull': False}}
        with self.assertRaises(PermissionError):
            GitHubEngineeringBackend.require_local_source_access(backend, job, [self.ancestor, head], 3, 'bound')

    def test_admission_limits_concurrent_work(self):
        with patch.dict(os.environ, GATEWAY_READ_ONLY_COMPARE='1'), patch.object(comparison, 'SLOTS', threading.BoundedSemaphore(0)):
            with self.assertRaises(ProviderAccessError) as busy:
                comparison.page(Mock(), 'owner', 'job', self.ancestor, self.ancestor)
            self.assertEqual(429, busy.exception.status)

    def test_authorization_before_and_after_and_rollback(self):
        head = self.commit({'seed': self.b}, self.ancestor)
        job = dict(id='case', principal='owner', request=dict(repository='owner/repo'),
                   data=dict(actor_id=3, base_sha=self.ancestor, head_sha=head))
        service = Mock()
        service.store.get.return_value = service.evidence_access.return_value = job
        service.authorized.return_value = True
        service.backend.require_local_source_access.return_value = self.trees
        service.backend.job_token.return_value = 'local-test'
        service.backend.cancellation.return_value = threading.Event()
        def inspect():
            return comparison.page(service, 'owner', 'case', self.ancestor, head)
        with patch.dict(os.environ, GATEWAY_READ_ONLY_COMPARE='0'), self.assertRaises(ProviderAccessError) as disabled:
            inspect()
        self.assertEqual(501, disabled.exception.status)
        service.evidence_access.assert_not_called()
        with patch.dict(os.environ, GATEWAY_READ_ONLY_COMPARE='1'), patch.object(
                comparison, 'load_policy', return_value=({}, self.mirror, None, [], [])):
            with patch.dict(job['request'], review_scope_paths=['restricted/']), self.assertRaises(ProviderAccessError):
                inspect()
            self.assertEqual(1, inspect()['files_total'])
            self.assertEqual(2, service.backend.require_local_source_access.call_count)
            service.backend.require_local_source_access.side_effect = [self.trees, PermissionError('revoked')]
            with self.assertRaises(ProviderAccessError) as denied:
                inspect()
            self.assertEqual(403, denied.exception.status)
            with patch.object(comparison, 'compare') as local:
                service.backend.require_local_source_access.side_effect = PermissionError('denied')
                with self.assertRaises(ProviderAccessError) as forbidden:
                    inspect()
                self.assertEqual(403, forbidden.exception.status)
                local.assert_not_called()
                with self.assertRaises(ProviderAccessError):
                    comparison.page(service, 'other', 'case', self.ancestor, head)
                local.assert_not_called()
