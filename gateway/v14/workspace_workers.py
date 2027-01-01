"""Role-scoped worker steps sharing the parent's lease, budget and selected route."""
import copy
from concurrent.futures import ThreadPoolExecutor, as_completed
from contextvars import copy_context

from v14.engineering_workspace import act, load_file, view
from v14.execution_binding import fingerprint
from v14.workspace_process import identifier
from v14.workspace_checkpoint import save as save_checkpoint
from v14 import workspace_worker_contracts as contracts, engineering_team as team

READS = {'paths', 'search', 'read', 'repo_search', 'glob', 'symbols', 'syntax_symbols', 'relationships', 'explore', 'instructions'}
ROLES = {
    'investigator': READS,
    'retrieval': READS,
    'planner': READS | {'requirements'},
    'reviewer': READS | {'candidate_files', 'compare_candidates', 'check_output', 'affected_tests'},
    'test worker': READS | {'discover_tests', 'affected_tests', 'test_update', 'candidate_files', 'checks', 'run_test', 'inspect_failure', 'check_output'},
    'implementation worker': READS | {'checks', 'check', 'candidate_files', 'check_output', 'affected_tests', 'test_update'},
    'editor': READS | {'checks', 'check', 'candidate_files', 'check_output', 'affected_tests', 'test_update'}
}
READ_ONLY_ROLES = {'investigator', 'retrieval', 'planner', 'reviewer'}
EDIT_ROLES = {'editor', 'implementation worker', 'test worker'}
RETIRED_STATES = {'COMPLETED', 'BUDGET_REACHED', 'ACTION_FAILED', 'CANCELLED', 'DEPENDENCY_FAILED'}


def binding(job):
    data, request = job['data'], job.get('request', {})
    return fingerprint({'head_sha': data['head_sha'], 'principal': job.get('principal'),
                        'model': request.get('model'), 'binding': job.get('execution_binding'),
                        'execution_binding_id': request.get('execution_binding_id'),
                        'actor': data.get('actor_id'), 'permissions': data.get('permission_revision'),
                        'policy': data.get('admission', {}).get('policy_sha256'),
                        'objective_version': data.get('objective_version'), 'accepted_request': request})


def package_assignment(job, package_id, role, paths):
    """An explicit worker declaration links a retained package, never grants proof or tools."""
    from v14.workspace_task_plan import current_plan
    plan = job['data'].get('workspace_task_plan')
    if not plan or not current_plan(job, plan):
        raise ValueError('Worker package assignment requires a current task plan')
    package_id = identifier(package_id)
    matches = [item for item in plan['items'] if item['id'] == package_id]
    if len(matches) != 1:
        raise ValueError('Worker package must name exactly one accepted work package')
    item = matches[0]
    if not paths or item['role'] != role or set(item['paths']) != set(paths):
        raise ValueError('Worker role and explicit paths must match its accepted work package')
    return dict(package_id=package_id, plan_revision=plan.get('revision', 0),
                head_sha=plan['head_sha'], requirement_ids=list(item['requirement_ids']),
                topology_sha256=fingerprint({key: item[key] for key in ('id', 'role', 'paths', 'depends_on', 'requirement_ids')}))


def automatic_assignment(job, role, paths):
    """Admit an unambiguous exact-scope package, not a retrospective ownership guess."""
    from v14.workspace_task_plan import current_plan
    plan = job['data'].get('workspace_task_plan')
    if not paths or not isinstance(plan, dict):
        return None
    try:
        if not current_plan(job, plan):
            return None
        matches = [item for item in plan['items'] if item['role'] == role and set(item['paths']) == set(paths)]
        if len(matches) != 1:
            return None
        return package_assignment(job, matches[0]['id'], role, paths)
    except (KeyError, TypeError, ValueError):
        return None


def current_assignment(job, worker):
    saved = worker.get('task_assignment')
    if not isinstance(saved, dict):
        return None
    try:
        actual = package_assignment(job, saved['package_id'], worker['role'], worker['paths'])
        return actual if actual == saved and worker.get('head_sha') == actual['head_sha'] else None
    except (KeyError, TypeError, ValueError):
        return None


