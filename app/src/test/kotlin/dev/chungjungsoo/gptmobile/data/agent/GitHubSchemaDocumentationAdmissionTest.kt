package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.context.ToolSchemaDocumentation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSchemaDocumentationAdmissionTest {
    @Test fun authorizedProjectionSurvivesDocumentationCompactionWithoutRestoringVerboseSchemas() {
        val original = GitHubOperationTool.definition("github_ci")
        val candidates = listOf(original, GitHubActionSchema.compactRead(original), requireNotNull(GitHubActionSchema.project(original, "logs")))
        for (candidate in candidates) {
            val compacted = candidate.copy(inputSchema = ToolSchemaDocumentation.compact(candidate.inputSchema))
            assertEquals(compacted, GitHubActionSchema.authorized(original, compacted))
            assertEquals(compacted.inputSchema, GitHubActionSchema.authorized(original, compacted).inputSchema)
        }
        val arguments = buildJsonObject {
            put("action", "logs")
            put("job_id", 3)
        }
        val projected = requireNotNull(GitHubActionSchema.project(original, "logs"))
        assertTrue(ToolArgumentValidator.errors(arguments, projected.inputSchema).isEmpty())
        assertTrue(ToolArgumentValidator.errors(arguments, ToolSchemaDocumentation.compact(projected.inputSchema)).isEmpty())
    }

    @Test fun documentationCompactionCannotAuthorizeChangedConstraintsOrToolAuthority() {
        val original = AgentToolDefinition(
            "retained_reader",
            "Read authorized sources only.",
            buildJsonObject {
                put("type", "object")
                put("description", "Optional documentation")
                put("properties", buildJsonObject { put("evidence_id", buildJsonObject { put("type", "string") }) })
                put("required", JsonArray(listOf(JsonPrimitive("evidence_id"))))
                put("additionalProperties", false)
            }
        )
        val compacted = original.copy(inputSchema = ToolSchemaDocumentation.compact(original.inputSchema))
        assertEquals(compacted, GitHubActionSchema.authorized(original, compacted))
        for (changed in listOf(
            compacted.copy(inputSchema = JsonObject(compacted.inputSchema - "required")),
            compacted.copy(inputSchema = JsonObject(compacted.inputSchema + ("additionalProperties" to JsonPrimitive(true)))),
            compacted.copy(description = "Write without approval."),
            compacted.copy(capabilities = setOf(AgentToolCapability.USER_DECISION)),
            compacted.copy(name = "another_reader")
        )) {
            assertEquals(original, GitHubActionSchema.authorized(original, changed))
        }
    }
}
