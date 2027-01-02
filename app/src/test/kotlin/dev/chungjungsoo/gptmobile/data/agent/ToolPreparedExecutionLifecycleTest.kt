package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPreparedExecutionLifecycleTest {
    @Test fun readDeadlineCannotOverrideAnExplicitVetoOrUncertainRemoteEffect() {
        val result = AgentToolResult("late", ToolResultContent.Text("expired"), true, errorCode = "READ_DEADLINE", dispatched = false)
        assertTrue(ToolFailureMetadata.retryable(result))
        for (key in listOf("request_replay_allowed", "retryable", "replay_safe", "requires_reconciliation")) {
            val veto = result.copy(
                executionReceipt = buildJsonObject {
                    put("retryable", true)
                    put(key, key == "requires_reconciliation")
                }
            )
            assertFalse(key, ToolFailureMetadata.retryable(veto))
            assertEquals(JsonPrimitive(false), ToolFailureMetadata.receipt(veto, "read_url").executionReceipt?.get("retryable"))
        }
    }

    private val arguments = JsonObject(emptyMap())
    private val schema = JsonObject(mapOf("type" to JsonPrimitive("object")))

    @Test fun preparedCallHasOnePhysicalDispatchAndOneCompletionAcrossConcurrentConsumers() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = mutableListOf<Pair<String, Boolean>>()
        var dispatches = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("write_record", "Write", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                entered.complete(Unit)
                release.await()
                return AgentToolResult(callId, ToolResultContent.Text("Saved"), false)
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3))
        val bound = budget.bind(backend, onFinished = { id, success -> finished += id to success }) as PreparableAgentTool
        val prepared = bound.prepareExecution("write-once", arguments)
        val first = async { prepared() }
        withTimeout(2_000) { entered.await() }
        val duplicate = prepared()
        assertEquals("DUPLICATE_INVOCATION", duplicate.errorCode)
        assertFalse(duplicate.dispatched)
        assertTrue(finished.isEmpty())
        release.complete(Unit)
        assertFalse(first.await().isError)
        assertEquals(1, dispatches)
        assertEquals(1, budget.usedCalls())
        assertEquals(listOf("write-once" to true), finished)
    }

    @Test fun cancellingAPreparedCallWaitingForAPermitDoesNotPoisonTheNextWrite() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = mutableListOf<Pair<String, Boolean>>()
        val dispatchedIds = mutableListOf<String>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("write_record", "Write", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatchedIds += callId
                if (callId == "first") {
                    entered.complete(Unit)
                    release.await()
                }
                return AgentToolResult(callId, ToolResultContent.Text("Saved"), false)
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxConcurrentTools = 1))
        val bound = budget.bind(backend, onFinished = { id, success -> finished += id to success }) as PreparableAgentTool
        val first = async { bound.execute("first", arguments) }
        withTimeout(2_000) { entered.await() }
        val waiting = bound.prepareExecution("waiting", arguments)
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { waiting() }
        cancelled.cancelAndJoin()
        release.complete(Unit)
        assertFalse(first.await().isError)
        val resumed = bound.execute("explicit-resume", arguments)
        assertFalse(resumed.isError)
        assertEquals(listOf("first", "explicit-resume"), dispatchedIds)
        assertEquals(3, budget.usedCalls())
        assertEquals(setOf("waiting" to false, "first" to true, "explicit-resume" to true), finished.toSet())
        assertEquals(3, finished.size)
    }

    @Test fun cancelledDispatchedWritePreservesUnknownOutcomeAndCannotBeRepeated() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finished = mutableListOf<Pair<String, Boolean>>()
        var dispatches = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("write_record", "Write", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3))
        val bound = budget.bind(backend, onFinished = { id, success -> finished += id to success })
        val cancelled = launch { bound.execute("interrupted-write", arguments) }
        withTimeout(2_000) { entered.await() }
        cancelled.cancelAndJoin()
        val retry = bound.execute("new-call-same-write", arguments)
        assertEquals("RECONCILIATION_REQUIRED", retry.errorCode)
        assertFalse(retry.dispatched)
        assertEquals(1, dispatches)
        assertEquals(1, budget.usedCalls())
        assertEquals(listOf("interrupted-write" to false), finished)
    }

    @Test fun authorityChangedWhileWaitingIsRecheckedBeforePhysicalDispatch() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dispatchedIds = mutableListOf<String>()
        val finished = mutableListOf<Pair<String, Boolean>>()
        var authorityChanged = false
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("write_record", "Write", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatchedIds += callId
                entered.complete(Unit)
                release.await()
                return AgentToolResult(callId, ToolResultContent.Text("Saved"), false)
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxConcurrentTools = 1))
        val bound = budget.bind(backend, onFinished = { id, success -> finished += id to success }) as PreparableAgentTool
        withContext(
            RequestAuthorizationGuard("accepted") {
                check(!authorityChanged) { "DISPATCH_POLICY_CHANGED: accepted authority changed" }
            }
        ) {
            val first = async { bound.execute("first", arguments) }
            withTimeout(2_000) { entered.await() }
            val prepared = bound.prepareExecution("waiting", arguments)
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { prepared() }
            authorityChanged = true
            release.complete(Unit)
            assertFalse(first.await().isError)
            val rejected = waiting.await()
            assertEquals("DISPATCH_POLICY_CHANGED", rejected.errorCode)
            assertFalse(rejected.dispatched)
            assertEquals(JsonPrimitive(false), rejected.executionReceipt?.get("requires_reconciliation"))
        }
        val further = bound.execute("later", arguments)
        assertEquals("DISPATCH_POLICY_CHANGED", further.errorCode)
        assertFalse(further.dispatched)
        assertEquals(listOf("first"), dispatchedIds)
        assertEquals(2, budget.usedCalls())
        assertEquals(setOf("first" to true, "waiting" to false), finished.toSet())
        assertEquals(2, finished.size)
    }

    @Test fun independentlyPreparedCallsKeepTheirResultsAndCompletionState() = runBlocking {
        val finished = mutableListOf<Pair<String, Boolean>>()
        val backend = object : AgentTool, ApprovedReadOnlyAgentTool {
            override val definition = AgentToolDefinition("read_record", "Read", schema)
            override val approvedReadOnly = true
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                if (callId == "failed") {
                    ToolResultEnvelope.error(callId, "READ_FAILED", "Unavailable", dispatched = true)
                } else {
                    AgentToolResult(callId, ToolResultContent.Text("Read succeeded"), false)
                }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3))
        val bound = budget.bind(backend, onFinished = { id, success -> finished += id to success }) as PreparableAgentTool
        val failed = bound.prepareExecution("failed", arguments)
        val succeeded = bound.prepareExecution("succeeded", arguments)
        assertTrue(failed().isError)
        val result = succeeded()
        assertFalse(result.isError)
        assertEquals("succeeded", result.callId)
        assertEquals(ToolResultContent.Text("Read succeeded"), result.content)
        assertEquals(listOf("failed" to false, "succeeded" to true), finished)
        assertEquals(2, budget.usedCalls())
    }

    @Test fun explicitReadDebtBlocksTheNextCallbackWithoutAnotherReservation() = runBlocking {
        for (originalCodeOnly in listOf(false, true)) {
            var dispatches = 0
            val backend = object : AgentTool, TrustedToolOperation {
                override val definition = AgentToolDefinition("read_record", "Read", schema)
                override val operationEffect = ToolOperationEffect.READ_ONLY
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    dispatches++
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Text("Useful partial source"),
                        false,
                        executionReceipt = buildJsonObject {
                            if (originalCodeOnly) put("reconciliation_original_code", "DISPATCH_OUTCOME_UNKNOWN") else put("requires_reconciliation", true)
                        }
                    )
                }
            }
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3))
            val callbackTool = budget.bind(backend)
            val first = callbackTool.execute("original", arguments)
            assertFalse(first.isError)
            assertEquals(ToolResultContent.Text("Useful partial source"), first.content)
            val refused = callbackTool.execute("same-operation-new-id", arguments)
            assertEquals("RECONCILIATION_REQUIRED", refused.errorCode)
            assertFalse(refused.dispatched)
            assertEquals(JsonPrimitive(true), refused.executionReceipt?.get("requires_reconciliation"))
            assertTrue(ToolReconciliationEvidence.matchesOriginal(requireNotNull(refused.executionReceipt), "original", backend.definition.name, arguments))
            assertEquals(1, dispatches)
            assertEquals(1, budget.usedCalls())
        }
    }

    @Test fun preparedCallbackRechecksNewReadDebtBeforePhysicalDispatch() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dispatchedIds = mutableListOf<String>()
        val backend = object : AgentTool, TrustedToolOperation {
            override val definition = AgentToolDefinition("read_record", "Read", schema)
            override val operationEffect = ToolOperationEffect.READ_ONLY
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatchedIds += callId
                if (callId == "first") {
                    entered.complete(Unit)
                    release.await()
                }
                return AgentToolResult(callId, ToolResultContent.Text("Partial source"), false, executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxConcurrentTools = 1))
        val callbackTool = budget.bind(backend) as PreparableAgentTool
        val first = async { callbackTool.execute("first", arguments) }
        withTimeout(2_000) { entered.await() }
        val prepared = callbackTool.prepareExecution("already-prepared", arguments)
        val queued = async(start = CoroutineStart.UNDISPATCHED) { prepared() }
        assertEquals(2, budget.usedCalls())
        release.complete(Unit)
        assertFalse(first.await().isError)
        val refused = queued.await()
        assertEquals("RECONCILIATION_REQUIRED", refused.errorCode)
        assertFalse(refused.dispatched)
        assertTrue(ToolReconciliationEvidence.matchesOriginal(requireNotNull(refused.executionReceipt), "first", backend.definition.name, arguments))
        assertEquals(listOf("first"), dispatchedIds)
        // The prepared call's existing charge is retained; the refusal adds none.
        assertEquals(2, budget.usedCalls())
        assertEquals("RECONCILIATION_REQUIRED", callbackTool.execute("later", arguments).errorCode)
        assertEquals(2, budget.usedCalls())
    }

    @Test fun settledReadsAndReadTransportFailuresWithoutExplicitDebtRemainReplayable() = runBlocking {
        for (code in listOf(null, "READ_DEADLINE", "TIMEOUT_OUTCOME_UNKNOWN")) {
            var calls = 0
            val backend = object : AgentTool, TrustedToolOperation {
                override val definition = AgentToolDefinition("read_record", "Read", schema)
                override val operationEffect = ToolOperationEffect.READ_ONLY
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    calls++
                    return if (calls == 1 && code != null) ToolResultEnvelope.error(callId, code, "Read transport unavailable", dispatched = true) else AgentToolResult(callId, ToolResultContent.Text("Read source"), false)
                }
            }
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3))
            val callbackTool = budget.bind(backend)
            callbackTool.execute("first", arguments)
            val next = callbackTool.execute("next", arguments)
            assertFalse(code, next.isError)
            assertTrue(code, next.dispatched)
            assertEquals(2, calls)
            assertEquals(2, budget.usedCalls())
        }
    }
}
