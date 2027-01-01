package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Resolve the review's immutable comparison before spending its allowance on inventories. */
internal object GitHubReviewComparison {
    private val sha = Regex("[a-fA-F0-9]{40}")

    // A selector is a separate request token, never the base component of
    // head/base prose or a path/ref such as feature/base. Require a delimiter
    // after it too, so base/head cannot authorize a lookup of /head.
    private val baselineSelector = "(?<![\\p{L}\\p{N}_./+@-])(?:baseline|base|against)(?=[ \\t]|[:=])[ \\t]*(?:(?:sha|commit|branch|tag|ref)(?=[ \\t]|[:=])[ \\t]*)?"
    private val baselinePrefix = "$baselineSelector[:=]?[ \\t]*"
    private val explicitBase = Regex("(?i)$baselinePrefix([^\\s]+)")
    private val labelledBase = Regex("(?i)$baselineSelector[:=][ \\t]*([^\\r\\n]*)")
    private val quotedBaselinePrefix = Regex("(?i)$baselinePrefix$")
    private val literalRef = Regex("[A-Za-z0-9_][A-Za-z0-9._/+@-]{0,254}")

    fun acceptsBaselineInput(text: String): Boolean = literalRef.matches(text.trim())
    private val quotedMaterial = Regex("(?s)```.*?(?:```|\\z)|~~~.*?(?:~~~|\\z)|`[^`\\r\\n]*`|\"(?:\\\\.|[^\"\\\\])*\"|“[^”]*”|‘[^’]*’|(?<![\\p{L}\\p{N}])'[^'\\r\\n]*'")
    private val resolutionFailureCodes = GitHubFailurePolicy.codes + setOf(
        "GITHUB_CIRCUIT_OPEN", "GITHUB_TRANSIENT_NETWORK", "GITHUB_REF_UNAVAILABLE", "GITHUB_OPERATION_FAILED", "APP_ERROR",
        "GITHUB_TLS_FAILURE", "GITHUB_UNEXPECTED_RESPONSE", "GITHUB_RESPONSE_TOO_LARGE", "GITHUB_NOT_FOUND_OR_HIDDEN",
        "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "READ_DEADLINE", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "TLS_FAILURE",
        "RATE_LIMITED", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN", "RECONCILIATION_REQUIRED", "TOOL_OUTCOME_UNKNOWN"
    )
    private val resumableInventoryCodes = setOf(
        "READ_DEADLINE", "GITHUB_TRANSIENT_NETWORK", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "CONNECTION_ABORTED", "TRANSPORT_EOF",
        "GITHUB_CIRCUIT_OPEN", "GITHUB_TRANSIENT_SERVER", "NETWORK_DISCONNECTED"
    )
    private val resolutionRecoveryActions = setOf("REFRESH_REPOSITORY_ACCESS", "CHANGE_REPOSITORY", "SELECT_REF", "RETRY_AFTER_CONFIGURATION_CHANGE")

    /** The preset compares the default branch with the state before its latest change, because it has no other base. */
    const val PRESET_PARENT = "PRESET_PARENT_OF_HEAD"
    private const val DECISION_TOOL = "github_decide"
    private const val REVIEW_PRESET = "[github-workflow-preset:review_branch]"
    const val CORE_INSTRUCTION = "Branch review: pin exact base_sha/head_sha. Resolve a supplied baseline to SHA. Else use observed matching PR base or default-branch SHA for a non-default selection. Observed first-parent preset $PRESET_PARENT is the baseline. On default without baseline, ask; never infer a self-diff. Run github_context action=changes; read short changed code/matching test ranges at both SHAs. Resume source coverage's first unread exact range; retain requested lines and completed evidence. Bound guidance separately outside code/test allowance. Checks/inventories are not source review."
    const val DETAIL_INSTRUCTION = "Resolve every commit, tag or branch to an exact SHA. Never infer an empty diff by comparing a branch to itself. Start with short changed implementation and matching test ranges around affected symbols. Consult source coverage before subsequent reads. Keep guidance in a separate bounded request. Checks and branch inventories do not constitute a source review."
    const val INSTRUCTION = CORE_INSTRUCTION + " " + DETAIL_INSTRUCTION
    data class Plan(val checkpoint: JsonObject, val nextCall: ProviderEvent.ToolCall?, val nextCalls: List<ProviderEvent.ToolCall> = listOfNotNull(nextCall))
    private data class BaselineSelection(val ref: String? = null, val invalid: Boolean = false)
    private data class PullReview(val number: Int, val baseline: String?)

    // Only an explicit review/comparison request selects a numbered PR. A quoted
    // report, an issue number, or an incidental reference cannot select another head.
    private fun pullReview(task: String): PullReview? {
        val text = request(task).trim().trimEnd('.', '!', '?').trim()
        val direct = Regex("(?i)^(?:please\\s+)?(?:inspect|review|compare|analyze|analyse)\\s+(?:the\\s+)?(?:pr|pull request)\\s+#?([1-9][0-9]*)(?:\\s+(?:against|with|to|versus|vs\\.?)\\s+([A-Za-z0-9_][A-Za-z0-9._/+@-]{0,254}))?$")
        val reversed = Regex("(?i)^(?:please\\s+)?compare\\s+([A-Za-z0-9_][A-Za-z0-9._/+@-]{0,254})\\s+(?:against|with|to|versus|vs\\.?)\\s+(?:the\\s+)?(?:pr|pull request)\\s+#?([1-9][0-9]*)$")
        direct.matchEntire(text)?.let {
            return PullReview(it.groupValues[1].toIntOrNull() ?: return null, it.groupValues[2].ifBlank { null })
        }
        reversed.matchEntire(text)?.let {
            return PullReview(it.groupValues[2].toIntOrNull() ?: return null, it.groupValues[1])
        }
        return null
    }

    private fun request(task: String): String {
        val request = GitHubTaskContinuity.request(task)
        return request.replace(quotedMaterial) { quoted ->
            // Only a literal argument immediately following the request's baseline
            // selector survives quoting. Code/logs and quoted instructions do not.
            val literal = quoted.value.drop(1).dropLast(1)
            if (quotedBaselinePrefix.containsMatchIn(request.substring(0, quoted.range.first))) {
                // Keep an invalid selector visible to the parser so it cannot
                // silently authorize a different PR/default-branch comparison.
                literal.takeIf(literalRef::matches) ?: "[invalid-baseline]"
            } else {
                " "
            }
        }.lineSequence().filterNot { it.trimStart().startsWith(">") }.joinToString("\n")
    }

    private fun baseline(task: String): BaselineSelection {
        // A comparison checklist can say "head and base revisions" without selecting a ref named revisions.
        val request = request(task).lineSequence().filterNot(::comparisonOnly).joinToString("\n")
        val labelled = labelledBase.findAll(request).toList()
        // A labelled field owns its complete line. Extra tokens, missing values
        // and unsupported literals require correction rather than a guessed ref.
        val values = labelled.map { it.groupValues[1].trim() } + explicitBase.findAll(request)
            .filter { candidate -> labelled.none { candidate.range.first in it.range } }
            .map { it.groupValues[1].trimEnd('.') }
            .filter { it.isNotBlank() && it.lowercase(java.util.Locale.ROOT) !in setOf("its", "the", "a", "an", "this", "that", "selected", "current", "base", "baseline", "branch", "tag", "commit", "sha", "ref", "default") }
            .toList()
        if (values.isEmpty()) return BaselineSelection()
        if (values.any { !literalRef.matches(it) }) return BaselineSelection(invalid = true)
        val refs = values.distinct()
        return if (refs.size == 1) BaselineSelection(refs.single()) else BaselineSelection(invalid = true)
    }

