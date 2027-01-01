"""Progressive model-facing tool guidance for the current task profile.

Discovery does not confer authority: every action still checks source, policy,
lease and scope. Optional external inference is never enabled by model text.
"""


def tools(job):
    from v14.workspace_git import ACTIONS as GIT_ACTIONS, worker_enabled
    profile = job['data'].get('workspace_tool_profile') or {}
    if profile and profile.get('head_sha') == job['data'].get('head_sha'):
        from v14.workspace_intelligence import tools as selected_tools
        selected, missing = selected_tools(job, profile['profile'])
        if profile['profile'] == 'edit' and worker_enabled(job):
            selected = sorted(set(selected) | GIT_ACTIONS)
        return {'profile': profile['profile'], 'actions': selected, 'missing_tools': missing,
                'scope': 'DISCOVERY_ONLY', 'grants_authority': False}
    from v14.workspace_workers import ROLES
    actions = set().union(*ROLES.values()) | {'candidates', 'tool_profile', 'worker', 'worker_wave', 'worker_status', 'worker_cancel',
        'task_plan', 'task_plan_status', 'task_plan_complete', 'context_pack', 'context_summary', 'task_context_bundle', 'evidence_query', 'integration_status',
        'integration_call', 'next_edit', 'next_edit_validate', 'terminal_open', 'terminal_start', 'terminal_poll',
        'terminal_cancel', 'terminal_close', 'terminal_fork', 'terminal_switch', 'terminal_timeline', 'code_intelligence',
        'agent_status', 'agent_events', 'agent_artifacts', 'agent_import', 'requirements', 'skills', 'skill', 'workflow_step',
        'workflow_batch', 'workflow_batch_status', 'workflow_batch_step', 'progress', 'revert_preview',
        'compile_module', 'lint_changed_files', 'check_patch', 'github_surface', 'repository_assets', 'dependency_update',
        'git_status', 'git_conflict'}
    if worker_enabled(job):
        actions |= GIT_ACTIONS
    return {'profile': 'default', 'actions': sorted(actions), 'missing_tools': [],
            'scope': 'DISCOVERY_ONLY', 'grants_authority': False}


