package dev.chungjungsoo.gptmobile.data.agent

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RunnerBatchHostTest {
    private fun call(id: String, name: String, n: Int = 0) = ProviderEvent.ToolCall(id, name, buildJsonObject { put("n", n) })
    private fun success(id: String) = AgentToolResult(id, ToolResultContent.Text("saved:$id"), false)
    private fun tool(name: String, decision: Boolean = false, execute: suspend (String) -> AgentToolResult = { success(it) }): AgentTool = object : AgentTool {
        override val definition = AgentToolDefinition(name, name, JsonObject(emptyMap()), if (decision) setOf(AgentToolCapability.USER_DECISION) else emptySet())
        override suspend fun execute(callId: String, arguments: JsonObject) = execute(callId)
    }
    private fun tools(vararg tools: AgentTool) = tools.associateBy { it.definition.name }

    @Test fun callbacksRunOnCollectorAndReceiptsRetainModelOrder() = runBlocking {
        val checkpoint = ToolBatchCheckpoint()
        val callbacks = mutableListOf<String>()
        val fastDone = CompletableDeferred<Unit>()
        val inputs = BatchFixture(
            listOf(call("slow", "read_url"), call("fast", "current_date")),
            tools(
                tool("read_url") {
                    fastDone.await()
                    delay(5)
                    success(it)
                },
                tool("current_date") {
                    fastDone.complete(Unit)
                    success(it)
                }
            )
        )
        val events = AgentRunner(checkpoint = checkpoint, onToolResult = { call, _ ->
            assertTrue(checkpoint.results.containsKey(call.callId))
            callbacks += call.callId
        }).fixture(inputs).toList()
        assertEquals(listOf("fast", "slow"), callbacks)
        assertEquals(listOf("slow", "fast"), inputs.exchanges.single().results.map { it.callId })
        assertEquals(listOf("slow", "fast"), events.filterIsInstance<AgentRunEvent.ToolStarted>().map { it.call.callId })
        assertEquals(2, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertEquals(2, inputs.outcome?.count)
        assertEquals("enqueue:slow,fast", checkpoint.trace.first())
    }

    @Test fun failedReadBlocksDependentWriteAcrossLegacyChunkSize() = runBlocking {
        var writes = 0
        val inputs = BatchFixture(
            listOf(call("read", "read_url"), call("write", "write")),
            tools(
                tool("read_url") { ToolResultEnvelope.error(it, "READ_FAILED", "Fixture failure", dispatched = true) },
                tool("write") {
                    writes++
                    success(it)
                }
            )
        )
        AgentRunner(AgentRunLimits(researchAcquisition = true, maxToolCallsPerRound = 1)).fixture(inputs).toList()
        assertEquals(0, writes)
        val blocked = inputs.exchanges.single().results.last()
        assertEquals("DEPENDENCY_FAILED", blocked.errorCode)
        assertFalse(blocked.dispatched)
        assertEquals(1, inputs.outcome?.count)
    }

    @Test fun dependencyClosureRefundsExcludedAdmissions() = runBlocking {
        val inputs = BatchFixture(listOf(call("read", "read_url"), call("write", "write")), tools(tool("read_url"), tool("write")), blocked = mutableSetOf("read_url|host=invalid-url"))
        AgentRunner().fixture(inputs).toList()
        assertEquals(0, inputs.outcome?.count)
        assertEquals(0, inputs.used["write"])
        val blocked = inputs.exchanges.single().results.last()
        assertEquals("DEPENDENCY_DEFERRED", blocked.errorCode)
        assertFalse(blocked.dispatched)
    }

    @Test fun admittedCallStillUsesItsPlanWhenRepeatLimitDisablesFutureCalls() = runBlocking {
        var dispatched = 0
        val inputs = BatchFixture(
            listOf(call("accepted", "write"), call("limited", "write")),
            tools(
                tool("write") {
                    dispatched++
                    success(it)
                }
            ),
            used = mutableMapOf("write" to 23)
        )
        AgentRunner().fixture(inputs).toList()
        assertEquals(1, dispatched)
        assertEquals(24, inputs.used["write"])
        assertEquals(emptySet<String>(), inputs.outcome?.tools)
        assertEquals(emptyList<String>(), inputs.outcome?.definitions)
        val limited = inputs.exchanges.single().results.last()
        assertEquals("NOT_DISPATCHED", limited.errorCode)
        assertEquals(JsonPrimitive(24), limited.executionReceipt?.get("dependency_repeat_used"))
        assertEquals(JsonPrimitive(24), limited.executionReceipt?.get("dependency_repeat_limit"))
    }

    @Test fun pendingDecisionPreventsMutationAndReceiptCompletion() = runBlocking {
        var writes = 0
        var receipts = 0
        var discovery = 0
        val inputs = BatchFixture(
            listOf(call("question", "choice"), call("write", "write")),
            tools(
                tool("choice", decision = true) { ToolResultEnvelope.error(it, dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool.PENDING, "saved question") },
                tool("write") {
                    writes++
                    success(it)
                }
            ),
            completeReceipts = {
                receipts++
                false
            },
            dynamicTools = {
                discovery++
                emptyList()
            }
        )
        val events = AgentRunner().fixture(inputs).toList()
        assertEquals(0, writes)
        assertEquals(0, receipts)
        assertEquals(0, discovery)
        assertNull(inputs.outcome)
        assertEquals("BLOCKED", (events.filterIsInstance<AgentRunEvent.Provider>().single().event as ProviderEvent.Failed).taskOutcome)
    }

    @Test fun restoredDecisionDoesNotSpendOrExecuteAndDefersMutation() = runBlocking {
        var executed = 0
        val saved = success("question")
        val inputs = BatchFixture(
            listOf(call("question", "choice"), call("write", "write")),
            tools(
                tool("choice", decision = true) {
                    executed++
                    success(it)
                },
                tool("write") {
                    executed++
                    success(it)
                }
            ),
            restoring = true,
            restoredRetained = setOf("question"),
            restoredDispatched = setOf("question"),
            restoredCompleted = mapOf("question" to saved)
        )
        val events = AgentRunner().fixture(inputs).toList()
        assertEquals(0, executed)
        assertEquals(0, inputs.outcome?.count)
        assertTrue(events.none { it is AgentRunEvent.ToolStarted || it is AgentRunEvent.ToolFinished })
        val receipts = inputs.exchanges.single().results
        assertSame(saved, receipts.first())
        assertEquals("DEPENDENCY_DEFERRED", receipts.last().errorCode)
        assertEquals(JsonPrimitive(1), receipts.last().executionReceipt?.get("answered_decision_count"))
    }

    @Test fun authorityLossAfterCommittedSuccessPreservesReceiptAndBlocksDeferredWork() = runBlocking {
        val checkpoint = ToolBatchCheckpoint()
        var dispatched = 0
        var completed = 0
        val inputs = BatchFixture(
            listOf(call("done", "write"), call("queued", "write")),
            tools(
                tool("write") {
                    dispatched++
                    success(it)
                }
            ),
            remaining = 1,
            completeReceipts = {
                completed++
                false
            }
        )
        val events = AgentRunner(checkpoint = checkpoint, onToolResultCommitted = { call, result ->
            if (call.callId == "done") {
                assertSame(result, checkpoint.results[call.callId])
                throw IllegalStateException("DISPATCH_POLICY_CHANGED: fixture")
            }
        }).fixture(inputs).toList()
        assertEquals(1, dispatched)
        assertEquals(0, completed)
        assertNull(inputs.outcome)
        val receipts = inputs.exchanges.single().results
        assertFalse(receipts.first().isError)
        assertTrue(receipts.first().dispatched)
        assertEquals(JsonPrimitive("DISPATCH_POLICY_CHANGED"), receipts.first().executionReceipt?.get("authority_invalidation_code"))
        assertEquals("DISPATCH_POLICY_CHANGED", receipts.last().errorCode)
        assertFalse(receipts.last().dispatched)
        assertEquals("CONFIGURATION_INVALIDATED", (events.filterIsInstance<AgentRunEvent.Provider>().single().event as ProviderEvent.Failed).taskOutcome)
    }

    @Test fun retainedUnknownDebtKeepsAuthorityFailurePartial() = runBlocking {
        val inputs = BatchFixture(listOf(call("stop", "write")), tools(tool("write") { ToolResultEnvelope.error(it, "POLICY_STALE", "stale") }), retainedUnknown = true)
        val events = AgentRunner().fixture(inputs).toList()
        val terminal = events.filterIsInstance<AgentRunEvent.Provider>().single().event as ProviderEvent.Failed
        assertEquals("RECONCILIATION_REQUIRED", terminal.errorCode)
        assertEquals("PARTIAL", terminal.taskOutcome)
        assertEquals(JsonPrimitive(true), terminal.failureDetails?.get("requires_reconciliation"))
    }

    @Test fun unknownMutationCannotBeRetriedInFollowingBatch() = runBlocking {
        var dispatched = 0
        val unknown = mutableMapOf<String, JsonObject>()
        val tools = tools(
            tool("write") {
                dispatched++
                ToolResultEnvelope.error(it, "TOOL_OUTCOME_UNKNOWN", "unknown", dispatched = true)
            }
        )
        val first = BatchFixture(listOf(call("original", "write")), tools, unknown = unknown)
        val second = BatchFixture(listOf(call("new-id", "write")), tools, unknown = unknown)
        val runner = AgentRunner()
        runner.fixture(first).toList()
        runner.fixture(second).toList()
        assertEquals(1, dispatched)
        assertEquals(1, unknown.size)
        val blocked = second.exchanges.single().results.single()
        assertEquals("RECONCILIATION_REQUIRED", blocked.errorCode)
        assertFalse(blocked.dispatched)
        assertEquals(JsonPrimitive(true), blocked.executionReceipt?.get("requires_reconciliation"))
    }

    @Test fun callbackCancellationPropagatesAfterReceiptCommitWithoutTerminal() = runBlocking {
        val checkpoint = ToolBatchCheckpoint()
        var receiptCompletions = 0
        val cancellation = CancellationException("callback-cancel")
        val inputs = BatchFixture(listOf(call("done", "write")), tools(tool("write")), completeReceipts = {
            receiptCompletions++
            true
        })
        val events = mutableListOf<AgentRunEvent>()
        try {
            AgentRunner(checkpoint = checkpoint, onToolResult = { _, _ -> throw cancellation }).fixture(inputs).collect { events += it }
            fail("Cancellation must escape")
        } catch (caught: CancellationException) {
            assertSame(cancellation, caught)
        }
        assertEquals("done", checkpoint.results.values.single().callId)
        assertEquals(0, receiptCompletions)
        assertTrue(events.none { it is AgentRunEvent.ToolFinished || it is AgentRunEvent.Provider })
        assertNull(inputs.outcome)
    }

    @Test fun toolCancellationCannotHangSchedulerOrClaimCompletion() = runBlocking {
        var receipts = 0
        val inputs = BatchFixture(listOf(call("cancelled", "read_url")), tools(tool("read_url") { throw CancellationException("tool-cancel") }), completeReceipts = {
            receipts++
            false
        })
        val events = mutableListOf<AgentRunEvent>()
        try {
            withTimeout(3000) { AgentRunner().fixture(inputs).collect { events += it } }
            fail("Cancellation must escape")
        } catch (caught: CancellationException) {
            assertEquals("tool-cancel", caught.message)
        }
        assertEquals(0, receipts)
        assertTrue(events.none { it is AgentRunEvent.ToolFinished || it is AgentRunEvent.Provider })
        assertNull(inputs.outcome)
    }

    @Test fun simultaneousBatchesHaveIndependentAdmissionState() = runBlocking {
        val active = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val tools = tools(
            tool("read_url") {
                if (active.incrementAndGet() == 2) started.complete(Unit)
                started.await()
                success(it)
            }
        )
        val first = BatchFixture(listOf(call("one", "read_url")), tools)
        val second = BatchFixture(listOf(call("two", "read_url", 1)), tools)
        val runner = AgentRunner()
        withTimeout(3000) {
            val a = async { runner.fixture(first).toList() }
            val b = async { runner.fixture(second).toList() }
            a.await()
            b.await()
        }
        assertEquals(1, first.outcome?.count)
        assertEquals(1, second.outcome?.count)
        assertEquals(listOf("one"), first.exchanges.single().results.map { it.callId })
        assertEquals(listOf("two"), second.exchanges.single().results.map { it.callId })
        assertEquals(1, first.used.values.sum())
        assertEquals(1, second.used.values.sum())
    }

    @Test fun receiptOnlyCompletionReturnsBeforeDiscoveryAndFinalization() = runBlocking {
        var discovered = 0
        val inputs = BatchFixture(listOf(call("done", "write")), tools(tool("write")), dynamicTools = {
            discovered++
            emptyList()
        }, completeReceipts = {
            assertEquals("done", it.results.single().callId)
            true
        })
        AgentRunner().fixture(inputs).toList()
        assertEquals(0, discovered)
        assertNull(inputs.outcome)
        assertTrue(inputs.exchanges.isEmpty())
    }

    @Test fun legacySchedulingRetainsModelOrderAndSameNameSerialization() = runBlocking {
        var active = 0
        var maximum = 0
        val callbacks = mutableListOf<String>()
        val inputs = BatchFixture(
            listOf(call("one", "write"), call("two", "write"), call("other", "other")),
            tools(
                tool("write") {
                    maximum = maxOf(maximum, ++active)
                    delay(5)
                    active--
                    success(it)
                },
                tool("other")
            )
        )
        AgentRunner(AgentRunLimits(researchAcquisition = false), onToolResult = { call, _ -> callbacks += call.callId }).fixture(inputs).toList()
        assertEquals(1, maximum)
        assertEquals(listOf("one", "two", "other"), callbacks)
        assertEquals(listOf("one", "two", "other"), inputs.exchanges.single().results.map { it.callId })
    }
}
