"""Durable recovery limits and allowlisted projections."""

import errno
import re
import sqlite3
import ssl

import requests

from v14.execution_binding import ExecutionBindingError, fingerprint

SESSION_STEPS = 256
SESSION_REPAIRS = 20
CONTINUOUS_SESSIONS = 8
RETRY_SOURCES = ('RETRY_AFTER', 'RATE_LIMIT_RESET', 'APP_BACKOFF', 'TRANSIENT_TRANSPORT',
                 'MODEL_READINESS', 'BACKEND_READINESS', 'SHARED_COOLDOWN')
RETRY_STAGES = ('PLAN', 'READ', 'IMPLEMENT', 'REVIEW', 'COMMIT', 'OPEN_PR', 'CI', 'PROMOTE', 'MERGE', 'VERIFY')
RETRY_OUTCOMES = ('SCHEDULED', 'NEEDS_INPUT', 'RESUMED', 'INTERRUPTED')
NO_PROGRESS_LIMIT = 6
PROGRESS_MEMORY = 128  # Larger than the accepted 120-action workspace allowance.
WORKING_ACTIONS = frozenset({'progress', 'context_summary', 'task_plan', 'task_plan_status', 'tool_profile', 'next_edit'})
VOLATILE_OBSERVATIONS = frozenset({'receipt_sha256', 'observed_at', 'observed_at_ms', 'created_at',
                                 'updated_at', 'started_at', 'finished_at', 'completed_at', 'elapsed_ms',
                                 'duration_ms', 'latency_ms', 'attempt_id', 'pid', 'iteration', 'calls',
                                 'physical_request_id', 'model_call_id', 'transport_and_decode_ms',
                                 'attempt_elapsed_us', 'queue_wait_ms', 'preparation_ms',
                                 'dispatch_preparation_ms', 'initial_response_headers_ms'})


def context_observation_identity(receipt):
    """Bind source selection to immutable bytes, not retrieval telemetry.

    Cache warming can change rankings, timings, token counts and encoded sizes
    without observing new source. These projections intentionally omit that
    metadata and model-selected format/query details, including record order.
    """
    source = receipt.get('source_sha')
    if source != receipt.get('head_sha') or not re.fullmatch('[a-f0-9]{40}', str(source)):
        return None
    bundle = receipt['action'] == 'task_context_bundle'
    if bundle:
        if receipt.get('schema') != 'repository.task_context.v1' or receipt.get('source_identity_kind') != 'GIT_COMMIT':
            return None
        groups = [receipt.get('selected_ranges'), receipt.get('documents')]
    else:
        if receipt.get('status') != 'COMPLETED' or receipt.get('source_level_only') is not True:
            return None
        groups = [receipt.get('files')]
    if any(not isinstance(rows, list) for rows in groups) or sum(map(len, groups)) > 128:
        return None
    observations = set()
    for rows in groups:
        for row in rows:
            if (not isinstance(row, dict) or not isinstance(row.get('path'), str) or not 1 <= len(row['path']) <= 4096
                    or not re.fullmatch('[a-f0-9]{40}', str(row.get('blob_sha')))):
                return None
            first, last = row.get('start_line'), row.get('end_line')
            if (bundle or first is not None or last is not None) and not (
                    type(first) is int and type(last) is int and 1 <= first <= last):
                return None
            values = [row['path'], row['blob_sha'], first, last]
            if bundle:
                digest = row.get('content_sha256')
                if not re.fullmatch('[a-f0-9]{64}', str(digest)):
                    return None
                values.append(digest)
            observations.add(fingerprint(values))
    if bundle and receipt.get('features') and re.fullmatch('[a-f0-9]{40}', str(receipt.get('reference_digest'))):
        features = receipt['features']
        if not isinstance(features, list) or len(features) > 4:
            return None
        observations.update(fingerprint([receipt['reference_digest'], feature]) for feature in features)
    return fingerprint([source, sorted(observations)]) if observations else None


