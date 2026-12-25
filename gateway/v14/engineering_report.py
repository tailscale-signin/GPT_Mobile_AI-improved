"""Deterministic final/partial content assembled from persisted evidence only."""
from v14.pull_change_review import current_review
from v14.engineering_branch_review import current_branch_review
from v14.engineering_scope import accepted_scope
from v14.engineering_recovery import continuous_progress
from collections import Counter
import re
from v14.diagnostic_support import terminal_receipt
from v14.graph_context import public_graph_receipt
from v14.evidence import verification_only


def interrupted_read(job, role, error):
    """Verify a retained acquisition independently of the unavailable answer model."""
    import requests
    from gateway_v13_runtime import GatewayContractError
    from v14.batch import is_rate_limit_response
    from v14.engineering_backend import blob_sha
    from v14.execution_binding import ExecutionBindingError
    scope = accepted_scope(job['request'])
    if {'read': 'repository answerer', 'plan': 'repository planner'}.get(scope) != role:
        return None
    response = getattr(error, 'response', None)
    if isinstance(error, ExecutionBindingError) and error.code in {
            'EXECUTION_RUN_BUDGET_EXHAUSTED', 'EXECUTION_CONTEXT_EXHAUSTED', 'EXECUTION_FINAL_TIME_RESERVED',
            'EXECUTION_MODEL_UNAVAILABLE', 'EXECUTION_PROVIDER_UNAVAILABLE', 'EXECUTION_BACKEND_UNAVAILABLE',
            'EXECUTION_METADATA_DEADLINE'}:
        code = error.code
    elif isinstance(error, GatewayContractError) and error.code in {
            'backend_stream_interrupted', 'backend_timeout', 'backend_deadline_exceeded'}:
        code = error.code
    elif isinstance(error, requests.HTTPError) and response is not None and is_rate_limit_response(
            response.status_code, response.headers):
        code = 'PROVIDER_RATE_LIMITED'
    elif isinstance(error, (requests.Timeout, requests.ConnectionError)) and not isinstance(error, requests.exceptions.SSLError):
        code = 'EXECUTION_PROVIDER_UNAVAILABLE'
    else:
        return None
    data = job['data']
    head, progress = data.get('head_sha'), data.get('source_read_progress') or {}
    files, tree = data.get('files') or {}, data.get('tree') or {}
    total = progress.get('requested_count')
    if (not files or not isinstance(head, str) or not re.fullmatch('[0-9a-f]{40}', head)
            or data.get('execution_integrity') in {'CONTRADICTED', 'UNAVAILABLE'}
            or progress.get('schema') != 'gateway.source-read-progress.v1' or progress.get('head_sha') != head
            or progress.get('state') not in {'COMPLETE', 'PARTIAL'} or progress.get('writes_authorized_by_progress') is not False
            or type(total) is not int or not len(files) <= total <= 60
            or progress.get('completed_count') != len(files) or progress.get('completed_paths') != sorted(files)
            or progress.get('remaining_count') != total - len(files)):
        return None
    for path, value in files.items():
        content = value.get('content')
        if (not isinstance(content, str) or value.get('read_head_sha', head) != head
                or value.get('sha') != tree.get(path, {}).get('sha') or blob_sha(content) != value.get('sha')):
            return None
    paths = sorted(files)
    summary = (f"Verified {len(paths)} of {total} planned source files at {head}. "
               "The selected model could not finish the requested analysis.")
    return {'answer': summary, 'read_report': {'answer': summary, 'paths': paths,
            'limitations': [code, 'The requested analysis remains unfinished.']},
            'scope_verification': {'scope': scope, 'repository_mutations': 0, 'head_sha': head, 'read_paths': paths,
                                   'source_coverage_complete': len(paths) == total, 'delivered': False},
            'partial_read': {'status': 'PARTIAL', 'head_sha': head, 'reason': code,
                             'verified_files': len(paths), 'requested_files': total, 'analysis_complete': False}}


def ci_failure_summary(data):
    """Render only status and revision verified by the persisted inspection."""
    post = data.get('post_merge') or {}
    merge = data.get('merge_sha')
    if post.get('status') == 'FAILED' and re.fullmatch(r'[0-9a-f]{40}', str(merge)) and post.get('merge_sha') == merge:
        return f'Post-merge verification failed at {merge[:12]}. Review the checks and release evidence for this merge.'
    ci = data.get('ci') or {}
    head = data.get('head_sha')
    pr = data.get('pr')
    verdict = ci.get('ci_verdict')
    if (post or type(pr) is not int or pr < 1 or ci.get('pr') != pr or not re.fullmatch(r'[0-9a-f]{40}', str(head))
            or ci.get('head_sha') != head or verdict not in {'FAILED', 'BLOCKED'} or not ci.get('checks')
            or ci.get('checks_failed' if verdict == 'FAILED' else 'checks_blocked') is not True):
        return None
    return f'CI {"failed" if verdict == "FAILED" else "is blocked"} on PR #{pr} at {head[:12]}. Review the check results for this revision.'


