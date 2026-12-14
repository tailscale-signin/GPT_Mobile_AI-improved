#!/usr/bin/env python3
"""Compare fixed Research cases using observed outcomes and existing recovery validation.

This reader performs no model calls. Host injections, device captures and Gateway
captures remain different cohorts. Missing money is unknown, never zero. A valid
comparison is descriptive evidence, not Android qualification or release approval.
"""
import argparse
import hashlib
import json
from pathlib import Path

from qualify_intelligence_recovery import COHORT_FIELDS, summarize

ROOT = Path(__file__).resolve().parents[1]
CASES = ROOT / 'app/src/test/resources/research-intelligence/replay-cases-v1.json'


def load_cases(path=CASES):
    raw = Path(path).read_bytes()
    if len(raw) > 128 * 1024:
        raise ValueError('Case manifest exceeds its bounded allowance')
    document = json.loads(raw)
    rows = document.get('cases', [])
    identifiers = [row.get('case_id') for row in rows]
    if document.get('schema') != 'gptmobile.research-replay-cases.v1' or not rows or len(rows) > 1000:
        raise ValueError('Unsupported Research case manifest')
    if len(set(identifiers)) != len(rows) or any(not isinstance(value, str) or not value for value in identifiers):
        raise ValueError('Duplicate or missing fixed case identity')
    if any(row.get('synthetic_fixture') is not True or not row.get('acceptance') or not row.get('regression_owner') for row in rows):
        raise ValueError('Replay fixtures must be distinguished from raw incident reports')
    return document, hashlib.sha256(raw).hexdigest()


def compare(baseline, candidate, *, baseline_sha, candidate_sha, case_ids, corpus_sha256, observation_kind):
    if baseline_sha == candidate_sha:
        raise ValueError('A baseline and candidate require distinct exact revisions')
    def validate(rows, sha):
        if not rows:
            raise ValueError('An empty run is not a benchmark')
        result = summarize(rows, expected_sha=sha, expected_corpus=corpus_sha256,
                           expected_case_ids=case_ids, expected_observation_kind=observation_kind)
        if result['missing_cases']:
            raise ValueError('Incomplete fixed denominator cannot establish improvement')
        return result
    before, after = validate(baseline, baseline_sha), validate(candidate, candidate_sha)
    matched = [field for field in COHORT_FIELDS if field != 'source_sha']
    if any(before['cohort'][field] != after['cohort'][field] for field in matched):
        raise ValueError('Case corpus, campaign, model, route, policy and observation kind must match')
    # Compare per-case observations, not medians from different missing subsets.
    old = {row['case_id']: row for row in baseline}
    new = {row['case_id']: row for row in candidate}
    pairs = {}
    for field in ('latency_ms', 'cost_usd'):
        available = [case for case in case_ids if old[case].get(field) is not None and new[case].get(field) is not None]
        pairs[field] = {
            'observed_pairs': len(available), 'denominator': len(case_ids),
            'delta_total': sum(new[case][field] - old[case][field] for case in available) if available else None,
            'complete': len(available) == len(case_ids)
        }
    violations = before['invariant_violations'] + after['invariant_violations']
    return {
        'schema': 'gptmobile.research-comparison.v1',
        'baseline': before, 'candidate': after, 'paired_metrics': pairs,
        'useful_completion_delta': after['completion_rate'] - before['completion_rate'],
        'comparison_valid': not violations,
        'performance_claim_permitted': observation_kind != 'HOST_FAULT_INJECTION' and not violations,
        'limitations': 'Recorded matched cases only. No population-level significance, unseen quality, Android acceptance or release approval is inferred.'
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cases', type=Path, default=CASES)
    parser.add_argument('--baseline', type=Path)
    parser.add_argument('--candidate', type=Path)
    parser.add_argument('--baseline-sha')
    parser.add_argument('--candidate-sha')
    parser.add_argument('--observation-kind')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    document, digest = load_cases(args.cases)
    result = {'case_ids': [row['case_id'] for row in document['cases']], 'corpus_sha256': digest,
              'runtime_reproductions': 'NOT_RUN', 'matched_benchmark': 'NOT_RUN'}
    if args.baseline or args.candidate:
        if not all((args.baseline, args.candidate, args.baseline_sha, args.candidate_sha, args.observation_kind)):
            parser.error('Comparisons require both observations, exact revisions and observation kind')
        def read(path):
            if path.stat().st_size > 8 * 1024 * 1024:
                raise ValueError('Observed trials exceed bounded allowance')
            return json.loads(path.read_text())
        result = compare(read(args.baseline), read(args.candidate), baseline_sha=args.baseline_sha,
                         candidate_sha=args.candidate_sha, case_ids=result['case_ids'], corpus_sha256=digest,
                         observation_kind=args.observation_kind)
    text = json.dumps(result, indent=2) + '\n'
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(text)
    print(text, end='')


if __name__ == '__main__':
    main()
