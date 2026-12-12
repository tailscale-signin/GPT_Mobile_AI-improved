package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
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

    @Test fun compactingAnotherRequiredSchemaPreservesTheRecoveryProjectionAndInvocationIdentity() {
        val described = reportedContract()
        val original = described.copy(inputSchema = ToolSchemaDocumentation.compact(described.inputSchema))
        val projected = recoveryProjection(original)
        val recovery = described.copy(name = "read_recovery_context")
        val compactRecovery = recovery.copy(inputSchema = ToolSchemaDocumentation.compact(recovery.inputSchema))
        val allowance = listOf(projected, compactRecovery).sumOf { providerSchemaTokens(it, true) }
        val bounded = limits.copy(initialContextTokens = (RequestAdmission.maximumEstimatedPrompt(5632L - 1372) - allowance).toInt())
        assertTrue(bounded.initialContextTokens > 0)
        assertTrue(listOf(projected, recovery).sumOf { providerSchemaTokens(it, true) } > allowance)
        assertEquals(allowance, GitHubSchemaBudget(5632, bounded.initialContextTokens.toLong(), 1372, 256, wireSafety = true).available)

        val selected = fitProviderToolSchemas(listOf(projected, recovery), bounded, 0, 0, focusedOperation = projected.name)
        val admitted = selected.single { it.name == projected.name }
        assertEquals(original.inputSchema, admitted.contractSchema)
        assertEquals(projected, admitted)
        assertEquals(projected.schemaProjection, admitted.schemaProjection)
        assertEquals(ToolContractFingerprint.definition(original), ToolContractFingerprint.definition(admitted))
        assertEquals(admitted, GitHubActionSchema.authorized(projected, admitted))
        assertEquals(listOf(projected, compactRecovery), selected)
        assertEquals(allowance, selected.sumOf { providerSchemaTokens(it, true) })
    }

    @Test fun aRequiredRecoveryProjectionCannotFitByInvalidatingItsBoundContract() {
        val original = reportedContract()
        val projected = recoveryProjection(original)
        val required = providerSchemaTokens(projected, true)
        assertTrue(required > 1111)
        assertTrue(providerSchemaTokens(projected.copy(inputSchema = ToolSchemaDocumentation.compact(projected.inputSchema)), true) <= 1111)

        val failure = assertThrows(GitHubToolContextBudgetException::class.java) {
            fitProviderToolSchemas(listOf(projected), limits, 0, 0, focusedOperation = projected.name)
        }
        assertEquals(required, failure.requiredSchemaTokens)
        assertEquals(1111L, failure.availableSchemaTokens)
        assertEquals(original.inputSchema, projected.contractSchema)
        assertEquals(JsonPrimitive(false), failure.providerFailure().failureDetails?.get("dispatched"))
    }

    private fun recoveryProjection(original: AgentToolDefinition): AgentToolDefinition {
        val wire = JsonObject(
            original.inputSchema + (
                "properties" to JsonObject(
                    (original.inputSchema["properties"] as JsonObject) + (
                        "_recovery_effect_id" to buildJsonObject {
                            put("type", "string")
                            put("description", "Saved effect ID from read_recovery_context")
                        }
                        )
                )
                )
        )
        return original.copy(inputSchema = wire, schemaProjection = AgentToolSchemaProjection(original.contractSchema, wire))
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
