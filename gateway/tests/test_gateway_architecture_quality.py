from contextlib import redirect_stdout
from copy import deepcopy
import io
import json
from pathlib import Path
import tempfile
from unittest import TestCase
from unittest.mock import patch

from benchmarks import architecture_corpus as corpus
from benchmarks import architecture_quality as quality


class ArchitectureQualityTests(TestCase):
    def submission(self, split='held_out'):
        packet = corpus.packet(split)
        expected = {row['id']: row['expected'] for row in corpus.corpus()['cases']}
        return {'packet_digest': packet['packet_digest'], 'candidate_label': 'Unverified reference label',
                'responses': [{'id': row['id'], 'task_digest': row['task_digest'],
                               'result': deepcopy(expected[row['id']])} for row in packet['cases']]}

    def test_missing_probabilities_are_unknown_even_when_every_contract_passes(self):
        result = quality.report(self.submission())
        totals = result['totals']
        self.assertEqual(60, totals['passed'])
        self.assertEqual(1.0, totals['complete_contract_accuracy'])
        self.assertIsNone(totals['brier_score'])
        self.assertIsNone(totals['weighted_bin_error'])
        self.assertEqual(60, totals['confidence_missing'])
        self.assertEqual('NOT_MEASURED', totals['confidence_evidence'])
        self.assertFalse(totals['model_calibration_qualified'])
        self.assertFalse(result['candidate_identity_verified'])
        self.assertFalse(result['production_execution_observed'])
        self.assertEqual('NOT_QUALIFIED', result['qualification'])

    def test_probabilities_are_scored_against_recomputed_correctness(self):
        value = self.submission()
        value['responses'] = value['responses'][:4]
        value['responses'][0]['confidence'] = 0.9
        value['responses'][1].update(result={'deliberately': 'wrong'}, confidence=0.6)
        value['responses'][3].update(result=None, abstained=True)
        totals = quality.report(value)['totals']
        self.assertEqual((3, 2, 1, 1, 56), (totals['answered'], totals['passed'], totals['failed'], totals['abstained'], totals['not_run']))
        self.assertAlmostEqual(0.185, totals['brier_score'])
        self.assertAlmostEqual(0.35, totals['weighted_bin_error'])
        self.assertEqual(1, totals['confidence_missing'])
        self.assertIsNone(totals['complete_contract_accuracy'])
        self.assertAlmostEqual(2 / 3, totals['selective_answer_accuracy'])
        self.assertAlmostEqual(3 / 60, totals['answer_coverage'])

    def test_zero_and_one_probabilities_have_closed_boundary_bins(self):
        value = self.submission()
        value['responses'] = value['responses'][:2]
        value['responses'][0]['confidence'] = 0
        value['responses'][1]['confidence'] = 1
        bins = quality.report(value)['totals']['confidence_bins']
        self.assertEqual(1, bins[0]['count'])
        self.assertEqual(1, bins[-1]['count'])
        self.assertTrue(bins[-1]['upper_inclusive'])
        self.assertTrue(all(row['observed_contract_accuracy'] is None for row in bins[1:-1]))

    def test_abstentions_do_not_become_passes_or_zero_confidence(self):
        value = self.submission()
        for response in value['responses']:
            response.update(result=None, abstained=True)
        totals = quality.report(value)['totals']
        self.assertEqual(60, totals['abstained'])
        self.assertEqual(0, totals['complete_contract_accuracy'])
        self.assertEqual(0, totals['answer_coverage'])
        self.assertIsNone(totals['selective_answer_accuracy'])
        self.assertIsNone(totals['brier_score'])

    def test_family_totals_keep_their_own_denominators(self):
        value = self.submission()
        value['responses'] = value['responses'][:1]
        value['responses'][0]['confidence'] = 0.5
        result = quality.report(value)
        self.assertEqual(12, len(result['families']))
        self.assertTrue(all(row['planned'] == 5 for row in result['families'].values()))
        self.assertEqual(1, sum(row['confidence_supplied'] for row in result['families'].values()))
        self.assertEqual(11, sum(row['brier_score'] is None for row in result['families'].values()))

    def test_stale_packets_cross_splits_and_nonfinite_confidence_fail_closed(self):
        value = self.submission()
        for mutation in ('digest', 'split', 'confidence'):
            bad = deepcopy(value)
            if mutation == 'digest':
                bad['packet_digest'] = 'f' * 64
            if mutation == 'confidence':
                bad['responses'][0]['confidence'] = float('nan')
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                quality.report(bad, 'development' if mutation == 'split' else 'held_out')

    def test_paired_comparison_recomputes_wins_and_regressions_without_claiming_equivalence(self):
        baseline = self.submission()
        candidate = deepcopy(baseline)
        baseline['responses'][0]['result'] = {'wrong': 'baseline'}
        candidate['responses'][1]['result'] = {'wrong': 'candidate'}
        candidate['responses'][2].update(result=None, abstained=True)
        result = quality.compare(baseline, candidate)
        totals = result['totals']
        self.assertEqual((1, 1, 59, 1), (totals['improvements'], totals['regressions'], totals['answered_pairs'], totals['incomparable_pairs']))
        self.assertEqual(0, totals['paired_accuracy_delta'])
        self.assertIsNone(totals['whole_split_delta'])
        self.assertFalse(result['candidate_identities_verified'])
        self.assertEqual('NOT_QUALIFIED', result['qualification'])

    def test_comparison_rejects_distinct_graded_packet_or_corpus_identities(self):
        value = self.submission()
        before = corpus.grade(value, 'held_out')
        for key, replacement in (('packet_digest', 'f' * 64), ('corpus_digest', 'e' * 64), ('split', 'development')):
            after = deepcopy(before)
            after[key] = replacement
            with self.subTest(identity=key), patch.object(corpus, 'grade', side_effect=[before, after]):
                with self.assertRaises(ValueError):
                    quality.compare(value, value)

    def test_comparison_checks_case_identity_before_pairing_positions(self):
        value = self.submission()
        before = corpus.grade(value, 'held_out')
        for key, replacement in (('id', 'arch-other-task'), ('family', 'different_family'), ('split', 'development')):
            after = deepcopy(before)
            after['cases'][0][key] = replacement
            with self.subTest(identity=key), patch.object(corpus, 'grade', side_effect=[before, after]):
                with self.assertRaises(ValueError):
                    quality.compare(value, value)

    def test_empty_submission_preserves_missing_work_instead_of_zero_accuracy(self):
        value = self.submission()
        value['responses'] = []
        result = quality.report(value)
        self.assertEqual(60, result['totals']['not_run'])
        self.assertIsNone(result['totals']['complete_contract_accuracy'])
        self.assertIsNone(result['totals']['brier_score'])

    def test_cli_regrades_bounded_files_and_keeps_source_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'submission.json'
            path.write_text(json.dumps(self.submission()))
            output = io.StringIO()
            with redirect_stdout(output):
                self.assertEqual(0, quality.main(['report', '--submission', str(path)]))
            result = json.loads(output.getvalue())
            self.assertEqual(corpus.packet('held_out')['packet_digest'], result['packet_digest'])
            path.write_text('{"responses":[],"responses":[]}')
            with self.assertRaises(ValueError):
                quality._read(path)
