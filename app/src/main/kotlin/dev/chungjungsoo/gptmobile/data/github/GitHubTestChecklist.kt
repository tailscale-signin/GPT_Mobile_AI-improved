package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Receipt-derived checkpoints survive restarts without replaying completed writes. */
internal object GitHubTestChecklist {
    /** Enough to observe a first, an advancing and a following page of one collection. */
    private const val INVENTORY_SAMPLE_PAGES = 3

    /** Tool calls are unlimited by default. A capability audit still must not become a full history export. */
    const val UNREQUESTED_INVENTORY_PAGES = 100

    private data class Capability(val tool: String, val action: String, val scope: String, val automatic: Boolean = false)
    private val capabilities = listOf(
        Capability("github_context", "status", "Repository status", true),
        Capability("repository_graph", "status", "Engineering gateway graph status", true),
        Capability("repository_workspace", "catalog", "Host-approved offline workspace checks", true),
        Capability("github_pr", "list", "Pull request inventory", true),
        Capability("github_context", "checks", "Checks for selected SHA", true),
        Capability("github_context", "branches", "Branch inventory", true),
        Capability("github_context", "commits", "Recent commits", true),
        Capability("github_issue", "list", "Issue inventory", true),
        Capability("github_release", "list", "Release inventory", true),
        Capability("github_release", "tags", "Tag inventory", true),
        Capability("github_ci", "workflows", "Workflow inventory", true),
        Capability("github_ci", "runs", "Recent workflow runs", true),
        Capability("github_search", "", "Path search"),
        Capability("github_read", "", "Pinned source read"),
        Capability("github_commit", "branch", "Isolated branch creation"),
        Capability("github_stage_patch", "", "Patch staging"),
        Capability("github_commit", "commit", "Commit publication"),
        Capability("github_pr", "create", "Draft PR creation"),
        Capability("github_ci", "dispatch", "Workflow dispatch"),
        Capability("github_ci", "rerun", "Workflow rerun"),
        Capability("github_ci", "cancel", "Workflow cancellation"),
        Capability("github_pr", "merge", "PR merge"),
        Capability("github_commit", "delete_branch", "Fixture cleanup")
    )

    fun integration(task: String): Boolean {
        if (isGatewayIntegrationTask(task) || !GitHubTaskCoverage.matches(task)) return false
        val explicitGitHub = Regex("(?i)\\bgithub\\b").containsMatchIn(task)
        // The suite request in the diagnostic used "intergration". Accept that
        // spelling only for an explicit GitHub test request; source work mentioning
        // integrations must still go through the ordinary engineering planner.
        return Regex("(?i)\\b(?:tools?|integrations?|functionality)\\b").containsMatchIn(task) ||
            explicitGitHub &&
            Regex("(?i)\\b(?:intergrations?|capabilities|operations)\\b").containsMatchIn(task) ||
            task.trim().matches(Regex("(?i)(?:please\\s+)?test\\s+all[.!]?"))
    }

    fun fixtureApprovalPreflight(mode: GitHubDecisionMode?, binding: String, repository: String, branch: String, runtime: JsonObject): JsonObject = buildJsonObject {
        val automatic = mode == GitHubDecisionMode.AUTO_APPROVE
        put("schema", "github.fixture-approval-preflight.v1")
        put("binding", binding)
        put("repository", repository)
        put("selected_branch", branch)
        put("decision_mode", mode?.name ?: "UNKNOWN")
        put(
            "state",
            if (automatic) {
                "READY"
            } else if (mode == null) {
                "UNKNOWN"
            } else {
                "CONDITIONAL"
            }
        )
        put("mutation_dispatched", false)
        put("ordinary_tool_auto_approval_is_fixture_authority", false)
        put("approval_source", "TASK_BOUND_FIXTURE_POLICY")
        put("completed_read_receipts_reusable", true)
        put("read_only_alternative", "Start an Inspect existing fixtures only workflow to qualify read-only coverage without creating or modifying fixtures.")
        put("runtime_identity", runtime)
        put("scope", "AUTO_APPROVE applies only to the dedicated codex-self-test/* fixture branch; regular repository writes still use their configured approval policy.")
        put(
            "reason",
            if (automatic) {
                "The effective GitHub decision mode was verified before fixture creation. Fixture-only native auto-approval is restricted to the owned codex-self-test/* branch."
            } else {
                if (mode == null) {
                    "The effective GitHub approval mode could not be verified. Recheck the bound profile and task before preparing a fixture."
                } else {
                    "This task retains its accepted fixture policy. General tool auto-approval does not authorize fixture changes. Use its exact approval interaction, or select fixture-only automatic approval before starting a new fixture test. Completed reads remain retained."
                }
            }
        )
    }
    private fun trusted(receipts: Map<String, JsonObject>) = (receipts as? GitHubReceiptSnapshot)?.trusted ?: receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
    private fun matches(receipt: JsonObject, capability: Capability): Boolean = receipt.text("tool").githubOperationFamily() == capability.tool &&
        (receipt["arguments"] as? JsonObject)?.containsKey("view_cursor") != true &&
        (capability.action.isBlank() || (receipt["arguments"] as? JsonObject)?.text("action") == capability.action)

    internal fun sameCall(receipt: JsonObject, recipe: JsonObject, issuer: JsonObject? = null): Boolean {
        if (issuer != null && (issuer["binding"] != receipt["binding"] || issuer["repository"] != receipt["repository"])) return false
        val arguments = recipe["arguments"] as? JsonObject ?: return false
        // The runner may send a read through the other facade of the same connection. It is still this page.
        if (!receipt.text("tool").githubReadFacadeMatches(recipe.text("tool"))) return false
        val actual = receipt["arguments"] as? JsonObject ?: return false
        if (recipe.text("tool").githubOperationFamily() == "github_context" &&
            arguments["action"] == JsonPrimitive("changes") &&
            actual["action"] == JsonPrimitive("changes") &&
            "view_cursor" !in arguments &&
            "view_cursor" !in actual
        ) {
            val observedSize = data(receipt)?.let(GitHubComparisonPage::observedSize) ?: return false
            val issuingData = issuer?.let(::data)
            val issuingSize = issuingData?.let(GitHubComparisonPage::observedSize)
            if (issuingData != null && issuingSize == null) return false
            val issuedSize = if (issuingData != null && "effective_per_page" !in issuingData) {
                GitHubComparisonPage.DEFAULT_SIZE
            } else {
                (arguments["per_page"] as? JsonPrimitive)?.intOrNull ?: issuingSize ?: GitHubComparisonPage.DEFAULT_SIZE
            }
            val observedData = data(receipt)
            // Explicit continuation pins and implicit workspace selectors can describe
            // the same immutable comparison. Do not let either hide a different pair.
            if (issuingData != null &&
                observedData != null &&
                listOf("base_sha", "head_sha").any { key ->
                    val expectedPin = GitHubInventoryQuery.commitSha(issuingData[key])
                    val observedPin = GitHubInventoryQuery.commitSha(observedData[key])
                    expectedPin != null && observedPin != null && expectedPin != observedPin
                }
            ) {
                return false
            }
            val expected = comparisonPageArguments(recipe.text("tool"), arguments, issuer?.text("repository"), issuedSize, issuingData)
            val observed = comparisonPageArguments(receipt.text("tool"), actual, issuer?.text("repository"), observedSize, observedData)
            return observed == expected ||
                observed["verify_live"] == JsonPrimitive(true) &&
                expected["verify_live"] != JsonPrimitive(true) &&
                observed == JsonObject(expected + ("verify_live" to JsonPrimitive(true)))
        }
        if (receipt["arguments"] == arguments || GitHubActionIdentity.matches(recipe.text("tool"), arguments, receipt)) return true
        if (actual["verify_live"] != JsonPrimitive(true) || arguments["verify_live"] == JsonPrimitive(true)) return false
        val live = JsonObject(arguments + ("verify_live" to JsonPrimitive(true)))
        return actual == live || GitHubActionIdentity.matches(recipe.text("tool"), live, receipt)
    }

    /** Receipts use their observed size; legacy native comparisons explicitly retain their fixed 100 rows. */
    internal fun comparisonPageArguments(tool: String, arguments: JsonObject, repository: String? = null, effectivePageSize: Int? = null, observedComparison: JsonObject? = null): JsonObject {
        if (tool.githubOperationFamily() != "github_context" || arguments["action"] != JsonPrimitive("changes") || "view_cursor" in arguments) return arguments
        val target = repository?.lowercase(java.util.Locale.ROOT)?.split('/')?.takeIf { it.size == 2 && it.all(String::isNotBlank) }
        val sameTarget = target != null &&
            ("owner" !in arguments && "repo" !in arguments || arguments.text("owner").lowercase(java.util.Locale.ROOT) == target[0] && arguments.text("repo").lowercase(java.util.Locale.ROOT) == target[1])
        val scope = if (sameTarget) mapOf("owner" to JsonPrimitive(requireNotNull(target)[0]), "repo" to JsonPrimitive(target[1])) else emptyMap()
        val base = GitHubInventoryQuery.commitSha(observedComparison?.get("base_sha"))
        val head = GitHubInventoryQuery.commitSha(observedComparison?.get("head_sha"))

        // Normalize only an omitted selector or an exact full-SHA alias. A mutable
        // branch name or conflicting pin remains part of its original identity.
        fun compatible(keys: List<String>, pin: JsonPrimitive?) = pin != null &&
            keys.all { key ->
                key !in arguments || GitHubInventoryQuery.commitSha(arguments[key]) == pin
            }
        val pinned = if (compatible(listOf("base_sha", "base"), base) && compatible(listOf("commit_sha", "ref", "branch"), head)) {
            (arguments - setOf("base", "ref", "branch")) + mapOf("base_sha" to requireNotNull(base), "commit_sha" to requireNotNull(head))
        } else {
            arguments
        }
        return JsonObject(
            pinned + scope + mapOf(
                "page" to (arguments["page"] ?: JsonPrimitive(1)),
                "per_page" to (effectivePageSize?.let(::JsonPrimitive) ?: arguments["per_page"] ?: JsonPrimitive(GitHubComparisonPage.DEFAULT_SIZE)),
                "include_patches" to (arguments["include_patches"] ?: JsonPrimitive(false)),
                "verify_live" to (arguments["verify_live"] ?: JsonPrimitive(false))
            )
        )
    }

    /** Retain the exact issued page chain even when cursor-only calls omit the root action. */
    fun paginationReceipts(receipts: Map<String, JsonObject>, root: (JsonObject) -> Boolean): Map<String, JsonObject> {
        val observations = receipts.filterValues { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
        val selected = observations.filterValues(root).toMutableMap()
        var frontier = selected.values.toList()
        while (frontier.isNotEmpty()) {
            val issued = frontier.flatMap { issuer -> issuedPages(issuer).map { issuer to it } }
            val next = observations.filter { (id, receipt) ->
                id !in selected && issued.any { (issuer, recipe) -> sameCall(receipt, recipe, issuer) }
            }
            selected.putAll(next)
            frontier = next.values.toList()
        }
        return selected
    }

    /** Follow only exact issued read recipes. Local fragments and remote pages are independent. */
    fun pendingPages(receipts: Map<String, JsonObject>): List<JsonObject> = if (receipts is GitHubReceiptSnapshot) receipts.pendingPages { calculatePendingPages(receipts) } else calculatePendingPages(receipts)

    private fun calculatePendingPages(receipts: Map<String, JsonObject>): List<JsonObject> {
        val observations = trusted(receipts)
        val retired = GitHubSelfTestFixtures.retiredReadPredicate(receipts)
        // Intermediate gap reads remain incomplete until the last missing page
        // arrives. Resolve their exact correction chain backwards from a later
        // success, preserving task/repository identity at every link. A failed
        // or unrelated final read cannot settle the preceding recipes.
        val resolved = mutableListOf<JsonObject>()
        for (receipt in observations.asReversed()) {
            val recovery = savedReadRecovery(receipt)
            if (receipt["success"] == JsonPrimitive(true) || recovery != null && resolved.any { sameCall(it, recovery, receipt) }) {
                resolved += receipt
            }
        }
        data class Page(val issuer: JsonObject, val recipe: JsonObject)
        val pages = observations.flatMap { issuer ->
            issuedPages(issuer).filter { recipe ->
                val local = (recipe["arguments"] as? JsonObject)?.containsKey("view_cursor") == true
                (local || !retired(issuer)) && resolved.none { sameCall(it, recipe, issuer) }
            }.map { Page(issuer, it) }
        }.distinctBy { listOf(it.issuer["binding"], it.issuer["repository"], it.issuer["source_head_sha"], it.recipe) }
        return pages.filter { weak ->
            val args = weak.recipe["arguments"] as? JsonObject ?: return@filter true
            pages.none { strong ->
                val bound = strong.recipe["arguments"] as? JsonObject ?: return@none false
                if (strong === weak ||
                    strong.recipe.filterKeys { it != "arguments" } != weak.recipe.filterKeys { it != "arguments" } ||
                    strong.issuer["binding"] != weak.issuer["binding"] ||
                    strong.issuer["repository"] != weak.issuer["repository"] ||
                    strong.issuer["source_head_sha"] != weak.issuer["source_head_sha"]
                ) {
                    return@none false
                }
                val upgrades = bound.keys - args.keys
                val strongerLive = bound["verify_live"] == JsonPrimitive(true) && args["verify_live"] != JsonPrimitive(true)
                val same = args.all { (key, value) -> if (key == "verify_live" && strongerLive) true else bound[key] == value }
                same &&
                    (upgrades.isNotEmpty() || strongerLive) &&
                    upgrades.all { key ->
                        when (key) {
                            "verify_live" -> bound[key] == JsonPrimitive(true)
                            "expected_head_sha", "commit_sha" -> bound[key] == weak.issuer["source_head_sha"]
                            "expected_blob_sha" -> bound[key] == weak.issuer["source_blob_sha"]
                            else -> false
                        }
                    }
            }
        }.map { it.recipe }
    }

    /** UI resume proof is re-derived from current, authorized receipts; it never retries the dead cursor. */
    fun sourceReadRecovery(tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>): JsonObject? {
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty() || receipts.values.any { GitHubExecutionLedger.receiptState(it) == GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME }) return null
        val next = continuation("", tools, receipts, localOnly = false) ?: return null
        if ("view_cursor" in next.arguments) return null
        val observations = trusted(receipts)
        val failed = observations.lastOrNull { receipt ->
            receipt.text("error_code") == "SAVED_VIEW_UNAVAILABLE" && savedReadRecovery(receipt)?.let { it.text("tool") == next.name && it["arguments"] == next.arguments } == true
        } ?: return null
        if (failed.text("call_id").isBlank() || failed.text("binding").isBlank()) return null
        val source = observations.lastOrNull { issuer ->
            issuer["success"] == JsonPrimitive(true) &&
                issuer["binding"] == failed["binding"] &&
                issuer["repository"] == failed["repository"] &&
                sameCall(
                    issuer,
                    buildJsonObject {
                        put("tool", next.name)
                        put("arguments", next.arguments)
                    },
                    failed
                ) &&
                issuedPages(issuer).any { sameCall(failed, it, issuer) }
        } ?: return null
        if (source.text("receipt_id").isBlank()) return null
        return buildJsonObject {
            put("schema", "github.saved-read-recovery.v1")
            put("available", true)
            put("read_only", true)
            put("source_bound", true)
            put("failed_call_id", failed.text("call_id"))
            put("tool_name", next.name)
            put("arguments", next.arguments)
            put("source_receipt_id", source.text("receipt_id"))
            put("binding", source.getValue("binding"))
            source["source_head_sha"]?.let { put("source_head_sha", it) }
        }
    }

