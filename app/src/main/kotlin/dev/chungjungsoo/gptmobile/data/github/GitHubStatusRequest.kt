package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Exact short status intents only: an audit or a repair keeps the full engineering workflow. */
internal object GitHubStatusRequest {
    /** Health includes recent failed runs; a short status request keeps its smaller read catalog. */
    fun requiredOperations(task: String): Set<String> = linkedSetOf("github_context", "github_pr").apply {
        if (health(task)) add("github_ci")
    }

    data class DeferredRead(val call: ProviderEvent.ToolCall, val notBefore: Long)

    /** Base reads happen first; remaining accepted calls can follow pinned pages or health obligations. */
    fun nextCall(tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, now: Long = System.currentTimeMillis(), epoch: Long? = null, task: String = "status", acceptedRepository: String? = null, remainingCalls: Int? = null, acceptedCriteria: List<String>? = null, protectLastPages: Boolean = true, observeCandidate: (ProviderEvent.ToolCall) -> Unit = {}, onDeferred: (DeferredRead) -> Unit = {}): ProviderEvent.ToolCall? {
        val currentCriteria = requirements(task)
        val accepted = acceptedCriteria ?: currentCriteria
        // A resumed task may retain only a subset of the original contract.
        // Do not spend its allowance on unrelated observations.
        if (accepted.none { it in currentCriteria }) return null
        val needsChecks = currentCriteria[2] in accepted
        val needsCommitsAndPulls = currentCriteria[1] in accepted
        val needsReviews = REVIEWS_REQUIREMENT in accepted
        val contextTool = tools.firstOrNull { it.modelVisible && GitHubOperationTool.operationName(it.name) == "github_context" }
        val selectedReceipts = GitHubStatusEvidence.selected(receipts, acceptedRepository, contextTool?.name)
        fun fresh(receipt: JsonObject) = GitHubStatusEvidence.fresh(receipt, now, epoch)
        fun retainedAttemptIdentity(receipt: JsonObject): Boolean {
            val observed = (receipt["observed_at_ms"] as? JsonPrimitive)?.longOrNull ?: return false
            // Trust and scope survive evidence expiry only for counting attempts.
            // Current observations still require fresh(receipt).
            return observed in 1..now && GitHubStatusEvidence.fresh(receipt, observed, epoch)
        }
        fun connection(name: String) = name.substringAfter("__", "")
        fun sameOperation(left: String, right: String) = GitHubOperationTool.operationName(left) == GitHubOperationTool.operationName(right) && connection(left) == connection(right)
        val context = selectedReceipts.values.toList().asReversed().firstNotNullOfOrNull { receipt ->
            val name = (receipt["tool"] as? JsonPrimitive)?.content.orEmpty()
            if (contextTool == null || !sameOperation(name, contextTool.name) || (receipt["arguments"] as? JsonObject)?.get("action") != JsonPrimitive("status") || receipt["success"] != JsonPrimitive(true) || !fresh(receipt)) return@firstNotNullOfOrNull null
            GitHubStatusEvidence.data(receipt)
        }
        // A valid-looking SHA alone does not establish that the status body belongs
        // to the selected repository. Match the acceptance check before spending
        // calls on dependent checks, commits and branch policy.
        val repositoryMatches = GitHubStatusEvidence.matchesRepository(context, acceptedRepository)
        val head = (context?.get("commit_sha") as? JsonPrimitive)?.contentOrNull?.takeIf { repositoryMatches && it.matches(Regex("[a-fA-F0-9]{40}")) }
        val branch = (context?.get("branch") as? JsonPrimitive)?.contentOrNull?.takeIf { repositoryMatches && it.isNotBlank() }
        val inventory by lazy { head?.takeIf { needsChecks }?.let { GitHubStatusEvidence.checks(selectedReceipts, it, now, epoch) } }
        fun call(operation: String, arguments: JsonObject, afterReceiptId: String? = null, retainAttemptIdentity: Boolean = false): ProviderEvent.ToolCall? {
            val family = tools.filter {
                it.modelVisible &&
                    GitHubOperationTool.operationName(it.name) == operation &&
                    (contextTool == null || connection(it.name) == connection(contextTool.name))
            }
            val executable = family.firstOrNull { ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty() }
            val tool = executable ?: family.singleOrNull() ?: return null
            val action = (arguments["action"] as? JsonPrimitive)?.content.orEmpty()
            val reviewOnly = operation == "github_pr" && action == "context" && arguments["include_health"] == JsonPrimitive(true)
            fun reviewed(receipt: JsonObject) = GitHubStatusEvidence.hasReviewDecision(
                GitHubStatusEvidence.data(receipt),
                (arguments["expected_head_sha"] as? JsonPrimitive)?.content.orEmpty(),
                (arguments["expected_base_sha"] as? JsonPrimitive)?.content.orEmpty()
            )
            val candidates = if (afterReceiptId == null) selectedReceipts.values else selectedReceipts.entries.dropWhile { it.key != afterReceiptId }.map { it.value }

            // A cached observation without a usable source time is an attempt,
            // never current evidence. Repeating its original read can return
            // the same cache entry until the user's entire allowance is spent.
            fun unusableClock(row: JsonObject): Boolean {
                val at = (row["observed_at_ms"] as? JsonPrimitive)?.longOrNull
                return row["trusted"] == JsonPrimitive(true) &&
                    row["verification_eligible"] != JsonPrimitive(false) &&
                    (epoch == null || row["epoch"] == JsonPrimitive(epoch)) &&
                    (at == null || at !in 1..now || now - at > GitHubEvidencePolicy.MAX_AGE_MS && GitHubEvidenceOrigin.of(row) == "CACHED")
            }
            val attempts = candidates.filter {
                sameOperation((it["tool"] as? JsonPrimitive)?.content.orEmpty(), tool.name) &&
                    (operation != "github_pr" || action != "list" || GitHubStatusEvidence.matchesOpenPullQuery(it["arguments"] as? JsonObject)) &&
                    (
                        fresh(it) ||
                            unusableClock(it) ||
                            (retainAttemptIdentity && retainedAttemptIdentity(it)) ||
                            it["success"] == JsonPrimitive(false) &&
                            it["verification_eligible"] != JsonPrimitive(false) &&
                            (epoch == null || it["epoch"] == JsonPrimitive(epoch)) &&
                            (it["observed_at_ms"] as? JsonPrimitive)?.longOrNull?.let { at -> at > 0 && now - at in 0..GitHubEvidencePolicy.MAX_AGE_MS } == true
                        ) &&
                    arguments.all { (key, value) ->
                        val actual = (it["arguments"] as? JsonObject)?.get(key)
                        when (key) {
                            "response_detail" -> true
                            "verify_live" -> reviewOnly || actual == value
                            "include_checks" -> actual == value || reviewOnly && it["success"] == JsonPrimitive(true) && reviewed(it)
                            "per_page" -> if (action == "checks") {
                                (actual ?: GitHubStatusEvidence.data(it)?.get("per_page") ?: JsonPrimitive(100)) == value
                            } else {
                                action != "list" || !health(task) || actual == value || GitHubStatusEvidence.data(it)?.get("has_more") == JsonPrimitive(false)
                            }
                            "page" -> (actual ?: JsonPrimitive(1)) == value
                            "state" -> (actual ?: JsonPrimitive("open")) == value
                            else -> actual == value
                        }
                    }
            }
            var retryAt: Long? = null
            var forceLive = false
            if (attempts.isNotEmpty()) {
                val last = attempts.last()
                val retryable = GitHubTransportRecovery.retryable(last) ||
                    last["error_code"] in setOf("NETWORK_ERROR", "HTTP_502", "HTTP_503", "HTTP_504", "TOOL_TIMEOUT").map(::JsonPrimitive)
                retryAt = GitHubTransportRecovery.retryAt(last)?.takeIf { it > now }
                val successful = attempts.filter { it["success"] == JsonPrimitive(true) }
                fun truncated(receipt: JsonObject) = receipt["success"] == JsonPrimitive(true) &&
                    (
                        (receipt["result"] as? JsonObject)?.get("observationTruncated") == JsonPrimitive(true) ||
                            GitHubStatusEvidence.data(receipt)?.get("observationTruncated") == JsonPrimitive(true)
                        )
                // Transport success alone does not establish an observation. A compact
                // response can omit the fields required by the status evaluator.
                val missingStatusIdentity = action == "status" &&
                    acceptedRepository != null &&
                    last["success"] == JsonPrimitive(true) &&
                    (!repositoryMatches || health(task) && (head == null || branch == null))
                val incompleteRead = last["success"] == JsonPrimitive(true) &&
                    incompleteObservation(operation, action, last, head, branch, needsReviews)
                // A second compact read with the same arguments can return the cached UNKNOWN
                // decision. Spend the single recovery on a live read of the same PR and revisions.
                val incompleteReview = reviewOnly && last["success"] == JsonPrimitive(true) && (!reviewed(last) || truncated(last))
                if (unusableClock(last) || missingStatusIdentity || incompleteRead || incompleteReview) {
                    if (last["success"] != JsonPrimitive(true) ||
                        (last["arguments"] as? JsonObject)?.get("verify_live") == JsonPrimitive(true) ||
                        last["remote_mutation"] == JsonPrimitive(true) ||
                        last["requires_reconciliation"] == JsonPrimitive(true) ||
                        (last["execution"] as? JsonObject)?.get("requires_reconciliation") == JsonPrimitive(true)
                    ) {
                        return null
                    }
                    forceLive = true
                }
                val truncatedSource = truncated(last)
                // A previous successful page cannot consume the one recovery
                // attempt for a subsequent truncated refresh at the same offset.
                val refreshedPage = action == "checks" &&
                    truncatedSource &&
                    attempts.size == 2 &&
                    attempts.first()["success"] == JsonPrimitive(true) &&
                    !truncated(attempts.first())
                if (attempts.size >= 2 && !refreshedPage) return null
                val incompleteChecks = action == "checks" &&
                    head != null &&
                    arguments["page"] == JsonPrimitive(1) &&
                    successful.isNotEmpty() &&
                    inventory?.let {
                        it.receiptIds.size == 1 && !it.accounted && it.nextPage == null
                    } == true
                val workflowUnavailable = action == "status" &&
                    successful.lastOrNull()?.let(GitHubStatusEvidence::data)
                        ?.get("status_availability")?.let { it as? JsonObject }?.get("latest_workflow") == JsonPrimitive("Workflow read was unavailable")
                val recoverableObservation = forceLive || truncatedSource || incompleteChecks || workflowUnavailable
                if (!recoverableObservation && (successful.isNotEmpty() || !retryable)) return null
            }
            if (executable == null) {
                // An action-projected schema can temporarily hide checks,
                // commits or branch policy even though its connection is admitted.
                val selector = ((tool.inputSchema["properties"] as? JsonObject)?.get("action") as? JsonObject)?.get("enum") as? JsonArray
                if (selector?.size != 1 || !tool.description.startsWith("$operation action=")) return null
                val directory = tools.singleOrNull { it.modelVisible && it.name == GitHubAuthorizedCatalog.TOOL } ?: return null
                val full = GitHubOperationTool.definition(operation, tool.name)
                val projected = dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.project(full, action) ?: return null
                if (ToolArgumentValidator.errors(arguments, projected.inputSchema).isNotEmpty()) return null
                val acquire = buildJsonObject {
                    put("names", JsonArray(listOf(JsonPrimitive(tool.name))))
                    put("action", action)
                    put("catalog_only", true)
                }
                if (ToolArgumentValidator.errors(acquire, directory.inputSchema).isNotEmpty() ||
                    // A later page can need a contract displaced by an independent read.
                    // Suppress duplicate discovery only since the page that issued this continuation.
                    candidates.any { it["tool"] == JsonPrimitive(directory.name) && it["arguments"] == acquire && it["verification_eligible"] != JsonPrimitive(false) }
                ) {
                    return null
                }
                return ProviderEvent.ToolCall("status-discovery-$action-${receipts.size}", directory.name, acquire)
            }
            val selectedArguments = buildJsonObject {
                arguments.forEach { (key, value) -> put(key, value) }
                if ((tool.inputSchema["properties"] as? JsonObject)?.containsKey("response_detail") == true) put("response_detail", "compact")
                if (forceLive) put("verify_live", true)
            }
            if (forceLive && ToolArgumentValidator.errors(selectedArguments, tool.inputSchema).isNotEmpty()) return null
            val next = ProviderEvent.ToolCall(
                "status-$action-${receipts.size}" + if (attempts.isEmpty()) "" else "-recovery",
                tool.name,
                selectedArguments
            )
            if (retryAt == null) return next
            onDeferred(DeferredRead(next, retryAt))
            return null
        }
        call("github_context", buildJsonObject { put("action", "status") })?.let { return it }
        // A retained page can have a smaller effective size than the default.
        // Keep its contiguous inventory and spend the next call on its exact
        // continuation, never a redundant first page at a different offset.
        if (head != null && needsChecks && inventory?.accounted != true && inventory?.nextPage == null) {
            val scopedChecks = selectedReceipts.values.filter { row ->
                contextTool != null &&
                    sameOperation((row["tool"] as? JsonPrimitive)?.content.orEmpty(), contextTool.name) &&
                    GitHubStatusEvidence.operation(row, "github_context", "checks") &&
                    fresh(row)
            }
            val lastCheck = scopedChecks.lastOrNull()
            val lastArgs = lastCheck?.get("arguments") as? JsonObject
            val lastData = lastCheck?.let(GitHubStatusEvidence::data)
            if (lastCheck?.get("error_code") == JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE") &&
                lastCheck["success"] == JsonPrimitive(false) &&
                lastArgs != null &&
                lastData != null &&
                GitHubStatusEvidence.changedCheckHead(lastArgs, lastData) == head &&
                scopedChecks.none { row ->
                    val args = row["arguments"] as? JsonObject
                    args?.get("commit_sha") == JsonPrimitive(head) && args["verify_live"] == JsonPrimitive(true) && (args["page"] ?: JsonPrimitive(1)) == JsonPrimitive(1)
                }
            ) {
                call(
                    "github_context",
                    buildJsonObject {
                        put("action", "checks")
                        put("commit_sha", head)
                        put("per_page", 100)
                        put("page", 1)
                        put("verify_live", true)
                    }
                )?.let { return it }
            }
            call(
                "github_context",
                buildJsonObject {
                    put("action", "checks")
                    put("commit_sha", head)
                    put("per_page", 100)
                    put("page", 1)
                }
            )?.let { return it }
        }
        fun subsequentCheckPage(): ProviderEvent.ToolCall? {
            val checks = inventory ?: return null
            val page = checks.nextPage ?: return null
            return call(
                "github_context",
                buildJsonObject {
                    put("action", "checks")
                    put("commit_sha", head)
                    put("per_page", checks.perPage ?: 100)
                    put("page", page)
                },
                afterReceiptId = checks.receiptIds.lastOrNull()
            )
        }
        fun independentRead(): Pair<ProviderEvent.ToolCall, String>? {
            if (needsCommitsAndPulls || needsReviews) {
                call(
                    "github_pr",
                    buildJsonObject {
                        put("action", "list")
                        put("state", "open")
                        put("per_page", if (health(task)) 100 else 5)
                        put("page", 1)
                    }
                )?.let { return it to if (needsCommitsAndPulls) currentCriteria[1] else REVIEWS_REQUIREMENT }
            }
            if (head != null && needsCommitsAndPulls) {
                call(
                    "github_context",
                    buildJsonObject {
                        put("action", "commits")
                        put("commit_sha", head)
                        put("per_page", 5)
                    }
                )?.let { return it to currentCriteria[1] }
            }
            if (head != null && branch != null && POLICY_REQUIREMENT in accepted) {
                call(
                    "github_context",
                    buildJsonObject {
                        put("action", "branch")
                        put("branch", branch)
                    }
                )?.let { return it to POLICY_REQUIREMENT }
            }
            if (head != null && branch != null && FAILURES_REQUIREMENT in accepted) {
                call(
                    "github_ci",
                    buildJsonObject {
                        put("action", "runs")
                        put("branch", branch)
                        put("status", "failure")
                        put("per_page", 5)
                    }
                )?.let { return it to FAILURES_REQUIREMENT }
            }
            return null
        }
        val independent = independentRead()
        val reviews = if (needsReviews && head != null && branch != null) GitHubStatusEvidence.reviews(selectedReceipts, now, epoch) else null
        val liveReviewInventory = reviews != null &&
            GitHubStatusEvidence.openPullPages(selectedReceipts, now, epoch).values.any {
                (it["arguments"] as? JsonObject)?.get("verify_live") == JsonPrimitive(true)
            }
        fun refreshChangedReviewInventory(): ProviderEvent.ToolCall? {
            if (REVIEWS_REQUIREMENT !in accepted || reviews?.pending.isNullOrEmpty()) return null
            val moved = selectedReceipts.entries.filter { (_, receipt) ->
                val arguments = receipt["arguments"] as? JsonObject
                val name = (receipt["tool"] as? JsonPrimitive)?.content.orEmpty()
                val rejected = receipt["success"] == JsonPrimitive(false) &&
                    receipt["error_code"] in setOf(JsonPrimitive("GITHUB_PR_HEAD_CHANGED"), JsonPrimitive("EVIDENCE_REVISION_MISMATCH"))
                val observed = if (receipt["success"] == JsonPrimitive(true)) GitHubStatusEvidence.data(receipt) else null
                val metadata = observed?.get("pull_request") as? JsonObject
                val movedInResponse = metadata != null &&
                    metadata["number"] == arguments?.get("pull_number") &&
                    GitHubStatusEvidence.changedReviewPair(
                        observed,
                        (arguments?.get("expected_head_sha") as? JsonPrimitive)?.content.orEmpty(),
                        (arguments?.get("expected_base_sha") as? JsonPrimitive)?.content.orEmpty()
                    )
                retainedAttemptIdentity(receipt) &&
                    (rejected || movedInResponse) &&
                    GitHubOperationTool.operationName(name) == "github_pr" &&
                    connection(name) == connection(contextTool?.name.orEmpty()) &&
                    arguments?.get("action") == JsonPrimitive("context") &&
                    arguments["include_health"] == JsonPrimitive(true) &&
                    arguments["include_files"] == JsonPrimitive(false) &&
                    arguments["include_checks"] == JsonPrimitive(false)
            }
            val currentPairFailure = moved.lastOrNull { (_, receipt) ->
                val arguments = receipt["arguments"] as? JsonObject
                fresh(receipt) &&
                    reviews.pending.any {
                        arguments?.get("pull_number") == JsonPrimitive(it.number) &&
                            arguments["expected_head_sha"] == JsonPrimitive(it.head) &&
                            arguments["expected_base_sha"] == JsonPrimitive(it.base)
                    }
            }
            val number = (currentPairFailure?.value?.get("arguments") as? JsonObject)?.get("pull_number") ?: return null
            // A race on one PR does not spend another PR's recovery. Preserve
            // the first attempt identity per PR even past the freshness window.
            // Bound total refreshes and never chase the same moving PR twice.
            val firstFailures = moved.distinctBy { (_, row) -> (row["arguments"] as? JsonObject)?.get("pull_number") }
            val first = firstFailures.take(3).firstOrNull { (_, row) -> (row["arguments"] as? JsonObject)?.get("pull_number") == number } ?: return null
            return call(
                "github_pr",
                buildJsonObject {
                    put("action", "list")
                    put("state", "open")
                    put("per_page", 100)
                    put("page", 1)
                    put("verify_live", true)
                },
                afterReceiptId = first.key,
                retainAttemptIdentity = true
            )
        }
        fun reviewCall(pull: GitHubStatusEvidence.PendingReview) = call(
            "github_pr",
            buildJsonObject {
                put("action", "context")
                put("pull_number", pull.number)
                put("expected_head_sha", pull.head)
                put("expected_base_sha", pull.base)
                put("include_health", true)
                put("include_files", false)
                put("include_checks", false)
                if (liveReviewInventory) put("verify_live", true)
            }
        )
        fun affordableReviews(): ProviderEvent.ToolCall? {
            if (REVIEWS_REQUIREMENT !in accepted || independent != null) return null
            val allowance = remainingCalls ?: return null
            val checkReads = inventory?.minimumRemainingPageReads ?: return null
            val reviewReads = reviews?.minimumRemainingReads ?: return null
            if (reviewReads !in 1..allowance || reviewReads >= checkReads || reviewReads.toLong() + checkReads <= allowance) return null
            // A blocked/cooling-down member cannot make the cohort finishable. Schema
            // discovery uses one additional call and never counts as an observed review.
            val candidates = reviews.pending.map { reviewCall(it) ?: return null }
            val candidate = candidates.first()
            val minimumReads = reviewReads + if (candidates.any { it.name == GitHubAuthorizedCatalog.TOOL }) 1 else 0
            if (minimumReads > allowance || minimumReads >= checkReads) return null
            return candidate
        }
        val preferredReview = affordableReviews()
        // Do not spend the entire health allowance on one inventory while accepted
        // independent observations or a cheaper complete review scope are still ready.
        // A checks-only scope keeps its last affordable page protection.
        if (remainingCalls != null &&
            remainingCalls > 0 &&
            remainingCalls == inventory?.minimumRemainingPageReads &&
            currentCriteria[2] in accepted &&
            (!health(task) || independent?.second !in accepted) &&
            preferredReview == null
        ) {
            subsequentCheckPage()?.let { candidate ->
                observeCandidate(candidate)
                if (protectLastPages) return candidate
            }
        }
        independent?.let { return it.first }
        refreshChangedReviewInventory()?.let { return it }
        // Accepted health obligations are ordinary plan work, including when
        // experimental check-page protection is in shadow mode or disabled.
        preferredReview?.let { return it }
        subsequentCheckPage()?.let { return it }
        if (!needsReviews || head == null || branch == null) return null
        // Use only observed PR identities and revision leases, including bounded
        // inventories whose full review coverage cannot yet be established.
        reviews?.pending?.firstNotNullOfOrNull(::reviewCall)?.let { return it }
        val pullPages = GitHubStatusEvidence.openPullPages(selectedReceipts, now, epoch)
        val pulls = pullPages.values
        val lastPullPage = pulls.mapNotNull { receipt -> GitHubStatusEvidence.data(receipt)?.let { receipt to it } }.maxByOrNull { (_, data) -> (data["page"] as? JsonPrimitive)?.intOrNull ?: 1 }
        if (lastPullPage?.second?.get("has_more") == JsonPrimitive(true)) {
            val page = (lastPullPage.second["page"] as? JsonPrimitive)?.intOrNull ?: 1
            call(
                "github_pr",
                buildJsonObject {
                    put("action", "list")
                    put("state", "open")
                    put("per_page", 100)
                    put("page", page + 1)
                },
                afterReceiptId = pullPages.keys.firstOrNull()
            )?.let { return it }
        }
        return null
    }

