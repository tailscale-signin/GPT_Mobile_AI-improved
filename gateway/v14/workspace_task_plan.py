"""Dependency-ready work packages bound to accepted criteria and actual evidence.

This plan is an execution aid. It never replaces the final completion/merge gate.
"""
import copy
import hashlib
import re

from v14.execution_binding import fingerprint
from v14.acceptance_dependencies import package_dependencies
from v14.workspace_process import identifier
from v14.workspace_workers import ROLES


def identity(job):
    return fingerprint([job.get('principal'), job['data']['head_sha'], job['request'].get('acceptance', []),
                        job['data'].get('admission', {}).get('policy_sha256')])


def settings_binding(request):
    # Hash the normalized request's execution controls. Exclude mutable job state
    # and user prose. Old jobs retain their original head/acceptance/policy binding.
    keys = ('profile_id', 'model', 'execution_binding_id', 'task_scope', 'duration_hours',
            'repair_attempts', 'execution_budget', 'execution_mode', 'batch_policy_version',
            'batch_preferences', 'context_variant', 'memory_mode', 'sampling_policy',
            'specialist_roles', 'next_action_policy', 'engineering_team_protocol')
    return fingerprint({key: request[key] for key in keys if key in request})


def current_plan(job, plan):
    return (plan['binding'] == identity(job) and
            ('settings_binding' not in plan or plan['settings_binding'] == settings_binding(job['request'])))


def continuation_binding(job):
    from v14.engineering_scope import accepted_scope
    request = job['request']
    # A resumed job consumes the original budget. Other accepted controls still
    # bind the topology, including settings not represented by the model binding.
    controls = {key: value for key, value in request.items()
                if key not in {'execution_budget', 'duration_hours', 'repair_attempts'}}
    return fingerprint([identity(job), accepted_scope(request),
                        {key: request.get(key) for key in ('repository', 'branch', 'base', 'objective',
                                                          'model', 'profile_id', 'execution_binding_id')},
                        settings_binding(controls)])


def valid_continuation(checkpoint, job):
    return (isinstance(checkpoint, dict)
            and set(checkpoint) == {'schema', 'source_job_id', 'head_sha', 'binding', 'items', 'topology_sha256'}
            and checkpoint['schema'] == 'gateway.task-plan-continuation.v1'
            and isinstance(checkpoint['source_job_id'], str) and 1 <= len(checkpoint['source_job_id']) <= 256
            and checkpoint['source_job_id'] != job.get('id')
            and isinstance(checkpoint['head_sha'], str) and re.fullmatch('[a-f0-9]{40}', checkpoint['head_sha']) is not None
            and checkpoint['topology_sha256'] == fingerprint(checkpoint['items']))


def continuation_checkpoint(job):
    """Retain validated dependency topology, never another job's check authority."""
    plan = job['data'].get('workspace_task_plan')
    try:
        fields = ('id', 'requirement_ids', 'depends_on', 'paths', 'role')
        if plan:
            if not current_plan(job, plan):
                return None
            items = [{key: copy.deepcopy(item[key]) for key in fields} for item in plan['items']]
            candidate = job
        else:
            checkpoint = (job.get('resumed_task') or {}).get('task_plan')
            if not valid_continuation(checkpoint, job) or checkpoint['source_job_id'] != job.get('continuation_of'):
                return None
            # A successor can pause before PLAN observes a source revision. Carry
            # the unchanged graph through that pause without presenting its head
            # as a new observation. Fresh PLAN must still check the actual head.
            candidate = dict(job, data=dict(job['data'], head_sha=job['data'].get('head_sha', checkpoint['head_sha'])))
            if (checkpoint['head_sha'] != candidate['data']['head_sha']
                    or checkpoint['binding'] != continuation_binding(candidate)):
                return None
            items = copy.deepcopy(checkpoint['items'])
        # Validate topology without hydrating an offloaded source tree. Actual
        # path ownership is rechecked against fresh repository data at restore.
        accepted = {row['id']: row for row in job['request'].get('acceptance', [])}
        rows = plan_rows(accepted, items, observed_paths=None)
        items = [{key: item[key] for key in fields} for item in rows]
        return {'schema': 'gateway.task-plan-continuation.v1', 'source_job_id': job['id'],
                'head_sha': candidate['data']['head_sha'], 'binding': continuation_binding(candidate),
                'items': items, 'topology_sha256': fingerprint(items)}
    except (KeyError, TypeError, ValueError):
        return None