    /**
     * Select the newest created open PR only from a complete, unfiltered inventory.
     * An old single-item receipt need not contain a timestamp. Multiple items
     * must each carry valid creation evidence, with no duplicate IDs or ties.
     * This is read-only selection, not authorization to modify the selected PR.
     *
     * In the repository of this app, [buildBranch] names the branch that the running build came from. Its
     * PR holds the code that the person uses, so it comes before a newer PR for something else. Only a PR
     * stacked on that branch, and updated after it, can take its place.
     */
    internal fun latestOpenPullNumber(result: JsonObject, items: JsonArray?, buildBranch: String = ""): Int? {
        if (items.isNullOrEmpty() ||
            items.size > 100 ||
            result["has_more"] != JsonPrimitive(false) ||
            result["pagination_inconsistent"] == JsonPrimitive(true) ||
            result["complete"] == JsonPrimitive(false) ||
            (result["total_count"] as? JsonPrimitive)?.intOrNull?.let { it != items.size } == true
        ) {
            return null
        }
        val rows = items.map { it as? JsonObject ?: return null }
        val numbers = rows.map { row ->
            (row["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: return null
        }
        if (numbers.distinct().size != numbers.size) return null
        if (rows.any { row -> row.text("state").let { it.isNotBlank() && !it.equals("open", true) } }) return null
        if (rows.size == 1) return numbers.single()
        if (rows.any { !it.text("state").equals("open", true) }) return null
        fun time(row: JsonObject, key: String) = runCatching { java.time.Instant.parse(row.text(key)) }.getOrNull()
        val dated = rows.mapIndexed { index, row -> numbers[index] to (time(row, "created_at") ?: return null) }
        fun ref(row: JsonObject, side: String) = (row[side] as? JsonObject)?.text("ref").orEmpty()
        val own = rows.indices.singleOrNull { buildBranch.isNotBlank() && ref(rows[it], "head") == buildBranch }
        if (own != null) {
            val ownUpdate = time(rows[own], "updated_at") ?: return numbers[own]
            return rows.indices.filter { ref(rows[it], "base") == buildBranch }
                .mapNotNull { index -> time(rows[index], "updated_at")?.takeIf { it > ownUpdate }?.let { numbers[index] to it } }
                .maxByOrNull { it.second }?.first ?: numbers[own]
        }
        val newest = dated.maxByOrNull { it.second } ?: return null
        return newest.first.takeIf { dated.count { candidate -> candidate.second == newest.second } == 1 }
    }

    /** The branch of the running app matters only when the inventory is for the app's own repository. */
    private fun buildBranch(repository: String): String {
        val build = GitHubOwnerSteps.runningBuild()
        return build.branch.takeIf { repository.isNotBlank() && build.repository.equals(repository, ignoreCase = true) }.orEmpty()
    }

    /** Why "the latest PR" means this one. The person and the model both see it. */
    fun latestSelectionReason(repository: String, branch: String): String =
        if (branch.isNotBlank() && buildBranch(repository) == branch) {
            "The running app was built from this branch, so its open PR comes before a newer PR for something else."
        } else {
            "It is the newest open pull request that matches the request."
        }

    private enum class PullSelector { ONE, BRANCHES }

    /** Select source for an explicit latest-PR task. Selection never grants mutation authority. */
    fun latestPullRequested(task: String): Boolean = pullSelector(task) != null

    private fun pullSelector(task: String): PullSelector? {
        if (GitHubTaskContinuity.offlineEvidence(task)) return null
        if (GitHubIssueIntent.latestIssueBranch(task)) return PullSelector.ONE
        val text = request(GitHubRequestCompletion.intentText(task))
        val selector = "(?:(?:the|my|our|this|selected)\\s+)?(?:repo(?:sitory)?['’]s\\s+)?(?:latest|newest|most recent)\\s+(?:open\\s+)?(?:pr|pull request)s?(?:\\s+branch(?:es)?)?\\b"
        val review = "(?:review|inspect|compare|analy[sz]e|audit|investigate|examine|assess|check|diagnose|verify|validate|test|smoke[- ]test|(?:run|perform|execute|do)\\s+(?:(?:a|the|all|full|integration|stress)\\s+)*tests?)"
        val implementation = "(?:implement|fix|repair|update|upgrade|apply|make changes)"
        // Scope the bridge to one imperative. A later refusal, quoted instruction,
        // retrospective question or pasted example cannot select a source.
        val conjunction = if (Regex("(?i)^(?:$review|$implementation)\\b").containsMatchIn(text)) "|\\b(?:and(?:\\s+then)?|then|also|but)\\s+" else ""
        val negative = "(?:do\\s+not|don['’]t|never)"
        val bridge = "(?:(?!\\b(?:$negative|not|without)\\b)[^.!?;:\\r\\n]){0,240}?\\b(?:on|in|for|to|against|using|based\\s+(?:on|off))\\s+"
        val direct = Regex("(?i)(?:^|[.!?;\\r\\n]\\s*$conjunction)(?:please\\s+)?(?:($negative)\\s+)?(?:$review|$implementation)\\s+(?:$bridge)?$selector")
            .findAll(text).lastOrNull()
        val selection = if (direct != null) {
            if (direct.groupValues[1].isNotEmpty()) return null
            direct
        } else {
            if (!Regex("(?i)\\b(?:$review|analysis|improvements?|upgrades?|recommendations?)\\b").containsMatchIn(text)) return null
            if (Regex("(?i)\\b$negative\\s+(?:$review|$implementation)\\b").containsMatchIn(text)) return null
            Regex("(?i)\\b(?:based\\s*(?:off|on)|compared?\\s+(?:to|with|against)|compare.{1,180}?\\s+(?:to|with|against)|against|versus|vs\\.?)\\s+$selector")
                .findAll(text).lastOrNull() ?: return null
        }
        return if (selection.value.endsWith("s", ignoreCase = true)) PullSelector.BRANCHES else PullSelector.ONE
    }

    fun matches(task: String): Boolean {
        if (GitHubIssueIntent.latestIssueBranch(task)) return false
        if (snapshotRequested(task) && !latestPullRequested(task)) return false
        val request = request(task)
        val branch = "(?:(?:the|this|that|my|our|a|selected|current|feature|target|source|entire|latest|pr|pull request)\\s+){0,4}branch\\b"
        return pullReview(task) != null ||
            latestPullRequested(task) ||
            REVIEW_PRESET in request ||
            Regex("(?i)\\breview(?:\\s+and\\s+(?:fix|audit|inspect))?\\s+(?:(?:(?:all|the)\\s+){0,2}(?:(?:current|existing|present)\\s+)?(?:changes|diff|code(?:/source)?|source(?:\\s+code)?)\\s+(?:on|in|of|for)\\s+)?$branch").containsMatchIn(request)
    }

    /** An explicit current-source audit has no invented comparison baseline. */
    fun snapshotRequested(task: String): Boolean {
        val text = request(task)
        return Regex("(?i)\\b(?:audit|inspect|examine|review|analy[sz]e)\\b").containsMatchIn(text) &&
            Regex("(?i)\\b(?:current|existing|present|snapshot)\\s+(?:source|code|implementation)|\\b(?:source|code)\\s+snapshot\\b").containsMatchIn(text) &&
            !Regex("(?i)\\b(?:diff|differences|changed files|compare|comparison|against|baseline)\\b|\\bbase\\s*[:=]").containsMatchIn(text)
    }

    fun requiresComparison(requirement: String): Boolean =
        !(snapshotRequested(requirement) && !latestPullRequested(requirement)) &&
            (matches(requirement) || comparisonOnly(requirement) || Regex("(?i)head/base|base/head|changed files|correctness findings|file/line").containsMatchIn(requirement))

    /** Resolving the pair/file inventory is a prerequisite, not a source inspection. */
    fun comparisonOnly(requirement: String): Boolean = Regex(
        "(?i)(?:inspect|resolve|establish|identify|compare|report) (?:the )?(?:exact )?(?:head/base|base/head|head and base|base and head) (?:revisions|commits)(?: and (?:the )?changed files)?[.!]?"
    ).matches(requirement.trim())

    /** Changed line ranges of a verified comparison that no wave has requested yet. */
    fun unreadRanges(task: String, receipts: Map<String, JsonObject>): Int {
        if (!matches(task)) return 0
        val checkpoint = plan(task, emptyList(), receipts)?.checkpoint?.takeIf { it["comparison_verified"] == JsonPrimitive(true) } ?: return 0
        return ((checkpoint["source_work_queue"] as? JsonObject)?.get("remaining_windows") as? JsonPrimitive)?.intOrNull ?: 0
    }

    fun comparisonIncompleteReason(task: String, receipts: Map<String, JsonObject>): String? =
        plan(task, emptyList(), receipts)?.checkpoint?.takeIf { it["comparison_verified"] != JsonPrimitive(true) }?.text("detail")

    /** The immutable accepted selector is rehydrated from its existing durable receipt chain. */
    fun taskSourceBinding(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition> = emptyList(), repository: String? = null, binding: String? = null): JsonObject? {
        if (!latestPullRequested(task)) return null
        val source = plan(task, tools, receipts, acquireSource = false, bindSourceOnly = true)?.checkpoint?.get("task_source_binding") as? JsonObject ?: return null
        return source.takeIf {
            it["request_digest"] == JsonPrimitive(GitHubEvidenceBook.digest(GitHubTaskContinuity.request(task))) &&
                (repository == null || it.text("repository").equals(repository, true)) &&
                (binding == null || it.text("binding") == binding)
        }
    }

    /** Report the retained prerequisite failure without authorizing its replay. */
    fun blockedFailure(plan: Plan): ProviderEvent.Failed {
        val checkpoint = plan.checkpoint
        val needsInput = checkpoint["user_input_required"] == JsonPrimitive(true)
        val userCancelled = checkpoint.text("state") == "PAUSED_USER_CANCELLED"
        val original = checkpoint["baseline_resolution_failure"] as? JsonObject
        val pendingInventory = original == null && resumableInventoryCheckpoint(checkpoint)
        val configurationBlocked = original == null &&
            checkpoint.text("github_prerequisite_observation") in setOf("STATUS_TOOL_NOT_EXPOSED", "STATUS_DISCOVERY_UNAVAILABLE", "STATUS_ACQUISITION_UNAVAILABLE")
        val code = original?.text("error_code")?.takeIf { it in resolutionFailureCodes } ?: when {
            userCancelled -> "GITHUB_USER_STOP"
            needsInput -> "REVIEW_INPUT_REQUIRED"
            configurationBlocked -> "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"
            pendingInventory -> "GITHUB_TASK_INCOMPLETE"
            else -> "GITHUB_REVIEW_COMPARISON_REQUIRED"
        }
        // These observations identify the deployment and the observed pull. They
        // do not prove the contents of either tree or the state of a later head.
        val partialTree = code == "GITHUB_PAGINATION_INCOMPLETE" && original?.get("confirmed_partial_tree") == JsonPrimitive(true)
        val scopedIncident = GitHubAdaptiveReview.enabled &&
            checkpoint.text("comparison_scope") == "RUNNING_BUILD_ACQUISITION" &&
            checkpoint.text("state") == "TARGETED_SOURCE_REQUIRED" &&
            checkpoint.text("head_observation_receipt_id").isNotBlank() &&
            (code == "GITHUB_RESPONSE_TOO_LARGE" || partialTree) &&
            original?.get("inventory_retry_blocked") != JsonPrimitive(true) &&
            original?.get("requires_reconciliation") != JsonPrimitive(true) &&
            plan.nextCalls.isEmpty() &&
            (checkpoint["pull_number"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true &&
            listOf("pr_base_sha", "base_sha", "head_sha").all { sha.matches(checkpoint.text(it)) }
        val resumableInventory = checkpoint.text("state") == "PR_INVENTORY_INTERRUPTED" &&
            code in resumableInventoryCodes &&
            original?.get("inventory_retry_blocked") != JsonPrimitive(true) &&
            original?.get("requires_reconciliation") != JsonPrimitive(true)
        return ProviderEvent.Failed(
            if (scopedIncident) {
                val gap = if (partialTree) "The file page ended before both trees were complete." else "The installed-to-head inventory exceeded the read limit."
                "The running build recorded ${checkpoint.text("base_sha").take(12)}. PR #${checkpoint.text("pull_number")} was observed at ${checkpoint.text("head_sha").take(12)} with PR base ${checkpoint.text("pr_base_sha").take(12)}. $gap The total number of changed files is unknown. Provide exact source paths for a scoped check or restore authorized tree access for this pair."
            } else {
                checkpoint.text("detail")
            },
            errorCode = code,
            transportComplete = original == null || original["transport_complete"] == JsonPrimitive(true),
            taskOutcome = when {
                userCancelled -> "PAUSED"
                needsInput -> "WAITING_FOR_USER"
                pendingInventory || scopedIncident -> "PARTIAL"
                else -> "BLOCKED"
            },
            failureDetails = JsonObject(
                checkpoint + original.orEmpty() + buildJsonObject {
                    put("failed_stage", "review_comparison")
                    if (scopedIncident) {
                        put("partial_scope", "OBSERVED_PR_AND_BUILD_IDENTITIES")
                        put("completion_verified", false)
                        put("inventory_total_known", false)
                    }
                    put("inference_dispatched", false)
                    if (userCancelled || needsInput) {
                        put("task_state", if (userCancelled) "PAUSED_USER_CANCELLED" else "WAITING_FOR_USER")
                        put("failure_origin", "USER_DECISION")
                        put("automatic_retry_allowed", false)
                    }
                    // The review has not started, but its prerequisite read may
                    // already have reached GitHub. Retain that distinction.
                    if (original == null) {
                        put("dispatched", false)
                        put("dispatch_state", "NOT_DISPATCHED")
                        put("remote_acceptance", "NO")
                    }
                    put("retryable", false)
                    put("resume_allowed", resumableInventory || pendingInventory)
                    if (resumableInventory || pendingInventory) put("resume_from_checkpoint", true)
                    if (pendingInventory) {
                        put("pending_review_inventory", true)
                        put("retryable_without_new_input", true)
                        put("logical_continuation_allowed", true)
                    }
                    put("request_replay_allowed", false)
                    val recovery = original?.text("next_action")?.takeIf { it in resolutionRecoveryActions } ?: when {
                        userCancelled -> "EXPLICIT_CONTINUE_REQUIRED"
                        needsInput && checkpoint.text("state") == "PR_SELECTION_REQUIRED" -> "SELECT_REVIEW_PULL_REQUEST"
                        needsInput -> "SELECT_REVIEW_BASELINE"
                        configurationBlocked -> "RESTORE_AUTHORIZED_CONFIGURATION"
                        pendingInventory -> "RESUME_UNFINISHED_WORK"
                        else -> "RESTORE_REVIEW_COMPARISON_EVIDENCE"
                    }
                    put("next_action", recovery)
                    // Publication also projects acceptance recovery. Keep the
                    // primary comparison's concrete action in the typed field
                    // so that projection cannot replace a required selection.
                    put("recovery_action", recovery)
                    if (configurationBlocked) {
                        put("resume_from_checkpoint", true)
                        put("failure_origin", "APPLICATION")
                        put("permission_bypass_allowed", false)
                    }
                }
            )
        )
    }

    /** A successful incomplete inventory owns only this exact read-only continuation. */
    fun resumableInventoryCheckpoint(checkpoint: JsonObject): Boolean {
        if (checkpoint.text("state") != "PR_INVENTORY_PENDING" ||
            checkpoint["user_input_required"] == JsonPrimitive(true) ||
            checkpoint["comparison_verified"] == JsonPrimitive(true)
        ) {
            return false
        }
        val next = checkpoint["required_read"] as? JsonObject ?: return false
        val args = next["arguments"] as? JsonObject ?: return false
        return next.text("tool").githubOperationFamily() == "github_pr" &&
            args.text("action") == "context" &&
            args["review_inventory"] == JsonPrimitive(true) &&
            args["expected_base_sha"] == checkpoint["base_sha"] &&
            args["expected_head_sha"] == checkpoint["head_sha"] &&
            args["pull_number"] == checkpoint["pull_number"] &&
            sha.matches(checkpoint.text("base_sha")) &&
            sha.matches(checkpoint.text("head_sha")) &&
            (args["inventory_after_page"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it in 1..59 } == true
    }

    internal fun inventoryRetryBlocked(receipt: JsonObject): Boolean {
        val execution = receipt["execution"] as? JsonObject
        val allowance = execution?.get("retry_allowance") as? JsonObject
        return receipt["remote_mutation"] == JsonPrimitive(true) ||
            receipt["requires_reconciliation"] == JsonPrimitive(true) ||
            execution?.get("requires_reconciliation") == JsonPrimitive(true) ||
            execution?.text("phase") in setOf("OUTCOME_UNKNOWN", "PARTIAL_ACCEPTED") ||
            allowance != null &&
            ((allowance["retries_remaining"] as? JsonPrimitive)?.intOrNull ?: 0) <= 0
    }

    // A legacy reader recorded OBSERVED before pagination rejected its partial trees.
    // This authorizes a different read only. Never relax transport retry or coverage.
    private fun confirmedPartialTree(row: JsonObject, pair: GitHubAdaptiveReview.PairScope, nowMillis: Long): Boolean {
        val input = row["arguments"] as? JsonObject ?: return false
        val execution = row["execution"] as? JsonObject ?: return false
        val result = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: return false)
        val progress = result["pagination_progress"] as? JsonObject ?: return false
        val files = result["files"] as? JsonArray ?: return false
        if (pair.binding.isNullOrBlank() ||
            pair.connection == null ||
            pair.base == pair.head ||
            row["schema"] != JsonPrimitive("github.evidence.v1") ||
            row["error_code"] != JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE") ||
            row["verification_eligible"] != JsonPrimitive(true) ||
            row["dispatched"] != JsonPrimitive(true) ||
            row["shared_result"] != JsonPrimitive(false) ||
            row["remote_mutation"] != JsonPrimitive(false) ||
            "source_observation_receipt_id" in row ||
            input.keys.any { it !in setOf("action", "base_sha", "commit_sha", "include_patches", "owner", "repo", "page", "per_page") } ||
            listOf(input, result).any {
                ("owner" in it || "repo" in it) && !"${it.text("owner")}/${it.text("repo")}".equals(pair.repository, true)
            }
        ) {
            return false
        }
        if (execution["schema"] != JsonPrimitive("github.dispatch.v1") ||
            execution["tool"] != row["tool"] ||
            execution["dispatched"] != JsonPrimitive(true) ||
            execution["http_status"] != JsonPrimitive(200) ||
            ((execution["read_requests"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0) <= 0 ||
            execution["parent_result_successful"] != JsonPrimitive(true) ||
            execution["phase"] != JsonPrimitive("OBSERVED") ||
            execution["requires_reconciliation"] != JsonPrimitive(false) ||
            listOf("mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations").any { execution[it] != JsonPrimitive(0) }
        ) {
            return false
        }
        val allowance = execution["retry_allowance"] as? JsonObject
        fun JsonObject.time(field: String) = (this[field] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        if ("retry_allowance" in execution && (allowance?.time("retries_remaining") ?: 0L) <= 0L) return false
        if (allowance != null && "deadline_ms" in allowance && (allowance.time("deadline_ms") ?: 0L) <= nowMillis) return false
        for (source in listOfNotNull(execution, allowance, result, row)) {
            if ("retry_after_ms" in source && source.time("retry_after_ms") != 0L) return false
            if (listOf("retry_at_ms", "retry_not_before_ms").any { key -> key in source && (source.time(key) ?: -1L) !in 0L..nowMillis }) return false
        }
        if (files.size !in 1..100) return false
        val names = files.map { ((it as? JsonObject)?.get("filename") as? JsonPrimitive)?.takeIf { name -> name.isString }?.content.orEmpty() }
        return names.none(String::isBlank) &&
            names.distinct().size == names.size &&
            result["base_sha"] == JsonPrimitive(pair.base) &&
            result["head_sha"] == JsonPrimitive(pair.head) &&
            result["reason"] == JsonPrimitive("INCONSISTENT_REMOTE_PAGINATION") &&
            result["files_total_scope"] == JsonPrimitive("CONFIRMED_DIFFERENCES_ONLY") &&
            result["files_total"] == JsonPrimitive(files.size) &&
            result["page"] == JsonPrimitive(1) &&
            result["total_pages"] == JsonPrimitive(1) &&
            listOf("tree_complete", "file_inventory_complete", "complete", "has_more", "upstream_has_more", "files_truncated").all { result[it] == JsonPrimitive(false) } &&
            listOf("base_tree_complete", "head_tree_complete").any { result[it] == JsonPrimitive(false) } &&
            listOf("tree_walk", "continuation", "continuation_call", "remote_continuations", "next_page", "view_cursor").none { it in result } &&
            progress["schema"] == JsonPrimitive("github.pagination-progress.v1") &&
            progress["contiguous_from_first_page"] == JsonPrimitive(true) &&
            progress["upstream_changed_during_traversal"] == JsonPrimitive(false) &&
            progress["complete"] == JsonPrimitive(false) &&
            progress["source_revision"] == JsonPrimitive(pair.head)
    }

    private fun resolutionFailure(receipt: JsonObject): JsonObject {
        val originalCode = receipt.text("error_code").takeIf { it in resolutionFailureCodes }
        val code = originalCode ?: "GITHUB_OPERATION_FAILED"
        val data = GitHubSemanticSummary.data(receipt["result"] as? JsonObject ?: JsonObject(emptyMap()))
        val execution = receipt["execution"] as? JsonObject
        val hint = when (code) {
            "READ_DEADLINE" -> "The read reached its deadline. Restore the exact pull request or revision observation to continue."
            "GITHUB_TRANSIENT_NETWORK", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF" ->
                "Restore the selected connection and inspect the saved lookup and any recorded cooldown before an authorized read."
            "RATE_LIMITED" -> GitHubFailurePolicy.recoveryHint("GITHUB_PRIMARY_RATE_LIMITED")
            else -> GitHubFailurePolicy.recoveryHint(code)
        }
        return buildJsonObject {
            if (inventoryRetryBlocked(receipt) || data["requires_reconciliation"] == JsonPrimitive(true)) put("inventory_retry_blocked", true)
            (execution?.get("pr_read_stage") as? JsonPrimitive)?.contentOrNull?.takeIf { it in GitHubPrReadStage.stages }?.let { put("pr_read_stage", it) }
            if (execution?.get("pr_failure_phase") == JsonPrimitive("DECODE")) put("pr_failure_phase", "DECODE")
            put("error_code", code)
            put("recovery_hint", hint)
            receipt.text("call_id").takeIf(String::isNotBlank)?.let { callId ->
                put("causal_id", callId)
                put("causal_provenance", "TOOL_CALL")
                originalCode?.let { put("causal_failure_code", it) }
            }
            (execution?.get("transport_complete") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let { put("transport_complete", it) }
            (receipt["dispatched"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let {
                put("dispatched", it)
                put("dispatch_state", if (it) "DISPATCHED" else "NOT_DISPATCHED")
                if (!it) put("remote_acceptance", "NO")
            }
            for (key in listOf("http_status", "retry_after_ms", "retry_at_ms", "retry_not_before_ms")) {
                ((execution?.get(key) ?: data[key]) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                    ?.takeIf { if (key == "http_status") it in 100L..599L else it >= 0 }
                    ?.let { put(key, it) }
            }
            (execution?.get("phase") as? JsonPrimitive)?.contentOrNull?.takeIf { it in setOf("PREFLIGHT_REJECTED", "READ_FAILED", "OUTCOME_UNKNOWN", "PARTIAL_ACCEPTED") }?.let { put("resolution_dispatch_phase", it) }
            ((execution?.get("requires_reconciliation") ?: data["requires_reconciliation"]) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let { put("requires_reconciliation", it) }
            val actions = ((data["recovery_actions"] ?: data["allowed_recovery_actions"]) as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { action -> action in resolutionRecoveryActions } }.distinct()
            if (actions.isNotEmpty()) put("recovery_actions", JsonArray(actions.map(::JsonPrimitive)))
            data.text("next_action").ifBlank { data.text("recovery_action") }.takeIf { it in resolutionRecoveryActions }?.let { put("next_action", it) }
        }
    }

    /** Status observations cannot satisfy a changed-source review acceptance criterion. */
    fun incompleteReason(task: String, receipts: Map<String, JsonObject>): String? {
        val checkpoint = plan(task, emptyList(), receipts)?.checkpoint ?: return null
        return pairIncompleteReason(checkpoint, receipts)
    }

    private fun pairIncompleteReason(checkpoint: JsonObject, receipts: Map<String, JsonObject>): String? {
        if (checkpoint["comparison_verified"] != JsonPrimitive(true)) return checkpoint.text("detail")
        val head = checkpoint.text("head_sha")
        val base = checkpoint.text("base_sha")
        val eligible = receipts.values.filter {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["success"] == JsonPrimitive(true) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                it.text("repository") == checkpoint.text("repository") &&
                (checkpoint["binding"] == null || it["binding"] == checkpoint["binding"])
        }
        fun data(row: JsonObject) = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: JsonObject(emptyMap()))
        val comparisons = eligible.filter { row ->
            row.text("tool").githubOperationFamily() == "github_context" && (row["arguments"] as? JsonObject)?.text("action") == "changes" && data(row).text("base_sha") == base && data(row).text("head_sha") == head
        }
        val changed = comparisons.flatMap { (data(it)["files"] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>().flatMap { file ->
            listOfNotNull(file.text("filename").takeIf(String::isNotBlank), file.text("previous_filename").takeIf { it.isNotBlank() && file.text("status") == "renamed" })
        }.toSet()
        if (changed.isEmpty() && comparisons.any { (data(it)["files_total"] as? JsonPrimitive)?.intOrNull == 0 && data(it)["has_more"] != JsonPrimitive(true) && data(it)["tree_complete"] != JsonPrimitive(false) && data(it)["complete"] != JsonPrimitive(false) }) return null
        val coverage = checkpoint["comparison_coverage"] as? JsonObject
        val sourceRead = ((coverage?.get("changed_files_with_source_observation") as? JsonPrimitive)?.intOrNull ?: 0) > 0
        return if (sourceRead) null else "The exact comparison is retained, but no relevant changed-source read at the pinned base/head is recorded. Checks and inventories cannot verify a source review."
    }

    /**
     * The review preset runs unattended. Once the app has selected its base, a baseline question can only
     * stop the review for an answer that is already recorded, so the model is not offered one.
     */
    fun withoutSettledQuestion(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>): List<AgentToolDefinition> =
        if (tools.none { it.name == DECISION_TOOL } || presetScope(task, receipts).isEmpty()) tools else tools.filterNot { it.name == DECISION_TOOL }

    /** Carry the native decision into synthesis even when earlier observations fall outside the replay window. */
    fun presetScope(task: String, receipts: Map<String, JsonObject>): String {
        if (REVIEW_PRESET !in task) return ""
        val state = plan(task, emptyList(), receipts, acquireSource = false, bindSourceOnly = true)?.checkpoint ?: return ""
        if (state.text("comparison_policy") != PRESET_PARENT) return ""
        return state.text("scope_note") + "\n"
    }

    fun plan(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, authorizedTools: List<AgentToolDefinition> = tools, acquireSource: Boolean = true, resumeTurn: String? = null, nowMillis: Long = System.currentTimeMillis(), sourceCallLimit: Int = GitHubReviewWave.MAX_CALLS, sourceRangesPerCall: Int = 4, bindSourceOnly: Boolean = false): Plan? {
        if (!matches(task) && !(bindSourceOnly && GitHubIssueIntent.latestIssueBranch(task))) return null
        // A conformance suite needs the PR identity, not a separate code review.
        if (!bindSourceOnly && GitHubTestChecklist.integration(task)) return null
        val plural = pullSelector(task) == PullSelector.BRANCHES
        fun resolve(index: Int): Plan = planPull(
            task, tools, receipts, authorizedTools, acquireSource, resumeTurn, nowMillis, sourceCallLimit, sourceRangesPerCall, bindSourceOnly, plural, index
        )
        val first = resolve(0)
        val numbers = first.checkpoint["requested_pull_numbers"] as? JsonArray ?: return first
        if (numbers.size < 2 || first.checkpoint["user_input_required"] == JsonPrimitive(true)) return first
        if (bindSourceOnly) {
            // Derive only verified read pairs. Never re-enter source acquisition
            // from the dispatch guard, or change the default write selector.
            val source = first.checkpoint["task_source_binding"] as? JsonObject ?: return first
            val others = numbers.indices.drop(1).mapNotNull { index ->
                (resolve(index).checkpoint["task_source_binding"] as? JsonObject)?.takeIf {
                    it["binding"] == source["binding"] &&
                        it["tool_connection"] == source["tool_connection"] &&
                        it["repository"] == source["repository"] &&
                        it["selection_receipt_id"] == source["selection_receipt_id"]
                }
            }
            val binding = JsonObject(source + ("additional_read_sources" to JsonArray(others)))
            return first.copy(checkpoint = JsonObject(first.checkpoint + ("task_source_binding" to binding)))
        }
        // Advance only after the current pair has both file inventory and
        // relevant source evidence. A moved head reopens just its own pair.
        val observed = mutableListOf<JsonObject>()
        var current = first
        for (index in numbers.indices) {
            if (index != 0) current = resolve(index)
            val checkpoint = current.checkpoint
            if (current.nextCalls.isNotEmpty() || pairIncompleteReason(checkpoint, receipts) != null) break
            observed += JsonObject(checkpoint.filterKeys { it in setOf("pull_number", "base_sha", "head_sha", "head_observation_receipt_id") })
        }
        val progress = buildJsonObject {
            put("observed_pull_pairs", JsonArray(observed))
            put("remaining_pull_count", numbers.size - observed.size)
            if (observed.size < numbers.size && current.checkpoint["pull_number"] != numbers.last()) put("comparison_verified", false)
        }
        return current.copy(checkpoint = JsonObject(current.checkpoint + progress))
    }

    private fun planPull(
        task: String,
        tools: List<AgentToolDefinition>,
        receipts: Map<String, JsonObject>,
        authorizedTools: List<AgentToolDefinition>,
        acquireSource: Boolean,
        resumeTurn: String?,
        nowMillis: Long,
        sourceCallLimit: Int,
        sourceRangesPerCall: Int,
        bindSourceOnly: Boolean,
        plural: Boolean,
        pullIndex: Int
    ): Plan {
        var requestedPullNumbers: List<Int> = emptyList()
        val explicitPull = pullReview(task)
        val latestPull = explicitPull == null && latestPullRequested(task)
        var selectedPull = explicitPull
        val eligible = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) && it["success"] == JsonPrimitive(true) }
        fun operation(row: JsonObject) = row.text("tool").githubOperationFamily()
        fun args(row: JsonObject) = row["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        fun data(row: JsonObject) = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: JsonObject(emptyMap()))
        fun lookupMatches(row: JsonObject, ref: String): Boolean {
            val arguments = args(row)
            // Match the client's selector precedence; a ref field cannot vouch
            // for a different commit_sha or an unrelated saved response.
            val selected = arguments.text("commit_sha").ifBlank { arguments.text("ref").ifBlank { arguments.text("branch") } }
            return operation(row) == "github_context" && arguments.text("action") in setOf("commit", "resolve") && "view_cursor" !in arguments && selected == ref
        }
        var head = ""
        var base = ""
        var policy = "UNRESOLVED"
        var comparisonScope = "PR_OR_BRANCH_COMPARISON"
        var pullBaseSha: String? = null
        // Native selection metadata is supplied by the resolved executor, not
        // by model text. Bind the first read to that target before any receipt.
        val nativeTargets = authorizedTools.filter {
            it.modelVisible && (it.name.githubOperationFamily() == "github_context" || (explicitPull != null || latestPull) && it.name.githubOperationFamily() == "github_pr")
        }
            .mapNotNull { tool ->
                val repository = tool.githubSelectedRepository?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) } ?: return@mapNotNull null
                val ref = tool.githubSelectedRef?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                Triple(repository.lowercase(java.util.Locale.ROOT), ref, tool.name.substringAfter("__", ""))
            }.distinct()
        val nativeTarget = nativeTargets.singleOrNull()
        var targetRepository = nativeTarget?.first.orEmpty()
        var targetBinding: String? = null
        var targetConnection: String? = nativeTarget?.third
        var headReceiptId: String? = null
        var pullSelectionReceiptId: String? = null
        var headBranch: String? = null
        var baselineDecisionReceiptId: String? = null
        var comparisonCoverage: GitHubComparisonCoverage.Coverage? = null
        var pullInventorySize: Int? = null
        var sourceWork: GitHubReviewSourceQueue.Work? = null
        var requiredRead: JsonObject? = null
        var schemaObservation: String? = null
        fun targetReceipt(row: JsonObject) = row["repository_role"] != JsonPrimitive("READ_SOURCE") &&
            (targetRepository.isBlank() || row.text("repository").equals(targetRepository, ignoreCase = true)) &&
            (targetBinding == null || row.text("binding") == targetBinding)
        var verifiedAdvance: JsonObject? = null
        fun call(operation: String, arguments: JsonObject, issuedToolName: String? = null): ProviderEvent.ToolCall? {
            // A retained page belongs to its issued facade and connection, even
            // when another family member accepts the same arguments.
            val candidates = if (issuedToolName == null) githubFamilyTools(tools, operation).filter { targetConnection == null || it.name.substringAfter("__", "") == targetConnection } else tools.filter { it.modelVisible && it.name == issuedToolName }
            val tool = candidates.firstOrNull { ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty() }
            val required = tool ?: authorizedTools.firstOrNull {
                it.modelVisible &&
                    it.name.githubOperationFamily() == operation &&
                    (issuedToolName == null || it.name == issuedToolName) &&
                    (targetConnection == null || it.name.substringAfter("__", "") == targetConnection) &&
                    ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty()
            }
            requiredRead = required?.let {
                buildJsonObject {
                    put("tool", it.name)
                    put("arguments", arguments)
                }
            }
            schemaObservation = if (tool == null) "SCHEMA_NOT_ADMITTED" else "SCHEMA_ADMITTED"
            if (required != null &&
                arguments !== verifiedAdvance &&
                receipts.values.any {
                    targetReceipt(it) &&
                        it["trusted"] == JsonPrimitive(true) &&
                        it["tool"] == JsonPrimitive(required.name) &&
                        it["arguments"] == arguments &&
                        it["verification_eligible"] != JsonPrimitive(false)
                }
            ) {
                requiredRead = null
                schemaObservation = "READ_ALREADY_OBSERVED"
                return null
            }
            if (tool == null) {
                val discovery = tools.singleOrNull { it.modelVisible && it.name == GitHubAuthorizedCatalog.TOOL } ?: return null
                val family = authorizedTools.filter { it.modelVisible && it.name.githubOperationFamily() == operation }
                val connection = (issuedToolName ?: candidates.firstOrNull()?.name)?.substringAfter("__", "") ?: targetConnection
                    ?: family.map { it.name.substringAfter("__", "") }.distinct().singleOrNull() ?: return null
                val exact = family.firstOrNull {
                    it.name.substringAfter("__", "") == connection &&
                        (issuedToolName == null || it.name == issuedToolName) &&
                        ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty()
                } ?: return null
                if (arguments !== verifiedAdvance && receipts.values.any { targetReceipt(it) && it["trusted"] == JsonPrimitive(true) && it.text("tool") == exact.name && it["arguments"] == arguments && it["verification_eligible"] != JsonPrimitive(false) }) return null
                val acquire = buildJsonObject {
                    put("names", JsonArray(listOf(JsonPrimitive(exact.name))))
                    val action = arguments.text("action")
                    if (dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.project(exact, action) != null) put("action", action)
                }
                // Discovery selects a local schema window; a previous selection
                // is not proof that this action still fits the current round.
                // Allow one re-admission per exact read and observed schema window.
                val window = tools.filter { it.modelVisible }.sortedBy { it.name }
                    .joinToString("|") { it.name + ":" + GitHubEvidenceBook.digest(it.inputSchema.toString()) }
                val callId = "review-discovery-" + GitHubEvidenceBook.digest("$window|${exact.name}|${exact.inputSchema}|$arguments").take(32)
                if (ToolArgumentValidator.errors(acquire, discovery.inputSchema).isNotEmpty() ||
                    receipts.values.any {
                        it.text("tool") == discovery.name &&
                            it["arguments"] == acquire &&
                            it["verification_eligible"] != JsonPrimitive(false) &&
                            (it.text("call_id").isBlank() || it.text("call_id") == callId)
                    }
                ) {
                    schemaObservation = "SCHEMA_READMISSION_UNAVAILABLE"
                    return null
                }
                schemaObservation = "SCHEMA_READMISSION_REQUIRED"
                return ProviderEvent.ToolCall(callId, discovery.name, acquire)
            }
            val prefix = if (operation == "github_read") GitHubReviewWave.CALL_PREFIX else "review-base-"
            // Only first-party discovery on the initial review can join an in-flight
            // observation. Live rechecks, retry, resume and provider calls stay independent.
            val discovery = latestPull &&
                operation == "github_pr" &&
                resumeTurn == null &&
                issuedToolName == null &&
                arguments.text("action") in setOf("list", "context") &&
                arguments["verify_live"] == JsonPrimitive(true) &&
                arguments["review_inventory"] != JsonPrimitive(true) &&
                !Regex("(?i)\\b(?:independent(?:ly)?|separately|recheck|refresh|reverify)\\b").containsMatchIn(task) &&
                receipts.values.none { it.text("tool").githubOperationFamily() == "github_pr" && args(it)["action"] == arguments["action"] }
            return ProviderEvent.ToolCall(
                "$prefix${receipts.size}-${GitHubEvidenceBook.digest(arguments.toString()).take(8)}",
                tool.name,
                arguments,
                localReadReason = "INITIAL_PR_OBSERVATION".takeIf { discovery }
            )
        }
        fun sourceCalls(work: GitHubReviewSourceQueue.Work): List<ProviderEvent.ToolCall> {
            if (!acquireSource || sourceCallLimit <= 0) return emptyList()
            var firstAdmission: Pair<JsonObject?, String?>? = null
            var blockedAdmission: Pair<JsonObject?, String?>? = null
            val candidates = work.recipes.mapNotNull { recipe ->
                val raw = recipe["arguments"] as? JsonObject ?: return@mapNotNull null
                val arguments = GitHubReviewWave.boundedArguments(raw, sourceRangesPerCall)
                val candidate = call("github_read", arguments, issuedToolName = recipe.text("tool").takeIf { "view_cursor" in arguments })
                if (candidate != null && firstAdmission == null) firstAdmission = requiredRead to schemaObservation
                if (candidate == null && requiredRead != null && blockedAdmission == null) blockedAdmission = requiredRead to schemaObservation
                candidate
            }
            // Multiple source recipes may need the same schema. Keep the first
            // admitted read's obligation, or the first blocked exact read when
            // none is available; a later observed sibling must not erase it.
            (firstAdmission ?: blockedAdmission)?.let { (read, admission) ->
                requiredRead = read
                schemaObservation = admission
            }
            return GitHubReviewWave.independentReads(candidates, base, head, sourceCallLimit)
        }
        val auditDeltas = mutableListOf<JsonObject>()
        fun state(code: String, detail: String, next: ProviderEvent.ToolCall? = null, failure: JsonObject? = null, observation: String? = null, batch: List<ProviderEvent.ToolCall> = listOfNotNull(next), restInventoryLimit: JsonObject? = null) = Plan(
            buildJsonObject {
                put("state", code)
                put("detail", detail)
                put("comparison_policy", policy)
                if (policy == PRESET_PARENT) {
                    put("scope_note", "The default-branch review preset selected base_sha=$base (observed first parent) and head_sha=$head. Keep this pair and review the latest change. No baseline question is pending.")
                }
                put("comparison_scope", comparisonScope)
                pullBaseSha?.let { put("pr_base_sha", it) }
                if (comparisonScope in setOf("RUNNING_BUILD_DELTA", "RUNNING_BUILD_ACQUISITION")) {
                    put("whole_pr_inventory_verified", false)
                    put("whole_pr_review_verified", false)
                    put("scope_note", "Incident analysis compares the running build with the current PR head. It does not establish an exhaustive review of the whole PR.")
                }
                if (comparisonScope == "PR_ENDPOINT_TREES") {
                    put("whole_pr_inventory_verified", false)
                    put("whole_pr_review_verified", false)
                    put("scope_note", "The tree comparison covers the pinned base and head endpoints. It does not prove the PR merge-base file inventory.")
                }
                requiredRead?.let { put("required_read", it) }
                schemaObservation?.let { put("schema_admission", it) }
                if (auditDeltas.isNotEmpty()) put("interaction_revision_comparisons", JsonArray(auditDeltas))
                selectedPull?.let { put("pull_number", it.number) }
                if (latestPull) put("requested_pr_selector", if (plural) "LATEST_OPEN_PR_BRANCHES" else "LATEST_OPEN_PR")
                if (requestedPullNumbers.isNotEmpty()) put("requested_pull_numbers", JsonArray(requestedPullNumbers.map(::JsonPrimitive)))
                observation?.let { put("github_prerequisite_observation", it) }
                if (targetRepository.isNotBlank()) put("repository", targetRepository)
                targetBinding?.let { put("binding", it) }
                if (head.isNotBlank()) put("head_sha", head)
                if (base.isNotBlank()) put("base_sha", base)
                headReceiptId?.let { put("head_observation_receipt_id", it) }
                if (latestPull &&
                    headReceiptId != null &&
                    sha.matches(head) &&
                    sha.matches(base) &&
                    code in setOf("SOURCE_BOUND", "COMPARE_REQUIRED", "COMPARISON_PAGES_PENDING", "READ_CHANGED_SOURCE", "PR_INVENTORY_PENDING", "PR_INVENTORY_INTERRUPTED", "INTERACTION_DELTA_REQUIRED", "INTERACTION_SOURCE_REQUIRED", "TARGETED_SOURCE_REVIEW", "TARGETED_SOURCE_REQUIRED")
                ) {
                    put(
                        "task_source_binding",
                        buildJsonObject {
                            put("schema", "github.task-source-binding.v1")
                            put("request_digest", GitHubEvidenceBook.digest(GitHubTaskContinuity.request(task)))
                            put("selector", "LATEST_OPEN_PR")
                            put("repository", targetRepository)
                            targetBinding?.let { put("binding", it) }
                            targetConnection?.let { put("tool_connection", it) }
                            selectedPull?.let { put("pull_number", it.number) }
                            headBranch?.let { put("branch", it) }
                            put("head_sha", head)
                            put("base_sha", base)
                            // These observations originate from this task's runtime identity or
                            // an earlier verified head of the same PR. They authorize only
                            // immutable comparison/source reads; implementation stays on head.
                            put("read_base_shas", JsonArray((listOf(base) + auditDeltas.map { it.text("base_sha") }.filter(sha::matches)).distinct().map(::JsonPrimitive)))
                            put("head_observation_receipt_id", requireNotNull(headReceiptId))
                            (receipts[requireNotNull(headReceiptId)]?.get("observed_at_ms") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.let { put("observed_at_ms", it) }
                            pullSelectionReceiptId?.let { put("selection_receipt_id", it) }
                            put("authorization_source", "CURRENT_ACCEPTED_TASK_AND_DISPATCH_POLICY")
                            put("changes_saved_workspace", false)
                        }
                    )
                }
                baselineDecisionReceiptId?.let { put("baseline_decision_receipt_id", it) }
                comparisonCoverage?.let {
                    val ids = it.receipts.keys.toList()
                    put("comparison_receipt_ids", JsonArray((ids.take(1) + ids.takeLast(1)).distinct().map(::JsonPrimitive)))
                    put("comparison_receipt_count", ids.size)
                    put("comparison_receipt_preview_complete", ids.size <= 2)
                }
                put("comparison_verified", code == "READ_CHANGED_SOURCE")
                put("source_review_verified", false)
                restInventoryLimit?.let { put("pr_rest_inventory_limit", it) }
                put("user_input_required", code in setOf("BASELINE_REQUIRED", "PR_SELECTION_REQUIRED"))
                sourceWork?.let { put("source_work_queue", it.checkpoint) }
                if (code in setOf("COMPARISON_PAGES_PENDING", "READ_CHANGED_SOURCE")) {
                    val changedFiles = (comparisonCoverage?.receipts?.values ?: eligible.filter { targetReceipt(it) && operation(it) == "github_context" && args(it).text("action") == "changes" && data(it).text("base_sha") == base && data(it).text("head_sha") == head })
                        .flatMap { (data(it)["files"] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
                    val changed = changedFiles.mapNotNull { it.text("filename").takeIf(String::isNotBlank) }.toSet()
                    val readPaths = eligible.filter { targetReceipt(it) && operation(it) == "github_read" && data(it).text("commit_sha") in setOf(base, head) }
                        .groupBy { data(it).text("commit_sha") }
                        .mapValues { (_, rows) -> rows.flatMapTo(mutableSetOf(), GitHubCriterionAcceptance::observedSourcePaths) }
                    val headPaths = readPaths[head].orEmpty()
                    val basePaths = readPaths[base].orEmpty()
                    val read = changedFiles.filter { file ->
                        val path = file.text("filename")
                        val status = file.text("status")
                        val basePath = if (status == "renamed") file.text("previous_filename") else path
                        status != "removed" && path in headPaths || status != "added" && basePath in basePaths
                    }.mapTo(mutableSetOf()) { it.text("filename") }
                    val pending = changed - read
                    put(
                        "comparison_coverage",
                        buildJsonObject {
                            put("pages_complete", code == "READ_CHANGED_SOURCE")
                            comparisonCoverage?.let { coverage ->
                                put("identity_sha256", coverage.identity)
                                put("generation", coverage.generation)
                            }
                            val manifest = comparisonCoverage?.receipts?.values?.singleOrNull()?.let { row ->
                                GitHubReviewInventory.verifiedTotal(args(row), data(row), row.text("repository"))
                            }
                            put("changed_files_observed", manifest ?: changed.size)
                            put("changed_file_metadata_presented", changed.size)
                            put("coverage_scope", if (manifest != null) "PR_FILE_INVENTORY_WITH_RANKED_SAMPLE" else "OBSERVED_COMPARISON_ROWS")
                            put("changed_files_with_source_observation", (changed intersect read).size)
                            put("changed_files_without_source_observation", (manifest ?: changed.size) - read.size)
                            put("pending_source_paths", JsonArray(pending.filter { it.length <= 384 }.take(16).map(::JsonPrimitive)))
                            put("pending_source_preview_complete", (manifest == null || manifest == changed.size) && pending.size <= 16 && pending.all { it.length <= 384 })
                            put("source_review_verified", false)
                        }
                    )
                }
                failure?.let { put("baseline_resolution_failure", it) }
                batch.firstOrNull()?.let {
                    put(
                        "next_call",
                        buildJsonObject {
                            put("tool", it.name)
                            put("arguments", it.arguments)
                        }
                    )
                }
                if (batch.size > 1) {
                    put(
                        "next_calls",
                        JsonArray(
                            batch.map { call ->
                                buildJsonObject {
                                    put("tool", call.name)
                                    put("arguments", call.arguments)
                                }
                            }
                        )
                    )
                    put("dispatch_policy", "DEPENDENCY_VALIDATED_PINNED_READS")
                }
                if (batch.any { it.callId.startsWith(GitHubReviewWave.CALL_PREFIX) }) put("next_phase", "SYNTHESIZE_SOURCE_WAVE")
            },
            batch.firstOrNull(),
            batch
        )
        fun blockedResolution(arguments: JsonObject): Plan? {
            // A read-only lookup must not replay a failed legacy selection call.
            val rejected = receipts.values.lastOrNull {
                targetReceipt(it) &&
                    lookupMatches(it, arguments.text("ref")) &&
                    it["trusted"] == JsonPrimitive(true) &&
                    it["verification_eligible"] != JsonPrimitive(false) &&
                    it["success"] == JsonPrimitive(false)
            } ?: return null
            val failure = resolutionFailure(rejected)
            val invalidInput = failure.text("error_code") in setOf("INVALID_ARGUMENTS", "GITHUB_VALIDATION_FAILED")
            return state(
                if (invalidInput) "BASELINE_REQUIRED" else "BASE_REF_BLOCKED",
                "The baseline lookup failed (${failure.text("error_code")}). ${failure.text("recovery_hint")} " +
                    (if (invalidInput) "Correct the lookup or send an updated review request with Baseline: <commit, tag or branch>. " else "The requested baseline remains unresolved. ") +
                    "Saved observations remain retained.",
                failure = failure
            )
        }
        fun comparePinned(): Plan {
            val adaptive = GitHubAdaptiveReview.enabled
            val pair = GitHubAdaptiveReview.PairScope(targetRepository, targetBinding, targetConnection, base, head)
            fun comparisonArguments(patches: Boolean) = buildJsonObject {
                put("action", "changes")
                put("base_sha", base)
                put("commit_sha", head)
                put("include_patches", patches)
            }
            val pull = selectedPull
            // Both the dedicated inventory refusal and an ordinary terminal
            // PR-file traversal can establish the same immutable REST ceiling.
            // Neither a cursor change nor older metadata permits another such read.
            val observedRestCeiling = pull?.let { selected ->
                receipts.values.firstNotNullOfOrNull { row ->
                    val input = args(row)
                    val observation = data(row)
                    if (targetBinding == null ||
                        targetConnection == null ||
                        !targetReceipt(row) ||
                        operation(row) != "github_pr" ||
                        row.text("tool").substringAfter("__", "") != targetConnection ||
                        row["schema"] != JsonPrimitive("github.evidence.v1") ||
                        row["trusted"] != JsonPrimitive(true) ||
                        row["verification_eligible"] != JsonPrimitive(true) ||
                        row["success"] != JsonPrimitive(false) ||
                        row["dispatched"] != JsonPrimitive(true) ||
                        row["shared_result"] != JsonPrimitive(false) ||
                        row["remote_mutation"] != JsonPrimitive(false) ||
                        row["source_observation_receipt_id"] != null ||
                        row["error_code"] != JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE") ||
                        input.text("action") != "context" ||
                        input["expected_base_sha"] != JsonPrimitive(base) ||
                        input["expected_head_sha"] != JsonPrimitive(head) ||
                        input["pull_number"] != JsonPrimitive(selected.number) ||
                        observation["complete"] != JsonPrimitive(false) ||
                        observation["base_sha"] != JsonPrimitive(base) ||
                        observation["head_sha"] != JsonPrimitive(head)
                    ) {
                        return@firstNotNullOfOrNull null
                    }
                    val limit = GitHubPullFileInventory.REST_LIMIT
                    fun count(value: JsonElement?) = (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                    if (input["review_inventory"] == JsonPrimitive(true)) {
                        val total = count(observation["observed_files_total"])?.takeIf { it > limit } ?: return@firstNotNullOfOrNull null
                        if (observation["reason"] != JsonPrimitive("PR_FILE_COUNT_OUTSIDE_REST_COVERAGE") ||
                            observation["file_inventory_complete"] != JsonPrimitive(false) ||
                            observation["pull_number"] != JsonPrimitive(selected.number) ||
                            observation["rest_file_limit"] != JsonPrimitive(limit) ||
                            observation["retry_same_inventory"] != JsonPrimitive(false) ||
                            observation["next_action"] != JsonPrimitive("PINNED_COMPARISON_OR_TARGETED_SOURCE")
                        ) {
                            return@firstNotNullOfOrNull null
                        }
                        // This refusal observed the count, not any prefix rows.
                        total to null
                    } else {
                        val coverage = observation["changed_file_coverage"] as? JsonObject ?: return@firstNotNullOfOrNull null
                        val total = count(coverage["expected"])?.takeIf { it > limit } ?: return@firstNotNullOfOrNull null
                        if (input["review_inventory"] !in setOf(null, JsonPrimitive(false)) ||
                            input["include_files"] != JsonPrimitive(true) ||
                            observation["files_included"] != JsonPrimitive(true) ||
                            observation["reason"] != JsonPrimitive("INCOMPLETE_REMOTE_COVERAGE") ||
                            observation["has_more"] != JsonPrimitive(false) ||
                            count(observation["files_total"]) != total ||
                            coverage["source"] != JsonPrimitive("GITHUB_PR_FILES") ||
                            coverage["base_sha"] != JsonPrimitive(base) ||
                            coverage["head_sha"] != JsonPrimitive(head) ||
                            coverage["reason"] != JsonPrimitive("GITHUB_PR_FILE_LIMIT") ||
                            coverage["complete"] != JsonPrimitive(false) ||
                            coverage["has_more"] != JsonPrimitive(false) ||
                            coverage["first_unobserved_page"] != null ||
                            count(coverage["observed_unique"]) != limit ||
                            count(coverage["missing"]) != total - limit ||
                            count(coverage["outside_rest_limit"]) != total - limit
                        ) {
                            return@firstNotNullOfOrNull null
                        }
                        total to limit
                    }
                }
            }
            val restCeilingTotal = if (adaptive && policy !in setOf("LATEST_OPEN_PR_BASE", "EXPLICIT_PR_BASE")) null else observedRestCeiling?.first ?: pullInventorySize?.takeIf { it > GitHubPullFileInventory.REST_LIMIT }
            val restInventoryCannotCover = restCeilingTotal != null
            if (adaptive && restInventoryCannotCover) comparisonScope = "PR_ENDPOINT_TREES"
            val advance = if (adaptive && acquireSource) GitHubAdaptiveReview.advance(pair, receipts.values) else null
            if (advance != null) {
                verifiedAdvance = advance.arguments
                val next = call("github_context", advance.arguments, advance.tool)
                verifiedAdvance = null
                if (next != null) {
                    // Each advancing walk sends identical wire arguments. Only the native
                    // decision may identify a different checkpoint for repeat accounting.
                    val read = if (next.name == advance.tool && next.arguments == advance.arguments) {
                        next.copy(localReadReason = "PINNED_TREE_ADVANCE:${advance.directories}")
                    } else {
                        next
                    }
                    return state("COMPARISON_PAGES_PENDING", "Continue the saved comparison after ${advance.directories} verified directories. Coverage is still partial.", read)
                }
            }
            comparisonCoverage = GitHubComparisonCoverage.observe(receipts) { row ->
                val args = args(row)
                val pinnedInventory = operation(row) == "github_pr" &&
                    args.text("action") == "context" &&
                    args["review_inventory"] == JsonPrimitive(true) &&
                    selectedPull?.number?.let { args["pull_number"] == JsonPrimitive(it) } == true
                targetReceipt(row) &&
                    (targetConnection == null || row.text("tool").substringAfter("__", "") == targetConnection) &&
                    (pinnedInventory || operation(row) == "github_context" && args.text("action") == "changes") &&
                    data(row).text("base_sha") == base &&
                    data(row).text("head_sha") == head
            }
            comparisonCoverage?.let { coverage ->
                val large = selectedPull != null ||
                    coverage.receipts.values.any {
                        ((data(it)["files_total"] as? JsonPrimitive)?.intOrNull ?: 0) >= 800
                    }
                // Acquisition is optional under the verification reserve. One
                // small pinned source sample may precede more inventory pages,
                // but comparison completeness never follows from that sample.
                if (!coverage.complete && large && acquireSource) {
                    val work = GitHubReviewSourceQueue.plan(task, coverage.receipts, receipts, base, head, targetRepository, targetBinding, preview = true)
                    sourceWork = work
                    val previewCalls = sourceCalls(work)
                    if (previewCalls.isNotEmpty()) return state("COMPARISON_PAGES_PENDING", "Read a bounded changed-source sample at the pinned revisions before continuing the incomplete file inventory.", batch = previewCalls)
                }
                val pendingCall = coverage.pending.firstNotNullOfOrNull { pending ->
                    val arguments = pending["arguments"] as? JsonObject ?: return@firstNotNullOfOrNull null
                    call(pending.text("tool").githubOperationFamily(), arguments, issuedToolName = pending.text("tool"))
                }
                if (pendingCall != null) return state("COMPARISON_PAGES_PENDING", "The comparison has unread changed-file pages; retain the exact pair while following its continuation.", pendingCall)
                if (!coverage.complete) return state("COMPARISON_PAGES_PENDING", "The comparison has unread or unverified changed-file pages; restore its exact continuation before asserting coverage.")
                val work = GitHubReviewSourceQueue.plan(task, coverage.receipts, receipts, base, head, targetRepository, targetBinding)
                sourceWork = work
                if (adaptive && restInventoryCannotCover && GitHubInteractionComparison.requiresWholePullInventory(task)) {
                    return state(
                        "COMPARISON_PAGES_PENDING",
                        "The endpoint trees are compared. Exhaustive PR coverage still requires a verified merge-base inventory at these revisions.",
                        batch = sourceCalls(work)
                    )
                }
                return state("READ_CHANGED_SOURCE", "The exact comparison is retained. Inspect its changed files and relevant source at the pinned base/head before reporting correctness findings.", batch = sourceCalls(work))
            }
            if (pull != null &&
                policy in setOf("LATEST_OPEN_PR_BASE", "EXPLICIT_PR_BASE") &&
                !restInventoryCannotCover &&
                pullInventorySize in GitHubReviewInventory.MIN_FILES..GitHubPullFileInventory.REST_LIMIT &&
                !GitHubInteractionComparison.requiresWholePullInventory(task)
            ) {
                val retainedProgress = eligible.asReversed().firstNotNullOfOrNull { row ->
                    val input = args(row)
                    if (!targetReceipt(row) ||
                        operation(row) != "github_pr" ||
                        input.text("action") != "context" ||
                        input["review_inventory"] != JsonPrimitive(true) ||
                        input["expected_base_sha"] != JsonPrimitive(base) ||
                        input["expected_head_sha"] != JsonPrimitive(head) ||
                        input["pull_number"] != JsonPrimitive(pull.number) ||
                        row["dispatched"] != JsonPrimitive(true) ||
                        row["shared_result"] == JsonPrimitive(true) ||
                        row["source_observation_receipt_id"] != null
                    ) {
                        null
                    } else {
                        GitHubReviewInventory.progressPage(data(row), pull.number, base, head, pullInventorySize)?.let { it to row }
                    }
                }
                val progress = retainedProgress?.first
                if (retainedProgress != null && acquireSource && GitHubRequestCompletion.interactionReview(task)) {
                    val row = retainedProgress.second
                    val candidates = data(row)["incident_sample"] as? JsonArray
                    val attempted = receipts.values.count { prior ->
                        targetReceipt(prior) &&
                            operation(prior) == "github_read" &&
                            prior["dispatched"] == JsonPrimitive(true) &&
                            prior["shared_result"] != JsonPrimitive(true) &&
                            args(prior).text("commit_sha") in setOf(base, head)
                    }
                    if (!candidates.isNullOrEmpty() && attempted < 2) {
                        val preview = GitHubReviewSourceQueue.plan(task, mapOf(row.text("receipt_id") to row), receipts, base, head, targetRepository, targetBinding, preview = true)
                        val next = sourceCalls(preview)
                        if (next.isNotEmpty()) {
                            sourceWork = preview
                            return state("COMPARISON_PAGES_PENDING", "Inspect a changed source range linked to this incident while the remaining file pages are pending.", batch = next)
                        }
                    }
                }
                val arguments = buildJsonObject {
                    put("action", "context")
                    progress?.let { put("inventory_after_page", it) }
                    put("expected_base_sha", base)
                    put("expected_head_sha", head)
                    put("pull_number", pull.number)
                    put("review_inventory", true)
                }
                val lastFailure = receipts.values.lastOrNull { row ->
                    val input = args(row)
                    targetReceipt(row) &&
                        operation(row) == "github_pr" &&
                        input["review_inventory"] == JsonPrimitive(true) &&
                        input["expected_base_sha"] == arguments["expected_base_sha"] &&
                        input["expected_head_sha"] == arguments["expected_head_sha"] &&
                        input["pull_number"] == arguments["pull_number"] &&
                        input["inventory_after_page"] == arguments["inventory_after_page"] &&
                        (targetConnection == null || row.text("tool").substringAfter("__", "") == targetConnection) &&
                        row["trusted"] == JsonPrimitive(true) &&
                        row["verification_eligible"] != JsonPrimitive(false) &&
                        row["success"] == JsonPrimitive(false)
                }
                if (lastFailure != null && lastFailure.text("error_code") != "GITHUB_PAGINATION_INCOMPLETE") {
                    val cause = resolutionFailure(lastFailure)
                    val retry = lastFailure.text("error_code") in resumableInventoryCodes && cause["inventory_retry_blocked"] != JsonPrimitive(true)
                    val wakeAt = listOf("retry_not_before_ms", "retry_at_ms").mapNotNull { (cause[it] as? JsonPrimitive)?.longOrNull }.maxOrNull()
                    val live = JsonObject(arguments + ("verify_live" to JsonPrimitive(true)))
                    val issuedName = lastFailure.text("tool")
                    val resume = if (retry && (wakeAt == null || wakeAt <= nowMillis)) {
                        call("github_pr", live, issuedName) ?: resumeTurn?.takeIf { it.matches(Regex("[0-9]+:[0-9]+")) }?.let { turn ->
                            // A new user turn permits one fresh read against this pinned pair. Its
                            // stable call ID is consumed once even after process death or duplicate UI submission.
                            val callId = "review-resume-" + GitHubEvidenceBook.digest("$turn|$issuedName|$live").take(32)
                            val tool = tools.singleOrNull { it.modelVisible && it.name == issuedName && it.name.githubOperationFamily() == "github_pr" }
                            if (tool != null &&
                                ToolArgumentValidator.errors(live, tool.inputSchema).isEmpty() &&
                                receipts.values.none { it.text("call_id") == callId } &&
                                eligible.none { targetReceipt(it) && it.text("tool") == issuedName && args(it) == live }
                            ) {
                                ProviderEvent.ToolCall(callId, tool.name, live)
                            } else {
                                null
                            }
                        }
                    } else {
                        null
                    }
                    val detail = when {
                        lastFailure.text("error_code") == "GITHUB_PR_HEAD_CHANGED" ->
                            "The selected PR revision changed. Refresh metadata for this same PR and rebuild the pinned comparison; retained pages belong to the old revision."
                        retry -> "The pinned PR inventory is saved. Resume to recheck access and continue from the first missing page."
                        else -> "The PR file read stopped. Restore its recorded prerequisite."
                    }
                    return state("PR_INVENTORY_INTERRUPTED", detail, resume, cause)
                }
                val dispatch = call("github_pr", arguments)
                if (progress != null) return state("PR_INVENTORY_PENDING", "Verified the first $progress changed-file pages. Continue the pinned PR inventory.", dispatch)
                if (dispatch != null) return state("COMPARE_REQUIRED", "Collect the pinned PR file inventory and select changed source ranges.", dispatch)
            }
            val rejected = receipts.values.lastOrNull { row ->
                val input = args(row)
                targetReceipt(row) &&
                    (targetConnection == null || row.text("tool").substringAfter("__", "") == targetConnection) &&
                    operation(row) == "github_context" &&
                    input["action"] == JsonPrimitive("changes") &&
                    input["base_sha"] == JsonPrimitive(base) &&
                    input["commit_sha"] == JsonPrimitive(head) &&
                    (input["page"] ?: JsonPrimitive(1)) == JsonPrimitive(1) &&
                    "view_cursor" !in input &&
                    row["trusted"] == JsonPrimitive(true) &&
                    row["verification_eligible"] != JsonPrimitive(false) &&
                    row["success"] == JsonPrimitive(false)
            }
            if (rejected != null) {
                val original = resolutionFailure(rejected)
                val partialTree = adaptive &&
                    comparisonScope == "RUNNING_BUILD_ACQUISITION" &&
                    original["inventory_retry_blocked"] != JsonPrimitive(true) &&
                    confirmedPartialTree(rejected, pair, nowMillis)
                val failure = if (partialTree) {
                    JsonObject(
                        original + buildJsonObject {
                            put("confirmed_partial_tree", true)
                            put("recovery_hint", "The observed page ended before tree discovery finished. Keep the pinned revisions and inspect the tree inventory without patches.")
                        }
                    )
                } else {
                    original
                }
                // An optional patch body can exceed the response limit even
                // when the pinned filenames and blob SHAs fit. Permit one
                // narrower inventory read on this same authorized connection.
                val transportFailure = rejected.text("error_code") in setOf("GITHUB_RESPONSE_TOO_LARGE", "GITHUB_UNEXPECTED_RESPONSE") &&
                    failure["inventory_retry_blocked"] != JsonPrimitive(true) &&
                    GitHubTransportRecovery.provenNoMutation(rejected) &&
                    listOf("retry_at_ms", "retry_not_before_ms").none { key -> ((failure[key] as? JsonPrimitive)?.longOrNull ?: 0) > nowMillis } &&
                    ((failure["retry_after_ms"] as? JsonPrimitive)?.longOrNull ?: 0) == 0L
                val recover = args(rejected)["include_patches"] == JsonPrimitive(true) &&
                    rejected["dispatched"] == JsonPrimitive(true) &&
                    rejected["shared_result"] != JsonPrimitive(true) &&
                    (transportFailure || partialTree && acquireSource)
                val next = if (recover && (!adaptive || !GitHubAdaptiveReview.attemptedInventory(pair, receipts.values))) call("github_context", comparisonArguments(false), rejected.text("tool")) else null
                if (adaptive &&
                    next == null &&
                    (partialTree || transportFailure && rejected.text("error_code") == "GITHUB_RESPONSE_TOO_LARGE")
                ) {
                    sourceWork = GitHubReviewSourceQueue.targeted(task, receipts, base, head, targetRepository, targetBinding)
                    val batch = sourceCalls(requireNotNull(sourceWork))
                    val gap = if (partialTree) "The file page ended before both trees were complete." else "The comparison exceeded the local size limit."
                    return state(
                        if (batch.isEmpty()) "TARGETED_SOURCE_REQUIRED" else "TARGETED_SOURCE_REVIEW",
                        "$gap Retained revisions ${base.take(12)} and ${head.take(12)} identify the requested endpoints. Only confirmed source ranges can support findings. A full comparison needs an authorized inventory for that pair.",
                        batch = batch,
                        failure = failure
                    )
                }
                return state(
                    "COMPARE_REQUIRED",
                    if (next != null) {
                        "Collect the pinned file inventory without optional patch bodies, then inspect changed source at both revisions."
                    } else {
                        "The pinned comparison could not be read (${failure.text("error_code")}). ${failure.text("recovery_hint")}"
                    },
                    next,
                    failure = failure
                )
            }
            if (restInventoryCannotCover) {
                sourceWork = GitHubReviewSourceQueue.targeted(task, receipts, base, head, targetRepository, targetBinding)
                val targeted = sourceCalls(requireNotNull(sourceWork))
                // The REST ceiling applies to PR file pages. The native changes reader
                // can independently walk the two immutable Git trees without patches.
                // Prefer a known source range, then try this pair once on its own route.
                val tree = if (adaptive &&
                    acquireSource &&
                    sourceCallLimit > 0 &&
                    targeted.isEmpty() &&
                    !GitHubAdaptiveReview.attemptedInventory(pair, receipts.values)
                ) {
                    call("github_context", comparisonArguments(false))
                } else {
                    null
                }
                return state(
                    when {
                        tree != null -> "COMPARE_REQUIRED"
                        targeted.isNotEmpty() -> "TARGETED_SOURCE_REVIEW"
                        else -> "TARGETED_SOURCE_REQUIRED"
                    },
                    if (tree != null) {
                        "The pinned PR exceeds REST file inventory coverage. Compare the base and head trees without patches. The PR merge-base coverage gap remains explicit."
                    } else {
                        "The pinned PR exceeds REST file inventory coverage. The REST inventory will not be repeated. Continue with exact requested or observed source paths, or an independently authorized Git/tree comparison at this pair. The coverage gap remains explicit; targeted source reads cannot establish exhaustive PR coverage."
                    },
                    batch = tree?.let { listOf(it) } ?: targeted,
                    restInventoryLimit = buildJsonObject {
                        put("observed_changed_files_total", restCeilingTotal)
                        put("outside_rest_limit", restCeilingTotal - GitHubPullFileInventory.REST_LIMIT)
                        observedRestCeiling?.second?.let { put("rest_prefix_files_verified", it) }
                        put("rest_file_limit", GitHubPullFileInventory.REST_LIMIT)
                        put("complete", false)
                        put("retry_same_inventory", false)
                        put("fallback", if (tree == null) "TARGETED_SOURCE_WITHOUT_COMPLETE_DIFF" else "PINNED_ENDPOINT_TREES")
                        put("git_tree_comparison_availability", if (tree == null) "NOT_OBSERVED" else schemaObservation)
                        put("automatic_git_tree_comparison_selected", tree != null)
                        put("next_action", "AUTHORIZED_GIT_TREE_COMPARISON_OR_EXACT_SOURCE_PATHS")
                    }
                )
            }
            return state("COMPARE_REQUIRED", "Compare the pinned revisions before reading changed source.", call("github_context", comparisonArguments(!adaptive)))
        }
        if (nativeTargets.size > 1) {
            return state("HEAD_REQUIRED", "More than one authorized repository/ref is selected. Select the exact review target before resolving its revisions.", observation = "STATUS_CONNECTION_AMBIGUOUS")
        }
        if (latestPull) {
            // A fresh, repository-bound open-PR inventory must establish that
            // the choice is unambiguous. A selected main branch is not a PR head.
            val inventories = receipts.values.filter {
                it["trusted"] == JsonPrimitive(true) &&
                    it["verification_eligible"] != JsonPrimitive(false) &&
                    targetReceipt(it) &&
                    operation(it) == "github_pr" &&
                    args(it).text("action") == "list" &&
                    args(it).text("state") == "open" &&
                    args(it)["verify_live"] == JsonPrimitive(true) &&
                    args(it)["per_page"] == JsonPrimitive(100) &&
                    args(it)["page"] in setOf(null, JsonPrimitive(1)) &&
                    args(it).keys.none { key -> key in setOf("head", "base", "view_cursor", "pull_number") } &&
                    (targetConnection == null || it.text("tool").substringAfter("__", "") == targetConnection) &&
                    it.text("repository").matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) &&
                    it.text("binding").isNotBlank()
            }
            val scopes = inventories.map { it.text("repository") to it.text("binding") }.distinct()
            if (scopes.size > 1) return state("PR_SELECTION_REQUIRED", "More than one repository binding supplied open pull requests. Select the repository and explicit PR number.")
            // The first complete selection belongs to the accepted task. A new
            // PR appearing during continuation cannot silently replace it.
            val prior = inventories.firstOrNull { row ->
                row["success"] == JsonPrimitive(true) &&
                    latestOpenPullNumber(data(row), (data(row)["items"] ?: data(row)["pull_requests"]) as? JsonArray, buildBranch(row.text("repository"))) != null
            } ?: inventories.lastOrNull()
            if (prior == null) {
                val selected = nativeTarget ?: return state("HEAD_REQUIRED", "Select an authorized repository before resolving its latest open PR.")
                val arguments = buildJsonObject {
                    put("action", "list")
                    put("state", "open")
                    put("per_page", 100)
                    put("page", 1)
                    put("verify_live", true)
                    put("owner", selected.first.substringBefore('/'))
                    put("repo", selected.first.substringAfter('/'))
                }
                return state("PR_BASE_LOOKUP", "Resolve the requested latest open PR from a live repository inventory.", call("github_pr", arguments))
            }
            if (prior["success"] != JsonPrimitive(true)) {
                val failure = resolutionFailure(prior)
                return state("HEAD_REQUIRED", "The latest open-PR inventory could not be verified. ${failure.text("recovery_hint")}", failure = failure)
            }
            val result = data(prior)
            val items = (result["items"] ?: result["pull_requests"]) as? JsonArray
            val number = latestOpenPullNumber(result, items, buildBranch(prior.text("repository")))
            if (number == null) {
                return state("PR_SELECTION_REQUIRED", "The latest-PR selector could not establish the newest open PR from a complete inventory. Specify the intended PR number; no branch or baseline was guessed.")
            }
            if (plural && items != null && items.size > 1) {
                // latestOpenPullNumber validated the complete, distinct inventory
                // and all creation timestamps. Keep this selection across pages.
                requestedPullNumbers = items.filterIsInstance<JsonObject>()
                    .sortedWith(compareByDescending<JsonObject> { java.time.Instant.parse(it.text("created_at")) }.thenByDescending { it.text("number").toInt() })
                    .map { it.text("number").toInt() }
                if (GitHubRequestCompletion.requestsExecution(task) || GitHubTestChecklist.integration(task)) {
                    return state("PR_SELECTION_REQUIRED", "Multiple open PRs match. Select one PR before running a revision-bound suite or making changes.")
                }
            }
            selectedPull = PullReview(requestedPullNumbers.getOrNull(pullIndex) ?: number, null)
            pullSelectionReceiptId = receipts.entries.firstOrNull { it.value == prior }?.key
            targetRepository = prior.text("repository")
            targetBinding = prior.text("binding")
            targetConnection = prior.text("tool").substringAfter("__", "")
        }
        val requestedPull = selectedPull
        if (requestedPull != null) {
            // Inspect the requested PR directly rather than treating the selected
            // default branch as the comparison head or enumerating every open PR.
            val observed = receipts.values.filter {
                it["trusted"] == JsonPrimitive(true) &&
                    it["verification_eligible"] != JsonPrimitive(false) &&
                    targetReceipt(it) &&
                    operation(it) == "github_pr" &&
                    args(it).text("action") == "context" &&
                    args(it)["review_inventory"] != JsonPrimitive(true) &&
                    // A pinned file page is comparison evidence, not a new PR identity.
                    // Its failure or foreign binding must not supersede metadata.
                    !(
                        args(it)["include_files"] != JsonPrimitive(false) &&
                            (args(it)["expected_head_sha"] != null || args(it)["expected_base_sha"] != null)
                        ) &&
                    (args(it)["pull_number"] as? JsonPrimitive)?.intOrNull == requestedPull.number &&
                    (targetConnection == null || it.text("tool").substringAfter("__", "") == targetConnection)
            }
            val scopes = observed.map { it.text("repository") to it.text("binding") }.distinct()
            if (scopes.size > 1) return state("HEAD_REQUIRED", "More than one repository binding supplied this PR number. Select the intended repository before comparing.")
            val prior = observed.lastOrNull()

            // An ordinary context read fetches file and check pages by default. Its
            // timeout is not evidence that the PR metadata itself is unavailable.
            fun readRevisions(receipt: JsonObject?): Plan {
                val arguments = buildJsonObject {
                    put("action", "context")
                    put("pull_number", requestedPull.number)
                    put("include_files", false)
                    put("include_checks", false)
                    put("verify_live", true)
                    val repository = nativeTarget?.first ?: receipt?.text("repository")?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) }
                    repository?.let {
                        put("owner", it.substringBefore('/'))
                        put("repo", it.substringAfter('/'))
                    }
                }
                return state("HEAD_REQUIRED", "Read the pull request's base and head without requesting its file or check pages.", call("github_pr", arguments, receipt?.text("tool")))
            }
            if (prior == null) return readRevisions(null)
            // A moving PR can exhaust the composite read's single retry. Read only
            // its current identity once, without carrying over files or checks.
            val headRace = prior.text("error_code") == "GITHUB_PR_HEAD_CHANGED" &&
                prior.text("binding").isNotBlank() &&
                prior["dispatched"] == JsonPrimitive(true) &&
                (prior["execution"] as? JsonObject)?.get("phase") == JsonPrimitive("READ_FAILED") &&
                prior["shared_result"] != JsonPrimitive(true) &&
                prior["source_observation_receipt_id"] == null &&
                GitHubTransportRecovery.provenNoMutation(prior) &&
                !inventoryRetryBlocked(prior) &&
                (args(prior)["page"] ?: JsonPrimitive(1)) == JsonPrimitive(1) &&
                (args(prior)["check_page"] ?: JsonPrimitive(1)) == JsonPrimitive(1)
            if (prior["success"] == JsonPrimitive(false) &&
                (headRace || prior.text("error_code") in setOf("READ_DEADLINE", "APP_ERROR", "GITHUB_UNEXPECTED_RESPONSE", "GITHUB_RESPONSE_TOO_LARGE")) &&
                args(prior)["expected_head_sha"] == null &&
                args(prior)["expected_base_sha"] == null &&
                args(prior)["expected_head"] == null &&
                observed.none { args(it)["include_files"] == JsonPrimitive(false) && args(it)["include_checks"] == JsonPrimitive(false) }
            ) {
                val recovery = readRevisions(prior)
                if (recovery.nextCall != null) return recovery
            }
            if (prior["success"] != JsonPrimitive(true)) {
                val failure = resolutionFailure(prior)
                return state("HEAD_REQUIRED", "The latest exact pull-request read failed (${failure.text("error_code")}). ${failure.text("recovery_hint")} Earlier observations remain retained.", failure = failure)
            }
            val result = data(prior)
            val pull = result["pull_request"] as? JsonObject
                ?: return state("HEAD_REQUIRED", "The pull-request observation does not contain its revision metadata. Restore the exact retained PR response.")
            val headRef = pull["head"] as? JsonObject
                ?: return state("HEAD_REQUIRED", "The pull-request head is unavailable.")
            val baseRef = pull["base"] as? JsonObject
                ?: return state("HEAD_REQUIRED", "The pull-request base is unavailable.")
            val observedRepo = prior.text("repository")
            fun repositoryOf(ref: JsonObject): String = (ref["repo"] as? JsonObject)?.text("full_name").orEmpty()
            if ((pull["number"] as? JsonPrimitive)?.intOrNull != requestedPull.number ||
                !observedRepo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) ||
                prior.text("binding").isBlank() ||
                !repositoryOf(headRef).equals(observedRepo, true) ||
                !repositoryOf(baseRef).equals(observedRepo, true) ||
                !sha.matches(headRef.text("sha")) ||
                !sha.matches(baseRef.text("sha")) ||
                result.text("head_sha").let { it.isNotBlank() && !it.equals(headRef.text("sha"), true) } ||
                result.text("base_sha").let { it.isNotBlank() && !it.equals(baseRef.text("sha"), true) }
            ) {
                return state("HEAD_REQUIRED", "The observed PR number, repository or revision pair is incomplete or inconsistent. Cross-repository heads require a separate authorized source binding; do not guess or switch repositories.")
            }
            targetRepository = observedRepo
            targetBinding = prior.text("binding")
            targetConnection = prior.text("tool").substringAfter("__", "")
            headReceiptId = receipts.entries.lastOrNull { it.value == prior }?.key
            head = headRef.text("sha").lowercase(java.util.Locale.ROOT)
            headBranch = headRef.text("ref").takeIf { literalRef.matches(it) && !sha.matches(it) }
            // A verified publication to this exact branch extends its retained
            // head. It cannot redirect the task to another branch or silently
            // reuse source and test proof from before that publication.
            for ((id, row) in receipts.entries.dropWhile { it.value !== prior }.drop(1)) {
                if (!targetReceipt(row) ||
                    row["trusted"] != JsonPrimitive(true) ||
                    row["verification_eligible"] == JsonPrimitive(false) ||
                    row["success"] != JsonPrimitive(true) ||
                    row.text("tool").substringAfter("__", "") != targetConnection ||
                    args(row).text("branch") != headBranch ||
                    args(row).text("expected_head_sha") != head
                ) {
                    continue
                }
                val published = GitHubIssueRemediation.publishedRevision(row) ?: continue
                head = published.lowercase(java.util.Locale.ROOT)
                headReceiptId = id
            }
            pullInventorySize = (pull["changed_files"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val staleInventory = receipts.values.toList().dropWhile { it !== prior }.drop(1).lastOrNull { row ->
                targetReceipt(row) &&
                    operation(row) == "github_pr" &&
                    args(row)["review_inventory"] == JsonPrimitive(true) &&
                    args(row)["pull_number"] == JsonPrimitive(requestedPull.number) &&
                    args(row)["expected_head_sha"] == headRef["sha"] &&
                    args(row)["expected_base_sha"] == baseRef["sha"] &&
                    row["trusted"] == JsonPrimitive(true) &&
                    row["verification_eligible"] != JsonPrimitive(false) &&
                    row["success"] == JsonPrimitive(false) &&
                    row.text("tool").substringAfter("__", "") == targetConnection &&
                    row["shared_result"] != JsonPrimitive(true) &&
                    row["source_observation_receipt_id"] == null &&
                    !inventoryRetryBlocked(row) &&
                    (
                        row["error_code"] == JsonPrimitive("EVIDENCE_REVISION_MISMATCH") ||
                            row["error_code"] == JsonPrimitive("GITHUB_PR_HEAD_CHANGED") &&
                            row["dispatched"] == JsonPrimitive(true) &&
                            GitHubTransportRecovery.provenNoMutation(row)
                        )
            }
            val statusDrift = latestPull &&
                bindSourceOnly &&
                receipts.values.toList().dropWhile { it !== prior }.drop(1).any { row ->
                    targetReceipt(row) &&
                        row["trusted"] == JsonPrimitive(true) &&
                        row["success"] == JsonPrimitive(true) &&
                        row["verification_eligible"] != JsonPrimitive(false) &&
                        GitHubEvidenceOrigin.of(row) == "LIVE" &&
                        row.text("tool").substringAfter("__", "") == targetConnection &&
                        operation(row) == "github_context" &&
                        args(row).text("action") == "status" &&
                        args(row).text("ref") == headBranch &&
                        args(row).text("commit_sha") == head &&
                        data(row).text("branch") == headBranch &&
                        data(row).text("commit_sha").let { sha.matches(it) && !it.equals(head, true) }
                }
            if (staleInventory != null || statusDrift) {
                val refresh = buildJsonObject {
                    put("action", "context")
                    put("pull_number", requestedPull.number)
                    put("include_files", false)
                    put("include_checks", false)
                    put("response_detail", "full")
                    put("verify_live", true)
                }
                return state("HEAD_REQUIRED", "The PR moved during inventory collection. Refresh its metadata before interpreting the remaining evidence.", call("github_pr", refresh))
            }
            // Source ownership is known before optional comparison/source work. A
            // guard must not re-enter acquisition to discover the identity needed
            // to dispatch that acquisition in the first place.
            base = baseRef.text("sha").lowercase(java.util.Locale.ROOT)
            policy = if (latestPull) "LATEST_OPEN_PR_BASE" else "EXPLICIT_PR_BASE"
            if (GitHubRequestCompletion.interactionReview(task)) {
                val revisionWork = GitHubInteractionComparison.plan(task, observed, prior, head, baseRef.text("sha"), observedRepo, targetBinding, receipts, acquireSource, ::targetReceipt, ::call)
                auditDeltas += revisionWork.observations
                revisionWork.work?.let { sourceWork = it }
                if (bindSourceOnly) return state("SOURCE_BOUND", "The latest PR source and observed comparison baselines are bound to this task.")
                revisionWork.next?.let { return state(revisionWork.state, revisionWork.detail, it) }
                // A request about this interaction compares deployed behavior with
                // the candidate. The independent main-to-PR inventory cannot gate
                // that scoped diagnosis unless the user requested exhaustive review.
                if (latestPull && requestedPull.baseline == null && !GitHubInteractionComparison.requiresWholePullInventory(task)) {
                    val incident = revisionWork.observations.firstOrNull {
                        it.text("origin") == "RUNNING_BUILD" &&
                            (it.text("state") == "PINNED_CHANGE_OBSERVATION" || GitHubAdaptiveReview.enabled && it.text("state") == "OBSERVATION_UNAVAILABLE")
                    }
                    val installed = incident?.text("base_sha")
                    if (installed != null && installed != head && sha.matches(installed)) {
                        val coverage = GitHubComparisonCoverage.observe(receipts) { row ->
                            targetReceipt(row) &&
                                operation(row) == "github_context" &&
                                args(row).text("action") == "changes" &&
                                data(row).text("base_sha") == installed &&
                                data(row).text("head_sha") == head
                        }
                        if (coverage?.complete == true || GitHubAdaptiveReview.enabled) {
                            pullBaseSha = baseRef.text("sha")
                            base = installed
                            policy = "RUNNING_BUILD_TO_LATEST_PR_HEAD"
                            comparisonScope = if (coverage?.complete == true) "RUNNING_BUILD_DELTA" else "RUNNING_BUILD_ACQUISITION"
                            return comparePinned()
                        }
                    }
                }
            }
            val requestedBase = requestedPull.baseline
            if (requestedBase == null || requestedBase == baseRef.text("ref") || requestedBase.equals(baseRef.text("sha"), true)) {
                base = baseRef.text("sha").lowercase(java.util.Locale.ROOT)
                policy = if (latestPull) "LATEST_OPEN_PR_BASE" else "EXPLICIT_PR_BASE"
            } else if (sha.matches(requestedBase)) {
                base = requestedBase.lowercase(java.util.Locale.ROOT)
                policy = "EXPLICIT_BASE_SHA"
            } else {
                policy = "EXPLICIT_BASE_REF"
                val observedBaseline = eligible.lastOrNull { targetReceipt(it) && lookupMatches(it, requestedBase) && sha.matches(data(it).text("commit_sha")) }
                if (observedBaseline == null) {
                    val arguments = buildJsonObject {
                        put("action", "commit")
                        put("ref", requestedBase)
                    }
                    blockedResolution(arguments)?.let { return it }
                    return state("BASE_REF_REQUIRED", "Resolve the requested PR comparison baseline to its exact SHA.", call("github_context", arguments))
                }
                base = data(observedBaseline).text("commit_sha")
            }
            if (bindSourceOnly) return state("SOURCE_BOUND", "The latest PR source is bound independently of comparison progress.")
            if (base.equals(head, true)) return state("BASELINE_REQUIRED", "The requested PR comparison resolved to the same base and head. Select a distinct baseline before reviewing.")
            return comparePinned()
        }
        val context = eligible.lastOrNull {
            val selectedMatch = nativeTarget?.let { selected ->
                val matchesRef = if (sha.matches(selected.second)) {
                    data(it).text("commit_sha").equals(selected.second, ignoreCase = true)
                } else {
                    data(it).text("branch") == selected.second
                }
                it.text("tool").substringAfter("__", "") == selected.third && matchesRef
            } ?: true
            targetReceipt(it) &&
                selectedMatch &&
                operation(it) == "github_context" &&
                args(it).text("action") == "status" &&
                sha.matches(data(it).text("commit_sha")) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                (it.text("workspace_branch").isBlank() || data(it).text("branch") == it.text("workspace_branch"))
        }
        if (context == null) {
            val arguments = buildJsonObject {
                put("action", "status")
                nativeTarget?.let { selected ->
                    put("owner", selected.first.substringBefore('/'))
                    put("repo", selected.first.substringAfter('/'))
                    put("ref", selected.second)
                    put("verify_live", true)
                }
            }
            val next = call("github_context", arguments)
            if (next != null) return state("HEAD_REQUIRED", "Resolve the selected branch and default branch before comparing.", next)
            val candidates = githubFamilyTools(tools, "github_context")
            val selectedTool = candidates.firstOrNull { ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty() }
            val prior = receipts.values.filter {
                targetReceipt(it) &&
                    it["trusted"] == JsonPrimitive(true) &&
                    it["verification_eligible"] != JsonPrimitive(false) &&
                    it.text("tool") == selectedTool?.name &&
                    args(it) == arguments
            }
            val failed = prior.takeIf { rows -> rows.map { it.text("repository") to it.text("workspace_branch") }.distinct().size == 1 }
                ?.lastOrNull()?.takeIf { it["success"] == JsonPrimitive(false) }
            val authorizedContext = authorizedTools.filter { it.modelVisible && it.name.githubOperationFamily() == "github_context" }
            val observation = when {
                candidates.isEmpty() && authorizedContext.isEmpty() -> "STATUS_TOOL_NOT_EXPOSED"
                candidates.isEmpty() && tools.none { it.modelVisible && it.name == GitHubAuthorizedCatalog.TOOL } -> "STATUS_DISCOVERY_UNAVAILABLE"
                candidates.isEmpty() && authorizedContext.map { it.name.substringAfter("__", "") }.distinct().size > 1 -> "STATUS_CONNECTION_AMBIGUOUS"
                candidates.isEmpty() -> "STATUS_ACQUISITION_UNAVAILABLE"
                selectedTool == null -> "STATUS_ARGUMENTS_UNAVAILABLE"
                failed != null -> "STATUS_READ_FAILED"
                else -> "STATUS_RECEIPT_UNUSABLE"
            }
            val detail = when (observation) {
                "STATUS_TOOL_NOT_EXPOSED" -> "The selected review needs an authorized repository-status read. Enable the GitHub context tool for the selected profile and conversation, confirm the connection, then resume. No status request was dispatched by this admission check; remote access remains untested."
                "STATUS_DISCOVERY_UNAVAILABLE", "STATUS_ACQUISITION_UNAVAILABLE" -> "The authorized repository-status contract is not executable in this round. Restore the selected connection's tool catalog and resume the saved comparison; do not choose a different repository or guess its head."
                "STATUS_CONNECTION_AMBIGUOUS" -> "More than one GitHub connection is available. Select the intended review connection and resume without changing the accepted repository."
                else -> "The selected branch head could not be verified from repository status."
            }
            return state("HEAD_REQUIRED", detail, failure = failed?.let(::resolutionFailure), observation = observation)
        }
        val selected = data(context)
        targetRepository = context.text("repository")
        targetBinding = context.text("binding").takeIf(String::isNotBlank)
        targetConnection = context.text("tool").substringAfter("__", "")
        headReceiptId = receipts.entries.lastOrNull { it.value == context }?.key
        head = selected.text("commit_sha")
        val branch = selected.text("branch").ifBlank { context.text("workspace_branch").ifBlank { context.text("branch") } }
        val default = selected.text("default_branch").ifBlank { (selected["repository"] as? JsonObject)?.text("default_branch").orEmpty() }
        val selection = baseline(task)
        if (selection.invalid) return state("BASELINE_REQUIRED", "The supplied baseline is missing, unsupported or ambiguous. Send one literal baseline on its own line: Baseline: <commit, tag or branch>. Saved observations remain retained.")
        // Continuation envelopes change the prompt while retaining the same accepted task.
        // Bind the question to that task so a saved answer can be consumed after resumption.
        val decisionTask = GitHubTaskContinuity.decisionRequestIdentity(task)
        val initialChoiceId = "review-baseline-" + GitHubEvidenceBook.digest("$decisionTask|$targetRepository|$head").take(24)
        val resumeChoiceId = resumeTurn?.takeIf { it.matches(Regex("[0-9]{1,20}:[0-9]{1,20}")) }
            ?.let { "$initialChoiceId-turn-" + GitHubEvidenceBook.digest(it).take(24) }
        val choiceId = resumeChoiceId ?: initialChoiceId
        val priorChoiceId = Regex("${Regex.escape(initialChoiceId)}(?:-turn-[0-9a-f]{24})?")
        val matchingChoices = receipts.entries.filter { (_, row) ->
            targetReceipt(row) &&
                row.text("tool") == "github_decide" &&
                priorChoiceId.matches(row.text("call_id")) &&
                row["shared_result"] == JsonPrimitive(true) &&
                row["dispatched"] == JsonPrimitive(false) &&
                data(row).text("expected_head_sha").let { it.isBlank() || it.equals(head, ignoreCase = true) }
        }
        // A later pending replay must never hide a previously accepted answer.
        // Cancellation remains a terminal choice when no answer was accepted.
        val choiceEntry = matchingChoices.lastOrNull { (_, row) ->
            row["success"] == JsonPrimitive(true) &&
                data(row)["cancelled"] == JsonPrimitive(false) &&
                data(row).text("user_answer").isNotBlank()
        } ?: matchingChoices.lastOrNull { (_, row) ->
            data(row)["cancelled"] == JsonPrimitive(true) || row.text("error_code") == "GITHUB_USER_STOP"
        } ?: matchingChoices.lastOrNull()
        val choice = choiceEntry?.value
        if (selection.ref == null) baselineDecisionReceiptId = choiceEntry?.key
        val requestedBase = selection.ref ?: choice?.let {
            // Reopen a dismissed local choice once per explicit chat turn. Polls and restores of
            // that same turn remain paused. A previous successful answer still resolves normally.
            val result = data(it)
            if (it["success"] != JsonPrimitive(true) || result["cancelled"] != JsonPrimitive(false)) {
                if (resumeChoiceId != null &&
                    receipts.values.none { row -> row.text("call_id") == resumeChoiceId } &&
                    (result["cancelled"] == JsonPrimitive(true) || it.text("error_code") == "GITHUB_USER_STOP")
                ) {
                    return@let null
                }
                return if (result["cancelled"] == JsonPrimitive(true) || it.text("error_code") == "GITHUB_USER_STOP") {
                    state("PAUSED_USER_CANCELLED", "Baseline selection was cancelled. The saved review remains paused until an explicit continuation requests the choice again.")
                } else {
                    state("BASELINE_REQUIRED", "The saved baseline choice is awaiting an answer. Retain this question and the current review observations.")
                }
            }
            val answer = result.text("user_answer")
            val options = (args(it)["options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val parent = options.singleOrNull { option -> option.text("label") == answer && option.text("label").startsWith("Before this commit") }
                ?.text("detail")?.takeIf(sha::matches)
            parent ?: answer.takeIf(literalRef::matches) ?: return state("BASELINE_REQUIRED", "Select one commit, tag or branch to continue the saved review.")
        }
        if (requestedBase != null) {
            policy = if (sha.matches(requestedBase)) "EXPLICIT_BASE_SHA" else "EXPLICIT_BASE_REF"
            if (sha.matches(requestedBase)) {
                base = requestedBase.lowercase(java.util.Locale.ROOT)
            } else {
                val baseline = eligible.lastOrNull {
                    targetReceipt(it) &&
                        lookupMatches(it, requestedBase) &&
                        sha.matches(data(it).text("commit_sha"))
                }
                if (baseline == null) {
                    val arguments = buildJsonObject {
                        // Inspect the baseline without selecting it as the workspace.
                        put("action", "commit")
                        put("ref", requestedBase)
                    }
                    blockedResolution(arguments)?.let { return it }
                    return state("BASE_REF_REQUIRED", "Resolve the explicitly supplied baseline to an immutable commit before reviewing.", call("github_context", arguments))
                }
                base = data(baseline).text("commit_sha")
            }
        }
        if (base.isBlank()) {
            val pulls = eligible.filter { targetReceipt(it) && operation(it) == "github_pr" && args(it).text("action") in setOf("list", "headers", "context") }
            // Headers are a flat GraphQL projection; full context/list uses
            // nested refs. Both must bind the base to this exact selected head.
            val matchingPullBases = pulls.asReversed().flatMap { row ->
                val source = data(row)
                ((source["items"] ?: source["pull_requests"]) as? JsonArray)?.filterIsInstance<JsonObject>()
                    ?: listOf(source["pull_request"] as? JsonObject ?: source)
            }.mapNotNull { pull ->
                val headRef = (pull["head"] as? JsonObject)
                val observedHead = headRef?.text("sha").orEmpty().ifBlank { pull.text("head_sha") }
                val observedRef = headRef?.text("ref").orEmpty().ifBlank { pull.text("head_ref") }
                val observedBase = (pull["base"] as? JsonObject)?.text("sha").orEmpty().ifBlank { pull.text("base_sha") }
                if (!observedHead.equals(head, ignoreCase = true) || !sha.matches(observedBase)) return@mapNotNull null
                if (branch.isNotBlank() && observedRef.isNotBlank() && observedRef != branch && !sha.matches(branch)) return@mapNotNull null
                observedBase.lowercase(java.util.Locale.ROOT)
            }.distinct()
            if (matchingPullBases.size > 1) {
                return state("BASELINE_REQUIRED", "Multiple observed pull requests match the selected head but have different base revisions. Specify the intended baseline explicitly; no arbitrary comparison was selected.")
            }
            if (matchingPullBases.size == 1) {
                base = matchingPullBases.single()
                policy = "OBSERVED_PR_BASE"
            } else {
                // A review of the selected default branch has no implied comparison base.
                // Ask immediately instead of consuming the user's tool budget paging an
                // unrelated PR inventory. A previously verified, exactly matching PR
                // above is still eligible to supply its observed base SHA.
                if (branch.isNotBlank() && default.isNotBlank() && branch == default) {
                    val observedHead = eligible.lastOrNull {
                        targetReceipt(it) &&
                            it.text("tool").substringAfter("__", "") == targetConnection &&
                            operation(it) == "github_context" &&
                            args(it).text("action") == "commit" &&
                            data(it).text("commit_sha").equals(head, ignoreCase = true)
                    }
                    val parent = (observedHead?.let(::data)?.get("parents") as? JsonArray)?.firstOrNull()
                        ?.let { it as? JsonObject }?.text("sha")?.takeIf { sha.matches(it) && it.any { digit -> digit != '0' } && !it.equals(head, ignoreCase = true) }
                    // The review preset runs on a fixed time budget, often with nobody watching. Its question had
                    // one concrete answer: the state before the latest change. Use it, say so in the report, and
                    // leave every other base to an explicit "Baseline:" line. A written request is still asked.
                    if (choice == null && REVIEW_PRESET in request(task)) {
                        if (observedHead == null) {
                            val lookup = call(
                                "github_context",
                                buildJsonObject {
                                    put("action", "commit")
                                    put("ref", head)
                                }
                            )
                            if (lookup != null) return state("HEAD_REQUIRED", "Checking the parent of the pinned revision.", lookup)
                        }
                        if (parent != null) {
                            base = parent.lowercase(java.util.Locale.ROOT)
                            policy = PRESET_PARENT
                            if (bindSourceOnly) return state("SOURCE_BOUND", "The preset selected the observed parent and head.")
                            return comparePinned()
                        }
                    }
                    val decision = tools.singleOrNull { it.name == "github_decide" && it.modelVisible && dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.USER_DECISION in it.capabilities }
                    if (decision != null) {
                        if (observedHead == null) {
                            val lookup = call(
                                "github_context",
                                buildJsonObject {
                                    put("action", "commit")
                                    put("ref", head)
                                }
                            )
                            if (lookup != null) return state("HEAD_REQUIRED", "Checking the parent of the pinned revision.", lookup)
                        }
                        val question = "Which baseline should this review compare with ${head.take(12)}?"
                        val options = listOf(
                            buildJsonObject {
                                if (parent == null) {
                                    put("label", "Enter a commit")
                                    put("enter_value", true)
                                } else {
                                    put("label", "Before this commit (${parent.take(12)})")
                                    put("detail", parent)
                                }
                            },
                            buildJsonObject {
                                put("label", "Choose a tag or branch")
                                put("enter_value", true)
                            }
                        )
                        val arguments = buildJsonObject {
                            put("question", question)
                            put("context", "$targetRepository · $branch. The review will continue from its saved evidence.")
                            put("options", JsonArray(options))
                        }
                        return state("BASELINE_REQUIRED", question, ProviderEvent.ToolCall(choiceId, decision.name, arguments))
                    }
                    val suggestion = parent?.let { " For a one-commit review, you can select the observed parent with Baseline: $it." }.orEmpty()
                    return state("BASELINE_REQUIRED", "The selected branch is also the default branch ($branch). Send the review request again with Baseline: <commit, tag or branch>.$suggestion Saved observations remain retained.")
                }
                val inventory = pulls.filter { args(it).text("action") == "list" }
                if (inventory.isEmpty()) {
                    return state(
                        "PR_BASE_LOOKUP",
                        "Look for a PR whose head matches the pinned selected revision.",
                        call(
                            "github_pr",
                            buildJsonObject {
                                put("action", "list")
                                put("state", "open")
                                put("per_page", 100)
                                // GitHub accepts owner:branch. Scope the list to
                                // the native target instead of scanning all PRs.
                                nativeTarget?.let { selected ->
                                    put("owner", selected.first.substringBefore('/'))
                                    put("repo", selected.first.substringAfter('/'))
                                    if (!sha.matches(selected.second)) put("head", selected.first.substringBefore('/') + ":" + selected.second)
                                    put("verify_live", true)
                                }
                            }
                        )
                    )
                }
                val pending = GitHubTestChecklist.pendingPages(GitHubTestChecklist.paginationReceipts(receipts) { targetReceipt(it) && operation(it) == "github_pr" && args(it).text("action") == "list" }).firstOrNull()
                if (pending != null) return state("PR_BASE_LOOKUP", "Finish the exact retained PR inventory page before excluding a PR base.", (pending["arguments"] as? JsonObject)?.let { call(pending.text("tool").githubOperationFamily(), it, issuedToolName = pending.text("tool")) })
                if (inventory.none { data(it)["has_more"] == JsonPrimitive(false) }) return state("PR_BASE_UNVERIFIED", "PR inventory completeness is unverified; reuse its exact continuation or establish the intended baseline.")
                if (branch.isBlank() || default.isBlank()) return state("BASELINE_REQUIRED", "The selected/default branch identity is incomplete. Choose the baseline for the captured head.")
                policy = "DEFAULT_BRANCH_HEAD"
                val baseline = eligible.lastOrNull { targetReceipt(it) && lookupMatches(it, default) && sha.matches(data(it).text("commit_sha")) }
                if (baseline == null) {
                    val arguments = buildJsonObject {
                        put("action", "commit")
                        put("ref", default)
                    }
                    blockedResolution(arguments)?.let { return it }
                    return state(
                        "BASE_SHA_REQUIRED",
                        "Resolve the default branch to an exact immutable comparison SHA.",
                        call("github_context", arguments)
                    )
                }
                base = data(baseline).text("commit_sha")
            }
        }
        if (branch.isNotBlank() && branch == default && base.equals(head, ignoreCase = true)) {
            return state("BASELINE_REQUIRED", "The selected baseline resolves to the default branch head. Choose a different commit, tag or branch to review a change.")
        }
        return comparePinned()
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
