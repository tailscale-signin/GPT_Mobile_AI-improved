package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A PR read follows its own observed head, independently of the selected workspace commit. */
internal object GitHubSelfTestPullReads {
    private val reads = setOf("headers", "context", "comments", "reviews", "threads")
    private val revision = Regex("[a-fA-F0-9]{40}")
    data class Selection(val row: JsonObject, val receipt: JsonObject)

    fun select(receipts: List<JsonObject>): Selection? {
        val selected = GitHubSelfTestPrerequisites.selected(receipts)
        val eligible = (selected?.receipts ?: receipts).withIndex().filter { (_, receipt) ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["success"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                receipt.text("tool").githubOperationFamily() == "github_pr"
        }.asReversed()
        val listed = eligible.flatMap { (index, receipt) ->
            if ((receipt["arguments"] as? JsonObject)?.text("action") != "list") return@flatMap emptyList()
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@flatMap emptyList()
            ((root["pull_requests"] ?: root["items"]) as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { row ->
                number(row["number"])?.let { Triple(index, receipt, JsonObject(row + ("number" to it))) }
            }
        }
        val pinned = selected != null && (selected.source["arguments"] as? JsonObject)?.get("commit_sha") == selected.head
        val initial = if (pinned) {
            // Prefer the verified context read that established this PR. A
            // later list or a larger PR number cannot change the suite target.
            val pin = requireNotNull(selected)
            eligible.asReversed().firstNotNullOfOrNull { (index, receipt) ->
                val row = detail(receipt) ?: return@firstNotNullOfOrNull null
                if (head(row) != pin.head || receipt.text("tool").substringAfter("__", "") != pin.source.text("tool").substringAfter("__", "")) return@firstNotNullOfOrNull null
                listed.firstOrNull { it.third["number"] == row["number"] && it.first <= index } ?: Triple(index, receipt, row)
            }
        } else {
            listed.filter { it.third.text("state") == "open" }
                .maxByOrNull { it.third.text("number").toInt() }
                ?: listed.firstOrNull()
                ?: eligible.firstNotNullOfOrNull { (index, receipt) -> detail(receipt)?.let { Triple(index, receipt, it) } }
        } ?: return null
        // Preserve the selected PR and connection. Only a newer observation of that
        // same resource can replace its head; an old list is not a revision lease.
        val latest = eligible.firstNotNullOfOrNull { (index, receipt) ->
            if (index < initial.first || !sameScope(receipt, initial.second) || !receipt.text("tool").githubReadFacadeMatches(initial.second.text("tool"))) return@firstNotNullOfOrNull null
            val row = if ((receipt["arguments"] as? JsonObject)?.text("action") == "list") {
                listed.firstOrNull { it.first == index && it.third["number"] == initial.third["number"] }?.third
            } else {
                detail(receipt)?.takeIf { it["number"] == initial.third["number"] }
            }
            row?.takeIf { head(it) != null }?.let {
                val state = it["state"] ?: initial.third["state"]
                Selection(if (state == null) it else JsonObject(it + ("state" to state)), receipt)
            }
        }
        return latest ?: Selection(initial.third, initial.second)
    }

    /** Ordinary review never changes a supplied revision pin. */
    fun recoverReview(tools: List<AgentToolDefinition>, receipts: List<JsonObject>): ProviderEvent.ToolCall? {
        val failed = receipts.lastOrNull { row ->
            row["trusted"] == JsonPrimitive(true) &&
                row["success"] == JsonPrimitive(false) &&
                row["verification_eligible"] != JsonPrimitive(false) &&
                row["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                row.text("tool").githubOperationFamily() == "github_pr" &&
                row.text("error_code") == "GITHUB_PR_HEAD_CHANGED" &&
                (row["arguments"] as? JsonObject)?.text("action") in reads
        } ?: return null
        val number = number((failed["arguments"] as? JsonObject)?.get("pull_number")) ?: return null
        val bound = receipts.filter { row ->
            sameScope(failed, row) && row.text("tool").githubReadFacadeMatches(failed.text("tool")) && (row["arguments"] as? JsonObject)?.get("pull_number") == number
        }
        val selected = select(bound) ?: Selection(JsonObject(mapOf("number" to number)), failed)
        return recover(tools, bound, selected, refreshSelfTestPin = false).firstOrNull()
    }

    fun recover(tools: List<AgentToolDefinition>, receipts: List<JsonObject>, selected: Selection?, refreshSelfTestPin: Boolean = true): List<ProviderEvent.ToolCall> {
        if (selected == null) return emptyList()
        val source = selected.receipt
        if (source.text("binding").isBlank() || source.text("repository").isBlank()) return emptyList()
        val number = selected.row["number"] ?: return emptyList()
        val connectionTools = tools.filter { it.modelVisible && it.name.githubReadFacadeMatches(source.text("tool")) }
        if (connectionTools.isEmpty()) return emptyList()
        val observations = receipts.filter { receipt ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                sameScope(receipt, source) &&
                receipt.text("tool").githubReadFacadeMatches(source.text("tool"))
        }
        return reads.mapNotNull { action ->
            val attempts = observations.filter {
                val args = it["arguments"] as? JsonObject
                args?.text("action") == action && args["pull_number"] == number && !it.text("call_id").startsWith("pr-head-refresh-")
            }
            val failed = attempts.lastOrNull() ?: return@mapNotNull null
            // Retry the original invocation identity under its current schema.
            // A same-connection header can update its lease, but cannot grant a
            // different connection or silently substitute a mutation contract.
            val tool = connectionTools.singleOrNull { it.name == failed.text("tool") } ?: return@mapNotNull null
            if (failed["success"] != JsonPrimitive(false) ||
                failed.text("error_code") != "GITHUB_PR_HEAD_CHANGED" ||
                GitHubEvidenceOrigin.unsettled(failed, null) ||
                GitHubActionIdentity.digest(failed) == null
            ) {
                return@mapNotNull null
            }
            val previous = failed["arguments"] as? JsonObject ?: return@mapNotNull null
            val expected = (previous["expected_head_sha"] as? JsonPrimitive)?.takeIf { it.isString && revision.matches(it.content) }
            if (expected != null &&
                (
                    !refreshSelfTestPin ||
                        !GitHubSelfTestReads.valid(tool, previous) ||
                        !GitHubAuthorizationBoundary.isReplayableRead(tool.name, previous) ||
                        setOf("view_cursor", "after", "cursor", "next_cursor").any { it in previous }
                    )
            ) {
                return@mapNotNull null
            }
            val key = GitHubEvidenceBook.digest("${source.text("binding")}|${source.text("repository")}|${tool.name}|$number|$action").take(24)
            val originalRetry = "pr-head-retry-$key"
            val priorRetries = attempts.filter { it.text("call_id").startsWith("pr-head-retry-") }
            // Older checkpoints can already contain a rejected page-one correction
            // followed by another rejection of the same pin on its queued page two.
            // One exact, previously issued file traversal can renew that lost sample.
            val issued = expected != null && refreshSelfTestPin && issuedFileSample(previous, failed, observations)
            val retryId = if (priorRetries.isEmpty()) {
                originalRetry
            } else {
                val prior = priorRetries.singleOrNull() ?: return@mapNotNull null
                if (!issued ||
                    !prior.text("call_id").startsWith(originalRetry) ||
                    prior.text("call_id").startsWith("$originalRetry-page") ||
                    prior["success"] != JsonPrimitive(false) ||
                    prior.text("error_code") != "GITHUB_PR_HEAD_CHANGED" ||
                    GitHubEvidenceOrigin.of(prior) != "LIVE" ||
                    GitHubEvidenceOrigin.unsettled(prior, null) ||
                    prior["arguments"] != JsonObject(previous + ("page" to JsonPrimitive(1)))
                ) {
                    return@mapNotNull null
                }
                "$originalRetry-page"
            }
            val current = head(selected.row)
            // A page rejection may be many minutes newer than the initial header.
            // Only a subsequent live observation can supply the replacement pin.
            val currentEnough = !issued &&
                !isFileContinuation(previous) ||
                observations.indexOfLast { it === source } > observations.indexOfLast { it === failed } &&
                GitHubEvidenceOrigin.of(source) == "LIVE"
            val call = if (expected == null) {
                recoverUnheadedContext(tool, observations, selected, failed, previous, "pr-head-retry-$key") ?: return@mapNotNull null
            } else if (currentEnough && current != null && !current.content.equals(expected.content, true)) {
                val restarted = previous.toMutableMap()
                for (field in listOf("page", "check_page")) {
                    if (field in previous) restarted[field] = JsonPrimitive(1)
                }
                ProviderEvent.ToolCall(retryId, tool.name, JsonObject(restarted + ("expected_head_sha" to current)))
            } else {
                val id = "pr-head-refresh-" + GitHubEvidenceBook.digest("${source.text("binding")}|${source.text("repository")}|${tool.name}|$number").take(24)
                val arguments = JsonObject(
                    previous.filterKeys { it in setOf("owner", "repo", "pull_number") } +
                        mapOf("action" to JsonPrimitive("headers"), "verify_live" to JsonPrimitive(true))
                )
                val prior = observations.filter {
                    it.text("call_id").startsWith("pr-head-refresh-") &&
                        (it["arguments"] as? JsonObject)?.get("pull_number") == number
                }
                if (prior.isEmpty()) {
                    ProviderEvent.ToolCall(id, tool.name, arguments)
                } else {
                    // A long suite may see a second change while paginating. Renew once
                    // only if the earlier live refresh supplied the now-rejected pin.
                    val refresh = prior.singleOrNull() ?: return@mapNotNull null
                    val priorHead = detail(refresh)?.let(::head) ?: return@mapNotNull null
                    if (!issued &&
                        !isFileContinuation(previous) ||
                        refresh["success"] != JsonPrimitive(true) ||
                        GitHubEvidenceOrigin.of(refresh) != "LIVE" ||
                        GitHubEvidenceOrigin.of(failed) != "LIVE" ||
                        observations.indexOfLast { it === refresh } >= observations.indexOfLast { it === failed } ||
                        !GitHubActionIdentity.matches(refresh.text("tool"), arguments, refresh) ||
                        priorHead != expected &&
                        !(issued && priorHead == current)
                    ) {
                        return@mapNotNull null
                    }
                    ProviderEvent.ToolCall("$id-page", tool.name, arguments)
                }
            }
            call.takeIf { GitHubAuthorizationBoundary.isReplayableRead(it.name, it.arguments) && GitHubSelfTestReads.valid(tool, it.arguments) }
        }.distinctBy { it.callId }
    }

    private fun isFileContinuation(args: JsonObject): Boolean = args.text("action") == "context" &&
        args["include_files"] == JsonPrimitive(true) &&
        args["include_checks"] == JsonPrimitive(false) &&
        args.text("page").toIntOrNull() in 2..1000 &&
        revision.matches(args.text("expected_base_sha"))

    private fun issuedFileSample(previous: JsonObject, failed: JsonObject, observations: List<JsonObject>): Boolean {
        if (previous["page"] !in setOf(JsonPrimitive(1), JsonPrimitive(2)) ||
            previous["verify_live"] != JsonPrimitive(true) ||
            GitHubEvidenceOrigin.of(failed) != "LIVE"
        ) {
            return false
        }
        val page = JsonObject(previous + ("page" to JsonPrimitive(2)))
        if (!isFileContinuation(page)) return false
        return observations.asSequence().takeWhile { it !== failed }.any { issuer ->
            issuer["tool"] == failed["tool"] &&
                issuer["execution_context"] == failed["execution_context"] &&
                issuer["success"] == JsonPrimitive(true) &&
                GitHubEvidenceOrigin.of(issuer) == "LIVE" &&
                issuer["retained_result_complete"] == JsonPrimitive(true) &&
                issuer["result_sha256"] is JsonPrimitive &&
                issuer["source_head_sha"] == page["expected_head_sha"] &&
                (issuer["retained_remote_continuations"] as? JsonArray).orEmpty().any { entry ->
                    val call = (entry as? JsonObject)?.get("call") as? JsonObject
                    call != null && call["tool"] == failed["tool"] && call["arguments"] == page
                }
        }
    }

    /** Hold sibling reads using a rejected pin until the same pull has a newer observation. */
    fun rejectedHead(selected: Selection?, receipts: List<JsonObject>): Boolean {
        val current = selected?.row?.let(::head) ?: return false
        val source = selected.receipt
        for (row in receipts.asReversed()) {
            if (row === source) break
            if (row["success"] != JsonPrimitive(false) ||
                row.text("error_code") != "GITHUB_PR_HEAD_CHANGED" ||
                row["trusted"] != JsonPrimitive(true) ||
                row["verification_eligible"] == JsonPrimitive(false) ||
                row["repository_role"] == JsonPrimitive("READ_SOURCE") ||
                !sameScope(row, source) ||
                !row.text("tool").githubReadFacadeMatches(source.text("tool"))
            ) {
                continue
            }
            val args = row["arguments"] as? JsonObject ?: continue
            if (args.text("action") in reads &&
                args["pull_number"] == selected.row["number"] &&
                args["expected_head_sha"] == current &&
                GitHubEvidenceOrigin.of(row) == "LIVE"
            ) {
                return true
            }
        }
        return false
    }

    /** Acquire a missing lease through this recovery's live header read. */
    private fun recoverUnheadedContext(
        tool: AgentToolDefinition,
        observations: List<JsonObject>,
        selected: Selection,
        failed: JsonObject,
        previous: JsonObject,
        retryId: String
    ): ProviderEvent.ToolCall? {
        if (previous.text("action") != "context" ||
            setOf("expected_head", "expected_head_sha", "expected_base_sha", "view_cursor").any { it in previous } ||
            !GitHubSelfTestReads.valid(tool, previous)
        ) {
            return null
        }
        val source = selected.receipt
        val number = selected.row.getValue("number")
        val id = "pr-head-refresh-" + GitHubEvidenceBook.digest("${source.text("binding")}|${source.text("repository")}|${tool.name}|$number").take(24)
        val arguments = JsonObject(
            previous.filterKeys { it in setOf("owner", "repo", "pull_number") } +
                mapOf("action" to JsonPrimitive("headers"), "verify_live" to JsonPrimitive(true))
        )
        val attempts = observations.withIndex().filter { (_, receipt) -> receipt.text("call_id") == id || receipt.text("call_id").startsWith("$id-") }
        if (attempts.isEmpty()) return ProviderEvent.ToolCall(id, tool.name, arguments)
        // The call ID bounds the refresh across restore; its exact arguments,
        // transport provenance and position establish the new observation.
        val refreshed = attempts.singleOrNull()?.takeIf { it.index > observations.lastIndexOf(failed) }?.value ?: return null
        if (refreshed["success"] != JsonPrimitive(true) ||
            GitHubEvidenceOrigin.of(refreshed) != "LIVE" ||
            !GitHubActionIdentity.matches(tool.name, arguments, refreshed)
        ) {
            return null
        }
        val fresh = detail(refreshed)?.let(::head) ?: return null
        // A later changed observation cannot renew this recovery's single lease.
        if (head(selected.row)?.content?.equals(fresh.content, true) != true) return null
        // File and check offsets describe the old head. Start each requested
        // traversal at its first page when binding the read to the fresh head.
        val restarted = previous.toMutableMap()
        for (field in listOf("page", "check_page")) {
            if (field in previous) restarted[field] = JsonPrimitive(1)
        }
        return ProviderEvent.ToolCall(
            retryId,
            tool.name,
            JsonObject(restarted + mapOf("expected_head_sha" to fresh, "verify_live" to JsonPrimitive(true)))
        )
    }

    /** An earlier successful lease does not complete a read of the newly observed head. */
    fun observedAt(receipt: JsonObject, revision: JsonPrimitive): Boolean {
        val observed = detail(receipt)?.let(::head)
            ?: ((receipt["arguments"] as? JsonObject)?.get("expected_head_sha") as? JsonPrimitive)?.takeIf { it.isString && this.revision.matches(it.content) }
        return observed?.content?.equals(revision.content, true) == true
    }

    private fun detail(receipt: JsonObject): JsonObject? {
        val args = receipt["arguments"] as? JsonObject ?: return null
        if (args.text("action") !in reads + "create") return null
        val root = GitHubInventoryObservation.planningRoot(receipt) ?: return null
        val pull = root["pull_request"] as? JsonObject
        val returned = number(pull?.get("number") ?: root["pull_number"] ?: root["number"])
        val requested = number(args["pull_number"])
        if (returned != null && requested != null && returned != requested) return null
        val id = returned ?: requested ?: return null
        return JsonObject((pull ?: root).filterKeys { it in setOf("head", "head_sha", "base", "base_sha", "state") } + ("number" to id))
    }

    /** Never use a rejected revision to plan dependent CI reads. */
    fun activeHead(selection: Selection?, observations: List<JsonObject>): JsonPrimitive? {
        if (selection == null || rejectedHead(selection, observations)) return null
        return head(selection.row.takeIf { it.text("state") == "open" } ?: return null)
    }

    fun comparisonBase(row: JsonObject, revision: JsonPrimitive): JsonPrimitive? =
        GitHubInventoryQuery.commitSha((row["base"] as? JsonObject)?.get("sha") ?: row["base_sha"])
            ?.takeIf { it.content.length == 40 && !it.content.equals(revision.content, true) }

    private fun number(value: JsonElement?): JsonPrimitive? = (value as? JsonPrimitive)?.contentOrNull
        ?.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }?.toIntOrNull()?.let(::JsonPrimitive)

    private fun head(row: JsonObject): JsonPrimitive? = (((row["head"] as? JsonObject)?.get("sha") ?: row["head_sha"]) as? JsonPrimitive)
        ?.takeIf { it.isString && revision.matches(it.content) }

    private fun sameScope(left: JsonObject, right: JsonObject): Boolean = left["binding"] == right["binding"] && left["repository"] == right["repository"]
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