def instruction(job):
    discovery = tools(job)
    selected = set(discovery['actions'])
    default = discovery['profile'] == 'default'
    chunks = ['To investigate, return {"workspace_action":{"action":"one discovered action",'
              '"head_sha":"exact current head",...}}. Use task_tools for the current discovery profile. '
              'tool_profile with profile plan/edit/review/test/retrieve changes discovery within the existing authority. ']

    def add(actions, guidance):
        if default or selected.intersection(actions):
            chunks.append(guidance)

    add({'paths', 'glob', 'search', 'repo_search', 'symbols', 'relationships', 'explore'},
        'paths uses a literal query and offset; glob uses observed filename patterns. search with paths searches selected files; '
        'repo_search or search without paths searches the pinned repository using query, mode literal/regex, glob and cursor. '
        'explore ranks task-relevant graph context; symbols and relationships inspect revision-bound source relationships. '
        'Follow next_cursor until relevant source is found; no index result is runtime proof. ')
    add({'read', 'instructions'},
        'read takes path, start_line and line_count (1–200). Read exact cited ranges before editing, including every incomplete applicable instruction. '
        'instructions with paths loads path-specific conventions. Use hunks:[{start_line:1,old:exact old text,new:replacement}] for repeated anchors. ')
    add({'syntax_symbols'},
        'syntax_symbols takes an observed path and returns exact declaration identities for Python, Kotlin, Java, JavaScript or TypeScript. '
        'Follow its next_cursor as cursor. Navigation does not inspect source: read the full declaration range before editing. '
        'A normal file change may use symbol_edits:[{symbol_id,expected_sha256,replacement}] with the observed expected_blob_sha. '
        'Replacements use exact declaration bytes; Python declarations include whole lines and indentation. '
        'The entire resulting file must parse. Coordinate up to 20 files in one ordinary proposal and run approved checks. ')
    add({'checks'}, 'checks lists approved checks. ')
    add({'git_status'},
        'git_status reads a retained native merge/rebase by operation_id. '
        'When the admitted host policy enables the local workspace, the primary implementation owner can use git_merge/git_rebase '
        'with a stable operation_id, observed target_branch and target_sha; rebase also needs the exact common upstream_sha. '
        'git_conflict reads an observed conflicting path with start_line and line_count; follow next_line to read all its current text. '
        'git_resolve takes the observed snapshot_sha256 and resolutions:[{path,working_sha256,content}]. '
        'git_continue/git_abort take that same current snapshot; git_import retains the completed result as an unverified candidate. '
        'Explicit workspace controls use the same scope, lease and intent fences. '
        'Unresolved or interrupted transformations retain their original operation; never create a second ID to evade uncertainty. '
        'An imported candidate must pass the ordinary review and validation path before publication. ')
    add({'repository_assets'},
        'repository_assets with operation inventory discovers exact-source submodules, LFS declarations and dependency manifests. '
        'Use operation submodules to reconcile gitlinks with .gitmodules; lfs_attributes/lfs_configuration/manifest inspect an observed path; '
        'lfs_pointer inspects one observed source file for an object identifier and size. Continue with next_offset as offset. '
        'External content is never fetched or executed. Attribute rules are lexical observations; manifest coverage and unresolved specifications stay explicit. ')
    add({'dependency_update'},
        'dependency_update with operation list shows exact host-approved resolver recipes. '
        'After retaining an inspected manifest patch as a candidate, use operation resolve, update_id, candidate_check_id and a stable attempt_id. '
        'The parent runs the approved offline resolver in an isolated checkout, retains only declared lockfiles, '
        'then runs all approved compatibility checks against the combined candidate. Reuse the same attempt identity after interruption. '
        'An unknown resolver outcome blocks replacement attempts. operation reconcile checks the original validation-resource journal; '
        'only confirmed retirement permits a new attempt_id. READY_FOR_REVIEW still requires complete final validation. ')
    add({'github_surface'},
        'github_surface with operation capabilities advertises named read-only GitHub inspections for this repository. '
        'Select an advertised operation, unique capture_id and any required identifier; follow its exact next_cursor as cursor with the same arguments. '
        'Retained result_ref contains every projected row when the preview is bounded; use next_result_offset as result_offset with that same page cursor to read the rest. '
        'discussion_replies takes comment_id from a captured discussion_comments page; package_versions takes package_id from a captured packages page. '
        'Supply its original parent_capture_id and parent_page_cursor, omitting parent_page_cursor for the first page. '
        'Cached child pages still require a live parent identity check under the original account, repository, task, source and policy. '
        'Pagination completeness is not an atomic snapshot or acceptance proof. '
        'A missing or denied security capability is unavailable, never an empty alert inventory. ')
    add({'discover_tests'},
        'discover_tests lists cases and approved_check_indices; page its exact next_cursor as cursor, including within large files. ')
    add({'affected_tests'},
        'affected_tests takes paths for observed changed source, or candidate_check_id for a retained patch. '
        'It combines source relationships and available exact-revision JVM call evidence, identifies changed tests and missing candidate coverage, '
        'and returns a bounded discover_tests request with paths. Page next_cursor as cursor with the same selection. '
        'Discover matching cases before selecting an approved check_index. '
        'Candidates are not passing tests; missing or partial dependencies never waive full final validation. ')
    add({'test_update'},
        'test_update attaches inspected test-only proposal edits to an existing implementation candidate_check_id. '
        'Copy selection_id from affected_tests for that exact candidate and select an approved test check_index. '
        'The original implementation bytes are preserved; already changed test paths require parent reconciliation. '
        'The returned candidate contains both implementation and tests and still requires complete final review. ')
    add({'check'},
        'check takes check_index and optionally proposal with the normal changes contract; omitting proposal tests unchanged source. '
        'To extend a retained implementation use check with candidate_check_id, extend_candidate:true and proposal.changes. '
        'Link each additional change to a retained implementation path with for_source. Use affected_tests and read exact test blobs first. '
        'Use ordinary changes for test files. For a fully inspected libs.versions.toml alias or simple requirements.txt pin, '
        'include path, expected_blob_sha, for_source and version_edit:{name,old,new}. Preserve lock and checksum policy. '
        'Run the combined patch and select the new check ID. Use a unique attempt_id only for a deliberate fresh execution. '
        'Only host-approved commands execute; one exploratory check never replaces complete final validation. ')
    add({'run_test', 'compile_module', 'lint_changed_files', 'check_patch'},
        'run_test/compile_module/lint_changed_files/check_patch select an observed check_index, never command strings. '
        'Only host-approved commands execute; one exploratory check never replaces complete final validation. ')
    add({'check_output', 'inspect_failure'},
        'check_output takes check_id, start_line and line_count to read existing output. inspect_failure reads retained check evidence. ')
    add({'candidates', 'candidate_files', 'compare_candidates'},
        'candidates lists retained patches; candidate_files takes candidate_check_id. compare_candidates takes left_check_id, right_check_id and offset from next_offset. '
        'Finalize an unchanged tested candidate with {"candidate_check_id":"exact retained check ID","summary":"..."}. ')
    add({'worker', 'worker_wave'},
        'worker takes worker_id, objective, role planner/retrieval/editor/reviewer/test worker, observed paths, depends_on and budget (2–12 calls). '
        'worker_cancel takes an existing worker_id and retires it between calls. '
        'Optional task_package_id explicitly binds a worker to a current accepted work package with the same role and explicit paths. Without it, the host records a unique exact role/path match at admission; ambiguous scopes remain unassigned. Read task_plan_status first. '
        'Repeat the same worker_id to continue its immutable scope. worker_wave takes workers:[worker arguments] and runs dependency-ready read-only workers concurrently; '
        'edit/check operations retain serialized shared budgets. Overlapping writable paths wait for their earlier worker lease; an unknown outcome retains its lease. '
        'Within the submitted wave, the host prioritizes a unique verified repair candidate and then workers that unlock dependent work. A recommendation does not authorize changes. '
        'evidence_inputs accepts original receipt hashes. output_schema FINDINGS_V1, CLAIMS_V1 or IMPLEMENTATION_PLAN_V1 and stopping_condition FINDINGS_OR_BUDGET or CITED_FINDINGS_OR_BUDGET are fixed at admission. '
        'CLAIMS_V1 returns findings plus claims:[{id,claim,supports:[receipt hashes],refutes:[receipt hashes]}]; retain opposing evidence and unresolved disagreements. '
        'Assign IMPLEMENTATION_PLAN_V1 to a planner with explicit paths covering accepted criteria and their prerequisites. '
        'It proposes dependency-ordered items citing actual read receipts. Only the parent can adopt a plan. '
        'Worker routes remain the selected parent route. Select a worker candidate for normal review. ')
    add({'task_plan', 'task_plan_status', 'task_plan_complete'},
        'task_plan takes items:[{id,requirement_ids,depends_on,paths,role}] and must cover all accepted requirements. '
        'Accepted requirement prerequisites are added automatically. To revise pending packages after new evidence, '
        'supply expected_plan_revision from task_plan_status and a concise reason; current verified packages are preserved. '
        'task_plan_status reports readiness. task_plan_complete takes id and receipt_sha256:[exact passing check receipts]; prose cannot complete a task. ')
    add({'terminal_open', 'terminal_start', 'code_intelligence'},
        'An opted-in offline terminal uses terminal_open with session_id and optional candidate_check_id; terminal_start takes unique process_id, argv, cwd, env and timeout_seconds. '
        'terminal_poll uses process_id and byte offset; terminal_cancel/terminal_close end retained work. Reuse original IDs to reconcile. '
        'terminal_timeline lists checkouts; terminal_fork creates an isolated pinned-base or candidate checkout; terminal_switch selects a retained session. '
        'code_intelligence uses the open session, process_id, language kotlin/python/typescript, path, one-based line, UTF-16 column, '
        'operation definition/references/implementations/diagnostics/callers/callees/supertypes/subtypes/rename_preview and optional new_name. '
        'Hierarchy operations return exact page counts and hierarchy_next_cursor; continue with hierarchy_cursor under a new process_id in the same source/session. '
        'Optional hierarchy_limit is 1–8. Null server results remain unknown. Poll for results. Missing servers need lexical fallback. ')
    if default:
        chunks.append('task_context_bundle retrieves current exact source ranges, related tests and reference sections using variant CURRENT/REFERENCE/TASK/SEMANTIC and budget_bytes. '
                      'evidence_query finds retained receipt references using exact filters action/path/check_id/requirement_id/receipt_sha256 and the returned cursor. '
                      'It returns source ranges and check identities without repeating remote reads; an incomplete index or a receipt match never completes a review. '
                      'context_summary retains a bounded extractive summary and immutable evidence references. context_pack takes selected paths or ranges and engine builtin/repomix; '
                      'only an installed host-approved Repomix is used. integration_status discovers configured versioned-docs/browser tools; '
                      'integration_call must use an observed integration, exact tool and its input schema. '
                      'next_edit takes path and instruction only for a selected LOCAL_ONLY binding; next_edit_validate takes next_edit_id and approved check_index. '
                      'Suggestions never apply themselves. agent_status/agent_events/agent_artifacts/agent_import take an existing run_id; '
                      'agent_start, agent_compare, steering and plan approval require an authenticated human workspace command. Never manufacture consent. '
                      'revert_preview takes commit_sha; inspect affected conventions before returning {"revert_commit":"sha","summary":"reason"} for ordinary validation. ')
    chunks.append('requirements with offset reads acceptance requirements in groups of four. skills lists procedure/skill identities; skill with name loads one procedure. '
                  'workflow_step takes zero-based step and receipt_sha256. workflow_batch takes dependency-ordered items [{id,depends_on}]; '
                  'page workflow_batch_status and record workflow_batch_step with id, step and receipt_sha256. '
                  'progress with hypothesis, next_action and tried retains working notes. Add hypothesis_id and expected_observation to retain a named claim, '
                  'with supports/refutes containing exact current receipt hashes. These are working inferences, not completion proof. '
                  'When strategy_adjustment reports repeated immutable ranges, use its exact next range or task-context suggestion to acquire new evidence. '
                  'Each action continues this same bounded task. ')
    return ''.join(chunks)