def observation_identity(receipt):
    """Identify observed workspace content, without counters or model-written notes.

    This is a no-progress signal, never acceptance or execution authority. Actual
    worker/process waits are excluded by the caller; timestamps and repeated
    output receipts cannot make an unchanged observation novel.
    """
    if (not isinstance(receipt, dict) or not isinstance(receipt.get('action'), str)
            or not receipt['action'] or receipt['action'] in WORKING_ACTIONS):
        return None
    if receipt.get('action') == 'read':
        fields = ('head_sha', 'path', 'blob_sha', 'start_line', 'end_line', 'content_sha256')
        if any(receipt.get(key) is None for key in fields):
            return None
        return fingerprint([receipt.get(key) for key in fields])
    if receipt['action'] in {'task_context_bundle', 'context_pack'}:
        try:
            return context_observation_identity(receipt)
        except (TypeError, ValueError):
            return None
    if receipt['action'] == 'task_plan_complete':
        # Completing a verified package is progress; revising pending packages,
        # the plan revision, role, paths or reason cannot manufacture new proof.
        rows = receipt.get('items')
        if not isinstance(rows, list) or len(rows) > 80:
            return None
        observed = []
        for row in rows:
            if not isinstance(row, dict) or row.get('state') != 'EVIDENCE_OBSERVED':
                continue
            references = row.get('receipt_ids')
            if (not isinstance(row.get('id'), str) or not isinstance(row.get('observed_patch_identity'), str)
                    or not isinstance(references, list) or not 1 <= len(references) <= 32
                    or any(not isinstance(value, str) or not 1 <= len(value) <= 128 for value in references)):
                return None
            observed.append(fingerprint([row['id'], row['observed_patch_identity'], sorted(references)]))
        return fingerprint([receipt.get('head_sha'), sorted(observed)]) if observed else None
    if receipt['action'] == 'github_surface' and 'result_ref' in receipt:
        # The first replay marks the same page as retained. Storage metadata,
        # capture labels and transport timing are not new provider observations.
        receipt = {key: value for key, value in receipt.items()
                   if key not in {'retained_page', 'result_ref', 'capture_id'}}
    remaining = 4096
    def content(value, depth=0):
        nonlocal remaining
        remaining -= 1
        if remaining < 0 or depth > 24:
            raise ValueError('Workspace progress observation exceeds its structural allowance')
        if isinstance(value, dict):
            return {key: content(item, depth + 1) for key, item in value.items()
                    if key not in VOLATILE_OBSERVATIONS}
        if isinstance(value, list):
            return [content(item, depth + 1) for item in value]
        return value
    try:
        return fingerprint(content(receipt))
    except (TypeError, ValueError):
        # An oversized or malformed observation cannot reset the progress guard.
        return None


def progress_binding(job):
    return fingerprint([job['request'].get('repository'), job['data'].get('head_sha'),
                        job['request'].get('execution_binding_id')])


def github_continuation(data, action, receipt):
    from v14.workspace_github_surface import MAX_PAGES
    capture = data.get('workspace_github_captures', {}).get(action.get('capture_id'))
    if (not capture or receipt.get('source_sha') != data['head_sha']
            or receipt.get('capture_id') != action['capture_id']
            or receipt.get('operation') != action.get('operation')
            or capture['pages'].get(action.get('cursor') or 'FIRST') != receipt.get('result_ref')):
        return None
    # Finish the retained local preview before consuming another provider page.
    offset = receipt.get('next_result_offset')
    if offset is not None:
        if (type(offset) is not int or not action.get('result_offset', 0) < offset < receipt['page_record_count']
                or offset != receipt['result_offset'] + len(receipt['items'])):
            return None
        return dict(action, result_offset=offset)
    cursor = receipt.get('next_cursor')
    if (receipt.get('pagination_complete') is not False or not cursor or cursor != capture['next_cursor']
            or cursor in capture['pages'] or capture['page_count'] >= MAX_PAGES):
        return None
    result = dict(action, cursor=cursor)
    result.pop('result_offset', None)
    return result


def continue_repeated_page(job, action):
    """Replace an exact stalled read with one more page under the same lease.

    Only ACTIVE may select work. The model still chooses the operation, source
    and page size. Derive only a position, never a tool, from the last receipt.
    The normal action validator, source checks and iteration cap still apply.
    """
    data = job['data']
    progress = data.get('substantive_progress') or {}
    if (job['request'].get('next_action_policy') != 'ACTIVE'
            or not isinstance(action, dict) or action.get('action') not in ('read', 'paths', 'requirements', 'github_surface')
            or action.get('head_sha') != data.get('head_sha')
            or not 2 <= progress.get('without_progress', 0) < NO_PROGRESS_LIMIT
            or progress.get('last_outcome') != 'NO_NEW_OBSERVATION'
            or progress.get('binding') != progress_binding(job)
            or not data.get('workspace_receipts')):
        return None
    receipt = data['workspace_receipts'][-1]
    if (receipt.get('head_sha') != data['head_sha'] or receipt.get('action') != action['action']
            or not receipt.get('receipt_sha256')
            or data.get('last_workspace_request') != fingerprint([action, receipt])
            or observation_identity(receipt) not in progress.get('observations', ())):
        return None
    if action['action'] == 'github_surface':
        candidate = github_continuation(data, action, receipt)
        if candidate is None:
            return None
    elif action['action'] == 'read':
        line, end = receipt.get('next_line'), receipt.get('end_line')
        if (type(line) is not int or type(end) is not int or line != end + 1
                or line <= action.get('start_line', 1) or line > receipt.get('total_lines', 0)
                or receipt.get('path') != action.get('path')
                or data['tree'].get(action['path'], {}).get('sha') != receipt.get('blob_sha')):
            return None
        candidate = dict(action, start_line=line)
    else:
        offset = receipt.get('next_offset')
        if (type(offset) is not int or offset != action.get('offset', 0) + len(receipt[action['action']])
                or not action.get('offset', 0) < offset < receipt.get('total', 0)):
            return None
        candidate = dict(action, offset=offset)
    if fingerprint(candidate) in data.get('workspace_action_counts', {}):
        return None
    return candidate


