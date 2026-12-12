package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubToolCycleBudgetTest {
    private val tool = AgentToolDefinition("github_context", "Read a bounded repository page", JsonObject(mapOf("type" to JsonPrimitive("object"))))
    private fun budget(replay: Int = 0) = GitHubContinuationBudget(5632, 1266, "Preserve the accepted task and exact tool protocol.", listOf(tool), replay)

    @Test fun zeroNominalReplayCannotAdmitATurnWithNoRoomForItsToolResult() {
        val zero = budget()
        val legacy = budget(128)
        assertEquals(zero.projectionTextLimit("Accepted task"), legacy.projectionTextLimit("Accepted task"))
        val ceiling = zero.projectionTextLimit("Accepted task")
        val text = "x".repeat((ceiling * 3 + 32).toInt())
        assertFalse(zero.fits(text))
        assertTrue(zero.fits("Accepted task"))
        var refused = false
        try {
            zero.requireFits(text)
        } catch (_: RequestCapacityException) {
            refused = true
        }
        assertTrue(refused)
    }

    @Test fun aLongOriginalPendingInvocationShrinksOptionalLedgerBeforeDispatch() {
        val call = ProviderEvent.ToolCall("pending", tool.name, JsonObject(mapOf("immutable_selector" to JsonPrimitive("s".repeat(3200)))))
        val pending = listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("A retained observation."), false))))
        val ordinary = budget(512)
        val bound = ordinary.withPendingExchanges(pending)
        assertTrue(bound.projectionTextLimit("Accepted task") < ordinary.projectionTextLimit("Accepted task"))
        assertEquals("s".repeat(3200), (pending.single().calls.single().arguments["immutable_selector"] as JsonPrimitive).content)
        val old = AgentToolExchange(listOf(call.copy(arguments = JsonObject(mapOf("old" to JsonPrimitive("x".repeat(9000)))))), pending.single().results)
        assertEquals(bound.projectionTextLimit("Accepted task"), ordinary.withPendingExchanges(listOf(old) + pending).projectionTextLimit("Accepted task"))
    }
}
