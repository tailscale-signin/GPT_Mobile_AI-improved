"""Review an observed branch move without writing to either Git ref."""
import hashlib
import json
import unicodedata
from pathlib import PurePosixPath


def protected_paths(job, safe_path):
    data, request = job['data'], job['request']
    paths = set(data.get('reconciliation_scope', []))
    paths.update(data.get('changed_paths') or ())
    if 'result_ref' in (data.get('files') or {}):
        raise ValueError('Restore the private file selection before comparing changes')
    paths.update(data.get('files') or {})
    paths.update(change['path'] for change in data.get('changes', []))
    paths.update((data.get('plan') or {}).get('paths', []))
    paths.update(path.rstrip('/') for path in request.get('review_scope_paths', ()))
    for criterion in request.get('acceptance', []):
        paths.update(criterion.get('paths', []))
    for worker in (data.get('workspace_workers') or {}).values():
        paths.update(worker.get('paths', []))
    for update in (data.get('workspace_dependency_updates') or {}).values():
        if update.get('source_sha') == data.get('head_sha'):
            paths.update(update.get('manifest_paths', []))
            paths.update(update.get('lockfile_paths', []))
    return {safe_path(path) for path in paths}


def path_key(path):
    # Workspace checkouts can be case insensitive and normalize Unicode.
    return '/'.join(unicodedata.normalize('NFC', part).casefold().rstrip(' .') for part in path.split('/'))


def analyze(job, comparison, protected, safe_path):
    """Compare both sides of each rename and both directions of file/directory replacement."""
    review = job['data']['branch_change_review']
    if (not isinstance(comparison, dict) or comparison.get('status') != 'ahead'
            or not isinstance(comparison.get('merge_base_commit'), dict)
            or comparison['merge_base_commit'].get('sha') != review['previous_head']):
        review['state'] = 'ANCESTRY_UNPROVEN'
        return False
    files = comparison.get('files')
    # The compare endpoint stops returning paths at 300, even with commit pagination.
    if not isinstance(files, list) or not 0 < len(files) < 300:
        review['state'] = 'INVENTORY_UNPROVEN'
        return False
    pairs = []
    destinations = set()
    changed = set()
    for row in files:
        if not isinstance(row, dict) or row.get('status') not in ('added', 'removed', 'modified', 'renamed', 'copied', 'changed'):
            raise ValueError('Unknown comparison entry')
        name = safe_path(row.get('filename'))
        if name in destinations:
            raise ValueError('Duplicate comparison destination')
        destinations.add(name)
        old = None
        if row['status'] in ('renamed', 'copied') or 'previous_filename' in row:
            old = safe_path(row.get('previous_filename'))
            changed.add(old)
        changed.add(name)
        pairs.append((name, old, row['status']))
    keys = {path_key(path) for path in protected}
    parents = {str(parent) for path in keys for parent in PurePosixPath(path).parents}
    conflicts = []
    for name in sorted(changed):
        key = path_key(name)
        if (key.split('/')[0] in {'.github', '.git'} or key.split('/')[-1] in {
                'agents.md', '.gitattributes', '.gitmodules', 'gradlew', 'gradlew.bat', 'settings.gradle',
                'settings.gradle.kts', 'build.gradle', 'build.gradle.kts', 'gradle.properties', 'gradle-wrapper.properties'}):
            reason = 'POLICY_OR_BUILD'
        elif key in keys:
            reason = 'SAME_PATH'
        elif key in parents or any(str(parent) in keys for parent in PurePosixPath(key).parents):
            reason = 'DIRECTORY_OVERLAP'
        else:
            continue
        conflicts.append({'path': name, 'reason': reason})
    review.update(changed_paths=len(changed), conflict_count=len(conflicts), conflicts=conflicts[:12],
                  changes_sha256=hashlib.sha256(json.dumps(sorted(pairs), separators=(',', ':')).encode()).hexdigest(),
                  state='CONFLICT' if conflicts else 'DISJOINT')
    return not conflicts


def invalidate(data, *, adopted=False):
    """Drop revision-dependent projections. Journaled history and consumed budgets survive."""
    for name in ('readiness', 'ci', 'completion_verification', 'criterion_receipts', 'branch_validated_head',
                 'review', 'ci_repair_observation', 'full_validation', 'local_validation', 'workspace_checks', 'requirement_evidence_refs'):
        data.pop(name, None)
    if not adopted:
        return
    for name in ('tree', 'files', 'changes', 'graph_retrieval', 'read_batch', 'source_preparation', 'source_comparison', 'active_instructions',
                 'workspace_receipts', 'last_workspace_request', 'workspace_task_plan', 'workspace_tool_profile', 'workspace_summaries',
                 'workspace_hypotheses', 'workspace_context_pack', 'workspace_next_edits', 'workspace_workers', 'workspace_dependency_updates',
                 'progress_notes', 'workflow', 'workflow_batch', 'after_edit_hook', 'summary', 'workspace_continue'):
        data.pop(name, None)
    data['plan'] = {'paths': [], 'plan': 'Select fresh source at the adopted PR revision before repair.'}


def has_open_leases(data):
    from v14.workspace_workers import RETIRED_STATES
    return (any(update.get('state') in {'RESOLVING', 'RECONCILIATION_REQUIRED'}
                for update in (data.get('workspace_dependency_updates') or {}).values()) or
            any(worker.get('state') not in RETIRED_STATES
               or (worker.get('write_lease') or {}).get('state') in ('ACTIVE', 'RESERVED')
               for worker in (data.get('workspace_workers') or {}).values()))


def current_branch_review(data):
    review = data.get('branch_change_review')
    if (isinstance(review, dict) and review.get('pr') == data.get('pr')
            and data.get('head_sha') in (review['previous_head'], review['observed_head_sha'])):
        return review
    return None
