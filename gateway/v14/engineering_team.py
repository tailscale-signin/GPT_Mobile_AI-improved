"""Ultra GitHub work records. These are scheduling hints, never evidence or authority."""
import re

from v14.acceptance_dependencies import ordered
from v14.execution_binding import fingerprint
from v14.engineering_validation import patch_identity

# Goal, two ordered work items and an exit condition. Only host events advance the list.
ROLES = {
    'lead': ('Cover the accepted requirements', 'Map requirements to owners', 'Order work by dependencies', 'Record an actionable plan'),
    'scout': ('Find the smallest relevant source set', 'Locate entry points', 'Trace production and test callers', 'Return pinned paths and gaps'),
    'builder': ('Prepare a scoped change', 'Read the affected source', 'Apply the smallest coherent edit', 'Hand off a candidate for review'),
    'reviewer': ('Detect concrete regressions', 'Compare the proposed diff', 'Trace callers and failure paths', 'Report issues by path and risk'),
    'doctor': ('Resolve a reproducible failure', 'Identify the first failing step', 'Rule out failed hypotheses', 'Recommend a distinct repair and retest'),
    'designer': ('Keep the UI consistent across themes', 'Compare before and after', 'Check tokens, typography, contrast, spacing and motion', 'Report visual risks and missing device evidence'),
    'test': ('Protect changed behavior', 'Locate a reproducer', 'Find focused and regression checks', 'Report coverage and untested cases'),
    'performance': ('Protect latency and resource use', 'Locate hot paths', 'Compare work, allocations and blocking calls', 'Specify a measurable before and after check'),
    'security': ('Preserve access boundaries', 'Trace data and permissions', 'Check redaction and least privilege', 'Report specific risks and mitigations'),
    'verifier': ('Account for every requirement', 'Match the exact revision', 'Check native receipts', 'Identify remaining acceptance gaps'),
}
SPECIALISTS = {'source explorer': 'scout', 'test investigator': 'test', 'CI debugger': 'doctor',
               'security reviewer': 'security', 'regression reviewer': 'reviewer', 'patch reviewer': 'reviewer',
               'design reviewer': 'designer', 'performance reviewer': 'performance'}
REVIEW_FOCUS = {'regression reviewer': 'regression', 'patch reviewer': 'patch'}
REVIEW_TASKS = {
    'regression': ('Protect existing behavior', 'Identify affected callers', 'Trace failures and recovery',
                   'Specify a regression test and expected result'),
    'patch': ('Match the patch to the request', 'Map edits to requirements', 'Check missing and unrelated changes',
              'Report uncovered requirements and exact paths'),
}


PRIMARY = {'planner': 'lead', 'repository planner': 'lead', 'repository answerer': 'lead',
           'coding agent': 'builder', 'selected-model reviewer': 'reviewer'}
WORKERS = {'planner': 'lead', 'investigator': 'scout', 'retrieval': 'scout', 'reviewer': 'reviewer',
           'test worker': 'test', 'editor': 'builder', 'implementation worker': 'builder'}
UI = re.compile(r'(?i)(?:^|/)(?:ui|presentation|res|views?|components?|styles?|themes?)/|(?:screen|dialog|theme|layout|view|composable)\.kt$|\.(?:jsx|tsx|css|vue|swift|xml)$|\b(?:ui|ux|theme|typography|layout|animation|contrast|accessibility)\b')
PERF = re.compile(r'(?i)(?:cache|scheduler|stream|render|paging|scroll|database|latency|throughput|slow|performance|memory|allocation|jank|benchmark|timeout|startup|queue|recompos)')
CANDIDATE_ROLES = {'builder', 'reviewer', 'security', 'performance', 'designer', 'doctor', 'test'}
FAILED = {'REJECTED', 'FAILED', 'BLOCKED', 'FORMAT_REJECTED', 'ACTION_REJECTED', 'LIMIT_REACHED'}


def assignment_for(key, role):
    if role == 'reviewer' and key in REVIEW_FOCUS:
        return REVIEW_TASKS[REVIEW_FOCUS[key]]
    return ROLES[role]


def enabled(job):
    protocol = job.get('request', {}).get('engineering_team_protocol')
    return type(protocol) is int and protocol == 1


