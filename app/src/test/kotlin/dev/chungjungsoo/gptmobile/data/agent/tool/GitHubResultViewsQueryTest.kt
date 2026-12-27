package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubSavedPageRange
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubResultViewsQueryTest {
    private val request = json("""{"owner":"owner","repo":"repo","commit_sha":"${"a".repeat(40)}"}""")

    @Test fun queryRecoversExactOriginalRecordsAfterCheckpointWithoutAdvancingFragments() {
        val views = GitHubResultViews()
        val source = JsonArray(List(500) { index -> json("""{"id":$index,"name":"test-$index","conclusion":"failure"}""") })
        val original = views.present("scope", "github_ci", "github_ci", AgentToolResult("origin", ToolResultContent.Json(source), false), request)
        val cursor = largestCursor(body(original))
        val before = body(views.read("scope", "github_ci", "github_ci", cursor, "before"))
        val checkpoint = requireNotNull(views.checkpoint("scope", original)).second
        assertTrue("query_source_gzip_base64" in checkpoint)
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", "github_ci", "github_ci", cursor, checkpoint))
        val read = restored.read("scope", "github_ci", "github_ci", cursor, "query", query = json("""{"path":"","where":{"/id":499}}"""))
        assertFalse(read.isError)
        assertTrue(read.sharedResult)
        assertFalse(read.dispatched)
        val page = body(read)
        val data = page.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(1), data["matched_records"])
        assertEquals(source[499], (data.getValue("records") as JsonArray).single().jsonObject["record"])
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(source.toString())), read.executionReceipt?.get("saved_view_source_sha256"))
        assertEquals(JsonPrimitive("origin"), read.executionReceipt?.get("saved_view_source_call_id"))
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(page.toString())), read.executionReceipt?.get("saved_view_body_sha256"))
        assertNull(GitHubSavedPageRange.fromPage(page))
        assertEquals(before, body(restored.read("scope", "github_ci", "github_ci", cursor, "after")))
        val identity = data.getValue("source_identity").jsonObject
        assertEquals(request["owner"], identity["owner"])
        assertEquals(request["repo"], identity["repo"])
        assertEquals(request["commit_sha"], identity.getValue("revision").jsonObject["commit_sha"])
    }

    @Test fun smallIssuedHandleUsesOnlyAnAdmittedSiblingForTheSameLocalQuery() {
        val views = GitHubResultViews()
        val source = buildJsonObject {
            put("items", JsonArray(List(13) { json("""{"number":$it,"title":"Task $it","details":"${"x".repeat(160)}"}""") }))
        }
        val original = views.present("scope", "github_ci", "github_ci", AgentToolResult("origin", ToolResultContent.Json(source), false), request)
        val cursor = body(original).getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        assertTrue(cursor.endsWith(":1536"))
        val query = json("""{"path":"/items","select":["/number","/title"],"limit":100}""")
        val failed = views.read("scope", "github_ci", "github_ci", cursor, "small", query = query, queryAllowance = 1536)
        assertEquals("SAVED_VIEW_PAGE_CAPACITY", failed.errorCode)
        assertEquals(JsonPrimitive("SAVED_QUERY_RECORD_TOO_LARGE"), body(failed)["query_error"])
        assertEquals(JsonPrimitive("READ_ORIGINAL_PAGE"), body(failed)["recovery_action"])
        assertEquals(body(original)["recovery_call"], body(failed)["recovery_call"])
        assertFalse(failed.dispatched)
        val read = views.read("scope", "github_ci", "github_ci", cursor, "query", query = query, queryAllowance = 8192)
        assertFalse(read.toString(), read.isError)
        assertFalse(read.dispatched)
        val recovery = requireNotNull(read.executionReceipt).getValue("saved_query_recovery").jsonObject
        assertEquals(JsonPrimitive(8192), recovery["effective_bytes"])
        assertEquals(JsonPrimitive(false), recovery["source_coverage_advanced"])
        val page = body(read)
        assertTrue(page.toString().encodeToByteArray().size <= 8192)
        assertEquals(JsonPrimitive(13), page.getValue("query_result").jsonObject["returned_records"])
        assertEquals(JsonPrimitive(largestCursor(body(original))), page.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject["view_cursor"])
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(source.toString())), page["source_sha256"])
        assertNull(GitHubSavedPageRange.fromPage(page))
        val unissued = cursor.substringBeforeLast(':') + ":8000"
        assertTrue(views.read("scope", "github_ci", "github_ci", unissued, "forged", query = query).isError)
    }

    @Test fun resizingPreservesTheRecordBoundaryAndRespectsTheCurrentOutputAllowance() {
        val views = GitHubResultViews()
        val original = present(views)
        val cursor = largestCursor(body(original))
        val query = json("""{"path":"","limit":100}""")
        val first = views.read("scope", "github_ci", "github_ci", cursor, "small", query = query, queryAllowance = 4200)
        assertFalse(first.isError)
        assertTrue(body(first).toString().encodeToByteArray().size <= 4096)
        val recipe = body(first).getValue("continuation_call").jsonObject.getValue("arguments").jsonObject
        val issued = recipe.getValue("view_cursor").jsonPrimitive.content
        assertTrue(issued.endsWith(":4096"))
        val next = views.read("scope", "github_ci", "github_ci", issued, "next", query = recipe.getValue("view_query").jsonObject)
        assertFalse(next.isError)
        val previous = body(first).getValue("query_result").jsonObject
        val current = body(next).getValue("query_result").jsonObject
        assertEquals(previous["returned_end"], current["returned_offset"])
        assertEquals(previous["query_sha256"], current["query_sha256"])
    }

    @Test fun compressedSourceQueriesUseTheOriginalIntegrityCheckedBody() {
        val views = GitHubResultViews()
        val source = JsonArray(
            List(5500) { index ->
                buildJsonObject {
                    put("id", index)
                    put("body", "x".repeat(210))
                }
            }
        )
        val original = views.present("scope", "github_ci", "github_ci", AgentToolResult("origin", ToolResultContent.Json(source), false), request)
        val cursor = largestCursor(body(original))
        val checkpoint = requireNotNull(views.checkpoint("scope", original)).second
        assertTrue("source_gzip_base64" in checkpoint)
        assertFalse("query_source_gzip_base64" in checkpoint)
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", "github_ci", "github_ci", cursor, checkpoint))
        val read = restored.read("scope", "github_ci", "github_ci", cursor, "query", query = json("""{"path":"","where":{"/id":5499},"select":["/id"]}"""))
        assertFalse(read.isError)
        assertEquals(JsonPrimitive(5500), body(read).getValue("query_result").jsonObject["captured_records"])
    }

    @Test fun legacyFragmentViewRemainsReadableButCannotInventExactQuerySource() {
        val views = GitHubResultViews()
        val original = present(views)
        val cursor = largestCursor(body(original))
        val checkpoint = requireNotNull(views.checkpoint("scope", original)).second
        val legacy = JsonObject(checkpoint - setOf("query_source_gzip_base64", "query_source_characters"))
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", "github_ci", "github_ci", cursor, legacy))
        val query = restored.read("scope", "github_ci", "github_ci", cursor, "query", query = json("""{"path":""}"""))
        assertTrue(query.isError)
        assertFalse(query.dispatched)
        assertEquals(JsonPrimitive("EXACT_SAVED_QUERY_BODY_UNAVAILABLE"), body(query)["query_error"])
        val oldPage = restored.read("scope", "github_ci", "github_ci", cursor, "original")
        assertFalse(oldPage.isError)
        assertEquals(JsonPrimitive(false), body(oldPage)["saved_query_available"])
    }

    @Test fun corruptedQueryBodyCannotRestoreAndCannotAuthorizeAnotherScopeOrView() {
        val views = GitHubResultViews()
        val original = present(views)
        val cursor = largestCursor(body(original))
        val checkpoint = requireNotNull(views.checkpoint("scope", original)).second
        for (corrupt in listOf(
            checkpoint + ("query_source_gzip_base64" to JsonPrimitive("AAAA")),
            checkpoint + ("query_source_characters" to JsonPrimitive(4 * 1024 * 1024 + 1)),
            checkpoint + ("source_sha256" to JsonPrimitive("0".repeat(64)))
        )) {
            assertFalse(GitHubResultViews().restore("scope", "github_ci", "github_ci", cursor, JsonObject(corrupt)))
        }
        val query = json("""{"path":"","count_only":true}""")
        assertTrue(views.read("other-account", "github_ci", "github_ci", cursor, "other", query = query).isError)
        assertTrue(views.read("scope", "github_pr", "github_pr", cursor, "wrong-operation", query = query).isError)
        val invented = cursor.substringBefore(':') + ":99999:8192"
        assertTrue(views.read("scope", "github_ci", "github_ci", invented, "invented", query = query).isError)
    }

    @Test fun queryFailurePreservesOriginalFailedObservation() {
        val views = GitHubResultViews()
        val source = JsonArray(listOf(json("""{"id":1}""")))
        val original = views.present("scope", "github_ci", "github_ci", AgentToolResult("origin", ToolResultContent.Json(source), true, errorCode = "CAPTURE_INCOMPLETE"), request)
        val read = views.read("scope", "github_ci", "github_ci", largestCursor(body(original)), "query", query = json("""{"path":"","count_only":true}"""))
        assertTrue(read.isError)
        assertEquals("CAPTURE_INCOMPLETE", read.errorCode)
        assertEquals(JsonPrimitive("CAPTURE_INCOMPLETE"), read.executionReceipt?.get("saved_view_original_error_code"))
    }

    private fun present(views: GitHubResultViews): AgentToolResult = views.present(
        "scope",
        "github_ci",
        "github_ci",
        AgentToolResult("origin", ToolResultContent.Json(JsonArray(List(200) { json("""{"id":$it}""") })), false),
        request
    )

    private fun largestCursor(page: JsonObject): String = (
        listOfNotNull(page["recovery_call"] as? JsonObject) + (page["recovery_options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        ).map { it.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content }.maxBy { it.substringAfterLast(':').toInt() }

    private fun body(result: AgentToolResult): JsonObject = (result.content as ToolResultContent.Json).value.jsonObject

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
