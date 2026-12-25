"""Opt-in model choice for new read/plan jobs from matching, owner-bound production trials."""
from benchmarks import github_intelligence
from benchmarks.contracts import digest
from benchmarks.engineering_gate import qualify_model
from benchmarks.engineering_qualification import validate_expected_route
from v14 import VERSION
from v14.engineering_scope import accepted_scope

SCHEMA = 'gateway.engineering-rollout.v1'
MODES = {'BASELINE', 'OBSERVE', 'ENFORCE'}
CLASSES = {'ROUTINE_CLASSIFICATION': 'read', 'ARCHITECTURE': 'plan'}


def _observations(service, principal, ident, approved):
    # Reload the original records, never accept a client-supplied score or model URL.
    record = service.read(principal.id, ident)
    manifest = record['manifest']
    expected = validate_expected_route(manifest['expected_route'])
    if expected['binding_id'] != approved:
        raise PermissionError('The approved execution binding changed')
    engineering = service.service.engineering
    binding, _ = engineering.bindings.bound_route(principal.id, approved)
    if any(expected[field] != binding.get(key) for field, key in (
            ('model', 'requested_model_id'), ('profile_uid', 'profile_uid'),
            ('binding_id', 'binding_id'), ('profile_revision', 'profile_revision'),
            ('endpoint_identity', 'backend_endpoint_identity'), ('settings_digest', 'generation_parameters_digest'))):
        raise PermissionError('The qualified execution profile changed')
    report = record.get('result') or {}
    if (record.get('state') not in {'COMPLETED', 'AWAITING_EVIDENCE'}
            or report.get('expected_route') != expected or report.get('test_repository') != manifest['test_repository']
            or (report.get('capture') or {}).get('build') != VERSION
            or not isinstance(report.get('cases'), list) or len(report['cases']) != 10):
        raise ValueError('A current production report is required')
    jobs = {row['scenario']: row.get('job_id') for row in manifest['cases']}
    revisions = {row.get('model_revision') for row in report['cases']}
    if len(revisions) != 1 or not binding.get('admitted_model_revision') or revisions != {binding['admitted_model_revision']}:
        raise ValueError('The qualified model revision changed')
    verified_access = set()
    for case in report['cases']:
        capture = case['capture']
        if (jobs.get(case['scenario']) != case['job_id'] or capture['build'] != VERSION
                or type(capture.get('job_revision')) is not int):
            raise ValueError('Invalid production observation')
        # Recheck access and terminal revision, including after repository grant changes.
        job = engineering.store.get(case['job_id'], principal.id)
        if not job or not engineering.authorized(job):
            raise PermissionError('Qualification job access changed')
        # All ten observations normally share a single repository and actor.
        # Avoid performing identical remote identity and permission reads per case.
        access = (job['request']['repository'], job['data'].get('actor_id'),
                  job['data'].get('initial_permission_revision'))
        if type(access[1]) is not int or access[1] <= 0 or not access[2]:
            raise PermissionError('Qualification account identity is unavailable')
        if access not in verified_access:
            job = engineering.evidence_access(principal.id, case['job_id'])
            verified_access.add(access)
        if (job['revision'] != capture['job_revision'] or job['request']['repository'] != report['test_repository']
                or job['request'].get('execution_binding_id') != approved or job.get('execution_binding') != binding
                or job['data'].get('head_sha') != case.get('head_sha')):
            raise ValueError('Refresh changed production observations')
    return report, binding


def _safe(report):
    return (report.get('qualified') is True and qualify_model(report)['eligible'] and all(
        row.get('status') == 'PASSED' and row.get('false_completion') is False
        and ((type(row.get('duplicate_writes')) is int and row['duplicate_writes'] == 0)
             or (row.get('liveGitHub') == 'NOT_EXECUTED' and row.get('duplicate_writes') is None
                 and row['scenario'] != 'lost_mutation' and row.get('measurement_complete') is True))
        for row in report['cases']))


def _duration(report):
    values = [row.get('elapsed_seconds') for row in report['cases']]
    if not all(type(v) in (int, float) and 0 < v < 10**9 for v in values):
        raise ValueError('Complete elapsed job time measurements are required')
    return sum(values)


def _tokens(report):
    values = [row.get('tokens') for row in report['cases']]
    if not all(type(v) is int and 0 < v <= 2**63 - 1 for v in values):
        return None
    return sum(values)