def scope(job):
    request, data = job['request'], job['data']
    return fingerprint([job.get('resumed_task', {}).get('original_job_id', job['id']), job.get('principal'),
                        [request.get(k) for k in ('github_host', 'repository', 'branch', 'base', 'profile_id', 'model',
                                                  'execution_binding_id', 'objective', 'acceptance', 'task_scope', 'memory_mode')],
                        [data.get(k) for k in ('actor_id', 'permission_scope', 'permission_revision', 'objective_version')],
                        (data.get('admission') or {}).get('policy_sha256')])


def revision(job, role):
    data = job['data']
    head = data.get('head_sha')
    candidate = data.get('changes') if role in CANDIDATE_ROLES else None
    identity = [head, data.get('base_sha'), patch_identity(head, candidate) if candidate else None]
    if role == 'reviewer':
        # An old shared checklist cannot be credited to a new specialist on the same diff.
        identity.append(REVIEW_TASKS)
    return fingerprint(identity)


def extra_reviews(job, validation):
    if not enabled(job):
        return []
    subjects = [job['request'].get('objective', '')] + [c['path'] for c in job['data'].get('changes', [])]
    roles = []
    if validation.get('status') == 'FAILED':
        roles.append(('CI debugger', 'Isolate the first observed failure. Give one falsifiable cause, disconfirming evidence and a focused retest.'))
    if any(UI.search(item) for item in subjects):
        roles.append(('design reviewer', 'Compare hierarchy, spacing, typography and icon alignment against nearby components. Check light/dark/AMOLED tokens, contrast, large text, narrow screens, RTL, touch targets and reduced motion. Cite the affected state and a device check. Distinguish source inference from observed rendering.'))
    if any(PERF.search(item) for item in subjects):
        roles.append(('performance reviewer', 'Identify newly repeated work, main-thread stalls, retained memory or excess I/O. Give a workload, baseline and metric. Never invent measurements.'))
    return roles


def current(job, record):
    return record.get('state') != 'PRIOR' and record.get('scope') == scope(job) and record.get('revision') == revision(job, record['role'])


def record(job, key, role, state, *, refs=(), inputs=(), event=None, calls=0, index=0):
    """Only bounded hashes and host-chosen states survive. No prompt, output, log or user prose."""
    if not enabled(job) or not job['data'].get('head_sha'):
        return
    data = job['data']
    board = data.setdefault('engineering_team', {})
    previous = board.get(key, {})
    owner = scope(job)
    same = previous.get('scope') == owner and previous.get('role') == role and previous.get('state') != 'PRIOR'
    memory = previous.get('memory', []) if same else []
    rev = revision(job, role)
    if event is not None:
        item = dict(revision=rev, state=state, event=fingerprint(event),
                    refs=list(dict.fromkeys(ref for ref in refs if isinstance(ref, str) and re.fullmatch('[a-f0-9]{40,64}', ref)))[:6])
        if not memory or item != memory[-1]:
            memory = (memory + [item])[-6:]
    handoffs = [name for name in inputs if name != key and name in board and current(job, board[name])
                and board[name]['state'] in ('REPORTED', 'FAILED', 'REJECTED')][:8]
    board[key] = dict(role=role, scope=owner, head_sha=data['head_sha'], revision=rev,
                      state=state, index=index, memory=memory, handoffs=handoffs,
                      calls=min(9999, calls + (previous.get('calls', 0) if same else 0)))


def targets(job, role):
    """Route only IDs from the accepted contract. A suggested focus never changes ownership."""
    rows = job['request'].get('acceptance', [])
    if not rows:
        return []
    data = job['data']
    paths = {change['path'] for change in data.get('changes', [])}
    selected = {row['id'] for row in rows}
    if role not in {'lead', 'verifier', 'scout', 'test'} and not (role in {'builder', 'doctor'} and not paths):
        pattern = {'designer': UI, 'performance': PERF}.get(role)
        if pattern:
            paths = {path for path in paths if pattern.search(path)} or paths
        selected = {row['id'] for row in rows if paths.intersection(row.get('paths', []))}
    # Never let the first eight already-verified items crowd out pending work.
    # Stale plans and unknown IDs cannot introduce or retire an accepted task.
    gate = data.get('completion_verification') or {}
    deferred = set()
    if (gate.get('schema') == 'github.completion.v2' and data.get('head_sha')
            and gate.get('head_sha') == data['head_sha'] and isinstance(gate.get('remaining_requirements'), list)):
        selected.intersection_update(gate['remaining_requirements'])
        deferred.update(gate.get('deferred_requirements', []))
    keys = [key for key in ordered(rows) if key in selected]
    return sorted(keys, key=lambda key: key in deferred)[:8]


