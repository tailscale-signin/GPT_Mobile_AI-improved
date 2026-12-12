"""Executed source-summary, ownership, paging and restoration behavior."""
import copy
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_v14_code_graph as fixtures
from v14.code_graph import EXTRACTOR_VERSION
from v14.code_graph.engine import Graph, encoded, scope
from v14.code_graph.extract import permitted, metadata_fragment
from v14.code_graph.hierarchy import CODEOWNERS_FILES, parse_codeowners, pattern_matches
from v14.code_graph.paging import graph_page


class HierarchyTests(unittest.TestCase):
    def test_directory_module_package_summaries_preserve_source_and_confidence(self):
        files = {
            'pyproject.toml': '[project]\nname = "sample"\n',
            'pkg/__init__.py': '',
            'pkg/engine.py': 'def run(): return 4\n',
            'worker/pyproject.toml': '[project]\nname = "worker"\n',
            'worker/__init__.py': '',
            'worker/client.py': 'from pkg.engine import run\ndef request(): return run()\n',
            'worker/nested/package.json': '{"name":"nested"}',
            'worker/nested/source.js': 'function sample() { return 1; }',
        }
        graph = Graph(fixtures.snapshot(files))
        result = graph.hierarchy()
        modules = {r['path']: r for r in result['records'] if r['kind'] == 'module'}
        self.assertEqual({'.', 'worker', 'worker/nested'}, set(modules))
        self.assertEqual(3, modules['.']['file_count'])
        self.assertEqual(3, modules['worker']['file_count'])
        self.assertEqual(modules['.']['id'], modules['worker']['parent_id'])
        self.assertEqual(modules['worker']['id'], modules['worker/nested']['parent_id'])
        self.assertEqual('a' * 40, modules['worker']['boundary_sources'][0]['commit_sha'])
        self.assertFalse(modules['worker']['build_executed'])
        packages = {r['name']: r for r in result['records'] if r['kind'] == 'package'}
        self.assertEqual({'pkg', 'worker'}, set(packages))
        self.assertEqual('PYTHON_PACKAGE_PATH', packages['pkg']['basis'])
        dependencies = [r for r in result['records'] if r['kind'] == 'dependency']
        self.assertEqual({'module_dependency', 'package_dependency'}, {r['relation'] for r in dependencies})
        self.assertTrue(all(r['confidence_counts'] == {'INFERRED': 2} for r in dependencies))
        self.assertTrue(all(not r['runtime_verified'] for r in dependencies))
        self.assertTrue(all(s['source']['blob_sha'] and s['source']['commit_sha'] == 'a' * 40
                            for r in dependencies for s in r['evidence_samples']))
        root = next(r for r in result['records'] if r['kind'] == 'directory' and r['path'] == '.')
        self.assertEqual(len(files), root['file_count'])
        self.assertEqual('hierarchy', graph.wiki()['hierarchy_action'])
        self.assertIn('### worker', graph.wiki()['markdown'])

    def test_jvm_packages_remain_separate_across_build_boundaries(self):
        graph = Graph(fixtures.snapshot({
            'app/build.gradle.kts': '', 'core/build.gradle.kts': '',
            'app/Client.kt': 'package consumer\nimport shared.send\nfun request(): Int = send()\n',
            'core/Api.kt': 'package shared\nfun send(): Int = 1\n',
            'other/build.gradle.kts': '', 'other/Other.kt': 'package shared\nfun other(): Int = 2\n',
        }))
        result = graph.hierarchy()
        shared = [row for row in result['records'] if row['kind'] == 'package' and row['name'] == 'shared']
        self.assertEqual(2, len(shared))
        self.assertEqual(2, len({row['module_id'] for row in shared}))
        self.assertTrue(all(row['basis'] == 'SOURCE_DECLARATION' for row in shared))
        dependencies = [row for row in result['records'] if row['kind'] == 'dependency']
        self.assertEqual(2, len(dependencies))
        self.assertTrue(all(row['confidence_counts'] == {'INFERRED': 2} for row in dependencies))

    def test_codeowners_priority_last_match_empty_owners_and_case_are_source_only(self):
        files = {
            '.github/CODEOWNERS': '* @global\n/docs/ @docs\n/docs/private/\n*.py @python # retained comment\n',
            'CODEOWNERS': '* @wrong-root\n',
            'docs/CODEOWNERS': '* @wrong-docs\n',
            'docs/guide.md': '# Guide\n',
            'docs/private/guide.md': '# Private\n',
            'docs/Code.PY': '',
            'src/code.py': 'def run(): pass\n',
        }
        result = Graph(fixtures.snapshot(files)).hierarchy()
        rows = {r['path']: r for r in result['records'] if r['kind'] == 'file'}
        self.assertEqual(['@docs'], rows['docs/guide.md']['declared_owners'])
        self.assertEqual([], rows['docs/private/guide.md']['declared_owners'])
        self.assertEqual(3, rows['docs/private/guide.md']['owner_source']['line'])
        self.assertEqual(['@docs'], rows['docs/Code.PY']['declared_owners'])
        self.assertEqual(['@python'], rows['src/code.py']['declared_owners'])
        self.assertEqual('.github/CODEOWNERS', result['ownership']['source']['path'])
        self.assertFalse(result['ownership']['permissions_verified'])
        self.assertFalse(result['ownership']['grants_authority'])
        self.assertTrue(all(permitted(p) for p in CODEOWNERS_FILES))
        self.assertFalse(permitted('other/CODEOWNERS'))
        self.assertFalse(permitted('../CODEOWNERS'))

    def test_codeowners_documented_glob_shapes_remain_bounded_and_exact(self):
        cases = [
            ('docs/*', 'docs/guide.md', True), ('docs/*', 'docs/deep/guide.md', False),
            ('/docs/', 'docs/deep/guide.md', True), ('/docs/', 'other/docs/guide.md', False),
            ('apps/', 'nested/apps/tool.py', True), ('apps/', 'apps', False),
            ('**/logs', 'deep/logs/trace.py', True), ('**/logs', 'logs/trace.py', True),
            ('a/**/b/*.py', 'a/b/work.py', True), ('a/**/b/*.py', 'a/deep/b/work.py', True),
            ('a/**/b/*.py', 'a/deep/b/other/work.py', False),
            ('/apps/github', 'apps/github/source.py', True), ('/apps/github', 'other/apps/github/source.py', False),
            ('docs/**', 'docs', False), ('docs/**', 'docs/guide.py', True),
            ('a/**/b/**', 'a/nested/b', False), ('a/**/b/**', 'a/nested/b/deep/guide.py', True),
            ('*.js', 'deep/code.js', True), ('*.js', 'deep/code.ts', False),
        ]
        for pattern, path, expected in cases:
            with self.subTest(pattern=pattern, path=path):
                self.assertEqual(expected, pattern_matches(pattern, path))

    def test_unsupported_ownership_never_becomes_authoritative_or_complete(self):
        parsed = parse_codeowners('* @base\n!private/ @exception\n[abc].py @bad\nfoo\\ bar.py @space\n')
        self.assertFalse(parsed['complete'])
        self.assertEqual(3, len(parsed['omissions']))
        graph = Graph(fixtures.snapshot({'CODEOWNERS': '* @base\n!private/ @exception\n', 'file.py': ''}))
        row = next(r for r in graph.hierarchy()['records'] if r.get('path') == 'file.py')
        self.assertEqual('INCOMPLETE_SOURCE_RULES', row['ownership_status'])
        self.assertFalse(graph.hierarchy()['grants_authority'])
        self.assertEqual(['@base'], row['declared_owners'])

    def test_unindexed_preferred_ownership_does_not_fall_through_to_another_file(self):
        data = fixtures.snapshot({'.github/CODEOWNERS': '* @primary\n', 'CODEOWNERS': '* @fallback\n', 'a.py': ''})
        data['fragments'].pop('.github/CODEOWNERS')
        graph = Graph(data)
        self.assertEqual('NOT_INDEXED', graph.hierarchy()['ownership']['status'])
        self.assertTrue(all(not r['declared_owners'] for r in graph.hierarchy()['records'] if r['kind'] == 'file'))
        root = next(r for r in graph.hierarchy()['records'] if r.get('path') == '.' and r['kind'] == 'directory')
        self.assertEqual(1, root['file_statuses']['pending'])
        self.assertTrue(graph.wiki()['partial_document'])

    def test_unavailable_ownership_bytes_and_incomplete_tree_keep_unknowns(self):
        data = fixtures.snapshot({'CODEOWNERS': '* @base\n', 'a.py': ''})
        data['fragments']['CODEOWNERS'] = metadata_fragment('CODEOWNERS', 'Source too large', 4000000)
        unavailable = Graph(data).hierarchy()
        self.assertEqual('UNAVAILABLE', unavailable['ownership']['status'])
        self.assertTrue(all(not row['declared_owners'] for row in unavailable['records'] if row['kind'] == 'file'))
        data = fixtures.snapshot({'CODEOWNERS': '* @base\n', 'a.py': ''})
        data['session_subset'] = True
        incomplete = Graph(data).hierarchy()
        self.assertEqual('UNCONFIRMED_FILE_PRIORITY', incomplete['ownership']['status'])
        self.assertFalse(incomplete['coverage']['tree_complete'])

    def test_paged_hierarchy_covers_all_records_and_fences_query_scope_revision(self):
        graph = Graph(fixtures.snapshot({f'group{i % 5}/source_{i}.py': f'def value_{i}(): return {i}\n' for i in range(400)}))
        envelope = {'graph': graph.metadata()}
        request = {'action': 'hierarchy', 'limit': 20, 'budget_bytes': 6000}
        seen, cursors = set(), set()
        first = None
        for _ in range(500):
            result = graph_page(graph, 'scope', request, envelope)
            if first is None:
                first = copy.deepcopy(result)
            self.assertEqual('FOUND', result['status'])
            self.assertFalse(result['truncated'])
            self.assertLessEqual(len(encoded(result).encode()), 6000)
            for row in result['records']:
                self.assertNotIn(row['id'], seen)
                seen.add(row['id'])
            if not result['has_more']:
                break
            self.assertNotIn(result['next_cursor'], cursors)
            cursors.add(result['next_cursor'])
            request['result_cursor'] = result['next_cursor']
        else:
            self.fail('Hierarchy pages failed to terminate')
        self.assertEqual({r['id'] for r in graph.hierarchy()['records']}, seen)
        request['result_cursor'] = first['next_cursor']
        for namespace, changed in [('other', request), ('scope', dict(request, query='source')),
                                   ('scope', dict(request, paths=['group1']))]:
            with self.assertRaises(ValueError):
                graph_page(graph, namespace, changed, envelope)
        changed_graph = Graph(fixtures.snapshot({'new.py': ''}, 'b' * 40))
        with self.assertRaises(ValueError):
            graph_page(changed_graph, 'scope', request, {'graph': changed_graph.metadata()})
        wiki = graph.wiki()
        self.assertTrue(wiki['partial_document'])
        displayed = [row for row in wiki['hierarchy']['entries'] if row['kind'] == 'file']
        self.assertEqual(400 - len(displayed), wiki['omitted_file_entries'])
        self.assertGreater(wiki['omitted_file_entries'], 0)
        self.assertLessEqual(len(encoded(wiki).encode()), 16000)

    def test_filtered_hierarchy_preserves_container_chain_without_unrelated_files(self):
        graph = Graph(fixtures.snapshot({'package.json': '{}', 'app/deep/file.py': '', 'other.py': ''}))
        page = graph_page(graph, 'scope', {'action': 'hierarchy', 'paths': ['app/deep'], 'budget_bytes': 16000}, {})
        by_path = {r.get('path') for r in page['records']}
        self.assertTrue({'.', 'app', 'app/deep', 'app/deep/file.py'} <= by_path)
        self.assertNotIn('other.py', by_path)
        self.assertEqual(1, len([r for r in page['records'] if r['kind'] == 'module']))


