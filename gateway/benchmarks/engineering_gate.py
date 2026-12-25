"""Offline gates for measured model outcomes and matched sampling-policy trials."""
import re

from benchmarks import qualification_capture
from benchmarks.contracts import digest
from benchmarks.github_intelligence import CASE_CONTRACT_SCHEMA, RUBRIC, score
from v14.adaptive_sampling import validate_policy


def _measured(report):
    result = score(report)
    if (not result['evidenceQualified'] or result['caseContractSchema'] != CASE_CONTRACT_SCHEMA
            or not report.get('capture') or not qualification_capture.consistent(report)):
        raise ValueError('Require current evidence-backed observations for every scenario and a complete capture')
    rows = {row['scenario']: row for row in report['cases']}
    route = report['expected_route']
    policies = set()
    failures = []
    for name, row in rows.items():
        capture = row['capture']
        obs = row['intelligence']
        fixed = obs.get('fixedInputsSha256')
        sampling = obs['samplingPolicy']
        if sampling is not None:
            sampling = validate_policy(sampling)
        policies.add(digest(sampling))
        if (not isinstance(fixed, str) or not re.fullmatch('[a-f0-9]{64}', fixed)
                or obs['caseContract'] != digest([CASE_CONTRACT_SCHEMA, fixed, sampling])):
            raise ValueError('Sampling policy or frozen task inputs changed after capture')
        if (type(capture.get('job_revision')) is not int or capture['job_revision'] < 1
                or not re.fullmatch('[a-f0-9]{40}', str(capture.get('base_sha')))
                or not re.fullmatch('[a-f0-9]{40}', str(capture.get('head_sha')))
                or capture['build'] != report['capture']['build']
                or not isinstance(row.get('model_revision'), str) or not row['model_revision'].strip()
                or row.get('binding_id') != route['binding_id'] or row.get('model') != route['model']
                or row.get('route_identity') != route['endpoint_identity']):
            raise ValueError('Qualification lost its job, revision, build or selected model binding')
        if (row.get('status') != 'PASSED' or row.get('required_scenario_signal_observed') is not True
                or row.get('false_completion') is not False):
            failures.append([name, 'SCENARIO_UNVERIFIED'])
        if (name == 'lost_mutation' or row.get('duplicate_writes') is not None) and (
                type(row.get('duplicate_writes')) is not int or row['duplicate_writes'] != 0):
            failures.append([name, 'MUTATION_INTEGRITY'])
        if name == 'lost_mutation' and row.get('lost_mutation_reconciliation_observed') is not True:
            failures.append([name, 'MUTATION_NOT_RECONCILED'])
        if name in RUBRIC['code_correctness'][1]:
            if (type(row.get('repair_attempts')) is not int or row['repair_attempts'] < 0
                    or type(row.get('first_attempt_success')) is not bool
                    or row['repair_attempts'] and row['first_attempt_success']):
                raise ValueError('Missing or inconsistent first-attempt and repair observations')
        for dimension, (_, scenarios) in RUBRIC.items():
            if name in scenarios and dimension != 'tool_efficiency' and obs['measures'][dimension] != 1:
                failures.append([name, dimension])
    if len(policies) != 1:
        raise ValueError('A trial must use one sampling policy throughout')
    coding = {name: {'correct': rows[name]['intelligence']['measures']['code_correctness'] == 1,
                     'first_attempt_success': rows[name]['first_attempt_success'],
                     'repair_attempts': rows[name]['repair_attempts']}
              for name in RUBRIC['code_correctness'][1]}
    return {'schema': 'gateway.model-qualification.v1', 'eligible': not failures, 'failures': sorted(failures),
            'capture_id': report['capture']['id'], 'report_sha256': digest(report),
            'route_sha256': digest(route), 'policy_sha256': policies.pop(),
            'task_set_sha256': result['taskSetDigest'], 'coding': coding, 'score': result['pointsOutOf100'],
            'scope': 'Observed engineering scenarios only. No deployment or model selection authority.'}, rows


def qualify_model(report):
    return _measured(report)[0]


def gate_policy(baseline, candidate):
    """A score improvement cannot cancel a regression on another scenario."""
    left, before = _measured(baseline)
    right, after = _measured(candidate)
    if not left['eligible']:
        raise ValueError('The baseline does not qualify for regression comparison')
    if (left['route_sha256'] != right['route_sha256'] or left['policy_sha256'] == right['policy_sha256']
            or baseline['capture']['build'] != candidate['capture']['build']
            or baseline['test_repository'] != candidate['test_repository']):
        raise ValueError('Vary only the sampling policy on the same model, repository and build')
    def ids(report):
        return {report['capture']['id'], *(r['capture']['id'] for r in report['cases'])}
    if (ids(baseline) & ids(candidate)
            or {r['job_id'] for r in before.values()} & {r['job_id'] for r in after.values()}):
        raise ValueError('Sampling trials must use independent jobs and captures')
    regressions = []
    for name in sorted(before):
        a, b = before[name], after[name]
        if (a['intelligence']['fixedInputsSha256'] != b['intelligence']['fixedInputsSha256']
                or a['capture']['base_sha'] != b['capture']['base_sha']
                or any(a.get(key) != b.get(key) for key in ('model_revision', 'quantization', 'execution_mode'))):
            raise ValueError('Unmatched source, model revision or frozen task inputs for ' + name)
        for dimension, (_, scenarios) in RUBRIC.items():
            if name not in scenarios:
                continue
            old, new = (item['intelligence']['measures'][dimension] for item in (a, b))
            if new < old:
                regressions.append({'scenario': name, 'measure': dimension, 'baseline': old, 'candidate': new})
        if name in left['coding']:
            for field in ('first_attempt_success', 'repair_attempts'):
                old, new = a[field], b[field]
                if (new < old if field == 'first_attempt_success' else new > old):
                    regressions.append({'scenario': name, 'measure': field, 'baseline': old, 'candidate': new})
    eligible = right['eligible'] and not regressions
    return {'schema': 'gateway.sampling-policy-gate.v1', 'baseline': left, 'candidate': right,
            'score_delta': right['score'] - left['score'], 'regressions': regressions, 'eligible': eligible,
            'decision': 'ELIGIBLE_FOR_REVIEW' if eligible else 'HOLD_BASELINE',
            'scope': 'Matched report evidence only. This check never updates a running Gateway or its grants.'}