def admit(job, action):
    """Validate every fixed field before a new worker can consume a model call."""
    parent = job['data']
    name = identifier(action.get('worker_id'))
    workers = parent.setdefault('workspace_workers', {})
    saved = workers.get(name)
    request = job.get('request', {})
    if ('model' in action and action['model'] != request.get('model') or
            'execution_binding_id' in action and action['execution_binding_id'] != request.get('execution_binding_id')):
        raise ValueError('Per-role route changes require separately admitted jobs; this worker uses the selected parent route')
    if saved is None:
        role, objective, budget = action.get('role'), action.get('objective'), action.get('budget', 6)
        paths, dependencies = action.get('paths', []), action.get('depends_on', [])
        if (role not in ROLES or not isinstance(objective, str) or not 1 <= len(objective.strip()) <= 2000 or
                type(budget) is not int or not 2 <= budget <= 12 or len(workers) >= 8):
            raise ValueError('Start up to eight named workers with a role, objective and a 2–12 call budget')
        if (not isinstance(paths, list) or len(paths) > 60 or
                any(not isinstance(path, str) or path not in parent['tree'] for path in paths) or len(set(paths)) != len(paths)):
            raise ValueError('Worker paths must be distinct observed paths in the pinned tree')
        if (not isinstance(dependencies, list) or len(dependencies) > 7 or
                any(not isinstance(key, str) or key not in workers or key == name for key in dependencies) or len(set(dependencies)) != len(dependencies)):
            raise ValueError('Worker dependencies must name previously admitted workers')
        deliverable = contracts.contract(action)
        if deliverable['output_schema'] == 'IMPLEMENTATION_PLAN_V1':
            contracts.planning_scope(job, paths)
        explicit_assignment = 'task_package_id' in action
        assignment = (package_assignment(job, action['task_package_id'], role, paths) if explicit_assignment
                      else automatic_assignment(job, role, paths))
        writes = list(paths) if paths else ['*']
        # A writer waits for the earlier admitted owner of each overlapping
        # resource. Unknown physical outcomes retain their ownership.
        owners = [key for key, worker in workers.items() if role in EDIT_ROLES and worker['role'] in EDIT_ROLES
                  and worker['state'] not in RETIRED_STATES
                  and ('*' in writes or not worker.get('paths') or set(paths).intersection(worker['paths']))]
        saved = workers[name] = dict(role=role, objective=objective, budget=budget, calls=0,
                                    head_sha=parent['head_sha'], state='ACTIVE', paths=paths,
                                    depends_on=dependencies, binding=binding(job), route_policy='PARENT_SELECTED_ONLY',
                                    **deliverable)
        if assignment is not None:
            saved['task_assignment'] = assignment
            saved['task_assignment_origin'] = 'EXPLICIT' if explicit_assignment else 'AUTOMATIC_EXACT_SCOPE'
        if role in EDIT_ROLES:
            saved['write_lease'] = dict(resources=writes, waits_for=owners, state='RESERVED',
                                       lease_id=fingerprint([binding(job), name, writes]))
    if saved['head_sha'] != parent['head_sha'] or saved.get('binding', binding(job)) != binding(job):
        raise ValueError('Start a new worker after the source, owner, policy or selected route changes')
    if any(key in action and saved.get(key, []) != action[key] for key in ('role', 'objective', 'budget', 'paths', 'depends_on', 'output_schema', 'stopping_condition', 'evidence_inputs')):
        raise ValueError('Worker objective, role, scope, dependencies and budget are fixed at admission')
    assigned = saved.get('task_assignment') or {}
    if 'task_package_id' in action and action['task_package_id'] != assigned.get('package_id'):
        raise ValueError('Worker package assignment is fixed at admission')
    if (assigned and saved.get('task_assignment_origin') != 'AUTOMATIC_EXACT_SCOPE'
            and saved['state'] not in RETIRED_STATES and current_assignment(job, saved) is None):
        raise ValueError('Worker package assignment is stale; admit a new worker for the revised plan')
    return name, saved


