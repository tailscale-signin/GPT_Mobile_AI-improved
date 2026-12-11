package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ObjectiveToolRankingTest {
    private val empty = JsonObject(emptyMap())
    private val current = AgentToolDefinition("check_status", "Inspect the active revision and test status.", empty)
    private val historical = AgentToolDefinition("read_archive", "Look up activity at the previous release.", empty)
    private val overview = AgentToolDefinition("organization_overview", "Inspect the repository owner.", empty)
    private val catalog = listOf(overview, historical, current)

    @Test fun objectiveChangesRankingWithoutRemovingOrModifyingAnyTool() {
        for ((objective, first) in listOf("Verify the active revision" to current, "Read the previous release archive" to historical, "Find the organization owner" to overview)) {
            val ranked = ObjectiveToolRanking(objective).forSession(catalog, emptyList())
            assertEquals(catalog.toSet(), ranked.toSet())
            assertEquals(first, ranked.first())
        }
    }

    @Test fun visiblePrerequisitesPrecedeTheirDependentUntilTheSourceActionReturns() {
        val context = current.copy(name = "read_context")
        val write = current.copy(
            name = "commit_change",
            description = "Commit requested change",
            workflowLinks = listOf(AgentToolWorkflowLink("commit", context.name, "read", "Read the current context"))
        )
        val planner = ObjectiveToolRanking("Commit change")
        val catalog = listOf(write, context)
        assertEquals(context, planner.forSession(catalog, emptyList()).first())
        val call = ProviderEvent.ToolCall(
            "c",
            context.name,
            kotlinx.serialization.json.buildJsonObject {
                put("action", kotlinx.serialization.json.JsonPrimitive("read"))
            }
        )
        val result = AgentToolResult("c", ToolResultContent.Text("current"), false)
        fun first(results: List<AgentToolResult>) = planner.forSession(catalog, listOf(AgentToolExchange(listOf(call), results))).first()
        assertEquals(write, first(listOf(result)))
        assertEquals(context, first(listOf(result, result)))
        assertEquals(context, first(listOf(result.copy(errorCode = "STALE"))))
        assertEquals(listOf(write), planner.forSession(listOf(write), emptyList()))
    }

    @Test fun onlyACompletedArgumentFreeLookupIsDeprioritized() {
        val other = current.copy(name = "check_status_again")
        val call = ProviderEvent.ToolCall("a", current.name, empty)
        val result = AgentToolResult("a", ToolResultContent.Text("ready"), false)
        val planner = ObjectiveToolRanking("Inspect status")
        fun first(response: AgentToolResult) = planner.forSession(listOf(current, other), listOf(AgentToolExchange(listOf(call), listOf(response)))).first()
        assertEquals(other, first(result))
        assertEquals(current, first(result.copy(dispatched = false)))
        assertEquals(current, first(result.copy(callId = "unrelated")))
    }
}
