package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolPairOwnershipTest {
    private fun exchange(calls: List<String>, results: List<String>) = AgentToolExchange(
        calls.map { ProviderEvent.ToolCall(it, "github_read", JsonObject(emptyMap())) },
        results.map { AgentToolResult(it, ToolResultContent.Text("source ".repeat(500)), false) }
    )

    @Test fun protocolRejectsCrossExchangeAndBlankIdentitiesBeforeAnyProjection() {
        val malformed = listOf(
            listOf(exchange(listOf("a"), listOf("b")), exchange(listOf("b"), listOf("a"))),
            listOf(exchange(listOf("a"), emptyList()), exchange(emptyList(), listOf("a"))),
            listOf(exchange(listOf("a"), listOf("a")), exchange(listOf("a"), listOf("a"))),
            listOf(exchange(listOf(""), listOf(""))),
            listOf(exchange(listOf(" "), listOf(" "))),
            listOf(exchange(listOf("a", "b"), listOf("a", "a")))
        )
        for (rounds in malformed) {
            for (budget in listOf(64, Int.MAX_VALUE)) {
                assertTrue(runCatching { ToolExchangeCompactor.compactProtocol(rounds, budget, 64) }.exceptionOrNull() is IllegalArgumentException)
            }
        }
    }

    @Test fun validIndependentExchangesKeepEveryOriginalPairUnderCompaction() {
        val rounds = listOf(
            exchange(listOf("a", "b"), listOf("b", "a")),
            exchange(listOf("c"), listOf("c"))
        )
        assertEquals(rounds, ToolExchangeCompactor.compactProtocol(rounds, Int.MAX_VALUE, 64))
        val projected = ToolExchangeCompactor.compactProtocol(rounds, 128, 64)
        assertEquals(rounds.map { it.calls }, projected.map { it.calls })
        assertEquals(rounds.map { it.results.map { result -> result.callId } }, projected.map { it.results.map { result -> result.callId } })
    }
}