def _check_scope(backend, local, saved, tool):
    if saved['role'] == 'test worker' and tool.get('proposal'):
        from v14.code_graph.engine import is_test
        if (tool.get('action') != 'test_update' or
                not isinstance(tool['proposal'], dict) or
                not isinstance(tool['proposal'].get('changes'), list) or
                any(not isinstance(change, dict) or not isinstance(change.get('path'), str)
                    or not is_test(change['path']) for change in tool['proposal'].get('changes', []))):
            raise ValueError('A test worker proposes only test updates bound to an implementation candidate')
    paths = saved.get('paths', [])
    if not paths:
        return
    allowed = set(local['data']['tree'])
    requested = [tool['path']] if 'path' in tool else tool.get('paths', [])
    if not isinstance(requested, list) or any(path not in allowed for path in requested):
        raise ValueError('The requested source is outside this worker scope')
    proposal = tool.get('proposal')
    if proposal and any(change.get('path') not in paths for change in proposal.get('changes', [])):
        raise ValueError('An implementation worker can propose changes only to its admitted paths')
    candidates = [tool[key] for key in ('candidate_check_id', 'left_check_id', 'right_check_id', 'check_id') if key in tool]
    if candidates:
        from v14.engineering_workspace_checks import retained_candidate
        if any(change['path'] not in paths for key in candidates for change in retained_candidate(backend, local, key)):
            raise ValueError('This candidate includes files outside the worker scope')


def _isolate_context(backend, local, saved):
    """Drop ambient parent evidence; workers retrieve their own source windows.

    This marker is transient on the copied job and tells the model transport to
    suppress independent memory, conversation, graph and delegated-agent recall.
    The original acceptance contract and parent candidate state remain intact.
    """
    local['_workspace_scoped_worker'] = True
    local.pop('conversation_context', None)
    data, paths = local['data'], saved.get('paths', [])
    data.update(files={}, workspace_receipts=[], workspace_workers={}, active_instructions=[],
                plan={'paths': list(paths), 'plan': saved['objective']})
    for key in ('changes', 'local_validation', 'repair_feedback', 'progress_notes', 'workflow',
                'workflow_batch', 'ci', 'review', 'workspace_task_plan', 'workspace_summaries', 'workspace_hypotheses',
                'workspace_context_pack', 'workspace_next_edits', 'completion_verification',
                'historical_memory', 'graph_context', 'conversation_context', 'workspace_dependency_updates', 'engineering_team', 'specialists'):
        data.pop(key, None)
    if not paths:
        return
    from v14.workspace_guidance import instruction_paths
    allowed = set(paths) | set(instruction_paths(data['tree'], paths))
    data['tree'] = {path: value for path, value in data['tree'].items() if path in allowed}
    # A partially matching requirement is still a parent responsibility. Do not
    # rewrite it into a smaller acceptance contract for the worker.
    local['request']['acceptance'] = [row for row in local['request'].get('acceptance', [])
        if isinstance(row, dict) and isinstance(row.get('paths'), list) and row['paths']
        and set(row['paths']).issubset(paths)]
    checks = {}
    for key, row in data.get('workspace_checks', {}).items():
        if not row.get('candidate_ref') or row.get('source_sha') != data['head_sha']:
            continue
        try:
            changes = backend.private_artifacts.json_value(local, row['candidate_ref'])
        except (KeyError, ValueError, OSError):
            continue
        if isinstance(changes, list) and all(isinstance(change, dict) and change.get('path') in paths for change in changes):
            checks[key] = row
    data['workspace_checks'] = checks


def _parent_cancelled(backend, job):
    cancellation = getattr(backend, 'cancellation', None)
    return callable(cancellation) and cancellation(job).is_set()


def retire(backend, job, name, state, **details):
    workers = job['data']['workspace_workers']
    saved = workers[name]
    retired = dict(saved, state=state, **details)
    if saved.get('write_lease'):
        retired['write_lease'] = dict(saved['write_lease'], state='RELEASED')
    save_checkpoint(backend, job, 'workspace_workers', retired, member=name)
    workers[name] = retired
    return projection(name, retired)