    /** An argument repair is admissible only for an exact local cursor returned by this facade. */
    private fun savedReadRecovery(receipt: JsonObject): JsonObject? {
        if (receipt["success"] == JsonPrimitive(true)) return null
        if (receipt.text("error_code") == "GITHUB_PAGINATION_INCOMPLETE") return remotePageCorrection(receipt) ?: GitHubPaginationConformance.overlappingRunRefresh(receipt)
        val root = data(receipt) ?: return null
        val recovery = (root["correction_call"] ?: root["recovery_call"] ?: root["source_recovery_call"]) as? JsonObject ?: return null
        val args = recovery["arguments"] as? JsonObject ?: return null
        val name = recovery.text("tool")
        when (receipt.text("error_code")) {
            "SAVED_VIEW_UNAVAILABLE", "SAVED_VIEW_CURSOR_ALTERED", "SAVED_VIEW_WRONG_OPERATION" -> Unit
            "INVALID_ARGUMENTS" -> {
                val rejected = receipt["arguments"] as? JsonObject ?: return null
                val cursor = rejected["view_cursor"] as? JsonPrimitive ?: return null
                val execution = receipt["execution"] as? JsonObject
                val correctedCursor = args["view_cursor"] as? JsonPrimitive
                val nativeAltered = execution?.get("reason_code") == JsonPrimitive("SAVED_VIEW_CURSOR_ALTERED") &&
                    execution["saved_view_cursor_issued"] == JsonPrimitive(false) &&
                    execution["saved_view_expired"] == JsonPrimitive(false) &&
                    execution["saved_view_owner_operation"] == JsonPrimitive(receipt.text("tool").githubOperationFamily()) &&
                    correctedCursor?.isString == true &&
                    execution["saved_view_cursor_hash"] == JsonPrimitive(GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${cursor.content}")) &&
                    execution["saved_view_correction_cursor_hash"] == JsonPrimitive(GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${correctedCursor.content}")) &&
                    cursor.content.split(':').take(2) == correctedCursor.content.split(':').take(2)
                if (nativeAltered) {
                    if (receipt["dispatched"] != JsonPrimitive(false) ||
                        root["correction_call"] != recovery ||
                        name != receipt.text("tool") ||
                        args.keys != setOf("view_cursor")
                    ) {
                        return null
                    }
                } else if (receipt["dispatched"] != JsonPrimitive(false) ||
                    root.text("schema") != "github.arguments.v1" ||
                    root.text("operation") != receipt.text("tool").githubOperationFamily() ||
                    root["correction_call"] != recovery ||
                    name != receipt.text("tool") ||
                    !cursor.isString ||
                    cursor.content.isBlank() ||
                    args.keys != setOf("view_cursor") ||
                    args["view_cursor"] != cursor
                ) {
                    return null
                }
            }
            else -> return null
        }
        if (!dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, args) ||
            dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isBranchSelection(name, args) ||
            name.githubOperationFamily() == "repository_graph" &&
            args.text("action") in setOf("index", "note")
        ) {
            return null
        }
        return recovery
    }

    private fun recoverySource(recipe: JsonObject): Pair<String, JsonObject>? {
        val args = recipe["arguments"] as? JsonObject ?: return null
        val cursor = (args["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return recipe.text("tool") to if (args.keys == setOf("view_cursor") && cursor != null) {
            buildJsonObject { put("saved_view", cursor.substringBefore(':')) }
        } else {
            args
        }
    }

    internal fun issuedPages(receipt: JsonObject): List<JsonObject> {
        // Version-bound schema-directory traversal belongs to GitHubAuthorizedCatalog.
        // It must not consume repository pagination samples or appear as remote reads.
        if (receipt.text("tool") == GitHubAuthorizedCatalog.TOOL) return emptyList()
        if (receipt["success"] != JsonPrimitive(true)) return listOfNotNull(remotePageCorrection(receipt))
        val view = (receipt["view"] as? JsonObject) ?: (receipt["result"] as? JsonObject) ?: return emptyList()
        return buildList {
            // Complete original data satisfies display traversal, never remote pagination.
            if (receipt["retained_result_complete"] == JsonPrimitive(true) && receipt["result_sha256"] is JsonPrimitive && receipt["retained_remote_continuations"] is JsonArray) {
                (receipt["retained_remote_continuations"] as JsonArray).forEach { entry -> ((entry as? JsonObject)?.get("call") as? JsonObject)?.let(::add) }
            } else {
                (view["continuation_call"] as? JsonObject)?.let(::add)
                if (view["local_page_complete"] != JsonPrimitive(false)) {
                    (view["remote_continuations"] as? JsonArray).orEmpty().forEach { entry -> ((entry as? JsonObject)?.get("call") as? JsonObject)?.let(::add) }
                }
            }
        }
    }

    /** Incomplete coverage can issue one native read for an observed gap without granting another query. */
    private fun remotePageCorrection(receipt: JsonObject): JsonObject? {
        val name = receipt.text("tool")
        val family = name.githubOperationFamily()
        if (receipt["trusted"] != JsonPrimitive(true) ||
            receipt["success"] != JsonPrimitive(false) ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt["repository_role"] == JsonPrimitive("READ_SOURCE") ||
            family !in setOf("github_pr", "github_context", "github_ci") ||
            receipt.text("error_code") != "GITHUB_PAGINATION_INCOMPLETE"
        ) {
            return null
        }
        val original = receipt["arguments"] as? JsonObject ?: return null
        val body = data(receipt) ?: return null
        val progress = body["pagination_progress"] as? JsonObject ?: return null
        val gap = (progress["first_unobserved_page"] as? JsonPrimitive)?.takeIf { !it.isString && it.intOrNull in 1..1000 } ?: return null
        val repair = body["correction_call"] as? JsonObject
        if ("correction_call" in body &&
            repair?.text("tool") != name ||
            progress.text("schema") != "github.pagination-progress.v1" ||
            progress["complete"] != JsonPrimitive(false) ||
            progress["upstream_changed_during_traversal"] == JsonPrimitive(true) ||
            original.containsKey("view_cursor") ||
            gap == original["page"]
        ) {
            return null
        }
        val expected = when (family to original.text("action")) {
            "github_pr" to "list", "github_ci" to "workflows" -> JsonObject(original + ("page" to gap))
            "github_pr" to "context" -> GitHubPullFileInventory.recoveryArguments(original, body, gap)
            "github_context" to "changes" -> GitHubComparisonPage.gapArguments(original, body, gap)
            "github_context" to "commits" -> {
                // The facade resolves a mutable branch before issuing its gap
                // recipe. Resume that observed immutable history, preserving
                // the exact connection, repository, page size and other filters.
                val pinned = body["commit_sha"] ?: return null
                val normalized = GitHubInventoryQuery.commitSha(pinned) ?: return null
                if (listOf("commit_sha", "ref", "branch").mapNotNull { GitHubInventoryQuery.commitSha(original[it]) }.any { it != normalized }) return null
                JsonObject(original + mapOf("page" to gap, "ref" to pinned, "commit_sha" to pinned))
            }
            else -> null
        } ?: return null
        if (repair != null) return repair.takeIf { it["arguments"] == expected }
        // Only a directly observed native comparison can reconstruct an omitted
        // recipe. Mutable inventories and malformed supplied recipes never use
        // this path. Generation and repository evidence must match the receipt.
        if (family != "github_context" ||
            original.text("action") != "changes" ||
            receipt["shared_result"] == JsonPrimitive(true) ||
            receipt["source_observation_receipt_id"] != null ||
            receipt.text("binding").isBlank() ||
            !receipt.text("repository").equals("${body.text("owner")}/${body.text("repo")}", true) ||
            !GitHubComparisonCoverage.retainedGapPage(receipt)
        ) {
            return null
        }
        val generation = GitHubComparisonPage.generation(receipt["execution"] as? JsonObject) ?: return null
        if (progress["operation_id"] != JsonPrimitive(generation.identity)) return null
        return buildJsonObject {
            put("tool", name)
            put("arguments", expected)
        }
    }

    /**
     * A native, undispatched pagination rejection can offer a fresh page-one
     * observation. This restarts the query without crediting the old traversal.
     */
    internal fun remotePageRestart(receipt: JsonObject): JsonObject? {
        if (receipt["trusted"] != JsonPrimitive(true) ||
            receipt["success"] != JsonPrimitive(false) ||
            receipt["dispatched"] != JsonPrimitive(false) ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt["repository_role"] == JsonPrimitive("READ_SOURCE") ||
            receipt.text("error_code") != "GITHUB_PAGINATION_INCOMPLETE"
        ) {
            return null
        }
        val name = receipt.text("tool")
        val original = receipt["arguments"] as? JsonObject ?: return null
        val number = (original["page"] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull ?: return null
        if (number !in 2..1000 ||
            setOf("view_cursor", "index_cursor", "cursor", "next_cursor").any { it in original } ||
            !GitHubPaginationConformance.collection(name, original)
        ) {
            return null
        }
        val body = data(receipt) ?: return null
        if (body["complete"] != JsonPrimitive(false) || body.text("traversal_state") != "INCOMPLETE") return null
        val expected = JsonObject((original - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        val opaqueIssue = "after" in original
        if (opaqueIssue) {
            val token = (original["after"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 4096 }?.content ?: return null
            val execution = receipt["execution"] as? JsonObject ?: return null
            // A retained opaque cursor may expire between integration batches.
            // Only the facade's exact issued-cursor proof can discard that cursor;
            // neither provider prose nor an arbitrary failed query grants a restart.
            if (name.githubOperationFamily() != "github_issue" ||
                original["action"] != JsonPrimitive("list") ||
                receipt["shared_result"] == JsonPrimitive(true) ||
                receipt["source_observation_receipt_id"] != null ||
                receipt.text("call_id").isBlank() ||
                execution["schema"] != JsonPrimitive("github.pagination-restart.v2") ||
                execution["call_id"] != receipt["call_id"] ||
                execution["tool"] != JsonPrimitive(name) ||
                execution["reason"] != JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED") ||
                execution["dispatched"] != JsonPrimitive(false) ||
                execution["source_arguments"] != original ||
                execution["restart_arguments"] != expected ||
                execution["issued_cursor_sha256"] != JsonPrimitive(GitHubRepositoryStateStore.digest(token)) ||
                body["reason"] != JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED") ||
                body["has_more"] != JsonPrimitive(false)
            ) {
                return null
            }
        }
        val checkpoint = body.text("schema") == "github.pagination-recovery.v1" &&
            body.text("reason").startsWith("PAGINATION_CHECKPOINT_") &&
            body["has_more"] == JsonPrimitive(false)
        val lastPage = (body["last_remote_page"] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
        val terminal = body["pagination_complete"] == JsonPrimitive(false) && lastPage != null && lastPage in 1 until number
        if (!checkpoint && !terminal && !opaqueIssue) return null
        val repair = body["correction_call"] as? JsonObject ?: return null
        return repair.takeIf {
            it.text("tool") == name &&
                it["arguments"] == expected &&
                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, expected) &&
                !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isBranchSelection(name, expected)
        }
    }

    /** A local rejection is still unresolved until its exact fresh read succeeds. */
    private fun pendingPageRestarts(observations: List<JsonObject>): List<JsonObject> = observations.flatMapIndexed { index, issuer ->
        val recipe = remotePageRestart(issuer) ?: return@flatMapIndexed emptyList()
        val recovered = observations.drop(index + 1).any { it["success"] == JsonPrimitive(true) && sameCall(it, recipe, issuer) }
        if (recovered) emptyList() else listOf(issuer to recipe)
    }.distinctBy { (issuer, recipe) -> listOf(issuer["binding"], issuer["repository"], issuer["source_head_sha"], recipe) }.map { it.second }

    // Planning checks the same snapshot for local pages, workflow dependencies,
    // breadth and admission. Cache observations only, never an authorization or
    // a decision to dispatch. A new receipt always creates a fresh projection.
    private fun remoteSamples(receipts: Map<String, JsonObject>): List<JsonObject> =
        if (receipts is GitHubReceiptSnapshot) {
            receipts.remoteSamples { calculateRemoteSamples(receipts.trusted) }
        } else {
            calculateRemoteSamples(trusted(receipts))
        }

    private fun calculateRemoteSamples(observations: List<JsonObject>): List<JsonObject> {
        val issued = observations.flatMap { issuer -> issuedPages(issuer).map { issuer to it } }.groupBy { it.second.text("tool") }
        return observations.filter { receipt ->
            val args = receipt["arguments"] as? JsonObject ?: return@filter false
            receipt.text("tool") != GitHubAuthorizedCatalog.TOOL &&
                GitHubReadFrontier.samplesPage(receipt) &&
                "view_cursor" !in args &&
                !(receipt.text("tool").githubOperationFamily() == "github_ci" && args.text("action") == "definitions" && "index_cursor" in args) &&
                ((args["page"] as? JsonPrimitive)?.longOrNull?.let { it > 1 } == true || issued[receipt.text("tool")].orEmpty().any { (issuer, recipe) -> sameCall(receipt, recipe, issuer) })
        }
    }

    /** Spend the next bounded page on an observed dependency or selected revision before broad history. */
    private fun pagePriority(recipe: JsonObject, observations: List<JsonObject>): Int {
        val arguments = recipe["arguments"] as? JsonObject ?: return 4
        if ("view_cursor" in arguments) return 0
        val tool = recipe.text("tool").githubOperationFamily()
        val action = arguments.text("action")
        val head = observations.asReversed().firstNotNullOfOrNull { receipt ->
            if (receipt["success"] == JsonPrimitive(true) && receipt.text("tool").githubOperationFamily() == "github_context" && (receipt["arguments"] as? JsonObject)?.text("action") == "status") data(receipt)?.get("commit_sha") else null
        }
        if (tool == "github_ci" && action == "definitions") return 1
        if (tool == "github_issue" &&
            action == "list" &&
            observations.none { receipt ->
                receipt["success"] == JsonPrimitive(true) &&
                    receipt.text("tool").githubOperationFamily() == tool &&
                    data(receipt)?.let { root ->
                        listOf("issues", "items").any { key -> (root[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { "pull_request" !in it } }
                    } == true
            }
        ) {
            return 1
        }
        if (head != null && arguments["commit_sha"] == head && (tool == "github_ci" && action == "runs" || tool == "github_context" && action == "commits")) return 2
        if (tool == "github_release" && action in setOf("list", "tags")) return 3
        return 4
    }

    /** Prioritize local fragments and correctable page gaps while their observations are still live. */
    private fun continuation(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, localOnly: Boolean, workflowDependencyOnly: Boolean = false): ProviderEvent.ToolCall? =
        continuationCandidates(task, tools, receipts, localOnly, workflowDependencyOnly).firstOrNull()

    /** Preserve all eligible independent recipes for scheduling, without increasing the dispatch budget. */
    private fun continuationCandidates(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, localOnly: Boolean, workflowDependencyOnly: Boolean = false, remainingCalls: Int? = null): Sequence<ProviderEvent.ToolCall> = sequence {
        val observations = trusted(receipts)
        val branch = GitHubRepresentativeScope.branchSample(task, observations)
        fun same(receipt: JsonObject, recipe: JsonObject) = sameCall(receipt, recipe)
        fun permitted(recipe: JsonObject): Boolean {
            val args = recipe["arguments"] as? JsonObject ?: return false
            val name = recipe.text("tool")
            val graphWrite = name.githubOperationFamily() == "repository_graph" && args.text("action") in setOf("index", "note")
            return !graphWrite &&
                branch?.accepts(name, args) != false &&
                !GitHubTransportRecovery.exhaustedRead(observations, name, args) &&
                tools.any { it.modelVisible && it.name == name && GitHubSelfTestReads.valid(it, args) } &&
                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, args) &&
                !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isBranchSelection(name, args)
        }
        val exhaustive = GitHubChecklistScope.exhaustive(task)
        val bounded = GitHubChecklistScope.boundedConformance(task)
        // Legacy smoke tests share one sample allowance. A bounded suite
        // instead owes independently issued reads for each operation. In
        // particular, branch and run samples cannot consume the opportunity
        // to inspect commit files, issue history or the next log fragment.
        val sampled = if (exhaustive || bounded && localOnly) emptyList() else remoteSamples(receipts)
        val byOperation = if (bounded) {
            sampled.groupingBy { row ->
                row.text("tool").githubOperationFamily() to (row["arguments"] as JsonObject).text("action")
            }.eachCount()
        } else {
            emptyMap()
        }
        // A rejected call can contain extra selectors and therefore differ from
        // the original cursor-only recipe. Recover from the trusted rejection,
        // not equality with that malformed request. No arguments are inferred.
        val lastAttempts = mutableMapOf<Pair<String, JsonObject>, Int>()
        observations.forEachIndexed { index, receipt -> recoverySource(receipt)?.let { lastAttempts[it] = index } }
        val considered = mutableSetOf<Pair<String, JsonObject>>()
        val inventoryPages = if (GitHubChecklistScope.namesInventory(task)) remainingCalls else minOf(remainingCalls ?: Int.MAX_VALUE, UNREQUESTED_INVENTORY_PAGES)
        val unfinishable by lazy(LazyThreadSafetyMode.NONE) { unfinishableInventories(receipts, inventoryPages) }
        for ((index, failed) in observations.withIndex()) {
            if (workflowDependencyOnly) continue
            val recovery = savedReadRecovery(failed) ?: remotePageRestart(failed) ?: GitHubPaginationConformance.freshFirstPage(task, failed, observations) ?: continue
            val remoteGap = failed.text("error_code") == "GITHUB_PAGINATION_INCOMPLETE"
            if (remoteGap && !exhaustive && !bounded && sampled.size >= 2) continue
            val source = recoverySource(recovery) ?: continue
            if (!considered.add(source)) continue
            val args = recovery["arguments"] as JsonObject
            if (localOnly && !remoteGap && "view_cursor" !in args || !permitted(recovery) || same(failed, recovery)) continue
            // The durable receipts spend one correction per saved view or exact
            // recovery recipe. A later offset or process restart cannot reset it.
            if ((lastAttempts[source] ?: -1) > index) continue
            yield(call(recovery.text("tool"), args))
        }
        val reissued = GitHubPaginationConformance.reissued(task, observations)
        for (page in (reissued + pendingPages(receipts)).distinct().sortedBy { pagePriority(it, observations) }) {
            val args = page["arguments"] as? JsonObject ?: continue
            if (localOnly && "view_cursor" !in args || !permitted(page)) continue
            val again = page in reissued
            if (!again && observations.any { same(it, page) }) continue
            val workflowDependency = observations.any { issuer ->
                page in issuedPages(issuer) && GitHubSelfTestWorkflowJobs.dependencyPage(page, tools, observations, issuer)
            }
            if (workflowDependencyOnly && !workflowDependency) continue
            // This independently bounded selected-SHA acquisition finds an
            // executed job, without expanding unrelated inventory or the budget.
            if (workflowDependency) {
                yield(call(page.text("tool"), args))
                continue
            }
            // Required local fragments and issue dependencies are never stopped by
            // an unrelated inventory's sampling allowance.
            val issueDependency = page.text("tool").githubOperationFamily() == "github_issue" &&
                args.text("action") == "list" &&
                observations.none { receipt ->
                    receipt.text("tool").githubOperationFamily() == "github_issue" &&
                        receipt["success"] == JsonPrimitive(true) &&
                        data(receipt)?.let { root ->
                            listOf("issues", "items").any { field ->
                                (root[field] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { "pull_request" !in it }
                            }
                        } == true
                }
            val definitionPage = page.text("tool").githubOperationFamily() == "github_ci" && args.text("action") == "definitions" && "index_cursor" in args
            val definitionPagesRead = observations.count {
                it.text("tool") == page.text("tool") &&
                    (it["arguments"] as? JsonObject)?.let { prior ->
                        prior.text("action") == "definitions" && "index_cursor" in prior && prior["commit_sha"] == args["commit_sha"]
                    } == true
            }
            // A tool test needs one following page. More pages of the same list prove nothing new.
            if (bounded && GitHubBoundedObservation.windowAdvanced(page, observations)) continue
            // Source definitions are a small, independently bounded inventory. A
            // sampled run-history page must not strand an issued definition page.
            if (definitionPage && (exhaustive || definitionPagesRead < 31)) {
                yield(call(page.text("tool"), args))
                continue
            }
            val required = "view_cursor" in args || issueDependency
            // Missing resource dependencies must not trigger unbounded remote inventory traversal.
            // Preserve local view fragments, but cap sampled remote pages for ordinary tests.
            if (bounded && "view_cursor" !in args && GitHubPaginationConformance.collection(page.text("tool"), args)) {
                if (GitHubPaginationConformance.replacementPullPage(page, observations) != null) continue
                val attempts = GitHubPaginationConformance.attempts(page, observations)
                if (issueDependency && attempts >= 8 || !issueDependency && !again && (attempts >= 1 || GitHubPaginationConformance.advanced(page, observations))) continue
            } else if (!exhaustive && "view_cursor" !in args) {
                val spent = if (bounded) {
                    byOperation[page.text("tool").githubOperationFamily() to args.text("action")] ?: 0
                } else {
                    sampled.size
                }
                if (spent >= 8 || !required && spent >= 2) continue
            } else if (exhaustive && !required && inventoryPages != null && inventoryIdentity(page.text("tool"), args) in unfinishable) {
                // The sample already proves pagination. Keep the exact recipe pending and
                // report the gap instead of spending every remaining call on one history.
                continue
            }
            // Every exact issued, authorized read is eligible, including tags,
            // issue history/comments and log-offset pages, under the task cap.
            yield(call(page.text("tool"), args))
        }
    }

    private fun inventoryIdentity(tool: String, arguments: JsonObject): Triple<String, String, JsonObject> =
        GitHubInventoryQuery.arguments(tool, arguments).let { query -> Triple(tool, arguments.text("action"), JsonObject(query.filterKeys { it !in setOf("action", "owner", "repo") })) }

    /** Collections already sampled across [INVENTORY_SAMPLE_PAGES] whose remaining pages exceed [pages]. */
    private fun unfinishableInventories(receipts: Map<String, JsonObject>, pages: Int?): Set<Triple<String, String, JsonObject>> =
        if (pages == null) {
            emptySet()
        } else {
            inventoryCoverage(receipts, pages).filterIsInstance<JsonObject>()
                .filter { it["fits_remaining_call_budget"] == JsonPrimitive(false) && ((it["page_count"] as? JsonPrimitive)?.longOrNull ?: 0) >= INVENTORY_SAMPLE_PAGES }
                .mapTo(mutableSetOf()) { Triple(it.text("tool"), it.text("operation"), it["filters"] as? JsonObject ?: JsonObject(emptyMap())) }
        }

    /** Request a schema slot only. A stale receipt or an alias is never a source of executable authority. */
    fun focusRead(
        task: String,
        authorized: List<AgentToolDefinition>,
        current: List<AgentToolDefinition>,
        receipts: Map<String, JsonObject>,
        remaining: Int?,
        reserve: Int,
        nowMillis: Long
    ): ProviderEvent.ToolCall? {
        if (!GitHubChecklistScope.readOnly(task) ||
            !GitHubChecklistBudget.acquisitionAllowed(receipts, remaining, reserve) ||
            GitHubIntegrationRunContext.invalidated(receipts, task) ||
            GitHubAuthorizedCatalog.snapshot(receipts, authorized)["complete"] != JsonPrimitive(true)
        ) {
            return null
        }
        val contracts = authorized.groupBy { it.name }
        val eligible = current.groupBy { it.name }.mapNotNull { (name, candidates) ->
            candidates.singleOrNull()?.takeIf { it.modelVisible && contracts[name]?.singleOrNull() == it }
        }
        // Fit the action that the round scheduler selects when every contract is available.
        // Ranking this preview separately lets pagination and breadth replace each other's
        // schema on every round, so neither operation ever dispatches.
        val plan = schedule(
            task,
            eligible,
            eligible,
            receipts,
            remaining,
            verificationReserve = reserve,
            nowMillis = nowMillis
        )
        // The map sample opens nine more checks, and only its own schema lets it run. Pinning the next
        // read instead drops that schema again, and the plan then asks for it before every other read.
        // Any other step that needs a schema or approval keeps its place without hiding the reads.
        val read = plan.next?.takeIf(GitHubChecklistSchedule::mapSample) ?: plan.read ?: return null
        // A contract with one operation has no action selector.
        val action = read.arguments.text("action")
        val tool = eligible.singleOrNull { it.name == read.name } ?: return null
        val projected = GitHubActionSchema.project(tool, action) ?: return null
        return read.takeIf { ToolArgumentValidator.errors(it.arguments, projected.inputSchema).isEmpty() }
    }

    /** Unknown graph writes cannot prevent unrelated reads or authorize fixture cleanup. */
    fun nextIndependentRead(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, remainingToolCalls: Int? = null, verificationReserve: Int = 0, readyAtMillis: Long? = null): ProviderEvent.ToolCall? {
        if (!integration(task)) return null
        val nativeTools = tools.filter { it.name.githubOperationFamily() != "repository_graph" }
        return nextCall(task, nativeTools, receipts, remainingToolCalls, independentReadsOnly = true, verificationReserve = verificationReserve, readyAtMillis = readyAtMillis)
    }

    fun schedule(task: String, authorized: List<AgentToolDefinition>, advertised: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, remainingToolCalls: Int? = null, fixturePreflight: JsonObject? = null, verificationReserve: Int = 0, nowMillis: Long = System.currentTimeMillis()): GitHubChecklistSchedule.Plan {
        val tools = authorized.ifEmpty { advertised }
        val revision = GitHubIntegrationRunContext.snapshot(receipts, task)
        val acquisitionAllowed = revision["state"] != JsonPrimitive("INVALIDATED") && GitHubChecklistBudget.acquisitionAllowed(receipts, remainingToolCalls, verificationReserve)
        val planned = nextCall(task, advertised, receipts, remainingToolCalls, fixturePreflight, verificationReserve = verificationReserve)
        val authorizedNext = if (tools == advertised) planned else nextCall(task, tools, receipts, remainingToolCalls, fixturePreflight, verificationReserve = verificationReserve)
        val hasLiveContext = acquisitionAllowed && revision["context"] is JsonObject
        // The ordinary planner retains a cooling-down retry. Offer a ready
        // independent read as well, without widening authority or reserves.
        val independent = if (
            hasLiveContext &&
            listOfNotNull(planned, authorizedNext).any {
                (GitHubTransportRecovery.retryNotBefore(receipts.values, it) ?: 0L) > nowMillis
            }
        ) {
            nextIndependentRead(task, tools, receipts, remainingToolCalls, verificationReserve, readyAtMillis = nowMillis)
        } else {
            null
        }
        val representative = GitHubRepresentativeScope.operations(task) != null
        val inventories = if (hasLiveContext && integration(task)) {
            val scoped = GitHubSelfTestPrerequisites.selected(trusted(receipts))?.receipts.orEmpty()
            val history = inspectionHistory(task, scoped)
            capabilities.filter { it.automatic && (representative || it.action in setOf("branches", "list", "tags", "runs")) }
                .mapNotNull { initialRead(it, tools, history, task) }
                .filter { dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(it.name, it.arguments) }
        } else {
            emptyList()
        }
        val candidates = listOfNotNull(authorizedNext, independent) + inventories +
            (if (hasLiveContext) GitHubSelfTestReads.available(tools, trusted(receipts), task) else emptyList()) +
            (
                if (hasLiveContext && (GitHubChecklistScope.exhaustive(task) || GitHubChecklistScope.boundedConformance(task))) {
                    // Local saved-page delivery retains its existing precedence through
                    // planned. The additional queue exposes independent remote reads,
                    // each already checked against the same per-query sampling rules.
                    continuationCandidates(task, tools, receipts, localOnly = false, remainingCalls = GitHubChecklistBudget.remaining(receipts, remainingToolCalls))
                        .filter { "view_cursor" !in it.arguments }
                        .distinctBy { it.name to it.arguments }
                        .take(32).toList()
                } else {
                    emptyList()
                }
                )
        val selectingPull = revision["context"] !is JsonObject && GitHubReviewComparison.latestPullRequested(task)
        val scopedCandidates = candidates.filter {
            // A sample can exclude PR capability tests while still requesting
            // the same read-only PR prerequisite to establish its test source.
            GitHubRepresentativeScope.includes(task, it.name.githubOperationFamily(), it.arguments.text("action")) ||
                selectingPull &&
                it == authorizedNext &&
                it.name.githubOperationFamily() == "github_pr"
        }
        val plan = GitHubChecklistSchedule.select(
            tools,
            advertised,
            receipts,
            scopedCandidates,
            planned,
            if (acquisitionAllowed) GitHubAuthorizedCatalog.next(advertised, receipts, tools) else null,
            acquisitionAllowed,
            nowMillis = nowMillis,
            acquisitionCalls = GitHubChecklistBudget.acquisitionCapacity(receipts, remainingToolCalls, verificationReserve, requested = Int.MAX_VALUE),
            preferBreadth = representative || GitHubChecklistScope.readOnly(task),
            // focusRead() admits one exact verified contract per round on this route.
            locallyBound = GitHubChecklistScope.readOnly(task) && GitHubAuthorizedCatalog.snapshot(receipts, tools)["complete"] == JsonPrimitive(true)
        )
        val selectedBudget = buildJsonObject {
            val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls)
            put("remaining_calls_known", remaining != null)
            remaining?.let { put("remaining_calls", it) }
            put("verification_reserve", verificationReserve.coerceAtLeast(0))
            put("cleanup_reserve", GitHubChecklistBudget.cleanupReserve(receipts))
        }
        return plan.copy(snapshot = JsonObject(plan.snapshot + ("selection_budget" to selectedBudget)))
    }

    fun nextCall(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, remainingToolCalls: Int? = null, fixturePreflight: JsonObject? = null, independentReadsOnly: Boolean = false, verificationReserve: Int = 0, readyAtMillis: Long? = null): ProviderEvent.ToolCall? {
        if (!integration(task) || tools.isEmpty()) return null
        val observations = inspectionHistory(task, trusted(receipts))
        val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls)
        if (remaining == 0) return null
        if (GitHubIntegrationRunContext.invalidated(receipts, task)) {
            // The old revision cannot acquire more coverage. Its cleanup obligations survive invalidation.
            return GitHubSelfTestFixtures.next(task, tools, receipts, allowCreate = false, cleanupOnly = true, abortIncomplete = true)
                ?.takeIf { candidate ->
                    tools.any { it.modelVisible && it.name == candidate.name && GitHubSelfTestReads.valid(it, candidate.arguments) } &&
                        (!independentReadsOnly || dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(candidate.name, candidate.arguments))
                }
        }
        if (GitHubIntegrationRunContext.snapshot(receipts, task)["context"] !is JsonObject) {
            // Bind the requested PR before the first live status freezes the
            // suite. A missing schema or ambiguous inventory cannot select main.
            val source = if (GitHubReviewComparison.latestPullRequested(task)) {
                val plan = GitHubReviewComparison.plan(task, tools, receipts, acquireSource = false, bindSourceOnly = true) ?: return null
                plan.checkpoint["task_source_binding"] as? JsonObject ?: return plan.nextCall?.takeIf { candidate ->
                    tools.any { it.modelVisible && it.name == candidate.name && GitHubSelfTestReads.valid(it, candidate.arguments) } &&
                        dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(candidate.name, candidate.arguments) &&
                        !GitHubTransportRecovery.exhaustedRead(observations, candidate.name, candidate.arguments) &&
                        (readyAtMillis == null || (GitHubTransportRecovery.retryNotBefore(observations, candidate) ?: 0L) <= readyAtMillis)
                }
            } else {
                null
            }
            for (tool in githubFamilyTools(tools, "github_context")) {
                if (source != null && source.text("tool_connection") != tool.name.substringAfter("__", "")) continue
                val arguments = buildJsonObject {
                    put("action", "status")
                    if (source != null) {
                        put("ref", source.text("branch").ifBlank { source.text("head_sha") })
                        put("commit_sha", source.text("head_sha"))
                    }
                    if ((tool.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") == true) put("verify_live", true)
                }
                if (tool.modelVisible && GitHubSelfTestReads.valid(tool, arguments) && observations.none { it.text("tool") == tool.name && it["arguments"] == arguments }) {
                    return call(tool.name, arguments)
                }
            }
            return null
        }
        if (independentReadsOnly && remaining != null && remaining <= GitHubChecklistBudget.cleanupReserve(receipts)) return null
        // Filter while selecting, so a deferred mutation or subscription cannot
        // hide later inventory reads, dependency recipes or saved continuations.
        fun eligible(call: ProviderEvent.ToolCall) = GitHubRepresentativeScope.includes(task, call.name.githubOperationFamily(), call.arguments.text("action")) &&
            tools.any { it.modelVisible && it.name == call.name && GitHubSelfTestReads.valid(it, call.arguments) } &&
            !GitHubTransportRecovery.exhaustedRead(observations, call.name, call.arguments) &&
            (readyAtMillis == null || (GitHubTransportRecovery.retryNotBefore(observations, call) ?: 0L) <= readyAtMillis) &&
            (!independentReadsOnly || dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments))
        // Preserve cleanup allowance, but qualify required live reads while their
        // owned resource still exists. A verified deletion retires those reads.
        val acquisitionAllowed = GitHubChecklistBudget.acquisitionAllowed(receipts, remainingToolCalls, verificationReserve)
        val cleanup = GitHubSelfTestFixtures.next(task, tools, receipts, allowCreate = false, cleanupOnly = true, abortIncomplete = !acquisitionAllowed)
            ?.takeIf(::eligible)
        if (!acquisitionAllowed && cleanup != null) return cleanup
        // A deletion may already have happened. Reconcile its exact retained
        // intent before attempting reads whose resource may no longer exist.
        if (cleanup?.callId?.startsWith("fixture-preflight-") == true ||
            cleanup?.arguments?.get("action") == JsonPrimitive("recovery") &&
            cleanup.arguments["fixture_plan"] == JsonPrimitive(GitHubOwnedFixtures.PLAN)
        ) {
            return cleanup
        }
        if (acquisitionAllowed) GitHubTransportRecovery.nextRead(tools, observations, readyAtMillis)?.takeIf(::eligible)?.let { return it }
        val retiredRead = GitHubSelfTestFixtures.retiredReadPredicate(receipts)
        if (GitHubIntegrationAcceptance.requiresBuildBinding(task) && GitHubIntegrationAcceptance.binding(observations)["verified"] != JsonPrimitive(true)) {
            val runtime = GitHubRuntimeIdentity.current()
            for (tool in githubFamilyTools(tools, "github_context")) {
                val live = (tool.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") == true
                val args = buildJsonObject {
                    put("action", "status")
                    if (live) put("verify_live", true)
                }
                val candidate = call(tool.name, args)
                val attempted = observations.any { receipt ->
                    val prior = receipt["arguments"] as? JsonObject
                    receipt.text("tool") == tool.name &&
                        prior?.text("action") == "status" &&
                        (!live || prior["verify_live"] == JsonPrimitive(true)) &&
                        receipt["runtime_identity"] == runtime
                }
                if (!attempted && eligible(candidate)) return candidate
            }
        }
        // A cached observation is useful evidence but cannot qualify transport.
        // Retry that exact authorized read once with explicit cache bypass. The
        // retained argument prevents loops after process restart or another hit.
        // An exact live read qualifies an already acquired observation, so it
        // may spend the verification reserve, but never a fixture's cleanup reserve.
        val liveVerificationAllowed = remaining == null || remaining > GitHubChecklistBudget.cleanupReserve(receipts)
        val liveRead = observations.asReversed().takeIf { liveVerificationAllowed }?.firstNotNullOfOrNull { receipt ->
            if (receipt["success"] != JsonPrimitive(true) || GitHubEvidenceOrigin.of(receipt) == "LIVE" || retiredRead(receipt)) return@firstNotNullOfOrNull null
            val args = receipt["arguments"] as? JsonObject ?: return@firstNotNullOfOrNull null
            if (!requiresLiveTransport(Capability(receipt.text("tool").githubOperationFamily(), args.text("action"), ""))) return@firstNotNullOfOrNull null
            if (definitionTransportVerified(receipt, args, observations)) return@firstNotNullOfOrNull null
            if ("view_cursor" in args || args["verify_live"] == JsonPrimitive(true) || !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(receipt.text("tool"), args)) return@firstNotNullOfOrNull null
            val refreshed = JsonObject(args + ("verify_live" to JsonPrimitive(true)))
            if (observations.any { it.text("tool") == receipt.text("tool") && (it["arguments"] == refreshed || GitHubActionIdentity.matches(receipt.text("tool"), refreshed, it)) }) return@firstNotNullOfOrNull null
            val tool = tools.firstOrNull { it.name == receipt.text("tool") && it.modelVisible } ?: return@firstNotNullOfOrNull null
            if ((tool.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") != true || !GitHubSelfTestReads.valid(tool, refreshed)) return@firstNotNullOfOrNull null
            call(tool.name, refreshed)
        }
        if (liveRead != null && eligible(liveRead)) return liveRead
        if (cleanup != null) return cleanup
        if (acquisitionAllowed) continuationCandidates(task, tools, receipts, localOnly = true).firstOrNull(::eligible)?.let { return it }
        val watch = tools.firstOrNull { it.modelVisible && it.name.githubOperationFamily() == "github_watch_checks" }
        val selectedHead = GitHubSelfTestPrerequisites.selected(observations)?.let(GitHubSelfTestWorkflowJobs::target)
        // One verified live look answers this check. Each extra pending run only adds a wait.
        val watchVerified = watch != null && observations.any { it.text("tool") == watch.name && GitHubEvidenceOrigin.of(it) == "LIVE" && GitHubBoundedCheckWait.hasObservation(data(it)) }
        if (acquisitionAllowed && watch != null && selectedHead != null && !watchVerified) {
            for (run in GitHubObservedWorkflowRuns.current(observations, selectedHead)) {
                if (run.text("status") !in setOf("queued", "in_progress", "waiting", "pending", "requested")) continue
                val id = run["id"] ?: continue
                val args = buildJsonObject {
                    put("run_id", id)
                    put("commit_sha", selectedHead)
                    put("wait_timeout_seconds", GitHubBoundedCheckWait.CHECKLIST_SECONDS)
                }
                if (GitHubSelfTestReads.valid(watch, args) && observations.none { it.text("tool") == watch.name && (it["arguments"] as? JsonObject)?.get("run_id") == id }) {
                    call(watch.name, args).takeIf(::eligible)?.let { return it }
                }
            }
        }
        for (capability in capabilities.filter { it.automatic }) {
            if (!acquisitionAllowed && (capability.action != "checks" || !liveVerificationAllowed)) continue
            if (observations.any { matches(it, capability) }) continue
            initialRead(capability, tools, observations, task)?.takeIf(::eligible)?.let { return it }
        }
        if (!acquisitionAllowed) return null
        val read = GitHubSelfTestReads.available(tools, observations, task).firstOrNull(::eligible)
        // Acquire resource IDs before optional source/metadata samples. Once
        // dependencies are observed, finish an admissible fixture while its
        // cleanup allowance still fits instead of spending it on more samples.
        if (read != null && GitHubSelfTestReads.isDependency(read)) return read
        if (read != null && GitHubChecklistScope.exhaustive(task) && remaining != null) {
            val cannotFinish = inventoryCoverage(receipts, remaining).any { (it as? JsonObject)?.get("fits_remaining_call_budget") == JsonPrimitive(false) }
            if (cannotFinish) return read
        }
        continuationCandidates(task, tools, receipts, localOnly = false, workflowDependencyOnly = true).firstOrNull(::eligible)?.let { return it }
        // Complete the requested read phase before creating more resources. Existing
        // owned cleanup is selected above and retains its independent reserve.
        if (GitHubChecklistScope.exhaustive(task) || GitHubChecklistScope.boundedConformance(task)) {
            // A conformance run owes one actual advancing sample for each issued
            // collection protocol. Finish that bounded queue before rotating to
            // optional metadata or acquiring another unrelated action schema.
            // continuation() retains the exact recipe and durable per-chain cap.
            continuationCandidates(task, tools, receipts, localOnly = false, remainingCalls = remaining).firstOrNull(::eligible)?.let { return it }
        }
        // A fixture is bounded and must leave capacity for its verification and
        // cleanup; optional inventory sampling runs only after this decision.
        val fixtureAllowed = !independentReadsOnly &&
            (remaining == null || remaining >= GitHubSelfTestFixtures.minimumCalls(tools) + verificationReserve) &&
            GitHubIntegrationPreflight.fixtureCreationApproved(task, receipts, tools, fixturePreflight)
        GitHubSelfTestFixtures.next(task, tools, receipts, allowCreate = fixtureAllowed)?.takeIf(::eligible)?.let { return it }
        if (read != null) return read
        return continuationCandidates(task, tools, receipts, localOnly = false, remainingCalls = remaining).firstOrNull(::eligible)
    }

    private fun call(tool: String, args: JsonObject) = ProviderEvent.ToolCall("checklist-" + GitHubEvidenceBook.digest("$tool:$args").take(24), tool, args)

    private fun inspectionHistory(task: String, observations: List<JsonObject>): List<JsonObject> {
        val branch = GitHubRepresentativeScope.branchSample(task, observations) ?: return observations
        return observations.filter(branch::accepts)
    }

    /** Planning and dispatch use the same schema-valid initial inventory recipe. */
    private fun initialRead(capability: Capability, tools: List<AgentToolDefinition>, observations: List<JsonObject>, task: String): ProviderEvent.ToolCall? {
        if (!capability.automatic || observations.any { matches(it, capability) }) return null
        if (capability.tool == "repository_graph" && GitHubSelfTestGraph.sourceSharingBlocked(observations)) return null
        val head = observations.asReversed().firstNotNullOfOrNull { receipt ->
            if (!matches(receipt, capabilities.first()) || receipt["success"] != JsonPrimitive(true)) null else data(receipt)?.get("commit_sha")
        }
        if (head == null && (capability.tool != "github_context" || capability.action != "status")) return null
        val exhaustive = GitHubChecklistScope.exhaustive(task)
        val revisionRead = capability.action == "checks" || capability.action == "runs" && !exhaustive
        var candidates = tools
        val revision = if (revisionRead) {
            // A batch can otherwise schedule workspace checks before PR discovery finishes.
            val hasPrListTool = tools.any {
                it.modelVisible &&
                    it.name.githubOperationFamily() == "github_pr" &&
                    GitHubSelfTestReads.valid(it, buildJsonObject { put("action", "list") })
            }
            val hasPrListObservation = observations.any {
                it.text("tool").githubOperationFamily() == "github_pr" && (it["arguments"] as? JsonObject)?.text("action") == "list"
            }
            val includesPull = GitHubRepresentativeScope.includesPull(task)
            if (GitHubInspectionPlan.awaitingPull(includesPull, hasPrListTool, hasPrListObservation)) return null
            val scope = GitHubSelfTestPrerequisites.selected(observations) ?: return null
            if (includesPull) {
                GitHubSelfTestWorkflowJobs.target(scope) ?: return null
            } else {
                val branch = GitHubRepresentativeScope.BranchSample(scope)
                candidates = tools.filter { branch.acceptsConnection(it.name) }
                scope.head
            }
        } else {
            head
        }
        for (tool in githubFamilyTools(candidates, capability.tool)) {
            val arguments = buildJsonObject {
                put("action", capability.action)
                if ((requiresLiveTransport(capability) || capability.action == "status") && (tool.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") == true) put("verify_live", true)
                if (capability.action in setOf("branches", "workflows", "list", "commits", "runs") || capability.action in setOf("tags", "checks") && (tool.inputSchema["properties"] as? JsonObject)?.containsKey("per_page") == true) {
                    put(
                        "per_page",
                        if (GitHubChecklistScope.boundedConformance(task)) {
                            10
                        } else if (capability.action == "workflows" || GitHubChecklistScope.exhaustive(task)) {
                            100
                        } else {
                            30
                        }
                    )
                }
                if ((revisionRead || capability.action == "commits") && revision != null) put("commit_sha", revision)
                if (capability.action == "list" && capability.tool in setOf("github_pr", "github_issue")) put("state", "all")
            }
            if (tool.modelVisible && GitHubSelfTestReads.valid(tool, arguments)) return call(tool.name, arguments)
        }
        return null
    }

    /** Immutable definition pages share one transport capability. Qualifying it
     * once does not require replaying every cached page of the same pinned tree.
     * Mutable inventories and fixture existence reads retain their exact checks.
     */
    private fun definitionTransportVerified(receipt: JsonObject, args: JsonObject, observations: List<JsonObject>): Boolean {
        if (receipt.text("tool").githubOperationFamily() != "github_ci" ||
            args.text("action") != "definitions" ||
            !args.text("commit_sha").matches(Regex("[a-fA-F0-9]{40}")) ||
            receipt.text("binding").isBlank() ||
            receipt.text("repository").isBlank()
        ) {
            return false
        }
        return observations.any { live ->
            live["tool"] == receipt["tool"] &&
                live["binding"] == receipt["binding"] &&
                live["repository"] == receipt["repository"] &&
                live[GitHubPolicyReadRecovery.AUTHORITY] == receipt[GitHubPolicyReadRecovery.AUTHORITY] &&
                live["success"] == JsonPrimitive(true) &&
                GitHubEvidenceOrigin.of(live) == "LIVE" &&
                (live["arguments"] as? JsonObject)?.let { it.text("action") == "definitions" && it["commit_sha"] == args["commit_sha"] } == true
        }
    }

    private fun catalog(tools: List<AgentToolDefinition>): List<Capability> {
        if (tools.isEmpty()) return capabilities
        return tools.filter { it.modelVisible && (it.name.githubOperationFamily().startsWith("github_") || it.name.isGatewayRepositoryTool()) }.flatMap { tool ->
            val name = tool.name.githubOperationFamily()
            val properties = tool.inputSchema["properties"] as? JsonObject
            val actions = ((properties?.get("action") as? JsonObject)?.get("enum") as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty().ifEmpty { listOf(((properties?.get("action") as? JsonObject)?.get("const") as? JsonPrimitive)?.content.orEmpty()) }
            actions.map { action -> capabilities.firstOrNull { it.tool == name && it.action == action } ?: Capability(name, action, "$name / ${action.ifBlank { "default" }}") }
        }.distinctBy { it.tool to it.action }
    }

    private fun requiresLiveTransport(capability: Capability): Boolean = requiresLiveTransport(capability.tool, capability.action)

    internal fun requiresLiveTransport(tool: String, action: String): Boolean = when (tool.githubOperationFamily()) {
        "github_context" -> action !in setOf("status", "resolve", "index", "efficiency", "capabilities", "recovery")
        "github_repository" -> action != "capabilities"
        "repository_workspace" -> true
        "github_search", "github_read", "github_stage_patch", "repository_graph" -> false
        else -> tool.startsWith("github_")
    }

    private fun readOnly(capability: Capability): Boolean {
        val arguments = buildJsonObject {
            if (capability.action.isNotBlank()) put("action", capability.action)
            // The capability can be exercised with a bounded, subscription-free observation.
            if (capability.tool == "github_watch_checks") put("wait_timeout_seconds", 1)
        }
        if (capability.tool == "repository_graph") {
            return RepositoryGraphOperationCatalog.find(capability.action)?.readOnly == true ||
                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isLocalGraphIndexing(capability.tool, arguments)
        }
        return dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(capability.tool, arguments) ||
            dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isLocalGraphIndexing(capability.tool, arguments)
    }

    private data class CoverageCatalog(val active: List<Capability>, val historical: List<JsonObject>, val cumulative: List<Capability>)

    private fun coverageCatalog(receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>): CoverageCatalog {
        val historical = receipts.values.filter { it["trusted"] == JsonPrimitive(true) || it["success"] == JsonPrimitive(false) && it["dispatched"] == JsonPrimitive(false) }
        val active = catalog(tools)
        val union = (
            active + historical.filter { (it.text("tool").startsWith("github_") || it.text("tool").isGatewayRepositoryTool()) && (it["arguments"] as? JsonObject)?.containsKey("view_cursor") != true }.map {
                val name = it.text("tool").githubOperationFamily()
                val action = (it["arguments"] as? JsonObject)?.text("action").orEmpty()
                Capability(name, action, "$name / ${action.ifBlank { "default" }}")
            }
            ).distinctBy { it.tool to it.action }
        return CoverageCatalog(active, historical, union)
    }

    fun rows(receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition> = emptyList(), task: String = "", fixturePreflight: JsonObject? = null): JsonArray =
        rows(receipts, tools, task, fixturePreflight, coverageCatalog(receipts, tools), observedOnly = false)

    private fun rows(receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, task: String, fixturePreflight: JsonObject?, coverage: CoverageCatalog, observedOnly: Boolean): JsonArray {
        val historical = inspectionHistory(task, coverage.historical)
        val active = coverage.active
        // Ordinary task checkpoints retain actual observations, including rejected
        // and ineligible receipts, without evaluating unrelated catalog blockers.
        val declaredSample = GitHubRepresentativeScope.operations(task).orEmpty().map { id ->
            Capability(id.substringBefore(':'), id.substringAfter(':'), "Accepted representative operation: $id")
        }
        val selected = if (observedOnly) {
            coverage.cumulative.filter { capability -> historical.any { matches(it, capability) } }
        } else {
            (coverage.cumulative + declaredSample).distinctBy { it.tool to it.action }
        }
        if (selected.isEmpty()) return JsonArray(emptyList())
        val allTrusted = inspectionHistory(task, trusted(receipts))
        val sampled = GitHubChecklistScope.boundedConformance(task)
        val boundedPages = if (sampled) pendingPages(receipts) else emptyList()
        val knownPull = GitHubSelfTestReads.pullNumber(allTrusted)
        val sharingBlocked = GitHubSelfTestGraph.sourceSharingBlocked(allTrusted)
        val gatewayReadsOnPhone = GitHubSelfTestGraph.gatewayReadsOnPhone(allTrusted)
        val organizationRequested = Regex("(?i)\\b(?:organization_repositories|organi[sz]ations?|orgs?)\\b").containsMatchIn(GitHubRequestMaterial.prose(task))
        val graphObservation = if (sharingBlocked) "SHARING_DISABLED" else GitHubSelfTestPrerequisites.graphObservation(allTrusted)
        val readyReads = GitHubSelfTestReads.available(tools, allTrusted, task).associateBy { it.name.githubOperationFamily() to it.arguments.text("action") }
        val pendingApprovals = GitHubPendingApproval.snapshot(receipts).filterIsInstance<JsonObject>()
        val fixtureCheckpoints = GitHubSelfTestFixtures.checkpoint(receipts).filterIsInstance<JsonObject>()
        val integrationCoverage = integration(task)
        val fixtureWorkflow = if (integrationCoverage && GitHubIntegrationTestMode.selected(task) == GitHubIntegrationTestMode.FIXTURE && GitHubCiFixture.requested(tools)) {
            GitHubSelfTestPrerequisites.selected(allTrusted)?.source?.let { GitHubCiFixture.selection(it, tools, allTrusted) }
        } else {
            null
        }
        return JsonArray(
            selected.map { capability ->
                val observed = historical.filter { matches(it, capability) }
                val discovered = tools.any { it.name.githubOperationFamily() == capability.tool }
                fun permitted(receipt: JsonObject): Boolean {
                    val arguments = receipt["arguments"] as? JsonObject ?: return false
                    return tools.any { it.modelVisible && it.name == receipt.text("tool") && dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty() }
                }
                val authorized = tools.isNotEmpty() && (active.any { it.tool == capability.tool && it.action == capability.action } || observed.any(::permitted))
                val eligible = observed.filter { it["verification_eligible"] != JsonPrimitive(false) && GitHubIntegrationRunContext.resourceConflicts(it).isEmpty() && (tools.isEmpty() || permitted(it)) }
                val successes = eligible.mapNotNull { receipt ->
                    if (receipt["success"] != JsonPrimitive(true) || data(receipt)?.text("schema") == "github.repeat.v1") {
                        null
                    } else if (!readOnly(capability) && GitHubPendingApproval.taskId(receipt) != null) {
                        GitHubPendingApproval.publication(receipt, allTrusted)
                    } else if (!readOnly(capability) && (capability.tool != "github_stage_patch" || (receipt["arguments"] as? JsonObject)?.get("commit_immediately") == JsonPrimitive(true)) && GitHubOperationOutcome.snapshot(receipt)["proposal_prepared"] == JsonPrimitive(true)) {
                        null
                    } else {
                        receipt
                    }
                }.distinct()
                val waitingApproval = !readOnly(capability) &&
                    eligible.any { receipt ->
                        GitHubPendingApproval.taskId(receipt)?.let { id -> pendingApprovals.any { it.text("engineering_task_id") == id } }
                            ?: (GitHubOperationOutcome.snapshot(receipt)["approval_pending"] == JsonPrimitive(true))
                    }
                val pendingTaskIds = eligible.mapNotNull(GitHubPendingApproval::taskId).toSet()
                val approvedFixturePublication = waitingApproval && !GitHubPendingApproval.requiresUserInput(JsonArray(pendingApprovals.filter { it.text("engineering_task_id") in pendingTaskIds }))
                val failures = observed.filter { it["success"] != JsonPrimitive(true) }
                // A sampled list may move while it is read. Its last page then answered without a
                // complete inventory, and that is no failure of the operation.
                val latest = eligible.lastOrNull { !sampled || !GitHubPaginationConformance.movedLastPage(it) } ?: eligible.lastOrNull()
                val immediatePublication = capability.tool == "github_stage_patch" && (latest?.get("arguments") as? JsonObject)?.get("commit_immediately") == JsonPrimitive(true)
                val liveRequired = requiresLiveTransport(capability) || immediatePublication
                val transportCandidates = if (immediatePublication) successes.filter { (it["arguments"] as? JsonObject)?.get("commit_immediately") == JsonPrimitive(true) } else successes
                val transportMissing = liveRequired && transportCandidates.isNotEmpty() && transportCandidates.none { GitHubEvidenceOrigin.of(it) == "LIVE" }
                val unqualifiedStatus = when {
                    successes.any { GitHubEvidenceOrigin.of(it) == "CACHED" } -> "CACHED"
                    successes.any { GitHubEvidenceOrigin.of(it) == "MOCKED" } -> "MOCKED"
                    else -> "NOT_TESTED"
                }
                val graphIncomplete = capability.tool == "repository_graph" && latest?.let { GitHubSelfTestGraph.incomplete(capability.action, it, allTrusted) } == true
                val sampleContinuation = boundedPages.firstOrNull { page ->
                    val args = page["arguments"] as? JsonObject
                    args != null &&
                        page.text("tool").githubOperationFamily() == capability.tool &&
                        args.text("action") == capability.action &&
                        GitHubPaginationConformance.collection(page.text("tool"), args) &&
                        GitHubPaginationConformance.required(task, page, allTrusted)
                }?.let { GitHubPaginationConformance.replacementPullPage(it, allTrusted) ?: it }
                val pending = latest?.takeIf { it["success"] == JsonPrimitive(true) }?.let(::data)
                val observedPendingWatch = capability.tool == "github_watch_checks" && GitHubBoundedCheckWait.hasObservation(pending)
                val incomplete = graphIncomplete || sampleContinuation != null || (pending?.text("status") in setOf("PENDING_LOG_AVAILABILITY", "PENDING_CHECKS") && !observedPendingWatch)
                // A repository-bound audit cannot expand its scope to an account
                // inventory. Keep explicit requests and previous attempts visible.
                val organizationInventory = capability.tool == "github_context" && capability.action == "organization_repositories"
                val excluded = capability.tool == "github_context" &&
                    capability.action == "repositories" ||
                    organizationInventory &&
                    !organizationRequested &&
                    observed.isEmpty()
                val unsupportedFixture = !readOnly(capability) && !GitHubSelfTestFixtures.supports(capability.tool, capability.action)
                val ciActionWithoutRun = capability.tool == "github_ci" && capability.action in setOf("dispatch", "rerun", "cancel") && eligible.isEmpty() && observed.isEmpty()
                val ciFixtureBlocker = fixtureWorkflow?.takeIf { ciActionWithoutRun && capability.action in setOf("dispatch", "cancel") && it.text("state") != "READY" }
                    ?.text("blocker_code")?.let(GitHubCriterionBlocker::from)
                val repositoryPrerequisites = if (capability.tool == "github_repository") GitHubRepositoryReadiness.read(capability.action, tools, allTrusted) else null
                val graphSharingBlocked = capability.tool == "repository_graph" && sharingBlocked && (successes.isEmpty() || latest?.get("success") == JsonPrimitive(false))
                val gatewayRequired = capability.tool == "repository_graph" && capability.action in gatewayReadsOnPhone && observed.isEmpty()
                val graphPrerequisites = when {
                    gatewayRequired -> listOf("Select an authorized Gateway map for this repository and revision. The phone map cannot run this operation.") +
                        GitHubSelfTestGraph.requiredInputs(capability.action, allTrusted)
                    capability.tool == "repository_graph" -> GitHubSelfTestGraph.requiredInputs(capability.action, allTrusted)
                    else -> emptyList()
                }
                val mapObservation = if (gatewayRequired) "GATEWAY_REQUIRED" else graphObservation
                val repositoryStatusWithoutOperation = repositoryPrerequisites?.conditional == true && eligible.isEmpty() && observed.isEmpty()
                val testLane = GitHubIntegrationTestMode.lane(capability.tool, capability.action, readOnly(capability))
                val modeExclusion = GitHubIntegrationTestMode.exclusion(task, testLane)
                    ?: "EXCLUDED_FIXTURE_CLEANUP_NOT_NEEDED".takeIf {
                        capability.tool == "github_ci" &&
                            capability.action == "cancel" &&
                            observed.isEmpty() &&
                            GitHubFixtureCleanupScope.cancellationNotNeeded(task, fixtureCheckpoints)
                    }
                    ?: "EXCLUDED_BY_DECLINED_FIXTURE_PLAN".takeIf { !readOnly(capability) && (fixturePreflight?.get("exact_fixture_consent") as? JsonObject)?.get("state") == JsonPrimitive("DECLINED") }
                    // A check that the request names stays required, even when it cannot run here.
                    ?: if (GitHubChecklistScope.readOnly(task) && readOnly(capability) && GitHubRepresentativeScope.operations(task) == null) {
                        if (observed.isEmpty()) {
                            GitHubInapplicableChecks.exclusion(capability.tool, capability.action, allTrusted)
                                ?: GitHubInapplicableChecks.GATEWAY_NOT_CONNECTED.takeIf { gatewayRequired }
                        } else {
                            GitHubInapplicableChecks.inconclusiveAnswer(capability.tool, capability.action, latest?.let(::data))
                        }
                    } else {
                        null
                    }
                val outsideSample = !GitHubRepresentativeScope.includes(task, capability.tool, capability.action)
                val notRequested = outsideSample || modeExclusion != null || GitHubChecklistScope.readOnly(task) && !readOnly(capability) || GitHubChecklistScope.supportedFixturePlan(task) && unsupportedFixture
                val readyCall = if (authorized && readOnly(capability) && !graphSharingBlocked && (eligible.isEmpty() || graphIncomplete || sampleContinuation != null)) {
                    sampleContinuation?.let { recipe ->
                        val args = recipe["arguments"] as JsonObject
                        call(recipe.text("tool"), args).takeIf { candidate -> tools.any { it.modelVisible && it.name == candidate.name && GitHubSelfTestReads.valid(it, args) } }
                    } ?: readyReads[capability.tool to capability.action] ?: initialRead(capability, tools, allTrusted, task)
                } else {
                    null
                }
                val conditionalDecision = capability.tool == "github_decide" && observed.isEmpty()
                val awaitingFixtureStart = !readOnly(capability) &&
                    GitHubSelfTestFixtures.supports(capability.tool, capability.action) &&
                    !waitingApproval &&
                    fixtureCheckpoints.isEmpty() &&
                    successes.isEmpty() &&
                    failures.isEmpty()
                val fixtureApproved = awaitingFixtureStart && GitHubIntegrationPreflight.fixtureCreationApproved(task, receipts, tools, fixturePreflight)
                val fixtureApprovalUnknown = awaitingFixtureStart && !fixtureApproved && fixturePreflight?.text("state") !in setOf("READY", "CONDITIONAL")
                val fixtureApprovalConditional = awaitingFixtureStart && !fixtureApproved && (fixturePreflight?.text("state") == "CONDITIONAL" || !GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task))
                val blocker = when {
                    outsideSample -> "This operation is outside the representative sample accepted before execution. It remains visible in the full inventory and has not been qualified by this sample."
                    modeExclusion != null -> GitHubInapplicableChecks.explain(modeExclusion) ?: "This capability is excluded by the selected test mode ($modeExclusion). Its catalog entry remains visible and is outside the active coverage denominator."
                    notRequested -> if (unsupportedFixture && GitHubChecklistScope.supportedFixturePlan(task)) "No supported owned-resource cleanup recipe is admitted for this action. It is outside this preset, remains untested, and requires a separate authorized fixture lifecycle." else "Write operations are excluded by the requested read-only scope."
                    excluded -> "Account-wide repository discovery is outside this workspace's selected repository scope."
                    ciFixtureBlocker != null -> "The dedicated synthetic workflow must be registered, read at the selected revision and matched to the reviewed template before its owned fixture can run. ${ciFixtureBlocker.nextAction}."
                    fixtureApprovalUnknown -> "Fixture approval mode is unavailable. Recheck the effective approval policy for this task before creating a fixture."
                    fixtureApprovalConditional -> "Review the saved exact fixture plan when independent reads finish. Approve the complete plan once to authorize its exact synthetic fixture patches and cleanup. Changed or unmatched patches still require their own native approval. Continue retains the original plan and decision."
                    awaitingFixtureStart -> "Fixture-only approval is available. The owned fixture still needs execution and verified cleanup within the remaining budget."
                    ciActionWithoutRun -> "No owned workflow run or job ID was supplied or deliberately created for this task. The requested CI mutation is blocked until a dedicated workflow fixture, intended SHA and cleanup authority are verified."
                    repositoryStatusWithoutOperation -> "No repository creation, fork, import or clone was started in this task. This status read is conditional on a retained lifecycle receipt: operation_id for a gateway transfer, or expected_repository_id and the exact original destination for native creation. A selected revision or source path cannot supply that identity; no unrelated repository is created just to exercise status."
                    eligible.isEmpty() && observed.isNotEmpty() -> "Current catalog excludes the historical receipts; reauthorize this operation before using them as proof."
                    approvedFixturePublication -> "The approved fixture is being published. The saved task resumes after native verification."
                    waitingApproval -> "The exact staged patch is waiting for its existing Approve & Commit card. Generic continuation cannot grant approval; preserve the task and fixture."
                    transportMissing -> "Saved, local or mocked responses cannot qualify this remote operation; an authorized live read or verified mutation is still required."
                    graphSharingBlocked -> GatewayGraphSharing.GUIDANCE
                    graphIncomplete -> "The graph response is incomplete. " + graphPrerequisites.joinToString("; ")
                    incomplete -> "The endpoint responded but traversal or log availability remains incomplete; follow the saved continuation or wait for the recorded state change."
                    failures.isNotEmpty() && (successes.isEmpty() || latest?.get("success") == JsonPrimitive(false)) -> "Resolve recorded errors: " + failures.map { it.text("error_code") }.distinct().joinToString(", ") + ". " + GitHubVerificationRecovery.advice(failures)
                    readyCall != null -> "Ready under the current authorized action schema; all required inputs are available. No qualifying execution has been observed."
                    repositoryPrerequisites?.requiredInputs?.isNotEmpty() == true -> "Repository lifecycle prerequisites: " + repositoryPrerequisites.requiredInputs.joinToString("; ")
                    graphPrerequisites.isNotEmpty() -> "Graph prerequisite: $mapObservation. " + graphPrerequisites.joinToString("; ")
                    organizationInventory -> "Organization inventory needs a separate account-scoped request with an exact organization login."
                    conditionalDecision -> "Conditional user-decision behavior has no genuine decision in this task. It remains untested; test it in the interaction harness."
                    capability.tool == "github_watch_checks" -> "Requires an observed pull request, workflow run, or exact commit in the selected repository. A bounded inline check can run without a background subscription; persistent subscription behavior requires a saved chat and a separate observation."
                    !readOnly(capability) -> GitHubSelfTestFixtures.prerequisite(capability.tool, capability.action)
                    capability.tool == "github_issue" && capability.action == "milestone" -> "No milestone identifier observed from the milestone inventory; an issue or pull request number cannot satisfy this dependency."
                    capability.tool == "github_issue" && capability.action == "milestones" -> "The repository milestone inventory still needs an eligible invocation under its current tool schema; no issue identifier is required."
                    capability.tool == "github_issue" -> "No issue identifier observed from the issue inventory; a pull request number cannot satisfy this dependency."
                    capability.tool == "github_pr" && capability.action == "copilot_task_status" -> "Requires a task ID from the selected Copilot task inventory or a saved creation receipt."
                    capability.tool == "github_pr" && knownPull != null -> "Pull request #${knownPull.content} is recorded. This action still needs an eligible invocation under its current tool schema."
                    capability.tool == "github_pr" -> "No pull request identifier observed from the pull request inventory."
                    capability.tool == "github_ci" -> "Requires an observed workflow/run and a completed job for logs or a failed completed run for failure analysis."
                    capability.tool == "repository_graph" -> "Graph prerequisite: $graphObservation. Preparation has not executed this capability and does not change graph authorization."
                    capability.tool == "github_release" -> "Requires a tag or release observed in the repository inventory."
                    else -> "Requires an authorized tool and its observed repository revision or source path."
                }
                val status = when {
                    notRequested -> "NOT_REQUESTED"
                    excluded -> "OUT_OF_SCOPE"
                    waitingApproval -> "WAITING_FOR_APPROVAL"
                    ciFixtureBlocker != null -> "BLOCKED"
                    fixtureApprovalUnknown || fixtureApprovalConditional || repositoryStatusWithoutOperation -> "CONDITIONAL"
                    graphSharingBlocked && latest?.get("success") != JsonPrimitive(false) -> "BLOCKED"
                    incomplete || tools.isNotEmpty() && !authorized -> "BLOCKED"
                    latest?.get("success") == JsonPrimitive(false) -> if (latest["dispatched"] == JsonPrimitive(false)) "PREFLIGHT_REJECTED" else "FAILED"
                    transportMissing -> unqualifiedStatus
                    successes.isNotEmpty() && failures.isNotEmpty() -> "RECOVERED"
                    successes.isNotEmpty() -> "PASSED"
                    failures.isNotEmpty() && failures.all { it["dispatched"] == JsonPrimitive(false) } -> "PREFLIGHT_REJECTED"
                    failures.isNotEmpty() -> "FAILED"
                    readyCall != null || conditionalDecision || capability.automatic && tools.any { it.name.githubOperationFamily() == capability.tool } -> "UNTESTED"
                    else -> "BLOCKED"
                }
                val blockerCode = when {
                    status in setOf("PASSED", "RECOVERED") -> null
                    notRequested -> GitHubCriterionBlocker.OUT_OF_SCOPE
                    excluded -> GitHubCriterionBlocker.REPOSITORY_SCOPE_EXCLUDED
                    tools.isNotEmpty() && !authorized -> GitHubCriterionBlocker.AUTHORIZATION_REQUIRED
                    eligible.isEmpty() && observed.isNotEmpty() -> GitHubCriterionBlocker.HISTORICAL_CONTRACT_CHANGED
                    waitingApproval -> if (approvedFixturePublication) GitHubCriterionBlocker.APPROVED_FIXTURE_PUBLICATION_PENDING else GitHubCriterionBlocker.APPROVAL_REQUIRED
                    ciFixtureBlocker != null -> ciFixtureBlocker
                    fixtureApprovalUnknown -> GitHubCriterionBlocker.FIXTURE_APPROVAL_STATE_UNKNOWN
                    fixtureApprovalConditional -> GitHubCriterionBlocker.FIXTURE_APPROVAL_MODE_REQUIRED
                    awaitingFixtureStart && authorized -> GitHubCriterionBlocker.EXECUTION_NOT_EXERCISED
                    repositoryStatusWithoutOperation -> GitHubCriterionBlocker.REPOSITORY_LIFECYCLE_REQUIRED
                    graphSharingBlocked -> GitHubCriterionBlocker.PRECHECK_REJECTED
                    gatewayRequired -> GitHubCriterionBlocker.GRAPH_INPUT_REQUIRED
                    transportMissing -> GitHubCriterionBlocker.LIVE_EVIDENCE_REQUIRED
                    graphIncomplete -> GitHubSelfTestGraph.blocker(capability.action, allTrusted) ?: GitHubCriterionBlocker.CONTINUATION_REQUIRED
                    incomplete -> GitHubCriterionBlocker.CONTINUATION_REQUIRED
                    status == "PREFLIGHT_REJECTED" -> GitHubCriterionBlocker.PRECHECK_REJECTED
                    status == "FAILED" -> GitHubCriterionBlocker.OPERATION_FAILED
                    status == "UNTESTED" -> GitHubCriterionBlocker.EXECUTION_NOT_EXERCISED
                    repositoryPrerequisites?.requiredInputs?.isNotEmpty() == true -> if (capability.action == "status") GitHubCriterionBlocker.REPOSITORY_LIFECYCLE_REQUIRED else GitHubCriterionBlocker.OPERATION_IDENTITY_REQUIRED
                    capability.tool == "repository_graph" && readOnly(capability) -> GitHubSelfTestGraph.blocker(capability.action, allTrusted) ?: GitHubCriterionBlocker.EXECUTION_NOT_EXERCISED
                    capability.tool == "github_decide" -> GitHubCriterionBlocker.USER_DECISION_REQUIRED
                    capability.tool == "github_watch_checks" -> GitHubCriterionBlocker.CHECK_SUBSCRIPTION_REQUIRED
                    !readOnly(capability) -> GitHubCriterionBlocker.OWNED_FIXTURE_REQUIRED
                    capability.tool == "github_issue" && capability.action == "milestone" -> GitHubCriterionBlocker.MILESTONE_ID_REQUIRED
                    capability.tool == "github_issue" && capability.action == "milestones" -> GitHubCriterionBlocker.EXECUTION_NOT_EXERCISED
                    capability.tool == "github_issue" -> GitHubCriterionBlocker.ISSUE_ID_REQUIRED
                    capability.tool == "github_pr" && capability.action == "copilot_task_status" -> GitHubCriterionBlocker.OPERATION_IDENTITY_REQUIRED
                    capability.tool == "github_pr" && knownPull != null -> GitHubCriterionBlocker.EXECUTION_NOT_EXERCISED
                    capability.tool == "github_pr" -> GitHubCriterionBlocker.PULL_REQUEST_ID_REQUIRED
                    capability.tool == "github_ci" -> GitHubCriterionBlocker.WORKFLOW_RUN_OR_JOB_REQUIRED
                    capability.tool == "github_release" -> GitHubCriterionBlocker.RELEASE_OR_TAG_REQUIRED
                    else -> GitHubCriterionBlocker.REPOSITORY_INPUT_REQUIRED
                }
                buildJsonObject {
                    put("id", "${capability.tool}:${capability.action}")
                    put("test_lane", testLane.name)
                    (if (outsideSample) "OUTSIDE_ACCEPTED_REPRESENTATIVE_SAMPLE" else modeExclusion)?.let { put("exclusion_reason", it) }
                    put("scope", capability.scope)
                    put("required", integrationCoverage && !excluded && !notRequested && !conditionalDecision && !repositoryStatusWithoutOperation)
                    put(
                        "applicability",
                        if (ciActionWithoutRun || repositoryStatusWithoutOperation) {
                            "CONDITIONAL_RESOURCE_NOT_PRESENT"
                        } else if (fixtureApprovalUnknown) {
                            "CONDITIONAL_APPROVAL_UNKNOWN"
                        } else if (fixtureApprovalConditional) {
                            "CONDITIONAL_APPROVAL_MODE"
                        } else if (conditionalDecision) {
                            "CONDITIONAL_USER_DECISION"
                        } else if (waitingApproval) {
                            "WAITING_FOR_APPROVAL"
                        } else if (readyCall != null) {
                            "READY_UNTESTED"
                        } else if (!readOnly(capability) && successes.isEmpty() && !waitingApproval) {
                            "OWNED_FIXTURE_REQUIRED"
                        } else {
                            "APPLICABLE"
                        }
                    )
                    readyCall?.let {
                        put(
                            "next_call",
                            buildJsonObject {
                                put("tool", it.name)
                                put("arguments", it.arguments)
                            }
                        )
                    }
                    put("acceptance_role", if (integrationCoverage) "INTEGRATION_COVERAGE" else "DIAGNOSTIC_ONLY")
                    put("status", status)
                    put("acceptance_state", if (waitingApproval) "WAITING_FOR_APPROVAL" else GitHubAcceptanceLedger.state(status).name)
                    blockerCode?.let { put("blocker_code", it.name) }
                    if (graphSharingBlocked && !notRequested && !excluded && status !in setOf("PASSED", "RECOVERED")) {
                        put("configuration_blocker", GatewayGraphSharing.BLOCKER_CODE)
                        put("configuration_repair_action", GatewayGraphSharing.REPAIR_ACTION)
                        put("repository_graph_observation", graphObservation)
                    }
                    if (ciFixtureBlocker != null) put("fixture_workflow_prerequisite", requireNotNull(fixtureWorkflow))
                    repositoryPrerequisites?.requiredInputs?.takeIf { it.isNotEmpty() }?.let { put("required_inputs", JsonArray(it.map(::JsonPrimitive))) }
                    if (graphPrerequisites.isNotEmpty() && status !in setOf("PASSED", "RECOVERED") && readyCall == null) put("required_inputs", JsonArray(graphPrerequisites.map(::JsonPrimitive)))
                    if (gatewayRequired || capability.tool == "repository_graph" && blockerCode?.name in GitHubSelfTestPrerequisites.graphInputBlockerCodes) {
                        put("repository_graph_observation", mapObservation)
                    }
                    put("evidence_origins", JsonArray(successes.ifEmpty { eligible }.map { GitHubEvidenceOrigin.of(it) }.distinct().map(::JsonPrimitive)))
                    put("historical_evidence_origins", JsonArray(eligible.map { GitHubEvidenceOrigin.of(it) }.distinct().map(::JsonPrimitive)))
                    if (eligible.any { GitHubPendingApproval.publication(it, allTrusted) != null }) {
                        put("publication_evidence", "REMOTE_STATE_VERIFIED")
                        put("publication_dispatch_attribution", "UNAVAILABLE_UNLESS_SEPARATELY_RECORDED")
                    }
                    put("live_verified", successes.any { GitHubEvidenceOrigin.of(it) == "LIVE" })
                    put(
                        "acceptance_basis",
                        when {
                            status !in setOf("PASSED", "RECOVERED") -> "UNVERIFIED"
                            successes.any { GitHubEvidenceOrigin.of(it) == "LIVE" } -> "LIVE_RESPONSE"
                            successes.any { GitHubEvidenceOrigin.of(it) in setOf("CACHED", "LOCAL") } -> "RETAINED_RESPONSE"
                            successes.any { GitHubEvidenceOrigin.of(it) == "MOCKED" } -> "MOCK_RESPONSE"
                            else -> "RESPONSE_ONLY"
                        }
                    )
                    put("response_validated", eligible.any { it["success"] == JsonPrimitive(true) })
                    put("waiting_for_approval", waitingApproval)
                    if (waitingApproval) put("user_input_required", !approvedFixturePublication)
                    put("requires_live_transport", liveRequired)
                    if (capability.tool == "github_watch_checks") {
                        val inline = successes.any { (it["arguments"] as? JsonObject)?.get("wait_timeout_seconds") != null && GitHubBoundedCheckWait.hasObservation(data(it)) }
                        put("bounded_inline_observation_verified", inline)
                        put("background_subscription_verified", successes.any { (it["arguments"] as? JsonObject)?.get("wait_timeout_seconds") == null && data(it)?.get("subscription_id") is JsonPrimitive })
                    }
                    if (capability.tool == "github_stage_patch") put("publication_mode", if (immediatePublication) "IMMEDIATE_PUBLICATION" else "STAGED_ONLY")
                    put("fixture_state", if (readOnly(capability)) "NOT_APPLICABLE" else "REQUIRES_SEPARATE_VERIFICATION")
                    put(
                        "readiness",
                        buildJsonObject {
                            put("discovered", discovered)
                            val observedAuthorization = GitHubConformanceSummary.authorizationState(null, eligible)
                            val revalidation = latest?.text("error_code") in dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.authorityInvalidationCodes
                            val authorization = when {
                                observedAuthorization == "DENIED" -> "DENIED"
                                revalidation -> "REVALIDATION_REQUIRED"
                                observedAuthorization in setOf("UNVERIFIED", "REVALIDATION_REQUIRED") -> observedAuthorization
                                tools.isEmpty() -> "UNKNOWN"
                                authorized -> "AUTHORIZED"
                                else -> "NOT_ADVERTISED"
                            }
                            put("schema", "github.capability-readiness.v1")
                            put("authorization_state", authorization)
                            put("authorization", authorization)
                            val dispatched = eligible.filter(GitHubConformanceSummary::executionObserved)
                            val latestDispatch = dispatched.lastOrNull()
                            val unavailable = latest?.text("error_code")?.let { code -> code.contains("PERMISSION") || code.contains("AUTHORIZATION") || code.contains("UNREACHABLE") || code.contains("UNAVAILABLE") } == true
                            put(
                                "availability",
                                if (unavailable) {
                                    "UNAVAILABLE"
                                } else if (latestDispatch?.get("success") == JsonPrimitive(true)) {
                                    "AVAILABLE"
                                } else {
                                    "UNKNOWN"
                                }
                            )
                            put("tested", dispatched.isNotEmpty())
                            put("successfully_tested", status in setOf("PASSED", "RECOVERED") && latestDispatch?.get("success") == JsonPrimitive(true))
                        }
                    )
                    if (capability.tool == "repository_graph") {
                        val qualified = successes.lastOrNull()?.let(::data)
                        if (qualified?.get("qualification_scope") == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)) {
                            put("qualification_scope", RepositorySourcePriority.BOUNDED_SAMPLE)
                            qualified["qualification_paths"]?.let { put("qualification_paths", it) }
                            put("qualification_description", "Operation exercised on these named source files; full repository indexing remains separate.")
                        }
                    }
                    put("inventory_status", if (graphIncomplete || successes.any { data(it)?.get("complete") == JsonPrimitive(false) || (data(it)?.get("graph") as? JsonObject)?.get("complete") == JsonPrimitive(false) }) "PARTIAL" else "See independent inventory coverage")
                    put("evidence_scope", "Validated response for the exact action; origins identify LIVE, CACHED, LOCAL, MOCKED or NOT_TESTED execution. Fixture state, cleanup, application behavior and device health require separate evidence")
                    put("receipt_ids", JsonArray(observed.mapNotNull { it["receipt_id"] }))
                    put("successful_receipt_ids", JsonArray(successes.mapNotNull { it["receipt_id"] }))
                    put("attempted", observed.size)
                    put("dispatched", observed.count { it["dispatched"] == JsonPrimitive(true) })
                    put("rejected_before_dispatch", failures.count { it["dispatched"] == JsonPrimitive(false) })
                    put("completed", successes.size)
                    put("historical_failure_ids", JsonArray(failures.mapNotNull { it["receipt_id"] }))
                    put("excluded_receipt_ids", JsonArray(observed.filter { it["verification_eligible"] == JsonPrimitive(false) }.mapNotNull { it["receipt_id"] }))
                    put("next_action", if (status in setOf("PASSED", "RECOVERED")) "Reuse matching receipts; inspect pending inventory pages independently." else blocker)
                    if (status !in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED")) put("blocker", blocker)
                }
            }
        )
    }

    /** Error-code guidance for diagnostic callers; receipt-aware advice remains authoritative. */
    internal fun recoveryAdvice(codes: Set<String>): String = when {
        "AUTH_REQUIRED" in codes -> GitHubFailurePolicy.recoveryHint("AUTH_REQUIRED")
        "REPOSITORY_GRAPH_UNAVAILABLE" in codes -> GitHubFailurePolicy.recoveryHint("REPOSITORY_GRAPH_UNAVAILABLE")
        codes.any { it in GitHubFailurePolicy.codes } -> codes.filter { it in GitHubFailurePolicy.codes }.sorted().joinToString(" ") { GitHubFailurePolicy.recoveryHint(it) }
        codes.any { it.contains("PERMISSION") || it.contains("AUTHORIZATION") || it.contains("SCOPE_MISMATCH") } -> "Review the selected repository and connection permissions; unchanged authorization failures are not retried."
        codes.any { it.startsWith("SAVED_VIEW_") || it == "RETAINED_RESULT_CAPACITY" } -> "Use the exact retained read-only recovery recipe once; retain the unavailable result if reopening fails. Never replay a write to recover its output."
        "INVALID_ARGUMENTS" in codes -> "Use identifiers and required fields from the matching inventory and current tool schema; retry only corrected read arguments."
        "GITHUB_NOT_FOUND_OR_HIDDEN" in codes -> "Check the observed resource, permissions and retention; a missing response does not prove deletion. Log sampling permits one different executed job."
        codes.any { it.contains("RATE_LIMIT") } -> "Wait until the recorded retry deadline before an authorized read."
        else -> "Inspect the retained error and its exact resource before correcting the request. Reconciliation is required only when a mutation's remote outcome is uncertain."
    }

    /** API completion never implies device, benchmark or application-wide acceptance. */
    fun apiComplete(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>): Boolean {
        if (!integration(task)) return false
        val requirements = GitHubIntegrationAcceptance.requirements(task, receipts, tools)
            .filterIsInstance<JsonObject>().filter { it["required"] != JsonPrimitive(false) }
        return requirements.isNotEmpty() && requirements.all { it["acceptance_state"] == JsonPrimitive("PASS") }
    }

    /** Action coverage is one acceptance criterion, independent from build/device criteria. */
    fun capabilitiesComplete(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, fixturePreflight: JsonObject? = null, evaluatedCapabilities: JsonArray? = null): Boolean {
        if (tools.isEmpty()) return false
        if (GitHubIntegrationRunContext.invalidated(receipts, task)) return false
        if (GitHubAuthorizedCatalog.required(tools, receipts) && GitHubAuthorizedCatalog.snapshot(receipts, tools)["complete"] != JsonPrimitive(true)) return false
        val coverage = (evaluatedCapabilities ?: rows(receipts, tools, task, fixturePreflight)).filterIsInstance<JsonObject>().filter { it["required"] == JsonPrimitive(true) }
        if (coverage.none { it.text("status") in setOf("PASSED", "RECOVERED") } || coverage.any { it.text("status") !in setOf("PASSED", "RECOVERED") }) return false
        // Enforce fixture proof for the same required actions used by the acceptance ledger.
        val requiredIds = coverage.mapTo(hashSetOf()) { it.text("id") }
        val mutations = catalog(tools).filter { "${it.tool}:${it.action}" in requiredIds && !readOnly(it) }
        if (mutations.any { !GitHubSelfTestFixtures.supports(it.tool, it.action) }) return false
        if (mutations.isNotEmpty() && !GitHubSelfTestFixtures.complete(receipts)) return false
        if (GitHubChecklistScope.exhaustive(task) && (pendingPages(receipts).isNotEmpty() || inventoryCoverage(receipts).any { (it as JsonObject).text("coverage") != "retrieval complete at observation" })) return false
        if (GitHubChecklistScope.boundedConformance(task)) {
            val observations = inspectionHistory(task, trusted(receipts))
            if (pendingPageRestarts(observations).isNotEmpty() ||
                pendingPages(receipts).any { page ->
                    val args = page["arguments"] as? JsonObject
                    args != null && GitHubRepresentativeScope.includes(task, page.text("tool").githubOperationFamily(), args.text("action")) && GitHubPaginationConformance.required(task, page, observations)
                }
            ) {
                return false
            }
        }
        if (workflowExecutions(receipts).any { (it as JsonObject)["execution_verified"] != JsonPrimitive(true) }) return false
        return true
    }

    /** Shared receipt-qualified operation projection for progress and integration reports. */
    internal fun qualifiedConformanceStatuses(checkpoint: JsonObject, expectedRequestDigest: String? = null): Map<String, String> {
        val rows = (checkpoint["capabilities"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { it["required"] != JsonPrimitive(false) && it.text("status") !in setOf("OUT_OF_SCOPE", "NOT_REQUESTED") }
        val conformance = checkpoint["conformance_report"] as? JsonObject
        val request = checkpoint.text("request_digest")
        val counts = rows.groupingBy { it.text("id") }.eachCount()
        val ledger = checkpoint["acceptance_ledger"] as? JsonObject
        val revision = conformance?.get("revision_state") as? JsonObject
        val matrix = (conformance?.get("per_operation_results") as? JsonArray)?.takeIf {
            conformance?.text("schema") == "github.capability-conformance-report.v1" &&
                request.matches(Regex("[a-f0-9]{64}")) &&
                request == ledger?.text("request_digest") &&
                (expectedRequestDigest == null || request == expectedRequestDigest) &&
                it.all { entry -> entry is JsonObject }
        }.orEmpty().filterIsInstance<JsonObject>().groupBy { it.text("operation") }
        fun qualifiedState(row: JsonObject): String {
            if (revision?.get("state") == JsonPrimitive("INVALIDATED")) return "INCONCLUSIVE"
            val id = row.text("id")
            val proof = matrix[id]?.singleOrNull()?.takeIf {
                id.isNotBlank() && counts[id] == 1 && it["required"] == JsonPrimitive(true) && it["terminal"] == JsonPrimitive(true)
            } ?: return "INCONCLUSIVE"
            val status = proof.text("status")
            if (status == "PASSED") {
                val linked = (row["successful_receipt_ids"] as? JsonArray).orEmpty()
                val qualifying = (proof["qualifying_receipt_ids"] as? JsonArray).orEmpty()
                if (revision?.get("qualification_eligible") != JsonPrimitive(true)) return "INCONCLUSIVE"
                if (proof["execution_observed"] != JsonPrimitive(true) || qualifying.isEmpty()) return "INCONCLUSIVE"
                if (qualifying.any { it !is JsonPrimitive || !it.isString || it.content.isBlank() || it !in linked }) return "INCONCLUSIVE"
            }
            if (status == "FAILED" && proof["execution_observed"] != JsonPrimitive(true)) return "INCONCLUSIVE"
            return status.takeIf { it in setOf("PASSED", "FAILED", "CLEANUP_FAILED", "BLOCKED_PREREQUISITE", "NOT_AUTHORIZED", "SKIPPED_UNSAFE", "PARTIAL", "INCONCLUSIVE") } ?: "INCONCLUSIVE"
        }
        // A response-only pass cannot fill a missing or ambiguous conformance row.
        return rows.associate { it.text("id") to qualifiedState(it) }
    }

    internal fun conformanceComplete(checkpoint: JsonObject, expectedRequestDigest: String? = null): Boolean {
        val report = checkpoint["conformance_report"] as? JsonObject ?: return false
        val statuses = qualifiedConformanceStatuses(checkpoint, expectedRequestDigest)
        val required = (report["per_operation_results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { it["required"] == JsonPrimitive(true) }
        return report["completion_verified"] == JsonPrimitive(true) &&
            statuses.isNotEmpty() &&
            statuses.values.all { it == "PASSED" } &&
            required.size == statuses.size &&
            required.all { statuses[it.text("operation")] == "PASSED" }
    }

    /** Carry the observed identity, never timestamps or call ids, into progress. */
    private fun suiteSource(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>): JsonObject? {
        if (!GitHubReviewComparison.latestPullRequested(task) || !integration(task)) return null
        val plan = GitHubReviewComparison.plan(task, tools, receipts, acquireSource = false, bindSourceOnly = true) ?: return null
        return JsonObject(plan.checkpoint.filterKeys { it in setOf("state", "pull_number", "requested_pr_selector", "base_sha", "head_sha", "user_input_required") })
    }

    /** Compact public progress uses evaluated outcomes, never receipt or call counts. */
    fun progressSummary(checkpoint: JsonObject, next: ProviderEvent.ToolCall?): String {
        val catalog = (checkpoint["capabilities"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val rows = catalog.filter { it["required"] != JsonPrimitive(false) && it.text("status") !in setOf("OUT_OF_SCOPE", "NOT_REQUESTED") }
        val excluded = catalog.size - rows.size
        val conformance = checkpoint["conformance_report"] as? JsonObject
        val requiresConformance = checkpoint.containsKey("conformance_report")
        val terminal = if (requiresConformance) qualifiedConformanceStatuses(checkpoint) else emptyMap()
        val completed = rows.count { row -> if (row.text("id") in terminal) terminal[row.text("id")] == "PASSED" else row.text("acceptance_state").ifBlank { GitHubAcceptanceLedger.state(row.text("status")).name } == "PASS" }
        val inconclusive = rows.count { terminal[it.text("id")] == "INCONCLUSIVE" }
        val partial = rows.count { terminal[it.text("id")] == "PARTIAL" }
        val waiting = rows.count { it.text("status") == "WAITING_FOR_APPROVAL" && it["user_input_required"] != JsonPrimitive(false) }
        val publishingFixture = rows.count { it.text("status") == "WAITING_FOR_APPROVAL" && it["user_input_required"] == JsonPrimitive(false) }
        val conditional = rows.count { it.text("status") == "CONDITIONAL" }
        val failed = rows.count { row -> if (row.text("id") in terminal) terminal[row.text("id")] in setOf("FAILED", "CLEANUP_FAILED") else row.text("status") in setOf("FAILED", "PREFLIGHT_REJECTED") }
        val blocked = rows.count { row -> if (row.text("id") in terminal) terminal[row.text("id")] in setOf("BLOCKED_PREREQUISITE", "NOT_AUTHORIZED", "SKIPPED_UNSAFE") else row.text("status") == "BLOCKED" }
        val source = checkpoint["suite_source"] as? JsonObject
        val nextAction = if (next == null) {
            val criteria = (checkpoint["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it["required"] != JsonPrimitive(false) }
            when {
                (conformance?.get("revision_state") as? JsonObject)?.get("state") == JsonPrimitive("INVALIDATED") -> "The suite revision changed. Reconcile cleanup and start a new run."
                source?.get("user_input_required") == JsonPrimitive(true) -> "Select a single open pull request to test."
                criteria.isNotEmpty() &&
                    criteria.all { it.text("acceptance_state") == "PASS" } &&
                    (!requiresConformance || conformanceComplete(checkpoint)) -> "All requested criteria are verified."
                rows.isNotEmpty() && completed == rows.size -> "Review the remaining task criteria."
                publishingFixture > 0 && waiting == 0 -> "The approved fixture resumes after native publication verification."
                else -> "Review required inputs and approvals in the results."
            }
        } else {
            val tool = next.name.githubOperationFamily()
            val action = next.arguments.text("action")
            val scope = rows.firstOrNull { it.text("id") == "$tool:$action" }?.text("scope")
            val label = scope?.takeUnless { it.startsWith("github_") }
                ?: when (tool) {
                    "discover_available_tools" -> "Discover available operations"
                    "github_watch_checks" -> "Watch pending checks"
                    "github_search" -> "Search repository paths"
                    "github_read" -> "Read the selected source"
                    else -> action.replace('_', ' ').ifBlank { "Read the next result page" }
                }
            when {
                source != null && tool == "github_pr" && action == "list" && source.text("state") == "PR_BASE_LOOKUP" -> "Finding the latest open pull request."
                source != null && tool == "github_pr" && action == "context" && source.text("state") == "HEAD_REQUIRED" -> "Checking the current revision of PR #${source.text("pull_number")}."
                source != null && tool == "github_context" && action == "status" && source.text("state") == "SOURCE_BOUND" -> "Verifying the test revision for PR #${source.text("pull_number")}."
                else -> "Next: $label."
            }
        }
        return "Checks: $completed/${rows.size} verified" + (if (waiting > 0) "; $waiting waiting for approval" else "") + (if (publishingFixture > 0) "; $publishingFixture publishing approved fixture" else "") + (if (conditional > 0) "; $conditional need fixture approval" else "") + (if (failed > 0) "; $failed failed" else "") + (if (blocked > 0) "; $blocked blocked" else "") + (if (inconclusive > 0) "; $inconclusive inconclusive" else "") + (if (partial > 0) "; $partial partial" else "") + (if (excluded > 0) "; $excluded outside required scope" else "") + ". $nextAction"
    }

    /** Repeating identical observations is history, not forward execution progress. */
    fun progressDigest(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, fixturePreflight: JsonObject? = null): String = GitHubEvidenceBook.digest(
        buildJsonObject {
            put("request_digest", GitHubEvidenceBook.digest(task))
            fixturePreflight?.let { put("fixture_approval_preflight", it) }
            suiteSource(task, tools, receipts)?.let { put("suite_source", it) }
            if (integration(task)) put("requirements", JsonArray(GitHubIntegrationAcceptance.requirements(task, receipts, tools, fixturePreflight = fixturePreflight).map { raw -> JsonObject((raw as JsonObject).filterKeys { it in setOf("id", "required", "status", "acceptance_state") }) }))
            put(
                "capabilities",
                JsonArray(
                    rows(receipts, tools, task, fixturePreflight).map { raw ->
                        JsonObject((raw as JsonObject).filterKeys { it in setOf("id", "required", "status", "acceptance_state", "blocker_code", "live_verified", "waiting_for_approval") })
                    }
                )
            )
            put("pending_pages", JsonArray(pendingPages(receipts).sortedBy { it.toString() }))
            put("semantic_progress", GitHubChecklistProgressEvidence.snapshot(receipts, GitHubSelfTestReads.available(tools, trusted(receipts), task)))
            put(
                "pending_approvals",
                JsonArray(
                    GitHubPendingApproval.snapshot(receipts).map { raw ->
                        JsonObject((raw as JsonObject).filterKeys { it in setOf("engineering_task_id", "state", "repository", "branch", "expected_head_sha", "stage_id") })
                    }
                )
            )
            put(
                "fixtures",
                JsonArray(
                    GitHubSelfTestFixtures.checkpoint(receipts).map { raw ->
                        val fixture = raw as JsonObject
                        JsonObject(
                            fixture.filterKeys { it in setOf("branch", "fixture_plan", "ownership_verified", "content_verified", "final_state_verified", "cleanup_status", "lifecycle_state", "lifecycle_reason", "resource_coverage_complete") } + buildJsonObject {
                                (fixture["resource_fixtures"] as? JsonArray)?.let { children ->
                                    put("resource_fixtures", JsonArray(children.filterIsInstance<JsonObject>().map { child -> JsonObject(child.filterKeys { it in setOf("kind", "number", "id", "workflow_id", "run_id", "run_attempt", "run_status", "run_conclusion", "workflow_succeeded", "jobs_required", "attempt_jobs_verified", "verification_pending", "creation_attempted", "ownership_verified", "ownership_read_verified", "final_state_verified", "exercised", "cleanup_status") }) }))
                                }
                            }
                        )
                    }
                )
            )
        }.toString()
    )

    fun checkpoint(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition> = emptyList(), remainingToolCalls: Int? = null, fixturePreflight: JsonObject? = null, stageBudget: JsonObject? = null, acceptedContract: JsonObject? = null, executionPlan: JsonObject? = null): JsonObject = buildJsonObject {
        put("schema", "github.test-checklist.v3")
        put("request_digest", GitHubEvidenceBook.digest(task))
        val scopedTask = GitHubRepresentativeScope.effectiveTask(GitHubChecklistScope.effectivePagination(task, acceptedContract), acceptedContract)
        GitHubChecklistSchedule.current(executionPlan, receipts)?.let { put("execution_plan", it) }
        val integrationCoverage = integration(scopedTask)
        if (integrationCoverage) suiteSource(scopedTask, tools, receipts)?.let { put("suite_source", it) }
        val catalog = coverageCatalog(receipts, tools)
        val capabilities = rows(receipts, tools, scopedTask, fixturePreflight, catalog, observedOnly = !integrationCoverage)
        put("capabilities", capabilities)
        put("graph_qualification", GitHubSelfTestGraph.qualification(trusted(receipts)))
        val representative = GitHubRepresentativeScope.operations(scopedTask)
        put(
            "coverage_scope",
            if (representative != null) {
                "REPRESENTATIVE_SAMPLE_WITH_FULL_CATALOG_INVENTORY"
            } else if (integrationCoverage) {
                "FULL_CATALOG"
            } else {
                "OBSERVED_CAPABILITIES"
            }
        )
        representative?.let {
            put("selected_sample_operations", JsonArray(it.map(::JsonPrimitive)))
            put("full_inventory_claim", false)
        }
        put("catalog_capability_count", catalog.cumulative.size)
        put("retained_capability_count", capabilities.size)
        val retainedCapabilityIds = capabilities.filterIsInstance<JsonObject>().map { it.text("id") }.toSet()
        put("omitted_unobserved_capability_count", catalog.cumulative.count { "${it.tool}:${it.action}" !in retainedCapabilityIds })
        put("catalog_count_scope", "Known catalog and historical observations; not a final authorized denominator or task acceptance count.")
        val requirements = if (integrationCoverage) {
            GitHubIntegrationAcceptance.requirements(scopedTask, receipts, tools, fixturePreflight = fixturePreflight, evaluatedCapabilities = capabilities)
        } else {
            JsonArray(
                GitHubRequestCompletion.requirements(task).map { requirement ->
                    buildJsonObject {
                        put("id", GitHubRequestCompletion.id(requirement))
                        put("requirement", requirement)
                        put("required", true)
                        put("acceptance_state", "NOT_TESTED")
                        put("acceptance", "Verify the requested output against matching receipts; unrelated API capabilities are diagnostic inventory only.")
                    }
                }
            )
        }
        put("requirements", requirements)
        GitHubReviewComparison.plan(task, tools, receipts)?.let { put("review_comparison", it.checkpoint) }
        val remainingRequirements = requirements.filterIsInstance<JsonObject>().filter {
            it["required"] != JsonPrimitive(false) && it["acceptance_state"] != JsonPrimitive("PASS")
        }
        put("remaining_requirements", JsonArray(remainingRequirements))
        put("remaining_required_count", remainingRequirements.size)
        put(
            "remaining_requirement_blockers",
            buildJsonObject {
                remainingRequirements.groupingBy { it.text("blocker_code").ifBlank { "MATCHING_EVIDENCE_REQUIRED" } }
                    .eachCount().toSortedMap().forEach { (blocker, count) -> put(blocker, count) }
            }
        )
        val authorizedCatalog = GitHubAuthorizedCatalog.snapshot(receipts, tools)
        put("authorized_catalog", authorizedCatalog)
        put("runtime_binding", GitHubIntegrationAcceptance.binding(receipts.values))
        fixturePreflight?.let { put("fixture_approval_preflight", it) }
        put("evidence_classes", GitHubIntegrationAcceptance.evidenceClasses(receipts))
        val budget = stageBudget ?: GitHubChecklistBudget.checkpoint(receipts, remainingToolCalls, GitHubSelfTestFixtures.minimumCalls(tools), acceptedContract)
        put("stage_budget", budget)
        if (integrationCoverage) put("preparation", GitHubIntegrationPreparation.snapshot(scopedTask, receipts, tools, capabilities, remainingToolCalls, fixturePreflight, budget, acceptedContract))
        put(
            "resume_plan",
            buildJsonObject {
                put("source", "Trusted receipts revalidated against the current authorization catalog")
                put("pending_capabilities", JsonArray(capabilities.filter { (it as JsonObject)["required"] == JsonPrimitive(true) && it.text("status") !in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED") }))
                put("cleanup_first", false)
                put("completion_policy", "Preserve accepted scope and matching receipts. Prioritize outstanding required criteria and authorized ready reads; distinguish precheck, live evidence, pagination and graph blockers. Do not start a mutation fixture without its required call allowance and cleanup reserve. Recheck missing claims against exact revision receipts before declaring completion.")
                put("cleanup_policy", "Finish required live existence reads before teardown; preserve cleanup reserve and reconcile exact owned-ref absence without repeating deletion.")
                put("mutation_retry_policy", "Reconcile failed or uncertain writes; never replay a completed mutation or repeat a write to recover its response.")
            }
        )
        put("acceptance_ledger", GitHubAcceptanceLedger.snapshot(requirements = requirements, capabilities = capabilities, requestDigest = GitHubEvidenceBook.digest(task)))
        put("coverage_source", if (tools.isEmpty()) "BASELINE_CATALOG" else "AUTHORIZED_TOOL_ACTION_SCHEMAS")
        put("pagination_policy", "New bounded conformance proves page one and one issued advancing continuation per collection query; single-page endpoints report continuation unavailable. Inventory coverage remains separate. Preserve legacy sample/full contracts, up to 32 definition pages per revision and eight selected-revision job or issue dependency pages. Consume unread local source intervals and retain every optional remote continuation without inventing completeness.")
        val acceptance = if (integrationCoverage) {
            listOf("Each requested capability has a result or explicit untested/blocker reason", "Every claim cites matching branch/PR/SHA receipts", "Complete durable sources or required local fragments, and remote pages, consumed or explicitly pending", "Application test results bound to newly executed runs at tested SHA", "Coverage, measured score or limitation, failures and solutions retained", "Authorized isolated write fixtures verified and cleaned up")
        } else {
            listOf("Only the user's requested outputs are required acceptance criteria", "Every claim cites matching branch/PR/SHA receipts", "Read-only reviews require exact comparison revisions and relevant source reads, not unrelated mutation fixtures", "Unverified outputs and pending remote pages remain explicit")
        }
        put("acceptance", JsonArray(acceptance.map(::JsonPrimitive)))
        val pending = JsonArray(pendingPages(receipts))
        put("pending_pages", pending)
        val pagination = paginationResume(scopedTask, receipts, tools, (budget["remaining_calls"] as? JsonPrimitive)?.intOrNull, (budget["verification_reserve"] as? JsonPrimitive)?.intOrNull ?: 0)
        val deadline = budget["stop_reason"] == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")
        put(
            "pagination_resume",
            if (deadline) {
                JsonObject(
                    pagination + buildJsonObject {
                        put("next_action", "Authorize a new time window before the saved read can run.")
                        put("recovery_action", "AUTHORIZE_NEW_TIME_WINDOW")
                        put("resume_allowed", false)
                    }
                )
            } else {
                pagination
            }
        )
        val fixtures = GitHubSelfTestFixtures.checkpoint(receipts)
        put("fixtures", fixtures)
        if (integrationCoverage) {
            put("conformance_report", GitHubCapabilityConformance.snapshot(scopedTask, capabilities, receipts, fixtures, authorizedCatalog, pending))
        }
        put("inventory_coverage", inventoryCoverage(receipts, (budget["remaining_calls"] as? JsonPrimitive)?.intOrNull))
        put("evidence_count", trusted(receipts).size)
        put("new_workflow_executions", workflowExecutions(receipts))
        put("application_tests", "UNTESTED unless a newly executed test run/job result is bound to the exact requested SHA; generic workflow success is not application coverage")
        put("device_tests", "UNTESTED without a device execution receipt")
        put("overall_health", "NOT_MEASURED")
    }

    fun render(receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition> = emptyList(), task: String = ""): String = buildString {
        val rows = rows(receipts, tools, task)
        val counts = listOf("PASSED", "CACHED", "MOCKED", "FAILED", "PREFLIGHT_REJECTED", "BLOCKED", "CONDITIONAL", "WAITING_FOR_APPROVAL", "UNTESTED", "NOT_TESTED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED").associateWith { status -> rows.count { (it as JsonObject).text("status") == status } }
        append("\n**Capability coverage:** ${rows.size} capabilities in the cumulative catalog (including historical operations). ")
        append(counts.entries.joinToString("; ") { "${it.key.lowercase().replace('_', ' ')}: ${it.value}" })
        append(". Endpoint success and complete search coverage are separate. **Overall integration health: Not measured.**\n\n")
        if (receipts.values.any { "profile_workspace_check" in it || "direct_coding_observation" in it }) {
            val measured = GitHubIntegrationAcceptance.evidenceClasses(receipts)
            val paired = (measured["paired_coding_repairs"] as? JsonArray).orEmpty()
            val direct = (measured["direct_coding_observations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            append("**Coding session evidence**\n\n")
            append("Paired Gateway checks: ${measured["profile_workspace_check_count"]}. Verified Kotlin test repairs: ${paired.size}.\n")
            if (direct.isNotEmpty()) {
                val native = direct.count { it.text("executor") == "github_api" }
                val hosted = direct.count { it.text("executor") == "github_copilot" }
                append("Recent Android-controlled observations: $native native GitHub operations and $hosted Copilot task operations.\n")
            }
            append('\n')
        }
        append("| Capability | Result | Blocker / next action |\n| --- | --- | --- |\n")
        val detailed = Regex("(?i)\\b(?:detailed|full|complete|all)\\s+(?:report|results|receipts|coverage)\\b").containsMatchIn(task)
        val visible = if (detailed || rows.size <= 12) rows else rows.filter { (it as JsonObject)["blocker"] != null }.distinctBy { (it as JsonObject)["blocker"] }.take(6)
        visible.forEach {
            val row = it as JsonObject
            append("| ${row.text("scope")} | ${row.text("status")} | ${row.text("next_action").replace("|", "\\|")} |\n")
        }
        if (visible.size < rows.size) append("\nShowing ${visible.size} representative blockers. All ${rows.size} capability rows and receipt IDs remain in the conversation export; request a detailed report to display them.\n")
        inventoryCoverage(receipts).forEach { raw ->
            val item = raw as JsonObject
            val filters = item["filters"] as? JsonObject
            val scope = filters.orEmpty().entries.joinToString(", ") { (key, value) -> "$key=${(value as? JsonPrimitive)?.contentOrNull.orEmpty().replace(Regex("[\\p{Cntrl}<>`*\\[\\]|]"), " ")}" }
            append("\n**${item.text("tool").githubOperationFamily()} / ${item.text("operation")} inventory:** ${inventorySummary(item)}." + scope.takeIf(String::isNotBlank)?.let { " Filters: $it." }.orEmpty() + "\n")
        }
        val pages = pendingPages(receipts)
        val restarts = pendingPageRestarts(trusted(receipts))
        if (pages.isNotEmpty() || restarts.isNotEmpty()) {
            append("\n**Pending pagination:** ${pages.size} issued continuation(s) remain unread and ${restarts.size} rejected query restart(s) remain unresolved; inventory completeness is not established. Complete retained sources satisfy display-fragment traversal; unread remote pages remain pending.\n")
            val resume = paginationResume(task, receipts, tools)
            append("Pagination mode: ${resume.text("mode")}. ${resume.text("next_action")}\n")
        }
        append("\n**Solutions / next actions:** finish pending reads using the saved continuation arguments; resolve recorded failures; exercise missing writes on an authorized isolated branch or test repository; execute application tests at the exact SHA and retain run/job links. Watch pending checks to a bounded deadline, then keep a pending checkpoint. Cleanup requires verifying fixture ownership. Merge and cancellation are never implied for existing work.\n")
    }

    /** Exact resumable reads remain separate from intentional smoke-test sampling. */
    fun paginationResume(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, remainingToolCalls: Int? = null, verificationReserve: Int = 0): JsonObject {
        val pending = pendingPages(receipts)
        val observations = trusted(receipts)
        val restarts = pendingPageRestarts(observations)
        val pendingCount = pending.size + restarts.size
        val exhaustive = GitHubChecklistScope.exhaustive(task)
        val remaining = GitHubChecklistBudget.remaining(receipts, remainingToolCalls)
        val acquisitionAllowed = GitHubChecklistBudget.acquisitionAllowed(receipts, remaining, verificationReserve)
        val next = if (acquisitionAllowed) continuation(task, tools, receipts, localOnly = true) ?: continuation(task, tools, receipts, localOnly = false) else null
        val rejected = pending.count { page -> observations.lastOrNull { it["tool"] == page["tool"] && it["arguments"] == page["arguments"] }?.get("success") == JsonPrimitive(false) }
        return buildJsonObject {
            put(
                "scope_version",
                when {
                    GitHubChecklistScope.boundedConformance(task) -> 4
                    GitHubChecklistScope.PRESET_SCOPE in task -> 3
                    "[github-integration-scope:v2 catalog=full pagination=sample]" in task -> 2
                    else -> 1
                }
            )
            put("catalog_scope", if (integration(task)) "FULL_CATALOG" else "OBSERVED_CAPABILITIES")
            put(
                "mode",
                if (exhaustive) {
                    "COMPLETE_INVENTORY_REQUESTED"
                } else if (GitHubChecklistScope.boundedConformance(task)) {
                    "BOUNDED_CONFORMANCE"
                } else {
                    "BOUNDED_SMOKE_SAMPLE"
                }
            )
            put(
                "required_pending_count",
                if (GitHubChecklistScope.boundedConformance(task)) {
                    pending.count { GitHubPaginationConformance.required(task, it, observations) } + restarts.size
                } else if (exhaustive) {
                    pendingCount
                } else {
                    0
                }
            )
            put("sample_budget_scope", if (GitHubChecklistScope.boundedConformance(task)) "ONE_ADVANCING_HOP_PER_OPERATION_QUERY" else "LEGACY_ACCEPTED_SCOPE")
            put("pending_count", pendingCount)
            put("pending_restart_count", restarts.size)
            put("failed_page_count", rejected)
            put("remote_samples_spent", remoteSamples(receipts).size)
            put("complete", pendingCount == 0)
            put("acquisition_allowed", acquisitionAllowed)
            put("cleanup_reserve", GitHubChecklistBudget.cleanupReserve(receipts))
            GitHubSelfTestWorkflowJobs.dependencyObservation(tools, observations)?.let { observed ->
                val current = GitHubSelfTestPrerequisites.selected(observations)
                val runPage = next?.name?.githubOperationFamily() == "github_ci" && next.arguments.text("action") == "runs" && current != null && next.arguments["commit_sha"] != null && next.arguments["commit_sha"] == GitHubSelfTestWorkflowJobs.target(current)
                put("workflow_dependency_observation", if (observed == "MISSING_EXECUTED_JOB" && runPage) "RUN_PAGE_AVAILABLE" else observed)
            }
            next?.let {
                put(
                    "next_call",
                    buildJsonObject {
                        put("tool", it.name)
                        put("arguments", it.arguments)
                    }
                )
            }
            put(
                "next_action",
                when {
                    pendingCount == 0 -> "No issued continuation or rejected query restart remains; inspect independent inventory coverage for gaps."
                    !acquisitionAllowed -> "Acquisition budget is reserved for verification and owned-fixture cleanup. Reconcile the fixture before further optional reads; a larger allowance requires explicit authorization."
                    next != null -> "Continue the exact next_call read under the existing authorization and budget. No writes, decisions, workflow dispatch or merges are implied."
                    rejected > 0 || restarts.isNotEmpty() -> "Resolve the failed page's exact permission, validation or availability blocker before resuming. Unchanged failures are not retried."
                    GitHubChecklistScope.boundedConformance(task) -> "Bounded conformance proves one issued advancing hop per operation. Remaining inventory is retained separately; use Complete read-only inventory in a new task to request full traversal within its accepted limits."
                    !exhaustive -> "This saved task retains its accepted sample limits. Remaining remote continuations stay available for a separately accepted inventory traversal."
                    else -> "No currently authorized read recipe is executable. Restore the exact tool/schema/connection, then resume the saved checkpoint; do not invent a cursor or infer completeness."
                }
            )
        }
    }

    fun inventorySummary(row: JsonObject): String = if (row["fetched_count_scope"] == JsonPrimitive("QUALIFIED_DISPATCH_PAGE_METADATA")) {
        "${row.text("fetched")} of ${row.text("total")} fetched according to retained upstream page metadata; unique item identities and consumption are not fully retained; ${row.text("coverage")}"
    } else {
        "${row.text("retrieved")} of ${row.text("total")} retrieved; ${row.text("coverage")}"
    }

    fun inventoryCoverage(receipts: Map<String, JsonObject>, remainingCalls: Int? = null): JsonArray {
        val pending = pendingPages(receipts)
        val trusted = trusted(receipts)
        fun filters(receipt: JsonObject, useObservedRevision: Boolean = true): JsonObject {
            val args = receipt["arguments"] as? JsonObject
            val observation = receipt["inventory_observation"] as? JsonObject
            val result = data(receipt)
            val pageSize = args?.get("per_page") ?: observation?.get("per_page") ?: result?.get("per_page")
            val observedCommit = if (useObservedRevision && receipt["success"] == JsonPrimitive(true)) observation?.get("commit_sha") ?: result?.get("commit_sha") else null
            val query = GitHubInventoryQuery.arguments(receipt.text("tool"), JsonObject(args.orEmpty() + if (pageSize == null) emptyMap() else mapOf("per_page" to pageSize)), observedCommit)
            return JsonObject(query.filterKeys { it !in setOf("action", "owner", "repo") })
        }
        data class InventoryKey(val first: String, val second: String?, val third: JsonObject, val repository: String, val binding: String)
        val groups = trusted.filter { receipt ->
            val family = receipt.text("tool").githubOperationFamily()
            val action = (receipt["arguments"] as? JsonObject)?.text("action")
            // Discovery's action selects a future schema; it does not return a
            // repository collection or establish an outstanding remote page.
            val repositoryInventory = when (family) {
                "github_ci" -> action in setOf("workflows", "runs")
                "github_context" -> action in setOf("branches", "commits")
                "github_issue", "github_pr" -> action == "list"
                "github_release" -> action in setOf("list", "tags")
                else -> false
            }
            receipt["success"] == JsonPrimitive(true) &&
                repositoryInventory &&
                data(receipt)?.text("schema") != "github.repeat.v1"
        }.groupBy {
            val args = it["arguments"] as? JsonObject
            InventoryKey(it.text("tool"), args?.text("action"), filters(it), it.text("repository").lowercase(java.util.Locale.ROOT), it.text("binding"))
        }
        return JsonArray(
            groups.mapNotNull { (key, observations) ->
                fun page(receipt: JsonObject) =
                    ((receipt["arguments"] as? JsonObject)?.get("page") as? JsonPrimitive)?.longOrNull
                        ?: (data(receipt)?.get("page") as? JsonPrimitive)?.longOrNull ?: 1L
                fun reused(receipt: JsonObject) = receipt["shared_result"] == JsonPrimitive(true) ||
                    GitHubEvidenceOrigin.of(receipt) == "CACHED" ||
                    (receipt["execution"] as? JsonObject)?.get("observation_origin") == JsonPrimitive("RETAINED_OBSERVATION")
                // A deliberate page-one refresh starts another traversal. Earlier pages
                // remain in the evidence book, but cannot complete the fresh inventory.
                val start = observations.indexOfLast { page(it) == 1L && !reused(it) }
                val traversal = observations.drop(start.coerceAtLeast(0))
                val anchorTime = observations.getOrNull(start)?.get("observed_at_ms")?.let { (it as? JsonPrimitive)?.longOrNull }?.takeIf { it > 0 }
                val byPage = traversal.groupBy(::page).mapValues { (_, versions) -> versions.lastOrNull { !reused(it) } ?: versions.last() }
                val staleCachedPages = if (start < 0) {
                    0
                } else {
                    byPage.values.count { receipt ->
                        val observedAt = (receipt["observed_at_ms"] as? JsonPrimitive)?.longOrNull
                        reused(receipt) && (anchorTime == null || observedAt == null || observedAt < anchorTime)
                    }
                }
                val pages = byPage.toSortedMap().values.mapNotNull(GitHubInventoryObservation::planningRoot)
                val inventories = byPage.toSortedMap().values.map(GitHubInventoryObservation::of)
                val counted = inventories.all { it != null }
                val canonical = counted && inventories.none { it?.get("scope") == JsonPrimitive("QUALIFIED_DISPATCH_PAGE_METADATA") }
                val arrays = pages.mapNotNull { page -> (page["workflows"] ?: page["items"] ?: page["pull_requests"] ?: page["workflow_runs"] ?: page["tags"] ?: page["recent_commits"] ?: page["commits"] ?: page["issues"] ?: page["releases"] ?: page["branches"]) as? JsonArray }
                val records = arrays.flatMap { it.mapNotNull { item -> item as? JsonObject } }
                val identities = if (counted) inventories.flatMap { (it?.get("record_keys") as? JsonArray).orEmpty() }.distinct() else records.mapNotNull { item -> item["id"] ?: item["number"] ?: item["name"] ?: item["sha"] }.distinct()
                val fetched = if (counted) inventories.sumOf { (it?.get("fetched") as? JsonPrimitive)?.longOrNull ?: 0 } else records.size.toLong()
                val displayed = inventories.mapNotNull { (it?.get("displayed") as? JsonPrimitive)?.longOrNull }.takeIf { it.size == inventories.size }?.sum()
                val coveragePages = if (counted) inventories.filterNotNull() else pages
                val totals = coveragePages.mapNotNull { (it["total_count"] as? JsonPrimitive)?.longOrNull }.distinct()
                val total = totals.singleOrNull()
                val viewIds = observations.mapNotNull { receipt ->
                    val view = (receipt["view"] as? JsonObject) ?: (receipt["result"] as? JsonObject)
                    (((view?.get("recovery_call") as? JsonObject)?.get("arguments") as? JsonObject)?.text("view_cursor"))?.substringBefore(':')?.takeIf { it.isNotBlank() }
                }.toSet()
                fun belongs(recipe: JsonObject): Boolean {
                    if (recipe.text("tool") != key.first) return false
                    if ("repository" in recipe &&
                        recipe.text("repository").lowercase(java.util.Locale.ROOT) != key.repository ||
                        "binding" in recipe &&
                        recipe.text("binding") != key.binding
                    ) {
                        return false
                    }
                    val args = recipe["arguments"] as? JsonObject ?: return false
                    if ("view_cursor" in args) return args.text("view_cursor").substringBefore(':') in viewIds
                    val selected = filters(recipe)
                    // Failed reads may not reveal the default page size; keep their
                    // blocker for every otherwise matching inventory until recovered.
                    val expected = if ("per_page" in selected) key.third else JsonObject(key.third.filterKeys { it != "per_page" })
                    if (args.text("action") != key.second) return false
                    if (selected == expected) return true
                    // A failed refresh using the original symbolic ref has no observed SHA.
                    return key.second == "commits" && "commit_sha" !in selected && traversal.any { filters(it, useObservedRevision = false) == selected }
                }
                val end = byPage.keys.maxOrNull() ?: 0L
                val contiguous = end in 1..1000 &&
                    (1L..end).all { it in byPage } &&
                    (1L until end).all { page ->
                        val receipt = requireNotNull(byPage[page])
                        (GitHubInventoryObservation.of(receipt) ?: data(receipt))?.get("has_more") == JsonPrimitive(true)
                    }
                val unresolvedFailure = trusted.withIndex().any { (index, failed) ->
                    if (failed["success"] == JsonPrimitive(true) || !belongs(failed)) return@any false
                    val later = trusted.drop(index + 1)
                    val recovery = savedReadRecovery(failed) ?: remotePageRestart(failed)
                    val reopened = recovery != null && later.any { it["success"] == JsonPrimitive(true) && sameCall(it, recovery, failed) }
                    !reopened && later.none { it["success"] == JsonPrimitive(true) && sameCall(it, failed, failed) }
                }
                val complete = contiguous &&
                    staleCachedPages == 0 &&
                    coveragePages.lastOrNull()?.get("has_more") == JsonPrimitive(false) &&
                    coveragePages.none { it["complete"] == JsonPrimitive(false) } &&
                    coveragePages.none { it["pagination_inconsistent"] == JsonPrimitive(true) || it["upstream_changed_during_traversal"] == JsonPrimitive(true) } &&
                    canonical &&
                    inventories.all { it?.get("record_keys_complete") == JsonPrimitive(true) } &&
                    identities.size.toLong() == fetched &&
                    totals.size <= 1 &&
                    (total == null || total == identities.size.toLong()) &&
                    pending.none(::belongs) &&
                    !unresolvedFailure
                buildJsonObject {
                    put("tool", key.first)
                    put("operation", key.second.orEmpty())
                    put("page_count", byPage.size)
                    put("prior_traversal_observations", start.coerceAtLeast(0))
                    put("cached_page_freshness_unverified", staleCachedPages)
                    put("pending_continuations", pending.count(::belongs))
                    put("filters", key.third)
                    put("retrieved", identities.size)
                    put("fetched", if (counted) JsonPrimitive(fetched) else kotlinx.serialization.json.JsonNull)
                    put("fetched_lower_bound", fetched)
                    put(
                        "fetched_count_scope",
                        if (canonical) {
                            "CANONICAL_RETURNED_PAGES"
                        } else if (counted) {
                            "QUALIFIED_DISPATCH_PAGE_METADATA"
                        } else {
                            "RETAINED_PROJECTION_ONLY"
                        }
                    )
                    put("displayed", displayed?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                    put("consumed", kotlinx.serialization.json.JsonNull)
                    put("consumption_status", "NOT_RECORDED")
                    put("retained_review_records", records.size)
                    val perPage = (key.third["per_page"] as? JsonPrimitive)?.longOrNull
                    if (total != null && total > 0 && perPage != null && perPage > 0) {
                        val minimum = (total - 1) / perPage + 1
                        val outstanding = (minimum - byPage.keys.count { it in 1..minimum }).coerceAtLeast(0)
                        put("minimum_pages", minimum)
                        put("minimum_remaining_page_calls", outstanding)
                        remainingCalls?.let { put("fits_remaining_call_budget", outstanding <= it) }
                    }
                    put("total", total?.toString() ?: "unknown total")
                    put("coverage", if (complete) "retrieval complete at observation" else "incomplete or pending pagination")
                }
            }
        )
    }

    /** Only explicit mutation receipts can establish that this task initiated a run. */
    fun workflowExecutions(receipts: Map<String, JsonObject>): JsonArray = GitHubWorkflowExecutionEvidence.from(trusted(receipts))

    private fun data(receipt: JsonObject): JsonObject? {
        val root = receipt["result"] as? JsonObject ?: return null
        return (root["data"] as? JsonObject) ?: root
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
