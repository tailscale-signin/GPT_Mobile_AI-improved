package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTaskRecoveryTest {
    @Test fun readVetoesAllowQualifiedAnswerButUnknownWritesRequireReconciliation() {
        val result = AgentToolResult("id", ToolResultContent.Text("Unavailable"), true, errorCode = "PROVIDER_COOLDOWN", dispatched = false)
        for (key in listOf("retryable", "replay_safe", "request_replay_allowed")) {
            assertEquals(TaskRecoveryDecision.QUALIFIED_ANSWER, SearchTaskRecovery.decide(result.copy(executionReceipt = buildJsonObject { put(key, false) })))
        }
        for (key in listOf("requires_reconciliation", "mutation")) {
            assertEquals(TaskRecoveryDecision.RECONCILIATION_REQUIRED, SearchTaskRecovery.decide(result.copy(executionReceipt = buildJsonObject { put(key, true) })))
        }
    }
}