def failed_dependencies(workers, name):
    return [key for key in workers[name].get('depends_on', [])
            if key not in workers or workers[key]['state'] in RETIRED_STATES - {'COMPLETED'}]


def cancel(backend, job, worker_id):
    """Retire a worker between calls. An unresolved call keeps its write lease."""
    name = identifier(worker_id)
    workers = job['data'].get('workspace_workers', {})
    saved = workers.get(name)
    if saved is None:
        raise ValueError('Select an existing worker of this job')
    if saved.get('binding') != binding(job):
        raise ValueError('Worker no longer matches the admitted parent job')
    if saved['state'] in RETIRED_STATES:
        return projection(name, saved)
    if saved['state'] != 'ACTIVE':
        raise ValueError('Reconcile the pending worker call before releasing its lease')
    return retire(backend, job, name, 'CANCELLED')


def advance(backend, job, action):
    parent = job['data']
    name, saved = admit(job, action)
    if saved['state'] != 'ACTIVE':
        return projection(name, saved)
    lease = saved.get('write_lease')
    if _parent_cancelled(backend, job):
        return retire(backend, job, name, 'CANCELLED')
    workers = parent['workspace_workers']
    if failed := failed_dependencies(workers, name):
        return retire(backend, job, name, 'DEPENDENCY_FAILED', failed_dependencies=failed)
    dependencies = saved.get('depends_on', [])
    if any(parent['workspace_workers'][key]['state'] != 'COMPLETED' for key in dependencies):
        return dict(projection(name, saved), waiting_for=[key for key in dependencies
                    if parent['workspace_workers'][key]['state'] != 'COMPLETED'])
    if lease:
        blocked = [key for key in lease['waits_for'] if key not in workers or workers[key]['state'] not in RETIRED_STATES]
        if blocked:
            save_checkpoint(backend, job, 'workspace_workers', saved, member=name)
            return dict(projection(name, saved), waiting_for_resources=blocked)
        lease['state'] = 'ACTIVE'
    artifacts = backend.private_artifacts
    if artifacts is None:
        raise ValueError('Durable worker context requires the private artifact store')
    if saved['calls'] >= saved['budget']:
        saved['state'] = 'BUDGET_REACHED'
        return projection(name, saved)
    local = copy.deepcopy(job)
    data = local['data']
    # Never inherit another worker's observed-source edit authority.
    _isolate_context(backend, local, saved)
    evidence_inputs = contracts.inputs(backend, job, local, saved)
    role_profiles = {'planner': 'plan', 'retrieval': 'retrieve', 'investigator': 'retrieve',
                     'reviewer': 'review', 'editor': 'edit', 'implementation worker': 'edit', 'test worker': 'test'}
    data['workspace_tool_profile'] = {'profile': role_profiles[saved['role']], 'head_sha': data['head_sha'],
                                      'authority': 'DISCOVERY_FILTER_ONLY'}
    paths = saved.get('paths', [])
    if saved.get('context_ref'):
        context = artifacts.json_value(job, saved['context_ref'])
        if context.get('binding', saved.get('binding')) != saved.get('binding'):
            raise ValueError('Worker context belongs to another admitted scope')
        data['workspace_receipts'] = context['receipts']
        data['active_instructions'] = context['instructions']
        for path, exposure in context['paths'].items():
            target = load_file(backend, local, path)
            if exposure:
                target['source_exposure'] = exposure
    role = saved['role']
    dependency_references = list(dict.fromkeys(ref for key in dependencies for ref in parent['workspace_workers'][key].get('evidence_refs', [])))
    evidence = view(data)
    evidence.update(worker_objective=saved['objective'], worker_role=role, scope_paths=paths,
                    acceptance_scope='WORKER_VIEW_ONLY', parent_completion_authority=False,
                    permitted_tools=sorted(ROLES[role]), route_policy='PARENT_SELECTED_ONLY',
                    remaining_calls=saved['budget'] - saved['calls'], candidate_check_id=saved.get('candidate_check_id'),
                    output_schema=saved.get('output_schema', 'FINDINGS_V1'),
                    stopping_condition=saved.get('stopping_condition', 'FINDINGS_OR_BUDGET'),
                    input_evidence=evidence_inputs, evidence_authority='ORIGINAL_RECEIPTS_ONLY',
                    dependency_summaries=[{'worker_id': key, 'findings': parent['workspace_workers'][key].get('findings'),
                        'receipt_sha256': parent['workspace_workers'][key].get('last_receipt'),
                        'evidence_refs': parent['workspace_workers'][key].get('evidence_refs', []), 'completion_authority': False}
                        for key in dependencies])
    if team.enabled(job):
        local['_team_scope'] = team.scope(local)
        evidence['engineering_assignment'] = team.worker_brief(job, name, saved)
    if assignment := current_assignment(job, saved):
        evidence['task_assignment'] = dict(assignment, completion_authority=False)
    if saved.get('output_schema') == 'IMPLEMENTATION_PLAN_V1':
        evidence['planning_criteria'] = [dict(id=row['id'], paths=row['paths'], depends_on=row.get('depends_on', []))
                                         for row in contracts.planning_scope(job, paths).values()]
    # Logical attempts are bounded here. Physical model dispatches additionally
    # reserve the run-wide budget atomically in record_model_attempt.
    saved['calls'] += 1
    saved['state'] = 'CALL_PENDING'
    save_checkpoint(backend, job, 'workspace_workers', saved, member=name)
    try:
        result = backend.model(local, 'workspace specialist', evidence)
        if _parent_cancelled(backend, job) or saved.get('binding') != binding(job):
            saved['state'] = 'CANCELLED'
            raise InterruptedError('Worker parent objective or cancellation changed before accepting output')
        if '_execution_lease' in job:
            artifacts.store.assert_claim(job)
        saved['state'] = 'ACTIVE'
        if isinstance(result.get('workspace_action'), dict):
            tool = result['workspace_action']
            if tool.get('action') not in ROLES[role]:
                raise ValueError('This worker cannot use the requested action')
            if tool.get('proposal') and role not in EDIT_ROLES:
                raise ValueError('Only an implementation worker can prepare an isolated patch')
            _check_scope(backend, local, saved, tool)
            if tool.get('proposal'):
                from v14.workspace_guidance import instruction_paths
                affected = [change['path'] for change in tool['proposal']['changes']]
                if not set(instruction_paths(data['tree'], affected)).issubset(data['active_instructions']):
                    tool = dict(action='instructions', paths=affected, head_sha=parent['head_sha'])
            if team.enabled(job) and any(row['failed'] and row['request'] == fingerprint(tool)
                                         for row in saved.get('personal_memory', [])[-1:]):
                # No synthetic tool result. The next call can choose a distinct hypothesis.
                saved['state'] = 'ACTIVE' if saved['calls'] < saved['budget'] else 'BUDGET_REACHED'
                return dict(projection(name, saved), repeat_suppressed=True)
            receipt = act(backend, local, tool)
            if team.enabled(job):
                team.retain_worker(saved, tool, receipt)
            data['workspace_receipts'].append(receipt)
            saved['last_receipt'] = receipt['receipt_sha256']
            saved['last_action'] = receipt['action']
            saved['evidence_refs'] = list(dict.fromkeys(saved.get('evidence_refs', []) + [receipt['receipt_sha256']]))[-24:]
            reference = artifacts.put_json(job, receipt, 'worker-observation')
            saved['observation_refs'] = (saved.get('observation_refs', []) + [reference])[-24:]
            if receipt.get('check_id') in data.get('workspace_checks', {}):
                key = receipt['check_id']
                parent.setdefault('workspace_checks', {})[key] = data['workspace_checks'][key]
                parent['workspace_check_executions'] = data.get('workspace_check_executions', 0)
                recorder = getattr(backend, 'record_evidence', None)
                if callable(recorder):
                    recorder(job, {'workspace_receipt': receipt})
                # Make the exact observation available to the parent's task
                # evidence graph without copying this worker's source exposure.
                known = {item.get('receipt_sha256') for item in parent.get('workspace_receipts', [])}
                if receipt['receipt_sha256'] not in known:
                    parent.setdefault('workspace_receipts', []).append(copy.deepcopy(receipt))
                saved['candidate_check_id'] = key
                saved['test_status'] = receipt.get('status')
            context = {'binding': saved.get('binding'), 'receipts': data['workspace_receipts'][-3:],
                       'instructions': data['active_instructions'], 'paths': {
                           path: source.get('source_exposure') for path, source in data['files'].items()}}
            saved['context_ref'] = artifacts.put_json(job, context, 'worker-context')
        elif isinstance(result.get('findings'), str):
            saved.update(contracts.finish(backend, job, saved, result, dependency_references), state='COMPLETED')
        else:
            raise ValueError('Worker must request a permitted workspace action or report bounded findings')
    except BaseException:
        if saved['state'] != 'CANCELLED':
            saved['state'] = 'RECONCILIATION_REQUIRED' if saved['state'] == 'CALL_PENDING' else 'ACTION_FAILED'
        raise
    finally:
        if saved['state'] == 'ACTIVE' and saved['calls'] >= saved['budget']:
            saved['state'] = 'BUDGET_REACHED'
        if lease and saved['state'] in RETIRED_STATES:
            lease['state'] = 'RELEASED'
        save_checkpoint(backend, job, 'workspace_workers', saved, member=name)
    return projection(name, saved)


