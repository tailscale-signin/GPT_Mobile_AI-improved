package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.modelText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolReplayEnvelopeBudgetTest {
    private val instruction = buildJsonObject {
        put("schema", "github.runner-instruction.v1")
        put("instruction", "Continue the accepted task from its exact source receipts; preserve the user's choice and the existing permission boundary.")
    }
    private val memory = buildJsonObject {
        put("schema", "github.continuation-control.v1")
        put(
            "decisions",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("question", "Which layout?")
                        put("user_answer", "Compact")
                        put("cancelled", false)
                    }
                )
            )
        )
    }

    private fun pair(id: String, padding: Int = 0, content: ToolResultContent = ToolResultContent.Text("Exact observation for $id"), annotations: List<JsonObject> = emptyList()): AgentToolExchange {
        val call = ProviderEvent.ToolCall(
            id,
            "github_read",
            buildJsonObject {
                put("path", "source.kt")
                if (padding > 0) put("retained_selector", "x".repeat(padding))
            }
        )
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, content, false, assistMetadata = annotations)))
    }

    private fun tokens(value: String): Int = ((value.encodeToByteArray().size.toLong() + 2) / 3).toInt()

    private fun providerTokens(exchanges: List<AgentToolExchange>): Int = exchanges.sumOf { exchange ->
        exchange.calls.sumOf { tokens((it.originalInvocation?.name ?: it.name) + (it.originalInvocation?.arguments ?: it.arguments).toString()) + 24 } +
            exchange.results.sumOf { tokens(it.modelText()) + 24 }
    } + (SavedPageReading.instruction(exchanges)?.let { tokens(it) + 8 } ?: 0)

    private fun boundary(allowance: Int, overage: Int): List<AgentToolExchange> {
        val pending = pair("pending", content = ToolResultContent.Text("Exact quoted source: \"selected\"\n\\path\t😀"), annotations = listOf(instruction))
        val target = allowance + overage
        val base = listOf(pair("historical", 1), pending)
        val estimate = 1 + (target - providerTokens(base)) * 3
        return (estimate - 6..estimate + 6).asSequence().filter { it > 0 }.map { listOf(pair("historical", it), pending) }
            .first { providerTokens(it) == target && ToolExchangeCompactor.estimateTokens(it) <= allowance }
    }

    @Test fun observedOneAndTenTokenEnvelopeOverrunsFitWithoutChangingAnyRetainedBody() = runBlocking {
        for ((allowance, overage) in listOf(2998 to 10, 3121 to 1)) {
            val original = boundary(allowance, overage)
            val cache = ToolExchangeCompactor.RenderCache()
            assertTrue(ToolExchangeCompactor.estimateTokens(original, cache) <= allowance)
            assertEquals(allowance + overage, SavedPageReading.projectionTokens(original, cache))
            val (fitted, used) = SavedPageReading.providerProjection(original, null, null, allowance, cache) { it }
            assertTrue(used <= allowance)
            assertEquals(providerTokens(fitted), used)
            assertEquals(original.last(), fitted.single())
            assertEquals(allowance + overage, providerTokens(original))
            assertEquals(listOf("historical", "pending"), original.flatMap { it.calls }.map { it.callId })
        }
    }

    @Test fun exactSerializedMeasurementCountsEscapingUtf8FallbacksAndPerResultRoundingOnce() {
        val exchanges = listOf(
            pair("escaped", content = ToolResultContent.Text("line\n\t\r\"\\\u0001😀中".repeat(20)), annotations = listOf(instruction)),
            pair("json", content = ToolResultContent.Json(buildJsonObject { put("source", "a\n\"b\"😀") }), annotations = listOf(memory)),
            pair("empty", content = ToolResultContent.Text("")),
            pair("short-a", content = ToolResultContent.Text("a"), annotations = listOf(instruction)),
            pair("short-ab", content = ToolResultContent.Text("ab"), annotations = listOf(instruction))
        )
        val cache = ToolExchangeCompactor.RenderCache()
        assertEquals(providerTokens(exchanges), SavedPageReading.projectionTokens(exchanges, cache))
        val budget = providerTokens(exchanges)
        assertEquals(exchanges to budget, ToolReplayEnvelopeBudget.fit(exchanges, budget, cache))
    }

    @Test fun wholePairEvictionRebindsMandatoryChoicesInstructionsAndReadingNotes() = runBlocking {
        val old = pair("old-carrier", 12000, annotations = listOf(instruction))
        val owed = pair("owed", content = ToolResultContent.Json(buildJsonObject { put("source", "Exact owed page \"quoted\"\n😀") }))
        val priority = pair("priority")
        val first = pair("pending-a")
        val second = pair("pending-b")
        val pending = AgentToolExchange(first.calls + second.calls, first.results + second.results)
        val original = listOf(old, owed, priority, pending)
        val sources = SavedPageReading.sources(listOf(owed), ToolResultDeliveryProof.capture(owed.results))
        val reading = SavedPageReading.append(null, sources, "Retained source finding with exact receipt provenance.")
        val expected = listOf(owed, priority, pending.copy(results = pending.results.dropLast(1) + pending.results.last().copy(assistMetadata = listOf(memory, instruction))))
        val cache = ToolExchangeCompactor.RenderCache()
        val budget = SavedPageReading.projectionTokens(SavedPageReading.project(expected, reading, null), cache)
        val (fitted, used) = SavedPageReading.providerProjection(
            original,
            reading,
            null,
            budget,
            cache,
            protectedCallIds = setOf("owed", "priority"),
            continuationMemory = memory
        ) { it }
        assertTrue(used <= budget)
        assertEquals(providerTokens(fitted), used)
        assertEquals(listOf("owed", "priority", "pending-a", "pending-b"), fitted.flatMap { it.calls }.map { it.callId })
        val originalCalls = original.flatMap { it.calls }.associateBy { it.callId }
        val originalResults = original.flatMap { it.results }.associateBy { it.callId }
        fitted.flatMap { it.calls }.forEach { assertEquals(originalCalls[it.callId], it) }
        fitted.flatMap { it.results }.forEach { assertEquals(originalResults.getValue(it.callId).content, it.content) }
        val annotations = fitted.flatMap { it.results }.flatMap { it.assistMetadata }
        assertTrue(memory in annotations && instruction in annotations)
        assertEquals(reading.getValue("reads"), fitted.flatMap { it.results }.single { it.savedPageReading != null }.savedPageReading?.get("reads"))
        assertEquals(ToolResultDeliveryProof.capture(owed.results), ToolResultDeliveryProof.capture(fitted.flatMap { it.results }).filterKeys { it == "owed" })
        assertEquals(listOf(instruction), old.results.single().assistMetadata)
    }

    @Test fun irreducibleOwedPageAndPendingBatchRemainExactAndOverBudget() = runBlocking {
        val owed = pair("owed", content = ToolResultContent.Json(buildJsonObject { put("source", "Exact evidence \"quoted\"\n😀".repeat(80)) }))
        val one = pair("pending-one")
        val two = pair("pending-two")
        val pending = AgentToolExchange(one.calls + two.calls, one.results + two.results)
        val mandatory = listOf(owed, pending)
        val cache = ToolExchangeCompactor.RenderCache()
        val allowance = providerTokens(mandatory) - 1
        val original = listOf(pair("optional", 500)) + mandatory
        val (fitted, used) = SavedPageReading.providerProjection(original, null, null, allowance, cache, protectedCallIds = setOf("owed")) { it }
        assertEquals(mandatory, fitted)
        assertEquals(allowance + 1, used)
        assertEquals(ToolResultDeliveryProof.capture(owed.results), ToolResultDeliveryProof.capture(fitted.first().results))
        assertEquals(pending.calls, fitted.last().calls)
        assertEquals(original.first().calls.single().callId, "optional")
    }

    @Test fun finalProjectionDoesNotAcknowledgeEvictedSuccessButStillConsumesExactErrors() {
        val evicted = pair("evicted")
        val success = pair("success")
        val error = pair("error").let { it.copy(results = listOf(it.results.single().copy(isError = true, errorCode = "INVALID_ARGUMENTS"))) }
        val exact = (evicted.results + success.results + error.results)
        val final = listOf(success, error)
        assertEquals(setOf("success", "error"), ToolReplayEnvelopeBudget.retainedExactCallIds(exact, final))
        assertEquals(setOf("success"), ToolResultDeliveryProof.capture(final.flatMap { it.results }).keys)
        val changed = error.copy(results = listOf(error.results.single().copy(content = ToolResultContent.Text("Different error body"))))
        assertTrue(ToolReplayEnvelopeBudget.retainedExactCallIds(exact, listOf(changed)).isEmpty())
        assertEquals(setOf("evicted", "success"), ToolResultDeliveryProof.capture(exact).keys)
    }

    @Test fun boundedReplanningKeepsEveryPriorityReceiptAndTheCompletePendingBatch() {
        val history = (0 until 80).map { pair("history-$it", 200) }
        val pending = pair("pending")
        val priority = history[40]
        val required = listOf(priority, pending)
        val cache = ToolExchangeCompactor.RenderCache()
        var projections = 0
        val (fitted, used) = ToolReplayEnvelopeBudget.fit(history + pending, providerTokens(required), cache, setOf("history-40")) {
            projections++
            it
        }
        assertTrue(projections <= 33)
        assertEquals(required, fitted)
        assertTrue(used <= providerTokens(required))
        assertEquals(80, history.size)
    }

    @Test fun aLocalSavedReadSuffixCannotReplaceTheOriginalPendingBatch() {
        val name = "github_read"
        val cursor = "retained:10:1536"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("$name:$cursor".encodeToByteArray()).take(12).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val call = ProviderEvent.ToolCall("saved-result-consume-$digest", name, buildJsonObject { put("view_cursor", cursor) })
        val suffix = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Exact local page"), false)))
        val pending = pair("pending", 500)
        assertTrue(SavedViewRecoveryBatch.isComplete(suffix))
        assertEquals(setOf("pending"), ToolReplayEnvelopeBudget.pendingCallIds(listOf(pending, suffix)))
        val (fitted, used) = ToolReplayEnvelopeBudget.fit(listOf(pending, suffix), providerTokens(pending.let(::listOf)), ToolExchangeCompactor.RenderCache())
        assertEquals(listOf(pending), fitted)
        assertFalse(fitted.flatMap { it.calls }.any { it.callId == call.callId })
        assertEquals(providerTokens(fitted), used)
    }
}
