"""Compiler archive, owner-visible graph and exact-attempt CI stack mapping."""
import unittest
from unittest.mock import MagicMock

from test_gateway_jvm_impact import Actions, with_hierarchy, CALLER, KEY, KOTLIN
from v14.code_graph.service import GraphService, validate
from v14.code_graph.extract import extract


class OriginTests(unittest.TestCase):
    def setUp(self):
        self.api = Actions()
        def synthetic(data):
            with_hierarchy(data)
            data['method_access'][2] |= 0x1000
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
        self.assertNotIn('confidential', str(result))
        self.assertEqual('AMBIGUOUS_OVERLOAD', self.query(symbol=KEY)['reason'])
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
