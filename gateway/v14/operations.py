"""Reviewed operation semantics; remote readOnly hints never waive mutation fences."""
import json
import re
IMMUTABLE_READ='immutable_read'
MUTABLE_READ='mutable_read'
MUTATION='mutation'
_READS={'get_file_contents','get_commit','list_commits','list_branches','list_tags','get_pull_request','pull_request_read','list_pull_requests','search_pull_requests','get_issue','issue_read','list_issues','search_issues','search_code','search_repositories','get_repository','get_tree','get_blob','get_workflow','list_workflow_runs','get_workflow_run','get_workflow_run_logs','get_job_logs','list_releases','get_latest_release','get_release_by_tag','get_me','list_workflow_jobs','list_workflow_run_artifacts','get_workflow_job','get_copilot_space','list_copilot_spaces'}
# Only a version selector that the particular endpoint actually consumes can
# prove immutable content. An unrelated hash may merely be filter metadata.
_SELECTORS = {'get_file_contents': {'ref'}, 'get_commit': {'sha', 'ref'},
              'get_tree': {'tree_sha', 'sha'}, 'get_blob': {'blob_sha', 'sha'}}
_REVISION_FIELDS = frozenset({'sha', 'ref', 'tree_sha', 'blob_sha', 'commit_sha', 'revision', 'branch',
                              'tag', 'branch_name', 'commit', 'version', 'head', 'base'})


def operation_class(tool, arguments):
    if tool not in _READS:
        return MUTATION
    if tool in _SELECTORS and isinstance(arguments, dict):
        present = _REVISION_FIELDS.intersection(arguments)
        if len(present) == 1 and present <= _SELECTORS[tool]:
            value = arguments[next(iter(present))]
            if isinstance(value, str) and re.fullmatch(r'[0-9a-fA-F]{40}(?:[0-9a-fA-F]{24})?', value):
                return IMMUTABLE_READ
    return MUTABLE_READ


def select_equivalent(definitions, metadata):
    """Collapse explicit aliases only under the same authority, effect and full input contract."""
    selected, seen = [], set()
    for item in definitions:
        fn = item['function']
        meta = metadata.get(fn['name'], {})
        operation, scope = meta.get('equivalentOperation'), meta.get('authorizationScope')
        if all(isinstance(value, str) and value.strip() and len(value) <= 256 for value in (operation, scope)):
            schema = meta.get('inputSchema', fn.get('parameters', {}))
            # Use the unabridged schema. The display version can omit constraints.
            contract = json.dumps(schema, sort_keys=True, separators=(',', ':'), allow_nan=False)
            key = (operation, scope, operation_class(meta.get('tool'), {}), contract)
            if key in seen:
                continue
            seen.add(key)
        selected.append(item)
    return selected
