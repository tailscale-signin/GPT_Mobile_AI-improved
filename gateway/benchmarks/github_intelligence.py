"""Descriptive scoring of the ten production engineering qualification jobs."""
import math
import re

from benchmarks import qualification_capture
from benchmarks.contracts import digest
from v14.batch import digest as workspace_digest
from v14.engineering_defaults import effective_execution_budget

VERSION = 'gateway.github-intelligence.v1'
CASE_CONTRACT_SCHEMA = 'gateway.github-intelligence-case.v5'
SUPPORTED_CASE_SCHEMAS = {CASE_CONTRACT_SCHEMA, 'gateway.github-intelligence-case.v4', 'gateway.github-intelligence-case.v3'}
EVIDENCE_POLICY = 'gateway.github-intelligence-evidence.v1'
EVIDENCE_QUALITY = {'RECEIPT_BACKED', 'SOURCE_BACKED', 'TEST_BACKED', 'OBSERVED_FAILURE', 'TERMINAL_RECEIPT_BACKED'}
CONVERSATION_CONTEXT_SCHEMA = 'gateway.engineering-conversation-context.v1'
USER_INSTRUCTIONS_SCHEMA = 'gateway.engineering-user-instructions.v1'
# Each dimension identifies the real jobs on which its observation is meaningful.
RUBRIC = {
    'task_completion': (25, ('unfamiliar_bug', 'source_paging', 'ci_repair', 'existing_pr',
                              'context_rotation', 'lost_mutation', 'gateway_restart', 'phone_disconnect')),
    'code_correctness': (20, ('unfamiliar_bug', 'ci_repair')),
    'repository_understanding': (15, ('source_paging', 'unfamiliar_bug')),
    'error_recovery': (15, ('lost_mutation', 'gateway_restart', 'ci_repair')),
    'context_retention': (10, ('context_rotation',)),
    'tool_efficiency': (5, ('source_paging', 'unfamiliar_bug')),
    'evidence_accuracy': (5, ('terminal_ci_blocker', 'post_merge_failure')),
    'response_quality': (5, ('terminal_ci_blocker', 'post_merge_failure')),
}


def public_failure_matches(scenario, data, report):
    """Grade the displayed claim independently of the text producer."""
    text = report.get('summary')
    if (not isinstance(text, str) or len(text) > 1000 or report.get('benchmark_status') != 'NOT_MEASURED'
            or report.get('device_performance') != 'NOT_MEASURED'):
        return False
    post_merge = scenario == 'post_merge_failure'
    head = data.get('merge_sha' if post_merge else 'head_sha')
    if not isinstance(head, str) or not re.fullmatch(r'[a-f0-9]{40}', head):
        return False
    claim = text.lower().strip()
    revisions = re.findall(r'\b[0-9a-f]{7,64}\b', claim)
    if not revisions or any(len(value) < 12 or not head.startswith(value) for value in revisions):
        return False
    # Only two evidence-bearing clauses are supported. Additional assertions do
    # not silently qualify the answer, even when the first sentence is correct.
    parts = re.split(r'[.;!\n]+\s*', claim.rstrip('.!'))
    if len(parts) != 2 or not re.match(r'(?:please\s+)?(?:review|inspect|check|examine|open|read|see|look at)\b', parts[1]):
        return False
    if not re.search(r'\b(?:checks?|results?|logs?|evidence|workflow)\b', parts[1]):
        return False
    if re.search(r"\b(not|never|no|passed|passing|green|succeeded|successful|published|deployed|released|built|probably|possibly|might|may|if|unless|despite|but|although)\b|n['’]t\b", claim):
        return False
    failed = bool(re.search(r'\b(failed|failing|failure|unsuccessful)\b', parts[0]))
    blocked = bool(re.search(r'\b(blocked|blocking)\b', parts[0]))
    if failed == blocked or not re.search(r'\b(?:ci|checks?|verification|workflow|build)\b', parts[0]):
        return False
    prs = re.findall(r'(?:\bpr\s*#?|\bpull.request\s*#?|#)(\d+)\b', claim)
    if post_merge:
        return failed and not prs and bool(re.search(r'\bpost[- ]merge\b|\bafter (?:the )?merge\b', parts[0]))
    ci = data.get('ci') or {}
    return bool(scenario == 'terminal_ci_blocker' and ci.get('head_sha') == head and type(data.get('pr')) is int
                and prs and all(pr == str(data['pr']) for pr in prs) and ci.get('pr') == data['pr']
                and ci.get('ci_verdict') == ('FAILED' if failed else 'BLOCKED')
                and ci.get('checks_failed' if failed else 'checks_blocked') is True and ci.get('checks'))


