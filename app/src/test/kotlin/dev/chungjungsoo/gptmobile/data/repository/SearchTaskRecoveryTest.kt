package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTaskRecoveryTest {
    private val task = "Is Orion Example dead?"
    private val owner = OutputLineage(OutputOrigin.MODEL_TEXT, "primary-call")
    private val usage = ProviderEvent.Usage(inputTokens = 10, outputTokens = 20, finishReason = "stop", invocationId = "primary-call")
    private val unavailable = AppSearchContext().apply {
        searchFailureFallback = true
        historicalStatusFallbackAllowed = true
    }

    private fun provider(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flowOf(*events)
    }

    private suspend fun checked(text: String, search: AppSearchContext = unavailable): ProviderEvent.TextDelta {
        val source = provider(ProviderEvent.TextDelta(text.take(4), owner), ProviderEvent.TextDelta(text.drop(4), owner), usage, ProviderEvent.Completed)
        val session = SearchTaskRecovery.protectStatus(source, task, search, true)
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(usage, events.filterIsInstance<ProviderEvent.Usage>().single())
        assertEquals(ProviderEvent.Completed, events.last())
        return events.filterIsInstance<ProviderEvent.TextDelta>().single()
    }

    @Test fun staleUnsupportedAndOverlongClaimsNeverLeakEvenWhenSplitAcrossChunks() = runBlocking {
        for (claim in listOf(
            "As of my 2024 knowledge he is still alive. I couldn't verify this live.",
            "I could not verify it, but from my knowledge he is not dead as of July 24, 2025.",
            "He died on July 24, 2025. [S1]",
            "He died on July 24, 2099. I couldn't verify this live. This is from existing knowledge.",
            "X".repeat(2049)
        )) {
            val report = checked(claim)
            assertEquals(OutputOrigin.APPLICATION_REPORT, report.lineage.origin)
            assertTrue("retry live search" in report.text)
        }
    }

    @Test fun aQualifiedDatedAccountKeepsItsLineageOnlyWhenHistoricalSynthesisIsAllowed() = runBlocking {
        val answer = "Orion Example died on July 24, 2024. I couldn’t verify this live. This is from existing knowledge."
        assertEquals(ProviderEvent.TextDelta(answer, owner), checked(answer))
        unavailable.historicalStatusFallbackAllowed = false
        assertEquals(OutputOrigin.APPLICATION_REPORT, checked(answer).lineage.origin)
    }

    @Test fun titleOnlyResultsCannotSupportSurvivalButSourcePassagesAndOtherTasksStillStream() = runBlocking {
        val source = provider(ProviderEvent.Completed)
        fun record(kind: String) = SearchEvidenceSource.capture("S1", "https://example.org/story", "text", "text", kind, false, "record")
        val search = AppSearchContext().apply {
            sourceCount = 1
            preparedSources = listOf(record("DISCOVERY_ONLY"))
        }
        assertEquals(OutputOrigin.APPLICATION_REPORT, checked("He is alive.", search).lineage.origin)
        search.preparedSources = listOf(record("PAGE_EXCERPT"))
        assertSame(source, SearchTaskRecovery.protectStatus(source, task, search, true))
        assertSame(source, SearchTaskRecovery.protectStatus(source, task, unavailable, false))
        assertSame(source, SearchTaskRecovery.protectStatus(source, "Write a poem", unavailable, true))
    }

    @Test fun toolRoundsFailuresAndEmptyCompletionsDoNotGenerateAStatusReport() = runBlocking {
        for (event in listOf(ProviderEvent.Failed("Unavailable"), ProviderEvent.ToolCall("call", "search", buildJsonObject {}))) {
            val source = provider(ProviderEvent.TextDelta("He is alive.", owner), event, ProviderEvent.Completed)
            val session = SearchTaskRecovery.protectStatus(source, task, unavailable, true)
            assertEquals(listOf(event, ProviderEvent.Completed), session.streamRound(emptyList(), emptyList()).toList())
        }
        val empty = SearchTaskRecovery.protectStatus(provider(ProviderEvent.Completed), task, unavailable, true)
        assertEquals(listOf(ProviderEvent.Completed), empty.streamRound(emptyList(), emptyList()).toList())
    }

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
