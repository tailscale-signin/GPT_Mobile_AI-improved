package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Read-only evidence for one PR revision. Unavailable feeds never establish a pass. */
internal object GitHubPrQualification {
    private const val PAGE_SIZE = 100
    private const val MAX_PAGES = 100
    private const val MAX_ROWS = 100

    // The whole snapshot travels beside the review decision. A larger one is clipped as a unit downstream,
    // and the decision the caller asked for is then lost with it.
    private const val DETAIL_BYTES = 32 * 1024

    /** Beyond this size the file names cost more requests than every other feed of the snapshot together. */
    private const val MAX_LISTED_FILES = 300
    private val sha = Regex("[a-fA-F0-9]{40}")
    private val rowFields = setOf(
        "id", "name", "context", "status", "conclusion", "state", "head_sha", "head_branch",
        "event", "workflow_id", "path", "app", "creator", "html_url", "details_url", "target_url",
        "created_at", "updated_at", "started_at", "completed_at", "submitted_at", "commit_id",
        "user", "filename", "sha", "isResolved", "isOutdated"
    )
    private val ownerFields = setOf("id", "slug", "name", "login", "type")
    private val settled = setOf("success", "skipped", "neutral", "approved")

    data class Feed(
        val state: String,
        val rows: List<JsonObject>,
        val total: Int?,
        val nextPage: Int? = null,
        val reason: String? = null
    )

    /**
     * The pull request itself reports how many files it changes. No merge or review rule reads their names,
     * and GitHub ends the file list at 3,000 rows. A large change therefore keeps the reported count.
     */
    fun countedFiles(total: Int?): Feed? = total?.takeIf { it > MAX_LISTED_FILES }?.let { Feed("counted", emptyList(), it, reason = "NAMES_NOT_READ_FOR_LARGE_CHANGE") }

