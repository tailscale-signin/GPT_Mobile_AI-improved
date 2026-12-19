package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AgentRunnerTerminalPublicationTest {
    @Test fun explicitUserStopCannotBeOverriddenByReadyReceiptCompletionWhileBudgetStopCan() = runBlocking {
        for (userStop in listOf(true, false)) {
            var resultObserved = false
            var nativeCompletions = 0
            var rounds = 0
            val code = if (userStop) "GITHUB_USER_STOP" else "TOOL_BUDGET_EXHAUSTED"
            val stop = ProviderEvent.Failed("Stopped with retained evidence.", errorCode = code, taskOutcome = "BLOCKED")
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition("read_fixture", "Bounded fixture read", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    resultObserved = true
                    return AgentToolResult(callId, ToolResultContent.Text("Stopped before more work"), true, errorCode = code, dispatched = false, toolCallBudgetExhausted = !userStop)
                }
            }
            val session = object : AgentProviderSession {
                override suspend fun completeFromReceipts(exchanges: List<AgentToolExchange>): Flow<ProviderEvent>? = if (resultObserved) {
                    flow {
                        nativeCompletions++
                        emit(applicationReport(ANSWER))
                        emit(ProviderEvent.Completed)
                    }
                } else {
                    null
                }

                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (++rounds == 1) {
                        emit(ProviderEvent.ToolCall("stopped-read", tool.definition.name, JsonObject(emptyMap())))
                        emit(ProviderEvent.Completed)
                    } else {
                        emit(stop)
                    }
                }

                override fun retainedFailureResponse(failure: ProviderEvent.Failed) = flow { emit(failure) }
            }
            val checkpoint = ToolBatchCheckpoint(null, "stop-$userStop")
            val events = AgentRunner(AgentRunLimits(githubTask = true), checkpoint = checkpoint).run(session, listOf(tool)).toList().providerEvents()
            assertEquals(if (userStop) 0 else 1, nativeCompletions)
            if (userStop) {
                assertEquals(stop, events.last())
                assertFalse(events.any { it == ProviderEvent.Completed })
                assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text == ANSWER })
                assertEquals(1, checkpoint.pending().size)
            } else {
                assertEquals(ProviderEvent.Completed, events.last())
                assertEquals(listOf(ANSWER), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                assertEquals(0, checkpoint.pending().size)
            }
        }
    }

    @Test fun closedContinuationPreservesThePublishedAnswerAndOriginalFailureWithoutFallback() = runBlocking {
        assertAlreadyPublished(closedContinuation())
    }

    @Test fun freshBatchUserStopBeforeAnotherResultCannotPublishReadyReceipts() = runBlocking {
        var nativeCompletions = 0
        var rounds = 0
        var stopped = false
        val stop = ProviderEvent.Failed("User stopped this run.", errorCode = "GITHUB_USER_STOP", taskOutcome = "BLOCKED")
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("read_fixture", "Bounded fixture read", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val userStop = callId == "first-stop"
                stopped = stopped || userStop
                return AgentToolResult(callId, ToolResultContent.Text("Retained read result"), userStop, errorCode = "GITHUB_USER_STOP".takeIf { userStop }, dispatched = !userStop)
            }
        }
        val session = object : AgentProviderSession {
            override suspend fun completeFromReceipts(exchanges: List<AgentToolExchange>): Flow<ProviderEvent>? = if (stopped) {
                flow {
                    nativeCompletions++
                    emit(ProviderEvent.Completed)
                }
            } else {
                null
            }

            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (++rounds == 1) {
                    emit(ProviderEvent.ToolCall("first-stop", tool.definition.name, JsonObject(emptyMap())))
                    emit(ProviderEvent.ToolCall("later-read", tool.definition.name, JsonObject(emptyMap())))
                    emit(ProviderEvent.Completed)
                } else {
                    emit(stop)
                }
            }

            override fun retainedFailureResponse(failure: ProviderEvent.Failed) = flow { emit(failure) }
        }
        val checkpoint = ToolBatchCheckpoint(null, "fresh-batch-stop")
        val events = AgentRunner(AgentRunLimits(githubTask = true), checkpoint = checkpoint).run(session, listOf(tool)).toList().providerEvents()
        assertEquals(0, nativeCompletions)
        assertEquals(stop, events.last())
        assertFalse(events.any { it == ProviderEvent.Completed })
        assertEquals(2, checkpoint.pending().size)
    }

    @Test fun reviewRefusalPreservesThePublishedAnswerAndOriginalFailureWithoutFallback() = runBlocking {
        assertAlreadyPublished(reviewRefusal())
    }

    @Test fun closedContinuationWithoutAnApplicationReportStillPublishesItsRetainedFallback() = runBlocking {
        for (previous in unpublishedControls()) assertFallback(closedContinuation(), previous)
    }

    @Test fun reviewRefusalWithoutAnApplicationReportStillPublishesItsRetainedFallback() = runBlocking {
        for (previous in unpublishedControls()) assertFallback(reviewRefusal(), previous)
    }

    @Test fun alreadyPublishedFailureDoesNotFinishTheSavedReceiptCheckpoint() = runBlocking {
        for (failure in listOf(closedContinuation(), reviewRefusal())) {
            val call = ProviderEvent.ToolCall("saved-read", "read_fixture", JsonObject(emptyMap()))
            val checkpoint = ToolBatchCheckpoint(null, "published-${failure.errorCode}")
            checkpoint.enqueue(listOf(call))
            checkpoint.complete(call, AgentToolResult(call.callId, ToolResultContent.Text("Retained source evidence"), false))
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition(call.name, "Saved read", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("The saved read must not be repeated")
            }
            val session = PublicationSession(failure, applicationReport(ANSWER), fallbackCompletes = true)

            val events = AgentRunner(AgentRunLimits(githubTask = true), checkpoint = checkpoint).run(session, listOf(tool)).toList()

            assertEquals(0, session.fallbackCalls)
            assertEquals(listOf(call), checkpoint.pending())
            assertEquals(emptySet<String>(), checkpoint.recoverySnapshot().consumedCallIds)
            assertEquals(listOf(failure), events.providerEvents().filterIsInstance<ProviderEvent.Failed>())
            assertFalse(events.providerEvents().any { it == ProviderEvent.Completed })
            assertFalse(events.any { it is AgentRunEvent.ToolStarted || it is AgentRunEvent.ToolFinished })
        }
    }

    private suspend fun assertAlreadyPublished(failure: ProviderEvent.Failed) {
        val session = PublicationSession(failure, applicationReport(ANSWER))
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(session, emptyList()).toList().providerEvents()

        assertEquals(1, session.rounds)
        assertEquals(0, session.fallbackCalls)
        assertEquals(listOf(ANSWER), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals(listOf(failure), events.filterIsInstance<ProviderEvent.Failed>())
        assertEquals(failure, events.last())
        assertFalse(events.any { it == ProviderEvent.Completed })
    }

    private suspend fun assertFallback(failure: ProviderEvent.Failed, previous: ProviderEvent.TextDelta?) {
        val session = PublicationSession(failure, previous)
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(session, emptyList()).toList().providerEvents()

        assertEquals(1, session.rounds)
        assertEquals(1, session.fallbackCalls)
        assertEquals(listOf(FALLBACK), events.filterIsInstance<ProviderEvent.TextDelta>().filter { it.lineage.origin == OutputOrigin.APPLICATION_REPORT }.map { it.text }.filter(String::isNotBlank))
        if (previous != null) assertEquals(previous, events.filterIsInstance<ProviderEvent.TextDelta>().first())
        assertEquals(listOf(failure), events.filterIsInstance<ProviderEvent.Failed>())
        assertEquals(failure, events.last())
    }

    private class PublicationSession(
        private val failure: ProviderEvent.Failed,
        private val previous: ProviderEvent.TextDelta?,
        private val fallbackCompletes: Boolean = false
    ) : AgentProviderSession {
        var rounds = 0
        var fallbackCalls = 0

        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            rounds++
            previous?.let { emit(it) }
            emit(failure)
        }

        override fun retainedFailureResponse(failure: ProviderEvent.Failed) = flow {
            fallbackCalls++
            assertEquals(this@PublicationSession.failure, failure)
            emit(ProviderEvent.TextDelta(FALLBACK, OutputLineage(OutputOrigin.APPLICATION_REPORT)))
            emit(if (fallbackCompletes) ProviderEvent.Completed else failure)
        }
    }

    private fun applicationReport(text: String) = ProviderEvent.TextDelta(text, OutputLineage(OutputOrigin.APPLICATION_REPORT))

    private fun unpublishedControls() = listOf(null, applicationReport(" \n\t"), ProviderEvent.TextDelta("An unverified model draft does not replace the retained report."))

    private fun closedContinuation() = ProviderEvent.Failed(
        "The published observations leave requirements unfinished.",
        errorCode = "GITHUB_TASK_INCOMPLETE",
        transportComplete = true,
        taskOutcome = "PARTIAL",
        invocationId = "verification-invocation",
        failureDetails = buildJsonObject {
            put("failed_stage", "acceptance_verification")
            put("logical_continuation_allowed", false)
            put("request_replay_allowed", false)
        }
    )

    private fun reviewRefusal() = ProviderEvent.Failed(
        "The answer review could not finish.",
        errorCode = "GITHUB_REVIEW_CAPACITY",
        transportComplete = true,
        taskOutcome = "PARTIAL",
        invocationId = "review-invocation",
        failureDetails = buildJsonObject {
            put("review_stage", "answer_review")
            put("request_replay_allowed", false)
        }
    )

    private fun List<AgentRunEvent>.providerEvents() = filterIsInstance<AgentRunEvent.Provider>().map { it.event }

    private companion object {
        const val ANSWER = "The inspected source findings are already available in this answer."
        const val FALLBACK = "Retained findings are available; the task remains incomplete."
    }
}
