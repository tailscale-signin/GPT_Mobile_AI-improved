"""Attach inspected test edits to one retained implementation candidate."""
from v14.code_graph.engine import is_test
from v14.engineering_validation import patch_identity


def candidate(backend, job, action):
    from v14.engineering_backend import prepare_changes
    from v14.engineering_workspace_checks import retained_candidate
    from v14.workspace_test_selection import select

    data = job['data']
    original = retained_candidate(backend, job, action.get('candidate_check_id'))
    if not any(not is_test(row['path']) for row in original):
        raise ValueError('Select a retained implementation candidate before updating its tests')
    selection = select(backend, job, {'candidate_check_id': action['candidate_check_id']})
    if action.get('selection_id') != selection['selection_id']:
        raise ValueError('Observe affected_tests for this exact candidate before proposing test updates')
    proposal = action.get('proposal')
    if not isinstance(proposal, dict):
        raise ValueError('Test updates require inspected test changes')
    updates = prepare_changes(proposal, data['files'], data['tree'], head_sha=data['head_sha'])
    if not updates or any(not is_test(row['path']) for row in updates):
        raise ValueError('A test update can change only test paths')
    if not any(row['content'] is not None for row in updates):
        raise ValueError('A test update must retain at least one changed test')
    overlap = {row['path'] for row in original}.intersection(row['path'] for row in updates)
    if overlap:
        raise ValueError('The candidate already changes these tests; reconcile the complete patch before updating them')
    if len(original) + len(updates) > 20:
        raise ValueError('The combined implementation and test candidate exceeds twenty paths')
    combined = sorted([*original, *updates], key=lambda row: row['path'])
    selected = {row['path'] for row in selection['test_candidates']}
    receipt = {'schema': 'gateway.test-update.v1', 'source_sha': data['head_sha'],
               'base_candidate_check_id': action['candidate_check_id'],
               'base_patch_identity': patch_identity(data['head_sha'], original),
               'selection_id': selection['selection_id'],
               'updated_test_paths': sorted(row['path'] for row in updates),
               'additional_test_paths': sorted(row['path'] for row in updates if row['path'] not in selected),
               'selection_complete': selection['next_cursor'] is None and not selection['dependency_truncated'],
               'behavior_coverage': 'NOT_ESTABLISHED', 'full_validation_required': True}
    return combined, receipt
