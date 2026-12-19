import copy
import json
import tempfile
import unittest
from pathlib import Path

from benchmarks.retrieval_comparison import compare_receipts, extract_trace_receipts, load_receipts, validate_receipt


class RetrievalComparisonTest(unittest.TestCase):
    def receipt(self, route='baseline', **changes):
        # Synthetic schema fixtures qualify the comparator only, never performance.
        value = dict(schemaVersion=1, trialId='test-' + route, scenarioId='fixture', taskHash='task-digest',
                     policyHash='policy-digest', route=route, sourceIdentity='frozen-source-fixture',
                     authorityIdentity='permission-privacy-scope-fixture',
                     modelIdentity='test-model', runtimeIdentity='test-runtime',
                     startedAtUtc='2026-12-13T15:00:00Z', completedAtUtc='2026-12-13T15:00:01Z',
                     acquiredPages=5, uniqueSources=3, workerCalls=2, inputTokens=400, outputTokens=50,
                     cloudCostMicros=100, wallMillis=1000, verification='passed', cancelled=False, budgetStop=None)
        return dict(value, **changes)

    def test_matched_observations_report_ratios_without_claiming_answer_equivalence(self):
        baseline = self.receipt()
        gateway = self.receipt('gateway_multiagent', wallMillis=500, cloudCostMicros=25, modelIdentity='other-helper')
        report = compare_receipts([baseline, gateway])
        comparison = report['groups'][0]['comparisons'][0]
        self.assertEqual(2, comparison['observedMedianWallSpeedup'])
        self.assertEqual(.75, comparison['observedMedianCloudCostReduction'])
        self.assertIsNone(comparison['qualityEquivalent'])
        self.assertEqual(['other-helper'], report['groups'][0]['routes']['gateway_multiagent']['modelIdentities'])

    def test_unknown_usage_never_turns_into_zero_or_a_partial_group_total(self):
        receipts = [self.receipt(), self.receipt('gateway_multiagent', inputTokens=None, cloudCostMicros=None),
                    self.receipt('gateway_multiagent', trialId='test-gateway-repeat', cloudCostMicros=10)]
        group = compare_receipts(receipts)['groups'][0]
        cost = group['routes']['gateway_multiagent']['metrics']['cloudCostMicros']
        self.assertEqual({'measuredReceipts': 1, 'unknownReceipts': 1, 'sum': None, 'median': None}, cost)
        self.assertIsNone(group['comparisons'][0]['observedMedianCloudCostReduction'])

    def test_different_policy_or_task_or_source_is_never_pooled(self):
        for field in ('policyHash', 'taskHash', 'sourceIdentity', 'scenarioId', 'authorityIdentity'):
            with self.subTest(field=field):
                report = compare_receipts([self.receipt(), self.receipt('gateway_multiagent', **{field: 'different'})])
                self.assertEqual(2, len(report['groups']))
                self.assertTrue(all(not group['comparisons'] for group in report['groups']))

    def test_failures_stops_and_unknown_snapshot_retain_counts_and_withhold_ratios(self):
        for changes, reason in (({'cancelled': True}, 'INCOMPLETE_OR_FAILED_RUNS'),
                                ({'budgetStop': 'cloud_budget'}, 'INCOMPLETE_OR_FAILED_RUNS'),
                                ({'verification': 'failed'}, 'INCOMPLETE_OR_FAILED_RUNS'),
                                ({'sourceIdentity': None}, 'UNKNOWN_SOURCE_SNAPSHOT')):
            with self.subTest(changes=changes):
                baseline = self.receipt(**({'sourceIdentity': None} if 'sourceIdentity' in changes else {}))
                report = compare_receipts([baseline, self.receipt('gateway_multiagent', **changes)])
                comparison = report['groups'][0]['comparisons'][0]
                self.assertEqual(2, report['receiptCount'])
                self.assertEqual(reason, comparison['comparisonUnavailableReason'])
                self.assertIsNone(comparison['observedMedianWallSpeedup'])
                self.assertIsNone(comparison['observedMedianCloudCostReduction'])

    def test_duplicate_invocations_and_coercible_but_invalid_counters_are_rejected(self):
        with self.assertRaises(ValueError):
            compare_receipts([self.receipt(), copy.deepcopy(self.receipt())])
        for field, value in (('inputTokens', True), ('wallMillis', '5'), ('workerCalls', 2.0),
                             ('cloudCostMicros', -1), ('cancelled', 0), ('schemaVersion', True),
                             ('completedAtUtc', '2026-12-13T14:59:00Z'), ('startedAtUtc', '2026-12-13T15:00:00')):
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                validate_receipt(self.receipt(**{field: value}))

    def test_jsonl_import_keeps_explicit_null_and_rejects_missing_receipt_fields(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'receipts.jsonl'
            path.write_text(json.dumps(self.receipt(cloudCostMicros=None)) + '\n', encoding='utf-8')
            self.assertIsNone(load_receipts(path)[0]['cloudCostMicros'])
            path.write_text('{}\n', encoding='utf-8')
            with self.assertRaises(ValueError):
                load_receipts(path)

    def test_trace_export_extracts_only_receipt_locations_and_deduplicates_identical_progress(self):
        value = self.receipt('device_multiagent', costScope='RETRIEVAL_HELPER_INFERENCE_ONLY')
        trace = [{'executionReceipt': {'retrievalTrial': value}}, {'metadata': json.dumps({'retrievalTrial': value})},
                 {'content': json.dumps({'retrievalTrial': self.receipt(trialId='untrusted-page-text')})}]
        self.assertEqual([value], extract_trace_receipts(trace))
        trace.append({'retrievalTrial': dict(value, wallMillis=500)})
        with self.assertRaises(ValueError):
            extract_trace_receipts(trace)

    def test_cost_or_counter_scope_mismatch_prevents_a_false_savings_comparison(self):
        for field in ('costScope', 'usageScope', 'workerCallBasis', 'pageCountBasis'):
            with self.subTest(field=field):
                values = [self.receipt(**{field: 'HELPERS_ONLY'}), self.receipt('gateway_multiagent', **{field: 'END_TO_END'})]
                groups = compare_receipts(values)['groups']
                self.assertEqual(2, len(groups))
                self.assertTrue(all(not group['comparisons'] for group in groups))

    def test_room_tool_event_checkpoint_exports_only_typed_execution_receipts(self):
        value = self.receipt('gateway_multiagent')
        untrusted = self.receipt(trialId='untrusted-tool-payload')
        checkpoint = json.dumps({'payload': json.dumps({'retrievalTrial': untrusted}),
                                 'payload_type': 'JSON', 'display': 'Source evidence',
                                 'execution': {'retrievalTrial': value}})
        trace = [{'resultType': 'CHECKPOINT_V1', 'result': checkpoint},
                 {'result_type': 'CHECKPOINT_V1', 'result': checkpoint},
                 {'resultType': 'TEXT', 'result': json.dumps({'retrievalTrial': untrusted})},
                 {'resultType': 'CHECKPOINT_V1', 'result': '{invalid checkpoint'}]
        self.assertEqual([value], extract_trace_receipts(trace))
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'tool-events.json'
            path.write_text(json.dumps({'toolEvents': trace}), encoding='utf-8')
            self.assertEqual([value], load_receipts(path, extract_traces=True))

    def test_failed_receipts_remain_in_the_denominator_and_never_become_a_fast_success(self):
        value = compare_receipts([self.receipt(), self.receipt('gateway_multiagent', failed=True, wallMillis=1)])
        group = value['groups'][0]
        self.assertEqual(1, group['routes']['gateway_multiagent']['failed'])
        self.assertIsNone(group['comparisons'][0]['observedMedianWallSpeedup'])

    def test_gateway_and_device_can_compare_directly_to_measured_cloud_helpers(self):
        report = compare_receipts([self.receipt('cloud_multiagent'), self.receipt('gateway_multiagent', cloudCostMicros=0)])
        comparison = report['groups'][0]['comparisons'][0]
        self.assertEqual('cloud_multiagent', comparison['baseline'])
        self.assertEqual('gateway_multiagent', comparison['candidate'])
        self.assertEqual(1, comparison['observedMedianCloudCostReduction'])

    def test_route_only_configuration_differences_keep_common_policy_comparable(self):
        report = compare_receipts([self.receipt('cloud_multiagent', configurationHash='cloud-selection'),
                                   self.receipt('gateway_multiagent', configurationHash='gateway-selection')])
        self.assertEqual(1, len(report['groups']))
        self.assertEqual(1, len(report['groups'][0]['comparisons']))
        self.assertEqual(['gateway-selection'], report['groups'][0]['routes']['gateway_multiagent']['configurationHashes'])

    def test_unknown_authority_suppresses_ratios_even_when_task_and_sources_match(self):
        values = [self.receipt(authorityIdentity=None), self.receipt('gateway_multiagent', authorityIdentity=None)]
        comparison = compare_receipts(values)['groups'][0]['comparisons'][0]
        self.assertEqual('UNKNOWN_AUTHORITY_IDENTITY', comparison['comparisonUnavailableReason'])
        self.assertIsNone(comparison['observedMedianWallSpeedup'])
        self.assertIsNone(comparison['observedMedianCloudCostReduction'])

    def test_cache_hit_observations_do_not_claim_controlled_cache_equivalence(self):
        values = [self.receipt(observedWorkerCacheHits=0, observedAcquisitionCacheHits=0, cachePhase='UNKNOWN'),
                  self.receipt('gateway_multiagent', observedWorkerCacheHits=2, observedAcquisitionCacheHits=3, cachePhase='OBSERVED_REUSE')]
        group = compare_receipts(values)['groups'][0]
        self.assertEqual(3, group['routes']['gateway_multiagent']['observedCacheReuse']['observedAcquisitionCacheHits']['sum'])
        self.assertEqual(1, group['routes']['baseline']['cachePhases']['UNKNOWN'])
        self.assertIsNone(group['comparisons'][0]['cacheEffectsMatched'])


if __name__ == '__main__':
    unittest.main()
