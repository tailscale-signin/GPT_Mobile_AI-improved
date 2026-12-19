package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerProgressFinalizationTest {
    @Test fun progressOnlyRoundFinalizesWithRetainedResultsAndNeverRepeatsTheTool() = runBlocking {
        var rounds = 0
        var executions = 0
        var clock = 1_000L
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val originalBudget = dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget(60_000, requests, requestLimit = 3, clock = { clock })
        val checkpoint = ToolBatchCheckpoint(null, "saved-task")
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("lookup", "Read a source", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("Retained source observation"), false)
            }
        }
        val session = object : AgentProviderSession {
            override val supportsAnswerOnlySynthesis = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                val budget = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget])
                budget.acquireRequest()
                when (rounds++) {
                    0 -> {
                        emit(ProviderEvent.ToolCall("source-read", "lookup", buildJsonObject {}))
                        clock += 10_000
                    }
                    1 -> {
                        assertEquals(1, exchanges.single().results.size)
                        "<progress_update>I inspected the saved source.".chunked(2).forEach { emit(ProviderEvent.TextDelta(it)) }
                        clock += 10_000
                    }
                    2 -> {
                        assertTrue(tools.isEmpty())
                        assertTrue(kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null)
                        assertTrue(budget.remainingMillis() in 1..40_000L)
                        assertEquals(3, requests.get())
                        assertTrue(runCatching { budget.acquireRequest() }.exceptionOrNull()?.message?.startsWith("DELEGATE_PHYSICAL_REQUEST_LIMIT") == true)
                        assertFalse(checkpoint.tryReserveAnswerSynthesis("accepted-run"))
                        assertEquals("Retained source observation", (exchanges.single().results.single().content as ToolResultContent.Text).text)
                        emit(ProviderEvent.TextDelta("Here is the verified answer."))
                    }
                    else -> error("Finalization must remain bounded")
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = withContext(originalBudget) {
            AgentRunner(checkpoint = checkpoint, loopAllowanceOwner = "accepted-run").run(session, listOf(tool)).toList()
        }
        assertEquals(3, rounds)
        assertEquals(1, executions)
        assertEquals(3, requests.get())
        assertEquals(40_000L, originalBudget.remainingMillis())
        assertEquals(1, events.count { it == AgentRunEvent.RoundOutputBoundary })
        assertEquals(1, events.count { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
        assertTrue(events.indexOf(AgentRunEvent.RoundOutputBoundary) < events.indexOf(AgentRunEvent.Provider(ProviderEvent.TextDelta("Here is the verified answer."))))
        assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
    }
}