def restore_continuation(job):
    """Restore the accepted graph only after fresh source/policy selection in PLAN.

    The new job keeps its remaining budget. All prior proof, completion states,
    patch identities and worker ownership stay with the original job.
    """
    checkpoint = (job.get('resumed_task') or {}).get('task_plan')
    if checkpoint is None:
        return None
    data = job['data']
    result = {'state': 'STALE', 'completion_authority': False, 'restored_packages': 0}
    if not valid_continuation(checkpoint, job):
        result['state'] = 'INVALID'
    elif (checkpoint.get('source_job_id') == job.get('continuation_of')
            and checkpoint.get('head_sha') == data.get('head_sha')
            and checkpoint.get('binding') == continuation_binding(job)):
        try:
            existing = data.get('workspace_task_plan')
            if existing is not None:
                # A retried PLAN cannot overwrite instructions accepted by this
                # job or reset progress that it has already independently made.
                result['state'] = 'CURRENT_PLAN_RETAINED' if current_plan(job, existing) else 'STALE'
            else:
                candidate = dict(job, data=dict(data))
                act(candidate, {'action': 'task_plan', 'items': copy.deepcopy(checkpoint['items'])})
                data['workspace_task_plan'] = candidate['data']['workspace_task_plan']
                result.update(state='RESTORED', restored_packages=len(data['workspace_task_plan']['items']))
        except (KeyError, TypeError, ValueError):
            result['state'] = 'INVALID'
    data['task_plan_recovery'] = result
    return result


def unique_receipts(data, retained=()):
    """A content identity may occur repeatedly, but conflicting bodies cannot supply proof."""
    by_id = {}
    for row in data.get('workspace_receipts', []):
        ref = row.get('receipt_sha256')
        if not isinstance(ref, str) or not ref:
            continue
        if ref not in by_id:
            by_id[ref] = row
        elif by_id[ref] != row:
            by_id[ref] = None
    for row in retained:
        ref = row['receipt_sha256']
        if ref not in by_id:
            by_id[ref] = row
        elif by_id[ref] is not None:
            # Indexed rows are encrypted structural projections of the exact
            # original receipt. They cannot override a conflicting live body.
            from v14.workspace_evidence import FIELDS
            if any(by_id[ref].get(key) != row.get(key) for key in FIELDS):
                by_id[ref] = None
    return {ref: row for ref, row in by_id.items() if row is not None}


def receipt_map(job, backend=None, *, references=()):
    from v14.workspace_evidence import check_receipts, lookup_receipts
    retained = check_receipts(backend, job) if backend is not None else []
    if references and backend is not None:
        retained += list(lookup_receipts(backend, job, references).values())
    return unique_receipts(job['data'], retained)


def dependency_order(rows):
    """Canonicalize forward references while preserving an already ordered legacy plan."""
    pending = list(rows)
    ordered, seen = [], set()
    while pending:
        for index, item in enumerate(pending):
            if seen.issuperset(item['depends_on']):
                ordered.append(pending.pop(index))
                seen.add(item['id'])
                break
        else:
            raise ValueError('Task dependencies must be acyclic and refer to packages in this plan')
    return ordered


