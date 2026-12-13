import hashlib
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import MagicMock, patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.jvm_impact import CompilerEvidence
from v14.code_graph.jvm_index_wire import encode_index
from v14.code_graph.engine import bounded
from v14.code_graph.service import GraphService
from v14.code_graph.extract import extract

JAVA = 'src/main/Api.java'
KOTLIN = 'src/main/Client.kt'
TEST = 'src/test/ClientTest.kt'
KEY = 'demo/Api.send(I)V'
SECOND = 'demo/Api.send(Ljava/lang/String;)V'
CALLER = 'demo/Client.run()V'
CHECK = 'demo/ClientTest.check()V'
CONTRACT = 'demo/Contract.send(I)V'
CONTRACT_PATH = 'src/main/Contract.java'


def with_hierarchy(data):
    data.update(schema=2,
                classes=[['demo/Api', 0, 33, 'java/lang/Object', ['demo/Contract']],
                         ['demo/Client', 1, 33, 'java/lang/Object', []],
                         ['demo/ClientTest', 2, 33, 'java/lang/Object', []],
                         ['demo/Contract', 3, 1537, 'java/lang/Object', []]],
                method_access=[1, 1, 9, 9, 1025],
                invocations=[[2, CONTRACT, 185, 6], [3, CALLER, 184, 7]],
                calls=[[2, 4, 6], [3, 2, 7]],
                hierarchy_coverage={'excluded_classes': 0, 'external_invocations': 0})
    data['files'].append([CONTRACT_PATH, '9' * 40, 8])
    data['methods'].append([CONTRACT, 3, 2, '6' * 64])


class Actions:
    def __init__(self):
        self.rows = {}
        self.downloads = 0

    def fixture(self, sha, run, fingerprint='b', change=None):
        data = {'schema': 1, 'commit_sha': sha, 'analyzed_sha': sha, 'tree_sha': 'e' * 40,
                'run_id': str(run), 'run_attempt': '1',
                'files': [[JAVA, sha, 15], [KOTLIN, 'c' * 40, 12], [TEST, 'd' * 40, 11]],
                'methods': [[KEY, 0, 3, fingerprint * 64], [SECOND, 0, 8, 'f' * 64],
                            [CALLER, 1, 4, '1' * 64], [CHECK, 2, 5, '2' * 64]],
                'calls': [[2, 0, 6], [3, 2, 7]]}
        if change:
            change(data)
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, 'w', zipfile.ZIP_DEFLATED) as archive:
            archive.writestr('jvm-call-index.json', json.dumps(data))
        raw = buffer.getvalue()
        repo = {'full_name': 'demo/repo'}
        workflow = {'id': run, 'head_sha': sha, 'repository': repo, 'head_repository': repo, 'status': 'completed',
                    'conclusion': 'success', 'path': '.github/workflows/pr-validation.yml', 'run_attempt': 1}
        artifact = {'id': run + 100, 'expired': False, 'name': 'jvm-call-index-' + sha, 'workflow_run': {'id': run},
                    'size_in_bytes': len(raw), 'digest': 'sha256:' + hashlib.sha256(raw).hexdigest()}
        self.rows[sha] = (artifact, workflow, raw)
        return {'repository': 'demo/repo', 'sha': sha, 'manifest': {p: {'sha': blob} for p, blob, _ in data['files']}}

    def api(self, path):
        prefix = '/repos/demo/repo/'
        assert path.startswith(prefix)
        if '/artifacts?name=' in path:
            sha = path.split('jvm-call-index-')[1].split('&')[0]
            return {'artifacts': [self.rows[sha][0]] if sha in self.rows else []}
        if '/actions/runs/' in path:
            return next(run for _, run, _ in self.rows.values() if run['id'] == int(path.rsplit('/', 1)[1]))
        if '/git/commits/' in path:
            return {'sha': path.rsplit('/', 1)[1], 'tree': {'sha': 'e' * 40}, 'parents': []}
        raise AssertionError(path)

    def download_graph_artifact(self, repo, artifact_id, maximum):
        self.downloads += 1
        return next(raw for artifact, _, raw in self.rows.values() if artifact['id'] == artifact_id)


class CompilerEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.api = Actions()
        self.head = self.api.fixture('a' * 40, 12)
        self.service = CompilerEvidence(self.api)
        self.node = {'kind': 'method', 'name': 'send', 'path': JAVA, 'line': 2, 'end_line': 4}

    def query(self, **kwargs):
        return self.service.impact('account-one', self.head, (), self.node, 3, 10, **kwargs)

    def test_normal_gateway_impact_and_diff_entry_points(self):
        graph_service = GraphService(MagicMock(), MagicMock())
        api = self.api
        files = {JAVA: 'package demo;\nclass Api {\n int send(int n) {return n;}\n}\n',
                 KOTLIN: 'package demo\nfun relay() = 42\n', TEST: 'package demo\nfun checkRelay() = relay()\n'}
        base = api.fixture('b' * 40, 11, fingerprint='9')
        snapshots = {row['sha']: dict(row, schema_version=1, branch='feature',
                                      fragments={path: extract(path, content) for path, content in files.items()})
                     for row in [self.head, base]}
        def read(path):
            if path == '/user':
                return {'id': 10}
            if path == '/repos/demo/repo':
                return {'full_name': 'demo/repo', 'permissions': {'pull': True}}
            if '/git/ref/heads/' in path:
                return {'object': {'sha': self.head['sha']}}
            if '/commits/' in path and '/git/commits/' not in path:
                return {'sha': path.rsplit('/', 1)[1]}
            return api.api(path)
        graph_service.backend.api.side_effect = read
        graph_service.backend.download_graph_artifact.side_effect = api.download_graph_artifact
        graph_service.store.load = lambda _, sha: snapshots[sha]
        graph_service.store.measure = MagicMock()
        request = {'action': 'impact', 'repository': 'demo/repo', 'branch': 'feature', 'commit_sha': self.head['sha']}
        for operation in [dict(request, symbol=KEY), dict(request, action='diff', base_sha=base['sha'])]:
            result = graph_service.execute('principal', operation)
            self.assertEqual('COMPILER_BACKED', result['compiler_impact']['status'])
            self.assertEqual([CHECK, CALLER, KEY], result['compiler_impact']['tests'][0]['chain'])

    def test_overload_and_exact_call_chain_to_kotlin_test(self):
        result = self.query()
        self.assertEqual('COMPILER_BACKED', result['status'])
        self.assertEqual(1, result['selected_methods'])
        self.assertEqual({'path': TEST, 'blob_sha': 'd' * 40, 'line': 7, 'chain': [CHECK, CALLER, KEY]}, result['tests'][0])
        self.assertEqual('NOT_RUN', result['test_execution'])
        self.assertEqual('JVM_INVOKE_INSTRUCTION', result['confidence'])
        self.assertEqual([], self.query(descriptor=SECOND)['tests'])
        self.assertEqual(1, self.api.downloads)
        self.service.impact('account-two', self.head, (), self.node, 2, 6)
        self.assertEqual(2, self.api.downloads)
        self.node['end_line'] = 10
        self.assertEqual('METHOD_MAPPING_AMBIGUOUS', self.query()['reason'])

    def test_synthetic_merge_can_serve_a_head_only_with_an_identical_git_tree(self):
        merge_sha = '8' * 40
        self.api.fixture(self.head['sha'], 12, change=lambda data: data.update(analyzed_sha=merge_sha))
        original = self.api.api
        for expected, actual_tree in [('COMPILER_BACKED', 'e' * 40), ('LEXICAL_FALLBACK', '7' * 40)]:
            with self.subTest(expected=expected):
                def git(path):
                    if path.endswith('git/commits/' + merge_sha):
                        return {'sha': merge_sha, 'tree': {'sha': 'e' * 40}, 'parents': [{'sha': self.head['sha']}]}
                    if path.endswith('git/commits/' + self.head['sha']):
                        return {'sha': self.head['sha'], 'tree': {'sha': actual_tree}}
                    return original(path)
                self.api.api = git
                self.service = CompilerEvidence(self.api)
                self.assertEqual(expected, self.query()['status'])

    def test_diff_detects_changed_body_with_same_source_signature(self):
        base = self.api.fixture('b' * 40, 11, fingerprint='5')
        result = self.query(previous=base)
        self.assertEqual(base['sha'], result['base_sha'])
        self.assertEqual(1, result['modified_method_count'])
        self.assertEqual(KEY, result['methods'][0]['symbol'])
        self.assertEqual([CHECK, CALLER, KEY], result['tests'][0]['chain'])
        same = self.api.fixture('c' * 40, 13)
        self.assertEqual('NO_CHANGED_HEAD_METHODS', self.query(previous=same)['status'])

    def test_changed_test_still_reports_its_call_to_changed_production_code(self):
        def changed_test(data):
            data['methods'][3][3] = '3' * 64
        base = self.api.fixture('b' * 40, 11, fingerprint='5', change=changed_test)
        result = self.query(previous=base)
        self.assertEqual(2, result['modified_method_count'])
        self.assertEqual([CHECK, CALLER, KEY], result['tests'][0]['chain'])

    def test_diff_traces_removed_methods_to_separate_base_tests(self):
        def removed_method(data):
            data['methods'].append(['demo/Api.removed()V', 0, 11, '8' * 64])
            data['calls'].append([3, 4, 9])
        base = self.api.fixture('b' * 40, 11, change=removed_method)
        result = self.query(previous=base)
        self.assertEqual('NO_CHANGED_HEAD_METHODS', result['status'])
        self.assertEqual(1, result['removed_method_count'])
        self.assertEqual(base['sha'], result['base_sha'])
        self.assertEqual([CHECK, 'demo/Api.removed()V'], result['base_tests'][0]['chain'])

    def test_compact_workflow_artifact_preserves_removed_method_impact_and_provenance_gates(self):
        def base_hierarchy(data):
            with_hierarchy(data)
            data['methods'].append(['demo/Api.removed()V', 0, 11, '8' * 64])
            data['method_access'].append(1)
            data['calls'].append([3, 5, 9])
            data['invocations'].append([3, 'demo/Api.removed()V', 182, 9])
        self.head = self.api.fixture('a' * 40, 12, change=with_hierarchy)
        base = self.api.fixture('b' * 40, 11, change=base_hierarchy)
        original = self.query(previous=base)
        def compact(data, prepare):
            prepare(data)
            data.update(encode_index(data))
        self.head = self.api.fixture('a' * 40, 12, change=lambda data: compact(data, with_hierarchy))
        base = self.api.fixture('b' * 40, 11, change=lambda data: compact(data, base_hierarchy))
        self.service = CompilerEvidence(self.api)
        actual = self.query(previous=base)
        self.assertEqual(3, actual['index_schema'])
        for key in ('status', 'removed_method_count', 'base_tests', 'base_callers', 'source_sha',
                    'analyzed_sha', 'tree_sha', 'run_id', 'run_attempt', 'base_sha',
                    'base_analyzed_sha', 'base_tree_sha', 'base_run_id', 'base_run_attempt'):
            self.assertEqual(original[key], actual[key])
        self.api.rows[self.head['sha']][1]['run_attempt'] = 2
        self.assertEqual('LEXICAL_FALLBACK', self.query()['status'])

    def test_rejects_wrong_attempt_fork_digest_blob_tree_and_absent_artifact(self):
        for field in ('attempt', 'fork', 'digest', 'blob', 'tree', 'missing', 'foreign_run', 'bad_call'):
            with self.subTest(field=field):
                self.setUp()
                artifact, workflow, _ = self.api.rows[self.head['sha']]
                if field == 'attempt':
                    workflow['run_attempt'] = 2
                elif field == 'fork':
                    workflow['head_repository'] = {'full_name': 'other/repo'}
                elif field == 'digest':
                    artifact['digest'] = 'sha256:' + '0' * 64
                elif field == 'blob':
                    self.head['manifest'][JAVA]['sha'] = '0' * 40
                elif field == 'tree':
                    self.api.fixture(self.head['sha'], 12, change=lambda data: data.update(tree_sha='2' * 40))
                elif field == 'foreign_run':
                    workflow['head_sha'] = '9' * 40
                elif field == 'bad_call':
                    self.api.fixture(self.head['sha'], 12, change=lambda data: data['calls'].append([2, True, 0]))
                elif field == 'missing':
                    self.api.rows.clear()
                self.assertEqual('LEXICAL_FALLBACK', self.query()['status'])

    def test_cache_is_bound_to_the_actual_manifest_even_at_the_same_commit(self):
        complete = self.query()
        self.assertTrue(complete['source_coverage']['all_artifact_methods_visible'])
        self.head['manifest'].pop(TEST)
        self.head['tree_frontier'] = [['src/test', 'b' * 40, 0]]
        partial = self.query()
        self.assertEqual([], partial['tests'])
        self.assertFalse(partial['source_coverage']['manifest_complete'])
        self.assertEqual(3, partial['source_coverage']['visible_methods'])
        self.assertEqual(2, self.api.downloads)
        self.head['manifest'][TEST] = {'sha': 'd' * 40}
        self.head['tree_frontier'] = []
        self.assertEqual(complete['tests'], self.query()['tests'])
        self.assertEqual(2, self.api.downloads)
        self.head['manifest'][JAVA] = {'sha': 'f' * 40}
        self.assertEqual('INDEX_SOURCE_BLOB_MISMATCH', self.query()['reason'])

    def test_partial_manifest_does_not_invent_method_additions_or_removals(self):
        base = self.api.fixture('b' * 40, 11)
        base['manifest'].pop(TEST)
        result = self.query(previous=base)
        self.assertEqual('NO_CHANGED_VISIBLE_HEAD_METHODS', result['status'])
        self.assertEqual(0, result['added_method_count'])
        self.assertEqual(0, result['removed_method_count'])
        self.assertEqual(1, result['uncompared_method_count'])
        self.assertFalse(result['comparison_coverage_complete'])
        base['manifest'][TEST] = {'sha': 'd' * 40}
        self.head['manifest'].pop(TEST)
        result = self.query(previous=base)
        self.assertEqual('NO_CHANGED_VISIBLE_HEAD_METHODS', result['status'])
        self.assertEqual(0, result['removed_method_count'])
        self.assertEqual(1, result['uncompared_method_count'])

    def test_duplicate_source_or_method_identity_is_rejected_even_when_hidden(self):
        for change in (
            lambda data: data['files'].append(list(data['files'][2])),
            lambda data: data['methods'].append(list(data['methods'][3])),
        ):
            with self.subTest(change=change):
                snapshot = self.api.fixture('a' * 40, 12, change=change)
                snapshot['manifest'].pop(TEST)
                result = CompilerEvidence(self.api).impact('scope', snapshot, (), self.node, 3, 10)
                self.assertEqual('LEXICAL_FALLBACK', result['status'])

    def test_impact_bounds_all_seeds_and_discloses_omitted_method_rows(self):
        from unittest.mock import patch
        with patch('v14.code_graph.jvm_impact.MAX_IMPACT_SEEDS', 1):
            result = self.service.impact('account-one', self.head, [JAVA, KOTLIN, TEST], None, 3, 10)
        self.assertEqual(4, result['selected_methods'])
        self.assertEqual(3, result['omitted_seed_methods'])
        self.assertEqual(1, result['visited_methods'])
        self.assertTrue(result['truncated'])
        self.assertEqual('NOT_RUN', result['test_execution'])

    def test_bounded_result_retains_compiler_confidence(self):
        result = self.query()
        result['tests'] *= 50
        compact = bounded({'compiler_impact': result, 'paths': list(range(1000))}, 2048)
        self.assertEqual('COMPILER_BACKED', compact['compiler_impact']['status'])
        self.assertEqual(result['confidence'], compact['compiler_impact']['confidence'])


class CompilerHierarchyEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.api = Actions()
        self.head = self.api.fixture('a' * 40, 12, change=with_hierarchy)
        self.service = CompilerEvidence(self.api)

    def impact(self, **kwargs):
        return self.service.impact('account-one', self.head, (), None, 4, 30, descriptor=KEY, **kwargs)

    def hierarchy(self, **kwargs):
        return self.service.hierarchy('account-one', self.head, (), None, 3, 30, **kwargs)

    def graph(self):
        service = GraphService(MagicMock(), MagicMock())
        sources = {JAVA: 'package demo;\nclass Api implements Contract {\n void send(int n) {}\n}\n',
                   KOTLIN: 'package demo\nfun run() = 42\n', TEST: 'package demo\nfun check() = run()\n',
                   CONTRACT_PATH: 'package demo;\ninterface Contract { void send(int value); }\n'}
        snapshot = dict(self.head, schema_version=1, branch='feature',
                        fragments={path: extract(path, content) for path, content in sources.items()})
        def read(path):
            if path == '/user':
                return {'id': 10}
            if path == '/repos/demo/repo':
                return {'full_name': 'demo/repo', 'permissions': {'pull': True}}
            if '/git/ref/heads/' in path:
                return {'object': {'sha': self.head['sha']}}
            if '/commits/' in path and '/git/commits/' not in path:
                return {'sha': path.rsplit('/', 1)[1]}
            return self.api.api(path)
        service.backend.api.side_effect = read
        service.backend.download_graph_artifact.side_effect = self.api.download_graph_artifact
        service.store.load = lambda _, sha: snapshot if sha == snapshot['sha'] else None
        service.store.measure = MagicMock()
        return service

    def test_override_impact_and_hierarchy_retain_exact_artifact_provenance(self):
        result = self.impact()
        self.assertEqual('COMPILER_BACKED', result['status'])
        self.assertEqual('JVM_POSSIBLE_DISPATCH', result['confidence'])
        self.assertEqual([CHECK, CALLER, KEY], result['tests'][0]['chain'])
        self.assertEqual('JVM_POSSIBLE_DISPATCH', result['tests'][0]['relationships'][-1]['confidence'])
        hierarchy = self.hierarchy(descriptor=KEY)
        self.assertEqual('UNOBSERVED', hierarchy['runtime_receiver'])
        self.assertEqual((KEY, CONTRACT), (hierarchy['method_relations'][0]['method']['symbol'],
                                           hierarchy['method_relations'][0]['declaration']['symbol']))
        for receipt in (result, hierarchy, self.hierarchy(descriptor='demo/Api')):
            self.assertEqual(self.api.rows[self.head['sha']][0]['digest'][7:], receipt['artifact_sha256'])
            self.assertEqual((self.head['sha'], 'e' * 40, 12, 1, 2),
                             (receipt['analyzed_sha'], receipt['tree_sha'], receipt['run_id'], receipt['run_attempt'], receipt['index_schema']))
        self.assertEqual(1, self.api.downloads)

    def test_gateway_hierarchy_pages_do_not_drop_rows_to_fit_compiler_projection(self):
        graph = self.graph()
        request = {'action': 'hierarchy', 'repository': 'demo/repo', 'branch': 'feature', 'commit_sha': self.head['sha'],
                   'limit': 3, 'budget_bytes': 8000}
        ids, cursor, total = [], None, None
        for _ in range(20):
            result = graph.execute('principal', dict(request, **({'result_cursor': cursor} if cursor else {})))
            self.assertLessEqual(len(json.dumps(result, separators=(',', ':')).encode()), request['budget_bytes'])
            self.assertEqual('COMPILER_BACKED', result['compiler_hierarchy']['status'])
            self.assertEqual('UNOBSERVED', result['compiler_hierarchy']['runtime_receiver'])
            self.assertEqual(len(ids), result['page_offset'])
            self.assertEqual(len(result['records']), result['returned_records'])
            ids.extend(row['id'] for row in result['records'])
            total, cursor = result['total_records'], result['next_cursor']
            if not result['has_more']:
                break
        self.assertIsNone(cursor)
        self.assertEqual(total, len(ids))
        self.assertEqual(len(ids), len(set(ids)))
        targeted = graph.execute('principal', dict(request, symbol=KEY))
        self.assertTrue(targeted['compiler_hierarchy']['method_relations'])

    def test_partial_visibility_cannot_bridge_a_hidden_interface_or_expose_its_descriptor(self):
        self.head['manifest'].pop(CONTRACT_PATH)
        self.head['session_subset'] = True
        result = self.impact()
        self.assertEqual([], result['tests'])
        self.assertFalse(result['hierarchy_coverage']['all_artifact_classes_visible'])
        self.assertIn('HIERARCHY_SOURCE_UNAVAILABLE', result['hierarchy_coverage']['incomplete_reasons'])
        hierarchy = self.hierarchy(descriptor='demo/Api')
        self.assertEqual([], hierarchy['method_relations'])
        self.assertNotIn(CONTRACT, json.dumps([result, hierarchy]))

    def test_bad_hierarchy_records_cycles_and_invocation_shapes_fail_closed(self):
        corruptions = (
            lambda data: data['classes'].append(list(data['classes'][0])),
            lambda data: data['classes'][0].__setitem__(3, 'demo/Client'),
            lambda data: data['method_access'].__setitem__(0, True),
            lambda data: data['method_access'].pop(),
            lambda data: data['invocations'][0].__setitem__(2, True),
            lambda data: data['invocations'][0].__setitem__(1, 'demo/Contract.send(Q)V'),
            lambda data: data['classes'][0].__setitem__(4, ['demo/Client']),
        )
        for corrupt in corruptions:
            with self.subTest(corrupt=corrupt):
                def change(data):
                    with_hierarchy(data)
                    # A client/base cycle is rejected before any traversal.
                    data['classes'][1][3] = 'demo/Api'
                    corrupt(data)
                self.head = self.api.fixture('a' * 40, 12, change=change)
                self.service = CompilerEvidence(self.api)
                result = self.impact()
                self.assertEqual('LEXICAL_FALLBACK', result['status'])
                self.assertEqual('INVALID_INDEX_HIERARCHY', result['reason'])

    def test_hierarchy_change_finds_prior_callers_even_without_changed_method_bytecode(self):
        base = self.api.fixture('b' * 40, 11, change=with_hierarchy)
        def detach(data):
            with_hierarchy(data)
            data['classes'][0][4] = []
        self.head = self.api.fixture('a' * 40, 12, change=detach)
        result = self.impact(previous=base)
        self.assertEqual('AVAILABLE', result['hierarchy_comparison'])
        self.assertEqual(2, result['hierarchy_changed_method_count'])
        self.assertEqual([], result['tests'])
        self.assertEqual([CHECK, CALLER, KEY], result['base_tests'][0]['chain'])
        self.assertEqual(base['sha'], result['base_sha'])

    def test_hierarchy_search_limits_remain_explicit_in_an_empty_result(self):
        with patch('v14.code_graph.jvm_hierarchy.MAX_QUERY_STEPS', 2):
            result = self.impact()
        self.assertEqual('COMPILER_BACKED', result['status'])
        self.assertEqual([], result['tests'])
        self.assertTrue(result['truncated'])
        self.assertEqual(2, result['hierarchy_coverage']['searched_steps'])
        self.assertIn('HIERARCHY_SEARCH_LIMIT', result['hierarchy_coverage']['incomplete_reasons'])
        for name, reason in (('MAX_RECEIVERS', 'DISPATCH_RECEIVER_LIMIT'), ('MAX_TARGETS', 'DISPATCH_TARGET_LIMIT')):
            with self.subTest(name=name), patch('v14.code_graph.jvm_hierarchy.' + name, 1):
                result = self.impact()
            self.assertEqual([], result['tests'])
            self.assertTrue(result['truncated'])
            self.assertIn(reason, result['hierarchy_coverage']['incomplete_reasons'])

    def test_bounded_hierarchy_keeps_confidence_and_source_receipt(self):
        result = self.hierarchy()
        result['type_relations'] *= 100
        compact = bounded({'compiler_hierarchy': result, 'paths': list(range(1000))}, 2048)
        self.assertEqual('JVM_CLASS_HIERARCHY', compact['compiler_hierarchy']['confidence'])
        self.assertEqual(result['artifact_sha256'], compact['compiler_hierarchy']['artifact_sha256'])
        self.assertEqual(self.head['sha'], compact['compiler_hierarchy']['source_sha'])
        self.assertEqual('UNOBSERVED', compact['compiler_hierarchy']['runtime_receiver'])
        response = self.graph().execute('principal', {'action': 'hierarchy', 'repository': 'demo/repo', 'branch': 'feature',
            'commit_sha': self.head['sha'], 'symbol': KEY, 'budget_bytes': 2048})
        self.assertLessEqual(len(json.dumps(response, separators=(',', ':')).encode()), 2048)
        self.assertEqual(result['artifact_sha256'], response['compiler_hierarchy']['artifact_sha256'])
        self.assertEqual('UNOBSERVED', response['compiler_hierarchy']['runtime_receiver'])

    def test_compiler_download_cannot_publish_after_account_or_principal_changes(self):
        for mode in ('account', 'principal'):
            with self.subTest(mode=mode):
                graph, changed = self.graph(), [False]
                original_read = graph.backend.api.side_effect
                graph.backend.api.side_effect = lambda path: {'id': 99} if mode == 'account' and changed[0] and path == '/user' else original_read(path)
                def download(*args):
                    changed[0] = True
                    if mode == 'principal':
                        graph.authorized = lambda principal: False
                    return self.api.download_graph_artifact(*args)
                graph.backend.download_graph_artifact.side_effect = download
                with self.assertRaises(PermissionError):
                    graph.execute('principal', {'action': 'hierarchy', 'repository': 'demo/repo', 'branch': 'feature',
                                               'commit_sha': self.head['sha'], 'symbol': KEY})

    def test_schema_one_keeps_existing_impact_and_reports_missing_hierarchy(self):
        self.head = self.api.fixture('a' * 40, 12)
        self.assertEqual('COMPILER_BACKED', self.impact()['status'])
        result = self.hierarchy(descriptor=KEY)
        self.assertEqual('LEXICAL_FALLBACK', result['status'])
        self.assertEqual('HIERARCHY_METADATA_UNAVAILABLE', result['reason'])
        self.assertEqual(1, result['index_schema'])
        self.assertEqual(self.api.rows[self.head['sha']][0]['digest'][7:], result['artifact_sha256'])

    def test_hierarchy_rechecks_workflow_attempt_digest_and_source_blobs(self):
        for field in ('attempt', 'digest', 'blob'):
            with self.subTest(field=field):
                self.setUp()
                self.assertEqual('COMPILER_BACKED', self.hierarchy()['status'])
                artifact, run, _ = self.api.rows[self.head['sha']]
                if field == 'attempt':
                    run['run_attempt'] += 1
                elif field == 'digest':
                    artifact['digest'] = 'sha256:' + '0' * 64
                else:
                    self.head['manifest'][CONTRACT_PATH]['sha'] = '0' * 40
                self.assertEqual('LEXICAL_FALLBACK', self.hierarchy()['status'])
