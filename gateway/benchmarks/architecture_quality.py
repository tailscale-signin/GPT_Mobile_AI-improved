"""Descriptive task-family quality and confidence reports for frozen synthetic packets.

Every outcome is recomputed by the deterministic contract grader. Supplied model
labels and probabilities remain unverified metadata. This module performs no
model invocation, code execution, credential access or external action.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from benchmarks import architecture_corpus
from benchmarks.contracts import digest

SCHEMA = 'gateway.architecture-quality.v1'
COMPARISON = 'gateway.architecture-quality-comparison.v1'
MAX_SUBMISSION_BYTES = architecture_corpus.MAX_SUBMISSION_BYTES
LIMITATIONS = (
    'Contract correctness is recomputed from public synthetic fixtures, not inferred from candidate self-reports.',
    'Confidence is an optional candidate-reported probability; descriptive reliability bins do not establish calibrated confidence on new real tasks.',
    'A public held-out split is separated from development, but is not an uncontaminated private evaluation.',
    'Missing cases, missing probabilities and explicit abstentions remain separate; none is silently counted as a correct answer or zero cost.',
    'These reports establish no live provider identity, production execution, human usefulness, handset performance or release qualification.',
)


def _metrics(rows):
    planned = len(rows)
    answered = [row for row in rows if row['status'] in ('PASSED', 'FAILED')]
    passed = sum(row['status'] == 'PASSED' for row in rows)
    failed = sum(row['status'] == 'FAILED' for row in rows)
    abstained = sum(row['status'] == 'ABSTAINED' for row in rows)
    missing = sum(row['status'] == 'NOT_RUN' for row in rows)
    probabilities = [row for row in answered if row['confidence'] is not None]
    bins = []
    for index in range(10):
        members = [row for row in probabilities if min(9, int(row['confidence'] * 10)) == index]
        count = len(members)
        mean = sum(row['confidence'] for row in members) / count if count else None
        accuracy = sum(row['correct'] for row in members) / count if count else None
        bins.append({'lower': index / 10, 'upper': (index + 1) / 10,
                     'upper_inclusive': index == 9, 'count': count,
                     'mean_reported_confidence': mean, 'observed_contract_accuracy': accuracy,
                     'absolute_gap': abs(mean - accuracy) if count else None})
    count = len(probabilities)
    return {
        'planned': planned, 'submitted': planned - missing, 'answered': len(answered),
        'passed': passed, 'failed': failed, 'abstained': abstained, 'not_run': missing,
        'submitted_coverage': (planned - missing) / planned if planned else None,
        'answer_coverage': len(answered) / planned if planned else None,
        'abstention_rate': abstained / planned if planned else None,
        'complete_contract_accuracy': passed / planned if planned and not missing else None,
        'selective_answer_accuracy': passed / len(answered) if answered else None,
        'selective_failure_rate': failed / len(answered) if answered else None,
        'confidence_supplied': count, 'confidence_missing': len(answered) - count,
        'confidence_coverage_of_answers': count / len(answered) if answered else None,
        'brier_score': sum((row['confidence'] - int(row['correct'])) ** 2 for row in probabilities) / count if count else None,
        'weighted_bin_error': sum(row['count'] * row['absolute_gap'] for row in bins if row['count']) / count if count else None,
        'confidence_bins': bins,
        'confidence_evidence': 'NOT_MEASURED' if not count else 'DESCRIPTIVE_PARTIAL' if missing or count != len(answered) else 'DESCRIPTIVE_COMPLETE',
        'model_calibration_qualified': False,
    }


def report(submission, split='held_out'):
    graded = architecture_corpus.grade(submission, split)
    return {
        'schema': SCHEMA, 'corpus_digest': graded['corpus_digest'],
        'packet_digest': graded['packet_digest'], 'submission_digest': graded['submission_digest'],
        'grade_digest': digest(graded), 'split': split,
        'candidate_label': graded['candidate_label'], 'candidate_identity_verified': False,
        'execution_state': 'SUPPLIED_RESPONSES_GRADED', 'production_execution_observed': False,
        'qualification': 'NOT_QUALIFIED', 'reference_comparability': 'MATCHED_SYNTHETIC_CONTRACTS_ONLY',
        'confidence_source': graded['confidence_source'],
        'metric_definitions': {
            'brier_score': 'Mean squared difference between reported probability and deterministic binary contract correctness, over answers that supply confidence.',
            'weighted_bin_error': 'Sum of each nonempty confidence bin\'s absolute mean-confidence versus observed-accuracy gap, weighted by its share of answers with confidence.',
            'selective_answer_accuracy': 'Passed divided by answered; excludes abstentions and missing cases and must be read with answer coverage.',
            'complete_contract_accuracy': 'Passed divided by every planned case, including abstentions; unknown until every case is submitted.',
        },
        'limitations': list(LIMITATIONS),
        'totals': _metrics(graded['cases']),
        'families': {family: _metrics([row for row in graded['cases'] if row['family'] == family])
                     for family in architecture_corpus.FAMILIES},
    }


def compare(baseline, candidate, split='held_out'):
    before = architecture_corpus.grade(baseline, split)
    after = architecture_corpus.grade(candidate, split)
    if any(before[key] != after[key] for key in ('corpus_digest', 'packet_digest', 'split')):
        raise ValueError('Comparison requires one identical frozen corpus, packet and split')
    identities = lambda rows: [(row['id'], row['family'], row['split']) for row in rows]
    if identities(before['cases']) != identities(after['cases']):
        raise ValueError('Comparison case identities or ordering changed between grades')
    # Both grades are recomputed against the same current packet, rather than
    # trusting a caller-provided accuracy, model identity or correctness flag.
    pairs = list(zip(before['cases'], after['cases'], strict=True))

    def metrics(selected):
        comparable = [(left, right) for left, right in selected
                      if left['correct'] is not None and right['correct'] is not None]
        improvements = sum(not left['correct'] and right['correct'] for left, right in comparable)
        regressions = sum(left['correct'] and not right['correct'] for left, right in comparable)
        count = len(comparable)
        return {'planned_pairs': len(selected), 'answered_pairs': count,
                'incomparable_pairs': len(selected) - count,
                'improvements': improvements, 'regressions': regressions,
                'unchanged_pass': sum(left['correct'] and right['correct'] for left, right in comparable),
                'unchanged_fail': sum(not left['correct'] and not right['correct'] for left, right in comparable),
                'paired_accuracy_delta': (improvements - regressions) / count if count else None,
                'paired_coverage': count / len(selected) if selected else None,
                'whole_split_delta': (improvements - regressions) / len(selected) if selected and count == len(selected) else None}

    return {
        'schema': COMPARISON, 'corpus_digest': before['corpus_digest'],
        'packet_digest': before['packet_digest'], 'split': split,
        'baseline_submission_digest': before['submission_digest'],
        'candidate_submission_digest': after['submission_digest'],
        'baseline_label': before['candidate_label'], 'candidate_label': after['candidate_label'],
        'candidate_identities_verified': False, 'production_execution_observed': False,
        'qualification': 'NOT_QUALIFIED', 'reference_comparability': 'MATCHED_SYNTHETIC_CONTRACTS_ONLY',
        'limitations': list(LIMITATIONS) + ['A paired accuracy difference is descriptive; no statistical significance or product equivalence is claimed.'],
        'totals': metrics(pairs),
        'families': {family: metrics([(left, right) for left, right in pairs if left['family'] == family])
                     for family in architecture_corpus.FAMILIES},
    }


def _read(path):
    with Path(path).open('rb') as stream:
        raw = stream.read(MAX_SUBMISSION_BYTES + 1)
    if len(raw) > MAX_SUBMISSION_BYTES:
        raise ValueError('Submission exceeds the bounded input allowance')
    return architecture_corpus.parse_json(raw.decode('utf-8'))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    one = commands.add_parser('report', help='Regrade one exact packet and report family/confidence metrics')
    one.add_argument('--submission', required=True)
    two = commands.add_parser('compare', help='Regrade two submissions against one identical packet')
    two.add_argument('--baseline', required=True)
    two.add_argument('--candidate', required=True)
    for command in (one, two):
        command.add_argument('--split', choices=architecture_corpus.SPLITS, default='held_out')
    args = parser.parse_args(argv)
    try:
        result = report(_read(args.submission), args.split) if args.command == 'report' else compare(_read(args.baseline), _read(args.candidate), args.split)
    except (ValueError, OSError) as error:
        parser.error(str(error))
    print(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