def record_workspace_progress(job, output):
    """Retain bounded useful-observation history under the existing job lease.

    Called only for a successful executor-owned workspace iteration. CI, quota,
    model-readiness and delegated-agent waits never enter this counter.
    """
    data = job['data']
    source = data.get('head_sha')
    saved = data.get('substantive_progress') or {}
    binding = progress_binding(job)
    current = saved if saved.get('binding') == binding else {}
    seen = list(current.get('observations', []))[-PROGRESS_MEMORY:]
    receipts = output.get('workspace_receipts') or []
    receipt = receipts[-1] if receipts and isinstance(receipts[-1], dict) else {}
    count = current.get('without_progress', 0)
    # The terminal host verified this process and enforces its original timeout.
    # Watching it does not add useful evidence, nor is it an execution loop.
    external = (receipt.get('action') in {'terminal_start', 'terminal_poll', 'code_intelligence'}
                and receipt.get('state') == 'RUNNING' and receipt.get('process_id')
                and receipt.get('session_id') and receipt.get('head_sha') == source)
    observed = observation_identity(receipt) if receipt.get('head_sha') == source else None
    if external:
        outcome = 'WAITING_EXTERNAL_PROCESS'
    elif observed and observed not in seen:
        seen = (seen + [observed])[-PROGRESS_MEMORY:]
        count, outcome = 0, 'NEW_OBSERVATION'
    else:
        count, outcome = count + 1, 'NO_NEW_OBSERVATION'
    progress = {'schema_version': 1, 'binding': binding, 'source_sha': source,
                'observations': seen, 'without_progress': count, 'limit': NO_PROGRESS_LIMIT,
                'last_outcome': outcome, 'last_action': receipt.get('action'),
                'checkpoint_revision': job['revision'] + 1, 'completion_authority': False}
    data['substantive_progress'] = progress
    return count >= NO_PROGRESS_LIMIT


def progress_summary(job):
    progress = job.get('data', {}).get('substantive_progress')
    if not isinstance(progress, dict):
        return None
    return {key: progress.get(key) for key in ('source_sha', 'without_progress', 'limit',
            'last_outcome', 'last_action', 'checkpoint_revision', 'completion_authority')}


def _transport_prerequisite(error):
    # Match the transport retry guard even when a client wraps the exception.
    seen = set()
    while error is not None and id(error) not in seen and len(seen) < 16:
        seen.add(id(error))
        if isinstance(error, (ssl.SSLError, requests.exceptions.SSLError)):
            return 'TLS_VALIDATION', 'REVIEW_ENDPOINT_TRUST'
        if isinstance(error, requests.exceptions.ProxyError):
            return 'PROXY_CONFIGURATION', 'REVIEW_APPROVED_NETWORK_ROUTE'
        error = error.__cause__ or error.__context__
    return None


