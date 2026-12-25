package dev.chungjungsoo.gptmobile.data.agent

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolOutputBudgetRecoveryTest {
    private val arguments = JsonObject(emptyMap())
    private fun call(id: String) = ProviderEvent.ToolCall(id, "read_source", arguments)

    @Test fun ordinaryResultBytesSurviveRecreationAndCannotBorrowAChangedProfileLimit() = runBlocking {
        var state: JsonObject? = null
        var dispatches = 0
        fun checkpoint() = ToolCallBudgetCheckpoint("ordinary-byte-restart", { state }, { state = it })
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("ordinary_read", "Ordinary result", arguments)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Text("e".repeat(256)), false)
            }
        }
        suspend fun restored(limit: Int): ToolExecutionBudget {
            val owner = checkpoint()
            return ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8, maxToolOutputBytes = limit), initialCalls = owner.initialize(8), durableCalls = owner)
        }
        val first = restored(512)
        assertFalse(first.bind(tool).execute("first", arguments).isError)
        assertEquals(256, first.remainingOutputBytes())
        val second = restored(4096)
        assertFalse(second.bind(tool).execute("second", arguments).isError)
        assertEquals(0, second.remainingOutputBytes())
        val third = restored(8192).bind(tool).execute("third", arguments)
        assertTrue(third.outputBudgetExhausted)
        assertFalse(third.dispatched)
        assertEquals(2, dispatches)
        assertEquals(2, checkpoint().initialize(64))
        assertEquals(0, checkpoint().remainingResultBytes(8192))
    }

    @Test fun sourceFirstDoesNotExhaustUnspentOrdinaryBytesOnResume() = runBlocking {
        var state: JsonObject? = null
        fun checkpoint() = ToolCallBudgetCheckpoint("source-first-byte-debt", { state }, { state = it })
        suspend fun budget(): ToolExecutionBudget {
            val owner = checkpoint()
            return ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8, maxToolOutputBytes = 512), initialCalls = owner.initialize(8), durableCalls = owner)
        }
        val source = object : AgentTool {
            override val definition = AgentToolDefinition("read_source", "Source", arguments, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("s".repeat(128)), false)
        }
        val ordinary = object : AgentTool {
            override val definition = AgentToolDefinition("ordinary_read", "Ordinary", arguments)
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("e".repeat(256)), false)
        }
        assertFalse(budget().bind(source).execute("first-source", arguments).isError)
        assertEquals(512, checkpoint().remainingResultBytes(512))
        assertFalse(budget().bind(ordinary).execute("ordinary", arguments).isError)
        assertEquals(256, checkpoint().remainingResultBytes(512))
        assertFalse(budget().bind(source).execute("second-source", arguments).isError)
        assertEquals(256, checkpoint().remainingResultBytes(512))
        assertEquals(3, checkpoint().initialize(8))
    }

    @Test fun byteNarrowingAndMetadataUpdatesCannotRenewEachOthersDebt() = runBlocking {
        var state: JsonObject? = null
        val owner = ToolCallBudgetCheckpoint("byte-metadata-debt", { state }, { state = it })
        owner.initialize(8)
        owner.withResultAllowance(512) { available ->
            assertEquals(512, available)
            Unit to 400
        }
        assertEquals(0, owner.remainingResultBytes(256))
        val metadata = ToolMetadataBudget(2, 1000, owner) { 10 }
        metadata.reserveRequest()
        assertEquals(0, owner.remainingResultBytes(4096))
        assertEquals(1, metadata.snapshot().used)
        assertEquals(0, owner.initialize(100))
        assertEquals(0, owner.remainingResultBytes(4096))
    }

    @Test fun legacyUsedCheckpointDoesNotInventUnspentOrdinaryBytes() = runBlocking {
        var state: JsonObject? = null
        val owner = ToolCallBudgetCheckpoint("legacy-byte-debt", { state }, { state = it })
        owner.initialize(8, previouslyDispatched = 2)
        assertEquals(0, owner.remainingResultBytes(512))
        assertEquals(0, owner.remainingResultBytes(4096))
        assertEquals(2, owner.initialize(8))
        assertEquals(0, owner.initialize(8, explicitRenewalId = "explicit-new-allowance"))
        assertEquals(512, owner.remainingResultBytes(512))
    }

    @Test fun pendingBatchRetainsOrdinaryScopeWithoutGrantingCallsOrSourceFunding() = runBlocking {
        val directory = Files.createTempDirectory("ordinary-output-recovery").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val ordinary = call("ordinary")
            val source = call("source")
            val limits = AgentRunLimits(maxToolCalls = 3, maxToolOutputBytes = 512)
            val initialBudget = ToolExecutionBudget(limits)
            val ordinaryTool = initialBudget.bind(object : AgentTool {
                override val definition = AgentToolDefinition("read_source", "Ordinary result", arguments)
                override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("e".repeat(512)), false)
            })
            owner.enqueue(listOf(ordinary, source))
            val observed = owner.execute(ordinary) { ordinaryTool.execute(ordinary.callId, arguments) }
            assertTrue(observed.outputBudgetExhausted)
            assertEquals(ToolOutputBudgetScope.ORDINARY_RESULTS, observed.outputBudgetScope)
            assertEquals(1, initialBudget.usedCalls())
            assertEquals(0, initialBudget.remainingOutputBytes())
            owner.compact()

            val restoredOwner = ToolBatchCheckpoint(file, "accepted-run")
            val snapshot = restoredOwner.recoverySnapshot()
            assertEquals(listOf(ordinary, source), snapshot.pending)
            assertEquals(setOf(ordinary.callId), snapshot.pendingRetainedIds)
            assertEquals(1, snapshot.dispatchedCount)
            val restored = requireNotNull(snapshot.pendingCompletedExchange).results.single()
            assertTrue(restored.outputBudgetExhausted)
            assertEquals(ToolOutputBudgetScope.ORDINARY_RESULTS, restored.outputBudgetScope)
            assertTrue(restored.exhaustsRunOutputBudget(independentSourceAvailable = false))
            assertEquals(observed.content, restored.content)
            assertEquals(restored.outputBudgetScope, restoredOwner.execute(ordinary) { error("Completed ordinary result was dispatched again") }.outputBudgetScope)

            val restoredBudget = ToolExecutionBudget(limits, initialCalls = snapshot.dispatchedCount)
            var sourceDispatches = 0
            val reader = restoredBudget.bind(object : AgentTool {
                override val definition = AgentToolDefinition("read_source", "Source read", arguments, capabilities = setOf(AgentToolCapability.PAGE_READER))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    sourceDispatches++
                    return AgentToolResult(callId, ToolResultContent.Text("New bounded source evidence"), false)
                }
            })
            assertTrue(reader.hasIndependentSourceAllowance)
            assertFalse(restored.exhaustsRunOutputBudget(reader.hasIndependentSourceAllowance))
            assertEquals(1, restoredBudget.usedCalls())
            assertEquals(512, restoredBudget.remainingOutputBytes())
            val result = restoredOwner.execute(source) { reader.execute(source.callId, arguments) }
            assertFalse(result.outputBudgetExhausted)
            assertEquals(1, sourceDispatches)
            assertEquals(2, restoredBudget.usedCalls())
            assertEquals(2, restoredOwner.recoverySnapshot().dispatchedCount)
            assertEquals(512, restoredBudget.remainingOutputBytes())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun legacyOutputRefusalsRemainRunScopedWithAndWithoutIndependentFunding() = runBlocking {
        val directory = Files.createTempDirectory("legacy-output-recovery").toFile()
        try {
            for (version in 1..2) {
                val file = directory.resolve("legacy-$version.json")
                file.writeText("""{"binding":"accepted-run","schemaVersion":$version,"pending":["ordinary","source"],"entries":{"ordinary":{"call":{"id":"ordinary","name":"read_source","arguments":{}},"started":true,"result":{"body":"Retained result","json":false,"error":false,"dispatched":true,"code":null,"callLimit":false,"outputLimit":true}},"source":{"call":{"id":"source","name":"read_source","arguments":{}}}}}""")
                val snapshot = ToolBatchCheckpoint(file, "accepted-run").recoverySnapshot()
                val result = requireNotNull(snapshot.pendingCompletedExchange).results.single()
                assertTrue(result.outputBudgetExhausted)
                assertEquals(ToolOutputBudgetScope.RUN, result.outputBudgetScope)
                assertTrue(result.exhaustsRunOutputBudget(independentSourceAvailable = true))
                assertTrue(result.exhaustsRunOutputBudget(independentSourceAvailable = false))
                assertEquals(1, snapshot.dispatchedCount)
                assertEquals(1, snapshot.queuedCount)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun scopeChangesTheImmutableWitnessWithoutChangingLegacyRunDigestBytes() = runBlocking {
        val legacy = """{"schema":"github.stored-tool-result-semantics.v1","json":false,"error":false,"call_limit":false,"output_limit":true,"execution":null}"""
        assertEquals(combinedDigest(legacy), ToolHandoffReceipt.semanticsDigest(false, false, false, true, null))
        assertEquals(combinedDigest(legacy), ToolHandoffReceipt.semanticsDigest(false, false, false, true, null, ToolOutputBudgetScope.RUN))
        assertNotEquals(combinedDigest(legacy), ToolHandoffReceipt.semanticsDigest(false, false, false, true, null, ToolOutputBudgetScope.ORDINARY_RESULTS))
        val directory = Files.createTempDirectory("output-scope-witness").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val call = call("ordinary")
            owner.enqueue(listOf(call))
            val result = owner.execute(call) {
                AgentToolResult(call.callId, ToolResultContent.Text("Retained result"), false, outputBudgetExhausted = true, outputBudgetScope = ToolOutputBudgetScope.ORDINARY_RESULTS)
            }
            val fingerprints = setOf(ToolHandoffReceipt.fingerprint(call))
            val before = owner.handoffReceipts(fingerprints).single()
            owner.compact()
            val original = file.readText()
            val altered = original.replace("\"outputBudgetScope\":\"ORDINARY_RESULTS\"", "\"outputBudgetScope\":\"RUN\"")
            assertNotEquals(original, altered)
            file.writeText(altered)
            val after = ToolBatchCheckpoint(file, "accepted-run").handoffReceipts(fingerprints).single()
            assertEquals(before.invocationFingerprint, after.invocationFingerprint)
            assertEquals(before.sourceResultSha256, after.sourceResultSha256)
            assertEquals(before.projectionSha256, after.projectionSha256)
            assertNotEquals(before.resultSemanticsSha256, after.resultSemanticsSha256)
            assertNotEquals(ToolHandoffReceipt.from(call, result).resultSemanticsSha256, ToolHandoffReceipt.from(call, result.copy(outputBudgetScope = ToolOutputBudgetScope.RUN)).resultSemanticsSha256)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun unsupportedPersistedScopeCannotAdmitARead() = runBlocking {
        val directory = Files.createTempDirectory("unknown-output-scope").toFile()
        try {
            val file = directory.resolve("tool.json")
            file.writeText("""{"binding":"accepted-run","schemaVersion":2,"pending":["ordinary"],"entries":{"ordinary":{"call":{"id":"ordinary","name":"read_source","arguments":{}},"started":true,"result":{"body":"Retained result","json":false,"error":false,"dispatched":true,"code":null,"callLimit":false,"outputLimit":true,"outputBudgetScope":"FUTURE_SCOPE"}}}}""")
            var dispatches = 0
            val restored = runCatching {
                ToolBatchCheckpoint(file, "accepted-run").execute(call("ordinary")) {
                    dispatches++
                    AgentToolResult("ordinary", ToolResultContent.Text("Must not dispatch"), false)
                }
            }
            assertTrue(restored.isFailure)
            assertEquals(0, dispatches)
        } finally {
            directory.deleteRecursively()
        }
    }
}
