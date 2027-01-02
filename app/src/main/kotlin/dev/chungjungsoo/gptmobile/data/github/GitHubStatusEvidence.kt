package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A status assessment cites captured sources without rewriting them or the accepted task. */
internal object GitHubStatusEvidence {
    data class Coverage(val item: String, val available: Boolean, val receiptIds: Set<String>, val reason: String = "", val summary: String = "", val policyEvidence: JsonObject? = null) {
        fun row() = buildJsonObject {
            put("item", item)
            put("observed", available)
            put("receipt_ids", JsonArray(receiptIds.sorted().map(::JsonPrimitive)))
            if (reason.isNotBlank()) put("reason", reason)
            if (summary.isNotBlank()) put("summary", summary)
            policyEvidence?.forEach { (key, value) -> put(key, value) }
        }
    }

    data class CheckInventory(
        val receiptIds: Set<String> = emptySet(),
        val observedChecks: Int = 0,
        val totalChecks: Int? = null,
        val observedStatuses: Int = 0,
        val totalStatuses: Int? = null,
        val complete: Boolean = false,
        val outcomes: Map<String, Int> = emptyMap(),
        val nextPage: Int? = null,
        val minimumRemainingPageReads: Int? = null,
        val perPage: Int? = null,
        val traversalState: String = if (complete) "COMPLETE" else "UNOBSERVED",
        val checkFeedComplete: Boolean = complete,
        val legacyStatusFeedComplete: Boolean = complete,
        val generation: JsonObject? = null,
        /** Read to the end without a gap while new checks kept arriving. It is not one unchanged snapshot. */
        val settled: Boolean = false,
        val arrivedWhileReading: Int = 0,
        /** Name and result of each check whose newest run did not succeed. An older failure that was repaired is not one. */
        val unsuccessful: List<Pair<String, String>> = emptyList()
    ) {
        /** Every check that existed when the reading began is counted. */
        val accounted: Boolean get() = complete || settled

        fun row() = buildJsonObject {
            minimumRemainingPageReads?.let { put("minimum_remaining_page_reads", it) }
            put("observed_checks", observedChecks)
            put("outcomes", JsonObject(outcomes.mapValues { JsonPrimitive(it.value) }))
            totalChecks?.let { put("reported_total_checks", it) }
            put("observed_statuses", observedStatuses)
            totalStatuses?.let { put("reported_total_statuses", it) }
            put("complete", complete)
            if (settled) {
                put("settled", true)
                put("requires_fresh_snapshot_for_release", true)
                totalChecks?.let { put("unobserved_check_count", (it - observedChecks).coerceAtLeast(0)) }
            }
            if (arrivedWhileReading > 0) put("checks_started_while_reading", arrivedWhileReading)
            put("traversal_state", traversalState)
            generation?.let { put("traversal_generation", it) }
            perPage?.let { put("per_page", it) }
            put(
                "check_feed_state",
                if (settled) {
                    "SETTLED_DURING_CHANGE"
                } else if (checkFeedComplete && totalChecks == 0) {
                    "EMPTY"
                } else if (checkFeedComplete) {
                    "COMPLETE"
                } else {
                    "INCOMPLETE_OR_UNOBSERVED"
                }
            )
            put(
                "legacy_status_feed_state",
                if (legacyStatusFeedComplete && totalStatuses == 0) {
                    "EMPTY"
                } else if (legacyStatusFeedComplete) {
                    "COMPLETE"
                } else {
                    "INCOMPLETE_OR_UNOBSERVED"
                }
            )
            put("historical_attempt_coverage", "NOT_REQUESTED")
            put("receipt_ids", JsonArray(receiptIds.sorted().map(::JsonPrimitive)))
            put("counting_method", "Unique captured identities on contiguous pages for the selected immutable commit; upstream totals are reported separately.")
        }
    }

    fun data(receipt: JsonObject): JsonObject? = (receipt["result"] as? JsonObject)?.let(GitHubSemanticSummary::data)

    /** Older unbound records may inform local status, never a different selected repository. */
    fun matchesRepository(status: JsonObject?, repository: String?): Boolean =
        repository.isNullOrBlank() || (status?.get("repository") as? JsonObject)?.text("full_name").equals(repository, ignoreCase = true)

    /** Read-source observations remain valid evidence for their source, never for the accepted target. */
    fun selected(receipts: Map<String, JsonObject>, acceptedRepository: String?, contextTool: String? = null): Map<String, JsonObject> = receipts.filterValues { receipt ->
        val tool = receipt.text("tool")
        if (contextTool != null && tool != GitHubAuthorizedCatalog.TOOL && tool.substringAfter("__", "") != contextTool.substringAfter("__", "")) {
            return@filterValues false
        }
        val role = receipt.text("repository_role")
        if (acceptedRepository == null) {
            role in setOf("", "WRITE_DESTINATION")
        } else {
            role == "WRITE_DESTINATION" && receipt.text("repository").equals(acceptedRepository, true)
        }
    }