def status(job, backend=None, *, receipts=None):
    data = job['data']
    plan = data.get('workspace_task_plan')
    if not plan:
        return {'state': 'NOT_PLANNED', 'items': [], 'completed': 0, 'total': 0, 'completion_authority': False}
    current = current_plan(job, plan)
    active_patch = None
    if data.get('changes'):
        from v14.engineering_validation import patch_identity
        active_patch = patch_identity(data['head_sha'], data['changes'])
    accepted = {row['id']: row for row in job['request'].get('acceptance', [])}
    receipts = receipt_map(job, backend) if receipts is None else receipts
    rows, observed = [], set()
    for item in plan['items']:
        state = item['state'] if current else 'STALE'
        dependencies_observed = observed.issuperset(item['depends_on'])
        if state == 'EVIDENCE_OBSERVED':
            # A checkpoint is a reference to proof, not proof itself. Revalidate
            # after restart, receipt retirement or a superseding check result.
            expected = required_cases(accepted, item)
            proof = [observed_check(data, receipts.get(ref)) for ref in item.get('receipt_ids', [])]
            patch = item.get('observed_patch_identity')
            cases = set().union(*(entry[1] for entry in proof if entry is not None))
            if (not dependencies_observed or not patch or not expected or not proof
                    or any(entry is None or entry[0] != patch for entry in proof)
                    or not expected <= cases or active_patch is not None and patch != active_patch):
                state = 'PENDING'
        if state == 'EVIDENCE_OBSERVED':
            observed.add(item['id'])
        rows.append(dict(item, state=state, ready=state == 'PENDING' and dependencies_observed))
    return {'state': 'CURRENT' if current else 'STALE', 'head_sha': plan['head_sha'],
            'plan_revision': plan.get('revision', 0), 'replan_count': len(plan.get('revisions', [])),
            'items': rows, 'completed': sum(row['state'] == 'EVIDENCE_OBSERVED' for row in rows),
            'total': len(rows), 'completion_authority': False,
            'coverage': 'Observed mapped behavior cases; final exact-patch and publication gates remain required'}


def observed_check(data, receipt):
    if not receipt or receipt.get('head_sha') != data['head_sha']:
        return None
    check = data.get('workspace_checks', {}).get(receipt.get('check_id'))
    policy = data.get('admission', {}).get('policy_sha256')
    if (not check or not policy or check.get('source_sha') != data['head_sha'] or check.get('status') != 'PASSED'
            or check.get('policy_sha256') != policy or not check.get('patch_identity')
            or check['patch_identity'] != receipt.get('patch_identity')):
        return None
    cases = {case['name'] for case in check.get('case_results', [])
             if case.get('status') == 'PASSED' and isinstance(case.get('report_sha256'), str)
             and re.fullmatch('[a-f0-9]{64}', case['report_sha256'])}
    return check['patch_identity'], cases


def required_cases(accepted, row):
    expected = set()
    for key in row['requirement_ids']:
        specs = accepted[key].get('evidence', [])
        if not specs or any(spec.get('kind') != 'behavior_test' for spec in specs):
            return set()
        expected.update(spec['name'] for spec in specs)
    return expected


def coordination_decision(mode, decision):
    return {'schema': 'github.intelligence-decision.v7', 'owner': 'GATEWAY', 'mode': mode,
            'action': 'REUSE_EVIDENCE' if decision.get('action') == 'task_plan_complete' else 'ACQUIRE',
            'reason': decision['reason'], 'completion_authority': False,
            'planning_estimate': copy.deepcopy(decision['planning_estimate']),
            'criterion_digests': [hashlib.sha256(key.encode('utf-8')).hexdigest() for key in decision['requirement_ids']]}


def planning_estimate(item, expected, unseen, descendants, *, dispatch_required):
    """Bounded structural forecast made before a worker or model is dispatched.

    Capability and grant names describe gates that a later owner must check. They
    never create authority, select credentials or prove that a tool is available.
    """
    complexity = {'requirement_count': len(item['requirement_ids']), 'source_path_count': len(item['paths']),
                  'expected_case_count': len(expected), 'unobserved_case_count': len(unseen),
                  'downstream_package_count': descendants}
    if not dispatch_required:
        return {'schema': 'gateway.task-plan-estimate.v1', 'dispatch_required': False,
                'complexity': dict(level='NONE', score=0, **complexity),
                'required_tools': [], 'required_grants': [], 'authorization_observed': False,
                'completion_authority': False}
    role = item['role']
    role_tools = {
        'investigator': {'repository_read', 'source_search'}, 'retrieval': {'repository_read', 'source_search'},
        'planner': {'repository_read', 'acceptance_plan'}, 'reviewer': {'repository_read', 'verification_read'},
        'test worker': {'repository_read', 'test_execute'},
        'implementation worker': {'repository_read', 'patch_prepare', 'test_execute'},
        'editor': {'repository_read', 'patch_prepare', 'test_execute'},
    }
    role_weight = {'investigator': 5, 'retrieval': 5, 'planner': 8, 'reviewer': 10,
                   'test worker': 14, 'implementation worker': 18, 'editor': 18}[role]
    tools = set(role_tools[role])
    if item['paths']:
        tools.add('source_read')
    if expected:
        tools.add('behavior_evidence')
    grants = {'engineering_scope', 'repository_binding'}
    if role in {'test worker', 'implementation worker', 'editor'}:
        grants.add('test_execution')
    if role in {'implementation worker', 'editor'}:
        grants.update({'implement_task_scope', 'mutation_approval_at_dispatch'})
    score = min(100, 8 + 8 * len(item['requirement_ids']) + 2 * len(item['paths'])
                + 3 * len(expected) + 2 * len(unseen) + 5 * descendants + role_weight)
    level = 'LOW' if score <= 25 else 'MODERATE' if score <= 55 else 'HIGH'
    return {'schema': 'gateway.task-plan-estimate.v1', 'dispatch_required': True,
            'complexity': dict(level=level, score=score, **complexity),
            'required_tools': sorted(tools), 'required_grants': sorted(grants),
            'authorization_observed': False, 'completion_authority': False}


