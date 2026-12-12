import argparse
from collections import Counter
from copy import deepcopy
import json
from pathlib import Path
from unittest import TestCase
from unittest.mock import patch

from benchmarks import architecture_corpus as corpus
from benchmarks.contracts import digest


class ArchitectureCorpusTests(TestCase):
    def submission(self, split='development'):
        packet = corpus.packet(split)
        expected = {row['id']: row['expected'] for row in corpus.corpus()['cases']}
        return {'packet_digest': packet['packet_digest'], 'responses': [
            {'id': row['id'], 'task_digest': row['task_digest'], 'result': deepcopy(expected[row['id']])}
            for row in packet['cases']]}

    def test_240_authored_cases_have_exact_families_splits_and_existing_owners(self):
        source = corpus.corpus()
        self.assertIs(source, corpus.validate(source, Path(__file__).resolve().parents[2]))
        self.assertEqual(240, len(source['cases']))
        self.assertEqual({family: 20 for family in corpus.FAMILIES}, Counter(row['family'] for row in source['cases']))
        self.assertEqual({'development': 120, 'held_out': 60, 'adversarial': 60}, Counter(row['split'] for row in source['cases']))
        catalog = corpus.catalog()
        self.assertEqual(('NOT_RUN', 'NOT_QUALIFIED'), (catalog['execution_state'], catalog['qualification']))
        self.assertTrue(all('expected' not in row and 'context' not in row for row in catalog['cases']))

    def test_public_packets_are_stable_separated_and_omit_expected_answers(self):
        public = corpus.packet()
        self.assertEqual(public, corpus.packet('development'))
        self.assertEqual(public['packet_digest'], digest({k: v for k, v in public.items() if k != 'packet_digest'}))
        ids = {}
        for split in corpus.SPLITS:
            value = corpus.packet(split)
            ids[split] = {row['id'] for row in value['cases']}
            self.assertTrue(all(row['split'] == split and 'expected' not in row and 'production_owners' not in row for row in value['cases']))
            for row in value['cases']:
                self.assertEqual({'id', 'task_digest', 'result'}, set(row['response_schema']['required']))
        self.assertFalse(ids['development'] & ids['held_out'] | ids['development'] & ids['adversarial'] | ids['held_out'] & ids['adversarial'])
        with self.assertRaises(ValueError):
            corpus.packet('all')

    def test_all_authored_expected_contracts_grade_and_mutants_fail_without_product_qualification(self):
        for split in corpus.SPLITS:
            with self.subTest(split=split):
                answers = self.submission(split)
                result = corpus.grade(answers, split)
                self.assertEqual(len(answers['responses']), result['totals']['passed'])
                self.assertEqual(1, result['totals']['contract_accuracy'])
                self.assertEqual('NOT_QUALIFIED', result['qualification'])
                self.assertFalse(result['production_execution_observed'])
                self.assertFalse(result['candidate_identity_verified'])
                self.assertTrue(all(row['confidence'] is None for row in result['cases']))
                for row in answers['responses']:
                    row['result']['unrequested_claim'] = True
                wrong = corpus.grade(answers, split)
                self.assertEqual(len(answers['responses']), wrong['totals']['failed'])
                self.assertTrue(all(row['failed'] > 0 for row in wrong['families'].values()))

    def test_missing_answers_are_not_zero_cost_success_or_a_complete_accuracy(self):
        answers = self.submission()
        answers['responses'].pop()
        result = corpus.grade(answers)
        self.assertEqual((120, 119, 1), tuple(result['totals'][key] for key in ('planned', 'submitted', 'not_run')))
        self.assertIsNone(result['totals']['contract_accuracy'])
        missing = next(row for row in result['cases'] if row['status'] == 'NOT_RUN')
        self.assertIsNone(missing['correct'])
        self.assertIsNone(missing['confidence'])
        self.assertIsNone(result['families'][missing['family']]['contract_accuracy'])

    def test_duplicate_wrong_split_stale_digest_and_extra_submission_authority_are_rejected(self):
        base = self.submission()
        variants = []
        duplicate = deepcopy(base)
        duplicate['responses'][1] = deepcopy(duplicate['responses'][0])
        variants.append(duplicate)
        stale = deepcopy(base)
        stale['responses'][0]['task_digest'] = '0' * 64
        variants.append(stale)
        wrong_split = deepcopy(base)
        wrong_split['responses'][0] = self.submission('held_out')['responses'][0]
        variants.append(wrong_split)
        authority = deepcopy(base)
        authority['qualification'] = 'DEVICE_QUALIFIED'
        variants.append(authority)
        for value in variants:
            with self.assertRaises(ValueError):
                corpus.grade(value)
        with self.assertRaises(ValueError):
            corpus.grade(base, 'held_out')

    def test_boolean_float_and_missing_value_do_not_equal_a_required_integer(self):
        answers = self.submission()
        first = answers['responses'][0]
        self.assertEqual({'total_pages': 5}, first['result'])
        for value in (True, 5.0, None, '5'):
            first['result'] = {'total_pages': value}
            result = corpus.grade(answers)
            self.assertEqual('FAILED', result['cases'][0]['status'])

    def test_explicit_abstention_keeps_the_denominator_and_does_not_invent_confidence(self):
        answers = self.submission()
        answers['responses'][0].update(result=None, abstained=True)
        answers['responses'][1]['confidence'] = .8
        answers['candidate_label'] = 'Operator supplied model name'
        result = corpus.grade(answers)
        self.assertEqual('ABSTAINED', result['cases'][0]['status'])
        self.assertIsNone(result['cases'][0]['correct'])
        self.assertIsNone(result['cases'][0]['confidence'])
        self.assertEqual(.8, result['cases'][1]['confidence'])
        self.assertEqual((120, 120, 119, 1), tuple(result['totals'][key] for key in ('planned', 'submitted', 'answered', 'abstained')))
        self.assertEqual(119 / 120, result['totals']['contract_accuracy'])
        self.assertEqual('Operator supplied model name', result['candidate_label'])
        self.assertFalse(result['candidate_identity_verified'])

    def test_invalid_confidence_and_ambiguous_abstention_cannot_enter_quality_reports(self):
        for change in ({'confidence': True}, {'confidence': -0.1}, {'confidence': 1.1}, {'confidence': float('nan')},
                       {'confidence': float('inf')}, {'confidence': 10 ** 309}, {'confidence': -(10 ** 309)},
                       {'abstained': 1}, {'abstained': True},
                       {'abstained': True, 'result': None, 'confidence': .9}):
            with self.subTest(change=change):
                answers = self.submission()
                answers['responses'][0].update(change)
                with self.assertRaises(ValueError):
                    corpus.grade(answers)

    def test_grade_uses_one_fixture_snapshot_for_packet_identity_and_expected_answers(self):
        original = corpus.corpus()
        answers = self.submission()
        first = answers['responses'][0]
        changed = deepcopy(original)
        next(row for row in changed['cases'] if row['id'] == first['id'])['expected'] = {'different_snapshot': True}
        first['result'] = {'different_snapshot': True}
        with patch.object(corpus, 'corpus', side_effect=[original, changed]) as source:
            result = corpus.grade(answers)
        self.assertEqual('FAILED', result['cases'][0]['status'])
        self.assertEqual(answers['packet_digest'], result['packet_digest'])
        source.assert_called_once_with()

    def test_corpus_mutations_cannot_pad_families_with_duplicate_tasks_or_move_holdouts(self):
        for mutation in ('duplicate', 'split', 'owner'):
            value = corpus.corpus()
            if mutation == 'duplicate':
                value['cases'][1].update(request=value['cases'][0]['request'], context=value['cases'][0]['context'])
            elif mutation == 'split':
                value['cases'][0]['split'] = 'held_out'
            else:
                value['cases'][0]['production_owners'] = ['../outside']
            with self.assertRaises(ValueError):
                corpus.validate(value)

    def test_json_parser_rejects_duplicate_keys_and_nonfinite_numbers(self):
        for text in ('{"result":1,"result":2}', '{"confidence":NaN}', '{"confidence":Infinity}'):
            with self.assertRaises(ValueError):
                corpus.parse_json(text)

    def test_deep_bounded_json_is_rejected_as_invalid_input_instead_of_escaping_recursion_errors(self):
        text = '{"deep":' + '[' * 20_000 + '0' + ']' * 20_000 + '}'
        self.assertLess(len(text.encode('utf-8')), 64 * 1024)
        with self.assertRaises(ValueError):
            corpus.parse_json(text)

    def test_surrogate_labels_and_results_are_rejected_before_output_serialization(self):
        for location in ('candidate_label', 'result'):
            answers = self.submission()
            if location == 'candidate_label':
                answers['candidate_label'] = '\ud800'
            else:
                answers['responses'][0]['result'] = {'text': '\ud800'}
            with self.subTest(location=location), self.assertRaises(ValueError):
                corpus.grade(answers)
        for text in ('{"candidate_label":"\\ud800"}', '{"result":{"text":"\\ud800"}}'):
            with self.subTest(parsed=text), self.assertRaises(ValueError):
                corpus.parse_json(text)
        self.assertEqual({'label': '\U0001f600'}, corpus.parse_json('{"label":"\\ud83d\\ude00"}'))

    def test_existing_cli_exports_and_grades_without_opening_a_gateway_or_dispatching_a_model(self):
        from benchmarks import product_cli
        parser = argparse.ArgumentParser()
        product_cli.configure(parser.add_subparsers(dest='command', required=True))

        def forbidden(*args, **kwargs):
            self.fail('Synthetic corpus commands must not open a Gateway or dispatch work')

        packet = product_cli.execute(parser.parse_args(['architecture-packet']), forbidden, forbidden, forbidden)
        self.assertEqual('development', packet['split'])
        self.assertEqual(120, len(packet['cases']))
        payload = self.submission()
        args = parser.parse_args(['architecture-grade', '--responses', 'supplied.json'])
        result = product_cli.execute(args, forbidden, forbidden, lambda path, maximum: json.dumps(payload))
        self.assertEqual(120, result['totals']['passed'])
        self.assertEqual('NOT_QUALIFIED', result['qualification'])
