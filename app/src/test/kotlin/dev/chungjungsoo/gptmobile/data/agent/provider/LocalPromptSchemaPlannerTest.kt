package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolFailureKnowledge
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.PromptBudgets
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPromptSchemaPlannerTest {
    private val runtime = RuntimeFingerprint("profile", "local", "local", "model", "model", "runtime", "template", "8192")
    private val key = "a".repeat(64)

    private fun tool(name: String, bytes: Int) = AgentToolDefinition(
        name,
        "Capability",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "value",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf(JsonPrimitive("x".repeat(bytes)))))
                        }
                    )
                }
            )
        }
    )

    @Test fun completeEnvelopeRejectsOversizedSchemaAndAdmitsSmallerUsefulRead() = runBlocking {
        val large = tool("large", 15_000)
        val small = tool("small", 100)
        val continuation = "Tool result and current observations"
        val history = "retained conversation ".repeat(180)
        val rejected = mutableListOf<String>()
        fun frozen(input: String) = buildJsonObject {
            put("system", "Policy ".repeat(180))
            put("messages", JsonArray(listOf(JsonPrimitive(history))))
            put("input", input)
        }.toString()
        fun admit(input: String) {
            val payload = frozen(input)
            val measured = RequestAdmission.estimate(payload)
            RequestAdmission.prepare(payload, "primary", CapacitySnapshot(runtime, 8192), measured, 512, "permission", promptBudget = PromptBudgets.capture(payload, measured, 512, 8192, "template", toolResultReserveTokens = 1200))
        }
        // Negative control: the old continuation-only planner omits retained input.
        val oldInput = continuation + LocalPromptToolBridge.instruction(listOf(large))
        val oldEstimate = RequestAdmission.estimate(oldInput)
        assertTrue(oldEstimate.promptTokens + oldEstimate.uncertaintyTokens + 512 < 8192)
        assertTrue(runCatching { admit(oldInput) }.exceptionOrNull() is RequestCapacityException)
        val selection = LocalPromptSchemaPlanner.select("Use tools", continuation, listOf(large, small), false, key, ProfileToolFailureKnowledge.PlanningMemory()) { input, schemas ->
            try {
                admit(input)
            } catch (failure: RequestCapacityException) {
                rejected += schemas.map { it.name }
                throw failure
            }
        }
        assertEquals(listOf("small"), selection.tools.map { it.name })
        assertFalse(selection.input.contains("x".repeat(1000)))
        admit(selection.input)
    }

    @Test fun failedPlanIsAvoidedAcrossEquivalentSubmissionsAndInvalidatesWithAuthorityContractsAndTime() = runBlocking {
        var now = 10L
        val memory = ProfileToolFailureKnowledge.PlanningMemory { now }
        val schema = tool("lookup", 20)
        val calls = mutableListOf<String>()
        val failure = RequestCapacityException("CONTEXT_CAPACITY_EXCEEDED", "cannot fit", 9000, 256, 512, 8192, dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind.UTF8_ESTIMATE)
        suspend fun submit(scope: String) = runCatching {
            LocalPromptSchemaPlanner.select("Use lookup", "observation", listOf(schema), false, scope, memory) { _, selected ->
                if (selected.isNotEmpty()) {
                    calls += scope
                    throw failure
                }
            }
        }
        assertTrue(submit(key).isFailure)
        assertEquals(1, calls.size)
        assertTrue(submit(key).exceptionOrNull()?.message.orEmpty().startsWith("LOCAL_SCHEMA_PLAN_EXHAUSTED"))
        assertEquals(1, calls.size)
        assertTrue(submit("b".repeat(64)).isFailure)
        assertEquals(2, calls.size)
        assertFalse(memory.failed(key, LocalPromptSchemaPlanner.schemaSet(listOf(schema.copy(description = "New contract")))))
        now += ProfileToolFailureKnowledge.MAX_AGE_MS
        assertTrue(submit(key).isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun typedLookupNarrowsItsOwnReadAndDoesNotInventStatusForUnrelatedProseOrAnotherConnection() {
        val tools = listOf(GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__one"), GitHubOperationTool.definition("github_ci", "github_ci__one"))
        val selected = LocalPromptSchemaPlanner.preferredRead("List workflows", tools, true)
        assertEquals("github_ci__one", selected?.name)
        assertTrue(selected?.inputSchema.toString().contains("workflows"))
        assertFalse(selected?.inputSchema.toString().contains("rerun_failed_jobs"))
        assertEquals(null, LocalPromptSchemaPlanner.preferredRead("Tell me a joke", tools, true))
        assertEquals(null, LocalPromptSchemaPlanner.preferredRead("List available tools", tools, true))
        assertEquals(null, LocalPromptSchemaPlanner.preferredRead("List workflows", tools + GitHubOperationTool.definition("github_ci", "github_ci__two"), true))
    }

    @Test fun planningObservationsInvalidateWithTaskScopeRuntimeAuthorityAndExactPresentation() {
        val definition = tool("lookup", 20).copy(githubSelectedRepository = "one/repo", githubSelectedRef = "main")
        val baseline = LocalPromptSchemaPlanner.planningKey("task", "context", "runtime 8192 output512", "permission", listOf(definition))
        val changed = listOf(
            LocalPromptSchemaPlanner.planningKey("other task", "context", "runtime 8192 output512", "permission", listOf(definition)),
            LocalPromptSchemaPlanner.planningKey("task", "new context", "runtime 8192 output512", "permission", listOf(definition)),
            LocalPromptSchemaPlanner.planningKey("task", "context", "runtime 8192 output256", "permission", listOf(definition)),
            LocalPromptSchemaPlanner.planningKey("task", "context", "runtime 8192 output512", "new permission", listOf(definition)),
            LocalPromptSchemaPlanner.planningKey("task", "context", "runtime 8192 output512", "permission", listOf(definition.copy(githubSelectedRepository = "two/repo"))),
            LocalPromptSchemaPlanner.planningKey("task", "context", "runtime 8192 output512", "permission", listOf(definition.copy(githubSelectedRef = "release"))),
            LocalPromptSchemaPlanner.planningKey("task", "context", "runtime 8192 output512", "permission", listOf(definition.copy(description = "longer documentation")))
        )
        assertTrue(changed.all { it != baseline })
    }
}