    /** pageMetadata validates Link origin and query before exposing navigation. */
    suspend fun collect(
        field: String?,
        pageMetadata: (JsonElement, Int, Int) -> JsonObject?,
        fetch: suspend (Int) -> JsonElement,
        validate: (JsonObject) -> Boolean = { true },
        checkpoint: suspend (Int) -> Unit = {}
    ): Feed {
        val rows = linkedMapOf<String, JsonObject>()
        var total: Int? = null
        var first: JsonElement? = null
        fun incomplete(page: Int, reason: String) = Feed(if (first == null) "request_failed" else "partial", rows.values.toList(), total, page, reason)
        suspend fun fetchPage(page: Int, attempt: Int = 0): JsonElement {
            try {
                return fetch(page)
            } catch (failure: IOException) {
                // Keep the validated rows and retry only the missing page.
                // Permission failures and long server cooldowns remain terminal.
                val http = failure as? GitHubReadRetry.HttpFailure
                val cooldown = http?.let { GitHubReadRetry.retryAfterMillis(it.retryAfter) } ?: 0L
                if (
                    failure.isLocalPrivacyPolicyRejection() ||
                    http == null &&
                    networkFailureKind(failure) == NetworkFailureKind.UNKNOWN ||
                    networkFailureKind(failure) in setOf(NetworkFailureKind.TLS, NetworkFailureKind.CANCELLED) ||
                    http != null &&
                    http.status != 408 &&
                    !GitHubReadRetry.transientStatus(http.status) ||
                    cooldown > GitHubTransportRecovery.MAX_WAIT_MILLIS
                ) {
                    throw failure
                }
                if (attempt >= 2) throw failure
                delay(maxOf(1_000L shl attempt, cooldown))
                return fetchPage(page, attempt + 1)
            }
        }
        for (page in 1..MAX_PAGES) {
            val body = try {
                checkpoint(page)
                fetchPage(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return incomplete(page, "REQUEST_FAILED")
            }
            if (first == null) first = body
            val envelope = body as? JsonObject
            val values = (if (field == null) body else envelope?.get(field)) as? JsonArray
                ?: return incomplete(page, "INVALID_RESPONSE")
            val count = (envelope?.get("total_count") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            if (field != null && count == null) return incomplete(page, "MISSING_TOTAL")
            if (count != null && (count < 0 || total != null && total != count)) return incomplete(page, "INVENTORY_CHANGED")
            if (count != null) total = count
            val links = pageMetadata(body, page, PAGE_SIZE)
            if (links?.get("pagination_inconsistent") == JsonPrimitive(true) || values.size > PAGE_SIZE) return incomplete(page, "INVALID_PAGINATION")
            for (value in values) {
                val row = value as? JsonObject ?: return incomplete(page, "INVALID_ROW")
                val id = (row["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: if (field == null && "filename" in row) (row["filename"] as? JsonPrimitive)?.contentOrNull else null
                if (id == null || !validate(row) || rows.putIfAbsent(id, row) != null) return incomplete(page, "IDENTITY_CHANGED")
            }
            val expected = total
            if (expected != null && rows.size > expected) return incomplete(page, "INVENTORY_CHANGED")
            val more = (links?.get("has_more") as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
                ?: if (expected != null) rows.size < expected else values.size == PAGE_SIZE
            if (!more) {
                if (expected != null && rows.size != expected) return incomplete(page + 1, "COUNT_MISMATCH")
                return Feed(if (rows.isEmpty()) "empty" else "complete", rows.values.toList(), total ?: rows.size)
            }
            if (values.isEmpty() || expected != null && rows.size >= expected) return incomplete(page + 1, "INVALID_PAGINATION")
        }
        return incomplete(MAX_PAGES + 1, "PAGE_LIMIT")
    }

    /** Rows that still need attention keep their detail first; the original order is preserved. */
    private fun visibleRows(rows: List<JsonObject>, budget: Int): List<JsonObject> {
        val projected = rows.map(::modelRow)
        var remaining = budget
        val chosen = projected.indices.sortedBy { if (settled(projected[it])) 1 else 0 }.take(MAX_ROWS).takeWhile { index ->
            remaining -= projected[index].toString().length
            remaining >= 0
        }
        return chosen.sorted().map(projected::get)
    }

    private fun settled(row: JsonObject): Boolean =
        listOf("conclusion", "state").firstNotNullOfOrNull { (row[it] as? JsonPrimitive)?.contentOrNull }?.lowercase() in settled

    /** GitHub repeats the reporting app's full permission and event lists on every row. Its identity is enough. */
    private fun modelRow(row: JsonObject): JsonObject = JsonObject(
        row.filterKeys(rowFields::contains).filterNot { (key, value) -> key == "details_url" && value == row["html_url"] }
            .mapValues { (_, value) -> if (value is JsonObject) JsonObject(value.filterKeys(ownerFields::contains)) else value }
    )

    fun report(head: String, base: String, feeds: Map<String, Feed>, policy: JsonObject?, threads: Feed, health: GitHubPullRequestHealth? = null): JsonObject = buildJsonObject {
        put("head_sha", head)
        put("base_sha", base)
        put(
            "feeds",
            buildJsonObject {
                val populated = (feeds.values + threads).count { it.rows.isNotEmpty() }
                for ((name, feed) in feeds + ("review_threads" to threads)) {
                    put(
                        name,
                        buildJsonObject {
                            put("state", feed.state)
                            put("observed", feed.rows.size)
                            feed.total?.let { put("total", it) }
                            feed.nextPage?.let { put("next_page", it) }
                            feed.reason?.let { put("reason", it) }
                            // Keep the full collection count while bounding model-facing detail.
                            val visible = visibleRows(feed.rows, DETAIL_BYTES / maxOf(1, populated))
                            put("details_omitted", feed.rows.size - visible.size)
                            put("rows", JsonArray(visible))
                            if (name == "checks" || name == "statuses" || name == "workflows") {
                                put(
                                    "outcomes",
                                    buildJsonObject {
                                        feed.rows.groupingBy { row ->
                                            val field = when {
                                                row["conclusion"] != null && row["conclusion"] != JsonNull -> "conclusion"
                                                row["state"] != null -> "state"
                                                else -> "status"
                                            }
                                            (row[field] as? JsonPrimitive)?.contentOrNull ?: "unknown"
                                        }.eachCount().forEach { (key, count) -> put(key, count) }
                                    }
                                )
                            }
                        }
                    )
                }
            }
        )
        policy?.let { put("branch_policy", it) }
        val effective = EffectiveBranchPolicy.from(policy)
        val policyKnown = effective?.verified == true
        put("required_checks_state", effective?.state ?: "UNKNOWN")
        put("inventory_complete", (feeds.values + threads).all { it.state in setOf("complete", "empty") })
        // The names of the changed files cannot change a merge or review decision.
        val complete = (feeds.filterKeys { it != "files" }.values + threads).all { it.state in setOf("complete", "empty") }
        val reviews = feeds["reviews"]
        val latest = linkedMapOf<String, JsonObject>()
        reviews?.rows?.sortedWith(
            compareBy<JsonObject> {
                (it["submitted_at"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            }.thenBy { (it["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L }
        )?.forEach { review ->
            val user = ((review["user"] as? JsonObject)?.get("login") as? JsonPrimitive)?.contentOrNull
            val state = (review["state"] as? JsonPrimitive)?.contentOrNull
            if (user != null && state in setOf("APPROVED", "CHANGES_REQUESTED", "DISMISSED")) latest[user.lowercase()] = review
        }
        put(
            "latest_decisive_reviews",
            JsonArray(
                latest.values.map { review ->
                    JsonObject(
                        review.filterKeys { it in setOf("id", "user", "state", "commit_id", "submitted_at") } +
                            ("on_selected_head" to JsonPrimitive(review["commit_id"] == JsonPrimitive(head)))
                    )
                }
            )
        )
        val unresolved = threads.rows.count { it["isResolved"] == JsonPrimitive(false) }
        val validThreadStates = threads.rows.all { it["isResolved"] in setOf(JsonPrimitive(true), JsonPrimitive(false)) }
        val exactHealth = health?.takeIf { it.headSha == head && it.baseSha == base }
        put("unresolved_threads", unresolved)
        put("github_review_decision", exactHealth?.review ?: "UNKNOWN")
        put("github_merge_state", exactHealth?.state ?: "UNKNOWN")
        val readiness = when {
            !complete || !policyKnown || !validThreadStates || exactHealth == null -> "unknown"
            exactHealth.eligible && exactHealth.requestedValidationPassed && unresolved == 0 -> "eligible"
            exactHealth.state in setOf("FAILED", "BLOCKED", "CONFLICTS", "DRAFT", "BEHIND", "REVIEW_REQUIRED", "WAITING") -> "blocked"
            else -> "unknown"
        }
        put("merge_readiness", readiness)
        val reason = when {
            exactHealth?.state == "DRAFT" -> "This pull request is still a draft."
            exactHealth?.state == "CONFLICTS" -> "Resolve merge conflicts before continuing."
            !policyKnown -> "Merge rules still need verification."
            !complete || !validThreadStates -> "Merge rules retrieved. Some checks or review details still need verification."
            unresolved > 0 -> "Review discussions are still open."
            readiness == "eligible" -> "Checks and reviews passed for this revision."
            else -> exactHealth?.detail ?: "Refresh the pull request to verify its current revision."
        }
        put("reason", reason)
        put("authority", "OBSERVATIONS_ONLY")
    }

    fun revision(value: JsonObject, side: String): String? =
        (((value[side] as? JsonObject)?.get("sha")) as? JsonPrimitive)?.contentOrNull?.takeIf(sha::matches)
}
