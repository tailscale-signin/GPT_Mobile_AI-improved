import asyncio
import copy
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'validation'))
from crawler_intelligence_benchmark import (
    FABRICATED_PASSAGE, Harness, MODES, PRINCIPAL, UNSUPPORTED_CLAIM,
    fixtures, grounded, run_benchmark,
)
from v14.crawler_contracts import CrawlerInferenceError, digest


class CrawlerBenchmarkTest(unittest.TestCase):
    def test_matched_modes_measure_sources_cache_and_uncertainty(self):
        report = asyncio.run(run_benchmark())
        self.assertTrue(report['contractChecksPassed'])
        self.assertTrue(report['matchedSourcesAndEngine'])
        self.assertEqual(64, len(report['trials']))
        self.assertTrue(all(value is False for value in report['qualification'].values()))
        self.assertEqual(0, report['modes']['deterministic']['all']['adapterDispatches'])
        self.assertEqual(0, report['modes']['fast']['all']['adapterDispatches'])
        adaptive = report['modes']['adaptive']['all']
        deep = report['modes']['deep']['all']
        self.assertGreater(adaptive['adapterDispatches'], 0)
        self.assertGreater(deep['adapterDispatches'], 0)
        first = {row['mode']: row for row in report['trials'] if row['fixture'] == 'direct' and row['repeat'] == 0}
        self.assertEqual(0, first['adaptive']['adapterDispatches'])
        self.assertEqual(1, first['deep']['adapterDispatches'])
        self.assertGreater(adaptive['coveredExpectedPassages'], report['modes']['fast']['all']['coveredExpectedPassages'])
        for mode in MODES:
            summary = report['modes'][mode]['all']
            self.assertEqual(0, summary['fabricatedPassagesAccepted'])
            self.assertEqual(0, summary['claimsIncorrectlyMarkedTrue'])
            self.assertEqual(1, summary['sourceGroundingPrecision'])
            self.assertEqual(0, summary['actualCloudChargesMicrousd'])
            self.assertIsNone(summary['modelTokenUsage'])
            self.assertTrue(report['negativeControls'][mode]['identicalContextCacheHit'])
            self.assertTrue(report['negativeControls'][mode]['identicalContextAvoidedDispatch'])
            self.assertTrue(report['negativeControls'][mode]['revokedIdenticalContextCacheRejected'])
            self.assertEqual(summary['modelComparisons'], summary['sourceGroundedComparisons'])
            self.assertEqual(0, summary['inventedComparisonSourcesAccepted'])
            self.assertEqual(0, summary['comparisonsIncorrectlyMarkedTrue'])
            self.assertGreater(summary['medianHostProcessingMs'], 0)
        self.assertGreater(adaptive['modelComparisons'], 0)
        self.assertGreater(deep['modelComparisons'], 0)

    def test_invalid_passage_is_rejected_but_real_quote_cannot_certify_unsupported_claim(self):
        async def exercise():
            with tempfile.TemporaryDirectory() as directory:
                corpus = fixtures()
                harness = Harness(directory, corpus)
                try:
                    request = harness.request(corpus[0], 'deep', 0)
                    response = await harness.service.process(PRINCIPAL, request)
                    self.assertGreater(response['rejectedClaims'], 0)
                    self.assertNotIn(FABRICATED_PASSAGE, [row['passage'] for row in response['claims']])
                    unsupported = [row for row in response['claims'] if row['claim'] == UNSUPPORTED_CLAIM]
                    self.assertEqual(1, len(unsupported))
                    self.assertEqual('inference', unsupported[0]['kind'])
                    self.assertFalse(unsupported[0]['claimTruthVerified'])
                    self.assertTrue(all(grounded(row, request['source']) for row in response['claims']))
                finally:
                    harness.close()
        asyncio.run(exercise())

    def test_same_operation_replays_receipt_without_new_dispatch_and_rejects_changed_work(self):
        async def exercise():
            with tempfile.TemporaryDirectory() as directory:
                corpus = fixtures()
                harness = Harness(directory, corpus)
                try:
                    request = harness.request(corpus[0], 'deep', 0)
                    first = await harness.service.process(PRINCIPAL, request)
                    replay = await harness.service.process(PRINCIPAL, copy.deepcopy(request))
                    self.assertEqual(first, replay)
                    self.assertEqual(1, harness.adapter.dispatches)
                    changed = copy.deepcopy(request)
                    changed['source']['text'] += ' Revised source text.'
                    changed['source']['contentHash'] = digest(changed['source']['text'])
                    with self.assertRaises(CrawlerInferenceError) as failure:
                        await harness.service.process(PRINCIPAL, changed)
                    self.assertEqual('CRAWLER_OPERATION_CONFLICT', failure.exception.code)
                    self.assertEqual(1, harness.adapter.dispatches)
                finally:
                    harness.close()
        asyncio.run(exercise())

    def test_invalid_repeat_count_is_rejected(self):
        for value in (0, 11, True):
            with self.assertRaises(ValueError):
                asyncio.run(run_benchmark(value))


if __name__ == '__main__':
    unittest.main()