def scheduling_state(job, name):
    """A structural dispatch view, not a new authority or a completion receipt."""
    workers = job['data'].get('workspace_workers', {})
    worker = workers[name]
    if worker.get('head_sha') != job['data']['head_sha'] or worker.get('binding') != binding(job):
        return {'state': 'STALE', 'blocked_by': []}
    if worker['state'] != 'ACTIVE':
        return {'state': worker['state'], 'blocked_by': []}
    dependencies = worker.get('depends_on', [])
    failed = failed_dependencies(workers, name)
    if failed:
        return {'state': 'DEPENDENCY_FAILED', 'blocked_by': failed}
    waiting = [key for key in dependencies if workers[key]['state'] != 'COMPLETED']
    if waiting:
        return {'state': 'WAITING_FOR_WORKERS', 'blocked_by': waiting}
    waiting = [key for key in worker.get('write_lease', {}).get('waits_for', [])
               if key not in workers or workers[key]['state'] not in RETIRED_STATES]
    if waiting:
        return {'state': 'WAITING_FOR_RESOURCES', 'blocked_by': waiting}
    if worker['calls'] >= worker['budget']:
        return {'state': 'BUDGET_REACHED', 'blocked_by': []}
    if (worker.get('task_assignment') and worker.get('task_assignment_origin') != 'AUTOMATIC_EXACT_SCOPE'
            and current_assignment(job, worker) is None):
        return {'state': 'STALE_ASSIGNMENT', 'blocked_by': []}
    return {'state': 'READY', 'blocked_by': []}