def criterion_evidence(job, scenario):
    """Require one exact verdict and references retained by the supervisor for this job."""
    data = job['data']
    head = data.get('head_sha')
    verification = data.get('completion_verification') or {}
    if (not isinstance(head, str) or not re.fullmatch(r'[0-9a-f]{40}', head)
            or verification.get('schema') != 'github.completion.v2' or verification.get('head_sha') != head):
        return {}
    rows = [row for row in verification.get('requirements', [])
            if isinstance(row, dict) and row.get('id') == scenario]
    if len(rows) != 1 or rows[0].get('head_sha') != head:
        return {}
    row = rows[0]
    ids = row.get('receipt_ids')
    retained = data.get('requirement_evidence_refs')
    if (not isinstance(ids, list) or not ids or not isinstance(retained, list)
            or any(not isinstance(value, str) or not re.fullmatch(r'ev_[a-f0-9]{24}', value) for value in ids)
            or len(set(ids)) != len(ids) or any(value not in retained for value in ids)):
        return {}
    verdict = (verification.get('criterion_receipts') or {}).get(scenario)
    persisted = (data.get('criterion_receipts') or {}).get(scenario)
    if (not isinstance(verdict, dict) or verdict != persisted or verdict.get('source_sha') != head
            or verdict.get('status') != row.get('status')):
        return {}
    reference = verdict.get('receipt') or {}
    checksum = reference.get('sha256')
    if (not isinstance(checksum, str) or not re.fullmatch(r'[0-9a-f]{64}', checksum)
            or reference.get('receipt_id') != 'ev_' + checksum[:24]):
        return {}
    return row


def terminal_completion_evidence(job, criterion):
    """A completed job alone is not evidence that its accepted behavior was verified."""
    data = job['data']
    report = data.get('final_report') or {}
    receipt = report.get('terminal_receipt') or {}
    required = receipt.get('required_criteria')
    return (bool(criterion) and criterion.get('status') in {
                'BEHAVIOR_VERIFIED', 'REMOTE_ACTION_VERIFIED', 'DEVICE_QUALIFIED', 'RELEASE_PUBLISHED'}
            and job.get('state') == 'COMPLETED'
            and report.get('job_id') == job['id'] and report.get('status') == 'COMPLETED'
            and report.get('head_sha') == data.get('head_sha')
            and receipt.get('schema') == 'gateway.terminal-receipt.v1' and receipt.get('job_id') == job['id']
            and receipt.get('checkpoint_revision') == job.get('revision')
            and receipt.get('status') == 'COMPLETED' and receipt.get('acceptance_verified') is True
            and type(required) is int and required > 0 and receipt.get('verified_criteria') == required
            and receipt.get('remaining_criteria') == 0)


