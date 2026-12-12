"""Read-only acceptance and CI views from the existing evidence owners.

The view rechecks retained evidence; it never writes a verdict, approves a
mutation, or substitutes workspace task-plan progress for final acceptance.
"""
from collections import Counter
from copy import deepcopy
import re
import time
import json

from v14.evidence import VERIFIED_CRITERIA, completion_gate
from v14.engineering_check_inventory import public_inventory_receipt

SHA = re.compile(r'[a-f0-9]{40}')
ACCEPTANCE_BYTES = 49152
CI_BYTES = 65536
BOARD_BYTES = 262144


def encoded_size(value):
    # Escaped ASCII also bounds transports that escape non-ASCII characters.
    return len(json.dumps(value, ensure_ascii=True, separators=(',', ':'), allow_nan=False).encode())


def current_readiness(job):
    data = job['data']
    head, pr, value = data.get('head_sha'), data.get('pr'), data.get('readiness')
    if (not isinstance(head, str) or not SHA.fullmatch(head) or type(pr) is not int or pr < 1
            or not isinstance(value, dict) or value.get('head_sha') != head
            or type(value.get('pr')) is not int or value['pr'] != pr):
        return None
    refresh = data.get('workspace_ci_refresh') or {}
    if refresh.get('source_sha') == head and refresh.get('status') == 'SOURCE_MOVED':
        return None
    return value


def acceptance_progress(service, job):
    data, head = job['data'], job['data'].get('head_sha')
    readiness = current_readiness(job)
    references = data.get('requirement_evidence_refs', [])
    receipts, unavailable = [], 0
    if not isinstance(references, list) or len(references) > 512:
        references, unavailable = [], 1
    if readiness is not None:
        reader = getattr(getattr(service, 'evidence', None), 'read', None)
        for reference in references:
            try:
                row = reader(job['id'], reference) if callable(reader) else None
                if (not isinstance(row, dict) or row.get('kind') != 'requirement_evidence'
                        or not isinstance(row.get('payload'), dict) or row.get('receipt_id') != reference):
                    unavailable += 1
                else:
                    receipts.append(dict(row['payload'], receipt_id=row['receipt_id']))
            except PermissionError:
                raise
            except (ValueError, OSError, KeyError, TypeError):
                unavailable += 1
    result = completion_gate(job, readiness or {},
                             merged=(data.get('result') or {}).get('merged') is True,
                             semantic_receipts=receipts)
    rows = []
    stale = readiness is None and bool(data.get('readiness'))
    for item in result['requirements'][:256]:
        status = 'STALE' if stale else 'EVIDENCE_UNAVAILABLE' if unavailable else item['status']
        rows.append({'id': item['id'], 'type': item['type'], 'phase': item.get('phase', 'PRE_MERGE'),
                     'status': status, 'source_sha': head,
                     'verified': status in VERIFIED_CRITERIA,
                     'checks': list(item.get('checks', []))[:32],
                     'receipt_ids': list(item.get('receipt_ids', []))[:32],
                     'receipt_count': len(item.get('receipt_ids', [])),
                     'scope': item.get('scope', 'Retained acceptance observation')})
    counts = dict(Counter(row['status'] for row in rows))
    verified = sum(row['verified'] for row in rows)
    total = len(job['request'].get('acceptance', []))
    preview, size = [], 0
    for row in rows:
        size += encoded_size(row) + 1
        if size > ACCEPTANCE_BYTES - 4096:
            break
        preview.append(row)
    return {'schema': 'gateway.workspace-acceptance.v1', 'source_sha': head,
            'observation': 'STALE' if stale else 'EVIDENCE_UNAVAILABLE' if unavailable else
                           'RETAINED_EXACT_SOURCE' if readiness is not None else 'NOT_OBSERVED',
            'total': total, 'shown': len(preview), 'omitted': max(0, total - len(preview)),
            'verified': verified, 'shown_verified': sum(row['verified'] for row in preview),
            'counts': counts, 'requirements': preview,
            'unavailable_receipts': unavailable, 'publication_authority': False,
            'scope': 'Rechecked retained acceptance evidence. A new live CI observation and all final gates remain required.'}


def bound_board(result):
    """Bound the final board, including additions after the intelligence preview.

    The original job and evidence stay intact. Every omitted collection is
    explicit, while the acceptance aggregate still reflects all checked rows.
    """
    projection = result.setdefault('projection', {'max_bytes': BOARD_BYTES, 'complete': True, 'omissions': {}})
    omissions = projection.setdefault('omissions', {})
    projection['max_bytes'] = BOARD_BYTES
    for field, key in (('acceptance_progress', 'omitted'), ('ci_progress', 'omitted_checks'), ('ci_progress', 'omitted_saved_rows')):
        count = (result.get(field) or {}).get(key)
        if type(count) is int and count > 0:
            omissions[field] = count
            projection['complete'] = False
    for field in ('requirements', 'instructions', 'agents', 'agent_runs', 'commands', 'review_drafts',
                  'candidates', 'summaries', 'next_edits', 'workers', 'terminals', 'native_git_operations', 'working_hypotheses'):
        values = result.get(field)
        if encoded_size(result) <= BOARD_BYTES:
            break
        if isinstance(values, list) and values:
            omissions[field] = {'omitted': len(values), 'reason': 'FINAL_BOARD_BYTE_BUDGET'}
            result[field] = []
            projection['complete'] = False
    if encoded_size(result) > BOARD_BYTES:
        plan = result.get('task_plan') or {}
        if plan.get('items'):
            plan['items'] = []
            plan['omitted_items'] = plan['total']
            omissions['task_plan.items'] = plan['total']
            projection['complete'] = False
    if encoded_size(result) > BOARD_BYTES:
        raise ValueError('Workspace preview exceeds its byte limit; read the retained evidence in bounded pages')
    return result