def repair_candidate(job):
    """Recommend a unique admitted writer for a verified failure location only."""
    from v14.engineering_ci_failure import verified_repair_focus
    focus = verified_repair_focus(job, job['data'].get('files') or {})
    if not focus:
        return None
    workers = job['data'].get('workspace_workers', {})
    candidates = [name for name, worker in workers.items()
                  if worker['role'] in {'editor', 'implementation worker'}
                  and focus['path'] in worker.get('paths', [])
                  and current_assignment(job, worker) is not None
                  and scheduling_state(job, name)['state'] == 'READY']
    if len(candidates) != 1:
        return None
    return {'worker_id': candidates[0], 'head_sha': focus['head_sha'], 'path': focus['path'],
            'run_id': focus['run_id'], 'attempt': focus['attempt'], 'job_id': focus['job_id'],
            'authorizes_mutation': False, 'completion_authority': False}


def dispatch_priority(job, names):
    """Prioritize verified repair focus, then unlock the most dependent workers.

    Existing admissions, resource leases and parent-selected wave boundaries
    stay authoritative. Never create a worker or grant a new route here.
    """
    workers = job['data']['workspace_workers']
    recommendation = repair_candidate(job)
    repair = recommendation['worker_id'] if recommendation else None

    def downstream(name):
        reached = set()
        pending = [name]
        while pending:
            parent = pending.pop()
            for key, worker in workers.items():
                if key != name and key not in reached and worker['state'] == 'ACTIVE' and parent in worker.get('depends_on', []):
                    reached.add(key)
                    pending.append(key)
        return len(reached)

    return sorted(names, key=lambda name: (name != repair, -downstream(name), workers[name]['calls'], name))


