"""Read-only, bounded admission checks for producible engineering acceptance.

Host templates may select an acceptance contract for a recognized objective. They
never confer completion: only fresh, revision-bound behavior receipts do that.
"""
import hashlib
import json
import os
import re
from pathlib import Path

from v14.engineering_scope import accepted_scope
from v14.engineering_validation import ValidationPolicyError, load_policy, run_bounded
from v14.execution_binding import ExecutionBindingError
from v14.evidence import criterion_type, verifies_existing_revision


class EngineeringPreflightError(ExecutionBindingError):
    def __init__(self, result):
        blocker = result['blockers'][0]
        super().__init__(blocker['reason_code'], blocker['message'], 412)
        self.result = result


def configuration_status():
    path = os.getenv('GATEWAY_ENGINEERING_VALIDATION_POLICY', '')
    return 'configured_not_verified' if path and Path(path).is_file() else 'missing'


def clause_key(text):
    # Preserve case and spacing in the arguments (including repository paths).
    verb, separator, tail = text.strip().partition(' ')
    return verb.casefold() + separator + tail


def compose_acceptance(intent, templates, objective):
    """Resolve the complete literal task or leave its acceptance unselected.

    Combined objectives are separate from whole-objective aliases. A host must
    enable composition, and each positive directive needs one unique producer
    contract. Retain source IDs, never synthesize passing evidence or grants.
    """
    from v14.engineering_intent import rejection
    index = {}
    for template in templates:
        for term in {clause_key(text) for text in template['objectives']}:
            index.setdefault(term, []).append(template['requirements'])
    provenance = {'schema': 'gateway.clause-acceptance.v1', 'source_sha256': intent['source_sha256'],
                  'bindings': [], 'restrictions': [], 'unresolved': [], 'complete': False}
    requirements = {}
    origins = {}

    def unresolved(row, reason):
        provenance['unresolved'].append({'clause_id': row['id'], 'reason': reason})

    raw = objective.encode('utf-16-le')
    clauses = intent['clauses']
    references = 0
    for pos, row in enumerate(clauses):
        # The intent compiler splits a numbered list marker at the period.
        if (row['kind'] == 'UNINTERPRETED' and re.fullmatch(r'[1-9][0-9]{0,2}\.', row['text'])
                and pos + 1 < len(clauses) and clauses[pos + 1]['kind'] == 'REQUEST'):
            span, following = row['source_span'], clauses[pos + 1]['source_span']
            separator = raw[span['end_exclusive'] * 2:following['start'] * 2].decode('utf-16-le')
            if separator and not separator.strip(' \t'):
                continue
        if row['kind'] == 'PROHIBITION':
            provenance['restrictions'].append(row['id'])
            continue
        if row['kind'] != 'REQUEST' or row.get('negative') or row.get('context_span'):
            unresolved(row, 'NEEDS_EXPLICIT_CONTRACT')
            continue
        text = re.sub(r'^(?:[-*]|[0-9]+[)])\s+', '', row['text'])
        key = clause_key(text)
        matches = index.get(key, [])
        if len(matches) != 1:
            unresolved(row, 'AMBIGUOUS_TEMPLATE' if matches else 'NO_TEMPLATE')
            continue
        selected = matches[0]
        if not isinstance(selected, list) or not 1 <= len(selected) <= 256:
            unresolved(row, 'INVALID_TEMPLATE')
            continue
        ids = [item.get('id') for item in selected if isinstance(item, dict)]
        if (len(ids) != len(selected) or not all(isinstance(i, str) for i in ids)
                or len(set(ids)) != len(ids) or any(origins.get(i, key) != key for i in ids)):
            unresolved(row, 'REQUIREMENT_ID_COLLISION')
            continue
        references += len(ids)
        if references > 256:
            unresolved(row, 'TOO_MANY_BINDINGS')
            continue
        operations = {operation['operation'] for operation in row['operations']}
        has_changes = any(criterion_type(item) == 'SOURCE_CHANGE' for item in selected)
        if (not operations or not operations <= {'SOURCE_CHANGE', 'VERIFY'}
                or ('SOURCE_CHANGE' in operations) != has_changes):
            unresolved(row, 'OPERATION_MISMATCH')
            continue
        targets = {path for operation in row['operations'] if operation['target']['kind'] == 'PATH'
                   for path in operation['target']['values']}
        covered = {path for item in selected if criterion_type(item) == 'SOURCE_CHANGE' for path in item.get('paths', [])}
        if not targets <= covered:
            unresolved(row, 'TARGET_MISMATCH')
            continue
        if any(criterion_type(item) == 'SOURCE_CHANGE' and rejection(intent, 'SOURCE_CHANGE',
                {'kind': 'PATH', 'values': item.get('paths', [])}) for item in selected):
            unresolved(row, 'RESTRICTED_TARGET')
            continue
        for item in selected:
            requirements[item['id']] = item
            origins[item['id']] = key
        provenance['bindings'].append({'clause_id': row['id'], 'source_span': row['source_span'],
                                       'requirement_ids': ids})
    if (intent['analysis_complete'] and not intent['contradictions'] and requirements
            and not provenance['unresolved'] and len(provenance['bindings']) + len(provenance['restrictions']) >= 2):
        return list(requirements.values()), provenance
    return [], provenance