    private fun pageSize(receipt: JsonObject, default: Int): Int? {
        val sizes = listOfNotNull(data(receipt)?.integer("per_page"), (receipt["arguments"] as? JsonObject)?.integer("per_page"))
        return if (sizes.any { it !in 1..100 } || sizes.distinct().size > 1) null else sizes.firstOrNull() ?: default
    }

    fun fresh(receipt: JsonObject, now: Long, epoch: Long?): Boolean = receipt["trusted"] == JsonPrimitive(true) &&
        receipt.text("repository_role") in setOf("", "WRITE_DESTINATION") &&
        receipt["verification_eligible"] != JsonPrimitive(false) &&
        (epoch == null || receipt["epoch"] == JsonPrimitive(epoch)) &&
        GitHubCollectionWindow.current(receipt, now)

    fun operation(receipt: JsonObject, tool: String, action: String): Boolean =
        GitHubOperationTool.operationName(receipt.text("tool")) == tool && (receipt["arguments"] as? JsonObject)?.text("action") == action

    fun changedCheckHead(arguments: JsonObject, data: JsonObject): String? {
        if (arguments["action"] != JsonPrimitive("checks")) return null
        val progress = data["pagination_progress"] as? JsonObject ?: return null
        val sha = data.text("commit_sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return null
        val selected = arguments["commit_sha"] as? JsonPrimitive
        return sha.takeIf {
            (selected == null || selected.content == sha) &&
                (progress.integer("remote_page") ?: 0) >= 2 &&
                progress["contiguous_from_first_page"] == JsonPrimitive(true) &&
                progress["upstream_changed_during_traversal"] == JsonPrimitive(true)
        }
    }

    fun checks(receipts: Map<String, JsonObject>, head: String, now: Long, epoch: Long?): CheckInventory {
        if (!head.matches(Regex("[a-fA-F0-9]{40}"))) return CheckInventory()
        val pages = linkedMapOf<Int, Pair<String, JsonObject>>()
        val pageSizes = linkedMapOf<Int, Int?>()
        var query: JsonObject? = null
        var generation: JsonObject? = null
        var changed = false
        receipts.forEach { (id, receipt) ->
            if (!operation(receipt, "github_context", "checks") || !fresh(receipt, now, epoch)) return@forEach
            val data = data(receipt) ?: return@forEach
            val args = receipt["arguments"] as? JsonObject
            if (receipt["success"] != JsonPrimitive(true)) {
                // A trusted exact-head pagination drift proves the earlier offsets are stale.
                // Preserve the historical receipts, but require a new contiguous traversal.
                if (receipt["error_code"] == JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE") &&
                    args != null &&
                    changedCheckHead(args, data) == head
                ) {
                    pages.clear()
                    pageSizes.clear()
                    query = null
                    generation = null
                    changed = true
                }
                return@forEach
            }
            val envelope = receipt["result"] as? JsonObject
            val truncated = data["observationTruncated"] == JsonPrimitive(true) || envelope?.get("observationTruncated") == JsonPrimitive(true)
            // A generic truncation envelope can omit the result SHA. Only an explicit
            // matching input SHA can invalidate the earlier page in that case.
            val returnedHead = data.text("commit_sha")
            val requestedHead = args?.text("commit_sha").orEmpty()
            if (requestedHead.isNotBlank() &&
                requestedHead != head ||
                returnedHead != head &&
                !(truncated && returnedHead.isEmpty() && requestedHead == head)
            ) {
                return@forEach
            }
            val number = data.integer("page") ?: args?.integer("page") ?: 1
            if (number !in 1..1000 || args?.integer("page")?.let { it != number } == true) return@forEach
            val actualSize = pageSize(receipt, 100)
            val observedGeneration = (receipt["execution"] as? JsonObject)?.get("pagination_generation") as? JsonObject
            val identity = GitHubInventoryQuery.arguments(
                "github_context",
                JsonObject(args.orEmpty() + mapOf("action" to JsonPrimitive("checks"), "per_page" to JsonPrimitive(actualSize ?: -1))),
                JsonPrimitive(head)
            )
            if (query != null && query != identity) {
                // A later page for another size/filter cannot fill this traversal.
                // Only its first page can establish a new query generation.
                if (number != 1) return@forEach
                pages.clear()
                pageSizes.clear()
            }
            if (pages.isNotEmpty() && generation != observedGeneration) {
                if (number != 1) return@forEach
                pages.clear()
                pageSizes.clear()
            }
            query = identity
            generation = observedGeneration
            if (number == 1) changed = false
            // Mutable check membership can shift even at an immutable commit. A
            // refreshed page invalidates every later offset from the older traversal.
            pages.keys.removeAll { it >= number }
            pageSizes.keys.removeAll { it >= number }
            if (truncated) return@forEach
            pages[number] = id to data
            pageSizes[number] = actualSize
        }
        if (pages.isEmpty()) return CheckInventory(traversalState = if (changed) "UPSTREAM_CHANGED" else "UNOBSERVED")
        val runs = linkedMapOf<String, JsonObject>()
        val statuses = linkedMapOf<String, JsonObject>()
        val checkTotals = mutableSetOf<Int>()
        val statusTotals = mutableSetOf<Int>()
        val pageIdentityIntact = pageSizes.values.all { it != null } && pageSizes.values.distinct().size == 1
        // Retain observations from an identical repeated check for the partial summary.
        // Its duplicate still invalidates offsets, continuation and aggregate approval.
        var repeatedCheck = false
        var checkIntact = pageIdentityIntact
        var statusIntact = pageIdentityIntact
        val ids = linkedSetOf<String>()
        pages.toSortedMap().forEach { (page, source) ->
            val (id, data) = source
            ids += id
            val checkDetails = GitHubResultProjection.checkDetails(data)
            val statusDetails = data["status_details"] as? JsonObject
            val checkTotal = data.integer("checks") ?: checkDetails?.integer("total_count")
            val statusTotal = data.integer("statuses") ?: statusDetails?.integer("total_count")
            checkTotal?.takeIf { it >= 0 }?.let(checkTotals::add)
            statusTotal?.takeIf { it >= 0 }?.let(statusTotals::add)
            if (checkTotal == null || checkDetails?.integer("total_count")?.let { it != checkTotal } == true) checkIntact = false
            if (statusTotal == null || statusDetails?.integer("total_count")?.let { it != statusTotal } == true) statusIntact = false
            fun collect(rows: JsonArray?, total: Int?, target: MutableMap<String, JsonObject>, check: Boolean): Boolean {
                if (rows == null) return total == 0
                var intact = true
                rows.forEachIndexed { index, raw ->
                    val row = raw as? JsonObject
                    if (row == null) {
                        intact = false
                        return@forEachIndexed
                    }
                    val identity = row.text("id").takeIf(String::isNotBlank)
                    if ((identity != null && identity.toLongOrNull()?.let { it > 0 } != true) ||
                        (identity == null && pages.size > 1) ||
                        (check && (row.text("status").isBlank() || "conclusion" !in row || row.text("head_sha").let { it.isNotBlank() && it != head })) ||
                        (!check && row.text("state").isBlank())
                    ) {
                        intact = false
                        return@forEachIndexed
                    }
                    val key = identity ?: "$page:$index"
                    val previous = target.putIfAbsent(key, row)
                    if (previous != null) {
                        if (check && previous == row) repeatedCheck = true else intact = false
                    }
                }
                return intact
            }
            if (!collect(checkDetails?.get("check_runs") as? JsonArray, checkTotal, runs, true)) checkIntact = false
            if (!collect(statusDetails?.get("statuses") as? JsonArray, statusTotal, statuses, false)) statusIntact = false
        }
        val lastPage = pages.keys.max()
        val contiguous = pages.keys == (1..lastPage).toSet()
        val last = pages.getValue(lastPage).second
        // A busy commit gets new checks while its list is read. Repeated rows then prove the connection of the pages.
        val moving = if (checkIntact && contiguous && (repeatedCheck || checkTotals.size > 1)) {
            GitHubMovingCheckList.inspect(pages.toSortedMap().values.map { (_, data) -> GitHubMovingCheckList.page(GitHubResultProjection.checkDetails(data), data["has_more"] == JsonPrimitive(true)) })
        } else {
            null
        }
        val connected = moving?.continuous == true
        val totalChecks = checkTotals.singleOrNull() ?: if (connected) last.integer("checks") ?: GitHubResultProjection.checkDetails(last)?.integer("total_count") else null
        val totalStatuses = statusTotals.singleOrNull()
        val terminal = last["has_more"] != JsonPrimitive(true)
        val checkFeedComplete = checkIntact && !repeatedCheck && contiguous && totalChecks == runs.size
        val legacyStatusFeedComplete = statusIntact && contiguous && totalStatuses == statuses.size
        val complete = terminal && checkFeedComplete && legacyStatusFeedComplete
        val settled = !complete && terminal && legacyStatusFeedComplete && moving?.settled == true
        val outcomes = if (checkIntact && contiguous && (checkTotals.size == 1 || connected)) {
            runs.values.groupingBy { if (it.text("status") != "completed") "running" else it.text("conclusion").ifBlank { "unknown" } }.eachCount()
        } else {
            emptyMap()
        }
        val nextPage = (lastPage + 1).takeIf { contiguous && checkIntact && (!repeatedCheck || connected) && statusIntact && last["has_more"] == JsonPrimitive(true) && lastPage < 1000 }
        val size = pageSizes[lastPage]
        val minimumReads = if (nextPage != null &&
            size != null &&
            totalChecks != null &&
            totalStatuses != null &&
            (connected || totalChecks >= runs.size) &&
            totalStatuses >= statuses.size
        ) {
            val missing = maxOf(totalChecks - runs.size, totalStatuses - statuses.size)
            // Both inventories travel in one request. A continuation still needs one read even if totals changed.
            maxOf(1, ((missing.toLong() + size - 1) / size).toInt())
        } else {
            null
        }
        return CheckInventory(
            ids,
            runs.size,
            totalChecks,
            statuses.size,
            totalStatuses,
            complete,
            outcomes,
            nextPage,
            minimumReads,
            size,
            when {
                complete -> "COMPLETE"
                settled -> "SETTLED"
                !checkIntact || !connected && (repeatedCheck || checkTotals.size > 1) || !statusIntact || statusTotals.size > 1 -> "INCONSISTENT"
                !contiguous -> "MISSING_PAGES"
                else -> "CONTINUATION_REQUIRED"
            },
            checkFeedComplete || settled,
            legacyStatusFeedComplete,
            generation,
            settled,
            moving?.arrived ?: 0,
            // GitHub lists the newest run first, so the first run of each name is its current one.
            if (outcomes.isEmpty()) emptyList() else runs.values.distinctBy { it.text("name") }.filter { it.text("name").isNotBlank() && it.text("conclusion") in notSuccessful }.map { it.text("name") to it.text("conclusion") }
        )
    }

    /** An unavailable collection is not evidence that the selected connection lacks permission. */
    fun checkBlocker(receipts: Map<String, JsonObject>, head: String, now: Long, epoch: Long?, inventory: CheckInventory): String {
        if (inventory.accounted) return if (inventory.totalChecks == 0 && inventory.totalStatuses == 0) "CHECKS_ABSENT" else "NONE"
        val latest = receipts.values.lastOrNull { row ->
            operation(row, "github_context", "checks") &&
                fresh(row, now, epoch) &&
                ((row["arguments"] as? JsonObject)?.text("commit_sha") == head || data(row)?.text("commit_sha") == head)
        }
        return when {
            latest?.text("error_code") in setOf("HTTP_401", "HTTP_403", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN", "AUTHORIZATION_REQUIRED") -> "CHECK_ACCESS_DENIED"
            inventory.traversalState == "UPSTREAM_CHANGED" -> "CHECK_MEMBERSHIP_CHANGED"
            latest?.text("error_code") == "GITHUB_PAGINATION_INCOMPLETE" || inventory.traversalState in setOf("INCONSISTENT", "MISSING_PAGES", "CONTINUATION_REQUIRED") -> "CHECK_TRAVERSAL_INCOMPLETE"
            latest?.get("success") == JsonPrimitive(false) -> "CHECK_READ_FAILED"
            else -> "CHECK_OBSERVATION_UNAVAILABLE"
        }
    }

    /** Status owns an unfiltered open-PR traversal in the native created/descending order. */
    fun matchesOpenPullQuery(arguments: JsonObject?): Boolean = arguments != null &&
        // The native list defaults to all, so an omitted state cannot prove open-PR scope.
        arguments["state"] == JsonPrimitive("open") &&
        "head" !in arguments &&
        "base" !in arguments &&
        (arguments["sort"] ?: JsonPrimitive("created")) == JsonPrimitive("created") &&
        (arguments["direction"] ?: JsonPrimitive("desc")) == JsonPrimitive("desc")

    private fun samePullScope(first: JsonObject, next: JsonObject): Boolean =
        first["binding"] == next["binding"] &&
            first.text("repository").equals(next.text("repository"), true) &&
            first.text("tool").substringAfter("__", "") == next.text("tool").substringAfter("__", "")

    fun openPullPages(receipts: Map<String, JsonObject>, now: Long, epoch: Long?): Map<String, JsonObject> {
        val pages = linkedMapOf<Int, Pair<String, JsonObject>>()
        receipts.forEach { (id, receipt) ->
            if (!operation(receipt, "github_pr", "list") || receipt["success"] != JsonPrimitive(true) || !fresh(receipt, now, epoch)) return@forEach
            val args = receipt["arguments"] as? JsonObject ?: return@forEach
            if (!matchesOpenPullQuery(args)) return@forEach
            val data = data(receipt)
            val page = data?.integer("page") ?: args.integer("page") ?: 1
            if (page !in 1..1000 || args.integer("page")?.let { it != page } == true) return@forEach
            // Open-PR membership is mutable. A refreshed offset cannot retain a
            // trailing page from the previous traversal as a complete inventory,
            // even if the new observation is clipped or explicitly incomplete.
            pages.keys.removeAll { it >= page }
            val generation = (receipt["execution"] as? JsonObject)?.get("pagination_generation")
            if (generation != null && generation !is JsonObject) return@forEach
            if (page > 1) {
                val first = pages[1]?.second ?: return@forEach
                val original = (first["execution"] as? JsonObject)?.get("pagination_generation")
                if (generation != original || !samePullScope(first, receipt)) return@forEach
            }
            if (data == null ||
                listOfNotNull(data, receipt["result"] as? JsonObject).any {
                    it["complete"] == JsonPrimitive(false) ||
                        it["pagination_inconsistent"] == JsonPrimitive(true) ||
                        it["observationTruncated"] == JsonPrimitive(true)
                }
            ) {
                return@forEach
            }
            val rows = (data["items"] ?: data["pull_requests"]) as? JsonArray ?: return@forEach
            if (data.integer("returned")?.let { it != rows.size } == true || rows.any { it !is JsonObject }) return@forEach
            pages[page] = id to receipt
        }
        return pages.toSortedMap().values.toMap()
    }

    /** A context response can contain both the PR and a separately computed review.
     * A moved PR invalidates the older decision even if the request succeeded. */
    fun changedReviewPair(data: JsonObject?, head: String, base: String): Boolean {
        val metadata = data?.get("pull_request") as? JsonObject ?: return false
        return (metadata["head"] as? JsonObject)?.get("sha")?.let { it != JsonPrimitive(head) } == true ||
            (metadata["base"] as? JsonObject)?.get("sha")?.let { it != JsonPrimitive(base) } == true ||
            metadata["state"]?.let { !metadata.text("state").equals("open", true) } == true
    }

    fun hasReviewDecision(data: JsonObject?, head: String, base: String): Boolean {
        val health = data?.get("merge_health") as? JsonObject ?: return false
        return !changedReviewPair(data, head, base) &&
            head.isNotBlank() &&
            base.isNotBlank() &&
            health.text("headSha") == head &&
            health.text("baseSha") == base &&
            health.text("review") in setOf("APPROVED", "NOT_REQUIRED", "REVIEW_REQUIRED", "CHANGES_REQUESTED")
    }

    data class PendingReview(val number: Int, val head: String, val base: String)

    data class ReviewInventory(val receiptIds: Set<String>, val pending: List<PendingReview>, val minimumRemainingReads: Int?) {
        val complete: Boolean get() = minimumRemainingReads == 0
    }

    /** Only a complete open-PR inventory with exact revision leases has a finite remaining read cost. */
    fun reviews(receipts: Map<String, JsonObject>, now: Long, epoch: Long?): ReviewInventory {
        val pulls = openPullPages(receipts, now, epoch)
        val pullRows = pulls.values.flatMap { receipt -> ((data(receipt)?.get("items") ?: data(receipt)?.get("pull_requests")) as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
        val inventoryComplete = pulls.isNotEmpty() &&
            pulls.values.lastOrNull()?.let { data(it)?.get("has_more") } == JsonPrimitive(false) &&
            pulls.values.map { pageSize(it, 20) }.let { sizes -> sizes.all { it != null } && sizes.distinct().size == 1 } &&
            pulls.values.toList().dropLast(1).all { receipt ->
                data(receipt)?.get("has_more") == JsonPrimitive(true) &&
                    ((data(receipt)?.get("items") ?: data(receipt)?.get("pull_requests")) as? JsonArray)?.size == pageSize(receipt, 20)
            } &&
            pullRows.mapNotNull { it.integer("number")?.takeIf { number -> number > 0 } }.let { it.size == pullRows.size && it.distinct().size == it.size } &&
            pulls.values.map { data(it)?.integer("page") ?: ((it["arguments"] as? JsonObject)?.integer("page") ?: 1) }.toSet().let { pages -> pages == (1..(pages.maxOrNull() ?: 1)).toSet() }
        val revisions = pullRows.mapNotNull { pull ->
            val number = pull.integer("number")?.takeIf { it > 0 } ?: return@mapNotNull null
            val head = (pull["head"] as? JsonObject)?.text("sha")?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return@mapNotNull null
            val base = (pull["base"] as? JsonObject)?.text("sha")?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return@mapNotNull null
            PendingReview(number, head, base)
        }
        // A refresh can supersede both the membership and the revision of an
        // open PR. Cite only the latest decision for each current pair. A newer
        // unreadable health observation must not resurrect an earlier approval.
        val currentByNumber = revisions.associateBy { it.number }
        val decisions = mutableMapOf<Int, String>()
        for ((id, row) in receipts) {
            if (!operation(row, "github_pr", "context") || !fresh(row, now, epoch) || !samePullScope(pulls.values.firstOrNull() ?: break, row)) continue
            val args = row["arguments"] as? JsonObject ?: continue
            if (args["include_health"] != JsonPrimitive(true)) continue
            val pull = currentByNumber[args.integer("pull_number") ?: continue] ?: continue
            if (args["expected_head_sha"]?.let { it != JsonPrimitive(pull.head) } == true ||
                args["expected_base_sha"]?.let { it != JsonPrimitive(pull.base) } == true
            ) {
                continue
            }
            val observed = data(row)
            val metadata = observed?.get("pull_request") as? JsonObject
            val valid = row["success"] == JsonPrimitive(true) &&
                observed?.get("observationTruncated") != JsonPrimitive(true) &&
                (row["result"] as? JsonObject)?.get("observationTruncated") != JsonPrimitive(true) &&
                metadata?.get("number")?.let { it != JsonPrimitive(pull.number) } != true &&
                hasReviewDecision(observed, pull.head, pull.base)
            if (valid) decisions[pull.number] = id else decisions.remove(pull.number)
        }
        val pending = revisions.filter { it.number !in decisions }
        return ReviewInventory(pulls.keys + decisions.values, pending, pending.size.takeIf { inventoryComplete && revisions.size == pullRows.size })
    }

    private val notSuccessful = setOf("failure", "timed_out", "startup_failure", "action_required")

    private fun movingSummary(checks: CheckInventory): String = if (!checks.settled) {
        ""
    } else {
        "Checks: all ${checks.observedChecks} that existed when the reading began. ${arrivals(checks.arrivedWhileReading)}"
    }

    internal fun arrivals(count: Int): String =
        if (count == 1) "1 more check started while the list was read. It is not included." else "$count more checks started while the list was read. They are not included."

    fun incompleteInventory(receipt: JsonObject, data: JsonObject): Boolean {
        val envelope = receipt["result"] as? JsonObject
        // "complete": false beside another page describes the length of the history, not a damaged page.
        // Reading the same five rows again cannot change it.
        return listOfNotNull(data, envelope).any {
            it["complete"] == JsonPrimitive(false) &&
                it["has_more"] != JsonPrimitive(true) ||
                it["pagination_inconsistent"] == JsonPrimitive(true) ||
                it["observationTruncated"] == JsonPrimitive(true)
        }
    }

    /** Compact pages may omit fields. Explicit contradictions invalidate the whole page. */
    fun validFailureRows(data: JsonObject, branch: String?): Boolean {
        val rows = data["workflow_runs"] as? JsonArray ?: return false
        if (branch.isNullOrBlank() || "returned" in data && data.integer("returned") != rows.size) return false
        return rows.all { row ->
            row is JsonObject &&
                ("head_branch" !in row || row["head_branch"] == JsonPrimitive(branch)) &&
                ("conclusion" !in row || row["conclusion"] == JsonPrimitive("failure"))
        }
    }

    fun coverage(receipts: Map<String, JsonObject>, now: Long, epoch: Long, task: String, checks: CheckInventory): List<Coverage> {
        val current = receipts.filterValues { it["success"] == JsonPrimitive(true) && fresh(it, now, epoch) }
        fun matching(tool: String, action: String, predicate: (JsonObject, JsonObject) -> Boolean = { _, _ -> true }) = current.filterValues { receipt ->
            operation(receipt, tool, action) && data(receipt)?.let { predicate(it, (receipt["arguments"] as? JsonObject) ?: JsonObject(emptyMap())) } == true
        }
        val context = matching("github_context", "status").entries.lastOrNull()
        val contextData = context?.value?.let(::data)
        val head = contextData?.text("commit_sha").orEmpty()
        val branch = contextData?.text("branch").orEmpty()
        val repositoryMatches = matchesRepository(contextData, context?.value?.text("repository"))
        val contextIds = setOfNotNull(context?.key?.takeIf { repositoryMatches })
        val selected = repositoryMatches && head.matches(Regex("[a-fA-F0-9]{40}")) && branch.isNotBlank() && (contextData?.get("repository") as? JsonObject)?.text("full_name").orEmpty().isNotBlank()
        fun pageIntact(data: JsonObject, rows: JsonArray?): Boolean = rows != null && (data.integer("returned")?.let { it == rows.size } != false) && rows.all { it is JsonObject }
        val commits = matching("github_context", "commits") { data, _ ->
            data.text("commit_sha") == head &&
                pageIntact(data, data["items"] as? JsonArray) &&
                (data["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().all { it.text("sha").matches(Regex("[a-fA-F0-9]{40}")) }
        }
        val pulls = openPullPages(current, now, epoch)
        val pullRows = pulls.values.flatMap { receipt -> ((data(receipt)?.get("items") ?: data(receipt)?.get("pull_requests")) as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
        val pullScope = if (pulls.values.lastOrNull()?.let { data(it)?.get("has_more") } == JsonPrimitive(false)) "end of the captured list" else "bounded page; more PRs may be available"
        val latest = contextData?.get("latest_workflow") as? JsonObject
        val latestAvailable = listOf("head_sha", "head_branch", "status").all { latest?.text(it).orEmpty().isNotBlank() } ||
            (contextData?.get("status_availability") as? JsonObject)?.text("latest_workflow") == "No workflow run was returned for the selected ref"
        val rows = mutableListOf(
            Coverage("Selected branch and current commit", selected, contextIds),
            Coverage("Recent commits", selected && commits.isNotEmpty(), commits.keys, summary = commits.values.lastOrNull()?.let { "Recent commits: ${(data(it)?.get("items") as? JsonArray)?.size ?: 0} captured at the selected commit." }.orEmpty()),
            Coverage("Open pull requests (draft/ready)", pulls.isNotEmpty(), pulls.keys, summary = if (pulls.isEmpty()) "" else "Open pull requests: ${pullRows.size} captured rows ($pullScope)."),
            Coverage("Checks and statuses for the current commit", selected && checks.accounted, checks.receiptIds, if (checks.accounted) "" else "Captured ${checks.observedChecks} of ${checks.totalChecks ?: "unknown"} check runs and ${checks.observedStatuses} of ${checks.totalStatuses ?: "unknown"} statuses; complete matching pages are required.", summary = movingSummary(checks)),
            Coverage("Latest workflow", latestAvailable && repositoryMatches, contextIds)
        )
        if (!GitHubStatusRequest.health(task)) return rows
        val policy = matching("github_context", "branch") { data, args ->
            val details = data["branch"] as? JsonObject
            val names = listOfNotNull(args["branch"], details?.get("name"))
            names.isNotEmpty() && names.all { it == JsonPrimitive(branch) } && (details?.get("commit") as? JsonObject)?.text("sha") == head
        }
        val latestPolicy = policy.values.lastOrNull()?.let(::data)
        val policyKnown = EffectiveBranchPolicy.from(latestPolicy)?.verified == true
        val policyEvidence = GitHubStatusPolicyEvidence.snapshot(latestPolicy)
        val protectionState = policyEvidence.text("branch_protection_observation")
        val rulesState = policyEvidence.text("branch_rules_observation")
        fun sourceStatus(key: String) = (latestPolicy?.get(key) as? JsonObject)?.integer("http_status")?.takeIf { it in 100..599 }
        fun sourceDescription(key: String, state: String) = state.lowercase().replace('_', ' ') + (sourceStatus(key)?.let { " (HTTP $it)" } ?: "")
        val observedChecks = ((latestPolicy?.get("policy") as? JsonObject)?.get("observed_required_checks") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull?.takeIf(String::isNotBlank) }.distinct()
        val policySummary = if (!policyKnown && (protectionState == "OBSERVED" || rulesState == "OBSERVED")) {
            "Partial required-check policy: ${observedChecks.size} required check name(s) captured from the available policy source. The unavailable source can add requirements; this does not establish the complete policy or merge readiness."
        } else {
            ""
        }
        val recovery = if (!policyKnown) {
            buildString {
                append("Required-check policy is unknown. Branch protection: ${sourceDescription("protection", protectionState)}. ")
                append("Applicable rules: ${sourceDescription("rules", rulesState)}. ")
                append(
                    if ("ACCESS_DENIED" in setOf(protectionState, rulesState) || "NOT_FOUND_OR_INACCESSIBLE" in setOf(protectionState, rulesState)) {
                        "Confirm the selected GitHub connection can read branch protection and applicable branch rules, then request Repository Health again at the current branch head. A 404 does not establish that protection is absent."
                    } else {
                        "Refresh both policy observations at the selected branch head."
                    }
                )
            }
        } else {
            ""
        }
        rows += Coverage(
            "Required-check policy",
            selected && policyKnown,
            setOfNotNull(policy.keys.lastOrNull()),
            recovery,
            summary = policySummary,
            policyEvidence = buildJsonObject {
                policyEvidence.forEach { (key, value) -> put(key, value) }
                sourceStatus("protection")?.let { put("branch_protection_http_status", it) }
                sourceStatus("rules")?.let { put("branch_rules_http_status", it) }
            }
        )
        // The first page is a snapshot. A refresh, including an empty one,
        // supersedes earlier failures for the selected branch.
        val failures = receipts.entries.lastOrNull { (_, receipt) ->
            val args = receipt["arguments"] as? JsonObject ?: return@lastOrNull false
            operation(receipt, "github_ci", "runs") &&
                receipt["trusted"] == JsonPrimitive(true) &&
                receipt["epoch"] == JsonPrimitive(epoch) &&
                args.text("status") == "failure" &&
                args.text("branch") == branch &&
                ("page" !in args || args.integer("page") == 1)
        }?.takeIf { (id, receipt) ->
            val page = data(receipt) ?: return@takeIf false
            selected && id in current && !incompleteInventory(receipt, page) && validFailureRows(page, branch)
        }
        val failureSummary = failures?.value?.let { receipt ->
            val data = data(receipt)
            val count = (data?.get("workflow_runs") as? JsonArray)?.size ?: 0
            "Recent failed workflows on $branch: $count captured in the requested recent page" + if (data?.get("has_more") == JsonPrimitive(true)) "; older failures remain outside this page." else "."
        }.orEmpty()
        rows += Coverage("Recent failures", failures != null, setOfNotNull(failures?.key), summary = failureSummary)
        // A newer failed refresh at the same pair can invalidate an earlier
        // decision. Let reviews inspect those failures as well as successes.
        val reviews = reviews(receipts, now, epoch)
        rows += Coverage("Outstanding review decisions", reviews.complete, reviews.receiptIds, if (reviews.complete) "" else "Every observed open PR needs a current head/base-matching review decision and the open-PR inventory must be complete.")
        return rows
    }

    fun requirements(task: String, accepted: List<String>?, coverage: List<Coverage>, receipts: Map<String, JsonObject>): List<JsonObject> {
        val current = GitHubStatusRequest.requirements(task)
        val criteria = accepted ?: current
        val requirements = GitHubStatusRequest.requirements("status")
        val byItem = coverage.associateBy(Coverage::item)
        return criteria.map { criterion ->
            val items = when (criterion) {
                requirements[0] -> listOf("Selected branch and current commit")
                requirements[1] -> listOf("Recent commits", "Open pull requests (draft/ready)")
                requirements[2] -> listOf("Checks and statuses for the current commit", "Latest workflow")
                // The deterministic status renderer explicitly lists every
                // unavailable observation and keeps policy/health unknown.
                // Reporting that uncertainty does not require those unknowns
                // to become healthy; their separate obligations remain open.
                requirements[3] -> listOf("Selected branch and current commit")
                GitHubStatusRequest.POLICY_REQUIREMENT -> listOf("Required-check policy")
                GitHubStatusRequest.FAILURES_REQUIREMENT -> listOf("Recent failures")
                GitHubStatusRequest.REVIEWS_REQUIREMENT -> listOf("Outstanding review decisions")
                else -> emptyList()
            }
            val observations = items.mapNotNull(byItem::get)
            val passed = items.isNotEmpty() && observations.size == items.size && observations.all(Coverage::available)
            val ids = observations.flatMapTo(linkedSetOf(), Coverage::receiptIds)
            buildJsonObject {
                put("id", GitHubRequestCompletion.id(criterion))
                put("requirement", criterion)
                put("required_observations", JsonArray(items.map(::JsonPrimitive)))
                put("missing_observations", JsonArray(items.filter { byItem[it]?.available != true }.map(::JsonPrimitive)))
                put("status", if (passed) "PASSED" else "BLOCKED")
                put("acceptance_state", if (passed) "PASS" else "BLOCKED")
                put("acceptance_evaluator_branch", if (criterion == requirements[3]) "STATUS_UNCERTAINTY_REPORT" else "STATUS_OBSERVATION")
                if (!passed) put("acceptance_mismatch", if (items.isEmpty()) "UNSUPPORTED_CRITERION" else "MATCHING_OBSERVATION_INCOMPLETE")
                put("receipt_ids", JsonArray(ids.sorted().map(::JsonPrimitive)))
                put("missing_evidence_ids", JsonArray(emptyList()))
                put(
                    "source_receipts",
                    JsonArray(
                        ids.sorted().map { id ->
                            buildJsonObject {
                                put("receipt_id", id)
                                val receipt = receipts[id]
                                (receipt?.get("original_result_sha256") ?: receipt?.get("result_sha256"))?.let { put("source_result_sha256", it) }
                                receipt?.get("observed_at_ms")?.let { put("observed_at_ms", it) }
                            }
                        }
                    )
                )
                if (!passed) put("reason", observations.filterNot(Coverage::available).joinToString("; ") { it.reason.ifBlank { "${it.item}: no complete current matching receipt" } }.ifBlank { "The retained criterion has no supported status evaluator; it has not been replaced or marked complete." })
            }
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.integer(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
}
