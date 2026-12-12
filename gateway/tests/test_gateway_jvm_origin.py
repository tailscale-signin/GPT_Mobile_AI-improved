"""Compiler archive, owner-visible graph and exact-attempt CI stack mapping."""
import hashlib
import json
import unittest
from unittest.mock import MagicMock

import requests

from test_gateway_jvm_impact import Actions, with_hierarchy, CALLER, KEY, SECOND, KOTLIN
from v14.code_graph.service import GraphService, validate
from v14.code_graph.extract import extract


class OriginTests(unittest.TestCase):
    def setUp(self):
        self.api = Actions()
        def synthetic(data):
            with_hierarchy(data)
            data['method_access'][2] |= 0x1000
            data['method_lines'] = [[3, 4, 6], [8, 10], [4, 6], [5, 7], [2]]
        self.synthetic = synthetic
        self.head = 'a' * 40
        snapshot = self.api.fixture(self.head, 12, change=synthetic)
        self.graph = GraphService(MagicMock(), MagicMock())
        self.snapshot = dict(snapshot, schema_version=1, branch='feature',
                             fragments={KOTLIN: extract(KOTLIN, 'package demo\nfun run() = 42\n')})
        self.graph.store.load = lambda _, sha: self.snapshot
        self.graph.store.measure = MagicMock()
        self.graph.backend.download_graph_artifact.side_effect = self.api.download_graph_artifact
        self.job = dict(id=123, run_id=80, run_attempt=2, head_sha=self.head, status='completed')
        self.graph.backend.paged.return_value = [self.job]
        repo = {'full_name': 'demo/repo'}
        self.run = dict(id=80, run_attempt=2, head_sha=self.head, status='completed', repository=repo, head_repository=repo)
        self.logs = 0
        self.excerpt = 'confidential output\n2026-12-07T21:58:10.0953472Z     at demo.Client.run(Client.kt:6)\n'
        def read(path, text=False):
            if path == '/user':
                return {'id': 10}
            if path == '/repos/demo/repo':
                return dict(repo, permissions={'pull': True})
            if '/git/ref/heads/' in path:
                return {'object': {'sha': self.head}}
            if '/commits/' in path and '/git/commits/' not in path:
                return {'sha': self.head}
            if path.endswith('/actions/runs/80/attempts/2'):
                return self.run
            if path.endswith('/actions/jobs/123/logs') and text:
                self.logs += 1
                return self.excerpt
            return self.api.api(path)
        self.graph.backend.api.side_effect = read
        self.request = dict(repository='demo/repo', branch='feature', commit_sha=self.head, symbol=CALLER)

    def query(self, **values):
        request = dict(self.request, action='runtime_origin', run_id=80, run_attempt=2, job_id=123)
        return self.graph.execute('principal', dict(request, **values))

    def generated(self, inputs=None):
        path = 'app/build/generated/ksp/debug/java/demo/Generated.java'
        key = 'demo/Generated.call()V'
        inputs = inputs or [['app/build.gradle.kts', '5' * 40], ['schema/model.json', '6' * 40]]
        def compiled(data):
            self.synthetic(data)
            file = len(data['files'])
            data['files'].append([path, '8' * 40, 12])
            data['methods'].append([key, file, 4, '7' * 64])
            data['method_lines'].append([4, 5, 6])
            data['classes'].append(['demo/Generated', file, 33, 'java/lang/Object', []])
            data['method_access'].append(9)
            data['generated_origins'] = [{'file': file, 'task_index': 0}]
            data['generation_tasks'] = [{'task': ':app:kspDebugKotlin', 'task_type': 'demo.Generator',
                'inputs': inputs, 'input_coverage': 'TRACKED_TASK_INPUTS_AND_BUILD_DEFINITIONS'}]
            data['compiled_class_files'] = {'app/build/classes/demo/Generated.class': '1' * 64}
            data['runtime_coverage'] = {'kind': 'JACOCO_EXECUTED_LINES', 'report_sha256': '4' * 64,
                'compiled_classes_sha256': hashlib.sha256(json.dumps(data['compiled_class_files'],
                    sort_keys=True, separators=(',', ':')).encode()).hexdigest(),
                'session_count': 1, 'unmapped_source_files': 0, 'lines': [[file, 5, 5, 1]],
                'source_sha': data['commit_sha'],
                **{field: data[field] for field in ('analyzed_sha', 'tree_sha', 'run_id', 'run_attempt')}}
        self.snapshot['manifest'] = self.api.fixture(self.head, 12, change=compiled)['manifest']
        self.snapshot['manifest'].pop(path)
        self.snapshot['manifest'].update({name: {'sha': digest} for name, digest in inputs})
        self.excerpt = 'at demo.Generated.call(Generated.java:5)'
        return key

    def test_generated_method_preserves_workflow_attempt_source_blob_and_bytecode(self):
        result = self.graph.execute('principal', dict(self.request, action='build_origin'))
        self.assertEqual('COMPILER_MAPPED', result['status'])
        self.assertEqual(['SYNTHETIC_METHOD'], result['generation_markers'])
        self.assertEqual('1' * 64, result['bytecode_sha256'])
        self.assertEqual('c' * 40, result['declaration']['blob_sha'])
        self.assertEqual((12, 1, self.head), tuple(result['build'][k] for k in ('run_id', 'run_attempt', 'source_sha')))
        self.assertEqual(0, self.logs)

    def test_stack_requires_unique_compiled_owner_and_does_not_export_the_log(self):
        result = self.query()
        self.assertEqual('OBSERVED_CI_FRAME', result['status'])
        self.assertEqual([6], result['observed_lines'])
        self.assertEqual(4, result['declaration']['line'])
        self.assertEqual(KOTLIN, result['declaration']['path'])
        self.assertFalse(result['execution_verified'])
        self.assertEqual('CI_JOB_LOG_UNVERIFIED', result['input_observation'])
        self.assertEqual('NOT_OBSERVED', result['runtime_coverage']['status'])
        self.assertNotIn('confidential', str(result))
        self.assertEqual(1, self.logs)

    def test_runtime_line_must_belong_to_the_actual_method_not_merely_the_source_file(self):
        self.excerpt = 'at demo.Client.run(Client.kt:9)'
        self.assertEqual('NO_MATCHING_FRAME_IN_EXCERPT', self.query()['reason'])
        self.excerpt = 'at app//demo.Client.run(Client.kt:6)'
        self.assertEqual([6], self.query()['observed_lines'])

    def test_compiler_lines_disambiguate_overloads_without_guessing_a_shared_line(self):
        self.excerpt = 'at demo.Api.send(Api.java:4)'
        self.assertEqual([4], self.query(symbol=KEY)['observed_lines'])
        self.assertEqual('NO_MATCHING_FRAME_IN_EXCERPT', self.query(symbol=SECOND)['reason'])
        def overlapping(data):
            self.synthetic(data)
            data['method_lines'][1].insert(0, 4)
        self.api.fixture(self.head, 12, change=overlapping)
        self.assertEqual('AMBIGUOUS_OVERLOAD', self.query(symbol=KEY)['reason'])

    def test_build_mapping_survives_absent_debug_positions_but_runtime_mapping_does_not(self):
        def no_position(data):
            self.synthetic(data)
            data['methods'][2][2] = 0
            data['method_lines'][2] = []
        self.api.fixture(self.head, 12, change=no_position)
        result = self.graph.execute('principal', dict(self.request, action='build_origin'))
        self.assertEqual('COMPILER_MAPPED', result['status'])
        self.assertEqual('UNAVAILABLE', result['source_position'])
        self.assertEqual('NO_COMPILER_LINE_TABLE', self.query()['reason'])
        self.api.fixture(self.head, 12, change=with_hierarchy)
        self.assertEqual('NO_COMPILER_LINE_TABLE', self.query()['reason'])
        self.assertEqual(0, self.logs)

    def test_generated_origin_preserves_actual_task_inputs_and_a_separate_workflow_execution_receipt(self):
        key = self.generated()
        result = self.query(symbol=key)
        self.assertEqual(':app:kspDebugKotlin', result['declaration']['generated_origin']['task'])
        self.assertEqual(2, result['declaration']['generated_origin']['input_count'])
        self.assertEqual('8' * 40, result['declaration']['blob_sha'])
        self.assertEqual([5], result['observed_lines'])
        measured = result['runtime_coverage']
        self.assertEqual('OBSERVED_SOURCE_LINES', measured['status'])
        self.assertEqual([key], measured['lines'][0]['compiler_methods'])
        self.assertEqual('4' * 64, measured['report_sha256'])
        self.assertEqual((12, 1), tuple(result['build'][field] for field in ('run_id', 'run_attempt')))
        self.assertEqual((80, 2), tuple(result['observation'][field] for field in ('run_id', 'run_attempt')))
        self.assertFalse(result['execution_verified'])
        self.assertEqual('UNOBSERVED', result['runtime_receiver'])

    def test_generated_origins_require_all_current_inputs_even_after_a_cached_read(self):
        key = self.generated()
        self.assertEqual('OBSERVED_CI_FRAME', self.query(symbol=key)['status'])
        self.snapshot['manifest'].pop('schema/model.json')
        self.assertEqual('NO_VISIBLE_COMPILED_DESCRIPTOR', self.query(symbol=key)['reason'])
        self.snapshot['manifest']['schema/model.json'] = {'sha': '0' * 40}
        self.assertEqual('GENERATOR_INPUT_BLOB_MISMATCH', self.query(symbol=key)['reason'])
        self.assertEqual(1, self.logs)

    def test_output_budget_never_splits_build_log_or_source_identity(self):
        key = self.generated([[f'schema/{"a" * 650}/{number}.json', '6' * 40] for number in range(10)])
        complete = self.query(symbol=key)
        result = self.query(symbol=key, budget_bytes=2048)
        self.assertTrue(result['truncated'])
        self.assertEqual(complete['build'], result['build'])
        self.assertEqual(complete['observation'], result['observation'])
        self.assertFalse(result['execution_verified'])
        self.assertEqual('CI_JOB_LOG_UNVERIFIED', result['input_observation'])
        self.assertLessEqual(len(json.dumps(result, separators=(',', ':')).encode()), 2048)
        if result['status'] == 'OBSERVED_CI_FRAME':
            for field in ('symbol', 'path', 'blob_sha', 'line'):
                self.assertEqual(complete['declaration'][field], result['declaration'][field])
            self.assertTrue(result['declaration']['generated_origin']['truncated'])
        else:
            self.assertEqual('RESULT_EXCEEDS_BUDGET', result['status'])

    def test_inaccessible_or_malformed_evidence_cannot_become_a_source_mapping(self):
        original = self.graph.backend.api.side_effect
        def unavailable(path, text=False):
            if path.endswith('/logs'):
                raise requests.Timeout('private transport detail')
            return original(path, text=text)
        self.graph.backend.api.side_effect = unavailable
        result = self.query()
        self.assertEqual('COMPILER_EVIDENCE_UNAVAILABLE', result['reason'])
        self.assertNotIn('private', str(result))
        self.graph.backend.api.side_effect = original
        self.api.fixture(self.head, 12, change=lambda data: data.update(generation_tasks=[None]))
        self.assertEqual('UNAVAILABLE', self.query()['status'])

    def test_origin_rechecks_authorization_after_the_compiler_and_log_reads(self):
        self.graph.authorized = MagicMock(side_effect=[True, False])
        with self.assertRaisesRegex(PermissionError, 'access changed'):
            self.query()
        self.assertEqual(1, self.logs)

    def test_wrong_revision_job_attempt_or_foreign_repository_never_reads_log(self):
        self.job['run_attempt'] = 1
        self.assertEqual('JOB_IDENTITY_MISMATCH', self.query()['reason'])
        self.job['run_attempt'] = 2
        self.run['head_sha'] = 'e' * 40
        self.assertEqual('RUN_IDENTITY_MISMATCH', self.query()['reason'])
        self.run.update(head_sha=self.head, head_repository={'full_name': 'other/repo'})
        self.assertEqual('RUN_IDENTITY_MISMATCH', self.query()['reason'])
        self.assertEqual(0, self.logs)

    def test_hidden_sources_and_invalid_selectors_are_never_mapped(self):
        for missing in [True, 0, '../log']:
            with self.assertRaises(ValueError):
                validate(dict(self.request, action='runtime_origin', run_id=80, run_attempt=2, job_id=missing))
        self.snapshot['manifest'].pop(KOTLIN)
        self.snapshot['fragments'].pop(KOTLIN)
        self.assertEqual('NO_VISIBLE_COMPILED_DESCRIPTOR', self.query()['reason'])
        self.assertEqual(0, self.logs)

    def test_foreign_file_out_of_bounds_line_or_embedded_command_cannot_become_a_frame(self):
        for value in ['at demo.Client.run(Other.kt:6)', 'at demo.Client.run(Client.kt:99)',
                      'echo at demo.Client.run(Client.kt:6)', 'at demo.Client.run(../Client.kt:6)']:
            self.excerpt = value
            self.assertEqual('NO_MATCHING_FRAME_IN_EXCERPT', self.query()['reason'])
