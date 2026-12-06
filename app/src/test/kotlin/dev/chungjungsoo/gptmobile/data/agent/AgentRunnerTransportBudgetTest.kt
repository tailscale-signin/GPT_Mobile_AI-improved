package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerTransportBudgetTest {
    @Test fun resumedRunUsesTheJournalHighWaterAndChargesBeforeDispatch() = runBlocking {
        val checkpoint = ToolBatchCheckpoint(null, "task")
        checkpoint.recordLoopRound("accepted-run", 3)
        val session = CountingSession(checkpoint, "accepted-run", restored = 0)
        val events = AgentRunner(limits(4), checkpoint = checkpoint, diagnosticRunId = null, loopAllowanceOwner = "accepted-run").run(session, listOf(reader)).toList()
        assertEquals(2, session.requests)
        assertEquals(listOf(true, false), session.advertisedTools)
        assertEquals(listOf(3, 4, 5), session.observedRounds)
        assertEquals(1, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertEquals(5, checkpoint.loopRounds("accepted-run"))
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test fun alreadyChargedReservedSynthesisCannotBeRequestedAgain() = runBlocking {
        val checkpoint = ToolBatchCheckpoint(null, "task")
        checkpoint.recordLoopRound("accepted-run", 3)
        val session = CountingSession(checkpoint, "accepted-run", restored = 1)
        val events = AgentRunner(limits(2), checkpoint = checkpoint, diagnosticRunId = null, loopAllowanceOwner = "accepted-run").run(session, listOf(reader)).toList()
        assertEquals(0, session.requests)
        assertEquals(listOf(3), session.observedRounds)
        assertTrue(events.filterIsInstance<AgentRunEvent.ToolFinished>().isEmpty())
        assertEquals(3, checkpoint.loopRounds("accepted-run"))
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().any { (it.event as? ProviderEvent.Failed)?.errorCode == "FINAL_RESPONSE_REQUIRED" })
    }

    @Test fun newExplicitRunStartsItsOwnAllowanceWithoutInheritingAnotherRunCount() = runBlocking {
        val checkpoint = ToolBatchCheckpoint(null, "task")
        checkpoint.recordLoopRound("prior-run", 9)
        val session = CountingSession(checkpoint, "new-explicit-run", restored = 0)
        val events = AgentRunner(limits(2), checkpoint = checkpoint, diagnosticRunId = "diagnostic-only", loopAllowanceOwner = "new-explicit-run").run(session, listOf(reader)).toList()
        assertEquals(3, session.requests)
        assertEquals(listOf(true, true, false), session.advertisedTools)
        assertEquals(listOf(1, 2, 3), session.observedRounds)
        assertEquals(2, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertEquals(3, checkpoint.loopRounds("new-explicit-run"))
        assertEquals(0, checkpoint.loopRounds("prior-run"))
    }

    private fun limits(rounds: Int) = AgentRunLimits(githubTask = true, githubTaskRequest = "Read source.kt", maxRounds = rounds, maxToolCalls = 10)

    private val reader = object : AgentTool {
        override val definition = AgentToolDefinition("github_read", "Read source", buildJsonObject { put("type", "object") })
        override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("Confirmed source for $callId"), false)
    }

    private class CountingSession(private val checkpoint: ToolBatchCheckpoint, private val owner: String, private val restored: Int) : AgentProviderSession {
        var requests = 0
        val advertisedTools = mutableListOf<Boolean>()
        val observedRounds = mutableListOf<Int>()
        override fun restoredLoopRounds(): Int = restored
        override fun observeLoopRound(rounds: Int) {
            observedRounds += rounds
        }
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            assertEquals(observedRounds.last(), checkpoint.loopRounds(owner))
            requests++
            advertisedTools += tools.isNotEmpty()
            if (tools.isNotEmpty()) {
                emit(ProviderEvent.ToolCall("read-$requests", "github_read", buildJsonObject { put("path", "source-$requests.kt") }))
            } else {
                emit(ProviderEvent.TextDelta("Completed the available source reads from retained receipts."))
            }
            emit(ProviderEvent.Completed)
        }
    }
}
