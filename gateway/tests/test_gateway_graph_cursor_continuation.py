"""Real graph admission and encrypted checkpoints with deterministic source ports."""
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_v14_code_graph as fixtures
from v14.code_graph.index_errors import IndexFailure
from v14.code_graph.index_jobs import GraphIndexJobs
from v14.code_graph.service import GraphService


class GraphCursorContinuationTests(unittest.TestCase):
    api = fixtures.GraphServiceTests.api
    call = fixtures.GraphServiceTests.call

    def setUp(self):
        fixtures.GraphServiceTests.setUp(self)
        self.files = {
            f'file{i:03}.py': f'def function_{i}(): return {i}\n' + ('1syntax_error\n' if i < 3 else '')
            for i in range(60)
        }
        self.reads = []
        self.fail_paths = set()
        self.backend.authorize = lambda root, repository, branch, sha: self.head
        self.backend.prepare_sources = lambda repository, sha: False
        self.backend.source = self.source
        self.service = GraphService(self.storage, self.backend, public=True)
        self.jobs = []
        self.clock = 1000.0

    def tearDown(self):
        for jobs in self.jobs:
            jobs.close()
        fixtures.GraphServiceTests.tearDown(self)

    def source(self, repository, sha, path, expected_blob):
        self.reads.append(path)
        self.blob_reads += 1
        if path in self.fail_paths:
            raise ValueError('Injected source integrity failure')
        return self.files[path].encode()

    def runner(self):
        jobs = GraphIndexJobs(self.service, now=lambda: self.clock)
        self.service._index_jobs = jobs
        self.jobs.append(jobs)
        return jobs

    def test_interrupted_directory_resumes_after_reopen_without_repeating_root(self):
        self.files = {'src/entry.py': 'def entry(): pass\n'}
        root, child = 'c' * 40, 'd' * 40
        pages = []

        def interrupted(path):
            if '/git/trees/' not in path:
                return self.api(path)
            pages.append(path.rsplit('/', 1)[-1])
            if path.endswith('/' + root):
                return dict(sha=root, truncated=False, tree=[
                    dict(type='tree', mode='040000', path='src', sha=child)])
            if path.endswith('/' + child):
                if pages.count(child) == 1:
                    raise requests.Timeout()
                entry = self.api(path)['tree'][0]
                return dict(sha=child, truncated=False, tree=[dict(entry, path='entry.py')])
            return dict(truncated=True, sha=root)

        self.backend.api = interrupted
        with self.assertRaises(requests.Timeout):
            self.call('index', auto_refresh=False)
        self.service = GraphService(self.storage, self.backend, public=True)
        status = self.call('status', auto_refresh=False)
        self.assertTrue(status['index_cursor'])
        result = self.call('index', index_cursor=status['index_cursor'], auto_refresh=False)
        self.assertFalse(result['has_more'])
        self.assertEqual([root, child, child], pages[1:])
        self.assertEqual(['src/entry.py'], self.reads)

    def test_truncated_tree_reuses_newly_discovered_paths_after_restart(self):
        self.files = {f'file{i}.py': f'def value(): return {i}\n' for i in range(8)}
        self.call('index', auto_refresh=False)
        self.reads.clear()
        self.files['file2.py'] = 'def value(): return 42\n'
        del self.files['file3.py']
        self.files['new.py'] = 'def added(): pass\n'
        tree_id = 'c' * 40

        def truncated(path):
            if '/git/trees/' in path:
                if path.endswith('/' + tree_id):
                    return dict(self.api(path), sha=tree_id)
                return dict(truncated=True, sha=tree_id)
            return self.api(path)

        self.backend.api = truncated
        self.service = GraphService(self.storage, self.backend, public=True)
        result = self.call('index', commit_sha='b' * 40, auto_refresh=False)
        self.assertFalse(result['has_more'])
        self.assertEqual(8, result['processed_files'])
        self.assertEqual(6, result['graph']['index_metrics']['cache_hits'])
        self.assertCountEqual(['file2.py', 'new.py'], self.reads)

    def test_saved_cursor_survives_cross_revision_reuse_and_store_reopen(self):
        first = self.call('index', auto_refresh=False)
        checkpoint = self.call('status', budget_bytes=4096, auto_refresh=False)
        other = self.call('index', commit_sha='b' * 40, auto_refresh=False)
        self.assertEqual((24, 48), (first['processed_files'], other['processed_files']))
        self.assertEqual(24, self.call('status', auto_refresh=False)['graph']['processed_files'])

        self.service = GraphService(self.storage, self.backend, public=True)
        resumed = self.call('index', index_cursor=checkpoint['index_cursor'], auto_refresh=False)

        self.assertFalse(resumed['has_more'])
        self.assertEqual(60, resumed['processed_files'])
        self.assertEqual(self.head, resumed['graph']['commit_sha'])
        self.assertEqual(24, resumed['graph']['index_metrics']['cache_hits'])
        self.assertEqual(60, len(self.reads))
        self.assertEqual(3, resumed['graph']['file_statuses']['partial'])
        self.assertTrue(resumed['graph']['processing_complete'])
        self.assertFalse(resumed['graph']['coverage_complete'])

    def test_rate_parked_original_job_reopens_and_completes_from_matching_blobs(self):
        self.files = dict(list(self.files.items())[:48])
        jobs = self.runner()
        request = dict(self.request, background=True, request_id='original-cursor-job', auto_refresh=False)
        with patch.object(jobs, 'start'):
            accepted = jobs.handle('principal', request)['index_job']
        jobs._step(jobs._take())
        self.assertEqual(24, jobs.status('principal', request)['completed_files'])
        self.assertFalse(self.call('index', commit_sha='b' * 40, auto_refresh=False)['has_more'])

        response = requests.Response()
        response.status_code = 429
        response.headers['Retry-After'] = '10'
        observed = requests.HTTPError(response=response)
        claimed = jobs._take()
        with patch.object(self.backend, 'authorize', side_effect=observed), self.assertRaises(requests.HTTPError) as failure:
            jobs._step(claimed)
        jobs._failure(claimed, failure.exception)
        waiting = jobs.status('principal', request)
        self.assertEqual(('QUEUED', 1010.0, 24), (waiting['state'], waiting['retry_at'], waiting['completed_files']))
        jobs.close()

        self.service = GraphService(self.storage, self.backend, public=True)
        restored = self.runner()
        self.clock = 1009.0
        with patch.object(self.backend, 'authorize', wraps=self.backend.authorize) as authorize:
            self.assertIsNone(restored._take())
            authorize.assert_not_called()
        self.clock = 1010.0
        resumed = restored._take()
        self.assertEqual(accepted['id'], resumed['id'])
        self.assertEqual(accepted['generation'], resumed['generation'])
        reads = len(self.reads)
        restored._step(resumed)
        completed = restored.status('principal', request)

        self.assertEqual(('COMPLETED', 48, 2), (completed['state'], completed['completed_files'], completed['batches']))
        self.assertEqual(['original-cursor-job'], completed['accepted_request_ids'])
        self.assertIsNone(completed['retry_at'])
        self.assertIsNone(completed['error_code'])
        self.assertEqual(reads, len(self.reads))
        self.assertTrue(completed['processing_complete'])
        self.assertFalse(completed['coverage_complete'])

    def test_same_revision_progress_still_rejects_a_stale_cursor_before_source_reads(self):
        first = self.call('index', auto_refresh=False)
        second = self.call('index', index_cursor=first['index_cursor'], auto_refresh=False)
        reads = len(self.reads)
        with self.assertRaises(IndexFailure) as stale:
            self.call('index', index_cursor=first['index_cursor'], auto_refresh=False)
        self.assertEqual('INDEX_CURSOR_CHANGED', stale.exception.code)
        self.assertEqual(reads, len(self.reads))
        self.assertNotEqual(first['index_cursor'], second['index_cursor'])
        self.assertEqual(48, self.call('status', auto_refresh=False)['graph']['processed_files'])

    def test_explicit_failed_source_retry_is_not_replaced_by_older_healthy_cache(self):
        self.files = dict(list(self.files.items())[:24])
        self.fail_paths.add('file000.py')
        initial = self.call('index', auto_refresh=False)
        self.assertEqual(1, initial['graph']['file_statuses']['failed'])
        self.fail_paths.clear()
        self.call('index', commit_sha='b' * 40, auto_refresh=False)
        reads = self.reads.count('file000.py')

        retried = self.call('index', retry_failed=True, auto_refresh=False)

        self.assertEqual(reads + 1, self.reads.count('file000.py'))
        self.assertEqual(0, retried['graph']['file_statuses'].get('failed', 0))
        self.assertTrue(retried['graph']['processing_complete'])


if __name__ == '__main__':
    unittest.main()
