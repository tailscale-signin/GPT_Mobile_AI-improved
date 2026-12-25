package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubPaginationJournal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPaginationCheckpointTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun arguments(page: Int, after: String? = null) = buildJsonObject {
        put("action", "list_issues")
        put("owner", "o")
        put("repo", "r")
        put("per_page", 100)
        put("page", page)
        after?.let { put("after", "scope:$page:$it") }
    }
    private fun rows(first: Int, last: Int, more: Boolean) = buildJsonObject {
        put("items", JsonArray((first..last).map { buildJsonObject { put("id", it) } }))
        put("has_more", more)
        put("total_count", 2283)
    }

    @Test fun aSerializedCheckpointResumesAll2283IssuesWithoutReplayingEarlierPages() {
        var epoch = 1_800_000_000_000L
        var clock = 1_000_000L
        fun boundary() = GitHubPaginationBoundary(epochMillis = { epoch }, now = { clock })
        var current = boundary()
        var operationId: JsonPrimitive? = null
        for (page in 1..23) {
            val args = arguments(page, if (page > 1) "cursor-${page - 1}" else null)
            val dispatch = current.preparePage("github_issue", args)
            assertEquals(null, dispatch.errorCode)
            val result = current.assessPage("github_issue", args, rows((page - 1) * 100 + 1, minOf(page * 100, 2283), page < 23), dispatch.observation)
            assertEquals(null, result.errorCode)
            val progress = result.data.getValue("pagination_progress").jsonObject
            if (operationId == null) operationId = progress["operation_id"] as JsonPrimitive
            assertEquals(operationId, progress["operation_id"])
            assertEquals(JsonPrimitive(page), progress["completed_pages"])
            assertEquals(JsonPrimitive(minOf(page * 100, 2283)), progress["unique_records_observed"])
            if (page == 23) {
                assertEquals(JsonPrimitive(true), result.data["complete"])
                assertEquals(JsonPrimitive(false), result.data["has_more"])
            } else {
                val checkpoint = requireNotNull(current.checkpoint("github_issue", args, result.data))
                assertEquals(progress["query_id"], JsonPrimitive(checkpoint.first))
                // Rebuild the runtime after every page, as after process/turn reconstruction.
                epoch += 1000
                clock = 1000
                current = boundary()
                val next = arguments(page + 1, "cursor-$page")
                assertEquals("RESTORED", current.restore("github_issue", next, json(checkpoint.second.toString())))
            }
        }
    }

    @Test fun savingLaterPreservesTheCommitPagesOriginalObservationTime() {
        var epoch = 100_000L
        var monotonic = 0L
        fun boundary() = GitHubPaginationBoundary(epochMillis = { epoch }, now = { monotonic })
        val original = boundary()
        val sha = "a".repeat(40)
        fun args(page: Int) = json("""{"action":"list_commits","owner":"o","repo":"r","ref":"$sha","page":$page,"per_page":1}""")
        val first = original.assessPage("github_context", args(1), json("""{"items":[{"sha":"$sha"}],"commit_sha":"$sha","has_more":true}"""))
        // Wall and monotonic clocks may advance differently between receipt and persistence.
        epoch += 5
        monotonic += 9_000_000
        val saved = requireNotNull(original.checkpoint("github_context", args(1), first.data)).second
        assertEquals(JsonPrimitive(100_000L), (saved["pages"] as JsonArray).single().jsonObject["observed_at_ms"])
        val resumed = boundary()
        assertEquals("RESTORED", resumed.restore("github_context", args(2), saved))
        epoch += 300_000
        assertEquals("RESTORED", boundary().restore("github_context", args(2), saved))
        epoch += 86_400_000
        assertEquals("EXPIRED", boundary().restore("github_context", args(2), saved))
    }

    @Test fun immutableCommitCoverageSurvivesAReadWindowWhileMutableOrConflictingSelectorsExpire() {
        val sha = "a".repeat(40)
        for (selector in listOf("\"ref\":\"$sha\"", "\"ref\":\"main\"", "\"commit_sha\":\"$sha\",\"ref\":\"main\"")) {
            var epoch = 100_000L
            var monotonic = 0L
            val boundary = GitHubPaginationBoundary(epochMillis = { epoch }, now = { monotonic })
            fun args(page: Int) = json("""{"action":"list_commits","owner":"o","repo":"r",$selector,"page":$page,"per_page":1}""")
            val first = boundary.assessPage("github_context", args(1), json("""{"items":[{"sha":"$sha"}],"commit_sha":"$sha","has_more":true}"""))
            val immutable = selector == "\"ref\":\"$sha\""
            assertEquals(JsonPrimitive(if (immutable) "IMMUTABLE_REVISION" else "MUTABLE_OBSERVATION"), first.data.getValue("pagination_progress").jsonObject["coverage_source_policy"])
            epoch += 360_000
            monotonic += 360_000_000_000L
            val next = boundary.preparePage("github_context", args(2))
            assertEquals(null, next.errorCode)
            val second = boundary.assessPage("github_context", args(2), json("""{"items":[{"sha":"${"b".repeat(40)}"}],"commit_sha":"$sha","has_more":false}"""), next.observation)
            if (immutable) {
                assertEquals(null, second.errorCode)
                assertEquals(JsonPrimitive(true), second.data["complete"])
            } else {
                assertEquals("GITHUB_PAGINATION_INCOMPLETE", second.errorCode)
                assertEquals(JsonPrimitive(false), second.data["complete"])
            }
        }
    }

    @Test fun aLongImmutableCoverageWindowNeverExtendsTheLifetimeOfAnInflightResponse() {
        var clock = 0L
        val boundary = GitHubPaginationBoundary(now = { clock })
        val sha = "a".repeat(40)
        fun args(page: Int) = json("""{"action":"list_commits","ref":"$sha","page":$page,"per_page":1}""")
        boundary.assessPage("github_context", args(1), json("""{"items":[{"sha":"$sha"}],"commit_sha":"$sha","has_more":true}"""))
        val pending = boundary.preparePage("github_context", args(2))
        clock += 300_000_000_001L
        val late = boundary.assessPage("github_context", args(2), json("""{"items":[{"sha":"${"b".repeat(40)}"}],"commit_sha":"$sha","has_more":false}"""), pending.observation)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", late.errorCode)
        assertFalse(late.data["complete"] == JsonPrimitive(true))
    }

    @Test fun comparisonCoverageUsesTheLongWindowOnlyWhenEverySuppliedRevisionSelectorAgrees() {
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val selected = json("""{"action":"changed_since","base_sha":"$base","commit_sha":"$head","page":1,"per_page":1}""")
        for (extra in listOf(json("{}"), json("""{"base":"${"c".repeat(40)}"}"""), json("""{"ref":"main"}"""))) {
            val args = JsonObject(selected + extra)
            val result = GitHubPaginationBoundary().assessPage("github_context", args, json("""{"base_sha":"$base","head_sha":"$head","files":[{"filename":"one.kt"}],"files_total":2,"page":1,"effective_per_page":1,"has_more":true}"""))
            assertEquals(JsonPrimitive(if (extra.isEmpty()) "IMMUTABLE_REVISION" else "MUTABLE_OBSERVATION"), result.data.getValue("pagination_progress").jsonObject["coverage_source_policy"])
        }
    }

    @Test fun restoredOpaqueCursorCycleIsRejectedBeforeAnotherDispatch() {
        val original = GitHubPaginationBoundary()
        var response: JsonObject? = null
        for ((page, cursor) in listOf(2 to "cursor-a", 3 to "cursor-b")) {
            response = original.assessPage("github_issue", arguments(page, cursor), rows(page, page, true)).data
        }
        val snapshot = requireNotNull(original.checkpoint("github_issue", arguments(3, "cursor-b"), requireNotNull(response))).second
        val resumed = GitHubPaginationBoundary()
        assertEquals("RESTORED", resumed.restore("github_issue", arguments(4, "cursor-a"), snapshot))
        val rejected = resumed.preparePage("github_issue", arguments(4, "cursor-a"))
        assertEquals("GITHUB_PAGINATION_STALLED", rejected.errorCode)
        assertEquals(null, rejected.observation)
    }

    @Test fun cancelledContinuationDoesNotSpendItsCursorOrEraseTheLastSuccessfulPage() {
        val original = GitHubPaginationBoundary()
        val first = original.assessPage("github_issue", arguments(1), rows(1, 100, true))
        val next = arguments(2, "cursor-1")
        val dispatch = original.preparePage("github_issue", next)
        original.cancelPage(dispatch.observation)
        val snapshot = requireNotNull(original.checkpoint("github_issue", arguments(1), first.data)).second
        val resumed = GitHubPaginationBoundary()
        assertEquals("RESTORED", resumed.restore("github_issue", next, snapshot))
        val accepted = resumed.preparePage("github_issue", next)
        assertEquals(null, accepted.errorCode)
        val second = resumed.assessPage("github_issue", next, rows(101, 200, true), accepted.observation)
        assertEquals(JsonPrimitive(200), second.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun anotherQueryToolOrRepositoryCannotBorrowTheCheckpoint() {
        val first = arguments(1)
        val boundary = GitHubPaginationBoundary()
        val data = boundary.assessPage("github_issue", first, rows(1, 100, true)).data
        val checkpoint = requireNotNull(boundary.checkpoint("github_issue", first, data)).second
        for ((field, value) in mapOf("repo" to JsonPrimitive("other"), "per_page" to JsonPrimitive(30), "state" to JsonPrimitive("closed"), "ref" to JsonPrimitive("another"), "sort" to JsonPrimitive("updated"))) {
            val changed = JsonObject(arguments(2, "cursor-1") + (field to value))
            assertEquals(field, "CONTEXT_MISMATCH", GitHubPaginationBoundary().restore("github_issue", changed, checkpoint))
        }
        assertEquals("CONTEXT_MISMATCH", GitHubPaginationBoundary().restore("github_release", arguments(2, "cursor-1"), checkpoint))
    }

    @Test fun expiryAndMalformedCheckpointStayExplicitInsteadOfBecomingCoverage() {
        val initial = 1_800_000_000_000L
        val original = GitHubPaginationBoundary(epochMillis = { initial })
        val first = original.assessPage("github_issue", arguments(1), rows(1, 100, true)).data
        val checkpoint = requireNotNull(original.checkpoint("github_issue", arguments(1), first)).second
        val expired = GitHubPaginationBoundary(epochMillis = { initial + 300_001 })
        assertEquals("EXPIRED", expired.restore("github_issue", arguments(2, "cursor-1"), checkpoint))
        assertTrue(expired.needsRestore("github_issue", arguments(2, "cursor-1")))
        val malformed = JsonObject(checkpoint + ("pages" to JsonArray(listOf(JsonPrimitive("lost page")))))
        assertEquals("MALFORMED", GitHubPaginationBoundary(epochMillis = { initial }).restore("github_issue", arguments(2, "cursor-1"), malformed))
        val reorderedClock = GitHubPaginationBoundary(epochMillis = { initial - 1 })
        assertEquals("EXPIRED", reorderedClock.restore("github_issue", arguments(2, "cursor-1"), checkpoint))
    }

    @Test fun releaseAndTagOverlapsRemainPartialWithoutInventingAReportedTotal() {
        for (action in listOf("list_tags", "list_releases", "list_commits")) {
            val operation = if (action == "list_commits") "github_context" else "github_release"
            val boundary = GitHubPaginationBoundary()
            fun args(page: Int) = json("""{"action":"$action","page":$page,"per_page":2}""")
            boundary.assessPage(operation, args(1), json("""{"items":[{"id":1,"name":"one"},{"id":2,"name":"two"}],"has_more":true}"""))
            val changed = boundary.assessPage(operation, args(2), json("""{"items":[{"id":2,"name":"two"},{"id":3,"name":"three"}],"has_more":false}"""))
            assertEquals(action, "GITHUB_PAGINATION_INCOMPLETE", changed.errorCode)
            assertEquals(JsonPrimitive("REMOTE_SOURCE_CHANGED"), changed.data["reason"])
            assertEquals(JsonPrimitive("SOURCE_CHANGED"), changed.data["traversal_state"])
            assertEquals(JsonPrimitive(false), changed.data["complete"])
        }
    }

    @Test fun movedTagUsesItsNameForIdentityAndCannotBeCountedTwice() {
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"list_tags","page":$page,"per_page":1}""")
        boundary.assessPage("github_release", args(1), json("""{"items":[{"name":"v1","commit":{"sha":"old"}}],"has_more":true}"""))
        val moved = boundary.assessPage("github_release", args(2), json("""{"items":[{"name":"v1","commit":{"sha":"new"}}],"has_more":false}"""))
        assertEquals("GITHUB_PAGINATION_STALLED", moved.errorCode)
        assertEquals(JsonPrimitive(1), moved.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun repositoryListsNormalizeDefaultPageSizeButKeepFiltersAndToolsSeparate() {
        for ((operation, action) in listOf("github_context" to "list_branches", "github_release" to "list_tags", "github_release" to "list_releases")) {
            val boundary = GitHubPaginationBoundary()
            val first = json("""{"action":"$action","owner":"o","repo":"r"}""")
            val result = boundary.assessPage(operation, first, json("""{"items":[{"name":"one","id":1}],"has_more":true}"""))
            val next = JsonObject(first + mapOf("page" to JsonPrimitive(2), "per_page" to JsonPrimitive(30)))
            assertEquals(boundary.checkpointKey(operation, first), boundary.checkpointKey(operation, next))
            assertNotEquals(boundary.checkpointKey(operation, first), boundary.checkpointKey(operation, JsonObject(next + ("per_page" to JsonPrimitive(100)))))
            val restored = GitHubPaginationBoundary()
            assertEquals("RESTORED", restored.restore(operation, next, requireNotNull(boundary.checkpoint(operation, first, result.data)).second))
            assertEquals(null, restored.assessPage(operation, next, json("""{"items":[{"name":"two","id":2}],"has_more":false}""")).errorCode)
        }
    }

    @Test fun journalMergeRetainsConcurrentPagesAndKeepsTheOriginalObservationExpiry() {
        val original = GitHubPaginationBoundary()
        val first = original.assessPage("github_issue", arguments(1), rows(1, 100, true)).data
        val checkpoint = requireNotNull(original.checkpoint("github_issue", arguments(1), first)).second
        fun independent(page: Int): JsonObject {
            val child = GitHubPaginationBoundary()
            val args = arguments(page, "cursor-${page - 1}")
            assertEquals("RESTORED", child.restore("github_issue", args, checkpoint))
            val result = child.assessPage("github_issue", args, rows((page - 1) * 100 + 1, page * 100, true)).data
            return requireNotNull(child.checkpoint("github_issue", args, result)).second
        }
        val second = independent(2)
        val third = independent(3)
        val merged = GitHubPaginationJournal.merge(second, third)
        assertEquals(3, (merged["pages"] as JsonArray).size)
        assertEquals(checkpoint["started_at_ms"], merged["started_at_ms"])
        val resumed = GitHubPaginationBoundary()
        assertEquals("RESTORED", resumed.restore("github_issue", arguments(4, "cursor-3"), merged))
        val fourth = resumed.assessPage("github_issue", arguments(4, "cursor-3"), rows(301, 400, true))
        assertEquals(JsonPrimitive(400), fourth.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertFalse(merged.toString().contains("cursor-1"))
    }

    @Test fun delayedPreviousGenerationCannotReplaceALiveRefreshFromTheSameMillisecond() {
        val epoch = 1_800_000_000_000L
        fun snapshot(refresh: Boolean, first: Int): JsonObject {
            val boundary = GitHubPaginationBoundary(epochMillis = { epoch })
            val args = JsonObject(arguments(1) + ("verify_live" to JsonPrimitive(refresh)))
            val dispatch = boundary.preparePage("github_issue", args)
            val result = boundary.assessPage("github_issue", args, rows(first, first + 99, true), dispatch.observation)
            return requireNotNull(boundary.checkpoint("github_issue", args, result.data)).second
        }
        val previous = snapshot(false, 1)
        val refreshed = snapshot(true, 101)
        assertEquals(previous["started_at_ms"], refreshed["started_at_ms"])
        assertNotEquals(previous["pagination_generation"], refreshed["pagination_generation"])
        assertEquals(refreshed, GitHubPaginationJournal.merge(refreshed, previous))
        assertEquals(refreshed, GitHubPaginationJournal.merge(previous, refreshed))

        val foreignGeneration = JsonObject(refreshed.getValue("pagination_generation").jsonObject + ("namespace" to JsonPrimitive("f".repeat(32))))
        val foreign = JsonObject(refreshed + ("pagination_generation" to foreignGeneration))
        for (ambiguous in listOf(GitHubPaginationJournal.merge(previous, foreign), GitHubPaginationJournal.merge(foreign, previous))) {
            assertEquals(JsonPrimitive(true), ambiguous["generation_ambiguous"])
            val rejected = GitHubPaginationBoundary(epochMillis = { epoch }).restore("github_issue", arguments(2, "cursor-1"), ambiguous)
            assertEquals("GENERATION_AMBIGUOUS", rejected)
        }
    }
}
