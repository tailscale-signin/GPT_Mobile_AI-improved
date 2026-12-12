import copy
from pathlib import Path
import sys
import unittest
from urllib.parse import quote

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.engine import Graph, encoded
from v14.engineering_backend import blob_sha
import test_gateway_v14_code_graph as fixtures


class RepositoryHierarchyTests(unittest.TestCase):
    def test_docs_group_declared_packages_inside_directories_with_exact_file_provenance(self):
        files = {'README.md': '# Example\n', 'src/app/Api.java':
                 'package sample.api; class Api { int value() {return 42;} }',
                 'src/lib/math.py': 'def answer(): return 42\n'}
        source = fixtures.snapshot(files)
        graph = Graph(source)
        report = graph.wiki(limit=100, budget_bytes=64000)
        hierarchy = report['hierarchy']
        self.assertEqual(graph.hierarchy()['records'], hierarchy['entries'])
        rows = {row['id']: row for row in hierarchy['entries']}
        self.assertEqual(('owner/repo', source['sha']), (hierarchy['repository'], hierarchy['commit_sha']))
        self.assertTrue(hierarchy['display_complete'])
        self.assertFalse(report['partial_document'])
        package = next(row for row in rows.values() if row['kind'] == 'package')
        self.assertEqual(('sample.api', 'SOURCE_DECLARATION'), (package['name'], package['basis']))
        self.assertEqual('src/app/Api.java', package['source_samples'][0]['path'])
        root = next(row for row in rows.values() if row['kind'] == 'directory' and row['path'] == '.')
        self.assertEqual((3, {'indexed': 3}), (root['file_count'], root['file_statuses']))
        self.assertEqual(3, sum(row['kind'] == 'file' for row in rows.values()))
        for row in rows.values():
            if row.get('parent_id'):
                self.assertIn(row['parent_id'], rows)
            if row['kind'] == 'file':
                self.assertEqual(blob_sha(files[row['path']]), row['source']['blob_sha'])
                self.assertEqual('https://github.com/owner/repo/blob/' + source['sha'] + '/' + quote(row['path'], safe='/') + '#L1', row['source']['url'])
                self.assertIn(row['source']['blob_sha'], report['markdown'])
        api = next(row for row in rows.values() if row.get('path') == 'src/app/Api.java')
        self.assertEqual(package['id'], api['package_id'])
        self.assertEqual('src/app', rows[api['parent_id']]['path'])
        python = next(row for row in rows.values() if row.get('path') == 'src/lib/math.py')
        self.assertEqual('directory', rows[python['parent_id']]['kind'])
        # The displayed tree must place app's file before its sibling folder.
        self.assertLess(report['markdown'].index('[Api.java]'), report['markdown'].index('#### src/lib'))

    def test_pending_failed_and_undiscovered_source_keep_the_document_partial(self):
        source = fixtures.snapshot({'good.py': 'def value(): return 1\n',
                                    'broken.py': 'def broken(', 'later.py': 'def later(): return 2\n'})
        del source['fragments']['later.py']
        source['tree_frontier'] = [('unvisited', 'c' * 40, 0)]
        report = Graph(source).wiki(limit=100, budget_bytes=64000)
        hierarchy = report['hierarchy']
        root = hierarchy['entries'][0]
        self.assertEqual({'failed': 1, 'indexed': 1, 'pending': 1}, root['file_statuses'])
        self.assertTrue(hierarchy['display_complete'])
        self.assertFalse(hierarchy['tree_complete'])
        self.assertFalse(hierarchy['coverage_complete'])
        self.assertTrue(report['partial_document'])
        unread = next(row for row in hierarchy['entries'] if row['path'] == 'later.py')
        self.assertEqual(('pending', 0), (unread['status'], unread['symbol_count']))
        self.assertEqual(source['manifest']['later.py']['sha'], unread['source']['blob_sha'])
        self.assertIn('undiscovered paths may remain', report['markdown'])

    def test_entry_limit_keeps_parents_and_complete_known_file_counts(self):
        source = fixtures.snapshot({f'dir_{i:02d}/deep/file.py': 'def value(): return 1\n' for i in range(12)})
        report = Graph(source).wiki(limit=4, budget_bytes=64000)
        hierarchy = report['hierarchy']
        self.assertEqual(4, len(hierarchy['entries']))
        self.assertEqual(37, hierarchy['total_entries'])
        self.assertEqual(33, hierarchy['omitted_entries'])
        self.assertEqual(12, hierarchy['entries'][0]['file_count'])
        self.assertEqual('entry limit', report['summary_limit_reason'])
        self.assertFalse(hierarchy['display_complete'])
        self.assertTrue(report['partial_document'])
        seen = set()
        for row in hierarchy['entries']:
            self.assertTrue(row['parent_id'] is None or row['parent_id'] in seen)
            seen.add(row['id'])
        self.assertEqual(['dir_00', 'dir_01', 'dir_02'], [row['path'] for row in hierarchy['entries'][1:]])

    def test_byte_limit_never_truncates_a_path_blob_or_hierarchy_entry(self):
        source = fixtures.snapshot({f'sources/{i:03d}_' + 'é' * 50 + '.py': 'def value(): return 1\n' for i in range(20)})
        for maximum in (2048, 4096, 8000):
            with self.subTest(maximum=maximum):
                result = Graph(source).wiki(limit=100, budget_bytes=maximum)
                self.assertLessEqual(len(encoded(result).encode()), maximum)
                self.assertTrue(result['partial_document'])
                hierarchy = result.get('hierarchy')
                if hierarchy:
                    self.assertGreater(hierarchy['omitted_entries'], 0)
                    self.assertEqual('byte limit', result['summary_limit_reason'])
                    for row in hierarchy['entries']:
                        if row['kind'] == 'file':
                            self.assertIn(row['path'], source['manifest'])
                            self.assertEqual(source['manifest'][row['path']]['sha'], row['source']['blob_sha'])
                            self.assertIn('/' + source['sha'] + '/', row['source']['url'])
                else:
                    self.assertEqual('SUMMARY_BUDGET_TOO_SMALL', result['status'])

    def test_hierarchy_is_deterministic_and_retains_selected_dependency_document(self):
        source = fixtures.snapshot({'b.py': 'from a import value\ndef run(): return value()\n',
                                    'a.py': 'def value(): return 1\n'})
        reversed_source = copy.deepcopy(source)
        for field in ('manifest', 'fragments'):
            reversed_source[field] = dict(reversed(list(source[field].items())))
        first, second = Graph(source).wiki(), Graph(reversed_source).wiki()
        self.assertEqual(first, second)
        self.assertIn('```mermaid', first['markdown'])
        self.assertIn('not executed behavior or test results', first['markdown'])
        self.assertFalse(first['hierarchy']['runtime_verified'])
        files = {f'module_{i}.py': '\n'.join(f'from module_{j} import value_{j}' for j in range(5) if i != j) +
                 f'\ndef value_{i}(): return {i}\n' for i in range(5)}
        sampled = Graph(fixtures.snapshot(files)).wiki(limit=100, budget_bytes=64000)
        self.assertTrue(sampled['hierarchy']['display_complete'])
        self.assertEqual(8, sampled['omitted_dependency_paths'])
        self.assertTrue(sampled['partial_document'])

    def test_invalid_bounds_do_not_start_a_summary(self):
        graph = Graph(fixtures.snapshot({}))
        for options in ({'limit': 0}, {'limit': 101}, {'limit': True}, {'budget_bytes': 2047}, {'budget_bytes': 64001}):
            with self.assertRaises(ValueError):
                graph.wiki(**options)


