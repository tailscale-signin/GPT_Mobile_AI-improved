import base64
import copy
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
import unittest
import uuid
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.extract import extract, permitted
from v14.code_graph.engine import Graph, GraphStore, bounded, encoded, scope
from v14.code_graph.service import GraphService, validate
from v14.code_graph.index_priority import batch_paths
from v14.engineering import EngineeringService, EngineeringStore
from v14.engineering_backend import GitHubEngineeringBackend, blob_sha
from v14.github_api_governor import GitHubApiRateWait


def snapshot(files, sha='a' * 40):
    return {'schema_version': 1, 'repository': 'owner/repo', 'branch': 'feature', 'sha': sha,
            'manifest': {p: {'sha': blob_sha(t), 'size': len(t.encode())} for p, t in files.items()},
            'fragments': {p: extract(p, t) for p, t in files.items()}}


class ExtractionTests(unittest.TestCase):
    def test_python_module_alias_relationships_rebind_both_blobs_after_head_change(self):
        files = {'app/main.py': 'from . import service as api\ndef caller(): return api.work()\n',
                 'app/service.py': 'def work(): return 1\n', 'other/service.py': 'def work(): return 2\n'}
        before = Graph(snapshot(files))
        first, = before.neighbors('caller', 'outgoing', 'calls')['edges']
        self.assertEqual('app/service.py', before.nodes[first['target']]['path'])
        self.assertEqual('INFERRED', first['confidence'])
        self.assertFalse(first['provenance']['runtime_verified'])
        files['app/service.py'] = '\ndef work(): return 3\n'
        after = Graph(snapshot(files, 'b' * 40))
        second, = after.neighbors('caller', 'outgoing', 'calls')['edges']
        self.assertEqual(first['provenance']['source_blob_sha'], second['provenance']['source_blob_sha'])
        self.assertNotEqual(first['provenance']['target_blob_sha'], second['provenance']['target_blob_sha'])
        self.assertEqual(2, second['provenance']['target_line'])
        self.assertEqual('b' * 40, second['provenance']['commit_sha'])
        self.assertEqual(second, after.path('caller', second['target'])['edges'][0])
        self.assertNotIn('provenance', after.snapshot['fragments']['app/main.py']['edges'][0])
        files['app/service.py'] = 'def replaced(): pass\n'
        self.assertFalse(Graph(snapshot(files)).neighbors('caller', 'outgoing', 'calls')['edges'])

    def test_relative_import_uses_python_packages_and_preserves_ambiguous_and_missing_origins(self):
        files = {'pkg/__init__.py': 'def build(): pass\n', 'pkg/build.kt': 'fun build() {}\n',
                 'pkg/worker.py': 'from . import build\ndef start(): build()\n'}
        graph = Graph(snapshot(files))
        imp, = graph.neighbors('pkg/worker.py', 'outgoing', 'imports')['edges']
        self.assertEqual('pkg/__init__.py', graph.nodes[imp['target']]['path'])
        self.assertEqual(blob_sha(files['pkg/__init__.py']), imp['provenance']['target_blob_sha'])
        files.update({'pkg/service.py': 'def work(): pass\n', 'pkg/service/__init__.py': 'def work(): pass\n',
                      'pkg/worker.py': 'from . import service\n' + 'from .unknown import target\n' * 22 +
                                       'def start(): service.work()\n'})
        graph = Graph(snapshot(files))
        imports = graph.neighbors('pkg/worker.py', 'outgoing', 'imports')
        self.assertEqual((23, 3), (imports['unresolved_count'], imports['unresolved_omitted']))
        self.assertEqual('AMBIGUOUS', imports['unresolved'][0]['confidence'])
        self.assertEqual('UNRESOLVED', imports['unresolved'][1]['confidence'])
        self.assertFalse(imports['edges'])
        self.assertFalse(graph.neighbors('start', 'outgoing', 'calls')['edges'])

    def test_index_priority_is_task_first_then_balanced_across_directories(self):
        manifest = {f'app/source{i}.kt': {} for i in range(200)}
        manifest.update({f'gateway/module{i}.py': {} for i in range(20)})
        manifest['AGENTS.md'] = {}
        result = batch_paths(manifest, {}, ['gateway/module19.py'], 24)
        self.assertEqual(['gateway/module19.py', 'AGENTS.md'], result[:2])
        self.assertGreater(sum(path.startswith('gateway/') for path in result), 1)
        existing = {path: {} for path in manifest if path.startswith('app/')}
        result = batch_paths(manifest, existing, [], 24)
        self.assertEqual(20, sum(path.startswith('gateway/') for path in result))

    def test_python_structure_preserves_nested_owners_and_call_direction(self):
        graph = Graph(snapshot({'service.py': 'class Service:\n    def send(self):\n        return 1\n    def run(self):\n        return self.send()\n'}))
        result = graph.path('Service.run', 'Service.send')
        self.assertEqual('FOUND', result['status'])
        self.assertEqual('INFERRED', result['confidence'])
        self.assertEqual('NO_PATH_IN_INDEX', graph.path('Service.send', 'Service.run')['status'])
        self.assertTrue(all(n['commit_sha'] == 'a' * 40 and '#L' in n['url'] for n in result['nodes']))

    def test_search_recovers_one_misspelled_symbol_and_expands_dependencies(self):
        graph = Graph(snapshot({'engine.py': 'def dispatch(): return 1\n',
                                'caller.py': 'from engine import dispatch\ndef run(): return dispatch()\n'}))
        for typo in ('disptach', 'dispatxh', 'dispach', 'dispaatch'):
            with self.subTest(typo=typo):
                result = graph.query(typo, depth=1)
                self.assertEqual('APPROXIMATE_SYMBOL', result['search_strategy'])
                self.assertEqual('dispatch', result['nodes'][0]['name'])
                self.assertIn('run', [n['name'] for n in result['nodes']])
        self.assertEqual('LEXICAL_SYMBOL_AND_PATH', graph.query('dispatch')['search_strategy'])
        self.assertEqual('NOT_FOUND_IN_INDEX', graph.query('unrelatedxyz')['status'])
        self.assertTrue(graph.query('dispatch', limit=1, depth=2)['seeds_limited'])

    def test_same_name_and_dynamic_receivers_are_not_guessed(self):
        graph = Graph(snapshot({'a.py': 'def send(): pass\n', 'b.py': 'def send(): pass\n', 'c.py': 'def run(client):\n    client.send()\n'}))
        self.assertEqual('AMBIGUOUS', graph.neighbors('send')['status'])
        self.assertEqual([], graph.neighbors('run', 'outgoing', 'calls')['edges'])
        self.assertGreater(graph.metadata()['unresolved_references'], 0)

    def test_cmake_native_dependencies_are_literal_and_never_execution_proof(self):
        files = {
            'native/CMakeLists.txt': '# add_library(fake fake.cpp)\n'
                'add_library(core STATIC core.cpp)\n'
                'include("${CMAKE_CURRENT_SOURCE_DIR}/extra.cmake")\n'
                'add_executable(core_test ../testHost/core_test.cpp)\n'
                'target_link_libraries(core_test PRIVATE core ${DYNAMIC_LIBRARY})\n',
            'native/extra.cmake': 'target_sources(core PRIVATE extra.cpp ${UNKNOWN_SOURCE})\n',
            'native/core.cpp': 'int run() {return 1;}\n',
            'native/extra.cpp': 'int extra() {return 2;}\n',
            'testHost/core_test.cpp': 'int main() {return 0;}\n',
            'unrelated/CMakeLists.txt': 'add_library(core STATIC another.cpp)\n',
            'unrelated/another.cpp': 'int another() {return 3;}\n',
        }
        graph = Graph(snapshot(files))
        self.assertEqual('bounded.cmake.literal', graph.snapshot['fragments']['native/CMakeLists.txt']['parser'])
        self.assertEqual('partial', graph.snapshot['fragments']['native/CMakeLists.txt']['status'])
        self.assertFalse(graph.resolve('fake'))
        self.assertTrue(any(edge['relation'] == 'cmake_build_source' for edge in graph.edges))
        self.assertTrue(any(edge['relation'] == 'cmake_includes_build' for edge in graph.edges))
        self.assertFalse(any('DYNAMIC_LIBRARY' in ref['name'] or 'UNKNOWN_SOURCE' in ref['name'] for ref in graph.unresolved))
        impact = graph.impact(['native/core.cpp'], depth=6)
        self.assertIn('testHost/core_test.cpp', [row['path'] for row in impact['tests']])
        self.assertIn('native/extra.cpp', [row['path'] for row in impact['paths']])
        self.assertNotIn('unrelated/another.cpp', [row['path'] for row in impact['paths']])
        self.assertFalse(impact['runtime_verified'])
        self.assertTrue(all(row['execution_status'] == 'NOT_RUN' for row in impact['tests']))

    def test_cmake_comments_quoted_parentheses_and_repository_boundary(self):
        fragment = extract('native/CMakeLists.txt',
                           '#[=[ add_library(fake fake.cpp) ]=]\n'
                           'message("text with ) parentheses")\n'
                           'add_library(real STATIC a.cpp ../../outside.cpp)\n'
                           'target_sources(real PRIVATE [=[unresolved.cpp]=])\n')
        self.assertEqual(['real'], [n['name'] for n in fragment['nodes'] if n['kind'] == 'build_target'])
        self.assertEqual(['native/a.cpp'], [row['name'] for row in fragment['references'] if row['relation'] == 'cmake_build_source'])

    def test_python_syntax_failure_and_sensitive_paths(self):
        self.assertEqual('failed', extract('bad.py', 'def broken(')['status'])
        for path in ['../a.py', '/a.py', 'x/.git/config.json', 'secrets.json', 'build/a.py', '.env.json']:
            self.assertFalse(permitted(path))

    def test_kotlin_java_javascript_typescript_structural_parsers(self):
        cases = {'Service.kt': 'class Service {\n fun send(): Int { return 1 }\n fun run(): Int { return send() }\n}\n',
                 'Service.java': 'class Service { int send() {return 1;} int run() {return send();} }',
                 'service.js': 'function send(){return 1;} function run(){return send();}',
                 'service.ts': 'function send(): number {return 1;} function run(): number {return send();}'}
        for path, source in cases.items():
            with self.subTest(path=path):
                graph = Graph(snapshot({path: source}))
                self.assertNotEqual('unsupported', graph.snapshot['fragments'][path]['status'])
                self.assertEqual('FOUND', graph.path('run', 'send')['status'])

    def test_imported_test_is_ranked_by_relationship(self):
        graph = Graph(snapshot({'service.py': 'def run(): return 1\n', 'tests/test_service.py': 'from service import run\ndef test_run():\n    assert run() == 1\n'}))
        result = graph.impact(['service.py'])
        self.assertEqual('tests/test_service.py', result['tests'][0]['path'])
        self.assertEqual('NOT_RUN', result['tests'][0]['execution_status'])
        self.assertTrue(result['required_ci_unchanged'])

    def test_impact_bounds_the_seed_set_and_each_expanded_frontier(self):
        graph = Graph(snapshot({'service.py': 'def run(): return 1\n',
                                **{f'tests/test_{i}.py': 'from service import run\ndef check(): return run()\n'
                                   for i in range(8)}}))
        with patch('v14.code_graph.engine.MAX_IMPACT_NODES', 4):
            impact = graph.impact(['service.py'], depth=6)
            self.assertTrue(impact['truncated'])
            self.assertEqual(4, impact['visited_nodes'])
            self.assertEqual('SOURCE_CANDIDATES', impact['confidence'])
            self.assertTrue(impact['required_ci_unchanged'])
            self.assertFalse(impact['runtime_verified'])
            all_seeds = graph.impact(list(graph.snapshot['manifest']), depth=6)
            self.assertTrue(all_seeds['truncated'])
            self.assertEqual(4, all_seeds['visited_nodes'])
            self.assertGreater(all_seeds['seed_nodes'], 4)
        self.assertFalse(graph.impact(['service.py'])['truncated'])

    def test_changing_callee_invalidates_unchanged_callers(self):
        files = {'service.py': 'def run(): return 1\n', 'tests/test_service.py': 'from service import run\ndef test_run():\n    run()\n'}
        old = Graph(snapshot(files))
        files['service.py'] = 'def renamed(): return 2\n'
        new = Graph(snapshot(files, 'b' * 40))
        self.assertEqual('NO_PATH_IN_INDEX', new.path('test_run', 'renamed')['status'])
        self.assertTrue(new.compare(old)['removed_relationships'])

    def test_relative_javascript_import_links_to_exact_module(self):
        graph = Graph(snapshot({'client.js': 'export function send() { return 1; }',
                                'app.js': 'import {send} from "./client"; function run() { return send(); }'}))
        self.assertEqual('FOUND', graph.path('run', 'send')['status'])

    def test_relative_web_imports_use_only_declared_names_in_the_exact_directory(self):
        for path in ('app.js', 'app.ts', 'app.tsx'):
            files = {path: 'import {send as deliver} from "./client.js"; function run() { deliver(); hidden(); }',
                     'other/client.js': 'export function send() {}'}
            missing = Graph(snapshot(files))
            self.assertEqual('NO_PATH_IN_INDEX', missing.path('run', 'send')['status'])
            files['client.js'] = 'export function send() {} export function hidden() {}'
            graph = Graph(snapshot(files))
            targets = [graph.nodes[edge['target']] for edge in graph.edges if edge['relation'] == 'calls']
            self.assertEqual([('client.js', 'send')], [(target['path'], target['name']) for target in targets])

    def test_explicit_node_module_kinds_retain_the_parser_and_import_target(self):
        fragment = extract('src/common.cjs', 'function send() { return 7; } module.exports = { send };')
        self.assertEqual('indexed', fragment['status'])
        self.assertIn('send', [node['name'] for node in fragment['nodes'] if node['kind'] == 'function'])
        for extension, runtime_extension in [('cts', 'cjs'), ('mts', 'mjs')]:
            with self.subTest(extension=extension):
                graph = Graph(snapshot({'src/main.' + extension:
                    'import {send} from "./util.' + runtime_extension + '"; function run() { send(); }',
                    'src/util.' + extension: 'export function send() { return 7; }'}))
                self.assertEqual('FOUND', graph.path('run', 'send')['status'])

    def test_missing_import_cannot_resolve_to_unrelated_same_name(self):
        graph = Graph(snapshot({'other.py': 'def send(): pass\n', 'app.py': 'from missing import send\ndef run(): send()\n'}))
        self.assertEqual('NO_PATH_IN_INDEX', graph.path('run', 'send')['status'])

    def test_relative_python_import_never_uses_an_unrelated_module(self):
        graph = Graph(snapshot({'other/service.py': 'def send(): return 1\n',
                                'pkg/client.py': 'from .service import send\ndef run(): return send()\n'}))
        self.assertEqual('NO_PATH_IN_INDEX', graph.path('run', 'send')['status'])

    def test_relative_python_import_resolves_sibling_and_parent_packages(self):
        for path, imported in [('pkg/client.py', '.service'), ('pkg/sub/client.py', '..service')]:
            with self.subTest(path=path):
                graph = Graph(snapshot({'pkg/service.py': 'def send(): return 1\n',
                                        'other/service.py': 'def send(): return 2\n',
                                        path: f'from {imported} import send\ndef run(): return send()\n'}))
                targets = [node for node in graph.nodes.values() if node['path'] == 'pkg/service.py' and node['name'] == 'send']
                self.assertEqual('FOUND', graph.path('run', targets[0]['id'])['status'])

    def test_contract_comparison_and_diagnostic_mapping(self):
        graph = Graph(snapshot({'server.py': 'def response():\n    return {"head_sha": "abc"}\n',
                                'Client.kt': 'fun read(data: Map<String, String>) {\n data.get("head_sha")\n data.get("wrong_name")\n}\n'}))
        result = graph.contracts('server.py', 'Client.kt')
        self.assertEqual(['head_sha'], result['matched_fields'])
        self.assertEqual('wrong_name', result['consumer_fields_without_producer'][0]['name'])
        self.assertFalse(graph.diagnose('at server.py:2 in response')['root_cause_proven'])

    def test_diagnostics_select_containing_declaration_from_source_line(self):
        graph = Graph(snapshot({'service.py': 'def first():\n    return 1\n\ndef second():\n    return 2\n'}))
        for log in ['at service.py:5', 'File "service.py", line 5']:
            result = graph.diagnose(log)
            self.assertEqual('second', result['nodes'][0]['name'])
            self.assertNotIn('first', [n['name'] for n in result['nodes']])
            self.assertEqual(5, result['nodes'][0]['diagnostic_locations'][0]['line'])

    def test_cycles_documentation_and_pr_overlap_are_review_signals(self):
        graph = Graph(snapshot({'a.py': 'import b\ndef one(): pass\n', 'b.py': 'import a\ndef two(): pass\n'}))
        self.assertTrue(graph.architecture()['dependency_cycles'])
        self.assertIn('```mermaid', graph.wiki()['markdown'])
        result = graph.pr_overlap([{'number': 1, 'files': ['a.py']}, {'number': 2, 'files': ['b.py']}])
        self.assertEqual(1, len(result['overlaps']))
        self.assertFalse(result['merge_authorized'])

    def test_context_budget_retains_valid_json_and_no_dangling_edges(self):
        graph = Graph(snapshot({'a.py': '\n'.join(f'def f{i}(): return {i}' for i in range(200))}))
        result = bounded(graph.query('def', 100), 2048)
        self.assertLessEqual(len(encoded(result).encode()), 2048)
        self.assertTrue(result['truncated'])
        ids = {n['id'] for n in result.get('nodes', [])}
        self.assertTrue(all(e['source'] in ids and e['target'] in ids for e in result.get('edges', [])))


class GraphServiceTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.database = Path(self.temp.name) / 'jobs.db'
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(),
                                  _durable_connect=lambda: sqlite3.connect(self.database))
        self.storage = EngineeringStore(runtime)
        self.actor = 7
        self.files = {'a.py': 'def private_function(): return 1\n', 'b.py': 'from a import private_function\ndef run(): return private_function()\n'}
        self.head = 'a' * 40
        self.denied = False
        self.blob_reads = 0
        self.backend = SimpleNamespace(api=self.api)
        self.service = GraphService(self.storage, self.backend)
        self.request = {'action': 'index', 'repository': 'owner/repo', 'branch': 'feature', 'commit_sha': self.head}

    def test_old_python_syntax_failure_reindexes_verified_prefix_and_reuses_healthy_sibling(self):
        self.files['a.py'] = 'class BeforeError:\n    pass\n\n1syntax_error\nclass AfterError: pass\n'
        result = self.call('index')
        namespace = scope('principal', self.actor, 'owner/repo', 'feature')
        previous = self.service.store.load(namespace, self.head)
        self.assertEqual({'partial': 1, 'indexed': 1}, result['graph']['file_statuses'])
        self.assertEqual('python.ast.prefix', previous['fragments']['a.py']['parser'])
        self.assertEqual(3, previous['fragments']['a.py']['parsed_through_line'])
        names = {row['name'] for row in previous['fragments']['a.py']['nodes']}
        self.assertIn('BeforeError', names)
        self.assertNotIn('AfterError', names)

        previous['manifest_extractor'] = 5
        for fragment in previous['fragments'].values():
            fragment['version'] = 5
        previous['fragments']['a.py'].update(status='failed', warnings=['SyntaxError: source could not be fully parsed'])
        self.service.store.save(namespace, previous)
        reads = self.blob_reads
        resumed = self.call('index')
        self.assertEqual(reads + 1, self.blob_reads)
        self.assertEqual({'partial': 1, 'indexed': 1}, resumed['graph']['file_statuses'])
        self.assertTrue(resumed['graph']['processing_complete'])
        self.assertFalse(resumed['graph']['coverage_complete'])

    def test_manifest_upgrade_retains_compatible_fragments_and_indexes_new_build_files(self):
        self.call('index')
        namespace = scope('principal', self.actor, 'owner/repo', 'feature')
        previous = self.service.store.load(namespace, self.head)
        previous['manifest_extractor'] = 4
        for fragment in previous['fragments'].values():
            fragment['version'] = 4
        self.service.store.save(namespace, previous)
        status = self.call('status')
        self.assertTrue(status['graph']['manifest_refresh_required'])
        self.assertFalse(status['graph']['processing_complete'])
        self.files['CMakeLists.txt'] = 'add_library(core STATIC a.py)\n'
        reads = self.blob_reads
        result = self.call('index')
        self.assertFalse(result['graph']['manifest_refresh_required'])
        self.assertEqual(3, result['graph']['processed_files'])
        self.assertEqual(1, self.blob_reads - reads)
        self.assertGreaterEqual(result['graph']['index_metrics']['cache_hits'], 2)

    def test_unreachable_finds_only_same_suite_exits_with_pinned_paginated_evidence(self):
        self.files['a.py'] = (
            'def run(items):\n'
            '    for item in items:\n'
            '        if item:\n'
            '            continue\n'
            '            hidden()\n'
            '        reachable()\n'
            '    try:\n'
            '        return 4\n'
            '        hidden_again()\n'
            '    finally:\n'
            '        cleanup()\n'
        )
        self.call('index')
        with patch.object(self.service.store, 'load', side_effect=AssertionError('Single path restored the full graph')):
            first = self.call('unreachable', paths=['a.py'], limit=1)
            second = self.call('unreachable', paths=['a.py'], result_cursor=first['next_cursor'])
            self.assertEqual('ANALYZED', first['status'])
            self.assertEqual(2, first['total_findings'])
            self.assertEqual(('continue', 4, 5), tuple(first['findings'][0][k] for k in ('exit', 'exit_line', 'line')))
            self.assertEqual(('return', 8, 9), tuple(second['findings'][0][k] for k in ('exit', 'exit_line', 'line')))
            self.assertFalse(second['has_more'])
            self.assertEqual((self.head, blob_sha(self.files['a.py'])), (second['commit_sha'], second['blob_sha']))
            with self.assertRaises(ValueError):
                self.call('unreachable', paths=['b.py'], result_cursor=first['next_cursor'])
            self.assertEqual([], self.call('unreachable', paths=['b.py'])['findings'])
            self.assertEqual('PATH_NOT_INDEXED', self.call('unreachable', paths=['absent.py'])['status'])
            self.denied = True
            with self.assertRaises(PermissionError):
                self.call('unreachable', paths=['a.py'])

    def test_unreachable_reports_constant_branches_and_exhaustive_exits(self):
        self.files['a.py'] = ('def f(flag):\n    if False:\n        never()\n    if flag:\n'
                              '        return 3\n    else:\n        raise ValueError()\n    unreachable()\n'
                              'def g(flag):\n    if flag:\n        return\n    reachable()\n')
        self.call('index')
        receipt = self.call('unreachable', paths=['a.py'])
        self.assertEqual(self.head, receipt['commit_sha'])
        self.assertEqual(blob_sha(self.files['a.py']), receipt['blob_sha'])
        self.assertEqual([(3, 'constant_condition'), (8, 'all_branches_terminate')],
                         [(finding['line'], finding['exit']) for finding in receipt['findings']])

    def test_unreachable_distinguishes_unanalyzed_source_from_zero_findings(self):
        self.files.update({'invalid.py': 'return 3\nprint(1)', 'large.py': '#' * (256 * 1024 + 1)})
        self.call('index')
        self.assertEqual('SOURCE_NOT_ANALYZED', self.call('unreachable', paths=['invalid.py'])['status'])
        reads = self.blob_reads
        self.assertEqual('SOURCE_EXCEEDS_ANALYSIS_BOUND', self.call('unreachable', paths=['large.py'])['status'])
        self.assertEqual(reads, self.blob_reads)
        for paths in ([], ['a.py', 'b.py'], ['../a.py'], ['CMakeLists.txt']):
            with self.assertRaises(ValueError):
                self.call('unreachable', paths=paths)

    def test_synchronous_batch_confirmation_survives_restart_and_matches_only_its_request(self):
        attempt = 'b9f76ca6-419d-4aa4-98ba-c7acd5019db6'
        self.service.execute('client', dict(self.request, sync_index_request_id=attempt))
        restored = GraphService(self.storage, self.backend)
        status = dict(self.request, action='status', confirm_sync_index_request_id=attempt)
        reads = self.blob_reads
        self.assertEqual(restored.execute('client', status)['confirmed_sync_request_id'], attempt)
        other = 'e9f76ca6-419d-4aa4-98ba-c7acd5019db6'
        self.assertNotIn('confirmed_sync_request_id', restored.execute('client', dict(status, confirm_sync_index_request_id=other)))
        self.assertNotIn('confirmed_sync_request_id', restored.execute('another-client', status))
        self.assertNotIn('sync_index_receipts', restored.execute('client', dict(self.request, action='status')))
        self.assertEqual(self.blob_reads, reads)

    def test_synchronous_index_binds_encrypted_physical_receipts_without_fabricated_job(self):
        fixture = self

        class Binding:
            def __init__(self, backend, observer):
                self.backend, self.observer = backend, observer
            def __enter__(self):
                self.previous = self.backend.observer
                self.backend.observer = self.observer
            def __exit__(self, *_):
                self.backend.observer = self.previous

        class ObservedBackend:
            def __init__(self):
                self.observer = None
            def physical_owner(self, observer):
                return Binding(self, observer)
            def physical_observer(self):
                return self.observer
            def api(self, path, *args, **kwargs):
                if self.observer is None:
                    return fixture.api(path)
                physical = 'ghr_' + uuid.uuid4().hex
                self.observer.started(physical, method='GET', path=path, request_role='GRAPH_API',
                                      preparation_ms=0, queue_wait_ms=0, dispatch_preparation_ms=0)
                try:
                    value = fixture.api(path)
                except BaseException:
                    self.observer.finished(physical, status=None, success=False,
                                           response_headers_ms=None, transport_and_decode_ms=0)
                    raise
                self.observer.finished(physical, status=200, success=True,
                                       response_headers_ms=0, transport_and_decode_ms=0)
                return value

        receipt = 'c9f76ca6-419d-4aa4-98ba-c7acd5019db6'
        service = GraphService(self.storage, ObservedBackend())
        service.execute('principal', dict(self.request, sync_index_request_id=receipt))
        status = service.execute('principal', dict(
            self.request, action='status', confirm_sync_index_request_id=receipt,
            sync_request_receipt_after=0, sync_request_receipt_limit=100, budget_bytes=64000))
        page = status['sync_request_receipts']
        self.assertEqual(receipt, page['sync_index_request_id'])
        self.assertGreaterEqual(len(page['requests']), 6)
        self.assertTrue(all(row['started']['sync_index_request_id'] == receipt for row in page['requests']))
        self.assertTrue(all(row['finished']['success'] for row in page['requests']))
        paths = [row['started']['path'] for row in page['requests']]
        self.assertTrue(any('/git/blobs/' in path for path in paths))
        self.assertNotIn('job_id', json.dumps(page))

    def test_large_pull_inventory_pages_from_durable_exact_revision_after_restart(self):
        files = [{'path': f'changed/file-{index}.kt'} for index in range(3001)]
        coverage = {'source': 'APPROVED_GIT_MIRROR', 'base_sha': 'b' * 40, 'head_sha': self.head,
                    'expected': len(files), 'observed_unique': len(files), 'missing': 0,
                    'complete': True, 'remote_pages_read': 30, 'remote_revision_revalidated': True}
        request = dict(self.request, action='pull_inventory', pull_number=7, base_branch='main',
                       base_sha='b' * 40, limit=100, budget_bytes=64000)
        with patch('v14.pull_file_inventory.collect_public_inventory', return_value=(files, coverage)) as collect:
            first = self.service.execute('principal', request)
        self.assertEqual(100, len(first['files']))
        self.assertTrue(first['has_more'])
        self.assertEqual((3001, 3001, 0), tuple(first['coverage'][key] for key in ('expected', 'observed_unique', 'missing')))
        collect.assert_called_once()

        restored = GraphService(self.storage, self.backend)
        second_request = dict(request, result_offset=first['next_offset'], result_cursor=first['next_cursor'])
        with patch('v14.pull_file_inventory.collect_public_inventory', side_effect=AssertionError('durable page recollected')):
            second = restored.execute('principal', second_request)
        self.assertEqual('changed/file-100.kt', second['files'][0]['path'])
        self.assertEqual(first['inventory_sha256'], second['inventory_sha256'])
        with self.assertRaises(ValueError):
            restored.execute('principal', dict(second_request, result_offset=201))

    def test_public_pull_continuations_revalidate_only_the_terminal_page(self):
        backend = SimpleNamespace(authorize=MagicMock(return_value=self.head))
        service = GraphService(self.storage, backend, public=True)
        files = [{'path': f'changed/{index}.kt'} for index in range(201)]
        coverage = {'source': 'APPROVED_GIT_MIRROR', 'base_sha': 'b' * 40, 'head_sha': self.head,
                    'expected': len(files), 'observed_unique': len(files), 'missing': 0,
                    'complete': True, 'remote_pages_read': 1, 'remote_revision_revalidated': True}
        request = dict(self.request, action='pull_inventory', pull_number=7, base_branch='main',
                       base_sha='b' * 40, limit=100, budget_bytes=64000)
        with patch('v14.pull_file_inventory.collect_public_inventory', return_value=(files, coverage)):
            first = service.execute('principal', request)
        backend.authorize.reset_mock()
        second_request = dict(request, result_offset=first['next_offset'], result_cursor=first['next_cursor'])
        second = service.execute('principal', second_request)
        backend.authorize.assert_not_called()
        self.assertNotIn('terminal_revalidated', second)
        final_request = dict(request, result_offset=second['next_offset'], result_cursor=second['next_cursor'])
        with patch('v14.pull_file_inventory.public_inventory_revision') as revision:
            final = service.execute('principal', final_request)
        backend.authorize.assert_called_once()
        revision.assert_called_once_with(backend, final_request, '/repos/owner/repo', len(files))
        self.assertTrue(final['terminal_revalidated'])
        self.assertFalse(final['has_more'])

    def tearDown(self):
        self.temp.cleanup()

    def api(self, path):
        if path == '/user':
            return {'id': self.actor}
        if path == '/repos/owner/repo':
            if self.denied:
                raise PermissionError('Access revoked')
            return {'full_name': 'owner/repo', 'permissions': {'pull': True}}
        if '/commits/' in path:
            return {'sha': path.rsplit('/', 1)[-1]}
        if '/git/ref/' in path:
            return {'object': {'sha': self.head}}
        if '/git/trees/' in path:
            return {'truncated': False, 'tree': [{'path': p, 'sha': blob_sha(t), 'size': len(t.encode()), 'mode': '100644', 'type': 'blob'} for p, t in self.files.items()]}
        if '/git/blobs/' in path:
            self.blob_reads += 1
            text = next(t for t in self.files.values() if blob_sha(t) == path.rsplit('/', 1)[-1])
            return {'encoding': 'base64', 'size': len(text.encode()), 'content': base64.b64encode(text.encode()).decode()}
        raise AssertionError(path)

    def call(self, action, **extra):
        return self.service.execute('principal', dict(self.request, action=action, **extra))

    def test_enterprise_session_only_graph_keeps_its_host_in_source_links(self):
        from v14.github_origins import GitHubOrigins
        origins = GitHubOrigins.from_endpoint('git.example.test')
        self.backend.origins = origins
        job = {'principal': 'principal', 'request': dict(self.request, github_host=origins.host, memory_mode='SESSION_ONLY'),
               'data': {'head_sha': self.head, 'actor_id': self.actor,
                        'tree': {path: {'sha': blob_sha(text), 'mode': '100644', 'type': 'blob'} for path, text in self.files.items()},
                        'files': {path: {'content': text} for path, text in self.files.items()}}}
        selected = self.service.session_snapshot(job, ['a.py'])
        self.assertEqual(origins.host, selected['github_host'])
        self.assertTrue(all(node['url'].startswith(origins.web + '/') for node in Graph(selected).nodes.values()))

    def test_read_only_host_indexes_and_queries_without_engineering_write_or_model_readiness(self):
        runtime = self.storage.runtime
        runtime.load_mcp_config = lambda: {'github-official': {'env': {'GITHUB_TOKEN': 'graph-read-secret', 'GITHUB_READ_ONLY': 'true'}}}
        runtime.LLAMA_BASE = 'http://127.0.0.1:8080'
        runtime.get_all_mcp_tools = lambda force_refresh=False: []
        runtime.execute_mcp_tool = lambda *args, **kwargs: self.fail('No other MCP tool is needed')
        runtime.get_gateway_tool_route = lambda *args, **kwargs: 'unrelated'
        backend = GitHubEngineeringBackend(runtime)
        engineering = EngineeringService(self.storage, backend)
        self.service = engineering.graph
        requests = []

        def read(method, url, **kwargs):
            self.assertEqual('GET', method)
            self.assertEqual('Bearer graph-read-secret', kwargs['headers']['Authorization'])
            self.assertFalse(kwargs['allow_redirects'])
            requests.append(url)
            response = MagicMock()
            response.status_code = 200
            response.iter_content.return_value = [json.dumps(self.api(url.removeprefix('https://api.github.com'))).encode()]
            response.__enter__.return_value = response
            return response

        with patch.dict(os.environ, {}, clear=True), patch('requests.request', side_effect=read), \
                patch.object(backend, 'model_executor', side_effect=AssertionError('Graph extraction uses no model')), \
                patch.object(engineering.capabilities, '_probe', side_effect=AssertionError('Graph reads need no model probe')):
            result = self.call('index')
            self.assertFalse(result['has_more'])
            self.assertEqual('FOUND', self.call('query', query='private_function')['status'])
            self.assertFalse(backend.available())
            self.assertTrue(self.service.backend.available())
            readiness = engineering.readiness()
            self.assertFalse(readiness['ready'])
            self.assertTrue(readiness['graph_ready'])
            self.assertEqual('missing', readiness['checks']['host_github_connection'])
            self.assertEqual('configured', readiness['checks']['graph_host_github_connection'])
            self.assertIsNone(readiness['github_reachable'])
            self.assertIsNone(readiness['inference_ready'])
            from v14.code_graph.tools import install_graph_tool, TOOL_NAME
            install_graph_tool(runtime, engineering, lambda principal: True)
            self.assertIn(TOOL_NAME, [row['function']['name'] for row in runtime.get_all_mcp_tools()])
            runtime.LLAMA_BASE = 'https://remote.example.test'
            self.assertEqual([], runtime.get_all_mcp_tools())
        self.assertEqual(2, self.blob_reads)
        self.assertGreaterEqual(len(requests), 12)

    def test_persistence_encryption_and_account_branch_principal_isolation(self):
        self.call('index')
        self.assertNotIn(b'private_function', self.database.read_bytes())
        restored = GraphService(self.storage, self.backend)
        self.assertEqual('FOUND', restored.execute('principal', dict(self.request, action='query', query='private_function'))['status'])
        self.assertEqual('NOT_INDEXED', restored.execute('another', dict(self.request, action='query'))['status'])
        self.actor = 8
        self.assertEqual('NOT_INDEXED', self.call('status')['status'])
        self.actor = 7
        self.assertEqual('NOT_INDEXED', self.call('status', branch='other')['status'])

    def test_permission_revocation_blocks_cached_queries(self):
        self.call('index')
        self.denied = True
        with self.assertRaises(PermissionError):
            self.call('query', query='private_function')

    def test_key_loss_does_not_regenerate_key_for_graph_records(self):
        self.call('index')
        key = self.database.with_suffix('.engineering.key')
        key.unlink()
        with self.assertRaises(ValueError):
            self.call('status')
        self.assertFalse(key.exists())

    def test_old_parser_cache_is_rebuilt_at_the_same_revision(self):
        self.call('index')
        namespace = scope('principal', self.actor, 'owner/repo', 'feature')
        cached = self.service.store.load(namespace, self.head)
        for fragment in cached['fragments'].values():
            fragment['version'] = 1
        self.service.store.save(namespace, cached)
        self.assertEqual(0, self.call('status')['graph']['processed_files'])
        self.assertEqual(2, self.blob_reads)
        self.call('index')
        self.assertEqual(4, self.blob_reads)
        self.assertEqual('FOUND', self.call('query', query='private_function')['status'])

    def test_oversized_metadata_reuse_survives_restart_without_claiming_source_coverage(self):
        from v14.code_graph.extract import MAX_SOURCE_BYTES
        self.files['large.json'] = 'x' * (MAX_SOURCE_BYTES + 1)
        self.call('index')
        self.assertEqual(2, self.blob_reads)
        self.service = GraphService(self.storage, self.backend)
        self.request['commit_sha'] = self.head = 'b' * 40
        self.files['b.py'] += '# revised\n'
        graph = self.call('index')['graph']
        self.assertEqual(2, graph['index_metrics']['cache_hits'])
        self.assertEqual(1, graph['index_metrics']['parsed_files'])
        self.assertEqual(1, graph['file_statuses']['unsupported'])
        self.assertFalse(graph['coverage_complete'])
        self.assertEqual(3, self.blob_reads)
        self.request['commit_sha'] = self.head = 'c' * 40
        self.files['large.json'] = '{"value":1}'
        changed = self.call('index')['graph']
        self.assertEqual(2, changed['index_metrics']['cache_hits'])
        self.assertEqual(1, changed['index_metrics']['parsed_files'])
        self.assertFalse(changed['file_statuses'].get('unsupported'))
        self.assertEqual(4, self.blob_reads)

    def test_incompatible_or_retryable_metadata_never_substitutes_for_source(self):
        from v14.code_graph.extract import MAX_SOURCE_BYTES, metadata_fragment
        path = 'large.json'
        size = MAX_SOURCE_BYTES + 1
        fragment = metadata_fragment(path, 'Too large', size)
        entry = dict(sha='d' * 40, size=size)
        prior = dict(manifest={path: entry}, fragments={path: fragment})
        with (patch.object(self.service.store, 'prior_revisions', return_value=['b' * 40]),
              patch.object(self.service.store, 'load', return_value=prior)):
            for changes in ({'retryable': True}, {'version': -1}, {'parser': 'unavailable'},
                            {'status': 'failed'}, {'declared_bytes': size + 1}):
                with self.subTest(changes=changes):
                    prior['fragments'][path] = dict(fragment, **changes)
                    target = dict(sha=self.head, manifest={path: entry}, fragments={})
                    self.assertFalse(self.service.reuse_fragments('scope', target)['fragments'])
            prior['fragments'][path] = fragment
            for changes in ({'sha': 'f' * 40}, {'size': size + 1}, {'size': MAX_SOURCE_BYTES}, {'size': None}):
                with self.subTest(changes=changes):
                    target = dict(sha=self.head, manifest={path: dict(entry, **changes)}, fragments={})
                    self.assertFalse(self.service.reuse_fragments('scope', target)['fragments'])

    def test_incremental_update_reuses_blobs_and_removes_deleted_files(self):
        self.call('index')
        self.assertEqual(2, self.blob_reads)
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.files.pop('b.py')
        result = self.call('index')
        self.assertEqual(2, self.blob_reads)
        self.assertEqual(1, result['graph']['index_metrics']['cache_hits'])
        self.assertEqual('NOT_FOUND_IN_INDEX', self.call('query', query='run')['status'])

    def test_restored_files_reuse_older_authorized_fragments_after_restart(self):
        self.call('index')
        source = self.files.pop('b.py')
        self.request['commit_sha'] = self.head = 'b' * 40
        self.call('index')
        self.files['b.py'] = source
        self.request['commit_sha'] = self.head = 'c' * 40
        self.service = GraphService(self.storage, self.backend)
        result = self.call('index')
        self.assertEqual(2, self.blob_reads)
        self.assertEqual(2, result['graph']['index_metrics']['cache_hits'])
        self.assertEqual('FOUND', self.call('query', query='run')['status'])
        self.actor += 1
        self.call('index')
        self.assertEqual(4, self.blob_reads)

    def test_resumable_batches_and_wrong_cursor_rejection(self):
        self.files = {f'f{i}.py': f'def f{i}(): return {i}\n' for i in range(30)}
        first = self.call('index')
        self.assertTrue(first['has_more'])
        with self.assertRaises(ValueError):
            self.call('index', index_cursor='wrong')
        second = self.call('index', index_cursor=first['index_cursor'])
        self.assertFalse(second['has_more'])
        self.assertEqual(30, self.blob_reads)

    def test_failed_blob_preserves_siblings_and_can_be_retried_explicitly(self):
        original = self.backend.api
        bad = '/git/blobs/' + blob_sha(self.files['a.py'])
        def unavailable(path):
            if bad in path:
                raise OSError('private-token-do-not-retain')
            return original(path)
        self.backend.api = unavailable
        result = self.call('index')
        self.assertFalse(result['has_more'])
        status = self.call('status')
        self.assertFalse(status['graph']['complete'])
        self.assertEqual({'failed': 1, 'indexed': 1}, status['graph']['file_statuses'])
        self.assertNotIn('private-token-do-not-retain', encoded(status))
        self.backend.api = original
        self.call('index')
        self.assertFalse(self.call('status')['graph']['complete'])
        before = self.blob_reads
        self.call('index', retry_failed=True)
        self.assertEqual(before + 1, self.blob_reads)
        self.assertTrue(self.call('status')['graph']['complete'])

    def test_source_quota_pause_saves_successful_siblings_without_failed_file_markers(self):
        original = self.backend.api
        deferred = '/git/blobs/' + blob_sha(self.files['a.py'])

        def limited(path):
            if deferred in path:
                raise GitHubApiRateWait(600, reason='FOREGROUND_RESERVE')
            return original(path)

        self.backend.api = limited
        with self.assertRaises(GitHubApiRateWait):
            self.call('index')
        status = self.call('status')
        self.assertTrue(status['has_more'])
        self.assertEqual(1, status['graph']['processed_files'])
        self.assertEqual({'indexed': 1}, status['graph']['file_statuses'])
        self.assertEqual(0, status['graph']['retryable_files'])
        self.backend.api = original
        resumed = self.call('index', index_cursor=status['index_cursor'])
        self.assertFalse(resumed['has_more'])
        self.assertEqual(2, self.blob_reads)
        self.assertTrue(self.call('status')['graph']['complete'])

    def test_multiple_throttled_siblings_preserve_the_latest_observed_retry_deadline(self):
        original = self.backend.api
        self.files['c.py'] = 'def third(): return 3\n'
        waits = {blob_sha(self.files['a.py']): 1200, blob_sha(self.files['b.py']): 600}

        def limited(path):
            if '/git/blobs/' in path and path.rsplit('/', 1)[-1] in waits:
                raise GitHubApiRateWait(waits[path.rsplit('/', 1)[-1]])
            return original(path)

        self.backend.api = limited
        with self.assertRaises(GitHubApiRateWait) as caught:
            self.call('index')
        self.assertEqual('1200', caught.exception.response.headers['Retry-After'])
        self.assertEqual({'indexed': 1}, self.call('status')['graph']['file_statuses'])

    def test_cancelled_batch_retains_observed_rate_cause_without_publishing_fragments(self):
        import requests
        upstream = requests.HTTPError('private upstream rate response')
        upstream.response = SimpleNamespace(status_code=429, headers={'Retry-After': '900'})
        original = self.backend.api
        self.files['c.py'] = 'def third(): return 3\n'
        quota_blob = '/git/blobs/' + blob_sha(self.files['a.py'])
        success_blob = '/git/blobs/' + blob_sha(self.files['b.py'])
        for failure in (GitHubApiRateWait(900, reason='FOREGROUND_RESERVE'), upstream):
            with self.subTest(origin=type(failure).__name__):
                cancelled, successful = threading.Event(), threading.Event()
                self.service._cancellation.check = cancelled.is_set

                def source(path):
                    if quota_blob in path:
                        if not successful.wait(3):
                            raise AssertionError('successful sibling did not finish its source read')
                        cancelled.set()
                        raise failure
                    if success_blob in path:
                        result = original(path)
                        successful.set()
                        return result
                    if '/git/blobs/' in path:
                        if not cancelled.wait(3):
                            raise AssertionError('quota sibling did not reach cancellation')
                        raise InterruptedError('source batch cancelled')
                    return original(path)

                try:
                    with patch.object(self.backend, 'api', side_effect=source), \
                            patch.object(self.service.store, 'save', wraps=self.service.store.save) as save:
                        with self.assertRaises(InterruptedError) as caught:
                            self.call('index')
                        self.assertIs(failure, caught.exception.__cause__)
                        save.assert_not_called()
                    self.assertTrue(successful.is_set())
                finally:
                    del self.service._cancellation.check
                self.assertEqual('NOT_INDEXED', self.call('status')['status'])

    def test_blob_digest_mismatch_is_not_indexed_or_retried_implicitly(self):
        original = self.backend.api
        def corrupt(path):
            result = original(path)
            if '/git/blobs/' in path:
                result['content'] = base64.b64encode(b'def malicious(): pass').decode()
            return result
        self.backend.api = corrupt
        self.call('index')
        self.assertEqual({'failed': 2}, self.call('status')['graph']['file_statuses'])
        self.assertEqual('NOT_FOUND_IN_INDEX', self.call('query', query='malicious')['status'])
        reads = self.blob_reads
        self.call('index')
        self.assertEqual(reads, self.blob_reads)

    def test_blob_revocation_and_cancellation_abort_without_committing_batch(self):
        import requests
        original = self.backend.api
        errors = [PermissionError('revoked'), InterruptedError('stopped')]
        for status in (401, 403):
            response = requests.Response()
            response.status_code = status
            errors.append(requests.HTTPError(response=response))
        for error in errors:
            with self.subTest(error=type(error).__name__):
                def denied(path):
                    if '/git/blobs/' in path:
                        raise error
                    return original(path)
                self.backend.api = denied
                with self.assertRaises(type(error)):
                    self.call('index')
                self.assertEqual('NOT_INDEXED', self.call('status')['status'])

    def test_old_snapshot_is_marked_stale_and_metrics_are_measured(self):
        self.call('index')
        self.head = 'b' * 40
        self.assertTrue(self.call('query', query='private')['stale'])
        metrics = self.call('metrics')
        self.assertEqual('Not measured', metrics['token_savings'])
        self.assertGreater(metrics['measurements'][0]['requests'], 0)

    def test_repair_lookup_reaches_old_encrypted_notes_and_resolves_distant_supersession(self):
        self.call('index')
        old = self.call('note', kind='repair', content='CONTEXT_OVERFLOW distinctive ancient symptom', paths=['a.py'])
        namespace = scope('principal', self.actor, 'owner/repo', 'feature')
        store = self.service.store
        for index in range(520):
            store.note(namespace, {'kind': 'decision', 'content': 'Unrelated note ' + str(index),
                                   'sha': self.head, 'sources': {}})
        found = self.call('diagnose', log='CONTEXT_OVERFLOW')
        self.assertEqual([old['note_id']], [row['id'] for row in found['previous_repairs']])
        self.assertTrue(found['previous_repairs'][0]['supersession_verified'])
        self.assertNotIn(b'distinctive ancient symptom', self.database.read_bytes())
        self.assertNotIn(b'context_overflow', self.database.read_bytes().lower())
        replacement = self.call('note', kind='repair', content='Use the replacement implementation',
                                paths=['a.py'], supersedes=old['note_id'])
        self.assertNotEqual(old['note_id'], replacement['note_id'])
        self.assertEqual([], self.call('diagnose', log='CONTEXT_OVERFLOW')['previous_repairs'])
        self.assertFalse(store.has_note(scope('other', self.actor, 'owner/repo', 'feature'), old['note_id']))

    def test_legacy_note_lookup_migrates_bounded_rows_and_discloses_incomplete_index(self):
        self.call('index')
        old = self.call('note', kind='repair', content='Legacy distinctive exception', paths=['a.py'])
        namespace = scope('principal', self.actor, 'owner/repo', 'feature')
        for index in range(25):
            self.service.store.note(namespace, {'kind': 'decision', 'content': 'Legacy unrelated ' + str(index),
                                                'sha': self.head, 'sources': {}})
        self.storage.tx(lambda db: (db.execute('DELETE FROM code_graph_note_terms'),
                                    db.execute('DELETE FROM code_graph_note_index')))
        result = self.call('diagnose', log='Legacy distinctive')
        self.assertEqual([old['note_id']], [row['id'] for row in result['previous_repairs']])
        note = result['previous_repairs'][0]
        self.assertGreater(note['history_index_pending'], 0)
        self.assertFalse(note['supersession_verified'])
        self.assertTrue(note['review_required'])
        count = self.storage.tx(lambda db: db.execute('SELECT COUNT(*) FROM code_graph_note_index').fetchone()[0])
        self.assertLessEqual(count, 16)

    def test_notes_supersession_requirement_links_and_changed_source_review(self):
        self.call('index')
        first = self.call('note', kind='decision', content='Keep this decision private', paths=['a.py'])
        self.call('note', kind='decision', content='Use the newer design', paths=['a.py'], supersedes=first['note_id'])
        self.call('note', kind='requirement', content='Preserve private_function behavior', paths=['a.py'])
        self.assertEqual('UNTESTED', self.call('requirements')['requirements'][0]['validation']['status'])
        self.assertTrue(any(n['superseded'] for n in self.call('notes')['notes']))
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.files['a.py'] = 'def private_function(): return 2\n'
        self.call('index')
        self.assertTrue(all(n['review_required'] for n in self.call('notes')['notes']))

    def test_repair_history_matches_symptoms_before_selecting_kind_and_skips_superseded(self):
        self.call('index')
        first = self.call('note', kind='repair', content='HTTP 413 oversized payload', paths=['a.py'])
        second = self.call('note', kind='repair', content='HTTP 413 compact the replay body', paths=['a.py'], supersedes=first['note_id'])
        self.call('note', kind='repair', content='Broken microphone capture', paths=['b.py'])
        for index in range(35):
            self.call('note', kind='decision', content=f'HTTP 413 payload decision {index}', paths=['b.py'])
        result = self.call('diagnose', log='413 replay failure')
        self.assertEqual([second['note_id']], [row['id'] for row in result['previous_repairs']])
        self.assertEqual([], self.call('diagnose', log='error failed')['previous_repairs'])
        self.assertEqual([], self.call('query', query='unrelatedxyz')['related_memory'])
        matched = self.call('query', query='private_funtion')
        self.assertEqual('APPROXIMATE_SYMBOL', matched['search_strategy'])
        self.assertIn('private_function', [node['name'] for node in matched['nodes']])

    def test_ci_replan_uses_only_current_linked_blob_and_preserves_memory_boundaries(self):
        self.call('index')
        note = self.call('note', kind='repair', content='414 oversize target', paths=['a.py'])
        job = {'principal': 'principal', 'request': dict(self.request, memory_mode='HYBRID'),
               'data': {'actor_id': self.actor, 'head_sha': self.head, 'ci': {'checks_failed': True}}}
        self.storage.runtime.LLAMA_BASE = 'http://127.0.0.1:8080'
        result = self.service.recall(job, '414', role='planner')
        self.assertEqual('FOUND', result['status'])
        self.assertEqual(note['note_id'], result['previous_repairs'][0]['id'])
        self.assertFalse(result['previous_repairs'][0]['current_evidence'])
        self.assertNotIn('oversize', json.dumps(result))
        self.assertEqual('NOT_FOUND_IN_INDEX', self.service.recall(job, '499', role='planner')['status'])
        self.head = 'b' * 40
        self.request['commit_sha'] = self.head
        self.files['a.py'] = 'def updated(): return 3\n'
        self.call('index')
        job['data']['head_sha'] = self.head
        stale = self.service.recall(job, '414', role='planner')
        self.assertEqual([], stale['nodes'])
        self.assertTrue(stale['previous_repairs'][0]['review_required'])
        job['request']['memory_mode'] = 'SESSION_ONLY'
        self.assertNotIn('previous_repairs', self.service.recall(job, '414', role='planner'))

    def test_no_successful_api_read_is_misreported_as_a_test(self):
        note = {'receipt': {'payload': {'head_sha': self.head, 'success': True, 'source': 'github_api'}}}
        self.assertEqual('RECEIPT_LINKED_REVIEW_REQUIRED', self.service.requirement_evidence(note, {'sha': self.head})['status'])

    def test_workflow_receipt_requires_exact_repository_and_executed_head(self):
        note = {'receipt': {'payload': {'source': 'github_api', 'method': 'GET', 'trusted': True, 'success': True,
                'path': '/repos/owner/repo/actions/runs/42', 'head_sha': self.head,
                'result': {'head_sha': self.head, 'status': 'completed', 'conclusion': 'success'}}}}
        data = {'sha': self.head, 'repository': 'owner/repo'}
        self.assertEqual('LINKED_WORKFLOW_PASSED', self.service.requirement_evidence(note, data)['status'])
        self.assertTrue(self.service.requirement_evidence(note, data)['same_commit'])
        note['receipt']['payload']['result']['head_sha'] = 'b' * 40
        self.assertEqual('RECEIPT_LINKED_REVIEW_REQUIRED', self.service.requirement_evidence(note, data)['status'])
        self.assertFalse(self.service.requirement_evidence(note, data)['same_commit'])

    def test_federation_rechecks_every_repository(self):
        self.call('index')
        request = dict(self.request)
        request.pop('action')
        result = self.call('federated', query='private', targets=[request])
        self.assertEqual('owner/repo', result['repositories'][0]['repository'])
        with self.assertRaises((PermissionError, AssertionError)):
            self.call('federated', targets=[dict(request, repository='other/private')])

    def test_input_bounds_and_graphify_is_explicitly_configured(self):
        self.call('index')
        for extra in [{'depth': -1}, {'budget_bytes': 0}, {'commit_sha': 'main'}, {'paths': ['a'] * 101}]:
            with self.assertRaises(ValueError):
                self.call('query', **extra)
        with patch.dict('os.environ', {}, clear=True), self.assertRaises(ValueError):
            self.call('provider', query='private')

    def test_captured_read_can_resume_indexing_and_excludes_symlinks(self):
        tree = {p: {'sha': blob_sha(t), 'mode': '100644'} for p, t in self.files.items()}
        tree['link.py'] = {'sha': 'f' * 40, 'mode': '120000'}
        job = {'principal': 'principal', 'request': dict(self.request, memory_mode='HYBRID'),
               'data': {'actor_id': self.actor, 'head_sha': self.head}}
        self.service.capture(job, 'READ', {'tree': tree, 'files': {'a.py': {'content': self.files['a.py']}}})
        result = self.call('index')
        self.assertFalse(result['has_more'])
        self.assertEqual(1, self.blob_reads)
        self.assertEqual(1, result['graph']['index_metrics']['cache_hits'])

    def test_private_graph_recall_requires_local_model_and_persistent_opt_in(self):
        self.call('index')
        job = {'principal': 'principal', 'request': dict(self.request, memory_mode='HYBRID'),
               'data': {'actor_id': self.actor, 'head_sha': self.head}}
        self.storage.runtime.LLAMA_BASE = 'https://remote.example'
        self.assertEqual('DISABLED', self.service.recall(job, 'private_function')['status'])
        self.storage.runtime.LLAMA_BASE = 'http://127.0.0.1:8080'
        self.assertEqual('FOUND', self.service.recall(job, 'private_function')['status'])
        job['request']['memory_mode'] = 'SESSION_ONLY'
        self.assertEqual('DISABLED', self.service.recall(job, 'private_function')['status'])


if __name__ == '__main__':
    unittest.main()