def ci_progress(job):
    data, head = job['data'], job['data'].get('head_sha')
    readiness = current_readiness(job)
    refresh = data.get('workspace_ci_refresh') or {}
    current_refresh = refresh.get('source_sha') == head
    result = {'schema': 'gateway.workspace-ci.v1', 'source_sha': head, 'pr': data.get('pr'),
              'observation': 'RETAINED_EXACT_SOURCE' if readiness is not None else
                             'STALE' if data.get('readiness') or current_refresh else 'NOT_OBSERVED',
              'verdict': 'UNKNOWN', 'checks': [], 'shown_counts': {}, 'failures': [],
              'observed_count': None, 'omitted_checks': None, 'publication_authority': False,
              'scope': 'Observed CI at the retained source; shown check counts are a bounded preview.'}
    if current_refresh:
        result['observed_at_ms'] = refresh.get('observed_at_ms')
        result['refresh_status'] = refresh.get('status')
    if readiness is None:
        return result
    result['verdict'] = readiness.get('ci_verdict') if readiness.get('ci_verdict') in {
        'PASSED', 'FAILED', 'PENDING', 'BLOCKED'} else 'UNKNOWN'
    checks = readiness.get('checks') if isinstance(readiness.get('checks'), list) else []
    for item in checks[:128]:
        if not isinstance(item, dict) or not isinstance(item.get('name'), str):
            continue
        status = item.get('status')
        row = {'name': item['name'][:240], 'status': status if isinstance(status, str) and status in {
                   'SUCCESS', 'FAILURE', 'ERROR', 'PENDING', 'IN_PROGRESS', 'QUEUED', 'WAITING', 'REQUESTED',
                   'SKIPPED', 'NEUTRAL', 'CANCELLED', 'TIMED_OUT', 'STALE', 'STARTUP_FAILURE', 'ACTION_REQUIRED'} else 'UNKNOWN',
               'required': item.get('required') if type(item.get('required')) is bool else None}
        result['checks'].append(row)
    result['shown_counts'] = dict(Counter(row['status'] for row in result['checks']))
    inventory = public_inventory_receipt(job)
    if inventory:
        result['inventory'] = inventory
        result['observed_count'] = inventory['observed_count']
        result['omitted_checks'] = max(0, inventory['observed_count'] - len(result['checks']))
    policy = (readiness.get('check_inventory') or {}).get('required_check_policy') or {}
    result['required_policy'] = policy.get('state') if policy.get('state') in {
        'SATISFIED', 'NO_REQUIRED_CHECKS', 'FAILED', 'PENDING', 'UNOBSERVED'} else 'UNOBSERVED'
    from v14.engineering_ci_failure import log_excerpt
    for item in readiness.get('failure_logs', [])[:5]:
        if (not isinstance(item, dict) or item.get('head_sha') != head
                or any(type(item.get(key)) is not int or item[key] < 1 for key in ('run_id', 'attempt', 'job_id'))):
            continue
        signal = item.get('diagnosis') if isinstance(item.get('diagnosis'), dict) else {}
        row = {key: item[key] for key in ('run_id', 'attempt', 'job_id')}
        row.update(source_sha=head, name=str(item.get('name', 'Failed check'))[:240],
                   conclusion=str(item.get('conclusion', 'UNKNOWN'))[:40],
                   step_name=str(item.get('step_name') or '')[:240],
                   category=str(signal.get('category') or 'unclassified')[:40],
                   evidence_line=log_excerpt(str(signal.get('evidence_line') or ''))[:400])
        result['failures'].append(row)
    for key in ('message', 'recovery_action'):
        if isinstance(readiness.get(key), str):
            result[key] = readiness[key][:500]
    while result['checks'] and encoded_size(result) > CI_BYTES - 256:
        result['checks'].pop()
    result['shown_counts'] = dict(Counter(row['status'] for row in result['checks']))
    result['omitted_saved_rows'] = max(0, len(checks) - len(result['checks']))
    if inventory:
        result['omitted_checks'] = max(0, inventory['observed_count'] - len(result['checks']))
    return result


def refresh_ci(backend, job, action):
    """Observe the existing PR without adopting another source or replaying work."""
    if (set(action) - {'action', 'head_sha', 'request_id'} or action.get('head_sha') != job['data'].get('head_sha')
            or 'request_id' in action and action['request_id'] != job.get('_workspace_user_command_id')):
        raise ValueError('CI observation uses the saved job and source without override arguments')
    head, pr = job['data'].get('head_sha'), job['data'].get('pr')
    if type(pr) is not int or pr < 1:
        raise ValueError('Observe the accepted pull request before refreshing CI')
    value = backend.inspect(job)
    if (not isinstance(value, dict) or type(value.get('pr')) is not int or value['pr'] != pr
            or not isinstance(value.get('head_sha'), str) or not SHA.fullmatch(value['head_sha'])):
        raise ValueError('CI observation belongs to a different pull request')
    current = value.get('head_sha') == head
    job['data']['workspace_ci_refresh'] = {'source_sha': head, 'observed_at_ms': int(time.time() * 1000),
                                         'status': 'OBSERVED' if current else 'SOURCE_MOVED'}
    if current:
        job['data']['readiness'] = deepcopy(value)
    return ci_progress(job)