def wave(backend, job, action):
    """One bounded dependency wave; the normal controller owns future waves.

    Read-only workers share no mutable source dictionaries. Check/edit workers
    execute serially, retaining the parent's single exploratory execution budget.
    The existing inference scheduler decides whether the bound model can overlap.
    """
    rows = action.get('workers')
    if not isinstance(rows, list) or not 1 <= len(rows) <= 8 or any(not isinstance(row, dict) for row in rows):
        raise ValueError('A worker wave requires one to eight worker declarations or IDs')
    if len({row.get('worker_id') for row in rows}) != len(rows):
        raise ValueError('A worker may occur only once in a wave')
    staged = copy.deepcopy(job)
    names = [admit(staged, row)[0] for row in rows]
    for name in names:
        isolated = copy.deepcopy(staged)
        saved = staged['data']['workspace_workers'][name]
        _isolate_context(backend, isolated, saved)
        contracts.inputs(backend, staged, isolated, saved)
    job['data']['workspace_workers'] = staged['data']['workspace_workers']
    workers = job['data']['workspace_workers']
    save_checkpoint(backend, job, 'workspace_workers', workers)
    previous_calls = {name: workers[name]['calls'] for name in names}
    # Dependency IDs must already exist at admission. Visit predecessors before
    # their children, including when the caller supplies IDs in reverse order.
    # JSON checkpoints can reorder mapping keys, so use the dependency edges.
    while True:
        blocked = [name for name in names if workers[name]['state'] == 'ACTIVE' and failed_dependencies(workers, name)]
        if not blocked:
            break
        for name in blocked:
            retire(backend, job, name, 'DEPENDENCY_FAILED', failed_dependencies=failed_dependencies(workers, name))
    ready = [name for name in names if workers[name]['state'] == 'ACTIVE' and
             all(workers[key]['state'] == 'COMPLETED' for key in workers[name].get('depends_on', []))]
    ready = dispatch_priority(job, ready)
    parallel = [name for name in ready if workers[name]['role'] in READ_ONLY_ROLES]
    failures = []
    def read_worker(name):
        isolated = copy.deepcopy(job)
        try:
            advance(backend, isolated, {'worker_id': name})
            return name, isolated['data']['workspace_workers'][name], None
        except Exception as error:
            return name, isolated['data']['workspace_workers'][name], error
    with ThreadPoolExecutor(max_workers=min(4, max(1, len(parallel))), thread_name_prefix='workspace-wave') as pool:
        futures = [pool.submit(copy_context().run, read_worker, name) for name in parallel]
        for future in as_completed(futures):
            name, result, error = future.result()
            workers[name] = result
            if error is not None:
                failures.append(error)
    # A failed authorization or cancellation stops new side effects. Completed
    # independent observations remain in their own contexts for reconciliation.
    if failures:
        raise failures[0]
    for name in ready:
        if name not in parallel:
            advance(backend, job, {'worker_id': name})
    return dict(workers=[projection(name, workers[name]) for name in names], disagreements=contracts.disagreements(job['data']),
                admitted_count=len(names), advanced_count=sum(workers[name]['calls'] > previous_calls[name] for name in names),
                parallel_read_workers=len(parallel), publication_authority=False,
                dispatch_order=ready, scheduling=[dict(worker_id=name, **scheduling_state(job, name)) for name in names],
                route_policy='PARENT_SELECTED_ONLY', next_wave_required=any(workers[name]['state'] == 'ACTIVE' for name in names))


def projection(name, saved):
    return dict(worker_id=name, permitted_tools=sorted(ROLES[saved['role']]),
                **{key: value for key, value in saved.items() if key not in {'context_ref', 'binding', 'observation_refs'}})
