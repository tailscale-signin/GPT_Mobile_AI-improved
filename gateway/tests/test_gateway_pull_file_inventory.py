import subprocess
import tempfile
import threading
import time
import unittest

import requests
from pathlib import Path
from unittest.mock import Mock, patch

from v14.pull_file_inventory import collect, collect_public_inventory, mirror_inventory, offline_inventory


class PullFilesTests(unittest.TestCase):
    def setUp(self):
        self.base, self.head = 'a' * 40, 'b' * 40
        self.job = {'id': 'test', 'deadline': time.time() + 90, 'data': {'head_sha': self.head},
                    'request': {'repository': 'owner/repo', 'base': 'main'}}
        self.backend = Mock()
        self.backend.root.return_value = '/repos/owner/repo'
        self.backend.cancellation.return_value = threading.Event()
        self.rows = []
        self.metadata_reads = 0
        self.move = False

        def response(path, job=None):
            if '/files?' in path:
                start = (int(path.split('page=')[-1]) - 1) * 100
                return self.rows[start:start + 100]
            self.metadata_reads += 1
            return {'head': {'sha': self.head if not self.move or self.metadata_reads == 1 else 'e' * 40, 'ref': 'feature'},
                    'base': {'sha': self.base, 'ref': 'main'}, 'state': 'open', 'changed_files': self.total}

        self.backend.api.side_effect = response

    def inventory(self, count):
        self.total = count
        self.rows = [{'filename': f'file/{index}', 'sha': self.head} for index in range(min(count, 3000))]
        self.rows[-1].update(status='renamed', previous_filename='old-name')

    def inspect(self):
        return collect(self.backend, self.job, 7, self.base, self.head)

    def test_416_distinct_files_include_rename_after_compare_ceiling(self):
        self.inventory(416)
        paths, report = self.inspect()
        self.assertEqual(list(row['filename'] for row in self.rows), paths)
        self.assertEqual((True, 416, 0, {'file/415': 'old-name'}),
                         (report['complete'], report['observed_unique'], report['missing'], report['renamed']))
        self.assertEqual(7, self.backend.api.call_count)

    def test_cap_and_duplicate_report_exact_gap_without_mirror(self):
        for total, duplicate, observed in [(3007, False, 3000), (416, True, 415), (3000, False, 3000)]:
            with self.subTest(total=total), patch('v14.pull_file_inventory.mirror_inventory', side_effect=ValueError('no mirror')):
                self.inventory(total)
                if duplicate:
                    self.rows[100] = self.rows[2]
                _, report = self.inspect()
                self.assertEqual((total == observed, total-observed, observed),
                                 (report['complete'], report['missing'], report['observed_unique']))

    def test_moved_head_discards_all_collected_pages(self):
        self.inventory(416)
        self.move = True
        with self.assertRaisesRegex(ValueError, 'PR changed'):
            self.inspect()

    def test_authorized_local_diff_is_reconciled_with_remote_names_and_count(self):
        self.inventory(3001)
        mirror = {row['filename']: row.get('previous_filename') for row in self.rows}
        mirror['last'] = None
        with patch('v14.pull_file_inventory.mirror_inventory', return_value=mirror):
            paths, report = self.inspect()
            self.assertEqual('APPROVED_GIT_MIRROR', report['source'])
            self.assertTrue(report['complete'])
            self.assertIn('last', paths)
            mirror['file/2999'] = 'another-old-name'
            _, report = self.inspect()
            self.assertFalse(report['complete'])
            self.assertEqual('LOCAL_DIFF_DISAGREES_WITH_GITHUB', report['reason'])

    def test_transient_file_read_uses_pinned_mirror_without_qualifying_remote_coverage(self):
        self.inventory(416)
        initial = self.backend.api.side_effect

        def response(path, job=None):
            if '/files?' in path and path.endswith('page=2'):
                raise requests.ConnectionError('temporary transport failure')
            return initial(path, job=job)

        self.backend.api.side_effect = response
        exact = {row['filename']: row.get('previous_filename') for row in self.rows}
        with patch('v14.pull_file_inventory.offline_inventory', return_value=exact) as local:
            paths, report = self.inspect()
        local.assert_called_once_with(self.backend, self.job, self.base, self.head)
        self.assertEqual(416, len(paths))
        self.assertEqual('APPROVED_GIT_MIRROR_OFFLINE', report['source'])
        self.assertTrue(report['local_inventory_complete'])
        self.assertFalse(report['complete'])
        self.assertFalse(report['remote_revision_revalidated'])
        self.assertEqual('REVALIDATE_EXACT_PR_WHEN_GITHUB_RETURNS', report['recovery_action'])

    def test_authorization_failure_never_uses_offline_mirror(self):
        self.inventory(416)
        initial = self.backend.api.side_effect
        denied = requests.Response()
        denied.status_code = 403

        def response(path, job=None):
            if '/files?' in path:
                raise requests.HTTPError('denied', response=denied)
            return initial(path, job=job)

        self.backend.api.side_effect = response
        with patch('v14.pull_file_inventory.offline_inventory') as local:
            with self.assertRaises(requests.HTTPError):
                self.inspect()
            local.assert_not_called()

    def test_initial_revision_must_be_observed_before_offline_fallback(self):
        self.backend.api.side_effect = requests.ConnectionError('unavailable')
        with patch('v14.pull_file_inventory.offline_inventory') as local:
            with self.assertRaises(requests.ConnectionError):
                self.inspect()
            local.assert_not_called()

    def test_real_git_mirror_preserves_rename_and_excludes_base_only_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            repo, mirror = Path(directory) / 'working', Path(directory) / 'mirror'
            subprocess.run(['git', 'init', '-q', '-b', 'main', str(repo)], check=True)

            def git(*args):
                return subprocess.check_output(['git', '-C', str(repo), '-c', 'user.name=Test',
                    '-c', 'user.email=test@example.invalid', *args], text=True).strip()

            (repo / 'old name').write_text('retained content\n')
            git('add', '.')
            git('commit', '-qm', 'base')
            git('checkout', '-qb', 'feature')
            git('mv', 'old name', 'new name')
            git('commit', '-qm', 'rename')
            head = git('rev-parse', 'HEAD')
            git('checkout', '-q', 'main')
            (repo / 'only-on-base').write_text('base only')
            git('add', '.')
            git('commit', '-qm', 'independent work')
            base = git('rev-parse', 'HEAD')
            subprocess.run(['git', 'clone', '-q', '--mirror', str(repo), str(mirror)], check=True)
            git('--git-dir=' + str(mirror), 'remote', 'set-url', 'origin', 'https://github.com/owner/repo.git')
            self.backend.token.return_value = 'fake'
            self.backend.api.side_effect = lambda path, job=None: {'sha': path.rsplit('/', 1)[1],
                'tree': {'sha': git('rev-parse', path.rsplit('/', 1)[1] + '^{tree}')}}
            policy = ({}, mirror, '', [], [])
            with patch('v14.pull_file_inventory.load_policy', return_value=policy), patch('v14.engineering_source.load_policy', return_value=policy):
                actual = mirror_inventory(self.backend, self.job, base, head)
                self.backend.api.reset_mock()
                self.backend.token.reset_mock()
                self.backend.api.side_effect = requests.ConnectionError('offline')
                self.assertEqual(actual, offline_inventory(self.backend, self.job, base, head))
                self.backend.api.assert_not_called()
                self.backend.token.assert_not_called()
                with self.assertRaisesRegex(ValueError, 'exact pinned commit'):
                    offline_inventory(self.backend, self.job, 'c' * 40, head)
            self.assertEqual({'new name': 'old name'}, actual)

    def test_public_graph_inventory_crosses_rest_ceiling_with_exact_approved_objects(self):
        self.inventory(3001)
        request = {'repository': 'owner/repo', 'branch': 'feature', 'base_branch': 'main',
                   'commit_sha': self.head, 'base_sha': self.base, 'pull_number': 7}
        exact = {row['filename']: row.get('previous_filename') for row in self.rows}
        exact['file/3000'] = None
        with patch('v14.pull_file_inventory.load_policy', return_value=({}, Path('/approved/repo.git'), '', [], [])), \
                patch('v14.pull_file_inventory.pinned_mirror_diff_with_cancel', return_value=exact) as mirror:
            files, report = collect_public_inventory(self.backend, request, '/repos/owner/repo')
        self.assertEqual(3001, len(files))
        self.assertEqual('APPROVED_GIT_MIRROR', report['source'])
        self.assertTrue(report['complete'])
        self.assertTrue(report['remote_revision_revalidated'])
        self.assertEqual(1, report['remote_pages_read'])
        mirror.assert_called_once()


if __name__ == '__main__':
    unittest.main()