    /**
     * A long collection ends with one last look at the branch. An unchanged head confirms every page that was
     * pinned to it. A moved head needs the whole inventory again, so without that allowance the finished
     * snapshot is reported with its own observation window instead.
     */
    fun confirmHead(tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, now: Long, epoch: Long, acceptedRepository: String?, remainingCalls: Int?): ProviderEvent.ToolCall? {
        val tool = tools.firstOrNull { it.modelVisible && GitHubOperationTool.operationName(it.name) == "github_context" } ?: return null
        val selected = GitHubStatusEvidence.selected(receipts, acceptedRepository, tool.name)
        val status = selected.values.lastOrNull { GitHubStatusEvidence.operation(it, "github_context", "status") } ?: return null
        if (!GitHubStatusEvidence.fresh(status, now, epoch) || !GitHubCollectionWindow.aged(status, now)) return null
        val head = (GitHubStatusEvidence.data(status)?.get("commit_sha") as? JsonPrimitive)?.contentOrNull ?: return null
        val checks = GitHubStatusEvidence.checks(selected, head, now, epoch)
        if (!checks.accounted || remainingCalls != null && remainingCalls <= selected.size) return null
        val properties = tool.inputSchema["properties"] as? JsonObject
        val arguments = buildJsonObject {
            put("action", "status")
            if (properties?.containsKey("response_detail") == true) put("response_detail", "compact")
            if (properties?.containsKey("verify_live") == true) put("verify_live", true)
        }
        if (ToolArgumentValidator.errors(arguments, tool.inputSchema).isNotEmpty()) return null
        return ProviderEvent.ToolCall("status-confirm-${receipts.size}", tool.name, arguments)
    }

