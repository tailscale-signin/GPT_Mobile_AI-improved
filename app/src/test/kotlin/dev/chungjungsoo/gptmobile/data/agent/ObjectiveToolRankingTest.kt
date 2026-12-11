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