class RepositoryHierarchyServiceTests(unittest.TestCase):
    setUp = fixtures.GraphServiceTests.setUp
    tearDown = fixtures.GraphServiceTests.tearDown
    api = fixtures.GraphServiceTests.api
    call = fixtures.GraphServiceTests.call

    def test_existing_docs_operation_retains_old_revision_and_refreshes_changed_blobs(self):
        self.call('index')
        original = self.call('wiki', limit=100, budget_bytes=64000)
        previous_sha = self.head
        self.head = 'b' * 40
        self.files['a.py'] = 'def changed_function(): return 2\n'
        stale = self.call('wiki', limit=100, budget_bytes=64000)
        self.assertTrue(stale['stale'])
        self.assertEqual(self.head, stale['observed_branch_head'])
        self.assertEqual(original['hierarchy'], stale['hierarchy'])
        self.request['commit_sha'] = self.head
        self.call('index')
        current = self.call('wiki', limit=100, budget_bytes=64000)
        self.assertFalse(current['stale'])
        self.assertEqual(self.head, current['hierarchy']['commit_sha'])
        old_rows = {row['path']: row for row in original['hierarchy']['entries'] if row['kind'] == 'file'}
        new_rows = {row['path']: row for row in current['hierarchy']['entries'] if row['kind'] == 'file'}
        self.assertNotEqual(old_rows['a.py']['source']['blob_sha'], new_rows['a.py']['source']['blob_sha'])
        self.assertEqual(old_rows['b.py']['source']['blob_sha'], new_rows['b.py']['source']['blob_sha'])
        self.assertIn(previous_sha, old_rows['a.py']['source']['url'])
        self.assertIn(self.head, new_rows['a.py']['source']['url'])
        # Canonical path IDs remain stable; provenance always binds the view to
        # its selected revision, including blobs reused without another read.
        self.assertEqual(old_rows['b.py']['id'], new_rows['b.py']['id'])
        self.assertEqual((previous_sha, self.head), (old_rows['b.py']['source']['commit_sha'], new_rows['b.py']['source']['commit_sha']))

    def test_docs_budget_includes_the_live_service_envelope_and_access_is_rechecked(self):
        self.call('index')
        for maximum in (2048, 4096, 8000):
            result = self.call('wiki', limit=100, budget_bytes=maximum)
            self.assertLessEqual(len(encoded(result).encode()), maximum)
            self.assertEqual(self.head, result['graph']['commit_sha'])
            self.assertNotIn('truncated', result)
            if result.get('hierarchy'):
                self.assertEqual(result['hierarchy']['omitted_entries'] > 0, result['partial_document'])
        self.denied = True
        with self.assertRaises(PermissionError):
            self.call('wiki')


if __name__ == '__main__':
    unittest.main()