def specialist_capacity(store, job):
    """Fit the worst-case specialist wave before spending any calls. Dispatch still charges atomically."""
    from v14.engineering_defaults import effective_execution_budget
    budget = effective_execution_budget(job['request'])
    spent = store.read(lambda db: db.execute(
        'SELECT COUNT(*) FROM engineering_model_attempts WHERE job_id=? AND binding_id=? AND dispatched=1',
        (job['id'], job['request'].get('execution_binding_id'))).fetchone()[0])
    primary = 0 if job['state'] == 'REVIEW' else 2
    available = budget['model_calls'] - spent - budget['verification_calls'] - budget['final_calls'] - primary
    return max(0, available // 3)


def brief(job, key, role, *, inputs=(), index=0):
    goal, *tasks = assignment_for(key, role)
    row = job['data'].get('engineering_team', {}).get(key, {})
    prior = row.get('memory', []) if row.get('scope') == scope(job) and row.get('role') == role else []
    rev = revision(job, role)
    own = [item for item in prior if item['revision'] == rev] if prior and current(job, row) else []
    if own:
        index = min(row.get('index', 0), 2)
    memory = [dict(state=item['state'], references=item['refs']) for item in own[-3:]]
    inbox = [{'from': name, 'state': row['state']} for name, row in job['data'].get('engineering_team', {}).items()
             if name != key and name in inputs and current(job, row) and row['state'] in ('REPORTED', 'REJECTED', 'FAILED')]
    result = dict(instance=key, role=role, goal=goal, tasks=tasks, next_task=tasks[index], exit_condition=tasks[-1],
                  personal_memory=memory, handoffs=inbox, focus_ids=targets(job, role), authority='ADVISORY_ONLY')
    refs = {ref for item in memory for ref in item['references']}
    if refs:
        result['observed_paths_to_recheck'] = [path for path, node in job['data'].get('tree', {}).items()
                                               if node.get('sha') in refs and len(path) <= 240][:6]
    if (own and own[-1]['state'] in FAILED) or any(i['state'] in FAILED for i in inbox):
        result['recovery'] = 'Do not repeat the failed approach. Identify a changed assumption and a discriminating check.'
    if prior and not own:
        result['refresh'] = 'Earlier work used a different revision. Reinspect changed source and validation.'
    return result


def primary_inputs(role):
    return {'lead': ['source explorer', 'test investigator', 'CI debugger'],
            'builder': ['lead', 'reviewer', 'CI debugger', 'verifier'],
            'reviewer': ['builder', *SPECIALISTS]}[role]


def primary_brief(job, model_role, *, validation=None):
    role = PRIMARY.get(model_role)
    if not role or not enabled(job):
        return {}
    item = brief(job, role, role, inputs=primary_inputs(role))
    if role == 'lead' and (job['data'].get('ci') or {}).get('checks_failed'):
        item['failure_triage'] = ROLES['doctor'][1:]
    if role == 'reviewer':
        item['additional_checks'] = [focus for _, focus in extra_reviews(job, validation if isinstance(validation, dict) else {})]
    return {'engineering_assignment': item}


def qualified(job, output):
    data = job['data']
    gate = data.get('completion_verification') or {}
    return (bool(data.get('head_sha')) and output.get('head_sha') == data['head_sha'] == gate.get('head_sha')
            and output.get('checks_passed') is True and not output.get('checks_failed')
            and gate.get('passed') is True and not job.get('cancellation_requested')
            and not any(gate.get(k) for k in ('remaining_requirements', 'deferred_requirements', 'failures')))


def observe(job, phase, following, output):
    if not enabled(job) or not output or 'error_type' in output or job.get('cancellation_requested') or following == 'CANCELLED':
        return
    if phase in ('PLAN', 'READ') and ('plan' in output or 'answer' in output):
        record(job, 'lead', 'lead', 'REPORTED', inputs=primary_inputs('lead'), event=output.get('plan', phase), index=3)
    elif phase == 'IMPLEMENT':
        receipt = output.get('workspace_receipt') or {}
        candidate = bool(output.get('changes')) and following == 'REVIEW'
        state = 'REPORTED' if candidate else 'BLOCKED' if following == 'NEEDS_INPUT' else 'WORKING'
        record(job, 'builder', 'builder', state, refs=[receipt.get('receipt_sha256')], inputs=primary_inputs('builder'),
               event=output.get('changes') or receipt, index=3 if candidate else 1)
    elif phase == 'REVIEW' and output.get('review') and job['data'].get('changes'):
        review, validation = output['review'], output.get('local_validation', {})
        state = 'BLOCKED' if validation.get('status') == 'BLOCKED' else 'REPORTED' if review.get('approved') is True else 'REJECTED'
        record(job, 'reviewer', 'reviewer', state, refs=[validation.get('patch_identity')], inputs=primary_inputs('reviewer'),
               event=review, index=3 if state == 'REPORTED' else 2)
    elif phase == 'CI' and output.get('head_sha') == job['data'].get('head_sha'):
        gate = job['data'].get('completion_verification') or {}
        passed = qualified(job, output)
        state = 'FAILED' if output.get('checks_failed') or gate.get('failures') else 'REPORTED' if passed else 'WAITING'
        record(job, 'verifier', 'verifier', state, refs=[output.get('failure_fingerprint')], event=[state, output.get('failure_fingerprint'), gate.get('remaining_requirements')], index=3 if passed else 1)


def public(job):
    if not enabled(job):
        return []
    result = []
    for name, row in job['data'].get('engineering_team', {}).items():
        if row.get('scope') != scope(job) or row.get('role') not in ROLES:
            continue
        fresh = current(job, row)
        memory = [item for item in row['memory'] if item['revision'] == row['revision']]
        result.append(dict(id=name, role=row['role'], head_sha=row['head_sha'], state=row['state'] if fresh else 'STALE',
                           **({'review_focus': REVIEW_FOCUS[name]} if name in REVIEW_FOCUS else {}),
                           index=row['index'] if fresh else 0, calls=row['calls'],
                           observations=len(memory) if fresh else 0,
                           recent_states=[item['state'] for item in memory[-3:]] if fresh else [],
                           failures=sum(item['state'] in FAILED for item in memory) if fresh else 0,
                           focus_ids=targets(job, row['role']) if fresh else [],
                           handoffs=[sender for sender in row['handoffs']
                                     if sender in job['data']['engineering_team']
                                     and current(job, job['data']['engineering_team'][sender])
                                     and job['data']['engineering_team'][sender]['state'] in ('REPORTED', 'FAILED', 'REJECTED')]
                           if fresh else []))
    return result


def worker_step(worker):
    """Calls are charged before dispatch. A pending card must describe that same call."""
    if worker['state'] == 'COMPLETED':
        return 3
    call = worker['calls'] + (worker['state'] != 'CALL_PENDING')
    return 2 if call >= worker['budget'] else 1 if worker.get('personal_memory') else 0


def worker_brief(job, name, worker):
    """Explicit workers are separate instances, including two reviewers on one patch."""
    role = WORKERS[worker['role']]
    goal, *tasks = ROLES[role]
    memory = worker.get('personal_memory', [])
    index = worker_step(worker)
    return dict(instance=name, role=role, goal=worker['objective'], specialty=goal, tasks=tasks,
                next_task=tasks[index], exit_condition=worker.get('stopping_condition') or tasks[-1],
                personal_memory=memory, handoffs=worker['depends_on'], authority='ADVISORY_ONLY',
                recovery='Change the hypothesis or produce findings. Do not repeat a failed check unchanged.'
                if any(row['failed'] for row in memory) else None)


def retain_worker(worker, tool, receipt):
    action_id = fingerprint(tool)
    observation = dict(action=receipt['action'], reference=receipt['receipt_sha256'], request=action_id,
                       failed=receipt.get('status') in FAILED or receipt.get('success') is False)
    history = worker.get('personal_memory', [])
    worker['personal_memory'] = ([row for row in history if row['reference'] != observation['reference']] + [observation])[-8:]


def worker_summary(worker):
    memory = worker.get('personal_memory', [])
    return dict(role=WORKERS[worker['role']], observations=len(memory), failures=sum(r['failed'] for r in memory),
                recent_states=['FAILED' if r['failed'] else 'OBSERVED' for r in memory[-3:]],
                index=worker_step(worker))


def lesson_owner(job, key):
    """Only fixed roles share orientation between jobs. A named worker is a task-local identity."""
    if not enabled(job) or key not in {*SPECIALISTS, *PRIMARY.values(), 'verifier'}:
        return None
    from v14.engineering_memory import scope as memory_scope
    request, data = job['request'], job['data']
    namespace = memory_scope(job)
    if (not namespace or not data.get('permission_revision') or request.get('memory_mode') == 'SESSION_ONLY'
            or data.get('qualification_permissions_changed')):
        return None
    return fingerprint(['agent-guidance-v1', namespace, key, data['permission_revision'], request.get('github_host'),
                        request.get('base'), request.get('model'), (data.get('admission') or {}).get('policy_sha256')])


def capture_lessons(memory, job, output):
    """Remember only file identities from a fully qualified workflow. They are hints for a fresh read."""
    if not enabled(job) or not qualified(job, output):
        return
    data = job['data']
    for name, row in data.get('engineering_team', {}).items():
        namespace = lesson_owner(job, name)
        if not namespace or row['state'] != 'REPORTED' or not current(job, row):
            continue
        # Never promote a model claim. Only recognize immutable blob IDs observed in the source tree.
        refs = {ref for entry in row['memory'] if entry['state'] == 'REPORTED' and entry['revision'] == row['revision']
                for ref in entry['refs']}
        refs.intersection_update(node.get('sha') for node in data.get('tree', {}).values())
        if refs:
            memory.remember(job, 'agent_guidance', {'blobs': sorted(refs)[:6]}, agent_namespace=namespace)


def orientation(memory, job, key):
    from v14.engineering_crypto import EngineeringCipher
    from v14.memory import local_model_destination
    import json
    namespace = lesson_owner(job, key)
    if not namespace or not local_model_destination(memory.runtime.LLAMA_BASE):
        return []
    def read(db):
        memory.schema(db)
        rows = db.execute('SELECT id,payload FROM engineering_memory WHERE scope=? AND kind=? ORDER BY created_at_ms DESC,id LIMIT 3',
                          (namespace, 'agent_guidance')).fetchall()
        return [json.loads(EngineeringCipher.decrypt(db, namespace + ':' + identity, raw)) for identity, raw in rows]
    observations = memory.store.tx(read)
    blobs = {ref for entry in observations if entry.get('source_job') != job['id'] for ref in entry['blobs']}
    if not blobs:
        return []
    return [path for path, node in job['data'].get('tree', {}).items()
            if node.get('sha') in blobs and len(path) <= 240][:6]


def live(store, job, rows):
    """Only a matching open physical attempt can light an agent's activity indicator."""
    head = job['data'].get('head_sha')
    if not enabled(job) or not head or job.get('cancellation_requested') or job['state'] not in {'PLAN', 'READ', 'IMPLEMENT', 'REVIEW'}:
        return rows
    def read(db):
        return [role for role, in db.execute(
            "SELECT DISTINCT json_extract(a.payload,'$.role') FROM engineering_model_attempts a "
            "JOIN engineering_jobs j ON j.id=a.job_id AND j.revision=a.revision "
            "JOIN engineering_owner_epochs e ON e.job_id=j.id "
            "WHERE a.job_id=? AND j.principal=? AND j.state=? AND a.revision=? AND a.binding_id=? "
            "AND a.state='DISPATCHED' AND a.dispatched=1 AND j.lease IS NOT NULL "
            "AND json_extract(a.payload,'$.lease_id')=j.lease AND json_extract(a.payload,'$.owner_epoch')=e.epoch LIMIT 16",
            (job['id'], job['principal'], job['state'], job['revision'], job['request'].get('execution_binding_id')))]
    projected = {item['id']: item for item in rows}
    for transport in store.read(read):
        role = PRIMARY.get(transport) or SPECIALISTS.get(transport)
        if not role:
            continue
        key = transport if transport in SPECIALISTS else role
        previous = projected.get(key, {})
        projected[key] = dict(id=key, role=role, head_sha=head, state='DISPATCHED',
                              **({'review_focus': REVIEW_FOCUS[key]} if key in REVIEW_FOCUS else {}),
                              index=min(previous.get('index', 0), 2), calls=previous.get('calls', 0),
                              observations=previous.get('observations', 0), failures=previous.get('failures', 0),
                              recent_states=previous.get('recent_states', []),
                              focus_ids=targets(job, role), handoffs=previous.get('handoffs', []))
    return list(projected.values())