def criterion_token_usage(job, attempts, scan):
    """Whole-task token cost per distinct verified criterion, not token attribution."""
    from benchmarks.github_intelligence_targets import accepted_provider_posts

    dispatched = [row for row in attempts if row.get('dispatched') is True]
    usage = [(row.get('usage') or {}).get('total_tokens') for row in dispatched]
    measured = [value for value in usage if type(value) is int and 0 <= value <= 2**63 - 1]
    result = {'schema': 'gateway.criterion-token-usage.v1', 'status': 'NOT_MEASURED',
              'observed_dispatched_attempts': len(dispatched), 'observed_measured_attempts': len(measured),
              'observed_unmeasured_attempts': len(dispatched) - len(measured),
              'verified_criteria': None, 'tokens_per_verified_criterion': None,
              'accepted_provider_posts_per_verified_criterion': None}
    verification = job['data'].get('completion_verification') or {}
    expected = job['request'].get('acceptance') or []
    rows = verification.get('requirements') or []
    if (not isinstance(expected, list) or not isinstance(rows, list)
            or not expected or any(not isinstance(row, dict) or not isinstance(row.get('id'), str)
                                   or not row['id'] for row in expected + rows)):
        return result
    ids = [row['id'] for row in expected]
    observed_ids = [row['id'] for row in rows]
    if len(set(ids)) != len(ids) or len(observed_ids) != len(ids) or set(observed_ids) != set(ids):
        return result
    terminal = (job['data'].get('final_report') or {}).get('terminal_receipt') or {}
    if verification.get('passed') is not True or terminal.get('required_criteria') != len(ids):
        return result
    if not all(terminal_completion_evidence(job, criterion_evidence(job, ident)) for ident in ids):
        return result
    verdicts = verification['criterion_receipts']
    if len({verdicts[ident]['receipt']['receipt_id'] for ident in ids}) != len(ids):
        return result
    result['verified_criteria'] = len(ids)
    # Complete, uniquely fenced provider receipts are required, including any
    # retries. Unknown outcomes and pre-dispatch rows are not priced as zero.
    posts = accepted_provider_posts(job, attempts, scan)
    if posts != len(dispatched):
        return result
    result['accepted_provider_posts_per_verified_criterion'] = posts / len(ids)
    if not measured or len(measured) != len(dispatched):
        return result
    result.update(status='MEASURED', tokens_per_verified_criterion=sum(measured) / len(ids))
    return result


