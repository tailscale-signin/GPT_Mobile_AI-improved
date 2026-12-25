import unittest
from unittest.mock import patch

import test_gateway_jvm_origin as origin
from test_gateway_jvm_impact import JAVA, KOTLIN, CALLER, KEY, SECOND, with_hierarchy
from v14.code_graph import jvm_reachability
from v14.code_graph.service import PUBLIC_ACTIONS


class PrivateReachabilityTests(unittest.TestCase):
    def query(self, *, change=None, symbol=KEY, edit_snapshot=None, **kwargs):
        fixture = origin.OriginTests()
        fixture.setUp()
        def cycle(data):
            with_hierarchy(data)
            data['method_access'][:2] = [2, 2]
            data['calls'].extend([[0, 1, 3], [1, 0, 8]])
            data['invocations'].extend([[0, SECOND, 183, 3], [1, KEY, 183, 8]])
            if change:
                change(data)
        fixture.snapshot.update(fixture.api.fixture(fixture.head, 12, change=cycle))
        if edit_snapshot:
            edit_snapshot(fixture.snapshot)
        result = fixture.graph.execute('principal', dict(fixture.request, symbol=symbol, action='static_reachability', **kwargs))
        self.assertEqual(0, fixture.logs)
        return result

    def test_recursive_private_component_retains_build_and_exact_source_identity(self):
        self.assertNotIn('static_reachability', PUBLIC_ACTIONS)
        result = self.query()
        self.assertEqual('NO_STATIC_ENTRY_CANDIDATE', result['status'])
        self.assertEqual((2, 1), (result['private_methods_checked'], result['direct_call_sites']))
        self.assertEqual([SECOND], [c['symbol'] for c in result['private_callers']])
        self.assertEqual((JAVA, 'a'*40, 3), tuple(result['declaration'][k] for k in ('path', 'blob_sha', 'line')))
        self.assertEqual('a'*40, result['build']['source_sha'])
        self.assertFalse(result['execution_verified'])
        self.assertFalse(result['deletion_authorized'])

    def test_transitive_entry_has_exact_invocation_chain_with_line_numbers(self):
        def entry(data):
            data['calls'].append([2, 1, 6])
            data['invocations'].append([2, SECOND, 182, 6])
        result = self.query(change=entry)
        self.assertEqual('POSSIBLE_ENTRY_PATH', result['status'])
        self.assertEqual([(CALLER, 6), (SECOND, 8)], [(r['symbol'], r['call_line']) for r in result['callers']])
        self.assertFalse(result['more_callers'])

    def test_hidden_paths_partial_manifest_and_excluded_classes_cannot_support_a_candidate(self):
        for modify in (lambda s: s.update(session_subset=True), lambda s: s.update(tree_frontier=['open']),
                       lambda s: (s['manifest'].pop(KOTLIN), s['fragments'].pop(KOTLIN))):
            self.assertEqual('INCOMPLETE_COMPILER_COVERAGE', self.query(edit_snapshot=modify)['reason'])
        self.assertEqual('INCOMPLETE_COMPILER_COVERAGE',
                         self.query(change=lambda d: d['hierarchy_coverage'].update(excluded_classes=1))['reason'])

    def test_inconsistent_edges_or_exhausted_search_return_no_negative_conclusion(self):
        for field in ('invocations', 'calls'):
            self.assertEqual('INCONSISTENT_COMPILER_EDGES', self.query(change=lambda d: d[field].pop())['reason'])
        for field in ('MAX_METHODS', 'MAX_EDGES'):
            with patch.object(jvm_reachability, field, 1):
                self.assertEqual('REACHABILITY_SEARCH_LIMIT', self.query()['reason'])

    def test_visible_or_generated_declarations_are_never_obsolete_by_default(self):
        self.assertEqual('NOT_A_PRIVATE_SOURCE_METHOD', self.query(symbol=CALLER)['reason'])
        for flags in (2 | 0x1000, 2 | 0x0040, 2 | 0x0100, 2 | 1):
            self.assertEqual('NOT_A_PRIVATE_SOURCE_METHOD',
                             self.query(change=lambda d: d['method_access'].__setitem__(0, flags))['reason'])
        with self.assertRaises(ValueError):
            self.query(symbol='send')

    def test_compact_results_cannot_detach_the_finding_from_its_receipt(self):
        with patch('v14.code_graph.service.bounded', return_value=dict(truncated=True, status='NO_STATIC_ENTRY_CANDIDATE')):
            result = self.query(budget_bytes=2048)
        self.assertEqual('RESULT_EXCEEDS_BUDGET', result['status'])
        self.assertTrue(result['truncated'])
