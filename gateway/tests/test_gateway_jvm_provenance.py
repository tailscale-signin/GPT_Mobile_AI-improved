"""Production compiler artifact ingestion, build origin and runtime source boundaries."""
from pathlib import Path
import hashlib
import json
import sys
import unittest
from unittest.mock import MagicMock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.jvm_impact import CompilerEvidence
from v14.code_graph.service import GraphService
from v14.code_graph.extract import extract
from test_gateway_jvm_impact import Actions, JAVA, KOTLIN, TEST, KEY, SECOND

GENERATED = 'app/build/generated/ksp/debug/java/demo/Generated.java'
BUILD = 'app/build.gradle.kts'
ORIGIN = 'src/main/schema.json'
GENERATED_KEY = 'demo/Generated.call()V'


def provenance(data):
    data['files'].append([GENERATED, '8' * 40, 12])
    data['methods'].append([GENERATED_KEY, 3, 4, '7' * 64])
    data['method_lines'] = [[3, 4, 6], [8, 10], [4, 6], [5, 7], [4, 5, 6]]
    data['generated_origins'] = [{'file': 3, 'task_index': 0}]
    data['generation_tasks'] = [{'task': ':app:kspDebugKotlin',
        'task_type': 'demo.Generator', 'inputs': [[BUILD, '5' * 40], [ORIGIN, '6' * 40]],
        'input_coverage': 'TRACKED_TASK_INPUTS_AND_BUILD_DEFINITIONS'}]
    data['runtime_coverage'] = {'kind': 'JACOCO_EXECUTED_LINES', 'report_sha256': '4' * 64,
        'session_count': 1, 'unmapped_source_files': 0, 'lines': [[0, 4, 3, 0], [3, 5, 5, 1]],
        'source_sha': data['commit_sha'],
        **{key: data[key] for key in ('analyzed_sha', 'tree_sha', 'run_id', 'run_attempt')}}
    data['compiled_class_files'] = {'app/build/classes/demo/Api.class': '1' * 64}
    data['runtime_coverage']['compiled_classes_sha256'] = hashlib.sha256(json.dumps(
        data['compiled_class_files'], sort_keys=True, separators=(',', ':')).encode()).hexdigest()


class GeneratedRuntimeEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.api = Actions()
        self.head = self.api.fixture('a' * 40, 12, change=provenance)
        self.head['manifest'].pop(GENERATED)
        self.head['manifest'].update({BUILD: {'sha': '5' * 40}, ORIGIN: {'sha': '6' * 40}})
        self.service = CompilerEvidence(self.api)

    def generated(self):
        return self.service.impact('scope', self.head, (), None, 1, 10, descriptor=GENERATED_KEY)

    def test_generated_method_has_build_task_and_committed_input_provenance(self):
        result = self.generated()
        self.assertEqual('COMPILER_BACKED', result['status'])
        method = result['methods'][0]
        self.assertEqual(GENERATED, method['path'])
        self.assertEqual('8' * 40, method['blob_sha'])
        self.assertEqual(':app:kspDebugKotlin', method['generated_origin']['task'])
        self.assertEqual([[BUILD, '5' * 40], [ORIGIN, '6' * 40]], method['generated_origin']['inputs'])
        measured = result['runtime_coverage']
        self.assertEqual('OBSERVED_SOURCE_LINES', measured['status'])
        self.assertEqual([GENERATED_KEY], measured['lines'][0]['compiler_methods'])
        self.assertEqual(5, measured['lines'][0]['line'])
        self.assertEqual(5, measured['lines'][0]['executed_instructions'])
        self.assertEqual('UNOBSERVED', measured['runtime_receiver'])

    def test_changed_build_or_schema_input_invalidates_same_commit_cached_evidence(self):
        self.assertEqual('COMPILER_BACKED', self.generated()['status'])
        for path in (BUILD, ORIGIN):
            with self.subTest(path=path):
                previous = self.head['manifest'][path]['sha']
                self.head['manifest'][path]['sha'] = '0' * 40
                result = self.generated()
                self.assertEqual('LEXICAL_FALLBACK', result['status'])
                self.assertEqual('GENERATOR_INPUT_BLOB_MISMATCH', result['reason'])
                self.head['manifest'][path]['sha'] = previous
        self.assertEqual(3, self.api.downloads)

    def test_partial_manifest_withholds_generated_outputs_and_their_runtime_lines(self):
        self.head['manifest'].pop(ORIGIN)
        result = self.generated()
        self.assertEqual('JVM_DESCRIPTOR_NOT_FOUND', result['reason'])
        index, _ = self.service.load('scope', self.head)
        measured = index.runtime([], 30)
        self.assertEqual([JAVA], [row['path'] for row in measured['lines']])
        self.assertNotIn(GENERATED_KEY, str(measured))
        self.assertEqual(0, index.coverage['visible_generated_source_files'])

    def test_diagnose_maps_overload_by_exact_compiler_line_table(self):
        log = 'Exception\n\tat app//demo.Api.send(Api.java:4)\n\tat demo.Api.send(Api.java:10)\n\tat demo.Api.send(Api.java:9)'
        result = self.service.diagnose('scope', self.head, log, 10)
        self.assertEqual(KEY, result['frames'][0]['methods'][0]['symbol'])
        self.assertEqual(SECOND, result['frames'][1]['methods'][0]['symbol'])
        self.assertEqual('UNMAPPED', result['frames'][2]['status'])
        self.assertEqual('CALLER_SUPPLIED_UNVERIFIED', result['input_observation'])
        self.assertFalse(result['root_cause_proven'])
        self.assertEqual('a' * 40, result['source_sha'])
        self.assertEqual(12, result['run_id'])

    def test_runtime_observations_reject_other_revision_attempt_duplicate_or_invalid_lines(self):
        mutations = [lambda d: d['runtime_coverage'].update(source_sha='b' * 40),
                     lambda d: d['runtime_coverage'].update(run_attempt='2'),
                     lambda d: d['compiled_class_files'].update({'app/build/classes/demo/Api.class': '0' * 64}),
                     lambda d: d['runtime_coverage']['lines'].append([0, 4, 3, 0]),
                     lambda d: d['runtime_coverage']['lines'].append([0, 16, 3, 0]),
                     lambda d: d['runtime_coverage']['lines'].append([0, 3, -1, 0]),
                     lambda d: d['method_lines'][0].append(0)]
        for mutate in mutations:
            with self.subTest(mutate=mutate):
                def change(data):
                    provenance(data)
                    mutate(data)
                self.api.fixture('a' * 40, 12, change=change)
                self.service = CompilerEvidence(self.api)
                self.assertEqual('LEXICAL_FALLBACK', self.generated()['status'])

    def test_generated_input_paths_are_validated_even_when_hidden(self):
        def change(data):
            provenance(data)
            data['generation_tasks'][0]['inputs'][0][0] = '../private.java'
        self.api.fixture('a' * 40, 12, change=change)
        self.assertEqual('INVALID_GENERATOR_INPUT', self.generated()['reason'])

    def test_legacy_compiler_artifact_cannot_invent_observed_execution(self):
        self.api.fixture('a' * 40, 12)
        index, _ = self.service.load('scope', self.head)
        self.assertEqual('NOT_OBSERVED', index.runtime([], 10)['status'])
        self.assertEqual('UNMAPPED', index.diagnose('at demo.Api.send(Api.java:3)', 10)['frames'][0]['status'])

    def test_normal_diagnostic_entrypoint_exposes_receipts_and_rechecks_authorization(self):
        service = GraphService(MagicMock(), MagicMock())
        files = {JAVA: 'package demo;\nclass Api {\n int send(int n) {return n;}\n}\n',
                 KOTLIN: 'package demo\nfun relay() = 42\n', TEST: 'package demo\nfun checkRelay() = relay()\n'}
        snapshot = dict(self.head, schema_version=1, branch='feature',
                        fragments={path: extract(path, text) for path, text in files.items()})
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
        service.store.load = lambda _, sha: snapshot
        service.store.notes = lambda *args, **kwargs: []
        service.store.measure = MagicMock()
        request = {'action': 'diagnose', 'repository': 'demo/repo', 'branch': 'feature',
                   'commit_sha': self.head['sha'], 'log': 'at demo.Generated.call(Generated.java:5)'}
        result = service.execute('principal', request)['compiler_runtime']
        self.assertEqual(':app:kspDebugKotlin', result['frames'][0]['methods'][0]['generated_origin']['task'])
        self.assertEqual('4' * 64, result['runtime_coverage']['report_sha256'])
        service.authorized = MagicMock(side_effect=[True, False])
        with self.assertRaisesRegex(PermissionError, 'access changed'):
            service.execute('principal', request)


if __name__ == '__main__':
    unittest.main()
