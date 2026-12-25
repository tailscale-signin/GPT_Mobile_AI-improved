package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        assertFalse(result.isError)
        assertFalse(result.dispatched)
        val page = data(result)
        assertTrue(page.toString().encodeToByteArray().size <= maximum)
        assertTrue((page.getValue("fragments") as JsonArray).isNotEmpty())
        assertTrue(page.getValue("fragment_end").jsonPrimitive.int > page.getValue("fragment_offset").jsonPrimitive.int)
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(page.toString())), result.executionReceipt?.get("saved_view_body_sha256"))
    }
}