def covering_receipts(expected, evidence):
    if not expected:
        return None
    # Prefer a single comprehensive receipt, even if newer partial runs exist.
    recent = [(ref, cases & expected) for ref, cases in reversed(evidence) if not expected.isdisjoint(cases)]
    for ref, cases in recent:
        if cases == expected:
            return [ref]
    remaining, references = expected.copy(), []
    for ref, cases in recent:
        if not remaining.isdisjoint(cases):
            references.append(ref)
            remaining.difference_update(cases)
        if not remaining:
            return references if len(references) <= 16 else compact_cover(expected, recent)
    return None


def compact_cover(expected, candidates):
    """Try the highest remaining coverage first when a recency-first proof exceeds the wire limit."""
    remaining, references = expected.copy(), []
    while remaining and len(references) < 16:
        ref, cases = max(candidates, key=lambda candidate: len(remaining & candidate[1]))
        if remaining.isdisjoint(cases):
            break
        references.append(ref)
        remaining.difference_update(cases)
    return references if not remaining else None


def next_work(job, backend=None):
    """Choose a ready package from the accepted plan without giving the model additional operations."""
    retained = job['data'].get('workspace_task_plan')
    if not retained or not current_plan(job, retained):
        return None
    receipts = receipt_map(job, backend)
    plan = status(job, receipts=receipts)
    ready = [item for item in plan['items'] if item['ready']]
    if not ready:
        return None
    accepted = {row['id']: row for row in job['request']['acceptance']}
    data = job['data']
    observations = {}
    for reference, receipt in receipts.items():
        observation = observed_check(data, receipt)
        if observation:
            patch, cases = observation
            observations.setdefault(patch, []).append((reference, cases))
    if data.get('changes'):
        from v14.engineering_validation import patch_identity
        patch = patch_identity(data['head_sha'], data['changes'])
        observations = {patch: observations.get(patch, [])}
    # Estimate new evidence only against the selected candidate. Partial cases
    # observed on a different patch cannot reduce the remaining work.
    observed_cases = set()
    if data.get('changes'):
        for _, cases in observations.get(patch, ()):
            observed_cases.update(cases)
    children = {item['id']: set() for item in plan['items']}
    for item in plan['items']:
        if item['state'] != 'EVIDENCE_OBSERVED':
            for dependency in item['depends_on']:
                children[dependency].add(item['id'])

    def downstream(root):
        # The admitted DAG has at most 80 nodes; count distinct reachable
        # outstanding packages rather than double-counting diamond dependencies.
        seen, pending = {root}, list(children[root])
        while pending:
            child = pending.pop()
            if child not in seen:
                seen.add(child)
                pending.extend(children[child])
        return len(seen) - 1

    from v14.engineering_scope import accepted_scope
    implement = accepted_scope(job['request']) == 'implement'
    decisions = []
    for item in ready:
        expected = required_cases(accepted, item)
        unseen = expected - observed_cases
        shortest = None
        for evidence in observations.values():
            references = covering_receipts(expected, evidence)
            if references and (shortest is None or len(references) < len(shortest)):
                shortest = references
                if len(shortest) == 1:
                    break
        decision = {'id': item['id'], 'requirement_ids': item['requirement_ids'],
                    'head_sha': data['head_sha'], 'completion_authority': False}
        if shortest is not None:
            decision.update(reason='RETAINED_BEHAVIOR_EVIDENCE', action='task_plan_complete', receipt_sha256=shortest)
        else:
            decision.update(reason='READY_DEPENDENCIES', role=item['role'], paths=item['paths'][:4],
                            evidence_cases=(sorted(unseen) + sorted(expected & observed_cases))[:8],
                            unobserved_case_count=len(unseen))
        decision['planning_estimate'] = planning_estimate(
            item, expected, unseen, downstream(item['id']), dispatch_required=shortest is None)
        # Once prerequisites are satisfied, prefer an authorized implementation
        # package over another independent investigation. Dependency unlocks and
        # reusable proof still take precedence. Role labels grant no permissions.
        implementation = implement and item['role'] in {'editor', 'implementation worker'}
        priority = (shortest is None, -downstream(item['id']), -len(children[item['id']]),
                    not implementation if implement else False, -len(unseen),
                    -len(item['requirement_ids']), len(item['paths']), item['id'])
        decisions.append((priority, decision))
    return min(decisions, key=lambda candidate: candidate[0])[1]