    /**
     * Check only the fields used by the status acceptance evaluator. A malformed
     * successful read gets one live refresh through the existing read admission
     * path. Unknown policy remains unknown and is never inferred from a refresh.
     */
    private fun incompleteObservation(operation: String, action: String, receipt: JsonObject, head: String?, branch: String?, needsReviews: Boolean): Boolean {
        val data = GitHubStatusEvidence.data(receipt) ?: return action in setOf("commits", "list", "branch", "runs")
        val inventoryRead = (operation to action) in setOf("github_context" to "commits", "github_context" to "branch", "github_pr" to "list", "github_ci" to "runs")
        val envelope = receipt["result"] as? JsonObject
        // "complete": false beside another page describes the length of the history, not a damaged page.
        // Reading the same five rows again cannot change it.
        val incomplete = listOfNotNull(data, envelope).any {
            it["complete"] == JsonPrimitive(false) &&
                it["has_more"] != JsonPrimitive(true) ||
                it["pagination_inconsistent"] == JsonPrimitive(true) ||
                it["observationTruncated"] == JsonPrimitive(true)
        }
        if (inventoryRead && incomplete) return true
        fun intact(rows: JsonArray?): Boolean = rows != null &&
            (data["returned"] as? JsonPrimitive)?.intOrNull?.let { it == rows.size } != false &&
            rows.all { it is JsonObject }
        return when (operation to action) {
            "github_context" to "commits" -> data["commit_sha"] != JsonPrimitive(head.orEmpty()) ||
                !intact(data["items"] as? JsonArray) ||
                (data["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any {
                    (it["sha"] as? JsonPrimitive)?.contentOrNull?.matches(Regex("[a-fA-F0-9]{40}")) != true
                }
            "github_context" to "branch" -> {
                val details = data["branch"] as? JsonObject
                details?.get("name") != JsonPrimitive(branch.orEmpty()) ||
                    (details?.get("commit") as? JsonObject)?.get("sha") != JsonPrimitive(head.orEmpty())
            }
            "github_pr" to "list" -> {
                val rows = (data["items"] ?: data["pull_requests"]) as? JsonArray
                if (!intact(rows)) {
                    true
                } else {
                    needsReviews &&
                        rows.orEmpty().filterIsInstance<JsonObject>().any { row ->
                            val number = (row["number"] as? JsonPrimitive)?.intOrNull
                            val headSha = ((row["head"] as? JsonObject)?.get("sha") as? JsonPrimitive)?.contentOrNull
                            val baseSha = ((row["base"] as? JsonObject)?.get("sha") as? JsonPrimitive)?.contentOrNull
                            number == null ||
                                number <= 0 ||
                                headSha?.matches(Regex("[a-fA-F0-9]{40}")) != true ||
                                baseSha?.matches(Regex("[a-fA-F0-9]{40}")) != true
                        }
                }
            }
            "github_ci" to "runs" -> !intact(data["workflow_runs"] as? JsonArray)
            else -> false
        }
    }

    /** Retain the next authorized read without consuming a call or extending its ceiling. */
    fun checkpoint(tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, now: Long, epoch: Long, task: String, acceptedRepository: String?, report: JsonObject, budget: JsonObject, protectLastPages: Boolean = true, compareProofPlan: Boolean = true): JsonObject {
        var proofCandidate: ProviderEvent.ToolCall? = null
        var deferred: DeferredRead? = null
        val remaining = (budget["remaining_calls"] as? JsonPrimitive)?.intOrNull
        val criteria = (report["requirements"] as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull { (it["requirement"] as? JsonPrimitive)?.contentOrNull }
        val ready = nextCall(tools, receipts, now, epoch, task, acceptedRepository, remaining, criteria, protectLastPages, { proofCandidate = it }) { candidate ->
            if (candidate.notBefore < (deferred?.notBefore ?: Long.MAX_VALUE)) deferred = candidate
        }
        val waiting = deferred.takeIf { ready == null }
        val next = ready ?: waiting?.call
        val complete = report["completion_verified"] == JsonPrimitive(true)
        val coverage = (report["status_coverage"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val knownObservations = setOf(
            "Selected branch and current commit",
            "Recent commits",
            "Open pull requests (draft/ready)",
            "Checks and statuses for the current commit",
            "Latest workflow",
            "Required-check policy",
            "Recent failures",
            "Outstanding review decisions"
        )
        val missingObservations = coverage.filter { it["observed"] != JsonPrimitive(true) }
            .mapNotNull { (it["item"] as? JsonPrimitive)?.contentOrNull?.takeIf(knownObservations::contains) }
            .distinct()
        val policy = coverage.firstOrNull { it["item"] == JsonPrimitive("Required-check policy") && it["observed"] != JsonPrimitive(true) }
        val policyAccessRequired = policy != null &&
            listOf("branch_protection_observation", "branch_rules_observation").any {
                policy[it] in setOf(JsonPrimitive("ACCESS_DENIED"), JsonPrimitive("NOT_FOUND_OR_INACCESSIBLE"))
            }
        val contextTool = tools.firstOrNull { it.modelVisible && GitHubOperationTool.operationName(it.name) == "github_context" }
        val selectedReceipts = GitHubStatusEvidence.selected(receipts, acceptedRepository, contextTool?.name)
        val selectedHead = selectedReceipts.values.lastOrNull {
            GitHubStatusEvidence.operation(it, "github_context", "status") && it["success"] == JsonPrimitive(true) && GitHubStatusEvidence.fresh(it, now, epoch)
        }?.let(GitHubStatusEvidence::data)?.get("commit_sha") as? JsonPrimitive
        val checkInventory = selectedHead?.content?.let { GitHubStatusEvidence.checks(selectedReceipts, it, now, epoch) }
        val checkBlocker = if (selectedHead != null && checkInventory != null) GitHubStatusEvidence.checkBlocker(selectedReceipts, selectedHead.content, now, epoch, checkInventory) else null
        val onlyChecksMissing = missingObservations == listOf("Checks and statuses for the current commit")
        val onlyReviewsMissing = missingObservations == listOf("Outstanding review decisions")
        val deadlineReached = budget["stop_reason"] == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")
        val code = when {
            complete -> "STATUS_OBSERVATIONS_COMPLETE"
            deadlineReached -> "ACCEPTED_TASK_DEADLINE_REACHED"
            remaining == 0 -> "TOOL_BUDGET_EXHAUSTED"
            waiting != null -> "GITHUB_TRANSPORT_WAIT"
            next != null -> "STATUS_READ_PENDING"
            onlyChecksMissing && checkBlocker != null && checkBlocker != "NONE" -> checkBlocker
            else -> "STATUS_OBSERVATION_UNAVAILABLE"
        }
        return buildJsonObject {
            put("schema", "github.status-checkpoint.v1")
            proofCandidate?.takeIf { compareProofPlan }?.let { candidate ->
                fun fingerprint(call: ProviderEvent.ToolCall) = GitHubEvidenceBook.digest(call.name + "\u0000" + call.arguments.toString())
                put(
                    "proof_scheduling",
                    buildJsonObject {
                        put("mode", if (protectLastPages) "READ_ONLY_COHORT" else "SHADOW")
                        put("candidate_read_hash", fingerprint(candidate))
                        next?.let { put("selected_read_hash", fingerprint(it)) }
                        put("selected_candidate", next?.let { it.name == candidate.name && it.arguments == candidate.arguments } == true)
                        put("dispatch_observed", false)
                    }
                )
            }
            put("stage_budget", budget)
            val checkCost = ((report["check_inventory"] as? JsonObject)?.get("minimum_remaining_page_reads") as? JsonPrimitive)?.intOrNull
            if (!complete && checkCost != null && checkCost > 0) {
                put("minimum_check_page_reads", checkCost)
                remaining?.let { put("check_page_allowance_shortfall", (checkCost - it).coerceAtLeast(0)) }
            }
            put("read_only", true)
            checkBlocker?.let { put("check_observation_blocker", it) }
            put("plan_complete", complete)
            if (!complete && missingObservations.isNotEmpty()) {
                put("missing_observations", JsonArray(missingObservations.map(::JsonPrimitive)))
            }
            put("remaining_requirement_ids", JsonArray((report["remaining_requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { it["id"] }))
            policy?.let { observation ->
                put("policy_observation", JsonObject(observation.filterKeys { it in setOf("item", "observed", "reason", "receipt_ids", "branch_protection_observation", "branch_rules_observation", "branch_protection_http_status", "branch_rules_http_status") }))
            }
            next?.let { call ->
                put(
                    "next_read",
                    buildJsonObject {
                        put("tool", call.name)
                        put("arguments", call.arguments)
                        put("requires_new_allowance", remaining == 0)
                        if (deadlineReached) put("requires_new_time_window", true)
                        waiting?.let { put("retry_not_before_ms", it.notBefore) }
                    }
                )
            }
            put(
                "stop_reason",
                buildJsonObject {
                    put("code", code)
                    put("source", "STATUS_READ_PLAN")
                    put(
                        "recovery_action",
                        when {
                            complete -> "NONE"
                            deadlineReached -> "AUTHORIZE_NEW_TIME_WINDOW"
                            code == "TOOL_BUDGET_EXHAUSTED" -> "REVIEW_REMAINING_SCOPE_AND_BUDGET"
                            waiting != null -> "RESUME_AFTER_TRANSPORT_COOLDOWN"
                            next != null -> "RESUME_UNVERIFIED_REQUIREMENTS"
                            code == "CHECK_MEMBERSHIP_CHANGED" -> "RESTART_BOUNDED_SAME_QUERY"
                            code == "CHECK_TRAVERSAL_INCOMPLETE" -> "RESUME_OR_RESTART_PINNED_TRAVERSAL"
                            code == "CHECK_ACCESS_DENIED" -> "REFRESH_REPOSITORY_ACCESS"
                            code == "CHECK_READ_FAILED" -> "INSPECT_RETAINED_READ_FAILURE"
                            code == "CHECK_OBSERVATION_UNAVAILABLE" -> "ACQUIRE_AUTHORIZED_CHECK_SCHEMA"
                            code == "CHECKS_ABSENT" -> "REPORT_OBSERVED_CHECK_ABSENCE"
                            policyAccessRequired -> "REFRESH_REPOSITORY_ACCESS"
                            else -> "RESOLVE_CAPABILITY_PREREQUISITE"
                        }
                    )
                    if (deadlineReached || next == null && (policyAccessRequired || onlyReviewsMissing)) put("automatic_retry_allowed", false)
                    put(
                        "detail",
                        (
                            when (code) {
                                "ACCEPTED_TASK_DEADLINE_REACHED" -> "The accepted time window ended. The remaining observations and unused call allowance are saved. Continuing requires a new time window."
                                "TOOL_BUDGET_EXHAUSTED" -> "The accepted tool allowance is exhausted. The next read and unmet criteria are retained; further reads require a new allowance."
                                "GITHUB_TRANSPORT_WAIT" -> "A read is waiting for its recorded transport retry time. Its exact arguments and the unfinished criteria are saved."
                                "STATUS_READ_PENDING" -> "An authorized read remains in the status plan. Completed observations and their exact revisions are retained."
                                "CHECK_MEMBERSHIP_CHANGED" -> "The check membership changed during pagination. Earlier offsets cannot establish a complete inventory. Retain the exact revision and query, and use the bounded live restart; if that recovery was already attempted, preserve the partial result for an explicit later refresh."
                                "CHECK_TRAVERSAL_INCOMPLETE" -> "The check traversal has missing, inconsistent or unfinished pages. Retain its exact revision, page size and filters; finish the issued continuation or perform the bounded restart before claiming complete coverage. No permission denial was observed."
                                "CHECK_ACCESS_DENIED" -> "The checks endpoint returned an authentication or permission denial. Restore access for this selected connection before refreshing the same revision."
                                "CHECK_READ_FAILED" -> "The exact-head check read failed. Inspect its retained transport or endpoint failure; incomplete evidence does not establish missing permissions or absent checks."
                                "CHECK_OBSERVATION_UNAVAILABLE" -> "No complete exact-head check observation is available. Acquire the authorized checks action and inspect its current prerequisite before a new read; missing evidence does not establish a permission denial."
                                "CHECKS_ABSENT" -> "Both observed feeds are empty at the selected commit. No check jobs or legacy status contexts were reported; this absence does not establish passing validation or merge readiness."
                                "STATUS_OBSERVATION_UNAVAILABLE" -> (policy?.get("reason") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                                    ?: if (policyAccessRequired) {
                                        "The selected connection could not observe the complete required-check policy. Retain the observed policy source and restore access to the unavailable endpoint before refreshing this branch at its current head. Missing or inaccessible protection does not prove the absence of requirements; repeating the unchanged read does not close this gap."
                                    } else if (onlyReviewsMissing) {
                                        val pending = GitHubStatusEvidence.reviews(selectedReceipts, now, epoch)
                                        if (pending.minimumRemainingReads == null || pending.pending.isEmpty()) {
                                            "Refresh the complete open pull request list with head and base revisions before checking outstanding reviews."
                                        } else {
                                            val pulls = pending.pending.take(5).joinToString { "#${it.number}" } + if (pending.pending.size > 5) " and ${pending.pending.size - 5} more" else ""
                                            "Review decisions remain unknown for $pulls. Check pull request read access and refresh review health at the listed head and base revisions. Refresh the open pull request list first if either revision changed. Unknown review status cannot establish approval."
                                        }
                                    } else if (onlyChecksMissing) {
                                        "Refresh the checks for the same revision after inspecting the missing page, schema or recorded failure. Reuse the original query and its valid continuation to complete the check runs and commit statuses."
                                    } else {
                                        "No further authorized status read is available. Unobserved policy, checks or review decisions remain unknown; inspect the retained gaps and read failures."
                                    }
                                else -> "All accepted status observations are complete within their recorded scope."
                            }
                            ) + if (!complete && missingObservations.isNotEmpty()) {
                            " Missing observations: " + missingObservations.joinToString("; ") + "."
                        } else {
                            ""
                        }
                    )
                    remaining?.let { put("remaining_tool_calls", it) }
                    put("pending_continuations", if (next == null) 0 else 1)
                    put("pending_count_scope", "NEXT_READ_ONLY")
                }
            )
        }
    }

    fun budget(observed: JsonObject): JsonObject = JsonObject(
        observed + buildJsonObject {
            // Receipt-based status verification has no model/tool read reserve.
            // Preserve the accepted ceiling and observed counter verbatim.
            put("verification_reserve", 0)
            val remaining = (observed["remaining_calls"] as? JsonPrimitive)?.intOrNull
            val cleanup = (observed["cleanup_reserve"] as? JsonPrimitive)?.intOrNull ?: 0
            val canRead = remaining?.let { it > cleanup } ?: (observed["acquisition_allowed"] != JsonPrimitive(false))
            put("acquisition_allowed", canRead && observed["stop_reason"] != JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED"))
            put("allocation_policy", "READ_ONLY_STATUS_WITH_LOCAL_VERIFICATION")
        }
    )

    fun health(task: String): Boolean = matches(task) && Regex("(?i)\\b(?:health|required checks|recent failures|outstanding review decisions)\\b").containsMatchIn(GitHubTaskContinuity.request(task))

    const val POLICY_REQUIREMENT = "Inspect required-check policy for the selected branch without treating unavailable rules as no requirements"
    const val FAILURES_REQUIREMENT = "Report recent failed workflow runs for the selected branch with their observed scope"
    const val REVIEWS_REQUIREMENT = "Report outstanding review decisions for open pull requests at their observed head and base revisions"

    fun requirements(task: String): List<String> = listOf(
        "Identify the selected repository, branch and observed head revision",
        "Report recent commits and open pull requests with their observed scope",
        "Report exact-head check results and distinguish them from the latest workflow observation",
        "Identify unavailable checks and unknown required-check policy without claiming unverified health"
    ) + if (health(task)) listOf(POLICY_REQUIREMENT, FAILURES_REQUIREMENT, REVIEWS_REQUIREMENT) else emptyList()
    fun matches(text: String): Boolean {
        val request = GitHubTaskContinuity.request(text).lowercase(java.util.Locale.ROOT).trim().trimEnd('.', '?', '!').trim()
        return request in setOf(
            "status",
            "repo status",
            "status of repo",
            "status of the repo",
            "status of repository",
            "status of the repository",
            "repository status",
            "github status",
            "git status",
            "show status",
            "show repository status",
            "what is the repository status"
        ) ||
            scopedInspection(request) &&
            GitHubLookupRoute.from(request) == null
    }

    private fun scopedInspection(request: String): Boolean =
        Regex("^(?:please\\s+)?(?:inspect|examine|review|check|show|summari[sz]e)\\b").containsMatchIn(request) &&
            Regex("\\b(?:repo(?:sitory)?|github)\\b").containsMatchIn(request) &&
            Regex("\\b(?:status|current state|recent commits|latest checks|ci|open (?:prs|pull requests))\\b").containsMatchIn(request) &&
            !Regex("\\b(?:fix|repair|implement|rebuild|redesign|rewrite|upgrade|create|merge|publish|deploy|run|test|audit|source|code|diff|architecture|security|every|all features|issues|delete|remove|close|reopen|cancel|build|install|uninstall|enable|disable|configure|update|change|edit|add|enhance)\\b").containsMatchIn(request)

    fun isGreeting(text: String): Boolean = GitHubTaskContinuity.request(text).lowercase(java.util.Locale.ROOT).trimEnd('.', '?', '!').trim() in setOf("hi", "hello", "hey", "good morning", "good afternoon", "good evening")

    const val INSTRUCTION = "Status: read-only selected repo/branch, recent commits, open PRs and checks; pin all pages to selected repo and observed SHA. Health needs branch policy, recent failures and current PR review decisions. Keep call limits; missing/incomplete data stays partial. Do not read source, resume work, edit or poll. Separate latest workflow from required checks; unknown worktree/tests stay unknown."
    const val DETAIL_INSTRUCTION = "Keep continuation pages pinned to the same repository and commit. Do not read source, resume work, edit or poll. Distinguish the latest workflow from required checks and leave unknown worktree or test results unverified."
}
