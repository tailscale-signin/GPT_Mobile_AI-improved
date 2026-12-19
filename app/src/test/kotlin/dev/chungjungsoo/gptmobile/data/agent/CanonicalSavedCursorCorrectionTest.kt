package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalSavedCursorCorrectionTest {
    private val tool = GitHubOperationTool.definition("github_ci")
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun mixedContinuationUsesTheExactOpaqueHandleAndRemovesRemoteSelectors() {
        val arguments = json("""{"action":"jobs","run_id":17,"page":2,"view_cursor":"Opaque_AbC-123:4096:4096"}""")
        assertTrue(ToolArgumentValidator.errors(arguments, tool.inputSchema).isNotEmpty())
        val corrected = requireNotNull(ToolArgumentValidator.canonicalSavedViewCorrection(tool.name, arguments, tool.inputSchema))
        assertEquals(JsonObject(mapOf("view_cursor" to arguments.getValue("view_cursor"))), corrected)
        assertTrue(ToolArgumentValidator.errors(corrected, tool.inputSchema).isEmpty())
        assertNull(ToolArgumentValidator.canonicalSavedViewCorrection(tool.name, corrected, tool.inputSchema))
    }

    @Test fun malformedOrNumericCursorCannotBeGuessedOrCoerced() {
        for (cursor in listOf(JsonPrimitive(17), JsonPrimitive("17"), JsonPrimitive("opaque:0:999"), JsonPrimitive("opaque:-1:4096"))) {
            val arguments = JsonObject(mapOf("action" to JsonPrimitive("jobs"), "run_id" to JsonPrimitive(17), "view_cursor" to cursor))
            assertNull(ToolArgumentValidator.canonicalSavedViewCorrection(tool.name, arguments, tool.inputSchema))
        }
    }
}