def plan_rows(accepted, values, *, observed_paths):
    """Validate graph structure; only fresh planning may confirm source paths."""
    if not accepted or not isinstance(values, list) or not 1 <= len(values) <= 80:
        raise ValueError('Plan one to eighty work packages from existing accepted requirement IDs')
    rows, seen = [], set()
    for value in values:
        if not isinstance(value, dict) or set(value) - {'id', 'requirement_ids', 'depends_on', 'paths', 'role'}:
            raise ValueError('A task needs an ID, accepted requirement IDs, dependencies, role and observed paths')
        name = identifier(value.get('id'))
        requirements, dependencies, paths = value.get('requirement_ids'), value.get('depends_on', []), value.get('paths', [])
        role = value.get('role', 'editor')
        if name in seen or role not in ROLES:
            raise ValueError('Choose unique task IDs and a supported worker role')
        for selected, allowed, maximum in ((requirements, accepted, 32), (paths, observed_paths, 60)):
            if (not isinstance(selected, list) or len(selected) > maximum or
                    any(not isinstance(item, str) or allowed is not None and item not in allowed for item in selected) or
                    len(selected) != len(set(selected))):
                raise ValueError('Task references must be distinct, observed and within the accepted scope')
        if (not isinstance(dependencies, list) or len(dependencies) > 79
                or any(not isinstance(dep, str) for dep in dependencies) or len(set(dependencies)) != len(dependencies)):
            raise ValueError('Choose up to sixteen distinct dependency IDs beyond the accepted prerequisites')
        if not requirements:
            raise ValueError('Every work package must map to at least one accepted requirement')
        rows.append(dict(id=name, requirement_ids=list(requirements), depends_on=list(dependencies), paths=list(paths),
                         role=role, state='PENDING', receipt_ids=[]))
        seen.add(name)
    if set(accepted) - {key for row in rows for key in row['requirement_ids']}:
        raise ValueError('Every accepted requirement must remain covered by the task plan')
    required = package_dependencies([dict(row, depends_on=[]) for row in rows], accepted)
    for row, contract in zip(rows, required):
        inherited = set(contract['depends_on'])
        # Accepted prerequisites may span every other package. Revalidating a
        # retained graph must not charge those host-derived edges against the
        # separate allowance for dependencies proposed by the model.
        if len(set(row['depends_on']) - inherited) > 16:
            raise ValueError('Choose up to sixteen distinct dependency IDs beyond the accepted prerequisites')
        row['depends_on'] += sorted(inherited - set(row['depends_on']))
    return dependency_order(rows)


