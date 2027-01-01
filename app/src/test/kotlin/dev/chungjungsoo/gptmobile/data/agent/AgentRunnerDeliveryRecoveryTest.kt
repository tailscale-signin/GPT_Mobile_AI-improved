package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerDeliveryRecoveryTest {
    private val primary = AgentRunLimits(
        maxRounds = 2,
        taskObjective = TaskObjectiveLineage.accepted("turn", "Explain the term.", "run"),
        taskObjectiveRequest = "Explain the term."
    )

    @Test fun ordinaryDeliveryThroughResearchAndQueueKeepsTheSingleAnswerReservation() = kotlinx.coroutines.test.runTest {
        val inbox = dev.chungjungsoo.gptmobile.data.queue.FollowUpInbox(
            backgroundScope,
            kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
            { false },
            { false }
        )
        var attempts = 0
        val provider = object : AgentProviderSession {
            override val supportsAnswerOnlySynthesis = true
            override val hasPreparedSearchEvidence = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                assertTrue(tools.isEmpty())
                when (++attempts) {
                    1 -> emit(ProviderEvent.TextDelta("<progress_update>Checking</progress_update>"))
                    2 -> {
                        assertTrue(currentCoroutineContext()[AnswerOnlySynthesisScope] != null)
                        emit(ProviderEvent.TextDelta("Supported answer"))
                    }
                    else -> error("Extra generation")
                }
                emit(ProviderEvent.Usage(finishReason = "stop", invocationId = "call-$attempts"))
                emit(ProviderEvent.Completed)
            }
        }
        val session = dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliverySession(
            provider,
            packet = { null },
            prepareInitial = { original, _ ->
                dev.chungjungsoo.gptmobile.data.queue.FollowUpAgentSession(original, inbox) { _, _, _ -> error("Unexpected redirect") }
            },
            create = { _, _ -> error("Unexpected report") }
        )
        assertFalse(session.supportsAnswerOnlySynthesis)
        val events = AgentRunner(primary, ToolBatchCheckpoint(null, "turn"), loopAllowanceOwner = "run").run(session, emptyList()).toList()
        assertEquals(2, attempts)
        assertTrue(events.contains(AgentRunEvent.Provider(ProviderEvent.TextDelta("Supported answer"))))
        assertEquals(1, events.count { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
    }

    @Test fun cleanProgressOnlyOrEmptyStopGetsOneBoundedDirectReply() = runBlocking {
        for (first in listOf("", "  ", "<progress_update>Checking.", "<progress_update>Checking.</progress_update>")) {
            var rounds = 0
            val checkpoint = ToolBatchCheckpoint(null, "turn")
            val session = object : AgentProviderSession {
                override val supportsAnswerOnlySynthesis = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertTrue(tools.isEmpty() && exchanges.isEmpty())
                    when (++rounds) {
                        1 -> first.chunked(3).forEach { emit(ProviderEvent.TextDelta(it)) }
                        2 -> {
                            assertTrue(currentCoroutineContext()[AnswerOnlySynthesisScope] != null)
                            assertFalse(checkpoint.tryReserveDirectReply("run"))
                            emit(ProviderEvent.TextDelta("Here is the definition."))
                        }
                        else -> error("Repeated answer recovery")
                    }
                    emit(ProviderEvent.Usage(finishReason = "stop", invocationId = "attempt-$rounds"))
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(primary, checkpoint, loopAllowanceOwner = "run").run(session, emptyList()).toList()
            assertEquals(2, rounds)
            assertEquals(1, events.count { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
            assertTrue(events.contains(AgentRunEvent.Provider(ProviderEvent.TextDelta("Here is the definition."))))
            assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        }
    }

    @Test fun unsafeOrSpentStopsDoNotStartAnotherRequestAndReportTheDeliveryStage() = runBlocking {
        for (scenario in listOf("refusal", "length", "content_filter", "no_reason", "spent", "unsupported", "unbound", "round_limit", "research", "translation", "unresolved")) {
            val checkpoint = ToolBatchCheckpoint(null, "turn")
            if (scenario == "spent") assertTrue(checkpoint.tryReserveDirectReply("run"))
            val limits = when (scenario) {
                "unbound" -> primary.copy(taskObjective = null)
                "round_limit" -> primary.copy(maxRounds = 1)
                "research" -> primary.copy(researchAcquisition = true)
                else -> primary
            }
            var rounds = 0
            val session = object : AgentProviderSession {
                override val supportsAnswerOnlySynthesis = scenario != "unsupported"
                override val isSourceTranslation = scenario == "translation"
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    if (scenario == "unresolved") checkpoint.enqueue(listOf(ProviderEvent.ToolCall("pending", "write", JsonObject(emptyMap()))))
                    val reason = when (scenario) {
                        "refusal", "length", "content_filter" -> scenario
                        "no_reason" -> null
                        else -> "stop"
                    }
                    emit(ProviderEvent.Usage(finishReason = reason, invocationId = "observed", inputTokens = 20))
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(limits, checkpoint, loopAllowanceOwner = "run").run(session, emptyList()).toList()
            assertEquals(scenario, 1, rounds)
            val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(scenario, "observed", failure.invocationId)
            assertEquals(JsonPrimitive("delivery"), failure.failureDetails?.get("failed_stage"))
            assertEquals(JsonPrimitive("NO_VISIBLE_ANSWER"), failure.failureDetails?.get("reason_code"))
        }
    }

    @Test fun transientFailureCannotLetAnOpenProgressTagSwallowTheRecoveryAnswer() = runBlocking {
        var rounds = 0
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (++rounds == 1) {
                    emit(ProviderEvent.TextDelta("<progress_update>Checking."))
                    emit(ProviderEvent.Failed("connection reset"))
                } else {
                    emit(ProviderEvent.TextDelta("Recovered."))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val events = AgentRunner().run(session, emptyList()).toList()
        val parser = PublicProgressParser()
        val visible = StringBuilder()
        for (event in events) {
            if (event == AgentRunEvent.RoundOutputBoundary) parser.reset()
            val delta = (event as? AgentRunEvent.Provider)?.event as? ProviderEvent.TextDelta ?: continue
            parser.accept(delta.text).forEach { (progress, text) -> if (!progress) visible.append(text) }
        }
        assertEquals(2, rounds)
        assertEquals("Recovered.", visible.toString())
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test fun silentStreamEndPreservesPartialTextAndNeverDispatchesAnUnfinishedToolBatch() = runBlocking {
        for (partial in listOf(false, true)) {
            var calls = 0
            var requests = 0
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition("write", "Write", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    calls++
                    error("An incomplete call must not execute")
                }
            }
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    requests++
                    if (partial) emit(ProviderEvent.TextDelta("Retain this."))
                    emit(ProviderEvent.ToolCall("pending", "write", JsonObject(emptyMap())))
                }
            }
            val events = AgentRunner(primary).run(session, listOf(tool)).toList()
            val provider = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(1, requests)
            assertEquals(0, calls)
            assertEquals(partial, provider.any { it == ProviderEvent.TextDelta("Retain this.") })
            assertFalse(provider.any { it == ProviderEvent.Completed })
            assertEquals("INCOMPLETE_PROVIDER_STREAM", provider.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        }
    }
}
