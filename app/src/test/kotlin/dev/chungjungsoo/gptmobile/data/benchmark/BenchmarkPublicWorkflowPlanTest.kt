package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkPublicWorkflowPlanTest {
    private val actions = listOf("send", "create", "status", "result", "list", "verify", "agent_merge_enable", "agent_merge_verify")
    private val tool = AgentToolDefinition(
        "workflow",
        "Use observed public receipts",
        JsonObject(
            mapOf(
                "properties" to JsonObject(
                    mapOf(
                        "action" to JsonObject(mapOf("enum" to JsonArray(actions.map(::JsonPrimitive)))),
                        "session_id" to JsonObject(emptyMap())
                    )
                )
            )
        )
    )

    private fun event(id: String, action: String, result: String, session: String? = null): AgentToolExchange {
        val args = mutableMapOf("action" to JsonPrimitive(action))
        session?.let { args["session_id"] = JsonPrimitive(it) }
        return AgentToolExchange(
            listOf(ProviderEvent.ToolCall(id, tool.name, JsonObject(args))),
            listOf(AgentToolResult(id, ToolResultContent.Text(result), false))
        )
    }

    @Test fun workerReadinessRequiresTheMatchingSessionAndProducer() {
        val created = event("a", "create", "session_id=opaque; worker=STARTING")
        fun plan(body: String, id: String = "opaque") = benchmarkPublicWorkflowPlan(tool, listOf(created, event("b", "status", body, id)))
        assertEquals("status", plan("session.start producer=bootstrap; worker=READY")?.preferredAction)
        assertEquals("status", plan("transport.open producer=copilot-agent; worker=READY")?.preferredAction)
        assertEquals("status", plan("session.start producer=copilot-agent; worker=READY; session_id=foreign")?.preferredAction)
        assertNull(plan("session.start producer=copilot-agent; worker=READY", "foreign"))
        assertNull(plan("session.start producer=copilot-agent; worker=READY; session_id=foreign; session_id=opaque"))
        val ready = requireNotNull(plan("session.start producer=copilot-agent; worker=READY"))
        assertEquals("send", ready.preferredAction)
        assertEquals(benchmarkHash("opaque"), ready.sessionHash)
        assertNull(benchmarkPublicWorkflowPlan(tool, listOf(created, created)))
    }

    @Test fun paginationAndPostEnablePlanningKeepTheFullActionContract() {
        fun plan(op: String, text: String) = benchmarkPublicWorkflowPlan(tool, listOf(event("x", op, text)))
        assertNull(plan("list", "hasNextPage=true"))
        assertEquals("list", plan("list", "hasNextPage=true, continuation_call.cursor=token")?.preferredAction)
        assertEquals("verify", plan("list", "hasNextPage=false")?.preferredAction)
        val enabled = requireNotNull(plan("agent_merge_enable", "accepted"))
        val enum = enabled.order(tool).inputSchema.getValue("properties").jsonObject.getValue("action").jsonObject["enum"] as JsonArray
        assertEquals(JsonPrimitive("agent_merge_verify"), enum.first())
        assertEquals(actions.map(::JsonPrimitive).toSet(), enum.toSet())
    }
}
