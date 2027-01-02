package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubResultViewsContinuationTest {
    @Test fun usefulSmallPageIssuesLargerContinuationsThatSurviveRestart() {
        val views = GitHubResultViews()
        val source = present(views)
        val first = read(views, cursor(data(source).getValue("recovery_call").jsonObject), "first")
        val page = data(first)
        assertUseful(first, 1536)
        val primary = cursor(page.getValue("continuation_call").jsonObject)
        assertTrue(primary.endsWith(":1536"))
        val ordinary = read(views, primary, "ordinary")
        assertUseful(ordinary, 1536)
        val options = page.getValue("continuation_options") as JsonArray
        assertEquals(setOf(4096, 8192), options.map { cursor(it.jsonObject).substringAfterLast(':').toInt() }.toSet())
        val checkpoint = requireNotNull(views.checkpoint("scope", source)).second
        for (option in options) {
            val issued = cursor(option.jsonObject)
            assertEquals(primary.substringBeforeLast(':'), issued.substringBeforeLast(':'))
            val allowance = issued.substringAfterLast(':').toInt()
            val restored = GitHubResultViews()
            assertTrue(restored.restore("scope", "github_release", "github_release", issued, checkpoint))
            val larger = read(restored, issued, "larger-$allowance")
            assertUseful(larger, allowance)
            assertTrue(data(larger).getValue("fragment_end").jsonPrimitive.int > data(ordinary).getValue("fragment_end").jsonPrimitive.int)
        }
    }

    @Test fun smallPageCannotIssueBeyondTheOriginalMaximum() {
        val views = GitHubResultViews()
        val source = present(views, maximum = 4096)
        val first = read(views, cursor(data(source).getValue("recovery_call").jsonObject), "first")
        assertUseful(first, 1536)
        val page = data(first)
        val primary = cursor(page.getValue("continuation_call").jsonObject)
        val options = page.getValue("continuation_options") as JsonArray
        assertEquals(listOf(4096), options.map { cursor(it.jsonObject).substringAfterLast(':').toInt() })
        assertUseful(read(views, cursor(options.single().jsonObject), "larger"), 4096)
        val unissued = read(views, primary.substringBeforeLast(':') + ":8192", "invented")
        assertTrue(unissued.isError)
        assertFalse(unissued.dispatched)
    }

    @Test fun optionalLargerHandlesYieldToUsefulContentForLongConnectionNames() {
        val views = GitHubResultViews()
        val model = "github_release__" + "connection".repeat(18)
        val source = present(views, model)
        val first = read(views, cursor(data(source).getValue("recovery_call").jsonObject), "first", model)
        assertUseful(first, 1536)
        val page = data(first)
        assertFalse(page.containsKey("continuation_options"))
        val primary = cursor(page.getValue("continuation_call").jsonObject)
        assertTrue(primary.endsWith(":1536"))
        assertUseful(read(views, primary, "next", model), 1536)
    }

    @Test fun smallIssueRecoveryAfterRestartKeepsExactCommentsAndHistoryCalls() {
        for (maximum in listOf(2048, 4096, 8192)) checkCommentsAndHistoryCalls(maximum)
    }

    private fun checkCommentsAndHistoryCalls(maximum: Int) {
        val scope = "issue-report"
        val name = "github_issue__" + "a".repeat(36)
        val request = buildJsonObject {
            put("owner", "o".repeat(39))
            put("repo", "r".repeat(100))
            put("action", "context")
            put("issue_number", 4328)
            put("verify_live", true)
            put("response_detail", "full")
        }
        val source = buildJsonObject {
            put("issue", buildJsonObject { put("body", "diagnostic 🎯".repeat(210)) })
            put("comments_continuation", JsonObject(request + ("action" to JsonPrimitive("issue_comments"))))
            put("history_continuation", JsonObject(request + ("action" to JsonPrimitive("issue_events"))))
        }
        val views = GitHubResultViews()
        val first = views.present(scope, "github_issue", name, AgentToolResult("first", ToolResultContent.Json(source), false), request, maxPageBytes = maximum)
        assertFalse(first.errorCode, first.isError)
        val checkpoint = requireNotNull(views.checkpoint(scope, first)).second
        val expected = checkpoint.getValue("continuations") as JsonArray
        assertEquals(2, expected.size)
        var next = cursor(data(first).getValue("recovery_call").jsonObject)
        val restored = GitHubResultViews()
        assertTrue(restored.restore(scope, "github_issue", name, next, checkpoint))
        var position = 0
        while (true) {
            assertTrue(next.endsWith(":1536"))
            val result = restored.read(scope, "github_issue", name, next, "read-$position")
            assertUseful(result, 1536)
            val page = data(result)
            assertEquals(JsonPrimitive(position), page["fragment_offset"])
            position = page.getValue("fragment_end").jsonPrimitive.int
            if (page["local_page_complete"] == JsonPrimitive(true)) {
                assertEquals(page["total_fragments"], JsonPrimitive(position))
                val received = page.getValue("remote_continuations") as JsonArray
                for (key in listOf("call", "pointer")) {
                    assertEquals(expected.map { it.jsonObject[key] }, received.map { it.jsonObject[key] })
                }
                assertEquals(expected, requireNotNull(restored.checkpoint(scope, result)).second["continuations"])
                break
            }
            assertFalse("remote_continuations" in page)
            next = cursor(page.getValue("continuation_call").jsonObject)
        }
    }

    @Test fun issuePageUsesAnIssuedSmallerWindowAtTheSameOffsetAndResumesAfterRestart() {
        val views = GitHubResultViews()
        val name = "github_issue"
        val large = AgentToolResult("report", ToolResultContent.Json(JsonPrimitive("issue report 🎯 ".repeat(2_000))), false)
        val first = views.present("scope", name, name, large)
        val wide = cursor(data(first).getValue("continuation_call").jsonObject)
        val options = data(first).getValue("continuation_options") as JsonArray
        val narrow = options.map { cursor(it.jsonObject) }.single { it.endsWith(":1536") }
        assertEquals(wide.substringBeforeLast(':'), narrow.substringBeforeLast(':'))
        val result = views.read("scope", name, name, wide, "reduced", queryAllowance = 1800)
        assertUseful(result, 1536)
        assertEquals(data(first)["fragment_end"], data(result)["fragment_offset"])
        assertEquals(data(views.read("scope", name, name, narrow, "explicit")), data(result))
        val next = cursor(data(result).getValue("continuation_call").jsonObject)
        val snapshot = requireNotNull(views.checkpoint("scope", result)).second
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", name, name, next, snapshot))
        val resumed = restored.read("scope", name, name, next, "resumed")
        assertUseful(resumed, 1536)
        assertEquals(data(result)["fragment_end"], data(resumed)["fragment_offset"])
        assertTrue(restored.read("other", name, name, wide, "foreign", queryAllowance = 1800).isError)
        val altered = wide.substringBeforeLast(':') + ":1800"
        assertTrue(restored.read("scope", name, name, altered, "altered", queryAllowance = 1800).isError)
    }

    @Test fun unreadIssuePagesSurviveShortResultsButKeepExpiryAndScope() {
        var now = 1L
        val views = GitHubResultViews(now = { now }, pageBytes = 2048)
        val name = "github_issue"
        val large = AgentToolResult("long", ToolResultContent.Json(JsonPrimitive("issue report ".repeat(900))), false)
        val request = buildJsonObject {
            put("action", "context")
            put("owner", "owner")
            put("repo", "repo")
            put("issue_number", 4325)
        }
        val first = views.present("scope", name, name, large, request)
        val next = cursor(data(first).getValue("continuation_call").jsonObject)
        repeat(100) { index ->
            views.present("scope", name, name, AgentToolResult("status-$index", ToolResultContent.Json(JsonPrimitive("ok")), false))
        }
        assertTrue(views.read("other", name, name, next, "foreign").isError)
        val page = views.read("scope", name, name, next, "resumed")
        assertUseful(page, 2048)
        assertEquals(JsonPrimitive("long"), page.executionReceipt?.get("saved_view_source_call_id"))
        now += 10 * 60_000
        val expired = views.read("scope", name, name, next, "expired")
        assertEquals("SAVED_VIEW_UNAVAILABLE", expired.errorCode)
        assertFalse(expired.dispatched)
        val suggestion = data(expired).getValue("scoped_recovery_call").jsonObject
        assertEquals(JsonPrimitive(name), suggestion["tool"])
        assertEquals(JsonObject(request + ("verify_live" to JsonPrimitive(true))), suggestion["arguments"])
        assertEquals(JsonPrimitive(false), data(expired)["mutation_replay_allowed"])
        assertFalse("source_recovery_call" in data(expired))
        assertFalse("scoped_recovery_call" in data(views.read("other", name, name, next, "foreign-expired")))
        assertFalse("scoped_recovery_call" in data(views.read("scope", name, name, next.substringBefore(':') + ":99999:2048", "unissued")))
    }

    @Test fun finalIssueInventoryWindowReturnsTheExactLongAfterCursorOnce() {
        for (maximum in listOf(2048, 4096, 8192)) checkInventoryCursor(maximum)
    }

    @Test fun compressedIssueInventoryKeepsTheSameLongAfterCursor() {
        checkInventoryCursor(2048, compressed = true)
    }

    private fun checkInventoryCursor(maximum: Int, compressed: Boolean = false) {
        val views = if (compressed) GitHubResultViews(capacityBytes = 8192) else GitHubResultViews()
        val name = "github_issue__" + "c".repeat(36)
        val request = buildJsonObject {
            put("action", "list")
            put("owner", "o".repeat(39))
            put("repo", "r".repeat(100))
            put("state", "open")
            put("sort", "created")
            put("direction", "desc")
            put("per_page", 100)
        }
        val after = "a".repeat(64) + ":2:" + "z".repeat(512)
        val expected = JsonObject(request + mapOf("after" to JsonPrimitive(after), "page" to JsonPrimitive(2)))
        val source = buildJsonObject {
            if (compressed) put("description", "inventory".repeat(600))
            put("items", JsonArray(listOf(buildJsonObject { put("number", 4329) })))
            put("continuation", JsonObject(expected + ("action" to JsonPrimitive("list_issues"))))
        }
        val first = views.present("scope", "github_issue", name, AgentToolResult("first", ToolResultContent.Json(source), false), request, maxPageBytes = maximum)
        assertFalse(first.errorCode, first.isError)
        if (compressed) assertEquals(JsonPrimitive("GZIP_JSON_UTF8"), first.executionReceipt?.get("saved_result_encoding"))
        var next = cursor(data(first).getValue("recovery_call").jsonObject)
        val seen = mutableSetOf<String>()
        while (true) {
            assertTrue(seen.add(next))
            val result = views.read("scope", "github_issue", name, next, "read-${seen.size}")
            assertUseful(result, 1536)
            val page = data(result)
            val call = page.getValue("continuation_call").jsonObject
            if (page["local_page_complete"] == JsonPrimitive(true)) {
                assertEquals(expected, call["arguments"])
                assertEquals(JsonPrimitive(name), call["tool"])
                break
            }
            next = cursor(call)
        }
    }

    @Test fun restoringAViewRemovesExpiredPagesBeforeEvictingLiveResults() {
        var now = 1L
        val views = GitHubResultViews(now = { now }, pageBytes = 2048)
        val name = "github_issue"
        val large = AgentToolResult("long", ToolResultContent.Json(JsonPrimitive("details ".repeat(520))), false)
        val expired = views.present("scope", name, name, large)
        val old = cursor(data(expired).getValue("continuation_call").jsonObject)
        now += 1_000
        val current = (1..31).map {
            val first = views.present("scope", name, name, AgentToolResult("report-$it", ToolResultContent.Json(JsonPrimitive("ok")), false))
            cursor(data(first).getValue("recovery_call").jsonObject)
        }
        val source = GitHubResultViews(pageBytes = 2048)
        val first = source.present("scope", name, name, large.copy(callId = "restore"))
        val next = cursor(data(first).getValue("continuation_call").jsonObject)
        val checkpoint = requireNotNull(source.checkpoint("scope", first)).second
        now = 1L + 10 * 60_000
        assertTrue(views.restore("scope", name, name, next, checkpoint))
        assertEquals(JsonPrimitive("EXPIRED"), data(views.read("scope", name, name, old, "expired"))["reason"])
        assertUseful(views.read("scope", name, name, current.first(), "live"), 1536)
        assertUseful(views.read("scope", name, name, next, "next"), 2048)
    }

    @Test fun allPendingViewsStillEvictTheOldestAtTheEntryLimit() {
        val views = GitHubResultViews(pageBytes = 2048)
        val name = "github_issue"
        val large = AgentToolResult("long", ToolResultContent.Json(JsonPrimitive("details ".repeat(520))), false)
        val cursors = (1..33).map {
            val first = views.present("scope", name, name, large.copy(callId = "report-$it"))
            cursor(data(first).getValue("continuation_call").jsonObject)
        }
        assertEquals("SAVED_VIEW_UNAVAILABLE", views.read("scope", name, name, cursors.first(), "oldest").errorCode)
        assertUseful(views.read("scope", name, name, cursors[1], "next"), 2048)
        assertUseful(views.read("scope", name, name, cursors.last(), "latest"), 2048)
    }

    @Test fun queryOverOneIssueReturnsTheExactLocalPageWithoutInventingAnArray() {
        val views = GitHubResultViews()
        val name = "github_issue"
        val payload = buildJsonObject {
            put("issue", buildJsonObject { put("body", "diagnostic ".repeat(2500)) })
            put("private-array-name", JsonArray(emptyList()))
        }
        val original = views.present("scope", name, name, AgentToolResult("initial", ToolResultContent.Json(payload), false))
        val issued = cursor(data(original).getValue("recovery_call").jsonObject)
        val query = buildJsonObject {
            put("path", "")
            put("select", JsonArray(listOf(JsonPrimitive("/issues"), JsonPrimitive("/pagination_progress"))))
            put("limit", 100)
        }
        val failed = views.read("scope", name, name, issued, "query", query = query)
        assertEquals("INVALID_ARGUMENTS", failed.errorCode)
        assertFalse(failed.dispatched)
        val body = data(failed)
        assertEquals(JsonPrimitive("SAVED_QUERY_ARRAY_REQUIRED"), body["query_error"])
        assertEquals(JsonPrimitive(false), body["source_coverage_advanced"])
        assertTrue(body.getValue("message").jsonPrimitive.content.contains("one issue"))
        assertFalse(body.toString().contains("private-array-name"))
        val recovery = body.getValue("recovery_call").jsonObject
        assertEquals(issued, cursor(recovery))
        assertEquals(setOf("view_cursor"), recovery.getValue("arguments").jsonObject.keys)
        val page = views.read("scope", name, name, cursor(recovery), "recovered")
        assertFalse(page.dispatched)
        assertFalse(page.isError)
        assertEquals(JsonPrimitive(0), data(page)["fragment_offset"])
        assertTrue(views.read("another", name, name, issued, "foreign").isError)
    }

    private fun present(views: GitHubResultViews, model: String = "github_release", maximum: Int = 8192): AgentToolResult = views.present(
        "scope",
        "github_release",
        model,
        AgentToolResult("original", ToolResultContent.Json(JsonPrimitive("retained ".repeat(4_000))), false),
        maxPageBytes = maximum
    )

    private fun read(views: GitHubResultViews, cursor: String, callId: String, model: String = "github_release"): AgentToolResult =
        views.read("scope", "github_release", model, cursor, callId)

    private fun data(result: AgentToolResult): JsonObject = (result.content as ToolResultContent.Json).value.jsonObject

    private fun cursor(call: JsonObject): String = call.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content

    private fun assertUseful(result: AgentToolResult, maximum: Int) {
        assertFalse(result.errorCode, result.isError)
        assertFalse(result.dispatched)
        val page = data(result)
        assertTrue(page.toString().encodeToByteArray().size <= maximum)
        assertTrue((page.getValue("fragments") as JsonArray).isNotEmpty())
        assertTrue(page.getValue("fragment_end").jsonPrimitive.int > page.getValue("fragment_offset").jsonPrimitive.int)
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(page.toString())), result.executionReceipt?.get("saved_view_body_sha256"))
    }
}
