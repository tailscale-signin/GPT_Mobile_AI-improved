"""Test-selection integration preserves provenance, scope and full validation."""
import copy
import json
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from v14.adaptive_validation import discover
from v14.code_graph.engine import Graph
from v14.code_graph.extract import extract
from v14.code_graph.jvm_impact import CompilerEvidence, Index
from v14.code_graph.service import GraphService
from v14.engineering_backend import blob_sha
from v14.engineering_workspace import act
from v14.workspace_test_selection import select


class AffectedTestTests(unittest.TestCase):
    def setUp(self):
        self.sources = {'core.py': 'def value():\n    return 1\n',
                        'tests/test_core.py': 'from unittest import TestCase\nfrom core import value\nclass CoreTest(TestCase):\n    def test_value(self):\n        assert value() == 1\n',
                        'tests/test_unrelated.py': 'def test_other():\n    assert True\n'}
        self.job = {'id': 'test-selection', 'principal': 'owner',
                    'request': {'repository': 'owner/repo', 'branch': 'feature'},
                    'data': {'actor_id': 7, 'head_sha': 'a' * 40,
                        'tree': {p: {'mode': '100644', 'sha': blob_sha(s)} for p, s in self.sources.items()},
                        'files': {p: {'content': s, 'sha': blob_sha(s)} for p, s in self.sources.items()}}}
        self.checks = [{'index': 0, 'cases': ['test_core.CoreTest.test_value'], 'capabilities': ['run_test']},
                       {'index': 1, 'cases': [], 'capabilities': ['lint_changed_files']}]
        self.catalog = patch('v14.engineering_workspace_checks.catalog', return_value=('policy', self.checks))
        self.catalog.start()
        self.addCleanup(self.catalog.stop)
        self.backend = SimpleNamespace(private_artifacts=None, cancellation=lambda job: threading.Event(),
            recall_test_impact=lambda job, paths: self.service().recall(job, '', paths=paths, include_test_impact=True))

    def snapshot(self):
        return {'repository': 'owner/repo', 'branch': 'feature', 'sha': 'a' * 40,
                'manifest': {p: {'sha': blob_sha(s), 'size': len(s.encode())} for p, s in self.sources.items()},
                'fragments': {p: extract(p, s) for p, s in self.sources.items()}}

    def service(self):
        service = GraphService.__new__(GraphService)
        service.store = SimpleNamespace(store=SimpleNamespace(runtime=SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080')))
        service.authorized = lambda principal: True
        service.cancelled = lambda job: False
        service.backend = SimpleNamespace(api=lambda path: {'id': 7})
        service.ensure_recall_index = lambda job, paths: ('namespace', self.snapshot(), 'local', 0)
        service.resolved = lambda namespace, snapshot: (Graph(snapshot), False)
        service.compiler_evidence = CompilerEvidence(service.backend)
        return service

    def test_actual_source_dependencies_feed_discovery_and_approved_checks(self):
        result = act(self.backend, self.job, {'action': 'affected_tests', 'head_sha': 'a' * 40, 'paths': ['core.py']})
        self.assertEqual(['tests/test_core.py'], [row['path'] for row in result['test_candidates']])
        self.assertIn('INDEXED_DEPENDENCY', result['test_candidates'][0]['reasons'])
        discovered = discover(self.backend, self.job, result['next_action'], self.checks)
        self.assertEqual(['test_core.CoreTest.test_value'], [row['case_id'] for row in discovered['tests']])
        self.assertEqual([0], discovered['tests'][0]['approved_check_indices'])
        self.assertTrue(result['full_validation_required'])
        self.assertEqual('NOT_ESTABLISHED', result['behavior_coverage'])
        self.assertFalse(discovered['executed'])

    def test_compiler_call_paths_expand_candidates_with_bound_artifact_identity(self):
        self.sources = {'src/A.java': 'class A { int a() { return 1; } }',
                        'tests/BTest.java': 'class BTest { void test() { new A().a(); } }'}
        tree = {p: {'sha': blob_sha(s), 'mode': '100644'} for p, s in self.sources.items()}
        self.job['data']['tree'] = tree
        snapshot = self.snapshot()
        compiled = {'schema': 1,
            'files': [[p, row['sha'], 1] for p, row in tree.items()],
            'methods': [['A.a()I', 0, 0, '1' * 64], ['BTest.test()V', 1, 0, '2' * 64]],
            'calls': [[1, 0, 0]]}
        service = self.service()
        with patch.object(service.compiler_evidence, 'load', return_value=(Index(compiled, snapshot),
                {'source_sha': 'a' * 40, 'artifact_id': 8, 'run_id': 9, 'run_attempt': 1})):
            self.backend.recall_test_impact = lambda job, paths: service.recall(job, '', paths=paths, include_test_impact=True)
            result = select(self.backend, self.job, {'paths': ['src/A.java']})
        self.assertEqual('COMPILER_BACKED', result['compiler_status'])
        self.assertIn('COMPILER_CALL_PATH', result['test_candidates'][0]['reasons'])
        self.assertEqual(['BTest.test()V', 'A.a()I'], result['test_candidates'][0]['compiler_call_chain'])
        self.assertTrue(result['required_ci_unchanged'])

    def test_worker_scope_excludes_other_paths_before_graph_traversal(self):
        self.job['data']['tree'].pop('tests/test_core.py')
        result = select(self.backend, self.job, {'paths': ['core.py']})
        self.assertEqual([], result['test_candidates'])
        self.assertEqual('NO_MATCHING_TESTS_OBSERVED', result['candidate_coverage'])
        self.assertFalse(result['index_coverage_complete'])

    def test_override_candidates_retain_possible_dispatch_relationships_and_artifact_receipt(self):
        self.sources = {'src/A.java': 'class A implements Contract { public int a() { return 1; } }',
                        'src/Contract.java': 'interface Contract { int a(); }',
                        'tests/BTest.java': 'class BTest { void test(Contract value) { value.a(); } }'}
        tree = {p: {'sha': blob_sha(s), 'mode': '100644'} for p, s in self.sources.items()}
        self.job['data']['tree'] = tree
        compiled = {'schema': 2,
            'files': [[p, row['sha'], 1] for p, row in tree.items()],
            'methods': [['A.a()I', 0, 1, '1' * 64], ['Contract.a()I', 1, 1, '2' * 64],
                        ['BTest.test(LContract;)V', 2, 1, '3' * 64]],
            'calls': [[2, 1, 1]], 'invocations': [[2, 'Contract.a()I', 185, 1]], 'method_access': [1, 1025, 1],
            'classes': [['A', 0, 33, 'java/lang/Object', ['Contract']], ['Contract', 1, 1537, 'java/lang/Object', []],
                        ['BTest', 2, 33, 'java/lang/Object', []]],
            'hierarchy_coverage': {'excluded_classes': 0, 'external_invocations': 0}}
        service = self.service()
        provenance = {'source_sha': 'a' * 40, 'artifact_id': 8, 'artifact_sha256': 'd' * 64,
                      'run_id': 9, 'run_attempt': 1, 'index_schema': 2}
        with patch.object(service.compiler_evidence, 'load', return_value=(Index(compiled, self.snapshot()), provenance)):
            self.backend.recall_test_impact = lambda job, paths: service.recall(job, '', paths=paths, include_test_impact=True)
            result = select(self.backend, self.job, {'paths': ['src/A.java']})
        row = next(row for row in result['test_candidates'] if row['path'] == 'tests/BTest.java')
        self.assertEqual('JVM_POSSIBLE_DISPATCH', row['compiler_confidence'])
        self.assertEqual('UNOBSERVED', row['runtime_receiver'])
        self.assertEqual([{'source': 'BTest.test(LContract;)V', 'target': 'A.a()I', 'declared_target': 'Contract.a()I',
                           'confidence': 'JVM_POSSIBLE_DISPATCH', 'invocation': 'INVOKEINTERFACE'}], row['compiler_relationships'])
        self.assertFalse(row['compiler_chain_truncated'])
        self.assertEqual(provenance, result['compiler_source_receipt'])
        self.assertEqual('NOT_ESTABLISHED', result['behavior_coverage'])
        self.assertTrue(result['full_validation_required'])

    def test_unavailable_or_stale_dependencies_remain_explicit_weak_candidates(self):
        for observation in ({'status': 'DISABLED'}, {'status': 'FOUND', 'source_sha': 'b' * 40,
                'tests': [{'path': 'tests/test_unrelated.py'}]}):
            self.backend.recall_test_impact = lambda job, paths: observation
            result = select(self.backend, self.job, {'paths': ['core.py']})
            self.assertEqual('UNAVAILABLE', result['dependency_status'])
            self.assertEqual(['core.py'], result['unindexed_paths'])
            self.assertEqual(['tests/test_core.py'], [row['path'] for row in result['test_candidates']])
            self.assertEqual('FILENAME_CANDIDATE', result['test_candidates'][0]['confidence'])
            self.assertFalse(result['index_coverage_complete'])

    def test_account_change_cancellation_and_revocation_propagate(self):
        for mode in ('account', 'cancel', 'revoke'):
            service = self.service()
            if mode == 'account':
                service.backend.api = Mock(side_effect=[{'id': 7}, {'id': 99}])
            elif mode == 'cancel':
                service.cancelled = Mock(side_effect=[False, True])
            else:
                service.authorized = lambda principal: False
            self.backend.recall_test_impact = lambda job, paths: service.recall(job, '', paths=paths, include_test_impact=True)
            with self.assertRaises((InterruptedError, PermissionError)):
                select(self.backend, self.job, {'paths': ['core.py']})

    def test_invalid_source_selection_and_stale_discovery_cursor_are_rejected(self):
        for paths in ([], ['outside.py'], ['core.py', 'core.py'], [None]):
            with self.assertRaises(ValueError):
                select(self.backend, self.job, {'paths': paths})
        with self.assertRaisesRegex(ValueError, 'paths or'):
            select(self.backend, self.job, {'paths': ['core.py'], 'candidate_check_id': 'one'})
        for selected in ([], ['core.py'], ['../test_other.py']):
            with self.assertRaises(ValueError):
                discover(self.backend, self.job, {'paths': selected}, self.checks)
        source = 'from unittest import TestCase\nclass ManyTest(TestCase):\n' + ''.join(
            f'    def test_case{i}(self):\n        pass\n' for i in range(270))
        self.job['data']['files']['tests/test_core.py'].update(content=source, sha=blob_sha(source))
        self.job['data']['tree']['tests/test_core.py']['sha'] = blob_sha(source)
        page = discover(self.backend, self.job, {'paths': ['tests/test_core.py']}, self.checks)
        with self.assertRaisesRegex(ValueError, 'different query'):
            discover(self.backend, self.job, {'paths': ['tests/test_unrelated.py'], 'cursor': page['next_cursor']}, self.checks)

    def test_affected_pages_are_bound_to_policy_source_and_candidate_inventory(self):
        rows = [{'path': 'tests/test_core.py'}]
        for i in range(150):
            path = f'tests/test_dep{i}.py'
            self.job['data']['tree'][path] = {'mode': '100644', 'sha': 'd' * 40}
            rows.append({'path': path})
        self.backend.recall_test_impact = lambda job, paths: {'status': 'FOUND', 'source_sha': 'a' * 40,
            'tests': rows, 'unindexed_paths': [], 'truncated': False}
        first = select(self.backend, self.job, {'paths': ['core.py']})
        second = select(self.backend, self.job, {'paths': ['core.py'], 'cursor': first['next_cursor']})
        self.assertEqual(151, len(first['test_candidates']) + len(second['test_candidates']))
        self.assertIsNone(second['next_cursor'])
        rows.pop()
        with self.assertRaisesRegex(ValueError, 'another candidate'):
            select(self.backend, self.job, {'paths': ['core.py'], 'cursor': first['next_cursor']})


if __name__ == '__main__':
    unittest.main()
