package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage
import dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Remote traversal identity and coverage are separate from retained local fragment cursors. */
internal class GitHubPaginationBoundary(
    private val epochMillis: () -> Long = System::currentTimeMillis,
    private val now: () -> Long = System::nanoTime
) {
    private data class End(val page: Int, val at: Long, val errorCode: String? = null)
    private data class Page(val identities: Set<String>, val at: Long, val observedAtMillis: Long, val terminal: Boolean, val checks: dev.chungjungsoo.gptmobile.data.github.GitHubMovingCheckList.Page? = null)
    private data class Pending(val page: Int, val at: Long)
    private data class Traversal(
        val generation: Long,
        val receiptGeneration: GitHubComparisonPage.Generation,
        val startedAtMillis: Long,
        val pages: MutableMap<Int, Page> = linkedMapOf(),
        val pending: MutableMap<Long, Pending> = linkedMapOf(),
        val cursors: MutableMap<String, Int> = linkedMapOf(),
        val issuedIssueCursors: MutableMap<String, Int> = linkedMapOf(),
        var total: Int? = null,
        var changed: Boolean = false,
        var inconsistent: Boolean = false
    )
    internal data class Observation(val query: String, val generation: Long, val id: Long, val receiptGeneration: GitHubComparisonPage.Generation)
    internal data class Assessment(val data: JsonObject, val errorCode: String? = null, val generation: GitHubComparisonPage.Generation? = null)
    internal data class Dispatch(
        val observation: Observation? = null,
        val completedPage: Int? = null,
        val errorCode: String? = null,
        val checkpointExpired: Boolean = false,
        val issuedExpiredIssueCursor: Boolean = false
    )
    private val ends = linkedMapOf<String, End>()
    private val traversals = linkedMapOf<String, Traversal>()
    private var sequence = 0L

    private fun traversal(key: String, startsLiveRefresh: Boolean = false): Traversal = traversals.getOrPut(key) {
        Traversal(++sequence, GitHubComparisonPage.newGeneration(startsLiveRefresh), epochMillis())
    }

    private fun reset(key: String) {
        val previous = traversals[key]
        val aliases = traversals.filterValues { it === previous }.keys + key
        aliases.forEach {
            traversals.remove(it)
            ends.remove(it)
        }
    }

    private fun key(operation: String, args: JsonObject, result: JsonObject? = null): String {
        if (operation == "github_issue" && args["action"] == JsonPrimitive("list_milestones")) {
            val identity = (result?.get("repository_id") ?: args["expected_repository_id"])?.let {
                mapOf("expected_repository_id" to it)
            }.orEmpty()
            return operation + JsonObject((dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.arguments(operation, args) + identity).toSortedMap())
        }
        if (operation == "github_context" && args["action"] == JsonPrimitive("list_organization_repositories")) {
            return operation + dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery.queryIdentity(args, result)
        }
        if (operation == "github_context" && args["action"] == JsonPrimitive("changed_since")) {
            // The first page can use a mutable base ref, while the exact
            // continuation uses its resolved immutable SHA. Both are one
            // traversal only when the response proves the same pinned pair.
            fun sha(value: kotlinx.serialization.json.JsonElement?): String? =
                (value as? JsonPrimitive)?.content?.takeIf {
                    it.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}"))
                }?.lowercase()
            val base = sha(result?.get("base_sha") ?: args["base"] ?: args["base_sha"])
            val head = sha(result?.get("head_sha") ?: GitHubComparisonPage.pinnedHead(args))
            if (base != null && head != null) {
                val pinned = buildJsonObject {
                    put("action", "changed_since")
                    for (field in listOf("owner", "repo")) {
                        (args[field] as? JsonPrimitive)?.takeIf { it.isString }?.let {
                            put(field, it.content.lowercase())
                        }
                    }
                    put("base_sha", base)
                    put("head_sha", head)
                    put("include_patches", args["include_patches"] == JsonPrimitive(true))
                    put("per_page", result?.get("effective_per_page") ?: args["per_page"] ?: JsonPrimitive(100))
                }
                return "$operation:$pinned"
            }
        }
        return operation + dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.arguments(operation, args, result?.get("commit_sha"))
    }
    private fun page(args: JsonObject) = (args["page"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
    private fun pinnedComparison(operation: String, args: JsonObject) = operation == "github_context" &&
        args["action"] == JsonPrimitive("changed_since") &&
        dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(args["base"] ?: args["base_sha"]) != null &&
        GitHubComparisonPage.pinnedHead(args) != null

    /** Immutable commit ancestry/diffs can outlive mutable list observations, never an in-flight request. */
    private fun coverageAgeMillis(operation: String, args: JsonObject): Long {
        fun immutableSelectors(vararg fields: String): Boolean {
            val selectors = fields.mapNotNull(args::get)
            val revision = selectors.firstNotNullOfOrNull(dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery::commitSha) ?: return false
            return selectors.all { dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(it) == revision }
        }
        if (pinnedComparison(operation, args) && immutableSelectors("base", "base_sha") && immutableSelectors("commit_sha", "ref", "branch")) return IMMUTABLE_MAX_AGE_MILLIS
        if (operation != "github_context" || args["action"] != JsonPrimitive("list_commits")) return MAX_AGE_MILLIS
        return if (immutableSelectors("commit_sha", "ref", "branch")) IMMUTABLE_MAX_AGE_MILLIS else MAX_AGE_MILLIS
    }

    private fun liveFirstPage(args: JsonObject) = page(args) == 1 &&
        (args["verify_live"] == JsonPrimitive(true) || args["refresh"] == JsonPrimitive(true))

    // The failure digest bounds a search for one failed job. Its continuation
    // advances that search without publishing a page of workflow jobs.
    private fun numberedRemotePage(operation: String, args: JsonObject): Boolean {
        val action = (args["action"] as? JsonPrimitive)?.content
        // A PR context, commit, or branch dependency is one resource, not a
        // numbered collection. These action names are resolved by nativeArguments.
        if (operation == "github_pr" && action == "pr_context") return false
        if (operation == "github_context" && action in setOf("get_commit_detail", "branch_dependencies")) return false
        return "view_cursor" !in args &&
            "index_cursor" !in args &&
            args["action"] !in setOf(
                JsonPrimitive("workflow_catalog"),
                JsonPrimitive("search_repository"),
                JsonPrimitive("ci_failure_digest"),
                // Log windows are local text excerpts, not remote record collection pages.
                JsonPrimitive("get_job_logs")
            )
    }

    fun expectsNumberedRemotePage(operation: String, args: JsonObject): Boolean =
        numberedRemotePage(operation, args)

    private fun fillingFirstPage(key: String, args: JsonObject): Boolean {
        val stored = traversals[key] ?: return false
        return args["verify_live"] != JsonPrimitive(true) &&
            args["refresh"] != JsonPrimitive(true) &&
            stored.pages.values.all { now() - it.at in 0..30_000_000_000L } &&
            !stored.changed &&
            stored.pages.isNotEmpty() &&
            1 !in stored.pages
    }

    @Synchronized fun completedPage(operation: String, args: JsonObject): Int? {
        if (!numberedRemotePage(operation, args)) return null
        val key = key(operation, args)
        val end = ends[key]
        // A first-page request starts a fresh observation epoch. A live
        // continuation on page 2+ belongs to that same epoch; clearing it
        // would make a complete remote traversal appear to contain one page.
        if (page(args) == 1 && !fillingFirstPage(key, args) && (liveFirstPage(args) || !pinnedComparison(operation, args))) {
            reset(key)
            return null
        }
        if (end == null) return null
        if (now() - end.at !in 0..30_000_000_000L) {
            reset(key)
            return null
        }
        return end.page.takeIf { page(args) > it }
    }

    private fun cursor(operation: String, args: JsonObject): String? {
        val token = (args["after"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
        val raw = if (operation == "github_issue" && args["action"] == JsonPrimitive("list_issues")) token.split(':', limit = 3).getOrNull(2) ?: token else token
        return dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(raw)
    }

    private fun continuesObservedIssueInventory(operation: String, args: JsonObject, state: Traversal): Boolean =
        operation == "github_issue" &&
            args["action"] == JsonPrimitive("list_issues") &&
            page(args) > 1 &&
            cursor(operation, args) != null &&
            1 in state.pages

    // The full issued token, not the provider's unwrapped cursor or a guessed
    // page number, identifies the exact continuation within this traversal.
    private fun issueCursorDigest(args: JsonObject): String? =
        (args["after"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 4096 }
            ?.content?.let(dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore::digest)

    private fun issuedIssueContinuation(operation: String, args: JsonObject, state: Traversal): Boolean {
        if (!continuesObservedIssueInventory(operation, args, state) || state.changed || state.inconsistent) return false
        val number = page(args)
        val hash = issueCursorDigest(args) ?: return false
        return number in 2..1000 && state.pages[number - 1]?.terminal == false && state.issuedIssueCursors[hash] == number
    }

    fun checkpointKey(operation: String, args: JsonObject, result: JsonObject? = null): String =
        dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(key(operation, args, result))

    @Synchronized fun needsRestore(operation: String, args: JsonObject): Boolean =
        numberedRemotePage(operation, args) && page(args) > 1 && key(operation, args) !in traversals

    /** Only hashes and the exact scoped query identity are retained, never remote issue/source bodies. */
    @Synchronized fun checkpoint(operation: String, args: JsonObject, result: JsonObject): Pair<String, JsonObject>? {
        if (!numberedRemotePage(operation, args) ||
            "pagination_progress" !in result ||
            result["reason"] == JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED") ||
            result["reason"] == JsonPrimitive("COMPARISON_TARGET_MISMATCH") ||
            result["files_total_scope"] == JsonPrimitive("CONFIRMED_DIFFERENCES_ONLY")
        ) {
            return null
        }
        val query = key(operation, args, result)
        val state = traversals[query] ?: return null
        if (state.pages.isEmpty()) return null
        val instant = epochMillis()
        val snapshot = buildJsonObject {
            put("schema", "github.pagination-checkpoint.v1")
            put("query_id", checkpointKey(operation, args, result))
            put("operation", operation)
            put("pagination_generation", state.receiptGeneration.evidence())
            put("started_at_ms", state.startedAtMillis)
            put("saved_at_ms", instant)
            put("changed", state.changed)
            put("inconsistent", state.inconsistent)
            state.total?.let { put("total", it) }
            put(
                "pages",
                JsonArray(
                    state.pages.entries.sortedBy { it.key }.map { (page, value) ->
                        buildJsonObject {
                            put("page", page)
                            put("observed_at_ms", value.observedAtMillis)
                            put("terminal", value.terminal)
                            put("identities", JsonArray(value.identities.sorted().map(::JsonPrimitive)))
                        }
                    }
                )
            )
            put("cursors", JsonObject(state.cursors.mapValues { JsonPrimitive(it.value) }))
            if (state.issuedIssueCursors.isNotEmpty()) {
                put("issued_issue_cursors", JsonObject(state.issuedIssueCursors.mapValues { JsonPrimitive(it.value) }))
            }
        }
        return checkpointKey(operation, args, result) to snapshot
    }

    /** A checkpoint is observation data, never permission; the caller revalidates authority before loading it. */
    @Synchronized fun restore(operation: String, args: JsonObject, snapshot: JsonObject): String {
        if (!needsRestore(operation, args)) return "NOT_NEEDED"
        if (snapshot["schema"] != JsonPrimitive("github.pagination-checkpoint.v1")) return "MALFORMED"
        if (snapshot["query_id"] != JsonPrimitive(checkpointKey(operation, args)) || snapshot["operation"] != JsonPrimitive(operation)) return "CONTEXT_MISMATCH"
        if (snapshot["generation_ambiguous"] == JsonPrimitive(true)) return "GENERATION_AMBIGUOUS"
        val generation = GitHubComparisonPage.generation(snapshot) ?: return "MALFORMED"
        fun JsonObject.long(field: String): Long? = (get(field) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        fun JsonObject.flag(field: String): Boolean? = (get(field) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val instant = epochMillis()
        val saved = snapshot.long("saved_at_ms") ?: return "MALFORMED"
        val started = snapshot.long("started_at_ms") ?: return "MALFORMED"
        if (started > saved || started < 0 || saved < 0) return "MALFORMED"
        val maximumAge = coverageAgeMillis(operation, args)
        // Clock rollback cannot establish that a previously issued cursor expired.
        if (instant < saved) return "EXPIRED"
        var expired = instant - saved > maximumAge
        val changed = snapshot.flag("changed") ?: return "MALFORMED"
        val inconsistent = snapshot.flag("inconsistent") ?: return "MALFORMED"
        val total = if ("total" in snapshot) snapshot.long("total")?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: return "MALFORMED" else null
        val pages = snapshot["pages"] as? JsonArray ?: return "MALFORMED"
        if (pages.size !in 1..GitHubComparisonPage.MAX_COVERAGE_PAGES) return "MALFORMED"
        val restored = Traversal(++sequence, generation, started, total = total, changed = changed, inconsistent = inconsistent)
        val monotonic = now()
        for (raw in pages) {
            val item = raw as? JsonObject ?: return "MALFORMED"
            val number = item.long("page")?.takeIf { it in 1..1000 }?.toInt() ?: return "MALFORMED"
            val at = item.long("observed_at_ms") ?: return "MALFORMED"
            val terminal = item.flag("terminal") ?: return "MALFORMED"
            val ids = item["identities"] as? JsonArray ?: return "MALFORMED"
            if (number in restored.pages || at > saved || at < started || ids.size > 2048) return "MALFORMED"
            if (instant - at > maximumAge) expired = true
            val identities = ids.map { value ->
                (value as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-z_]+:[a-f0-9]{64}")) }?.content ?: return "MALFORMED"
            }.toSet()
            if (identities.size != ids.size) return "MALFORMED"
            restored.pages[number] = Page(identities, monotonic - (instant - at).coerceAtMost(maximumAge) * 1_000_000L, at, terminal)
        }
        val cursors = snapshot["cursors"] as? JsonObject ?: return "MALFORMED"
        if (cursors.size > GitHubComparisonPage.MAX_COVERAGE_PAGES) return "MALFORMED"
        for ((cursor, raw) in cursors) {
            val number = (raw as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return "MALFORMED"
            if (!cursor.matches(Regex("[a-f0-9]{64}")) || number !in restored.pages) return "MALFORMED"
            restored.cursors[cursor] = number
        }
        val issued = if ("issued_issue_cursors" in snapshot) {
            snapshot["issued_issue_cursors"] as? JsonObject ?: return "MALFORMED"
        } else {
            JsonObject(emptyMap())
        }
        if (issued.size > GitHubComparisonPage.MAX_COVERAGE_PAGES) return "MALFORMED"
        for ((hash, raw) in issued) {
            val number = (raw as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return "MALFORMED"
            if (!hash.matches(Regex("[a-f0-9]{64}")) ||
                number !in 2..1000 ||
                restored.pages[number - 1]?.terminal != false ||
                number in restored.issuedIssueCursors.values
            ) {
                return "MALFORMED"
            }
            restored.issuedIssueCursors[hash] = number
        }
        // Conflicting native cursor issuances cannot authorize either a continuation
        // or a restart, even when the original pages have also expired.
        if ((changed || inconsistent) && continuesObservedIssueInventory(operation, args, restored)) return "INCONSISTENT"
        // An expired snapshot is never installed as current coverage. Only a
        // fully validated issued cursor can authorize proposing a fresh read.
        if (expired) {
            return if (issuedIssueContinuation(operation, args, restored)) "EXPIRED_ISSUED_ISSUE_CURSOR" else "EXPIRED"
        }
        // An older partial snapshot cannot erase newer local pages that arrived while storage was loading.
        val query = key(operation, args)
        if (query in traversals) return "NOT_NEEDED"
        traversals[query] = restored
        while (traversals.size > 128) reset(traversals.keys.first())
        return "RESTORED"
    }

    /** The completion guard and generation ownership must be one atomic dispatch decision. */
    @Synchronized fun preparePage(operation: String, args: JsonObject): Dispatch {
        val completed = completedPage(operation, args)
        if (completed == null && numberedRemotePage(operation, args)) {
            val identity = key(operation, args)
            var state = traversals[identity]
            if (state?.pages?.values?.any { now() - it.at !in 0..coverageAgeMillis(operation, args) * 1_000_000L } == true) {
                // A continuation of an observed issue inventory cannot keep
                // accumulating full coverage after its first page expires.
                // Preserve the old generation for explicit restart and reporting.
                if (continuesObservedIssueInventory(operation, args, state)) {
                    return Dispatch(
                        completedPage = state.pages.keys.maxOrNull(),
                        errorCode = "GITHUB_PAGINATION_INCOMPLETE",
                        checkpointExpired = true,
                        issuedExpiredIssueCursor = issuedIssueContinuation(operation, args, state)
                    )
                }
                reset(identity)
                state = null
            }
            state?.pending?.entries?.removeAll { now() - it.value.at !in 0..300_000_000_000L }
            val number = page(args)
            val repeatedCursor = cursor(operation, args)?.let { state?.cursors?.get(it) }?.let { it != number } == true
            val observed = state?.pages?.keys.orEmpty() + state?.pending?.values.orEmpty().map { it.page }
            if (repeatedCursor || number !in observed && observed.size >= GitHubComparisonPage.MAX_COVERAGE_PAGES) {
                return Dispatch(completedPage = state?.pages?.keys?.maxOrNull() ?: number, errorCode = if (repeatedCursor) "GITHUB_PAGINATION_STALLED" else "GITHUB_PAGINATION_LIMIT")
            }
        }
        return if (completed != null) Dispatch(completedPage = completed, errorCode = completionError(operation, args)) else Dispatch(observation = beginPage(operation, args))
    }

    /** Observe dispatch ownership so a delayed response cannot join a newer live traversal. */
    @Synchronized fun beginPage(operation: String, args: JsonObject): Observation? {
        if (!numberedRemotePage(operation, args)) return null
        val key = key(operation, args)
        val state = traversal(key, liveFirstPage(args))
        val id = ++sequence
        state.pending[id] = Pending(page(args), now())
        while (state.pending.size > GitHubComparisonPage.MAX_COVERAGE_PAGES) state.pending.remove(state.pending.keys.first())
        while (traversals.size > 128) reset(traversals.keys.first())
        return Observation(key, state.generation, id, state.receiptGeneration)
    }

    @Synchronized fun cancelPage(observation: Observation?) {
        if (observation == null) return
        traversals[observation.query]?.takeIf { it.generation == observation.generation }?.pending?.remove(observation.id)
    }

    private fun superseded(args: JsonObject, observation: Observation): Assessment = Assessment(
        buildJsonObject {
            put("reason", "SUPERSEDED_PAGINATION_GENERATION")
            put("complete", false)
            put("has_more", false)
            put("traversal_state", "SUPERSEDED")
            put("message", "A newer live traversal replaced this response. Continue from its retained pages; this older response cannot establish coverage.")
            put(
                "pagination_progress",
                buildJsonObject {
                    put("schema", "github.pagination-progress.v1")
                    put("remote_page", page(args))
                    put("complete", false)
                    put("acceptance_status", "NOT_MEASURED")
                }
            )
        },
        "GITHUB_PAGINATION_INCOMPLETE",
        observation.receiptGeneration
    )

    private fun isCommitStatus(operation: String, args: JsonObject): Boolean =
        operation == "github_context" && args["action"] in setOf(JsonPrimitive("checks"), JsonPrimitive("get_commit_status_summary"))

    private fun commitStatusCollections(result: JsonObject): Map<String, JsonObject> =
        listOf("check_runs" to "check_details", "statuses" to "status_details").mapNotNull { (name, field) ->
            (result[field] as? JsonObject)?.let { name to it }
        }.toMap()

    private fun rows(operation: String, args: JsonObject, result: JsonObject): Map<String, JsonArray> {
        if (isCommitStatus(operation, args)) {
            val statusCollections = commitStatusCollections(result)
            if (statusCollections.isNotEmpty()) {
                return statusCollections.mapNotNull { (name, detail) ->
                    (detail[name] as? JsonArray)?.let { name to it }
                }.toMap()
            }
        }
        if (operation == "github_pr" && args["action"] == JsonPrimitive("copilot_tasks")) {
            // An empty task list is a valid discovery result. Missing or malformed
            // task data must not borrow coverage from an unrelated collection.
            val tasks = result["tasks"] as? JsonArray ?: return emptyMap()
            val malformed = tasks.any { row ->
                val id = ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
                id.isNullOrBlank() || id.length > 256 || id.any(Char::isISOControl)
            }
            if (malformed) return emptyMap()
            return mapOf("tasks" to tasks)
        }
        val upstream = result["upstream_record_ids"] as? JsonArray
        if (!upstream.isNullOrEmpty()) return mapOf("upstream_record_ids" to upstream)
        val direct = result.filter { (name, value) -> name in COLLECTIONS && value is JsonArray }.mapValues { it.value as JsonArray }
        if (direct.isNotEmpty()) return direct
        // Commit status summaries store the actual check rows inside check_details.
        val nested = (result["check_details"] as? JsonObject)?.get("check_runs") as? JsonArray
        return if (nested != null) mapOf("check_runs" to nested) else emptyMap()
    }

    private fun identity(collection: String, row: JsonElement, branchList: Boolean): String {
        val objectRow = row as? JsonObject
        // The same blob SHA can occur at multiple changed filenames. A file
        // collection is identified by path, not by its shared content digest.
        val value = objectRow?.let {
            when {
                branchList && collection == "items" -> (it["name"] as? JsonPrimitive)?.takeIf { name -> name.isString && name.content.isNotBlank() } ?: row
                collection == "files" -> it["filename"] ?: it["path"] ?: it["sha"] ?: it["id"]
                else -> it["id"] ?: it["node_id"] ?: it["sha"] ?: it["number"] ?: it["path"]
            }
        } ?: row
        return collection + ":" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(value.toString())
    }

    private fun reportedTotal(operation: String, args: JsonObject, result: JsonObject): Int? {
        if (isCommitStatus(operation, args)) {
            val details = commitStatusCollections(result)
            if (details.isNotEmpty()) {
                val totals = details.values.map { (it["total_count"] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { total -> total >= 0 } ?: return null }
                return totals.sumOf { it.toLong() }.takeIf { it <= Int.MAX_VALUE }?.toInt()
            }
        }
        val comparisonFiles = if (
            operation == "github_context" &&
            args["action"] == JsonPrimitive("changed_since")
        ) {
            result["files_total"]
        } else {
            null
        }
        val upstream = comparisonFiles ?: result["total_count"] ?: (result["check_details"] as? JsonObject)?.get("total_count")
        return (upstream as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it >= 0 }
    }

    /** A PR context is a singleton, but its explicitly requested file page must be real. */
    private fun assessPrContextFilePage(args: JsonObject, result: JsonObject): Assessment {
        if (result["files_included"] != JsonPrimitive(true)) return Assessment(result)
        val pageNumber = page(args)
        val total = (result["files_total"] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it >= 0 }
        val files = result["files"] as? JsonArray
        val coverage = result["changed_file_coverage"] as? JsonObject
        val size = (result["effective_per_page"] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 1..100 } ?: 30
        val reachableTotal = total?.coerceAtMost(GitHubPullFileInventory.REST_LIMIT)
        val expectedRows = reachableTotal?.let { (it.toLong() - (pageNumber.toLong() - 1L) * size).coerceIn(0L, size.toLong()).toInt() }
        val claimedRows = (result["files_returned"] as? JsonPrimitive)?.content?.toIntOrNull()
        val allFilesObserved = GitHubPullFileInventory.provesComplete(result, total)
        val expectedMore = reachableTotal?.let { !allFilesObserved && pageNumber.toLong() * size < it }
        if (
            pageNumber > 0 &&
            reachableTotal != null &&
            (pageNumber - 1L) * size < maxOf(1, reachableTotal) &&
            expectedRows != null &&
            coverage?.get("reason") == null &&
            files?.size == expectedRows &&
            claimedRows == expectedRows &&
            result["has_more"] == JsonPrimitive(expectedMore == true)
        ) {
            return Assessment(result)
        }

        val progress = buildJsonObject {
            put("schema", "github.pagination-progress.v1")
            put("remote_page", pageNumber)
            put("remote_pages_observed", coverage?.get("remote_pages_observed") ?: JsonArray(listOf(JsonPrimitive(pageNumber))))
            put("upstream_rows_returned", files?.size ?: 0)
            put("unique_records_observed", coverage?.get("observed_unique") ?: JsonPrimitive(files?.size ?: 0))
            total?.let { put("reported_total", it) }
            put("contiguous_from_first_page", pageNumber == 1 && coverage?.containsKey("first_unobserved_page") != true)
            if (coverage?.get("reason") == JsonPrimitive("MISSING_PR_FILE_PAGES") && total != null && expectedRows != null && expectedRows == files?.size && claimedRows == expectedRows) {
                (coverage["first_unobserved_page"] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 1..1000 && it != pageNumber && (it - 1L) * size < total.coerceAtMost(GitHubPullFileInventory.REST_LIMIT) }?.let { put("first_unobserved_page", it) }
            }
            put("complete", false)
            put("acceptance_status", "NOT_MEASURED")
        }
        val missing = files == null || files.isEmpty() && (expectedRows ?: 0) > 0
        return Assessment(
            JsonObject(
                result.filterKeys { it != "files_continuation" } + buildJsonObject {
                    put("reason", if (missing) "MISSING_REMOTE_RECORD_COLLECTION" else "INCOMPLETE_REMOTE_COVERAGE")
                    put("has_more", false)
                    put("upstream_has_more", result["has_more"] ?: JsonPrimitive(false))
                    put("complete", false)
                    put("traversal_state", "INCOMPLETE")
                    put("pagination_progress", progress)
                    val gap = coverage?.get("missing")
                    put(
                        "message",
                        when {
                            coverage?.get("reason") == JsonPrimitive("GITHUB_PR_FILE_LIMIT") -> "GitHub caps PR file lists at 3000. Missing $gap distinct filenames. Use the authorized Gateway mirror at this PR base and head."
                            "first_unobserved_page" in progress -> "Read the missing file page at the retained PR base and head."
                            else -> "Requested PR file coverage is incomplete. Refresh page 1 with verify_live=true and follow its pinned file continuations."
                        }
                    )
                }
            ),
            "GITHUB_PAGINATION_INCOMPLETE"
        )
    }

    /** Compare stable record identifiers, including earlier nonadjacent pages and reordered rows. */
    @Synchronized fun assessPage(operation: String, args: JsonObject, result: JsonObject, observation: Observation? = null): Assessment {
        if (operation == "github_pr" && args["action"] == JsonPrimitive("pr_context")) {
            return assessPrContextFilePage(args, result)
        }
        // An in-progress directory walk has no numbered page yet. Its pins
        // still have to match before the caller can retain or resume it.
        val comparison = operation == "github_context" && args["action"] == JsonPrimitive("changed_since")
        val mismatch = comparison && GitHubComparisonPage.conflictingPins(args, result)
        if (!numberedRemotePage(operation, args) || "has_more" !in result && !mismatch) {
            cancelPage(observation)
            return Assessment(result)
        }
        val dispatched = observation?.let { token ->
            traversals[token.query]?.takeIf { state ->
                state.generation == token.generation && state.pending[token.id]?.let { now() - it.at in 0..300_000_000_000L } == true
            }
        }
        if (observation != null && dispatched == null) return superseded(args, observation)
        if (observation != null) dispatched?.pending?.remove(observation.id)
        if (comparison) {
            // A partial tree describes a lower bound, not a new page of the file inventory.
            // Never let that sample replace a finished page or poison its generation.
            val partial = result["files_total_scope"] == JsonPrimitive("CONFIRMED_DIFFERENCES_ONLY")
            if (mismatch || partial) {
                val retained = if (mismatch) emptyMap() else result - setOf("continuation", "continuation_call", "remote_continuations", "next_page")
                val observed = !mismatch && result["files"] is JsonArray
                val immutable = observed && coverageAgeMillis(operation, args) == IMMUTABLE_MAX_AGE_MILLIS
                val failure = buildJsonObject {
                    put("reason", if (mismatch) "COMPARISON_TARGET_MISMATCH" else "INCONSISTENT_REMOTE_PAGINATION")
                    put("complete", false)
                    put("has_more", false)
                    put("upstream_has_more", result["has_more"] == JsonPrimitive(true))
                    put("traversal_state", "INCOMPLETE")
                    put(
                        "pagination_progress",
                        buildJsonObject {
                            put("schema", "github.pagination-progress.v1")
                            put("remote_page", page(args))
                            put("remote_pages_observed", JsonArray(if (observed) listOf(JsonPrimitive(page(args))) else emptyList()))
                            put("coverage_source_policy", if (immutable) "IMMUTABLE_REVISION" else "MUTABLE_OBSERVATION")
                            put("contiguous_from_first_page", observed && page(args) == 1)
                            if (immutable) GitHubComparisonPage.pinnedHead(args)?.let { put("source_revision", it) }
                            put("upstream_changed_during_traversal", false)
                            put("complete", false)
                            put("acceptance_status", "NOT_MEASURED")
                        }
                    )
                    put(
                        "message",
                        if (mismatch) {
                            "The comparison returned a different revision. Check the exact base_sha and commit_sha before continuing."
                        } else {
                            "Tree discovery did not establish the full file list. Keep confirmed differences only. Inspect the tree status before resuming at the same revisions."
                        }
                    )
                }
                return Assessment(JsonObject(retained + failure), "GITHUB_PAGINATION_INCOMPLETE", observation?.receiptGeneration)
            }
        }
        val searchIncomplete = args["action"] in SEARCH_ACTIONS && result["incomplete_results"] != JsonPrimitive(false)
        val collections = rows(operation, args, result)
        if (collections.isEmpty()) {
            // A successful envelope with no record collection cannot establish
            // coverage when the provider advertises records or another page.
            // An explicitly empty terminal result remains valid.
            val reportedTotal = reportedTotal(operation, args, result)
            // A zero-result first page is a complete empty collection. A
            // later zero-result page cannot erase previously observed records.
            if (!(operation == "github_pr" && args["action"] == JsonPrimitive("copilot_tasks")) &&
                !searchIncomplete &&
                reportedTotal == 0 &&
                result["has_more"] == JsonPrimitive(false) &&
                page(args) == 1 &&
                traversals[key(operation, args)]?.pages?.isEmpty() != false
            ) {
                return Assessment(result)
            }
            val number = page(args)
            val progress = buildJsonObject {
                put("schema", "github.pagination-progress.v1")
                put("remote_page", number)
                put("remote_pages_observed", JsonArray(listOf(JsonPrimitive(number))))
                put("upstream_rows_returned", 0)
                put("unique_records_observed", 0)
                put("new_records_on_page", 0)
                put("duplicate_records_on_page", 0)
                reportedTotal?.let { put("reported_total", it) }
                put("contiguous_from_first_page", number == 1)
                put("upstream_changed_during_traversal", false)
                put("complete", false)
                put("acceptance_status", "NOT_MEASURED")
            }
            val withoutContinuations = result.filterKeys {
                it !in setOf("continuation", "continuation_call", "remote_continuations", "next_page")
            }
            val failureBody = buildJsonObject {
                put("reason", "MISSING_REMOTE_RECORD_COLLECTION")
                put("complete", false)
                put("has_more", false)
                put("traversal_state", "INCOMPLETE")
                put("upstream_has_more", result["has_more"] ?: JsonPrimitive(false))
                put("pagination_progress", progress)
                put("message", "Remote coverage is unverified: no record collection was returned. Refresh page 1 with verify_live=true before accepting evidence.")
            }
            return Assessment(JsonObject(withoutContinuations + failureBody), "GITHUB_PAGINATION_INCOMPLETE")
        }
        val key = key(operation, args, result)
        if (observation == null &&
            page(args) == 1 &&
            !fillingFirstPage(key, args) &&
            operation == "github_context" &&
            args["action"] in setOf(JsonPrimitive("changed_since"), JsonPrimitive("list_commits")) &&
            (liveFirstPage(args) || !pinnedComparison(operation, args))
        ) {
            // Page one can resolve a symbolic ref. Restart the traversal under
            // its observed immutable key, which was unavailable before dispatch.
            reset(key)
        }
        if (isCommitStatus(operation, args) &&
            dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.arguments(operation, args, result["commit_sha"]).containsKey("observed_commit_sha")
        ) {
            val rejected = buildJsonObject {
                put("reason", "CHECK_TARGET_MISMATCH")
                put("complete", false)
                put("has_more", false)
                put("traversal_state", "INCOMPLETE")
                put("message", "The returned check inventory belongs to a different commit. Refresh the requested commit before accepting coverage.")
                put(
                    "pagination_progress",
                    buildJsonObject {
                        put("schema", "github.pagination-progress.v1")
                        put("remote_page", page(args))
                        put("complete", false)
                        put("acceptance_status", "NOT_MEASURED")
                    }
                )
            }
            return Assessment(
                rejected,
                "GITHUB_PAGINATION_INCOMPLETE"
            )
        }
        if (observation != null && observation.query != key) {
            // A symbolic first page resolves its immutable key only in the response.
            // An explicit refresh replaces that key; ordinary reads may reuse its coverage.
            val existing = traversals[key]
            if (existing != null && existing.generation > observation.generation) return superseded(args, observation)
            val resolved = if (liveFirstPage(args)) requireNotNull(dispatched) else existing ?: requireNotNull(dispatched)
            if (liveFirstPage(args)) reset(key)
            traversals[key] = resolved
            traversals[observation.query] = resolved
        }
        val state = traversal(key, liveFirstPage(args))
        val comparisonLimited = comparison && GitHubComparisonPage.exceedsCoverageLimit(result)
        if (state.pages.values.any { now() - it.at !in 0..coverageAgeMillis(operation, args) * 1_000_000L }) {
            if (continuesObservedIssueInventory(operation, args, state)) {
                return Assessment(
                    buildJsonObject {
                        put("reason", "PAGINATION_CHECKPOINT_EXPIRED")
                        put("complete", false)
                        put("has_more", false)
                        put("traversal_state", "INCOMPLETE")
                        put("message", "Earlier issue pages expired while the read was in flight. Its records cannot complete the expired inventory.")
                        put(
                            "pagination_progress",
                            buildJsonObject {
                                put("schema", "github.pagination-progress.v1")
                                put("remote_page", page(args))
                                put("complete", false)
                                put("acceptance_status", "NOT_MEASURED")
                            }
                        )
                    },
                    "GITHUB_PAGINATION_INCOMPLETE",
                    state.receiptGeneration
                )
            }
            state.pages.clear()
            state.cursors.clear()
            state.issuedIssueCursors.clear()
            state.total = null
            state.changed = false
            state.inconsistent = false
        }
        state.pending.entries.removeAll { now() - it.value.at !in 0..300_000_000_000L }
        val number = page(args)
        val cursor = cursor(operation, args)
        val repeatedCursor = cursor?.let { state.cursors[it] }?.let { it != number } == true
        if (cursor != null && !repeatedCursor) state.cursors[cursor] = number
        val branchList = operation == "github_context" && args["action"] == JsonPrimitive("list_branches")
        val tagList = operation == "github_release" && args["action"] == JsonPrimitive("list_tags")
        val rowIds = collections.mapValues { (collection, values) -> values.map { identity(collection, it, branchList || tagList) } }
        val identities = rowIds.values.flatMapTo(mutableSetOf()) { it }
        val earlier = state.pages.filterKeys { it < number }.values.flatMapTo(mutableSetOf()) { it.identities }
        val previous = state.pages[number]
        if (previous != null && previous.identities != identities) state.changed = true
        if ((result["pagination_progress"] as? JsonObject)?.get("upstream_changed_during_traversal") == JsonPrimitive(true)) state.changed = true
        val total = reportedTotal(operation, args, result)
        if (state.total != null && total != null && state.total != total) state.changed = true
        if (state.total == null) state.total = total
        state.inconsistent = state.inconsistent || searchIncomplete || result["pagination_inconsistent"] == JsonPrimitive(true) || result["tree_complete"] == JsonPrimitive(false)
        val upstreamMore = if (comparisonLimited) result["upstream_has_more"] ?: result["has_more"] else result["has_more"]
        val checkPage = if (isCommitStatus(operation, args)) dev.chungjungsoo.gptmobile.data.github.GitHubMovingCheckList.page(result["check_details"] as? JsonObject, upstreamMore == JsonPrimitive(true)) else null
        state.pages[number] = Page(identities, now(), epochMillis(), upstreamMore == JsonPrimitive(false), checkPage)
        while (traversals.size > 128) reset(traversals.keys.first())
        // Keep memory bounded without silently claiming complete coverage of a truncated traversal.
        if (state.pages.size > GitHubComparisonPage.MAX_COVERAGE_PAGES) {
            state.pages.remove(state.pages.keys.min())
            // An explicit comparison cap already disqualifies coverage. Evicting
            // bounded observations is not evidence that its immutable source moved.
            if (!comparisonLimited) state.changed = true
        }
        val all = state.pages.values.flatMapTo(mutableSetOf()) { it.identities }
        val overlap = identities.count { it in earlier }
        // Offset pages can overlap when repository inventories or their mutable records move between reads.
        // Even a matching check total cannot establish which rows shared the same observation.
        val commitChecks = isCommitStatus(operation, args) && "check_runs" in collections
        val releaseList = operation == "github_release" && args["action"] == JsonPrimitive("list_releases")
        val commitList = operation == "github_context" && args["action"] == JsonPrimitive("list_commits")
        val organizationRepositories = operation == "github_context" && args["action"] == JsonPrimitive("list_organization_repositories")
        val milestoneList = operation == "github_issue" && args["action"] == JsonPrimitive("list_milestones")
        if (branchList || tagList || releaseList || commitList || organizationRepositories || commitChecks || milestoneList || operation == "github_pr" && args["action"] == JsonPrimitive("list_pull_requests")) {
            if (all.size < state.pages.values.sumOf { it.identities.size }) state.changed = true
        }
        val repeated = identities.isNotEmpty() && overlap == identities.size
        val emptyRemotePage = identities.isEmpty() && result["has_more"] == JsonPrimitive(true) && ((result["upstream_returned"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0) == 0
        // A terminal check page can overlap after the upstream check inventory
        // shifts. Keep it incomplete and let check recovery restart at the same SHA.
        val terminalCheckOverlap = commitChecks && repeated && upstreamMore == JsonPrimitive(false)
        val stalled = repeated && !terminalCheckOverlap || emptyRemotePage || repeatedCursor
        val terminal = state.pages.filterValues { it.terminal }.keys.minOrNull()
        val boundary = terminal ?: state.pages.keys.maxOrNull() ?: number
        val missing = if (boundary in 1..1000) (1..boundary).filter { it !in state.pages } else emptyList()
        val contiguous = boundary in 1..1000 && missing.isEmpty()
        if (terminal != null && state.pages.any { (page, value) -> page > terminal && value.identities.isNotEmpty() }) state.changed = true
        val statusCoverage = terminal == null ||
            !isCommitStatus(operation, args) ||
            commitStatusCollections(result).all { (collection, detail) ->
                val expected = (detail["total_count"] as? JsonPrimitive)?.content?.toIntOrNull()
                expected != null && collection in collections && all.count { it.startsWith("$collection:") } == expected
            }
        // Retain only native-issued root continuations of the same query.
        // A cursor read from arbitrary result prose or an unrelated nested
        // operation is not restart authority.
        if (operation == "github_issue" &&
            args["action"] == JsonPrimitive("list_issues") &&
            !stalled &&
            terminal == null &&
            !state.changed &&
            !state.inconsistent &&
            upstreamMore == JsonPrimitive(true)
        ) {
            val continuation = result["continuation"] as? JsonObject
            if (continuation != null && continuation["action"] == JsonPrimitive("list_issues")) {
                val next = JsonObject(args + continuation)
                val issuedHash = issueCursorDigest(next)
                val nextPage = page(next)
                if (issuedHash != null &&
                    "after" in continuation &&
                    nextPage == number + 1 &&
                    nextPage in 2..1000 &&
                    key(operation, next) == key
                ) {
                    if (state.issuedIssueCursors.any { (hash, issuedPage) -> issuedPage == nextPage && hash != issuedHash } ||
                        state.issuedIssueCursors[issuedHash]?.let { it != nextPage } == true
                    ) {
                        state.inconsistent = true
                        state.issuedIssueCursors.clear()
                    } else if (state.issuedIssueCursors.size < GitHubComparisonPage.MAX_COVERAGE_PAGES) {
                        state.issuedIssueCursors[issuedHash] = nextPage
                    }
                }
            }
        }
        val consistent = !state.changed && !state.inconsistent && statusCoverage && (state.total == null || all.size == state.total)
        // New checks move every later page of a busy commit. The end counts as reached when each page provably
        // follows the one before it. The list was never one unchanged snapshot, so it is not called complete.
        val moving = if (commitChecks && contiguous && state.changed && !state.inconsistent && !repeatedCursor && !emptyRemotePage) {
            dev.chungjungsoo.gptmobile.data.github.GitHubMovingCheckList.inspect(state.pages.toSortedMap().values.map { it.checks })
        } else {
            null
        }
        val settledChecks = moving?.settled == true && (commitStatusCollections(result)["statuses"]?.get("total_count") ?: JsonPrimitive(0)) == JsonPrimitive(0)
        val collecting = !comparisonLimited &&
            terminal != null &&
            missing.isNotEmpty() &&
            !state.changed &&
            !state.inconsistent &&
            !stalled &&
            missing.all { page -> state.pending.values.any { it.page == page } }
        val complete = !comparisonLimited && terminal != null && contiguous && consistent && !stalled
        val error = when {
            stalled -> "GITHUB_PAGINATION_STALLED"
            comparisonLimited -> "GITHUB_PAGINATION_INCOMPLETE"
            terminal != null && !complete && !collecting && !settledChecks -> "GITHUB_PAGINATION_INCOMPLETE"
            else -> null
        }
        val firstMissing = if (!comparisonLimited && terminal != null && !contiguous && !stalled && !state.changed && !state.inconsistent) {
            missing.firstOrNull()
        } else {
            null
        }
        if (!comparisonLimited && (terminal != null || stalled)) ends[key] = End(terminal ?: number, now(), error ?: if (complete || settledChecks) null else "GITHUB_PAGINATION_INCOMPLETE")
        while (ends.size > 128) ends.remove(ends.keys.first())
        val progress = buildJsonObject {
            put("schema", "github.pagination-progress.v1")
            put("remote_page", number)
            put("maximum_pages", GitHubComparisonPage.MAX_COVERAGE_PAGES)
            put("operation_id", state.receiptGeneration.identity)
            put("query_id", checkpointKey(operation, args, result))
            put("completed_pages", state.pages.size)
            put("last_successful_page", number)
            val oldest = state.pages.values.minOf { it.at }
            val maximumAge = coverageAgeMillis(operation, args)
            put("continuation_expiry", epochMillis() + (maximumAge - (now() - oldest) / 1_000_000L).coerceAtLeast(0))
            put("continuation_expiry_scope", "LOCAL_COVERAGE_OBSERVATION")
            put("coverage_source_policy", if (maximumAge == IMMUTABLE_MAX_AGE_MILLIS) "IMMUTABLE_REVISION" else "MUTABLE_OBSERVATION")
            put("coverage_max_age_ms", maximumAge)
            val revision = if (comparison) result["head_sha"] ?: GitHubComparisonPage.pinnedHead(args) else result["commit_sha"] ?: args["commit_sha"]
            dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(revision)?.let { put("source_revision", it) }
            put("cursor_repeated", repeatedCursor)
            terminal?.let { put("terminal_page", it) }
            put("remote_pages_observed", JsonArray(state.pages.keys.sorted().map(::JsonPrimitive)))
            put("upstream_rows_returned", collections.values.sumOf { it.size })
            put("unique_records_observed", all.size)
            put("new_records_on_page", identities.size - overlap)
            put("duplicate_records_on_page", collections.values.sumOf { it.size } - identities.size + overlap)
            state.total?.let { put("reported_total", it) }
            put("contiguous_from_first_page", contiguous)
            firstMissing?.let { put("first_unobserved_page", it) }
            put("upstream_changed_during_traversal", state.changed)
            moving?.takeIf { it.continuous }?.let {
                put("connected_by_repeated_rows", true)
                put("records_added_during_traversal", it.arrived)
            }
            if (settledChecks) put("settled", true)
            if (collecting) put("pending_remote_pages", JsonArray(missing.map(::JsonPrimitive)))
            put("complete", complete)
            put("acceptance_status", "NOT_MEASURED")
        }
        val deduplicated = if (comparisonLimited) {
            result
        } else {
            result.mapValues { (name, value) ->
                if (name !in collections || value !is JsonArray || "upstream_record_ids" in collections) {
                    value
                } else {
                    val seen = mutableSetOf<String>()
                    val ids = rowIds.getValue(name)
                    JsonArray(value.filterIndexed { index, _ -> ids[index] !in earlier && seen.add(ids[index]) })
                }
            }
        }
        val visibleCount = collections.keys.singleOrNull()?.takeIf { it != "upstream_record_ids" }?.let { (deduplicated[it] as? JsonArray)?.size }
        val settled = if (complete) {
            deduplicated.filterKeys { it !in setOf("continuation", "continuation_call", "remote_continuations", "next_page") } + buildJsonObject {
                put("has_more", false)
                put("upstream_has_more", result.getValue("has_more"))
                put("complete", true)
                put("traversal_state", "COMPLETE")
            }
        } else if (settledChecks) {
            deduplicated.filterKeys { it !in setOf("continuation", "continuation_call", "remote_continuations", "next_page") } + buildJsonObject {
                put("has_more", false)
                put("complete", false)
                put("traversal_state", "SETTLED")
            }
        } else if (collecting) {
            deduplicated + buildJsonObject {
                put("complete", false)
                put("traversal_state", "COLLECTING")
            }
        } else {
            deduplicated + ("complete" to JsonPrimitive(false))
        }
        val output = JsonObject(settled + ("pagination_progress" to progress) + if (visibleCount != null && "returned" in result) mapOf("returned" to JsonPrimitive(visibleCount)) else emptyMap()).let {
            if (comparisonLimited) requireNotNull(GitHubComparisonPage.limitResult(args, it)) else it
        }
        return if (error == null) {
            Assessment(output, generation = state.receiptGeneration)
        } else {
            Assessment(
                JsonObject(
                    output.filterKeys { it !in setOf("continuation", "continuation_call", "remote_continuations", "next_page") } + buildJsonObject {
                        put(
                            "reason",
                            if (repeatedCursor) {
                                "REPEATED_REMOTE_CURSOR"
                            } else if (repeated && !terminalCheckOverlap) {
                                "REPEATED_REMOTE_PAGE"
                            } else if (emptyRemotePage) {
                                "EMPTY_REMOTE_PAGE_WITH_CONTINUATION"
                            } else if (state.changed) {
                                "REMOTE_SOURCE_CHANGED"
                            } else if (state.inconsistent) {
                                "INCONSISTENT_REMOTE_PAGINATION"
                            } else if (!contiguous) {
                                "PAGINATION_CONTINUATION_OMITTED"
                            } else {
                                "INCOMPLETE_REMOTE_COVERAGE"
                            }
                        )
                        put("complete", false)
                        put("has_more", false)
                        put(
                            "traversal_state",
                            if (stalled) {
                                "STALLED"
                            } else if (state.changed) {
                                "SOURCE_CHANGED"
                            } else {
                                "INCOMPLETE"
                            }
                        )
                        put("upstream_has_more", if (comparisonLimited) output.getValue("upstream_has_more") else result["has_more"] ?: JsonPrimitive(false))
                        put("message", if (comparisonLimited) output.getValue("message") else JsonPrimitive("Remote pagination did not establish complete coverage. Retain these observations and deliberately refresh page 1 with verify_live=true; do not count repeated rows as new records or accepted tests."))
                    }
                ),
                error,
                state.receiptGeneration
            )
        }
    }

    /** Compatibility helper for callers which only need repetition detection. */
    @Synchronized fun repeatsRemotePage(operation: String, args: JsonObject, result: JsonObject): Boolean =
        assessPage(operation, args, JsonObject(result + ("has_more" to (result["has_more"] ?: JsonPrimitive(true))))).errorCode == "GITHUB_PAGINATION_STALLED"

    @Synchronized fun stoppedOnRepetition(operation: String, args: JsonObject): Boolean = ends[key(operation, args)]?.errorCode == "GITHUB_PAGINATION_STALLED"

    @Synchronized fun completionError(operation: String, args: JsonObject): String? = ends[key(operation, args)]?.errorCode

    @Synchronized fun observe(operation: String, args: JsonObject, result: JsonObject) {
        if (!numberedRemotePage(operation, args) || result["has_more"] != JsonPrimitive(false)) return
        ends[key(operation, args)] = End(page(args), now())
        while (ends.size > 128) ends.remove(ends.keys.first())
    }

    companion object {
        private const val MAX_AGE_MILLIS = 300_000L
        private const val IMMUTABLE_MAX_AGE_MILLIS = 86_400_000L
        private val SEARCH_ACTIONS = setOf("search_issues", "search_commits", "search_repositories").map(::JsonPrimitive).toSet()
        private val COLLECTIONS = setOf("items", "workflow_runs", "workflows", "jobs", "artifacts", "check_runs", "pull_requests", "commits", "comments", "reviews", "threads", "files", "releases", "tags")
    }
}
