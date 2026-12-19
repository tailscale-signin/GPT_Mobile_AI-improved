"""Frozen new-admission defaults; retained jobs keep their accepted limits."""

DEFAULT_DURATION_HOURS = 24
DEFAULT_EXECUTION_BUDGET = {'model_calls': 512, 'model_tokens': 2097152,
                            'verification_calls': 2, 'final_calls': 1, 'final_seconds': 30}
EXECUTION_BUDGET_LIMITS = {'model_calls': 512, 'model_tokens': 8388608,
                         'verification_calls': 256, 'final_calls': 256, 'final_seconds': 900}
LEGACY_EXECUTION_BUDGET = {'model_calls': 128, 'model_tokens': 4194304,
                         'verification_calls': 2, 'final_calls': 1, 'final_seconds': 30}


def new_request_defaults(request, next_action_policy='ACTIVE'):
    return dict(request, duration_hours=request.get('duration_hours', DEFAULT_DURATION_HOURS),
                next_action_policy=request.get('next_action_policy', next_action_policy),
                execution_budget=dict(DEFAULT_EXECUTION_BUDGET, **request.get('execution_budget', {})))


def submitted_defaults(job):
    """A resumed job consumes its remaining allowance, retries identify the original submission."""
    accepted = dict(job['request'])
    if 'submitted_execution_budget' in job:
        accepted.update(execution_budget=job['submitted_execution_budget'], repair_attempts=job['submitted_repair_attempts'])
    if job.get('submitted_sampling_policy') is False:
        accepted.pop('sampling_policy', None)
    return accepted


def retained_request_defaults(request, accepted):
    """An omitted value on a retry means the original allowance, never today's default."""
    result = dict(request)
    # Older Android requests omitted their default implementation scope. Match
    # only that retained representation; explicit read/plan authority and every
    # other accepted field remain part of the immutable request digest.
    if 'task_scope' not in accepted and 'scope' not in accepted and 'scope' not in result and result.get('task_scope') == 'implement':
        result.pop('task_scope')
    if 'duration_hours' not in result:
        result['duration_hours'] = accepted.get('duration_hours', 3)
    if 'sampling_policy' not in result and 'sampling_policy' in accepted:
        result['sampling_policy'] = dict(accepted['sampling_policy'])
    if 'next_action_policy' not in result and 'next_action_policy' in accepted:
        result['next_action_policy'] = accepted['next_action_policy']
    if 'execution_budget' in accepted:
        result['execution_budget'] = dict(accepted['execution_budget'], **result.get('execution_budget', {}))
    return result


def effective_execution_budget(request):
    return dict(LEGACY_EXECUTION_BUDGET, **request.get('execution_budget', {}))


def review_requirement_index(requirements):
    """Bounded reviewer navigation. An index entry never establishes acceptance."""
    return [
        {'id': item['id'], 'type': item.get('type', 'LEGACY'),
         'phase': item.get('phase', 'PRE_MERGE')}
        for item in requirements[:256]
    ]
