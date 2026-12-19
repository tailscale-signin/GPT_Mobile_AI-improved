package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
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

    @Test fun pressureDetachesDerivedStateAndRejectsStaleProjectionWithoutLosingEvidence() = runTest {
        val index = ToolReplayIndex()
        val cache = ToolExchangeCompactor.RenderCache()
        val history = listOf(exchange("first"), exchange("pending"))
        val original = index.snapshot(history, cache)
        fun request(version: Long) = ToolReplayIndex.Request(version, 1800, 800, false, null, emptySet(), emptyMap(), emptyMap(), emptySet(), null)
        val projection = ToolReplayPreparation.prepare(history, 1800, 800, false, null, cache = cache, index = index)
        assertEquals(projection, index.projection(request(original.version)))
        index.releaseOptionalMemory()
        assertEquals(0L, index.work()["retained_exchanges"])
        assertEquals(history.flatMap { it.results }, original.rows.map { it.result })
        index.retain(request(original.version), projection)
        assertEquals(null, index.projection(request(original.version)))
        val rebuilt = index.snapshot(history, cache)
        assertTrue(rebuilt.version != original.version)
        assertEquals(original.rows.map { it.fingerprint }, rebuilt.rows.map { it.fingerprint })
        assertEquals(original.tokens, rebuilt.tokens)
        index.retain(request(original.version), projection)
        assertEquals(null, index.projection(request(original.version)))
        val actual = ToolReplayPreparation.prepare(history, 1800, 800, false, null, cache = cache, index = index)
        val expected = ToolReplayPreparation.prepare(history, 1800, 800, false, null, cache = cache)
        assertEquals(expected.copy(compactionMicros = 0), actual.copy(compactionMicros = 0))
    }

    @Test fun logicalRetentionCeilingDoesNotTruncateAnActiveSnapshot() = runTest {
        val index = ToolReplayIndex(maximumRetainedTokens = 4096)
        val cache = ToolExchangeCompactor.RenderCache()
        val history = listOf(exchange("first"), exchange("large", "x".repeat(20000)), exchange("pending"))
        val snapshot = index.snapshot(history, cache)
        assertEquals(ToolExchangeCompactor.estimateTokens(history, cache), snapshot.tokens)
        assertEquals(history.flatMap { it.results }, snapshot.rows.map { it.result })
        assertTrue(snapshot.tokens > 4096)
        assertEquals(0L, index.work()["retained_exchanges"])
        val actual = ToolReplayPreparation.prepare(history, 1800, 800, false, null, cache = cache, index = index)
        val expected = ToolReplayPreparation.prepare(history, 1800, 800, false, null, cache = cache)
        assertEquals(expected.copy(compactionMicros = 0), actual.copy(compactionMicros = 0))
        assertEquals(0L, index.work()["retained_exchanges"])
    }

    @Test fun unmeasuredDistinctRetainedBodyIsNotPinnedByTheOptionalIndex() {
        val index = ToolReplayIndex()
        val cache = ToolExchangeCompactor.RenderCache()
        val original = exchange("retained")
        val result = original.results.single().copy(retainedContent = ToolResultContent.Text("original body".repeat(1000)))
        val history = listOf(original.copy(results = listOf(result)))
        assertEquals(result, index.snapshot(history, cache).rows.single().result)
        assertEquals(0L, index.work()["retained_exchanges"])
    }

    @Test fun callMetadataMeasurementMatchesWireEstimateWithoutSerializingArguments() {
        val values = listOf("", "ASCII", "é漢🚀", "\\\"\n\u0000", "\uD800", "\uDC00", "漢🚀\n".repeat(100_000))
        for (name in listOf("workspace_read", "漢🚀", "\uD800")) {
            for (value in values) {
                val call = ProviderEvent.ToolCall("id", name, buildJsonObject { put("path", value) })
                val expected = ContextTokenEstimate.estimate(name + call.arguments.toString()).toLong() + 24
                assertEquals(expected, ToolExchangeCompactor.callMetadataTokens(call))
            }
        }
    }

    @Test fun excessiveCallArgumentNestingCannotBeAdmittedAsSmallMetadata() {
        var nested: JsonElement = JsonPrimitive("leaf")
        repeat(150) { nested = JsonArray(listOf(nested)) }
        val call = ProviderEvent.ToolCall("deep", "workspace_read", buildJsonObject { put("nested", nested) })
        val exchange = AgentToolExchange(listOf(call), emptyList())
        assertEquals(Int.MAX_VALUE, ToolExchangeCompactor.estimateTokens(listOf(exchange)))
        val index = ToolReplayIndex()
        assertEquals(Int.MAX_VALUE, index.snapshot(listOf(exchange), ToolExchangeCompactor.RenderCache()).tokens)
        assertEquals(0L, index.work()["retained_exchanges"])
    }

    @Test fun oversizedAndDeepCallArgumentsNeverRequireDuplicateIdentitySerialization() {
        val cache = ToolExchangeCompactor.RenderCache()
        val original = exchange("source")
        val result = original.results.single()
        val call = original.calls.single()
        val huge = call.copy(arguments = buildJsonObject { put("query", "界".repeat(100_000)) })
        var nested: JsonElement = JsonPrimitive("leaf")
        repeat(150) { nested = JsonArray(listOf(nested)) }
        val deep = call.copy(arguments = buildJsonObject { put("nested", nested) })
        val index = ToolReplayIndex()
        for (unqualified in listOf(huge, deep)) {
            val history = listOf(AgentToolExchange(listOf(unqualified), listOf(result)))
            val snapshot = index.snapshot(history, cache)
            assertEquals(null, snapshot.rows.single().fingerprint)
            assertEquals(result, snapshot.rows.single().result)
            assertEquals(null, ToolExchangeCompactor.duplicateFingerprint(unqualified, result, "digest"))
        }
        assertEquals(null, ToolExchangeCompactor.duplicateFingerprint(null, result, "digest"))
        assertTrue(ToolExchangeCompactor.duplicateFingerprint(call, result, "digest") != null)
    }

    @Test fun duplicateIdentityDistinguishesNullErrorFromLiteralNullAndRetainsEqualCalls() {
        val original = exchange("source")
        val call = original.calls.single()
        val result = original.results.single()
        val identity = ToolExchangeCompactor.duplicateFingerprint(call, result, "digest")
        assertTrue(identity != null)
        assertEquals(identity, ToolExchangeCompactor.duplicateFingerprint(call.copy(callId = "another"), result, "digest"))
        assertTrue(identity != ToolExchangeCompactor.duplicateFingerprint(call, result.copy(errorCode = "null"), "digest"))
        assertTrue(identity != ToolExchangeCompactor.duplicateFingerprint(call.copy(name = "other"), result, "digest"))
    }

    @Test fun oversizedOptionalControlAndRequestAreNotRetained() {
        val index = ToolReplayIndex()
        val cache = ToolExchangeCompactor.RenderCache()
        val snapshot = index.snapshot(listOf(exchange("source")), cache)
        val large = "界".repeat(100_000)
        val control = ReplayControl(buildJsonObject { put("large", large) }, emptyList())
        var controlBuilds = 0
        repeat(2) {
            assertEquals(
                control,
                index.control(snapshot.version, false, null) {
                    controlBuilds++
                    control
                }
            )
        }
        assertEquals(2, controlBuilds)
        val request = ToolReplayIndex.Request(snapshot.version, 1800, 800, false, large, emptySet(), emptyMap(), emptyMap(), emptySet(), null)
        val projection = ReplayProjection(emptyList(), 10, 10, 0, null, emptyList())
        index.retain(request, projection)
        assertEquals(null, index.projection(request))
        val small = request.copy(task = "source")
        index.retain(small, projection.copy(continuationMemory = control.continuationMemory))
        assertEquals(null, index.projection(small))
        index.retain(small, projection)
        assertEquals(projection, index.projection(small))
        assertTrue(index.canCache(snapshot.version))
        index.releaseOptionalMemory()
        assertFalse(index.canCache(snapshot.version))
    }

    @Test fun oversizedRankTaskIsNotPinnedByTheOptionalRow() {
        val index = ToolReplayIndex()
        val row = index.snapshot(listOf(exchange("source")), ToolExchangeCompactor.RenderCache()).rows.single()
        val task = "x".repeat(100_000)
        var calls = 0
        repeat(2) { row.score(task) { ++calls } }
        assertEquals(2, calls)
        repeat(2) { row.score("short") { ++calls } }
        assertEquals(3, calls)
    }

    @Test fun pressureDuringControlConstructionCannotResurrectDetachedCache() {
        val index = ToolReplayIndex()
        val cache = ToolExchangeCompactor.RenderCache()
        val history = listOf(exchange("source"))
        val snapshot = index.snapshot(history, cache)
        val control = ReplayControl(null, emptyList())
        assertEquals(
            control,
            index.control(snapshot.version, false, null) {
                index.releaseOptionalMemory()
                control
            }
        )
        assertEquals(0L, index.work()["retained_exchanges"])
        val rebuilt = index.snapshot(history, cache)
        assertTrue(rebuilt.version != snapshot.version)
        val newer = ReplayControl(buildJsonObject { put("generation", "new") }, emptyList())
        assertEquals(newer, index.control(rebuilt.version, false, null) { newer })
    }
}
