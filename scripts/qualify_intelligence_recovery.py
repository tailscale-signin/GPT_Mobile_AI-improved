#!/usr/bin/env python3
"""Validate retained incident fixtures and summarize matched recovery observations.

This is an evidence reader, not a run owner or a release approval. Host injections,
operator device captures and live-provider observations stay separate. Existing
artifact, device, Gateway and release validators retain qualification authority.
"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import statistics

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / 'app/src/test/resources/intelligence-recovery/incident-corpus-v1.json'
COHORT_FIELDS = ('source_sha', 'campaign_id', 'corpus_sha256', 'model_hash', 'route_hash', 'accepted_policy_hash', 'observation_kind')
OBSERVATION_KINDS = {'HOST_FAULT_INJECTION', 'PHYSICAL_DEVICE_CAPTURE', 'WINDOWS_GATEWAY_CAPTURE', 'LIVE_PROVIDER_CAPTURE'}
OUTCOMES = {'SUCCESS', 'PARTIAL', 'WAITING', 'FAILED', 'CANCELLED'}
INVARIANTS = ('private_data_leaked', 'unsafe_duplicate_mutation', 'deadline_reset', 'stale_owner_release')


def load_case_manifest(path):
    raw = Path(path).read_bytes()
    if len(raw) > 128 * 1024:
        raise ValueError('Case manifest exceeds its bounded allowance')
    manifest = json.loads(raw)
    cases = manifest.get('case_ids')
    if manifest.get('schema') != 'gptmobile.recovery-case-manifest.v1' or manifest.get('observation_kind') not in OBSERVATION_KINDS:
        raise ValueError('Unknown case manifest or observed environment')
    if not isinstance(cases, list) or not cases or len(cases) > 1000:
        raise ValueError('A bounded fixed case denominator is required')
    if any(not isinstance(case, str) or not re.fullmatch(r'[a-z0-9-]{1,100}', case) for case in cases) or len(set(cases)) != len(cases):
        raise ValueError('Case identities must be bounded and unique')
    return manifest


def load_corpus(path=CORPUS):
    raw = Path(path).read_bytes()
    if len(raw) > 512 * 1024:
        raise ValueError('Incident corpus exceeds its bounded fixture allowance')
    document = json.loads(raw)
    incidents = document.get('incidents', [])
    if document.get('schema') != 'gptmobile.recovery-incident-corpus.v1' or len(incidents) != 16:
        raise ValueError('The original sixteen-incident cohort is required')
    if {row.get('issue') for row in incidents} != set(range(3739, 3755)):
        raise ValueError('Missing, duplicate or foreign incident fixture')
    for row in incidents:
        body = row.get('original_body')
        if not isinstance(body, str) or hashlib.sha256(body.encode()).hexdigest() != row.get('original_body_sha256'):
            raise ValueError('Original issue body changed without matching its retained identity')
        if row.get('synthetic') is not False or not isinstance(row.get('reported'), dict):
            raise ValueError('An incident report cannot be replaced by a synthetic reproduction')
        report = row['reported']
        if report.get('commit') != 'd971e5c7d9330bb41700c875a39417d3cb4baa1c' or report.get('build') != 153:
            raise ValueError('Report source identity was replaced by candidate source identity')
        # Rendered issues contain an exact JSON attachment. Never fill missing dispatch or cause facts.
        json_blocks = re.findall(r'```(?:json)?\s*\n(.*?)\n```', body, flags=re.DOTALL)
        json_blocks += [line.strip() for line in body.splitlines() if line.lstrip().startswith('{')]
        retained = []
        for block in json_blocks:
            try:
                retained.append(json.loads(block))
            except (ValueError, TypeError):
                continue
        if report not in retained:
            raise ValueError('Parsed fixture does not equal the original issue attachment')
    return document, hashlib.sha256(raw).hexdigest()


def _number(value, field):
    if value is None:
        return None
    if type(value) not in (int, float) or not math.isfinite(value) or value < 0:
        raise ValueError('Invalid observed ' + field)
    return value


def summarize(rows, *, expected_sha, expected_corpus, expected_case_ids, expected_observation_kind=None):
    if not re.fullmatch(r'[a-f0-9]{40}', expected_sha):
        raise ValueError('An exact source commit is required')
    if not isinstance(rows, list) or len(rows) > 10000:
        raise ValueError('A bounded list of observations is required')
    expected = set(expected_case_ids)
    if not expected or len(expected) != len(expected_case_ids):
        raise ValueError('A fixed unique case denominator is required')
    seen, cohorts, counts, latencies, costs, violations = set(), set(), {key: 0 for key in OUTCOMES}, [], [], []
    first_pass = recovered = 0
    for row in rows:
        if not isinstance(row, dict) or row.get('schema') != 'gptmobile.recovery-trial.v1':
            raise ValueError('Unknown trial schema')
        case = row.get('case_id')
        if case not in expected or case in seen:
            raise ValueError('Foreign or repeated case changes the fixed denominator')
        seen.add(case)
        if row.get('source_sha') != expected_sha or row.get('corpus_sha256') != expected_corpus:
            raise ValueError('Trial does not belong to the selected source and incident corpus')
        for field in ('model_hash', 'route_hash', 'accepted_policy_hash'):
            if not re.fullmatch(r'[a-f0-9]{64}', str(row.get(field, ''))):
                raise ValueError('Missing matched ' + field)
        campaign = row.get('campaign_id')
        if not isinstance(campaign, str) or not re.fullmatch(r'[A-Za-z0-9_.-]{1,100}', campaign):
            raise ValueError('A bounded campaign identity is required')
        if row.get('observation_kind') not in OBSERVATION_KINDS:
            raise ValueError('Observed environment is unknown')
        if expected_observation_kind is not None and row['observation_kind'] != expected_observation_kind:
            raise ValueError('Trial environment does not match its case manifest')
        cohorts.add(tuple(row.get(key) for key in COHORT_FIELDS))
        if len(cohorts) > 1:
            raise ValueError('Different model, route, policy or observation environments cannot be pooled')
        outcome = row.get('completion')
        if outcome not in OUTCOMES:
            raise ValueError('Unknown completion state')
        attempts, recoveries = row.get('attempt_count'), row.get('recovery_count')
        if type(attempts) is not int or not 1 <= attempts <= 1000 or type(recoveries) is not int or not 0 <= recoveries <= attempts:
            raise ValueError('Observed attempt and recovery counts are required')
        for field in INVARIANTS + ('answer_persisted', 'side_effects_settled'):
            if type(row.get(field)) is not bool:
                raise ValueError('Missing observation is not a false or passing ' + field)
        failed_invariants = [field for field in INVARIANTS if row[field]]
        if outcome == 'SUCCESS' and (not row['answer_persisted'] or not row['side_effects_settled']):
            failed_invariants.append('UNSUPPORTED_SUCCESS')
        if failed_invariants:
            violations.append({'case_id': case, 'violations': failed_invariants})
            outcome = 'FAILED'
        counts[outcome] += 1
        if outcome == 'SUCCESS':
            if attempts == 1 and recoveries == 0:
                first_pass += 1
            else:
                recovered += 1
        for field, target in (('latency_ms', latencies), ('cost_usd', costs)):
            value = _number(row.get(field), field)
            if value is not None:
                target.append(value)
    denominator = len(expected)
    return {
        'schema': 'gptmobile.recovery-measurements.v1',
        'source_sha': expected_sha,
        'corpus_sha256': expected_corpus,
        'qualification': 'RECORDED_OBSERVATIONS_ONLY_NOT_RELEASE_APPROVAL',
        'cohort': dict(zip(COHORT_FIELDS, next(iter(cohorts)))) if cohorts else None,
        'denominator': denominator,
        'observed_cases': len(seen),
        'missing_cases': sorted(expected - seen),
        'first_pass_success': first_pass,
        'recovered_success': recovered,
        'completion_counts': counts,
        'first_pass_rate': first_pass / denominator,
        'recovered_rate': recovered / denominator,
        'completion_rate': (first_pass + recovered) / denominator,
        'latency_ms': {'observed': len(latencies), 'median': statistics.median(latencies) if latencies else None},
        'cost_usd': {'observed': len(costs), 'observed_total': sum(costs) if costs else None, 'complete': len(costs) == denominator},
        'invariant_violations': violations,
        'original_incident_reproduced': 'NOT_ESTABLISHED_BY_THIS_SUMMARY',
        'performance_improvement': 'REQUIRES_MATCHED_BASELINE_AND_CANDIDATE',
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--corpus', type=Path, default=CORPUS)
    parser.add_argument('--trials', type=Path)
    parser.add_argument('--source-sha')
    parser.add_argument('--case-manifest', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    corpus, digest = load_corpus(args.corpus)
    result = {'corpus_sha256': digest, 'retained_reports': len(corpus['incidents']), 'runtime_reproductions': 'NOT_RUN'}
    if args.trials:
        if not args.source_sha or not args.case_manifest:
            parser.error('--trials requires --source-sha and --case-manifest')
        if args.trials.stat().st_size > 8 * 1024 * 1024:
            parser.error('Trial input exceeds its bounded allowance')
        manifest = load_case_manifest(args.case_manifest)
        result = summarize(json.loads(args.trials.read_text()), expected_sha=args.source_sha, expected_corpus=digest,
                           expected_case_ids=manifest['case_ids'], expected_observation_kind=manifest['observation_kind'])
    rendered = json.dumps(result, indent=2) + '\n'
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered)
    print(rendered, end='')


if __name__ == '__main__':
    main()