def build_report(job, state, verification, *, committed_revision=None):
    # Legacy journals and provider metadata can still carry a sign-in of this
    # Gateway. All other text stays exact. Do not alter the underlying proof.
    from v14.engineering_secret_scan import model_projection
    return model_projection(_assemble_report(job, state, verification, committed_revision))


def _assemble_report(job, state, verification, committed_revision):
    receipt_job = dict(job, revision=committed_revision) if committed_revision is not None else job
    receipt = terminal_receipt(receipt_job, state, verification)
    data = job['data']
    task_scope = accepted_scope(job['request'])
    latest_retry = data.get('latest_retry')
    recovery_evidence = {'continuous_progress': continuous_progress(job),
                         'last_retry': latest_retry, 'retry_history': data.get('retry_history', []),
                         'availability': 'AVAILABLE' if latest_retry or data.get('local_source_fallbacks') or data.get('source_read_progress') else 'NOT_RECORDED',
                         'local_source_fallbacks': data.get('local_source_fallbacks', [])[-32:],
                         'source_read_progress': data.get('source_read_progress')}
    if task_scope in {'read', 'plan'}:
        return {'schema_version': 1, 'job_id': job['id'], 'request_id': job['request']['request_id'],
                'terminal_receipt': receipt, 'recovery_evidence': recovery_evidence,
                'status': state, 'task_scope': task_scope, 'repository': job['request']['repository'],
                'branch': job['request']['branch'], 'head_sha': data.get('head_sha'),
                'binding_id': job['request'].get('execution_binding_id'),
                'summary': data.get('answer') or job.get('message', ''), 'repository_writes_authorized': False,
                'inspected_paths': (data.get('read_report') or {}).get('paths', []),
                'limitations': (data.get('read_report') or {}).get('limitations', []),
                'scope_verification': data.get('scope_verification'), 'repository_mutations': 0,
                'source_comparison': {key: value for key, value in (data.get('source_comparison') or {}).items() if key not in {'patch', 'patch_ref'}},
                'graph_retrieval': public_graph_receipt(data.get('graph_retrieval')),
                'tests_executed': False, 'merge_performed': False,
                'benchmark_status': 'NOT_MEASURED', 'device_performance': 'NOT_MEASURED'}
    requirements = verification.get('requirements', [])
    counts = dict(Counter(row['status'] for row in requirements))
    completed = state == 'COMPLETED' and verification.get('passed') is True
    summary = job.get('message', 'Work is retained with incomplete verification.')
    if completed:
        summary = ('The configured behavior was verified at the unchanged revision; no repository mutation was performed.'
                   if verification_only(job['request']) else 'All configured feature evidence and the approved merge were verified.')
    elif state in {'FAILED', 'NEEDS_INPUT'}:
        summary = ci_failure_summary(data) or summary
    return {'schema_version': 1, 'job_id': job['id'], 'request_id': job['request']['request_id'],
            'terminal_receipt': receipt, 'recovery_evidence': recovery_evidence,
            'status': 'COMPLETED' if completed else 'CANCELLED' if state == 'CANCELLED' else 'PARTIAL_UNVERIFIED',
            'repository': job['request']['repository'], 'branch': job['request']['branch'],
            'head_sha': data.get('head_sha'), 'merge_sha': data.get('merge_sha'),
            'binding_id': job['request'].get('execution_binding_id'),
            'verification_only': verification_only(job['request']), 'change_review': current_review(data, verification),
            'branch_change_review': current_branch_review(data), 'full_validation': data.get('full_validation'),
            'summary': summary,
            'requirements_total': len(requirements), 'requirement_counts': counts, 'requirements': requirements,
            'confirmed_milestones': job.get('milestones', []), 'changed_paths': data.get('changed_paths', []),
            'checks': data.get('readiness', {}).get('checks', []), 'blocked_steps': verification.get('failures', []),
            'latest_evidence': data.get('latest_evidence'), 'latest_operation': data.get('latest_operation'),
            'latest_execution_receipt': data.get('latest_execution_receipt'),
            'post_merge': data.get('post_merge'), 'qualified_revision': (data.get('post_merge') or {}).get('qualified_revision'), 'source_preparation': data.get('source_preparation'),
            'context_compaction': data.get('context_compaction'),
            'workspace': {'iterations': data.get('workspace_iterations', 0),
                          'receipt_digests': [row.get('receipt_sha256') for row in data.get('workspace_receipts', [])],
                          'source_sha': data.get('head_sha'), 'active_instructions': data.get('active_instructions', []),
                          'hooks': [hook for hook in (data.get('after_edit_hook'), data.get('before_publish_hook')) if hook]},
            'ci_verdict': data.get('ci', {}).get('ci_verdict') if isinstance(data.get('ci'), dict) else None,
            'graph_retrieval': public_graph_receipt(data.get('graph_retrieval')),
            'artifact_refs': [value for value in data.values() if isinstance(value, dict) and value.get('result_ref')],
            'benchmark_status': 'NOT_MEASURED', 'device_performance': 'NOT_MEASURED',
            'recovery': 'Read this same durable job and its operation receipts before continuing; unknown writes are never replay permission.'}