def act(job, action, backend=None):
    data = job['data']
    accepted = {row['id']: row for row in job.get('request', {}).get('acceptance', [])}
    if action['action'] == 'task_plan':
        tree = data.get('tree')
        if not isinstance(tree, dict) or isinstance(tree.get('result_ref'), str):
            raise ValueError('Task planning requires a fully observed source tree')
        rows = plan_rows(accepted, action.get('items'), observed_paths=tree)
        plan = dict(head_sha=data['head_sha'], binding=identity(job), settings_binding=settings_binding(job['request']),
                    items=rows, revision=0)
        previous = data.get('workspace_task_plan')
        if previous:
            shape = lambda item: {key: item[key] for key in ('id', 'requirement_ids', 'depends_on', 'paths', 'role')}
            if not current_plan(job, previous):
                raise ValueError('The existing task plan has different scope; start a new revision-bound job')
            expected = action.get('expected_plan_revision')
            if 'expected_plan_revision' in action and (type(expected) is not int or expected != previous.get('revision', 0)):
                raise ValueError('Task plan changed; read its current revision before replanning')
            if list(map(shape, previous['items'])) != list(map(shape, rows)):
                reason = action.get('reason')
                if (type(expected) is not int or expected != previous.get('revision', 0)
                        or not isinstance(reason, str) or not 1 <= len(reason.strip()) <= 400
                        or any(ord(char) < 32 for char in reason)):
                    raise ValueError('Replanning needs the current plan revision and a bounded evidence-based reason')
                history = previous.get('revisions', [])
                if len(history) >= 32:
                    raise ValueError('Task plan revision budget exhausted; retained history was not discarded')
                effective = status(job, backend)
                preserved = {row['id']: row for row in effective['items'] if row['state'] == 'EVIDENCE_OBSERVED'}
                replacements = {row['id']: row for row in rows}
                if any(key not in replacements or shape(row) != shape(replacements[key]) for key, row in preserved.items()):
                    raise ValueError('Replanning cannot remove or change a package with current verified evidence')
                for row in rows:
                    if row['id'] in preserved:
                        saved = next(item for item in previous['items'] if item['id'] == row['id'])
                        row.update(copy.deepcopy(saved))
                plan['revision'] = previous.get('revision', 0) + 1
                plan['revisions'] = copy.deepcopy(history) + [{
                    'revision': plan['revision'], 'reason': reason.strip(),
                    'previous_shape_sha256': fingerprint(list(map(shape, previous['items']))),
                    'current_shape_sha256': fingerprint(list(map(shape, rows))),
                    'preserved_packages': sorted(preserved)}]
                data['workspace_task_plan'] = plan
        else:
            if 'expected_plan_revision' in action:
                raise ValueError('No retained task plan exists to revise')
            data['workspace_task_plan'] = plan
    elif action['action'] == 'task_plan_complete':
        plan = data.get('workspace_task_plan')
        if not plan or not current_plan(job, plan):
            raise ValueError('A current accepted task plan is required')
        row = next((item for item in plan['items'] if item['id'] == action.get('id')), None)
        references = action.get('receipt_sha256')
        if not row or not isinstance(references, list) or not 1 <= len(references) <= 16 or any(not isinstance(ref, str) for ref in references) or len(set(references)) != len(references):
            raise ValueError('Name a task and one to sixteen exact current workspace check receipts')
        receipts = receipt_map(job, backend, references=references)
        effective = next(item for item in status(job, receipts=receipts)['items'] if item['id'] == row['id'])
        if effective['state'] == 'EVIDENCE_OBSERVED':
            if references != row['receipt_ids']:
                raise ValueError('This task already has different observed evidence')
            return status(job, receipts=receipts)
        if not effective['ready']:
            raise ValueError('Observe the dependency evidence before completing this work package')
        named_cases, patches = set(), set()
        for reference in references:
            receipt = receipts.get(reference)
            observation = observed_check(data, receipt)
            if observation is None:
                raise ValueError('Completion requires an actual passing check on the exact source, patch and policy')
            patch, cases = observation
            patches.add(patch)
            named_cases.update(cases)
        if len(patches) != 1:
            raise ValueError('All task evidence must describe one exact candidate patch')
        if data.get('changes'):
            from v14.engineering_validation import patch_identity
            if patch_identity(data['head_sha'], data['changes']) not in patches:
                raise ValueError('Task evidence belongs to an earlier candidate patch')
        expected = required_cases(accepted, row)
        if not expected:
            raise ValueError('This requirement has no supported executable behavior evidence mapping')
        if not expected <= named_cases:
            raise ValueError('The retained check receipts do not cover every mapped behavior case')
        row.update(state='EVIDENCE_OBSERVED', receipt_ids=copy.deepcopy(references), observed_cases=sorted(expected), observed_patch_identity=next(iter(patches)))
    elif action['action'] != 'task_plan_status':
        raise ValueError('Unknown task plan action')
    return status(job, backend)
