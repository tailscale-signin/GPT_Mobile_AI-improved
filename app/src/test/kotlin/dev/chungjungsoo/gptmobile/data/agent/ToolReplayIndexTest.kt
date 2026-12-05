package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolReplayIndexTest {
    private fun exchange(id: String, text: String = "Exact source $id ".repeat(80)): AgentToolExchange {
        val call = ProviderEvent.ToolCall(id, "workspace_read", buildJsonObject { put("path", "$id.kt") })
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, ToolResultContent.Text(text), false)))
    }

    @Test fun appendingOneResultIndexesOnlyThatResultAndUnchangedProjectionHitsTheCache() = runTest {
        val cache = ToolExchangeCompactor.RenderCache()
        val index = ToolReplayIndex()
        val history = (1..80).map { exchange("file-$it") }
        suspend fun prepare(items: List<AgentToolExchange>, retained: ToolReplayIndex?) = ToolReplayPreparation.prepare(items, 1800, 800, false, null, cache = cache, index = retained)
        val first = prepare(history, index)
        val repeated = prepare(history, index)
        assertEquals(first.copy(compactionMicros = 0), repeated.copy(compactionMicros = 0))
        assertEquals(80L, index.work()["indexed_results"])
        assertEquals(1L, index.work()["projection_hits"])
        val next = history + exchange("new-source")
        val indexed = prepare(next, index)
        val uncached = prepare(next, null)
        assertEquals(uncached.copy(compactionMicros = 0), indexed.copy(compactionMicros = 0))
        assertEquals(81L, index.work()["indexed_results"])
        assertEquals(81L, index.work()["retained_exchanges"])
        assertTrue(indexed.exchanges.flatMap { it.calls }.any { it.callId == "new-source" })
    }

    @Test fun everyDeliveryAndContextInputInvalidatesProjectionWithoutReindexingBodies() = runTest {
        val history = (1..6).map { exchange("source-$it") }
        val index = ToolReplayIndex()
        val cache = ToolExchangeCompactor.RenderCache()
        val delivered = ToolResultDeliveryProof.capture(history.first().results, cache)
        val instruction = buildJsonObject {
            put("schema", "github.runner-instruction.v1")
            put("instruction", "Preserve the selected branch and exact pending result.")
        }
        data class Input(val budget: Int = 1800, val result: Int = 700, val task: String? = null, val consumed: Set<String> = emptySet(), val proofs: Map<String, String> = emptyMap(), val required: Map<String, String?> = emptyMap(), val priority: Set<String> = emptySet(), val control: ReplayControl? = null)
        val cases = listOf(
            Input(),
            Input(budget = 950),
            Input(result = 350),
            Input(task = "Inspect source-2.kt"),
            Input(consumed = delivered.keys),
            Input(consumed = delivered.keys, proofs = delivered),
            Input(required = delivered),
            Input(required = mapOf("source-1" to "0".repeat(64))),
            Input(priority = setOf("source-2")),
            Input(control = ReplayControl(null, listOf(instruction)))
        )
        for (input in cases) {
            suspend fun prepare(retained: ToolReplayIndex?) = ToolReplayPreparation.prepare(history, input.budget, input.result, input.task != null, input.task, input.consumed, input.proofs, input.required, input.priority, cache, input.control, retained)
            val actual = prepare(index)
            val expected = prepare(null)
            assertEquals(input.toString(), expected.copy(compactionMicros = 0), actual.copy(compactionMicros = 0))
        }
        assertEquals(6L, index.work()["indexed_results"])
        assertEquals(0L, index.work()["projection_hits"])
    }

    @Test fun changedBackingListsCannotReuseThePriorProjectionOrManufactureDelivery() = runTest {
        val initial = exchange("same-id")
        val calls = initial.calls.toMutableList()
        val results = initial.results.toMutableList()
        val history = listOf(AgentToolExchange(calls, results))
        val index = ToolReplayIndex()
        val cache = ToolExchangeCompactor.RenderCache()
        suspend fun prepare(retained: ToolReplayIndex?) = ToolReplayPreparation.prepare(history, 1800, 700, false, null, cache = cache, index = retained)
        val original = prepare(index)
        val proofs = ToolResultDeliveryProof.capture(original.exchanges.flatMap { it.results }, cache)
        calls[0] = calls[0].copy(arguments = buildJsonObject { put("path", "another-authorized-source.kt") })
        results[0] = results[0].copy(content = ToolResultContent.Text("The write outcome is unknown."), isError = true, errorCode = "TOOL_OUTCOME_UNKNOWN")
        val current = prepare(index)
        assertEquals(prepare(null).copy(compactionMicros = 0), current.copy(compactionMicros = 0))
        assertEquals(2L, index.work()["indexed_results"])
        assertEquals(0L, index.work()["projection_hits"])
        assertTrue(current.exchanges.single().results.single().isError)
        assertFalse(ToolResultDeliveryProof.matches(current.exchanges.single().results.single(), proofs, cache))
        assertTrue(ToolResultDeliveryProof.capture(current.exchanges.single().results, cache).isEmpty())
    }

    @Test fun evictionAndOversizedHistoryReleaseIndexedSegments() {
        val index = ToolReplayIndex(maximumExchanges = 3)
        val cache = ToolExchangeCompactor.RenderCache()
        val history = (1..3).map { exchange("file-$it") }
        assertEquals(ToolExchangeCompactor.estimateTokens(history, cache), index.snapshot(history, cache).tokens)
        index.snapshot(history.takeLast(1), cache)
        assertEquals(1L, index.work()["retained_exchanges"])
        val oversized = history + exchange("file-4")
        assertEquals(ToolExchangeCompactor.estimateTokens(oversized, cache), index.snapshot(oversized, cache).tokens)
        assertEquals(0L, index.work()["retained_exchanges"])
        index.snapshot(emptyList(), cache)
        assertEquals(0L, index.work()["retained_exchanges"])
    }
}
