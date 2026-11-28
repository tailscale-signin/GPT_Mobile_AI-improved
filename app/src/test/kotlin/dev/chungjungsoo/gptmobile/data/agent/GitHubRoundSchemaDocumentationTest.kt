package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.context.ToolSchemaDocumentation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRoundSchemaDocumentationTest {
    private val limits = AgentRunLimits(githubMode = true, contextTokens = 5632, initialContextTokens = 2297, finalResponseReserveTokens = 1372)

    private fun reportedContract(): AgentToolDefinition {
        val action = requireNotNull(GitHubActionSchema.project(GitHubOperationTool.definition("github_ci", "github_ci__selected"), "logs"))
        val schema = JsonObject(ToolSchemaDocumentation.compact(action.inputSchema) + ("description" to JsonPrimitive("")))
        val original = action.copy(inputSchema = schema)
        val padding = 3 * (1574 - providerSchemaTokens(original, true).toInt())
        require(padding > 0)
        return original.copy(inputSchema = JsonObject(schema + ("description" to JsonPrimitive("x".repeat(padding)))))
    }

    @Test fun reportedRequiredContractFitsAfterAnnotationsAreRemovedWithinTheSameBudget() {
        val original = reportedContract()
        val budget = GitHubSchemaBudget(5632, 2297, 1372, 256, wireSafety = true)
        assertEquals(1574L, providerSchemaTokens(original, true))
        assertEquals(1111L, budget.available)
        assertEquals(852, budget.reservedSafety)

        val selected = fitProviderToolSchemas(listOf(original), limits, 0, 0, focusedOperation = original.name).single()
        val expected = original.copy(inputSchema = ToolSchemaDocumentation.compact(original.inputSchema))
        assertEquals(expected, selected)
        assertEquals(selected, GitHubActionSchema.authorized(original, selected))
        assertTrue(providerSchemaTokens(selected, true) <= budget.available)
        assertTrue(2297 + providerSchemaTokens(selected, true) + budget.reservedSafety + 1372 <= 5632)

        val valid = buildJsonObject {
            put("action", "logs")
            put("job_id", 3)
            put("start_line", 1)
            put("end_line", 20)
        }
        assertTrue(ToolArgumentValidator.errors(valid, original.inputSchema).isEmpty())
        val rejected = listOf(
            JsonObject(valid + ("job_id" to JsonPrimitive(0))),
            JsonObject(valid + ("action" to JsonPrimitive("cancel"))),
            JsonObject(valid + ("unapproved_field" to JsonPrimitive(true)))
        )
        for (arguments in listOf(valid) + rejected) {
            assertEquals(ToolArgumentValidator.errors(arguments, original.inputSchema), ToolArgumentValidator.errors(arguments, selected.inputSchema))
        }
        rejected.forEach { assertFalse(ToolArgumentValidator.errors(it, selected.inputSchema).isEmpty()) }
    }

    @Test fun descriptionsRemainExactWhenTheRequiredSchemaAlreadyFits() {
        val original = reportedContract()
        val selected = fitProviderToolSchemas(listOf(original), limits.copy(contextTokens = 8192), 0, 0, focusedOperation = original.name)
        assertEquals(listOf(original), selected)
    }

    @Test fun irreducibleValidationStillFailsWithoutReducingReplyOrSafetyReserves() {
        val original = AgentToolDefinition(
            "github_read__selected",
            "Read only one explicitly allowed source path.",
            buildJsonObject {
                put("type", "object")
                put("description", "Optional schema documentation.")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "path",
                            buildJsonObject {
                                put("type", "string")
                                put("enum", JsonArray((1..500).map { JsonPrimitive("src/authorized/revision/bound/path_$it.kt") }))
                            }
                        )
                    }
                )
                put("required", JsonArray(listOf(JsonPrimitive("path"))))
                put("additionalProperties", false)
            }
        )
        val compacted = original.copy(inputSchema = ToolSchemaDocumentation.compact(original.inputSchema))
        val required = providerSchemaTokens(compacted, true)
        assertTrue(required > 1111)
        val failure = assertThrows(GitHubToolContextBudgetException::class.java) {
            fitProviderToolSchemas(listOf(original), limits, 0, 0, focusedOperation = original.name)
        }
        assertEquals(required, failure.requiredSchemaTokens)
        assertEquals(1111L, failure.availableSchemaTokens)
        val details = requireNotNull(failure.providerFailure().failureDetails)
        assertEquals(JsonPrimitive(1372), details["admission_output_tokens"])
        assertEquals(JsonPrimitive(852), details["admission_safety_tokens"])
        assertEquals(JsonPrimitive(5632), details["admission_capacity_tokens"])
        assertEquals(JsonPrimitive(1), details["required_schema_count"])
        assertEquals(JsonPrimitive(false), details["dispatched"])
    }
}