class HierarchyServiceTests(unittest.TestCase):
    setUp = fixtures.GraphServiceTests.setUp
    tearDown = fixtures.GraphServiceTests.tearDown
    api = fixtures.GraphServiceTests.api
    call = fixtures.GraphServiceTests.call

    def test_existing_service_exposes_source_summary_and_rechecks_account(self):
        self.files.update({'pyproject.toml': '[project]\nname = "example"', '.github/CODEOWNERS': '*.py @python\n'})
        self.call('index')
        result = self.call('hierarchy', budget_bytes=32000)
        self.assertEqual('FOUND', result['status'])
        self.assertFalse(result['stale'])
        self.assertTrue(any(r['kind'] == 'module' for r in result['records']))
        self.assertEqual('a' * 40, result['ownership']['source']['commit_sha'])
        self.assertFalse(result['grants_authority'])
        self.assertTrue(any(r.get('declared_owners') == ['@python'] for r in result['records']))

    def test_hierarchy_rechecks_access_and_account_after_cached_summary(self):
        self.call('index')
        self.call('hierarchy')
        self.denied = True
        with self.assertRaises(PermissionError):
            self.call('hierarchy')
        self.denied = False
        calls = 0
        def changed_account(path):
            nonlocal calls
            if path == '/user':
                calls += 1
                return {'id': self.actor if calls == 1 else self.actor + 1}
            return self.api(path)
        self.backend.api = changed_account
        with self.assertRaisesRegex(PermissionError, 'account changed'):
            self.call('hierarchy')

    def test_v8_manifest_refresh_preserves_v7_fragments_and_discovers_codeowners(self):
        self.call('index')
        namespace = scope('principal', self.actor, 'owner/repo', 'feature')
        previous = self.service.store.load(namespace, self.head)
        previous['manifest_extractor'] = 7
        for fragment in previous['fragments'].values():
            fragment['version'] = 7
        self.service.store.save(namespace, previous)
        self.assertEqual(8, EXTRACTOR_VERSION)
        self.assertTrue(self.call('status')['graph']['manifest_refresh_required'])
        self.files['.github/CODEOWNERS'] = '* @owner\n'
        reads = self.blob_reads
        result = self.call('index')
        self.assertEqual(1, self.blob_reads - reads)
        self.assertTrue(result['graph']['processing_complete'])
        self.assertEqual(3, result['graph']['processed_files'])
        hierarchy = self.call('hierarchy')
        self.assertEqual('.github/CODEOWNERS', hierarchy['ownership']['source']['path'])
        self.assertEqual('INDEXED_SOURCE_RULES', hierarchy['ownership']['status'])


if __name__ == '__main__':
    unittest.main()
