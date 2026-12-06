"""Frozen target precision, anchor coverage and revision-qualified source QA."""
import json
import unittest

from benchmarks.source_qa import ASSETS, evaluate, stage_observation


class SourceQaQualityTest(unittest.TestCase):
    def setUp(self):
        self.revision = 'a' * 40
        self.label = {'path': 'src/Target.kt', 'blob_sha': 'b' * 40,
                      'lines': [{'line': 5}, {'line': 10}]}

    def row(self, lo=5, hi=5, **changes):
        return dict(path=self.label['path'], blob_sha=self.label['blob_sha'],
                    start_line=lo, end_line=hi) | changes

    def test_precision_and_recall_use_distinct_ranges_and_all_anchor_lines(self):
        hit, quality = stage_observation([
            self.row(), self.row(), self.row(10, 10),
            self.row(1, 2), self.row(path='src/Support.kt'),
            self.row(blob_sha='c' * 40), self.row(source_sha='d' * 40),
        ], 'dispatched', self.label, self.revision)
        self.assertEqual(1, hit)
        self.assertEqual(6, quality['unique_rows'])
        self.assertEqual(1, quality['duplicate_rows'])
        self.assertAlmostEqual(2 / 6, quality['target_row_precision'])
        self.assertEqual(1, quality['anchor_recall'])
        self.assertEqual(1, quality['non_target_paths'])
        self.assertEqual(1, quality['target_blob_mismatches'])
        self.assertEqual(1, quality['revision_checked_rows'])
        self.assertEqual(1, quality['revision_mismatch_rate'])

    def test_wrong_revision_is_not_a_hit_even_when_the_blob_is_identical(self):
        hit, quality = stage_observation([self.row(source_sha='d' * 40)], 'prepared',
                                         self.label, self.revision)
        self.assertEqual(0, hit)
        self.assertEqual(0, quality['anchor_recall'])
        self.assertEqual(1, quality['revision_mismatches'])

    def test_missing_empty_and_legacy_revision_observations_remain_distinct(self):
        hit, quality = stage_observation(None, 'cited', self.label, self.revision)
        self.assertIsNone(hit)
        self.assertTrue(all(value is None for value in quality.values()))
        hit, quality = stage_observation([], 'cited', self.label, self.revision)
        self.assertEqual(0, hit)
        self.assertEqual(0, quality['anchor_recall'])
        self.assertIsNone(quality['target_row_precision'])
        self.assertIsNone(quality['revision_mismatch_rate'])
        hit, quality = stage_observation([self.row()], 'cited', self.label, self.revision)
        self.assertEqual(1, hit)
        self.assertEqual(0.5, quality['anchor_recall'])
        self.assertIsNone(quality['revision_mismatch_rate'])

    def test_candidate_metrics_respect_top_five_and_do_not_imply_line_recall(self):
        misses = [self.row(path=f'src/Other{i}.kt') for i in range(5)]
        hit, quality = stage_observation(misses + [self.row()], 'candidate',
                                         self.label, self.revision)
        self.assertEqual(0, hit)
        self.assertEqual(5, quality['unique_rows'])
        self.assertEqual(0, quality['target_row_precision'])
        self.assertIsNone(quality['anchor_recall'])

    def test_invalid_revision_and_blob_are_rejected(self):
        for row in (self.row(source_sha='main'), self.row(blob_sha='unknown')):
            with self.subTest(row=row):
                with self.assertRaises(ValueError):
                    stage_observation([row], 'prepared', self.label, self.revision)

    def test_existing_capture_and_paired_metrics_keep_their_original_contract(self):
        gold = json.loads((ASSETS / 'controller' / 'source-qa.json').read_text(encoding='utf-8'))
        label = gold['cases'][0]
        line = label['lines'][0]['line']
        row = dict(path=label['path'], blob_sha=label['blob_sha'], start_line=line, end_line=line)
        controls = dict(product='app', build='1', model='model', capabilities_digest='e' * 64,
                        memory_mode='SESSION_ONLY', index_state='cold', budget_bytes=gold['budget_bytes'])
        capture = dict(schema='github.source-qa-capture.v1', repository=gold['repository'],
                       source_sha=gold['source_sha'], controls=controls,
                       trials=[dict(id=label['id'], arm='baseline', attempt=1, dispatched=[]),
                               dict(id=label['id'], arm='candidate', attempt=1, dispatched=[row])])
        report = evaluate(capture)
        self.assertEqual('github.source-qa-report.v1', report['schema'])
        self.assertFalse(report['production_score_eligible'])
        candidate = next(group for group in report['metrics'] if group['arm'] == 'candidate')
        self.assertEqual(1, candidate['metrics']['dispatched']['mean'])
        self.assertEqual(1, candidate['retrieval_quality']['dispatched']['target_row_precision']['mean'])
        self.assertEqual(0, candidate['retrieval_quality']['prepared']['unique_rows']['observed'])
        pair = next(item for item in report['paired'] if item['stage'] == 'dispatched')
        self.assertEqual(1, pair['mean_difference'])
