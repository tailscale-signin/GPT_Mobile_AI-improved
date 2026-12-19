package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExplanationGenerationTest {
    private fun session(events: Flow<ProviderEvent>) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
            assertTrue(tools.isEmpty() && exchanges.isEmpty())
            return events
        }
    }
    private fun text(value: String, invocation: String = "selected") = ProviderEvent.TextDelta(value, OutputLineage(OutputOrigin.MODEL_TEXT, invocation))

    @Test fun completionDrainsSelectedProducerSoItsLedgerCanCommitInsteadOfCancel() = runBlocking {
        var ledgerFinished = false
        var ledgerCancelled = false
        val selected = session(
            flow {
                try {
                    emit(text("bounded analysis"))
                    emit(ProviderEvent.Completed)
                    // The old transformWhile(!completed) cancelled at Completed and skipped this.
                    ledgerFinished = true
                } catch (cancelled: CancellationException) {
                    ledgerCancelled = true
                    throw cancelled
                }
            }
        )
        val result = GitHubExplanationGeneration.collect(selected, 128)
        assertTrue(result.completed && ledgerFinished)
        assertFalse(ledgerCancelled)
        assertEquals("selected", result.lineage.invocationId)
        assertEquals("bounded analysis", result.raw)
    }

    @Test fun toolOwnerAndToolEventsCannotEscapeTheNoToolsBoundary() = runBlocking {
        val native = object : AgentProviderSession {
            override val handlesToolsInternally = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Must not open a native-tool stream")
        }
        assertEquals("MODEL_OWNS_TOOLS", GitHubExplanationGeneration.collect(native, 128).failureCode)
        val tool = ProviderEvent.ToolCall("c", "unexpected", JsonObject(emptyMap()))
        assertFalse(GitHubExplanationGeneration.collect(session(flowOf(tool, ProviderEvent.Completed)), 128).completed)
    }

    @Test fun missingOutputWrongOriginCrossInvocationAndUtf8OverflowRemainIncomplete() = runBlocking {
        for (events in listOf(
            flowOf(text("partial")),
            flowOf(ProviderEvent.TextDelta("app report", OutputLineage(OutputOrigin.APPLICATION_REPORT)), ProviderEvent.Completed),
            flowOf(text("a"), text("b", "other"), ProviderEvent.Completed),
            flowOf(text("ééé"), ProviderEvent.Completed),
            flowOf(text("ok"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
        )) {
            assertFalse(GitHubExplanationGeneration.collect(session(events), 5).completed)
        }
    }

    @Test fun failedSelectedStagePreservesItsIdentityAndDoesNotOpenAnyAlternative() = runBlocking {
        val failure = ProviderEvent.Failed("Unavailable", errorCode = "GATEWAY_CAPABILITY_UNAVAILABLE", invocationId = "selected")
        val result = GitHubExplanationGeneration.collect(session(flowOf(failure)), 128)
        assertFalse(result.completed)
        assertEquals("selected", result.lineage.invocationId)
        assertEquals("GATEWAY_CAPABILITY_UNAVAILABLE", result.failureCode)
    }
}