def preflight(request, *, runner=None):
    from v14.engineering import validate_request
    runner = runner or run_bounded
    request = validate_request(request)
    result = {'schema': 'github.engineering-admission.v1', 'ready': False, 'blockers': [],
              'checks': {}, 'acceptance': request.get('acceptance', []),
              'objective_sha256': hashlib.sha256(request['objective'].encode()).hexdigest(),
              'source_sha': request.get('source_sha'), 'github_host': request.get('github_host'), 'execution_owner': 'NOT_ADMITTED',
              'acceptance_source': 'REQUEST', 'coverage_scope': 'Only the listed requirements and mapped behavior tests; model prose and green CI alone are not acceptance evidence.'}

    def block(dependency, code, message, recovery):
        result['checks'][dependency] = 'blocked'
        result['blockers'].append({'dependency': dependency, 'reason_code': code, 'failed_stage': 'admission',
                                   'message': message, 'recovery_action': recovery, 'dispatch_state': 'not_dispatched'})

    from v14.engineering_intent import compile_intent, admission_problems
    result['intent_contract'] = compile_intent(request['objective'])
    for reason in admission_problems(request, result['intent_contract']):
        block('task_intent', reason, 'The accepted request contains conflicting or unresolved restrictions for this engineering route.', 'REVIEW_ORIGINAL_TASK_CONSTRAINTS')
    if result['blockers']:
        return result

    if accepted_scope(request) != 'implement':
        result.update(ready=True, acceptance_source='NOT_REQUIRED_FOR_READ_OR_PLAN')
        return result
    try:
        policy, mirror, image, commands, coverage = load_policy(request['repository'])
        from v14.github_origins import require_policy_origin
        require_policy_origin(policy, request)
    except (OSError, ValueError, KeyError, TypeError) as failure:
        result['validation_policy_state'] = (
            failure.state if isinstance(failure, ValidationPolicyError) else
            'UNREADABLE' if isinstance(failure, OSError) else
            'INVALID_DOCUMENT' if isinstance(failure, (json.JSONDecodeError, UnicodeError)) else 'INVALID_ENTRY')
        block('validation_policy', 'VALIDATION_POLICY_REQUIRED',
              'Configure a valid host-approved validation policy for this repository before implementation.', 'CONFIGURE_VALIDATION_POLICY')
        return result
    result['checks']['validation_policy'] = 'ready'
    result['validation_policy_state'] = 'VALIDATED'
    result['development_environment'] = {'profile': (policy.get('prepared_environment') or {}).get('profile', 'Custom repository'), 'image': image}
    result['workspace_hooks_enabled'] = bool(policy.get('workspace_hooks'))
    result['workspace_terminal_enabled'] = policy.get('workspace_terminal') is True
    result['policy_sha256'] = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    from v14.engineering_release_checks import contract
    result['post_merge_contract'] = contract(policy.get('post_merge'), len(commands))
    from v14.engineering_acceptance import producers as typed_producers
    result['typed_acceptance_producers'] = typed_producers(policy)
    if not result['acceptance'] and request.get('draft_repair'):
        try:
            result['acceptance'] = validate_request(dict(request, acceptance=policy.get('draft_repair_requirements', []))).get('acceptance', [])
        except (ValueError, TypeError, KeyError):
            result['acceptance'] = []
        if result['acceptance']:
            result['acceptance_source'] = 'HOST_DRAFT_REPAIR_CONTRACT'
        else:
            block('acceptance', 'ACCEPTANCE_CONTRACT_REQUIRED',
                  'Supply approved repair requirements or configure draft_repair_requirements in this repository validation policy.', 'DEFINE_ACCEPTANCE_REQUIREMENTS')
    elif not result['acceptance']:
        templates = policy.get('acceptance_templates', [])
        matches = []
        from v14.workspace_guidance import requested_procedure
        _, objective_text = requested_procedure(request['objective'])
        objectives = {' '.join(value.casefold().split()) for value in (objective_text, request['objective'])}
        valid = isinstance(templates, list) and len(templates) <= 32
        for template in templates if valid else []:
            if not isinstance(template, dict) or set(template) != {'objectives', 'requirements'}:
                valid = False
                break
            terms = template['objectives']
            if not isinstance(terms, list) or not 1 <= len(terms) <= 16 or any(not isinstance(term, str) or not 3 <= len(term.strip()) <= 16000 for term in terms):
                valid = False
                break
            if objectives & {' '.join(term.casefold().split()) for term in terms}:
                matches.append(template['requirements'])
        if valid and len(matches) == 1:
            try:
                result['acceptance'] = validate_request(dict(request, acceptance=matches[0])).get('acceptance', [])
                result['acceptance_source'] = 'HOST_OBJECTIVE_TEMPLATE'
            except (ValueError, TypeError, KeyError):
                valid = False
        elif valid and not matches and policy.get('compound_acceptance') is True:
            try:
                proposed, projection = compose_acceptance(result['intent_contract'], templates, request['objective'])
                result['clause_acceptance'] = projection
                if proposed:
                    result['acceptance'] = validate_request(dict(request, acceptance=proposed))['acceptance']
                    result['acceptance_source'] = 'HOST_CLAUSE_TEMPLATES'
            except (KeyError, TypeError, ValueError):
                valid = False
        if not valid or not result['acceptance'] or len(matches) > 1:
            block('acceptance', 'ACCEPTANCE_CONTRACT_REQUIRED',
                  'This objective has no unambiguous testable acceptance contract. Supply explicit requirements or configure one matching host objective template.', 'DEFINE_ACCEPTANCE_REQUIREMENTS')
    allowed_checks = policy.get('allowed_checks', [])
    if not isinstance(allowed_checks, list) or not 1 <= len(allowed_checks) <= 256 or any(not isinstance(name, str) or not 1 <= len(name) <= 400 for name in allowed_checks):
        allowed_checks = []
        block('ci_checks', 'VALIDATION_CHECKS_REQUIRED', 'Declare the exact CI check names supported by this repository validation policy.', 'CONFIGURE_CI_CHECK_MAPPING')
    normalized = []
    if verifies_existing_revision(dict(request, acceptance=result['acceptance'])) and not request.get('adopt_pr'):
        block('source_revision', 'VERIFICATION_PR_REQUIRED',
              'Adopt the exact pull request revision to verify behavior without creating a source change.', 'SELECT_EXACT_PULL_REQUEST')
    for requirement in result['acceptance']:
        if any(name not in allowed_checks for name in requirement['checks']):
            block('ci_checks', 'VALIDATION_CHECK_UNSUPPORTED', 'No approved CI check mapping covers requirement: ' + requirement['id'], 'CONFIGURE_CI_CHECK_MAPPING')
        producers = [item for item in coverage if item['requirement_id'] == requirement['id']]
        expected = requirement.get('evidence') or [{'kind': 'behavior_test', 'name': item['case_id']} for item in producers]
        if criterion_type(requirement) not in {'SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION'}:
            if not expected or not all(any(item['requirement_id'] == requirement['id'] and item['type'] == criterion_type(requirement)
                                          and item['name'] == spec['name'] and item['phase'] == requirement.get('phase', 'PRE_MERGE')
                                          for item in result['typed_acceptance_producers']) for spec in expected):
                block('acceptance', 'TYPED_ACCEPTANCE_PRODUCER_REQUIRED',
                      'This criterion requires its trusted ' + criterion_type(requirement).lower() + ' producer: ' + requirement['id'],
                      'CONFIGURE_TYPED_ACCEPTANCE_PRODUCER')
        elif not expected or any(spec['kind'] != 'behavior_test' or not any(item['case_id'] == spec['name'] for item in producers) for spec in expected):
            block('acceptance', 'ACCEPTANCE_PRODUCER_REQUIRED',
                  'No approved behavior evidence producer covers requirement: ' + requirement['id'], 'CONFIGURE_ACCEPTANCE_MAPPING')
        normalized.append(dict(requirement, evidence=expected))
    result['acceptance'] = normalized
    selected_producers = {(item['id'], criterion_type(item), spec['name'], item.get('phase', 'PRE_MERGE'))
                          for item in normalized for spec in item.get('evidence', [])}
    result['typed_acceptance_producers'] = [item for item in result['typed_acceptance_producers']
        if (item['requirement_id'], item['type'], item['name'], item['phase']) in selected_producers]
    if not any(item['dependency'] == 'acceptance' for item in result['blockers']):
        result['checks']['acceptance'] = 'ready'
    if 'clause_acceptance' in result:
        result['clause_acceptance']['complete'] = bool(normalized) and not any(
            item['dependency'] in ('acceptance', 'ci_checks') for item in result['blockers'])
    head = request.get('source_sha', '')
    if not isinstance(head, str) or not re.fullmatch('[a-f0-9]{40}', head):
        block('source_revision', 'SOURCE_REVISION_REQUIRED', 'Pin the exact source commit before implementation admission.', 'REFRESH_SOURCE_REVISION')
    else:
        try:
            bare = runner(['git', '--git-dir=' + str(mirror), 'rev-parse', '--is-bare-repository'], mirror, 10, maximum=4096)
            commit = runner(['git', '--git-dir=' + str(mirror), 'cat-file', '-e', head + '^{commit}'], mirror, 10, maximum=4096)
            if bare['exit_code'] != 0 or bare.get('output_tail', '').strip() != 'true' or commit['exit_code'] != 0:
                raise ValueError('Pinned mirror unavailable')
            result['checks']['source_revision'] = 'ready'
        except (OSError, ValueError, TimeoutError):
            block('source_revision', 'VALIDATION_REVISION_UNAVAILABLE', 'The approved bare mirror must contain the exact source commit.', 'PROVISION_PINNED_MIRROR')
    try:
        probe = runner(['docker', 'image', 'inspect', image, '--format={{.Id}}'], mirror, 15, maximum=4096)
        if probe['exit_code'] != 0 or not re.fullmatch(r'sha256:[a-f0-9]{64}', probe.get('output_tail', '').strip()):
            raise ValueError('Image unavailable')
        result['checks']['validation_runtime'] = 'ready'
    except (OSError, ValueError, TimeoutError):
        block('validation_runtime', 'VALIDATION_RUNTIME_UNAVAILABLE', 'Start Docker and pre-provision the approved digest-pinned validation image.', 'PROVISION_VALIDATION_RUNTIME')
    if (head and result['checks'].get('source_revision') == 'ready'
            and any(row['reason_code'] == 'ACCEPTANCE_CONTRACT_REQUIRED' for row in result['blockers'])):
        # Discover static test identities even when the default policy has no
        # behavior mappings. Previously the empty coverage guard hid all candidates,
        # leaving a fresh installation with no path forward beyond raw policy JSON.
        # Discovery never executes repository code, grants approval, or admits work.
        from desktop.acceptance_discovery import discover
        approved_cases = {item['case_id'] for item in coverage} if coverage else None
        try:
            # Fresh installs have no approved coverage; keep the read-only discovery
            # within the interactive admission deadline instead of scanning 80 files.
            limits = {} if coverage else {'max_files': 12, 'max_candidates': 48}
            discovery = discover({'mirror': str(mirror)}, source_sha=head,
                                 approved_cases=approved_cases, **limits)
        except (OSError, ValueError, TimeoutError):
            result['acceptance_preparation'] = {'status': 'DISCOVERY_UNAVAILABLE', 'source_sha': head,
                                                'executed': False}
        else:
            mapped = {}
            for item in coverage:
                mapped.setdefault(item['case_id'], set()).add(item['requirement_id'])
            result['acceptance_preparation'] = {
                'status': 'REVIEW_REQUIRED', 'source_sha': head, 'executed': False,
                'allowed_checks': allowed_checks, 'approved_mappings_present': bool(coverage),
                'candidates': [dict(candidate, requirement_ids=sorted(mapped.get(candidate['case_id'], ())))
                               for candidate in discovery['candidates']],
                'truncated': discovery['truncated']}
    result['ready'] = not result['blockers']
    return result
