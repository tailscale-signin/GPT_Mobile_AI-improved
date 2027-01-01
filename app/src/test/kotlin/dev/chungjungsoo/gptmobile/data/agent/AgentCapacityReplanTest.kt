package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails
import dev.chungjungsoo.gptmobile.data.network.providerTransportFailureDetails
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCapacityReplanTest {
    @Test fun preloadedSearchRequiresNoToolReplayToResumeAnUnsentAnswer() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val owner = "preloaded-${effort.name}"
            val checkpoint = ToolBatchCheckpoint(null, owner)
            var rounds = 0
            val session = object : AgentProviderSession {
                override val supportsAnswerOnlySynthesis = true
                override val hasPreparedSearchEvidence = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertTrue(tools.isEmpty() && exchanges.isEmpty())
                    when (++rounds) {
                        1 -> emit(ProviderEvent.Failed("Network unavailable", errorCode = "NETWORK_DISCONNECTED", failureDetails = SettledReadRecoveryTest.receipt))
                        2 -> {
                            assertTrue(kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null)
                            emit(ProviderEvent.TextDelta("Toronto is 8 °C."))
                            emit(ProviderEvent.Completed)
                        }
                        else -> error("The preloaded answer must not restart")
                    }
                }
            }
            val events = kotlinx.coroutines.withContext(AcceptedIntelligenceEffortScope(effort)) {
                AgentRunner(limits, checkpoint, loopAllowanceOwner = owner).run(session, emptyList()).toList()
            }
            assertEquals(2, rounds)
            assertEquals(ProviderEvent.Completed, events.providerEvents().last())
        }
    }

    @Test fun preloadedResponsesCompletionRepairsEmptyOutputOnlyOnceAcrossRestarts() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val owner = "empty-preloaded-${effort.name}"
            val checkpoint = ToolBatchCheckpoint(null, owner)
            var repairs = 0
            val session = object : AgentProviderSession {
                override val supportsAnswerOnlySynthesis = true
                override val hasPreparedSearchEvidence = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertTrue(tools.isEmpty() && exchanges.isEmpty())
                    if (kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null) {
                        repairs++
                        emit(ProviderEvent.TextDelta("Toronto is 8 °C."))
                    }
                    emit(ProviderEvent.Usage(finishReason = "response.completed"))
                    emit(ProviderEvent.Completed)
                }
            }
            repeat(2) { index ->
                val events = kotlinx.coroutines.withContext(AcceptedIntelligenceEffortScope(effort)) {
                    AgentRunner(limits, checkpoint, loopAllowanceOwner = owner).run(session, emptyList()).toList()
                }
                assertEquals(1, repairs)
                assertEquals(index == 0, events.providerEvents().last() == ProviderEvent.Completed)
            }
        }
    }

    @Test fun everyEffortResumesOneUnsentAnswerWithoutRepeatingTheRead() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (scenario in listOf("success", "offline", "secondFailure", "unknownAcceptance", "alreadySpent")) {
                val owner = "ordinary-${effort.name}-$scenario"
                val checkpoint = ToolBatchCheckpoint(null, owner)
                var calls = 0
                var rounds = 0
                var waits = 0
                val source = object : AgentTool {
                    override val definition = AgentToolDefinition("lookup", "Read a source", buildJsonObject {}, setOf(AgentToolCapability.WEB_SEARCH))
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        calls++
                        return AgentToolResult(callId, ToolResultContent.Text("Toronto is 8 °C."), false)
                    }
                }
                val details = SettledReadRecoveryTest.receipt
                val interrupted = ProviderEvent.Failed(
                    "Connection unavailable",
                    errorCode = "NETWORK_DISCONNECTED",
                    failureDetails = if (scenario == "unknownAcceptance") JsonObject(details + ("remote_acceptance" to JsonPrimitive("UNKNOWN"))) else details
                )
                val provider = object : AgentProviderSession {
                    override val supportsAnswerOnlySynthesis = true
                    override suspend fun awaitRecoveryReady(maxWaitMillis: Long): Boolean {
                        assertTrue(maxWaitMillis in 1..5000L)
                        waits++
                        return scenario != "offline"
                    }
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        when (++rounds) {
                            1 -> {
                                emit(ProviderEvent.ToolCall("temperature", "lookup", buildJsonObject {}))
                                emit(ProviderEvent.Completed)
                            }
                            2 -> {
                                if (scenario == "alreadySpent") assertTrue(checkpoint.tryReserveAnswerSynthesis(owner))
                                emit(interrupted)
                            }
                            3 -> {
                                assertTrue(tools.isEmpty())
                                assertTrue(kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null)
                                assertEquals("Toronto is 8 °C.", (exchanges.single().results.single().content as ToolResultContent.Text).text)
                                if (scenario == "secondFailure") {
                                    emit(interrupted)
                                } else {
                                    emit(ProviderEvent.TextDelta("Toronto is 8 °C."))
                                    emit(ProviderEvent.Completed)
                                }
                            }
                            else -> error("Unbounded recovery")
                        }
                    }
                }
                val events = kotlinx.coroutines.withContext(AcceptedIntelligenceEffortScope(effort)) {
                    AgentRunner(limits, checkpoint, loopAllowanceOwner = owner).run(provider, listOf(source)).toList()
                }
                assertEquals(owner, 1, calls)
                assertEquals(owner, if (scenario in setOf("unknownAcceptance", "alreadySpent")) 0 else 1, waits)
                assertEquals(owner, if (scenario in setOf("success", "secondFailure")) 3 else 2, rounds)
                assertEquals(owner, scenario == "success", events.providerEvents().last() == ProviderEvent.Completed)
            }
        }
    }

    @Test
    fun unsentCapacityCanReplanSettledEvidenceWithoutChangingItsCallOrRepeatingWork() = runBlocking {
        for (code in listOf("CONTEXT_CAPACITY_EXCEEDED", "INPUT_CAPACITY_EXCEEDED")) {
            val checkpoint = checkpoint(unknown = false)
            val requests = mutableListOf<List<AgentToolExchange>>()
            val provider = session { exchanges ->
                requests += exchanges
                if (requests.size == 1) listOf(capacityFailure(code)) else listOf(ProviderEvent.TextDelta("Retained evidence reviewed."), ProviderEvent.Completed)
            }
            val events = AgentRunner(limits, checkpoint).run(provider, listOf(originalTool())).toList()
            assertEquals(events.toString(), 2, requests.size)
            assertTrue(ToolExchangeCompactor.estimateTokens(requests.last()) < ToolExchangeCompactor.estimateTokens(requests.first()))
            requests.forEach { assertEquals(listOf(original), it.flatMap { exchange -> exchange.calls }) }
            assertFalse(events.any { it is AgentRunEvent.ToolStarted })
            assertTrue(events.providerEvents().any { it is ProviderEvent.Completed })
            assertFalse(events.providerEvents().any { it is ProviderEvent.Failed })
            assertEquals(body, (checkpoint.recoverySnapshot().completedExchanges.single().results.single().content as ToolResultContent.Text).text)
        }
    }

    @Test
    fun twoConsecutiveUnsentRejectionsCanOnlyShrinkTheSettledReplayOnce() = runBlocking {
        val checkpoint = checkpoint(unknown = false)
        val sizes = mutableListOf<Int>()
        val provider = session { exchanges ->
            sizes += ToolExchangeCompactor.estimateTokens(exchanges)
            listOf(capacityFailure())
        }
        val events = AgentRunner(limits, checkpoint).run(provider, listOf(originalTool())).toList()
        assertEquals(events.toString(), 2, sizes.size)
        assertTrue(sizes.last() < sizes.first())
        assertFalse(events.any { it is AgentRunEvent.ToolStarted })
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", events.providerEvents().filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertEquals(body, (checkpoint.recoverySnapshot().completedExchanges.single().results.single().content as ToolResultContent.Text).text)
    }

    @Test
    fun narrowerUnsentReceiptCanReplanAgainWithoutReplayingTheSettledOperation() = runBlocking {
        val checkpoint = checkpoint(unknown = false)
        val sizes = mutableListOf<Int>()
        val provider = session { exchanges ->
            sizes += ToolExchangeCompactor.estimateTokens(exchanges)
            when (sizes.size) {
                1 -> listOf(capacityFailure())
                2 -> listOf(capacityFailure(promptTokens = 980))
                else -> listOf(ProviderEvent.TextDelta("Retained evidence reviewed."), ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(limits, checkpoint).run(provider, listOf(originalTool())).toList()
        assertEquals(events.toString(), 3, sizes.size)
        assertTrue(sizes.zipWithNext().all { (before, after) -> after < before })
        assertTrue(events.providerEvents().any { it is ProviderEvent.Completed })
        assertFalse(events.any { it is AgentRunEvent.ToolStarted })
        assertEquals(body, (checkpoint.recoverySnapshot().completedExchanges.single().results.single().content as ToolResultContent.Text).text)
    }

    @Test
    fun serializedSearchOverageReservesOneAnswerOnTheSameSettledSourceAndNeverReplaysATool() = runBlocking {
        // Incident #4041: 6,146 prompt + 2,570 safety/reserve + 768 output
        // exceeded 8,273. Even removing all 1,110 tool tokens would not fit.
        val error = RequestCapacityException("CONTEXT_CAPACITY_EXCEEDED", "Local admission", 6146, 2570, 768, 8273, TokenMeasurementKind.UTF8_ESTIMATE)
        val rejection = requireNotNull(providerExceptionDetails(error, partialOutput = false))
        val details = providerTransportFailureDetails(rejection.failureDetails, error, null, false, false, false, false, false, false)
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertFalse(details.containsKey("logical_continuation_allowed"))
        for (scenario in listOf("settled", "lastRound", "unsupported", "prohibited", "nonSearch", "secondRejection", "alreadySpent", "lastRoundSpent")) {
            val checkpoint = ToolBatchCheckpoint(null, "capacity-$scenario")
            val catalogs = mutableListOf<List<String>>()
            var executions = 0
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition("lookup", "Read a source", buildJsonObject {}, if (scenario == "nonSearch") emptySet() else setOf(AgentToolCapability.WEB_SEARCH))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    executions++
                    return AgentToolResult(callId, ToolResultContent.Text("Saved source observation."), isError = false)
                }
            }
            val failed = ProviderEvent.Failed(
                rejection.message,
                errorCode = rejection.code,
                failureDetails = if (scenario == "prohibited") JsonObject(details + ("logical_continuation_allowed" to JsonPrimitive(false))) else details
            )
            val provider = object : AgentProviderSession {
                override val supportsAnswerOnlySynthesis = scenario != "unsupported"
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    catalogs += tools.map { it.name }
                    when (catalogs.size) {
                        1 -> {
                            emit(ProviderEvent.ToolCall("source", "lookup", buildJsonObject {}))
                            emit(ProviderEvent.Completed)
                        }
                        2 -> {
                            if (scenario == "alreadySpent" || scenario == "lastRoundSpent") assertTrue(checkpoint.tryReserveAnswerSynthesis("accepted"))
                            emit(failed)
                        }
                        3 -> {
                            assertTrue(tools.isEmpty())
                            assertTrue(kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null)
                            assertFalse(checkpoint.tryReserveAnswerSynthesis("accepted"))
                            assertEquals("Saved source observation.", (exchanges.single().results.single().content as ToolResultContent.Text).text)
                            if (scenario == "secondRejection") {
                                emit(failed)
                            } else {
                                emit(ProviderEvent.TextDelta("Answer using the retained source."))
                                emit(ProviderEvent.Completed)
                            }
                        }
                        else -> error("No retry of the final request")
                    }
                }
            }
            val budget = if (scenario.startsWith("lastRound")) limits.copy(maxRounds = 2) else limits
            val events = AgentRunner(budget, checkpoint, loopAllowanceOwner = "accepted").run(provider, listOf(tool)).toList()
            assertEquals(scenario, 1, executions)
            assertEquals(scenario, if (scenario in setOf("settled", "lastRound", "secondRejection")) 3 else 2, catalogs.size)
            val completed = scenario == "settled" || scenario == "lastRound"
            assertEquals(scenario, completed, events.providerEvents().last() == ProviderEvent.Completed)
            if (!completed) assertEquals(scenario, rejection.code, events.providerEvents().filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        }
    }

    @Test
    fun restoredUncertainWriteStopsAtReconciliationBeforeCapacityReplanning() = runBlocking {
        val checkpoint = checkpoint(unknown = true)
        var requests = 0
        val provider = session {
            requests++
            if (requests == 1) listOf(capacityFailure()) else listOf(ProviderEvent.TextDelta("Unexpected continuation"), ProviderEvent.Completed)
        }
        val events = AgentRunner(limits, checkpoint).run(provider, listOf(originalTool())).toList()
        assertEquals(1, requests)
        assertReconciliation(events)
        assertEquals(1, checkpoint.recoverySnapshot().unknownCount)
        assertFalse(events.any { it is AgentRunEvent.ToolStarted })
    }

    @Test
    fun currentUncertainWriteCannotBeClearedByTheNextUnsentCapacityAttempt() = runBlocking {
        var executions = 0
        var requests = 0
        val writer = object : AgentTool {
            override val definition = AgentToolDefinition(original.name, "Owned write", operationSchema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text(body), true, errorCode = "TOOL_OUTCOME_UNKNOWN")
            }
        }
        val provider = session {
            when (++requests) {
                1 -> listOf(original, ProviderEvent.Completed)
                2 -> listOf(capacityFailure())
                else -> listOf(ProviderEvent.TextDelta("Unexpected continuation"), ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(limits).run(provider, listOf(writer)).toList()
        assertEquals(2, requests)
        assertEquals(1, executions)
        assertReconciliation(events)
        assertEquals(1, events.filterIsInstance<AgentRunEvent.ToolStarted>().size)
    }

    @Test
    fun explicitContinuationProhibitionOutranksAnOtherwiseReplannableCapacityReceipt() = runBlocking {
        var requests = 0
        val provider = session {
            requests++
            if (requests == 1) listOf(capacityFailure(continuationAllowed = false)) else listOf(ProviderEvent.TextDelta("Unexpected continuation"), ProviderEvent.Completed)
        }
        val events = AgentRunner(limits, checkpoint(unknown = false)).run(provider, listOf(originalTool())).toList()
        assertEquals(1, requests)
        val terminal = events.providerEvents().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(terminal.toString(), "CONTEXT_CAPACITY_EXCEEDED", terminal.errorCode)
        assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("logical_continuation_allowed"))
        assertFalse(events.providerEvents().any { it is ProviderEvent.Completed })
        assertFalse(events.any { it is AgentRunEvent.ToolStarted })
    }

    @Test
    fun replannedReplayCeilingSurvivesFollowingToolBatchesAndSchemaPlanning() = runBlocking {
        val requests = mutableListOf<List<AgentToolExchange>>()
        val schemas = mutableListOf<List<AgentToolDefinition>>()
        val next = ProviderEvent.ToolCall("after-replan", original.name, buildJsonObject { put("operation_id", "next") })
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(original.name, "Owned write", operationSchema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                assertEquals(next.arguments, arguments)
                return AgentToolResult(callId, ToolResultContent.Text("New evidence after replanning. ".repeat(500)), false)
            }
        }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                schemas += tools.toList()
                requests += exchanges.toList()
                when (requests.size) {
                    1 -> emit(capacityFailure())
                    2 -> {
                        emit(next)
                        emit(ProviderEvent.Completed)
                    }
                    else -> {
                        emit(ProviderEvent.TextDelta("Both retained operations reviewed."))
                        emit(ProviderEvent.Completed)
                    }
                }
            }
        }
        val events = AgentRunner(limits.copy(contextTokens = 8000, initialContextTokens = 1000, finalResponseReserveTokens = 1000), checkpoint(unknown = false)).run(provider, listOf(tool)).toList()
        assertEquals(events.toString(), 3, requests.size)
        assertEquals(1, executions)
        assertEquals(listOf(next.callId), events.filterIsInstance<AgentRunEvent.ToolStarted>().map { it.call.callId })
        assertTrue("The later batch must plan schemas against the admitted smaller replay projection", schemas.last().any { it.name == original.name })
        assertFalse(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Context limit approaching") })
        val admitted = ToolExchangeCompactor.estimateTokens(requests.first()) - 98
        assertTrue(ToolExchangeCompactor.estimateTokens(requests.last()) <= admitted)
        assertTrue(events.providerEvents().any { it is ProviderEvent.Completed })
        assertFalse(events.providerEvents().any { it is ProviderEvent.Failed })
    }

    @Test
    fun smallerReplayCeilingStillRejectsIrreduciblePendingArgumentsWithoutChangingThem() = runBlocking {
        val next = ProviderEvent.ToolCall(
            "exact-large-call",
            original.name,
            buildJsonObject {
                put("operation_id", "next")
                put("exact_anchor", "x".repeat(9000))
            }
        )
        var requests = 0
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(original.name, "Owned write", operationSchema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                assertEquals(next.arguments, arguments)
                return AgentToolResult(callId, ToolResultContent.Text("Original argument receipt retained."), false)
            }
        }
        val provider = session {
            when (++requests) {
                1 -> listOf(capacityFailure())
                2 -> listOf(next, ProviderEvent.Completed)
                else -> error("An irreducible pending call must not reach another provider request")
            }
        }
        val events = AgentRunner(limits, checkpoint(unknown = false)).run(provider, listOf(tool)).toList()
        assertEquals(2, requests)
        assertEquals(1, executions)
        assertEquals(next.arguments, events.filterIsInstance<AgentRunEvent.ToolStarted>().single().call.arguments)
        val failure = events.providerEvents().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("REPLAY_EVIDENCE_REQUIRED", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertFalse(events.providerEvents().any { it is ProviderEvent.Completed })
    }

    @Test
    fun inclusiveExactContextFitKeepsToolSchemaForTheNextRound() = runBlocking {
        val result = AgentToolResult(original.callId, ToolResultContent.Text("Exact evidence ".repeat(40)), false)
        val replay = ToolExchangeCompactor.estimateTokens(listOf(AgentToolExchange(listOf(original), listOf(result))))
        val initial = 200
        val reserve = 128
        val prompt = initial.toLong() + replay
        val context = (prompt + RequestAdmission.estimateSafety(prompt) + reserve).toInt()
        val schemas = mutableListOf<List<AgentToolDefinition>>()
        val requests = mutableListOf<List<AgentToolExchange>>()
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(original.name, "Owned write", operationSchema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                assertEquals(original.arguments, arguments)
                return result
            }
        }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                schemas += tools.toList()
                requests += exchanges.toList()
                if (requests.size == 1) emit(original) else emit(ProviderEvent.TextDelta("Exact receipt reviewed."))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(limits.copy(contextTokens = context, initialContextTokens = initial, finalResponseReserveTokens = reserve)).run(provider, listOf(tool)).toList()
        assertEquals(events.toString(), 2, requests.size)
        assertEquals(1, executions)
        assertEquals(result.content, requests.last().single().results.single().content)
        assertTrue("An inclusive exact fit must retain its authorized schema", schemas.last().any { it.name == original.name })
        assertFalse(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Context limit approaching") })
        assertTrue(events.providerEvents().any { it is ProviderEvent.Completed })
        assertFalse(events.providerEvents().any { it is ProviderEvent.Failed })
    }

    private suspend fun checkpoint(unknown: Boolean): ToolBatchCheckpoint {
        val checkpoint = ToolBatchCheckpoint(null, "capacity-$unknown")
        checkpoint.enqueue(listOf(original))
        checkpoint.execute(original) {
            AgentToolResult(original.callId, ToolResultContent.Text(body), unknown, errorCode = "TOOL_OUTCOME_UNKNOWN".takeIf { unknown })
        }
        return checkpoint
    }

    private val operationSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("operation_id", buildJsonObject { put("type", "string") })
                put("exact_anchor", buildJsonObject { put("type", "string") })
            }
        )
        put("required", JsonArray(listOf(JsonPrimitive("operation_id"))))
        put("additionalProperties", false)
    }

    private fun originalTool() = object : AgentTool {
        override val definition = AgentToolDefinition(original.name, "Owned write", operationSchema)
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Retained work must never be repeated")
    }

    private fun capacityFailure(code: String = "CONTEXT_CAPACITY_EXCEEDED", continuationAllowed: Boolean? = null, promptTokens: Long = 1000): ProviderEvent.Failed {
        val ceiling = if (code == "INPUT_CAPACITY_EXCEEDED") 1222L else 1350L
        val detail = requireNotNull(providerExceptionDetails(RequestCapacityException(code, "Local serialized admission", promptTokens, 256, 128, ceiling, TokenMeasurementKind.UTF8_ESTIMATE), false, nowMillis = 1000, monotonicMillis = 1000))
        val details = requireNotNull(detail.failureDetails)
        assertEquals(JsonPrimitive("NOT_DISPATCHED"), details["attempt_dispatch_state"])
        return ProviderEvent.Failed(
            requireNotNull(detail.message),
            errorCode = detail.code,
            failureDetails = if (continuationAllowed == null) details else JsonObject(details + ("logical_continuation_allowed" to JsonPrimitive(continuationAllowed)))
        )
    }

    private fun session(events: (List<AgentToolExchange>) -> List<ProviderEvent>) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            events(exchanges).forEach { emit(it) }
        }
    }

    private fun assertReconciliation(events: List<AgentRunEvent>) {
        val failure = events.providerEvents().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
        assertEquals("PARTIAL", failure.taskOutcome)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
        assertFalse(events.providerEvents().any { it is ProviderEvent.Completed })
    }

    private fun List<AgentRunEvent>.providerEvents() = filterIsInstance<AgentRunEvent.Provider>().map { it.event }

    private val original = ProviderEvent.ToolCall("owned-write", "write_fixture", buildJsonObject { put("operation_id", "original") })
    private val body = "Retained exact operation evidence. ".repeat(200)
    private val limits = AgentRunLimits(maxRounds = 4, maxReplayTokens = 8000, maxReplayResultTokens = 8000)
}