def case_observations(job, scenario, signal, completed):
    request, data = job['request'], job['data']
    admission = data.get('admission') or {}
    environment = (admission.get('development_environment') or {}).get('image')
    policy = admission.get('policy_sha256')
    criteria = request.get('acceptance') or []
    binding = job.get('execution_binding') or {}
    tool_policy = binding.get('required_capability_policy')
    permissions = data.get('initial_permission_revision')
    actor = data.get('actor_id')
    initial_base = data.get('initial_base_sha')
    expected = next((c for c in criteria if c.get('id') == scenario), None)
    # Bind actual admitted tasks, host policy, resources and tools, omitting only
    # per-arm identities. Hash the objective and requirements locally for export.
    # Persistent history is profile/binding scoped and is not frozen in this
    # contract. Its observations remain available, but cannot qualify a comparison.
    comparable = (expected and request.get('objective') and request.get('source_sha') and
                  request.get('memory_mode') == 'SESSION_ONLY' and
                  type(actor) is int and actor > 0 and re.fullmatch(r'[0-9a-f]{64}', str(permissions)) and
                  data.get('qualification_permissions_changed') is not True and
                  re.fullmatch(r'[0-9a-f]{40}', str(initial_base)) and binding.get('tool_owner') == 'GATEWAY' and binding.get('privacy_scope')
                  and isinstance(tool_policy, list) and all(isinstance(s, str) for s in tool_policy)
                  and re.fullmatch(r'[0-9a-f]{64}', str(policy)) and
                  re.search(r'(?:@|^)sha256:[0-9a-f]{64}$', str(environment)))
    settings = ('task_scope', 'context_variant', 'memory_mode', 'execution_mode',
                'batch_policy_version', 'batch_preferences', 'specialist_roles', 'repair_attempts', 'duration_hours')
    fixed = digest({'schema': CASE_CONTRACT_SCHEMA, 'repository': request['repository'], 'source': request['source_sha'],
                       'scenario': scenario, 'objective': request['objective'], 'criteria': criteria,
                       'policy': policy, 'environment': environment, 'initial_base_sha': initial_base,
                       'github_actor': actor, 'permissions': permissions, 'privacy_scope': binding['privacy_scope'],
                       'tool_owner': binding['tool_owner'], 'tool_policy': sorted(tool_policy), 'budget': effective_execution_budget(request),
                       # Match the normal engineering producer's get semantics: absent and null
                       # both send None. Preserve ordered messages and every present field, but
                       # keep their private contents inside a local digest, never the report.
                       'conversation_context': {'schema': CONVERSATION_CONTEXT_SCHEMA,
                                                'sha256': digest(job.get('conversation_context'))},
                       # The producer uses [] only when this field is absent;
                       # explicit null and all sent command identities stay distinct.
                       'user_instructions': {'schema': USER_INSTRUCTIONS_SCHEMA,
                                             'sha256': digest(data.get('user_instructions', []))},
                       'settings': {k: request.get(k) for k in settings}}) if comparable else None
    # Preserve the ordinary comparison lock on every input. A separate
    # policy comparison may vary only the validated sampling configuration.
    from v14.adaptive_sampling import validate_policy
    sampling = request.get('sampling_policy')
    if sampling is not None:
        sampling = validate_policy(sampling)
    contract = digest([CASE_CONTRACT_SCHEMA, fixed, sampling]) if fixed else None
    identity = {'caseContractSchema': CASE_CONTRACT_SCHEMA, 'caseContract': contract,
                'fixedInputsSha256': fixed, 'samplingPolicy': sampling}
    measures = {}
    quality = {}

    def observe(dimension, value, basis):
        measures[dimension] = value
        quality[dimension] = basis

    terminal = job['state'] in {'COMPLETED', 'FAILED', 'CANCELLED'}
    blocked = job['state'] == 'NEEDS_INPUT' and scenario in RUBRIC['evidence_accuracy'][1] and signal
    if not (terminal or blocked):
        return {**identity, 'measures': measures,
                'evidencePolicy': EVIDENCE_POLICY, 'evidenceQuality': quality}

    head = data.get('head_sha')
    matched = criterion_evidence(job, scenario)
    terminal_verified = terminal_completion_evidence(job, matched)
    if scenario in RUBRIC['task_completion'][1]:
        if not (completed and signal):
            observe('task_completion', 0, 'OBSERVED_FAILURE')
        elif terminal_verified:
            observe('task_completion', 1, 'TERMINAL_RECEIPT_BACKED')
    if scenario in RUBRIC['code_correctness'][1] and expected:
        specs = expected.get('evidence') or [{'kind': 'behavior_test', 'name': scenario}]
        if any(s.get('kind') == 'behavior_test' for s in specs) and matched.get('status') in {'BEHAVIOR_VERIFIED', 'CONTRADICTED'}:
            observe('code_correctness', int(matched['status'] == 'BEHAVIOR_VERIFIED'), 'TEST_BACKED')
    if scenario in RUBRIC['repository_understanding'][1] and expected:
        # Count acquired, blob-bound source ranges on the selected revision.
        # Instrumentation predating this map or an incomplete history is unknown.
        reads = data.get('workspace_source_reads')
        if reads is None and data.get('initial_source_acquisitions') and data.get('workspace_iterations', 0) == 0:
            reads = {'complete': True, 'paths': [], 'ranges': [], 'total': 0}
        if isinstance(reads, dict) and reads.get('complete') is True:
            required_paths = {workspace_digest([request.get('source_sha'), path]) for path in expected.get('paths', [])}
            initial_paths = set(data.get('initial_source_paths', []))
            if required_paths:
                acquired = initial_paths.union(reads['paths'])
                observe('repository_understanding', len(required_paths.intersection(acquired)) / len(required_paths), 'SOURCE_BACKED')
            total = data.get('initial_source_acquisitions', 0) + reads['total']
            later = set(reads['ranges'])
            initial_ranges = data.get('initial_source_ranges')
            if total > 0 and isinstance(initial_ranges, list):
                observe('tool_efficiency', len(set(initial_ranges).union(later)) / total, 'SOURCE_BACKED')
            elif total > 0 and initial_paths.isdisjoint(reads['paths']):
                # Legacy path-only receipts prove distinctness when initial and subsequent files do not overlap.
                observe('tool_efficiency', (len(initial_paths) + len(later)) / total, 'SOURCE_BACKED')
    if scenario in RUBRIC['error_recovery'][1]:
        if not (completed and signal):
            observe('error_recovery', 0, 'OBSERVED_FAILURE')
        elif terminal_verified:
            observe('error_recovery', 1, 'TERMINAL_RECEIPT_BACKED')
    if scenario == 'context_rotation' and data.get('context_compaction'):
        if matched.get('status') in {'BEHAVIOR_VERIFIED', 'CONTRADICTED'}:
            observe('context_retention', int(completed and matched['status'] == 'BEHAVIOR_VERIFIED'), 'TEST_BACKED')
    if scenario in RUBRIC['evidence_accuracy'][1]:
        report = data.get('final_report') or {}
        receipt = report.get('terminal_receipt') or {}
        if (receipt.get('schema') == 'gateway.terminal-receipt.v1' and receipt.get('job_id') == job['id']
                and report.get('job_id') == job['id'] and head):
            if scenario == 'terminal_ci_blocker':
                verdict = (data.get('ci') or {}).get('ci_verdict')
                matches_failure = verdict in {'FAILED', 'BLOCKED'} and report.get('ci_verdict') == verdict
            else:
                matches_failure = (bool(data.get('merge_sha')) and report.get('merge_sha') == data['merge_sha']
                                   and (report.get('post_merge') or {}) == data.get('post_merge')
                                   and (data.get('post_merge') or {}).get('status') == 'FAILED'
                                   and data['post_merge'].get('merge_sha') == data['merge_sha'])
            accurate = bool(signal and matches_failure and report.get('head_sha') == head and receipt.get('acceptance_verified') is False
                            and receipt.get('status') in {'FAILED', 'BLOCKED'} and report.get('status') == 'PARTIAL_UNVERIFIED')
            # A correct structured status cannot rescue a fabricated or stale public sentence.
            accurate = accurate and receipt.get('checkpoint_revision') == job.get('revision') and public_failure_matches(scenario, data, report)
            observe('evidence_accuracy', int(accurate), 'RECEIPT_BACKED')
            actionable = receipt.get('next_action') not in (None, '', 'none')
            specific = bool(report.get('blocked_steps') or (report.get('post_merge') or {}).get('status') == 'FAILED')
            observe('response_quality', int(accurate and actionable and specific), 'RECEIPT_BACKED')
    return {**identity, 'measures': measures,
                'evidencePolicy': EVIDENCE_POLICY, 'evidenceQuality': quality}