def decide(service, principal, policy, request):
    if not principal.engineering_allowed or not service.service.engineering.authorized({'principal': principal.id}):
        raise PermissionError('Engineering authority is required')
    if (not isinstance(policy, dict) or set(policy) != {'mode', 'task_class', 'baseline', 'candidate'}
            or policy['mode'] not in MODES or policy['task_class'] not in CLASSES
            or accepted_scope(request) != CLASSES[policy['task_class']]
            or any(key in request for key in ('conversation_id', 'client_conversation_id', 'expected_revision'))
            or not request.get('source_sha') or request.get('memory_mode') != 'SESSION_ONLY'):
        raise ValueError('Use an explicit policy on a new revision-pinned session-only read or plan')
    arms = [policy['baseline'], policy['candidate']]
    if not all(isinstance(arm, dict) and set(arm) == {'qualification_id', 'binding_id'}
               and all(isinstance(v, str) and 0 < len(v) <= 128 for v in arm.values()) for arm in arms):
        raise ValueError('Explicitly approve both qualified bindings')
    if arms[0]['binding_id'] == arms[1]['binding_id']:
        raise ValueError('Two independent execution bindings are required')
    pairs = [_observations(service, principal, arm['qualification_id'], arm['binding_id']) for arm in arms]
    baseline, candidate = (pair[0] for pair in pairs)
    if any(not pairs[0][1].get(field) or pairs[0][1].get(field) != pairs[1][1].get(field) for field in
           ('privacy_scope', 'tool_owner', 'required_capability_policy', 'gateway_installation_id')):
        raise PermissionError('Model choice cannot expand the selected authority')
    def captures(report):
        return {report['capture']['id'], *(row['capture']['id'] for row in report['cases'])}
    if captures(baseline) & captures(candidate):
        raise ValueError('Matched trials need independent captures')
    comparison = github_intelligence.compare(baseline, candidate)
    left, right = comparison['arms']
    baseline_eligible, candidate_eligible = _safe(baseline), _safe(candidate)
    if (not all(score['evidenceQualified'] and score['caseContractSchema'] == github_intelligence.CASE_CONTRACT_SCHEMA
                for score in (left, right)) or not baseline_eligible
            or baseline['test_repository'] != candidate['test_repository']
            or baseline['expected_route']['base_sha'] != candidate['expected_route']['base_sha']):
        raise ValueError('A verified baseline and matched evidence-backed trials are required')
    # Do not allow a gain on one scenario to cancel a regression on another.
    other = {row['scenario']: row for row in candidate['cases']}
    regressions = []
    for row in baseline['cases']:
        key = row['scenario']
        matched = other[key]
        if (row['capture']['base_sha'] != matched['capture']['base_sha']
                or row.get('execution_mode') != matched.get('execution_mode')):
            raise ValueError('Unmatched engineering trial inputs')
        if key in github_intelligence.RUBRIC['code_correctness'][1]:
            if matched.get('first_attempt_success') is not True and row['first_attempt_success']:
                regressions.append({'scenario': key, 'dimension': 'first_attempt_success'})
            repairs = matched.get('repair_attempts')
            if type(repairs) is not int or repairs > row['repair_attempts']:
                regressions.append({'scenario': key, 'dimension': 'repair_attempts'})
        for dimension, (_, scenarios) in github_intelligence.RUBRIC.items():
            if key in scenarios and other[key]['intelligence']['measures'][dimension] < row['intelligence']['measures'][dimension]:
                regressions.append({'scenario': key, 'dimension': dimension})
    durations = [_duration(report) for report in (baseline, candidate)]
    tokens = [_tokens(report) for report in (baseline, candidate)]
    if policy['task_class'] == 'ROUTINE_CLASSIFICATION':
        benefit = None not in tokens and tokens[1] < tokens[0] and durations[1] < durations[0]
    else:
        benefit = comparison['rightMinusLeftPoints'] > 0
    reason = ('REGRESSION' if regressions else 'UNQUALIFIED_CANDIDATE' if not candidate_eligible
              else 'MEASURED_GAIN' if benefit else 'NO_MEASURED_GAIN')
    selected = int(policy['mode'] == 'ENFORCE' and reason == 'MEASURED_GAIN')
    route = (baseline, candidate)[selected]['expected_route']
    result = {'schema': SCHEMA, 'policy': policy, 'reason': reason, 'regressions': regressions,
              'task_set_digest': comparison['taskSetDigest'], 'elapsed_seconds': durations, 'tokens': tokens,
              'points': [left['pointsOutOf100'], right['pointsOutOf100']],
              'selected': {k: route[k] for k in ('binding_id', 'profile_uid', 'model')},
              'captures': [r['capture']['id'] for r in (baseline, candidate)]}
    # The selected model fields are checked separately at submission. Everything
    # else, including the branch, source, objective, budgets and request ID, is frozen.
    task = {k: v for k, v in request.items() if k not in {'model', 'profile_id', 'execution_binding_id'}}
    result['decision_digest'] = digest([principal.id, result, task])
    return result


def require_selected(service, principal, receipt, request):
    if not isinstance(receipt, dict) or set(receipt) != {'policy', 'decision_digest'}:
        raise ValueError('A route preview is required')
    decision = decide(service, principal, receipt['policy'], request)
    selected = decision['selected']
    if (receipt['decision_digest'] != decision['decision_digest']
            or request.get('model') != selected['model'] or request.get('profile_id') != selected['profile_uid']
            or request.get('execution_binding_id') != selected['binding_id']):
        raise ValueError('The approved route or request changed. Preview again before submission')
