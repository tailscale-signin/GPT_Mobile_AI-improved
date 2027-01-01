"""Bounded selected-model investigators. Suggestions carry no mutation authority."""
from concurrent.futures import ThreadPoolExecutor, as_completed
from contextvars import copy_context
from copy import deepcopy
import hashlib
import json

from v14 import engineering_team as team
from v14.engineering_workspace import act, view
from v14.execution_binding import ExecutionBindingError


ROLES = set(team.SPECIALISTS)


def investigate(backend, job, tasks):
    """Full Batch shares run budgets/lease, but never mutable source contexts."""
    if job['request'].get('execution_mode') != 'full':
        return []
    configured = job['request'].get('specialist_roles')
    if configured is not None:
        tasks = [task for task in tasks if task['role'] in configured]
        if not tasks:
            return []
    if not callable(backend.save_specialists):
        raise ExecutionBindingError('SPECIALIST_CHECKPOINT_REQUIRED', 'Durable investigator retention is unavailable.')
    if (not 1 <= len(tasks) <= 6 or len({task['role'] for task in tasks}) != len(tasks)
            or any(not isinstance(task, dict) or task.get('role') not in ROLES
                   or not isinstance(task.get('evidence'), dict) for task in tasks)):
        raise ValueError('Use one to six distinct authorized specialist roles with structured evidence')
    # Preserve the independent reviewer and final delivery reserves. The cache
    # identity below uses the full wave even when only part fits this attempt.
    # A matching source alone cannot authorize replaying findings from a different
    # selected model, execution route, actor or permission revision.
    identity = {'head_sha': job['data']['head_sha'], 'tasks': tasks,
                'model': job['request'].get('model'), 'execution_binding_id': job['request'].get('execution_binding_id'),
                'principal': job.get('principal'), 'actor_id': job['data'].get('actor_id'),
                'permission_revision': job['data'].get('permission_revision')}
    if team.enabled(job):
        identity['team_scope'] = team.scope(job)
        identity['base_sha'] = job['data'].get('base_sha')
        identity['candidates'] = [team.revision(job, team.SPECIALISTS[task['role']]) for task in tasks]
        identity['assignments'] = [team.assignment_for(task['role'], team.SPECIALISTS[task['role']]) for task in tasks]
    binding = hashlib.sha256(json.dumps(identity, sort_keys=True).encode()).hexdigest()
    retained = job['data'].get('specialists')
    saved = (deepcopy(retained) if isinstance(retained, dict) and retained.get('binding') == binding
             and isinstance(retained.get('results'), dict) else {'binding': binding, 'results': {}})

    # A worker may be scheduled after another future has finished. Freeze the wave
    # so it never inherits a sibling's newly returned result or a mutating dictionary.
    snapshot = deepcopy(job) if team.enabled(job) else job

    def worker(task):
        role = task['role']
        if role not in ROLES:
            raise ValueError('Unsupported read-only specialist role')
        local = deepcopy(snapshot)
        local['data'].setdefault('files', {})
        local['data'].setdefault('tree', {})
        local['data'].setdefault('plan', {})
        assignment = None
        cursor = 0
        if team.enabled(job):
            assignment = team.brief(snapshot, role, team.SPECIALISTS[role], inputs=['builder', 'verifier'])
            cursor = assignment['tasks'].index(assignment['next_task'])
            recall = getattr(backend, 'agent_orientation', None)
            if callable(recall):
                try:
                    hints = recall(snapshot, role)
                except (OSError, ValueError, RuntimeError):
                    hints = []
                if hints:
                    assignment['historical_paths_to_recheck'] = hints
            local['_workspace_scoped_worker'] = True
            local['_team_scope'] = team.scope(snapshot)
            local.pop('conversation_context', None)
            for field in ('engineering_team', 'specialists', 'workspace_workers', 'workspace_receipts',
                          'workspace_summaries', 'workspace_hypotheses', 'progress_notes', 'workspace_dependency_updates',
                          'historical_memory', 'conversation_context', 'files', 'review', 'changes', 'ci'):
                local['data'].pop(field, None)
            local['data']['files'] = {}
        observations, paths = [], {}
        attempted = set()
        status = 'LIMIT_REACHED'
        format_error = False
        result = None
        for attempt in range(3):
            if backend.cancellation(local).is_set():
                raise InterruptedError('Specialist cancelled')
            evidence = {'head_sha': local['data']['head_sha'], 'task': task['evidence'],
                        'workspace': view(local['data']), 'observations': observations[-2:],
                        'synthesis_requested': attempt == 2,
                        'format_repair': format_error}
            if assignment:
                evidence['engineering_assignment'] = dict(assignment, next_task=assignment['tasks'][min(cursor + attempt, 2)])
            try:
                result = backend.model(local, role, evidence)
                if isinstance(result, dict) and 'workspace_action' in result:
                    action = result['workspace_action']
                    if not isinstance(action, dict) or not isinstance(action.get('action'), str):
                        raise ValueError('Invalid specialist workspace action')
                    if action['action'] not in {'paths', 'search', 'read', 'repo_search', 'glob', 'symbols', 'relationships', 'explore'}:
                        status = 'ACTION_REJECTED'
                        break
                    if assignment:
                        action_key = json.dumps(action, sort_keys=True)
                        if action_key in attempted:
                            format_error = True
                            continue
                        attempted.add(action_key)
                    observation = act(backend, local, action)
                    observations.append(observation)
                    observed_paths = observation.get('paths', [])
                    observed_matches = observation.get('matches', [])
                    if not isinstance(observed_paths, list) or not isinstance(observed_matches, list):
                        raise ValueError('Invalid bounded workspace observation')
                    observed_paths = observed_paths + [observation.get('path')] + [
                        match.get('path') for match in observed_matches if isinstance(match, dict)]
                    for path in observed_paths:
                        if path in local['data']['tree'] and len(paths) < 20:
                            paths.setdefault(path, None)
                    continue
                if (not isinstance(result, dict) or set(result) != {'findings', 'paths'} or not isinstance(result['findings'], list)
                        or len(result['findings']) > 12 or any(not isinstance(item, str) or len(item) > 1200 for item in result['findings'])
                        or not isinstance(result['paths'], list) or len(result['paths']) > 20
                        or any(not isinstance(path, str) or path not in local['data']['tree'] for path in result['paths'])):
                    raise ValueError('Specialist findings must be bounded and cite existing source paths')
                status = 'COMPLETED'
                break
            except ExecutionBindingError:
                # Admission, ownership and capacity failures are typed stops,
                # not malformed model output that permits a format-repair call.
                raise
            except ValueError:
                if format_error or attempt == 2:
                    status = 'FORMAT_REJECTED'
                    break
                format_error = True
        from v14.inference_budget import compact_evidence
        retained, _ = compact_evidence(observations, 768, nodes=96)
        findings = result['findings'] if status == 'COMPLETED' and isinstance(result, dict) else []
        cited = result['paths'] if status == 'COMPLETED' and isinstance(result, dict) else []
        references = [{'path': path, 'blob_sha': local['data']['tree'][path].get('sha'), 'head_sha': local['data']['head_sha']}
                      for path in list(dict.fromkeys(cited + list(paths)))[:20]]
        return {'references': references, 'role': role, 'head_sha': local['data']['head_sha'], 'findings': findings,
                **({'observed_blobs': [local['data']['tree'][p].get('sha') for p in paths]} if assignment else {}),
                'paths': list(dict.fromkeys(cited + list(paths)))[:20], 'observations': retained,
                'status': status, 'calls': attempt + 1,
                'execution_receipt': local['data'].get('latest_execution_receipt'), 'authority': 'SUGGESTIONS_ONLY'}

    # Local bindings share the GPU; serialize unless the scheduler attests capacity.
    binding = job.get('execution_binding') or {}
    provider = binding.get('provider_kind') or job['data'].get('latest_execution_receipt', {}).get('provider_kind')
    capacity = 1 if provider in {'LLAMA', 'OLLAMA'} or job['request'].get('execution_binding_id') else 2
    # Only completed, revision-bound observations are reusable. A format or
    # workspace-action rejection must be repairable on the next admitted attempt.
    def reusable(role):
        value = saved['results'].get(role)
        return isinstance(value, dict) and value.get('status') == 'COMPLETED' and value.get('head_sha') == job['data']['head_sha']

    def completed(result):
        state = 'REPORTED' if result['status'] == 'COMPLETED' else result['status']
        role = result['role']
        # A model may cite a path it never inspected. Only host-observed source
        # identities can enter an agent notebook or become future orientation.
        team.record(job, role, team.SPECIALISTS[role], state, refs=result.pop('observed_blobs'),
                    inputs=['builder', 'verifier'], event=[saved['binding'], role, state],
                    calls=result['calls'], index=3 if state == 'REPORTED' else 1)

    scheduled = [task for task in tasks if not reusable(task['role'])]
    capacity_for_wave = getattr(backend, 'team_capacity', None)
    if team.enabled(job) and scheduled and callable(capacity_for_wave):
        priority = {'CI debugger': 0, 'patch reviewer': 1, 'security reviewer': 2, 'design reviewer': 3,
                    'performance reviewer': 4, 'regression reviewer': 5}
        scheduled = sorted(scheduled, key=lambda task: priority.get(task['role'], 0))[:capacity_for_wave(job)]
    with ThreadPoolExecutor(max_workers=min(capacity, len(tasks)), thread_name_prefix='engineering-specialist') as pool:
        # Every specialist inherits its caller's authorization/cancellation context,
        # but gets an independent Context; concurrent workers cannot enter one Context.
        pending = {pool.submit(copy_context().run, worker, task): task['role']
                   for task in scheduled}
        for future in as_completed(pending):
            result = future.result()
            if 'team_scope' in identity:
                if (not team.enabled(job) or backend.cancellation(job).is_set() or identity['team_scope'] != team.scope(job)
                        or identity['candidates'] != [team.revision(job, team.SPECIALISTS[t['role']]) for t in tasks]):
                    raise InterruptedError('Agent assignment changed')
                completed(result)
            saved['results'][pending[future]] = result
            backend.save_specialists(job, saved)
    # Never return an earlier failure when this wave had no capacity to retry it.
    attempted_roles = {task['role'] for task in scheduled}
    return [saved['results'][task['role']] for task in tasks if task['role'] in saved['results']
            and (not team.enabled(job) or task['role'] in attempted_roles or reusable(task['role']))]