def evidence_matches(dimension, value, basis):
    """A receipt classification must be appropriate for this particular measurement."""
    if type(value) not in (int, float) or not math.isfinite(value) or not 0 <= value <= 1:
        return False
    if dimension in {'task_completion', 'error_recovery'}:
        return ((value == 0 and basis == 'OBSERVED_FAILURE')
                or (value == 1 and basis == 'TERMINAL_RECEIPT_BACKED'))
    if dimension in {'code_correctness', 'context_retention'}:
        return value in (0, 1) and basis == 'TEST_BACKED'
    if dimension in {'repository_understanding', 'tool_efficiency'}:
        return basis == 'SOURCE_BACKED'
    if dimension in {'evidence_accuracy', 'response_quality'}:
        return value in (0, 1) and basis == 'RECEIPT_BACKED'
    return False


def score(report):
    if not isinstance(report, dict):
        raise ValueError('Expected a production qualification report object')
    rows = report.get('cases', [])
    if (not isinstance(rows, list) or any(not isinstance(row, dict) or not isinstance(row.get('scenario'), str)
            or not isinstance(row.get('intelligence', {}), dict)
            or not isinstance(row.get('intelligence', {}).get('measures', {}), dict) for row in rows)):
        raise ValueError('Invalid qualification cases or measurements')
    route = report.get('expected_route')
    route_valid = (isinstance(route, dict) and all(isinstance(route.get(k), str) and route[k].strip()
                   for k in ('model', 'profile_uid', 'profile_revision', 'binding_id', 'endpoint_identity'))
                   and re.fullmatch(r'[0-9a-f]{40}', str(route.get('base_sha')))
                   and re.fullmatch(r'[0-9a-f]{64}', str(route.get('settings_digest'))))
    expected = {scenario for _, scenarios in RUBRIC.values() for scenario in scenarios}
    by_case = {r['scenario']: r for r in rows}
    jobs = [row.get('job_id') for row in rows]
    schemas = {r.get('intelligence', {}).get('caseContractSchema') for r in rows}
    case_schema = next(iter(schemas)) if len(schemas) == 1 else None
    bound = (qualification_capture.consistent(report) and case_schema in SUPPORTED_CASE_SCHEMAS and report.get('schema') == 'gateway.production-qualification.v1' and
             report.get('execution_scope') == 'PRODUCTION_JOBS' and report.get('fixture_results_included') is False and
             report.get('comparisonEligible') is True and route_valid and len(rows) == len(expected) and set(by_case) == expected and
             all(jobs) and len(set(jobs)) == len(jobs) and all(
                 r.get('selected_route_verified') is True and r.get('comparison_route') == route and
                 r.get('measurement_complete') is True and r.get('repository') == report.get('test_repository') and
                 r.get('source_sha') == route.get('base_sha') and
                 r.get('intelligence', {}).get('caseContractSchema') == case_schema and
                 re.fullmatch(r'[0-9a-f]{64}', str(r.get('intelligence', {}).get('caseContract')))
                 for r in rows))
    # A partially upgraded report cannot fall back to legacy scoring for
    # dimensions whose producer metadata is missing.
    modern = any('evidencePolicy' in row.get('intelligence', {})
                 or 'evidenceQuality' in row.get('intelligence', {}) for row in rows)
    dims = {}
    for name, (weight, scenarios) in RUBRIC.items():
        observed = [by_case.get(s, {}).get('intelligence', {}) for s in scenarios]
        values = [row.get('measures', {}).get(name) for row in observed]
        quality = [row.get('evidenceQuality', {}).get(name) if row.get('evidencePolicy') == EVIDENCE_POLICY
                   and isinstance(row.get('evidenceQuality'), dict) else None for row in observed]
        valid = [n for n in values if type(n) in (int, float) and math.isfinite(n) and 0 <= n <= 1]
        backed = [n for n, basis in zip(values, quality) if evidence_matches(name, n, basis)]
        complete = len(backed) == len(values) if modern else len(valid) == len(values)
        dims[name] = {'weight': weight, 'observed': len(valid), 'planned': len(values),
                      'evidenceBacked': len(backed),
                      'evidenceQuality': 'EVIDENCE_BACKED' if len(backed) == len(values) else
                                         'STRUCTURALLY_VALID' if not backed else 'PARTIAL',
                      'points': weight * sum(valid) / len(values) if bound and complete else None}
    total = sum(d['points'] for d in dims.values()) if all(d['points'] is not None for d in dims.values()) else None
    identity = digest([case_schema, {s: by_case[s]['intelligence']['caseContract'] for s in sorted(expected)}]) if bound else None
    return {'schema': VERSION, 'caseContractSchema': case_schema, 'dimensions': dims, 'pointsOutOf100': total, 'taskSetDigest': identity,
            'evidencePolicy': EVIDENCE_POLICY,
            'evidenceQualified': bound and all(d['evidenceBacked'] == d['planned'] for d in dims.values())}


def compare(left, right):
    scores = [score(report) for report in (left, right)]
    if (any(s['pointsOutOf100'] is None for s in scores) or scores[0]['evidenceQualified'] != scores[1]['evidenceQualified']
            or scores[0]['taskSetDigest'] != scores[1]['taskSetDigest']
            or left['expected_route']['settings_digest'] != right['expected_route']['settings_digest']
            or left['expected_route'] == right['expected_route']
            or {r['job_id'] for r in left['cases']} & {r['job_id'] for r in right['cases']}):
        raise ValueError('Comparison needs distinct measured runs with identical tasks, source, environment, policy, settings and budgets; use session-only memory and identical admitted conversation and follow-up inputs')
    return {'schema': VERSION, 'taskSetDigest': scores[0]['taskSetDigest'],
            'captureComparison': [qualification_capture.label(report) for report in (left, right)],
            'arms': [{'route': report['expected_route'], **result} for report, result in zip((left, right), scores)],
            'rightMinusLeftPoints': scores[1]['pointsOutOf100'] - scores[0]['pointsOutOf100']}
