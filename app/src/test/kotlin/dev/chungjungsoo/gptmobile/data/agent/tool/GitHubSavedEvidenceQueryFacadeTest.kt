package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedEvidenceQueryFacadeTest {
    private class NoDispatchBackend : AgentTool {
        var calls = 0
        override val definition = AgentToolDefinition("github", "No backend access in saved query", JsonObject(emptyMap()))
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            calls++
            error("A saved query must not dispatch the originating remote operation")
        }
    }

    @Test fun savedQuerySpendsTheExistingTotalCallAllowanceWithoutRemoteDispatch() = runBlocking {
        val views = GitHubResultViews()
        val cursor = seed(views)
        val backend = NoDispatchBackend()
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2, maxToolOutputBytes = 16 * 1024, finalResponseToolCallReserve = 0, githubTask = true))
        val tool = budget.bind(GitHubOperationTool("github_ci", backend, "scope", views = views))
        val args = query(cursor)
        assertFalse(tool.execute("first", args).isError)
        assertFalse(tool.execute("second", args).isError)
        val exhausted = tool.execute("third", args)
        assertTrue(exhausted.isError)
        assertTrue(exhausted.toolCallBudgetExhausted)
        assertEquals(2, budget.usedCalls())
        assertEquals(0, backend.calls)
    }

    @Test fun currentAuthorizationIsCheckedBeforeAndAfterRestoringQueryBody() = runBlocking {
        val views = GitHubResultViews()
        var snapshot: JsonObject? = null
        val cursor = seed(views) { snapshot = it }
        val backend = NoDispatchBackend()
        var authorized = true
        val tool = GitHubOperationTool(
            "github_ci",
            backend,
            "scope",
            views = GitHubResultViews(),
            loadSavedView = { requireNotNull(snapshot).also { authorized = false } },
            validateSavedViewAccess = { check(authorized) }
        )
        val refused = tool.execute("revoked-during-load", query(cursor))
        assertEquals("SAVED_VIEW_AUTHORIZATION_CHANGED", refused.errorCode)
        assertFalse(refused.content.toString().contains("private-record"))
        authorized = true
        val recovered = tool.execute("reauthorized", query(cursor))
        assertFalse(recovered.isError)
        assertTrue(recovered.sharedResult)
        authorized = false
        assertEquals("SAVED_VIEW_AUTHORIZATION_CHANGED", tool.execute("revoked-cached", query(cursor)).errorCode)
        assertEquals(0, backend.calls)
    }

    @Test fun legacyUnavailableQueryOffersOriginalPageWithoutRemoteReplay() = runBlocking {
        val views = GitHubResultViews()
        var snapshot: JsonObject? = null
        val cursor = seed(views) { snapshot = JsonObject(it - setOf("query_source_gzip_base64", "query_source_characters")) }
        val backend = NoDispatchBackend()
        val tool = GitHubOperationTool("github_ci", backend, "scope", views = GitHubResultViews(), loadSavedView = { snapshot })
        val result = tool.execute("legacy", query(cursor))
        assertTrue(result.isError)
        assertEquals(JsonPrimitive("EXACT_SAVED_QUERY_BODY_UNAVAILABLE"), (result.content as ToolResultContent.Json).value.jsonObject["query_error"])
        assertFalse(result.dispatched)
        assertEquals(0, backend.calls)
        assertFalse(tool.execute("legacy-original", buildJsonObject { put("view_cursor", cursor) }).isError)
    }

    private fun seed(views: GitHubResultViews, capture: ((JsonObject) -> Unit)? = null): String {
        val original = views.present(
            "scope",
            "github_ci",
            "github_ci",
            AgentToolResult("origin", ToolResultContent.Json(JsonArray(listOf(json("""{"id":7,"name":"private-record"}""")))), false),
            json("""{"owner":"owner","repo":"repo","head_sha":"${"a".repeat(40)}"}""")
        )
        capture?.invoke(requireNotNull(views.checkpoint("scope", original)).second)
        val body = (original.content as ToolResultContent.Json).value.jsonObject
        val options = (body["recovery_options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() + body.getValue("recovery_call").jsonObject
        return options.map { it.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content }.maxBy { it.substringAfterLast(':').toInt() }
    }

    private fun query(cursor: String) = buildJsonObject {
        put("view_cursor", cursor)
        put("view_query", json("""{"path":"","where":{"/id":7}}"""))
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
