package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubCiObservationReport
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubLookupRoute
import dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryRead
import dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestCompletion
import dev.chungjungsoo.gptmobile.data.github.GitHubReviewComparison
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity
import dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One request's target for planning, schema selection and evidence. Execution checks live grants separately. */
internal data class GitHubTaskScope(
    val requiresAcceptance: Boolean,
    val repository: GitHubRepositoryContext?,
    val connectionUid: String?,
    val observedCommitSha: String?,
    val targetCount: Int,
    private val officialRead: GitHubMcpRepositoryRead? = null,
    private val officialConnectionUid: String? = null,
    // Model-facing tool suffixes are aliases, not persistent connection UIDs.
    // A resolved scope retains the exact association from native planning metadata.
    private val sourceConnectionAliases: Map<String, String>? = null
) {
    val usesRepositoryIntelligence get() = repository != null

    fun planningPreferences(saved: GitHubChatProfileOverride?): GitHubChatProfileOverride? =
        if (usesRepositoryIntelligence) saved ?: GitHubChatProfileOverride.newProfile else null

    fun officialReadTarget(tool: ResolvedAgentTool): GitHubRepositoryContext? =
        officialRead?.takeIf { tool.connectionUid == officialConnectionUid && it.matchesTool(tool) }?.repository

    /** Derive the same task target after restart from its retained, authorized observations. */
    fun sourceBinding(request: String, receipts: Map<String, JsonObject>, authorizedTools: List<AgentToolDefinition>): JsonObject? {
        if (!GitHubReviewComparison.latestPullRequested(request) || repository == null || connectionUid == null) return null
        val alias = if (sourceConnectionAliases == null) {
            // Compatibility for directly constructed scopes whose suffix is the UID.
            connectionUid
        } else {
            sourceConnectionAliases[connectionUid] ?: return null
        }
        return GitHubReviewComparison.taskSourceBinding(request, receipts, authorizedTools, repository.fullName)
            ?.takeIf { it["tool_connection"] == JsonPrimitive(alias) }
    }

    /**
     * Supply omitted source selectors only within this task. Explicit conflicting
     * selectors fail before dispatch; the saved workspace and mutation approvals
     * remain owned by their existing boundaries.
     */
    fun sourceArguments(
        request: String,
        tool: AgentToolDefinition,
        arguments: JsonObject,
        receipts: Map<String, JsonObject>,
        authorizedTools: List<AgentToolDefinition>
    ): JsonObject {
        if (!GitHubReviewComparison.latestPullRequested(request) || "view_cursor" in arguments) return arguments
        val family = tool.name.githubOperationFamily()
        val native = if (family == "github") arguments else GitHubOperationTool.nativeArguments(tool.name, arguments) ?: return arguments
        val nativeAction = (native["action"] as? JsonPrimitive)?.content.orEmpty()
        val source = nativeAction in setOf("read_ranges", "read_code", "browse_files", "search_repository", "search_code", "repo_map", "repo_docs", "find_symbol", "find_references", "find_tests", "related_files", "task_context", "workflow_catalog", "plan_change", "changed_since", "compare_refs")
        val stage = nativeAction == "stage_patch" && "restore_stage_id" !in arguments
        val change = nativeAction in setOf("commit_files", "commit_staged_patch", "create_branch")
        val status = nativeAction in setOf("repo_status", "get_branch_head", "branch_context")
        val revisionCi = nativeAction in setOf("list_workflow_runs", "get_commit_status_summary", "ci_failure_digest") && "run_id" !in arguments
        if (!source && !stage && !change && !status && !revisionCi) return arguments
        val selectedRepository = repository ?: throw GitHubTaskSourceRejected("GITHUB_REPOSITORY_TARGET_REQUIRED", "Select the original repository before resolving its PR source.")
        for ((key, expected) in listOf("owner" to selectedRepository.owner, "repo" to selectedRepository.repo)) {
            arguments[key]?.let { value ->
                if (value !is JsonPrimitive || !value.isString || !value.content.equals(expected, true)) {
                    throw GitHubTaskSourceRejected("GITHUB_REPOSITORY_TARGET_MISMATCH", "The explicit repository is outside this task's PR source binding. Authorized foreign reads retain their own source selectors.")
                }
            }
        }
        if ((stage || change) && !GitHubRequestCompletion.requestsExecution(request)) {
            throw GitHubTaskSourceRejected("PERMISSION_DENIED", "The accepted latest-PR review does not authorize an implementation operation.")
        }
        val primary = sourceBinding(request, receipts, authorizedTools)
        if (primary == null) {
            if (status && !GitHubTestChecklist.integration(request)) return arguments // Ordinary access observations cannot lock a suite.
            throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_REQUIRED", "Resolve the accepted latest PR and its exact head before dependent source reads or implementation. Retain the original repository, connection and request.")
        }
        // A plural request permits reads at each independently proven pair.
        // Never borrow a base from another PR or grant a second mutation target.
        val requested = arguments["commit_sha"] ?: arguments["head"] ?: arguments["head_sha"] ?: arguments["ref"] ?: arguments["branch"]
        val binding = if (requested != null && !stage && !change && primary["additional_read_sources"] is JsonArray) {
            val sources = (listOf(primary) + (primary["additional_read_sources"] as JsonArray).filterIsInstance<JsonObject>())
            val requestedBase = arguments["base_sha"] ?: arguments["base"]
            val compatible = sources.filter { requestedBase == null || requestedBase in (it["read_base_shas"] as? JsonArray).orEmpty() }
            compatible.firstOrNull { requested == it["head_sha"] || requested == it["branch"] }
                ?: compatible.singleOrNull {
                    requested == (arguments["ref"] ?: arguments["branch"]) && isQualifiedBranchAlias(requested, it["branch"])
                }
                ?: sources.firstOrNull { requested in (it["read_base_shas"] as? JsonArray).orEmpty() }
                ?: primary
        } else {
            primary
        }
        fun text(key: String) = (binding[key] as? JsonPrimitive)?.content.orEmpty()
        if (tool.name.substringAfter("__", "") != text("tool_connection")) {
            throw GitHubTaskSourceRejected("GITHUB_REPOSITORY_TARGET_MISMATCH", "The selected PR source belongs to the task's original GitHub connection.")
        }
        val head = text("head_sha")
        val base = text("base_sha")
        val readBases = ((binding["read_base_shas"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content } + base).toSet()
        val branch = text("branch")
        if ((change || stage && arguments["commit_immediately"] == JsonPrimitive(true)) && branch.isBlank()) {
            throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_REQUIRED", "Read the selected PR's branch identity before implementation; a pinned SHA alone does not select a writable branch.")
        }
        val bounded = arguments.toMutableMap()
        if (!stage && !change && branch.isNotBlank()) {
            for (key in listOf("ref", "branch")) {
                // Resolve only an exact alias of the branch proven by this task.
                // Do not reinterpret tags, other branches, SHAs or write targets.
                if (isQualifiedBranchAlias(arguments[key], JsonPrimitive(branch))) bounded[key] = JsonPrimitive(branch)
            }
        }
        fun select(key: String, value: String, accepted: Set<String> = setOf(value)) {
            val explicit = bounded[key]
            if (explicit != null && (explicit !is JsonPrimitive || !explicit.isString || explicit.content !in accepted)) {
                throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_MISMATCH", "The explicit $key conflicts with the accepted PR source. Use its observed branch/head or the pinned comparison base; no selector was replaced.")
            }
            if (explicit == null) bounded[key] = JsonPrimitive(value)
        }
        if (nativeAction == "compare_refs") {
            select("head", head)
            select("base", base, readBases)
        } else if (source || stage) {
            fun rejectRevision(message: String): Nothing {
                if (!source || stage || change) throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_MISMATCH", message)
                val corrected = (arguments - "ref" - "branch").toMutableMap()
                corrected["commit_sha"] = JsonPrimitive(head)
                if (nativeAction == "changed_since") {
                    val key = if (family == "github") "base" else "base_sha"
                    if (corrected[key] !in readBases.map(::JsonPrimitive)) corrected[key] = JsonPrimitive(base)
                }
                val retry = JsonObject(corrected).takeIf { ToolArgumentValidator.errors(it, tool.inputSchema).isEmpty() }
                throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_MISMATCH", "$message The selected PR head is $head.", retry)
            }
            val revisions = bounded.filterKeys { it in setOf("commit_sha", "ref", "branch") }.values.map { value ->
                if (value !is JsonPrimitive || !value.isString) rejectRevision("Every explicit source selector must identify the accepted PR revision.")
                when (value.content) {
                    head, branch.takeIf(String::isNotBlank) -> head
                    in readBases -> if (source && nativeAction != "changed_since") value.content else rejectRevision("Implementation and comparison-head reads require the accepted PR head.")
                    else -> rejectRevision("An explicit source selector is outside the accepted PR comparison; no selector was replaced.")
                }
            }.distinct()
            if (revisions.size > 1) rejectRevision("The explicit source selectors identify conflicting revisions; commit_sha precedence cannot replace the requested base.")
            select("commit_sha", revisions.singleOrNull() ?: head)
            if (nativeAction == "changed_since") select(if (family == "github") "base" else "base_sha", base, readBases)
            if (stage && "expected_head_sha" in arguments) select("expected_head_sha", head)
        }
        if (change || stage && arguments["commit_immediately"] == JsonPrimitive(true)) {
            if (nativeAction == "create_branch") {
                select(if (family == "github") "base" else "from_branch", branch, setOf(branch, head))
            } else {
                select("branch", branch)
            }
            select("expected_head_sha", head)
        }
        if (status || revisionCi) {
            val allowed = setOf(head, branch).filterTo(mutableSetOf(), String::isNotBlank)
            val selectors = listOf("ref", "branch", "commit_sha", "head_sha", "expected_head_sha").filter(arguments::containsKey)
            val accepted = selectors.associateWith { key -> JsonPrimitive(if (key == "ref" || key == "branch") branch.ifBlank { head } else head) }
            val outside = selectors.firstOrNull { key -> bounded[key] !in if (key == "ref" || key == "branch") allowed.map(::JsonPrimitive) else listOf(JsonPrimitive(head)) }
            if (outside != null) {
                // The refusal names the accepted source, so the next call does not have to guess it.
                val corrected = JsonObject(arguments + accepted)
                throw GitHubTaskSourceRejected(
                    "GITHUB_TASK_SOURCE_MISMATCH",
                    "The explicit $outside is outside this task's PR. The task uses ${listOf(branch, head).filter(String::isNotBlank).joinToString(" at ")}. Use correction_call for the same read there; no selector was replaced.",
                    corrected.takeIf { ToolArgumentValidator.errors(it, tool.inputSchema).isEmpty() }
                )
            }
            if (revisionCi) {
                select(if (nativeAction == "ci_failure_digest") "head_sha" else "commit_sha", head)
            } else if (nativeAction == "repo_status") {
                if ("branch" !in arguments && "ref" !in arguments) select("ref", branch.ifBlank { head })
                if (GitHubTestChecklist.integration(request)) select("commit_sha", head)
            } else {
                if (branch.isBlank()) throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_REQUIRED", "Read the selected PR's branch identity before a branch-specific observation.")
                select("branch", branch)
            }
        }
        val result = JsonObject(bounded)
        if (ToolArgumentValidator.errors(result, tool.inputSchema).isNotEmpty()) {
            throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_SCHEMA_REQUIRED", "The current tool schema cannot express the accepted PR source selector. Restore its authorized action schema before dispatch.")
        }
        return result
    }

    private fun isQualifiedBranchAlias(value: JsonElement?, branch: JsonElement?): Boolean =
        (branch as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.let {
            value == JsonPrimitive("refs/heads/${it.content}")
        } == true

    companion object {
        fun fromTools(request: String, workspace: GitHubConversationContext?, tools: List<ResolvedAgentTool>): GitHubTaskScope {
            if (GitHubTaskContinuity.offlineEvidence(request)) return GitHubTaskScope(false, null, null, null, 0)
            val native = tools.filter { it.nativeGitHub }
            val scope = select(request, workspace, native.mapNotNull { it.gitHubPlanningContext }, native.isNotEmpty())
            if (scope.targetCount != 0) return scope
            val read = GitHubMcpRepositoryRead.from(request) ?: return scope
            val connections = tools.filter { read.matchesTool(it) }.mapNotNull { it.connectionUid }.distinct()
            if (connections.size > 1) throw GitHubTargetSelectionRequired(connections.size)
            val connection = connections.singleOrNull() ?: return scope
            return scope.copy(requiresAcceptance = false, officialRead = read, officialConnectionUid = connection)
        }

        fun select(request: String, workspace: GitHubConversationContext?, contexts: List<GitHubPlanningContext>, hasNativeTools: Boolean): GitHubTaskScope {
            if (GitHubTaskContinuity.offlineEvidence(request)) return GitHubTaskScope(false, null, null, null, 0)
            val selected = contexts.filter { it.repository != null && it.connectionUid.isNotBlank() }.distinctBy { it.connectionUid to it.repository }
            // Only an exact read can disambiguate already selected native targets.
            // An identical repository on two connections or refs still needs a choice.
            val explicitRead = if (workspace == null && hasNativeTools) GitHubMcpRepositoryRead.from(request) else null
            val matched = explicitRead?.let { read ->
                selected.singleOrNull { it.repository?.fullName?.equals(read.repository.fullName, ignoreCase = true) == true }
            }
            val targets = if (matched != null) listOf(matched) else selected
            val count = if (workspace != null) 1 else targets.size
            val boundedRead = hasNativeTools && count > 0 && (matched != null || GitHubLookupRoute.from(request) != null || GitHubCiObservationReport.matches(request))
            val required = boundedRead || requiresNativeGitHubAcceptance(request, hasNativeTools)
            val relevantWorkspace = workspace?.takeIf { IntelligenceIntent.from(request, selectedRepository = true).repository }
            val inferred = targets.singleOrNull()?.takeIf { required && hasNativeTools }
            val head = if (GitHubReviewComparison.latestPullRequested(request)) {
                null
            } else {
                relevantWorkspace?.commitSha ?: inferred?.let { target ->
                    contexts.filter { it.connectionUid == target.connectionUid && it.repository == target.repository }
                        .mapNotNull { it.observedCommitSha }.distinct().singleOrNull()
                }
            }
            val selectedRepository = relevantWorkspace?.repository ?: inferred?.repository
            val selectedUid = relevantWorkspace?.connectionUid ?: inferred?.connectionUid
            val aliases = if (selectedRepository != null && selectedUid != null) {
                val alias = contexts.filter {
                    it.connectionUid == selectedUid &&
                        it.repository?.fullName?.equals(selectedRepository.fullName, ignoreCase = true) == true
                }.map { it.toolSuffix.removePrefix("__") }.distinct().singleOrNull()
                // Reject ambiguous aliases even in a dedicated workspace. The
                // executor's current connection grant remains independently checked.
                if (alias != null && contexts.none { it.connectionUid != selectedUid && it.toolSuffix.removePrefix("__") == alias }) {
                    mapOf(selectedUid to alias)
                } else {
                    emptyMap()
                }
            } else {
                emptyMap()
            }
            return GitHubTaskScope(required, selectedRepository, selectedUid, head, count, sourceConnectionAliases = aliases)
        }
    }
}

internal class GitHubTaskSourceRejected(val errorCode: String, message: String, val correction: JsonObject? = null) : IllegalArgumentException(message)

internal fun GitHubMcpRepositoryRead.matchesTool(tool: ResolvedAgentTool): Boolean {
    val definition = tool.tool.definition
    return !tool.nativeGitHub &&
        !tool.connectionUid.isNullOrBlank() &&
        definition.modelVisible &&
        AgentToolCapability.GITHUB in definition.capabilities &&
        matchesOperation(tool.realToolName) &&
        (definition.inputSchema["properties"] as? JsonObject)?.keys?.containsAll(listOf("owner", "repo")) == true
}

/** Availability alone cannot turn unrelated work or account discovery into a repository task. */
internal fun requiresNativeGitHubAcceptance(request: String, hasNativeTools: Boolean): Boolean {
    if (GitHubTaskContinuity.offlineEvidence(request)) return false
    if (dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityRequest.from(request) != null) return false
    if (IntelligenceIntent.externalServiceOnly(request) || IntelligenceIntent.accountRepositoryDiscovery(request)) return false
    if (dev.chungjungsoo.gptmobile.data.github.GitHubDesignRequest.matches(request)) return false
    if (dev.chungjungsoo.gptmobile.data.github.GitHubReviewComparison.matches(request)) return true
    if (CurrentRequestContract.from(request).conversational) return false
    val explicitGitHub = Regex("(?i)(?<![A-Za-z0-9])github(?:_[A-Za-z0-9_]+)?(?![A-Za-z0-9])").containsMatchIn(request)
    if (!hasNativeTools && !explicitGitHub) return false
    if (dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.intent(request) != null) return true
    val repositoryEntity = Regex("(?i)\\b(?:repos?(?:itory|itories)?|repositories|codebase|pull requests?)\\b|\\b[A-Za-z0-9_.-]+\\.(?:kt|java|py|js|ts|tsx|yml|yaml|json|xml)\\b").containsMatchIn(request)
    val repositoryScope = explicitGitHub || repositoryEntity
    val repositoryRead = repositoryEntity &&
        Regex("(?i)^(?:please\\s+)?(?:read|inspect|review|audit|show|list|fetch|open|check|verify|summari[sz]e|compare)\\b").containsMatchIn(request.trim()) &&
        !Regex("(?i)^(?:please\\s+)?(?:show(?: me)?|review|compare)\\s+(?:how|why|what)\\b").containsMatchIn(request.trim())
    return repositoryScope &&
        (
            dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist.integration(request) ||
                dev.chungjungsoo.gptmobile.data.github.GitHubRequestCompletion.requiresRepositoryEvidence(request) ||
                repositoryRead ||
                explicitGitHub &&
                Regex("(?i)^(?:please\\s+)?(?:call|invoke|use|execute)\\b").containsMatchIn(request.trim())
            )
}

/** Decide before dispatch: an unbound task cannot later acquire repository acceptance. */
internal fun requireNativeGitHubTarget(required: Boolean, targetCount: Int, request: String = "") {
    // Creation/import selects a destination in its own schema. Requiring an
    // already accessible open repository would prevent that workflow entirely.
    if (!required || targetCount == 1 || dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.intent(request) != null) return
    throw GitHubTargetSelectionRequired(targetCount)
}

internal class GitHubTargetSelectionRequired(targetCount: Int) :
    IllegalStateException(
        if (targetCount == 0) {
            "GITHUB_REPOSITORY_TARGET_REQUIRED: Select the exact repository and connection for this task before dependent work. No repository operation was dispatched."
        } else {
            "GITHUB_REPOSITORY_TARGET_AMBIGUOUS: More than one repository target is selected. Select the exact repository and connection for this task before dependent work. No repository operation was dispatched."
        }
    )
