package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.RepositoryGraphTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDiagnosticActionSchemaTest {
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
    private fun graph() = AgentToolDefinition("repository_graph__selected", "Selected repository graph", RepositoryGraphTool.schema)

    @Test fun graphIndexHasAnExactActionOfferWithoutInventingGitHubCursorFields() {
        val original = graph()
        val projected = requireNotNull(GitHubActionSchema.project(original, "index"))
        val properties = projected.inputSchema["properties"] as JsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("index"))), (properties["action"] as JsonObject)["enum"])
        assertEquals(original.name, projected.name)
        assertEquals(original.inputSchema["required"], projected.inputSchema["required"])
        assertEquals(original.inputSchema["anyOf"], projected.inputSchema["anyOf"])
        assertTrue(setOf("owner", "repo", "view_cursor", "view_query").none { it in properties })
        assertTrue(ToolContractValidation.errors(json("""{"action":"index","map_source":"phone","options":{"budget_bytes":4096}}"""), projected.inputSchema).isEmpty())
        assertFalse(ToolContractValidation.errors(json("""{"action":"status"}"""), projected.inputSchema).isEmpty())
        assertFalse(ToolContractValidation.errors(json("""{"action":"index","options":{"budget_bytes":128001}}"""), projected.inputSchema).isEmpty())
        assertEquals(projected, GitHubActionSchema.authorized(original, projected))
        assertEquals(original, GitHubActionSchema.authorized(original, projected.copy(name = "repository_graph__foreign")))
    }

    @Test fun graphProjectionKeepsConditionalRevisionAndPathRequirements() {
        val original = graph()
        val diff = requireNotNull(GitHubActionSchema.project(original, "diff"))
        val unreachable = requireNotNull(GitHubActionSchema.project(original, "unreachable"))
        val cases = listOf(
            diff to json("""{"action":"diff"}"""),
            diff to json("""{"action":"diff","options":{"base_sha":"invalid"}}"""),
            unreachable to json("""{"action":"unreachable"}"""),
            unreachable to json("""{"action":"unreachable","options":{"paths":["source.kt"]}}"""),
            unreachable to json("""{"action":"unreachable","options":{"paths":["one.py","two.py"]}}""")
        )
        for ((tool, arguments) in cases) {
            assertFalse(ToolContractValidation.errors(arguments, original.inputSchema).isEmpty())
            assertFalse(ToolContractValidation.errors(arguments, tool.inputSchema).isEmpty())
        }
        assertTrue(ToolContractValidation.errors(json("""{"action":"diff","options":{"base_sha":"${"a".repeat(40)}"}}"""), diff.inputSchema).isEmpty())
        assertTrue(ToolContractValidation.errors(json("""{"action":"unreachable","options":{"paths":["source.py"]}}"""), unreachable.inputSchema).isEmpty())
    }

    @Test fun graphProjectionCannotGrantAnAbsentActionOrMatchAnUnrelatedTool() {
        val original = graph()
        assertNull(GitHubActionSchema.project(original, "saved_query"))
        assertNull(GitHubActionSchema.project(original, "publish"))
        assertNull(GitHubActionSchema.project(original.copy(name = "repository_graph_external"), "index"))
        val properties = original.inputSchema["properties"] as JsonObject
        val statusOnly = original.copy(inputSchema = JsonObject(original.inputSchema + ("properties" to JsonObject(properties + ("action" to json("""{"type":"string","enum":["status"]}"""))))))
        assertNull(GitHubActionSchema.project(statusOnly, "index"))
        assertEquals(original, GitHubActionSchema.authorized(original, requireNotNull(GitHubActionSchema.project(original, "index")).copy(inputSchema = json("""{"type":"object"}"""))))
    }

    @Test fun projectedPrDiscussionReadsRetainTheObservedRevisionGuard() {
        val original = AgentToolDefinition(
            "github_pr__selected",
            "PR discussion fixture with an optional observed revision guard",
            json("""{"type":"object","additionalProperties":false,"required":["action","pull_number"],"properties":{"action":{"type":"string","enum":["comments","reviews","history"]},"pull_number":{"type":"integer","minimum":1},"expected_head_sha":{"type":"string","pattern":"^[a-f0-9]{40}$"},"page":{"type":"integer","minimum":1},"per_page":{"type":"integer","minimum":1,"maximum":100}}}""")
        )
        for (action in listOf("comments", "reviews", "history")) {
            val projected = requireNotNull(GitHubActionSchema.project(original, action))
            val arguments = json("""{"action":"$action","pull_number":12,"expected_head_sha":"${"a".repeat(40)}"}""")
            assertTrue(ToolContractValidation.errors(arguments, original.inputSchema).isEmpty())
            assertTrue(ToolContractValidation.errors(arguments, projected.inputSchema).isEmpty())
            assertEquals((original.inputSchema["properties"] as JsonObject)["expected_head_sha"], (projected.inputSchema["properties"] as JsonObject)["expected_head_sha"])
            assertFalse(ToolContractValidation.errors(JsonObject(arguments + ("expected_head_sha" to JsonPrimitive("different"))), projected.inputSchema).isEmpty())
        }
    }
}
