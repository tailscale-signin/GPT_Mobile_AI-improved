package dev.chungjungsoo.gptmobile.data.agent

import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ToolReplayDeliveryRunnerTest {
    @Test fun nearBoundaryAnnotatedReplayKeepsPendingErrorConsumptionAndEveryJournaledBody() = runBlocking {
        for ((allowance, overage) in listOf(2998 to 10, 3121 to 1)) {
            val directory = Files.createTempDirectory("replay-envelope").toFile()
            try {
                val cache = ToolExchangeCompactor.RenderCache()
                val instruction = buildJsonObject {
                    put("schema", "github.runner-instruction.v1")
                    put("instruction", "Keep the accepted request and report the observed argument failure.")
                }
                val pendingCall = ProviderEvent.ToolCall("pending", "lookup", JsonObject(emptyMap()))
                val pendingResult = AgentToolResult("pending", ToolResultContent.Text("Exact error: \"missing selector\"\n\\path\t😀"), true, errorCode = "INVALID_ARGUMENTS", assistMetadata = listOf(instruction))
                val pending = AgentToolExchange(listOf(pendingCall), listOf(pendingResult))
                fun history(padding: Int): AgentToolExchange {
                    val call = ProviderEvent.ToolCall("historical", "lookup", buildJsonObject { put("selector", "x".repeat(padding)) })
                    return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Exact earlier observation"), false)))
                }
                // Search the actual projection. Escaping and envelope metadata can
                // change its cost independently of the padding's UTF-8 length.
                var low = 1
                var high = (allowance + overage) * 6
                while (low < high) {
                    val middle = low + (high - low) / 2
                    if (SavedPageReading.projectionTokens(listOf(history(middle), pending), cache) < allowance + overage) {
                        low = middle + 1
                    } else {
                        high = middle
                    }
                }
                val original = listOf(history(low), pending)
                assertTrue(SavedPageReading.projectionTokens(original, cache) > allowance)
                assertTrue(ToolExchangeCompactor.estimateTokens(original, cache) <= allowance)
                val checkpoint = ToolBatchCheckpoint.forTurn(directory, 1, "task", persistent = true)
                var executed = 0
                val reader = object : AgentTool {
                    override val definition = AgentToolDefinition("lookup", "Read", JsonObject(emptyMap()))
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        executed++
                        return original.flatMap { it.results }.single { it.callId == callId }
                    }
                }
                val projections = mutableListOf<List<AgentToolExchange>>()
                var rounds = 0
                val provider = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        projections += exchanges.toList()
                        when (rounds++) {
                            0 -> emit(original.first().calls.single())
                            1 -> emit(pendingCall)
                            else -> {
                                emit(ProviderEvent.TextDelta("The observed lookup needs a corrected selector."))
                                emit(ProviderEvent.Completed)
                            }
                        }
                    }
                }
                val events = AgentRunner(
                    AgentRunLimits(maxRounds = 4, maxToolCalls = 4, maxReplayTokens = allowance, maxReplayResultTokens = allowance),
                    checkpoint = checkpoint
                ).run(provider, listOf(reader)).toList()
                // Run assertions outside the provider so the runner cannot translate
                // a failed assertion into an opaque provider failure.
                projections.forEach { assertTrue(SavedPageReading.projectionTokens(it, cache) <= allowance) }
                val replay = projections.last()
                assertEquals(listOf(pendingCall.captureProviderInvocation()), replay.flatMap { it.calls })
                assertEquals(pendingResult.content, replay.single().results.single().content)
                assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
                assertEquals(2, executed)
                assertEquals(3, rounds)
                val restored = checkpoint.recoverySnapshot()
                assertTrue("pending" in restored.consumedCallIds)
                assertFalse("pending" in restored.deliveredResultDigests)
                assertEquals(original.flatMap { it.results }.associate { it.callId to it.content }, restored.completedExchanges.flatMap { it.results }.associate { it.callId to it.content })
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun completedContinuationCannotPersistTheCallersUnsentBodyAsDelivered() = runBlocking {
        for (reopen in listOf(false, true)) {
            val directory = Files.createTempDirectory("replay-delivery").toFile()
            try {
                val call = ProviderEvent.ToolCall("source", "lookup", JsonObject(emptyMap()))
                val result = AgentToolResult(call.callId, ToolResultContent.Text("Exact original source body"), false)
                val checkpoint = ToolBatchCheckpoint.forTurn(directory, 1, "task", persistent = true)
                checkpoint.enqueue(listOf(call))
                checkpoint.complete(call, result)
                checkpoint.finish()
                val reader = object : AgentTool {
                    override val definition = AgentToolDefinition(call.name, "Read", JsonObject(emptyMap()))
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("A completed tool must not be repeated")
                }
                fun provider(vararg events: ProviderEvent) = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(*events)
                }
                val first = if (reopen) {
                    provider(ProviderEvent.TextDelta("First finding. "), ProviderEvent.Failed("The response reached its output limit.", transportComplete = true))
                } else {
                    provider(ProviderEvent.TextDelta("Complete finding."), ProviderEvent.Completed)
                }
                val continued = GitHubOutputContinuationSession(first) { _, _, _ -> provider(ProviderEvent.TextDelta("Next finding from bounded source notes."), ProviderEvent.Completed) }
                val events = AgentRunner(AgentRunLimits(maxRounds = 4, maxToolCalls = 4), checkpoint = checkpoint).run(continued, listOf(reader)).toList()
                assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
                val restored = checkpoint.recoverySnapshot()
                assertEquals(!reopen, call.callId in restored.consumedCallIds)
                assertEquals(if (reopen) null else ToolResultDeliveryProof.digest(result.content), restored.deliveredResultDigests[call.callId])
            } finally {
                directory.deleteRecursively()
            }
        }
    }
}
