package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerIntelligenceControlTest {
    private val owner = IntelligenceRunIdentity("controlled-run", 7, 11, 12, "profile", 4)
    private fun controller(validate: suspend () -> Boolean = { true }) = IntelligenceRunControlScope(owner, IntelligenceEffort.FAST, { _, _ -> true }, validate)

    private fun session(supported: Boolean = true, observed: (Int) -> Unit = {}, body: suspend kotlinx.coroutines.flow.FlowCollector<ProviderEvent>.(List<AgentToolDefinition>, List<AgentToolExchange>) -> Unit) = object : AgentProviderSession {
        override val supportsIntelligenceRunControl = supported
        override fun observeLoopRound(rounds: Int) = observed(rounds)
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow { body(tools, exchanges) }
    }

    @Test fun deeperUsesTheSameRunnerRoundCounterAndExactRetainedAnswer() = runBlocking {
        val outcomes = mutableListOf<Pair<Int, IntelligenceRunOutcome>>()
        val control = IntelligenceRunControlScope(owner, IntelligenceEffort.FAST, { _, _ -> true }, { true }, resolve = { _, revision, outcome ->
            outcomes += revision to outcome
            true
        })
        var requests = 0
        val rounds = mutableListOf<Int>()
        val provider = session(observed = { rounds += it }) { tools, _ ->
            requests++
            assertTrue(tools.isEmpty())
            if (requests == 1) {
                assertNull(currentCoroutineContext()[IntelligenceRunRequestScope])
                assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
                emit(ProviderEvent.TextDelta("Original complete "))
                emit(ProviderEvent.TextDelta("answer and caveat."))
            } else {
                val request = requireNotNull(currentCoroutineContext()[IntelligenceRunRequestScope])
                assertEquals(IntelligenceRunAction.THINK_DEEPER, request.action)
                assertTrue(request.systemInstruction().contains("Original complete answer and caveat."))
                emit(ProviderEvent.TextDelta("Reviewed conclusion with the caveat preserved."))
            }
            emit(ProviderEvent.Completed)
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 2), diagnosticRunId = owner.runId).run(provider, emptyList()).toList() }
        assertEquals(listOf(1, 2), rounds)
        assertEquals(2, requests)
        assertEquals(listOf(1 to IntelligenceRunOutcome.REVIEW_COMPLETED), outcomes)
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
        assertNull(control.snapshot())
    }

    @Test fun exhaustedOriginalAllowanceDoesNotUseTheReservedSynthesisRoundForDeeper() = runBlocking {
        val control = controller()
        var requests = 0
        val provider = session { _, _ ->
            requests++
            assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
            emit(ProviderEvent.TextDelta("The original answer."))
            emit(ProviderEvent.Completed)
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 1), diagnosticRunId = owner.runId).run(provider, emptyList()).toList() }
        assertEquals(1, requests)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("No accepted round") })
    }

    @Test fun finishWaitsForActualToolRetirementAndReusesItsReceiptWithoutReplay() = runBlocking {
        val control = controller()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var executions = 0
        var requests = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("write", "approved fixture", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                entered.complete(Unit)
                release.await()
                return AgentToolResult(callId, ToolResultContent.Text("Settled original operation receipt"), false)
            }
        }
        val provider = session { tools, exchanges ->
            requests++
            if (requests == 1) {
                emit(ProviderEvent.ToolCall("original-call", "write", buildJsonObject {}))
            } else {
                assertTrue(tools.isEmpty())
                assertEquals(listOf("original-call"), exchanges.flatMap { it.calls }.map { it.callId })
                assertEquals(IntelligenceRunAction.FINISH_NOW, currentCoroutineContext()[IntelligenceRunRequestScope]?.action)
                emit(ProviderEvent.TextDelta("The original operation settled; further verification is still open."))
            }
            emit(ProviderEvent.Completed)
        }
        val result = async(control) { AgentRunner(AgentRunLimits(maxRounds = 3), diagnosticRunId = owner.runId).run(provider, listOf(tool)).toList() }
        entered.await()
        assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW))
        assertEquals(1, requests)
        assertFalse(result.isCompleted)
        release.complete(Unit)
        val events = result.await()
        assertEquals(1, executions)
        assertEquals(2, requests)
        val failed = (events.last() as AgentRunEvent.Provider).event as ProviderEvent.Failed
        assertEquals("PARTIAL", failed.taskOutcome)
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().none { it.event is ProviderEvent.Completed })
    }

    @Test fun unsupportedProviderNeverOffersOrConsumesActiveControls() = runBlocking {
        val control = controller()
        val provider = session(supported = false) { _, _ ->
            assertNull(control.snapshot())
            emit(ProviderEvent.TextDelta("Ordinary answer."))
            emit(ProviderEvent.Completed)
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 1), diagnosticRunId = owner.runId).run(provider, emptyList()).toList() }
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }

    @Test fun providerToolRequestDuringDeeperCannotExecuteOrStartAnotherRepair() = runBlocking {
        val control = controller()
        var requests = 0
        var executions = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("write", "fixture", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("unexpected"), false)
            }
        }
        val provider = session { _, _ ->
            requests++
            if (requests == 1) {
                assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
                emit(ProviderEvent.TextDelta("An answer from the current conversation."))
            } else {
                emit(ProviderEvent.ToolCall("new-write", "write", buildJsonObject {}))
            }
            emit(ProviderEvent.Completed)
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 4), diagnosticRunId = owner.runId).run(provider, listOf(tool)).toList() }
        assertEquals(2, requests)
        assertEquals(0, executions)
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("additional review was not completed") })
    }

    @Test fun requiredSavedPageBlocksBothActiveFinalizationPathsWithoutStartingAnAutomaticRead() = runBlocking {
        val ordinary = "Preliminary answer with source reading still open."
        val scenarios = listOf(
            Triple(IntelligenceRunAction.FINISH_NOW, 4, ordinary),
            Triple(IntelligenceRunAction.THINK_DEEPER, 4, ordinary),
            Triple(IntelligenceRunAction.THINK_DEEPER, 2, ordinary),
            Triple(IntelligenceRunAction.THINK_DEEPER, 4, "Long preliminary answer. ".repeat(2000))
        )
        for ((action, roundLimit, candidate) in scenarios) {
            val control = controller()
            val checkpoint = io.mockk.spyk(ToolBatchCheckpoint(null, "active-control-${java.util.UUID.randomUUID()}"))
            val cursor = "11111111-1111-1111-1111-111111111111:0:4096"
            val call = ProviderEvent.ToolCall("source-page", "github_read__selected", buildJsonObject { put("view_cursor", cursor) })
            val recipe = buildJsonObject {
                put("tool", call.name)
                put("arguments", call.arguments)
            }
            val page = buildJsonObject {
                put("schema", "github.operation.v1")
                put("operation", "github_read")
                put("source_page", true)
                put("source_sha256", "c".repeat(64))
                put("recovery_call", recipe)
                put(
                    "items",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", "source.txt")
                                put("content", "unread original evidence ".repeat(3000))
                            }
                        )
                    )
                )
            }
            val result = AgentToolResult(
                call.callId,
                ToolResultContent.Json(page),
                false,
                dispatched = false,
                sharedResult = true,
                executionReceipt = buildJsonObject {
                    put("saved_view_body_sha256", dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(page.toString()))
                    put("saved_view_source_sha256", "c".repeat(64))
                    put("saved_view_cursor_issued", true)
                    put("saved_view_expired", false)
                    put("saved_view_owner_operation", "github_read")
                    put("saved_view_cursor_hash", dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000$cursor"))
                    put("saved_view_body_bytes", page.toString().encodeToByteArray().size)
                    put("saved_view_recovery_call", recipe)
                }
            )
            assertTrue(GitHubReplayRecovery.State().pendingSavedPageDeliveries(listOf(AgentToolExchange(listOf(call), listOf(result))), emptyMap()).isNotEmpty())
            var requests = 0
            var reads = 0
            var selections = 0
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition(
                    call.name,
                    "saved source",
                    buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject { put("view_cursor", buildJsonObject { put("type", "string") }) })
                    }
                )
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    reads++
                    assertEquals(call.callId, callId)
                    return result
                }
            }
            val provider = session { _, _ ->
                requests++
                if (requests == 1) {
                    assertTrue(control.request(requireNotNull(control.snapshot()), action))
                    emit(call)
                } else {
                    assertNull(currentCoroutineContext()[IntelligenceRunRequestScope])
                    emit(ProviderEvent.TextDelta(candidate))
                }
                emit(ProviderEvent.Completed)
            }
            val events = withContext(control) {
                AgentRunner(AgentRunLimits(maxRounds = roundLimit, maxReplayTokens = 1024), checkpoint = checkpoint, diagnosticRunId = owner.runId, prepareToolSelection = { selections++ }).run(provider, listOf(tool)).toList()
            }
            io.mockk.coVerify(exactly = 0) { checkpoint.finish() }
            assertEquals(1, reads)
            assertEquals(if (action == IntelligenceRunAction.FINISH_NOW) 1 else 2, requests)
            // The initial catalog is prepared once before the individual rounds.
            assertEquals(requests + 1, selections)
            assertEquals("PARTIAL", ((events.last() as AgentRunEvent.Provider).event as ProviderEvent.Failed).taskOutcome)
            assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().none { it.event is ProviderEvent.Completed })
        }
    }

    @Test fun finishCannotRetryOrFinalizeAnUnknownMutation() = runBlocking {
        val control = controller()
        var requests = 0
        var mutations = 0
        val unknown = object : AgentTool {
            override val definition = AgentToolDefinition("write", "approved mutation", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                mutations++
                return AgentToolResult(callId, ToolResultContent.Text("Response lost after dispatch"), true, errorCode = "TOOL_OUTCOME_UNKNOWN", dispatched = true, executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
            }
        }
        val provider = session { _, _ ->
            requests++
            assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.FINISH_NOW))
            emit(ProviderEvent.ToolCall("uncertain-write", "write", buildJsonObject {}))
            emit(ProviderEvent.Completed)
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 4), diagnosticRunId = owner.runId).run(provider, listOf(unknown)).toList() }
        assertEquals(1, requests)
        assertEquals(1, mutations)
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().none { it.event is ProviderEvent.Completed })
        assertTrue(events.filterIsInstance<AgentRunEvent.ToolFinished>().any { it.result.errorCode == "TOOL_OUTCOME_UNKNOWN" })
    }

    @Test fun aSecondPhysicalReviewAttemptIsRefusedBeforeTransport() = runBlocking {
        val control = controller()
        var rounds = 0
        var transport = 0
        val provider = session { _, _ ->
            rounds++
            if (rounds == 1) {
                control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
                emit(ProviderEvent.TextDelta("Validated original answer."))
                emit(ProviderEvent.Completed)
            } else {
                val budget = requireNotNull(currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget])
                budget.acquireRequest()
                transport++
                budget.acquireRequest()
                transport++
                error("The second attempt must not reach transport")
            }
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 2), diagnosticRunId = owner.runId).run(provider, emptyList()).toList() }
        assertEquals(2, rounds)
        assertEquals(1, transport)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("additional review was not completed") })
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }

    @Test fun pendingDeeperTimeoutCannotCertifyAnIncompleteOriginal() = runBlocking {
        val outcomes = mutableListOf<IntelligenceRunOutcome>()
        val control = IntelligenceRunControlScope(owner, IntelligenceEffort.FAST, { _, _ -> true }, { true }, resolve = { _, _, outcome ->
            outcomes += outcome
            true
        })
        var requests = 0
        val provider = session { _, _ ->
            requests++
            assertTrue(control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER))
            emit(ProviderEvent.TextDelta("An unfinished original answer."))
            kotlinx.coroutines.awaitCancellation()
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 2, runTimeoutMillis = 2000), diagnosticRunId = owner.runId).run(provider, emptyList()).toList() }
        assertEquals(1, requests)
        assertTrue(outcomes.isEmpty())
        assertNull(control.snapshot())
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().none { it.event is ProviderEvent.Completed })
        assertEquals("TIMEOUT", ((events.last() as AgentRunEvent.Provider).event as ProviderEvent.Failed).errorCode)
    }

    @Test fun optionalReviewTimeoutRetainsTheOriginalCompletionAndRecordsDeclinedRevision() = runBlocking {
        val outcomes = mutableListOf<IntelligenceRunOutcome>()
        val control = IntelligenceRunControlScope(owner, IntelligenceEffort.FAST, { _, _ -> true }, { true }, resolve = { _, _, outcome ->
            outcomes += outcome
            true
        })
        var rounds = 0
        val provider = session { _, _ ->
            rounds++
            if (rounds == 1) {
                control.request(requireNotNull(control.snapshot()), IntelligenceRunAction.THINK_DEEPER)
                emit(ProviderEvent.TextDelta("Validated original answer."))
                emit(ProviderEvent.Completed)
            } else {
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val events = withContext(control) { AgentRunner(AgentRunLimits(maxRounds = 2, runTimeoutMillis = 2000), diagnosticRunId = owner.runId).run(provider, emptyList()).toList() }
        assertEquals(2, rounds)
        assertEquals(listOf(IntelligenceRunOutcome.REVIEW_DECLINED), outcomes)
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("original run deadline") })
        assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { (it.event as? ProviderEvent.Failed)?.errorCode == "TIMEOUT" })
    }
}