def classify_failure(error, *, http_status=None, transient=False, rate_limited=False,
                     model_readiness=False, backend_readiness=False, host_interrupted=False,
                     requires_reconciliation=False):
    """Normalize observed causes while leaving replay/authorization to the kernel.

    No provider message, URL, filesystem path or exception text enters this
    projection. Unknown writes take precedence over every apparent retry cause.
    """
    category, condition, action = 'UNCLASSIFIED', 'PREREQUISITE', 'REVIEW_RETAINED_EVIDENCE'
    if requires_reconciliation:
        category, condition, action = 'MUTATION_OUTCOME', 'UNKNOWN', 'RECONCILE_REMOTE_OUTCOME'
    elif host_interrupted:
        category, condition, action = 'HOST_LIFECYCLE', 'TEMPORARY', 'RESUME_SAVED_STAGE'
    elif rate_limited:
        category, condition, action = 'PROVIDER_QUOTA', 'TEMPORARY', 'WAIT_FOR_PROVIDER_CAPACITY'
    elif model_readiness:
        category, condition, action = 'MODEL_READINESS', 'TEMPORARY', 'WAIT_FOR_SELECTED_MODEL'
    elif backend_readiness:
        category, condition, action = 'INFERENCE_TRANSPORT', 'TEMPORARY', 'WAIT_FOR_SELECTED_BACKEND'
    elif isinstance(error, sqlite3.Error):
        category, condition, action = 'DURABLE_STORAGE', 'PREREQUISITE', 'RESTORE_DURABLE_STORAGE'
    elif isinstance(error, OSError) and error.errno in {
            errno.ENOSPC, getattr(errno, 'EDQUOT', -1), errno.EROFS, errno.EIO, errno.EMFILE, errno.ENFILE}:
        category, condition, action = 'DURABLE_STORAGE', 'PREREQUISITE', 'RESTORE_DURABLE_STORAGE'
    elif prerequisite := _transport_prerequisite(error):
        category, action = prerequisite
    elif http_status == 413:
        category, action = 'REQUEST_CAPACITY', 'REPLAN_WITHIN_REQUEST_LIMIT'
    elif http_status in {409, 412}:
        category, action = 'RESOURCE_CONFLICT', 'REFRESH_AND_REVALIDATE_PRECONDITIONS'
    elif http_status == 401:
        category, condition, action = 'AUTHENTICATION', 'PREREQUISITE', 'RESTORE_SELECTED_ACCOUNT_AUTHENTICATION'
    elif http_status == 402:
        category, condition, action = 'PROVIDER_CREDITS', 'PREREQUISITE', 'RESTORE_PROVIDER_CREDITS'
    elif http_status == 403 or isinstance(error, PermissionError):
        category, condition, action = 'AUTHORIZATION', 'PREREQUISITE', 'REVIEW_CURRENT_EXECUTION_AUTHORITY'
    elif isinstance(error, InterruptedError):
        category, condition, action = 'EXECUTION_INTERRUPTED', 'PREREQUISITE', 'REVIEW_CANCELLATION_AND_LIMITS'
    elif transient:
        category, condition, action = 'TRANSPORT', 'TEMPORARY', 'RETRY_ORIGINAL_STAGE_WITHIN_BUDGET'
    elif isinstance(error, ExecutionBindingError):
        code = error.code
        if code.startswith(('EXECUTION_ARTIFACT_', 'WORKSPACE_CHECKPOINT_')):
            category, action = 'DURABLE_STORAGE', 'RESTORE_DURABLE_STORAGE'
        elif code.startswith(('EXECUTION_CONTEXT_', 'EXECUTION_CAPACITY_', 'EXECUTION_BUDGET_', 'EXECUTION_MODEL_',
                              'EXECUTION_BACKEND_', 'EXECUTION_METADATA_')):
            category, action = 'INFERENCE_ADMISSION', 'REVIEW_SELECTED_MODEL_CAPACITY'
        else:
            category, action = 'EXECUTION_CONTRACT', 'REVIEW_BOUND_EXECUTION_CONTRACT'
    elif isinstance(error, (ValueError, TypeError)) or http_status is not None and 400 <= http_status < 500:
        category, condition, action = 'INPUT_CONTRACT', 'PERMANENT', 'REVIEW_REJECTED_STAGE_INPUTS'
    return {'schema_version': 1, 'category': category, 'condition': condition,
            'recovery_action': action, 'requires_reconciliation': requires_reconciliation,
            'authorizes_retry': False, 'requires_original_criterion_verification': True}


def continuous_progress(job):
    session = job.get('execution_session')
    if session is not None:
        return {'session': session['number'], 'session_limit': CONTINUOUS_SESSIONS,
                'confirmed_steps': job['steps'], 'verified_milestones': len(job['milestones'])}


def retry_summary(job, *, active_only=False):
    wait = job.get('provider_wait')
    if not wait and not active_only:
        wait = job.get('data', {}).get('latest_retry')
    if not isinstance(wait, dict):
        return None
    source, attempts = wait.get('source'), wait.get('attempts')
    if source not in RETRY_SOURCES or type(attempts) is not int or not 0 <= attempts <= 16000000:
        return None
    summary = {'source': source, 'attempts': attempts}
    if wait.get('stage') in RETRY_STAGES:
        summary['stage'] = wait['stage']
    if wait.get('outcome') in RETRY_OUTCOMES:
        summary['outcome'] = wait['outcome']
    return summary
