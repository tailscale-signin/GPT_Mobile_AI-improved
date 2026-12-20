package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting
import dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class AgentRunnerRetryAccountingTest {
    @Test fun interruptedOriginalReadRestoresItsBoundRetryDebtBeforeAnyPhysicalRequest() = runBlocking {
        for ((bound, keepLedger, priorAttempts) in listOf(Triple(true, true, 2), Triple(true, true, 3), Triple(true, false, 2), Triple(false, true, 3), Triple(false, false, 3))) {
            val directory = Files.createTempDirectory("runner-original-retry").toFile()
            try {
                val file = directory.resolve("checkpoint.json")
                val checkpoint = ToolBatchCheckpoint(file, "original-task")
                val original = ProviderEvent.ToolCall(
                    "original-read",
                    "github_ci",
                    buildJsonObject {
                        put("action", "jobs")
                        put("run_id", 7)
                    }
                )
                var interrupted = false
                var physicalAttempts = 0
                var originalReceipt: JsonObject? = null
                val reader = object : AgentTool, ApprovedReadOnlyAgentTool {
                    override val definition = AgentToolDefinition("github_ci", "Approved read", JsonObject(emptyMap()))
                    override val approvedReadOnly = true
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        val scope = requireNotNull(currentCoroutineContext()[GitHubRetryAllowance.OperationScope])
                        if (!interrupted) {
                            repeat(priorAttempts) {
                                scope.claim("/jobs")
                                physicalAttempts++
                            }
                            originalReceipt = scope.receipt()
                            interrupted = true
                            throw CancellationException("Process interrupted before the tool result was retained")
                        }
                        assertEquals(originalReceipt?.get("root_operation"), scope.receipt()["root_operation"])
                        assertEquals(originalReceipt?.get("deadline_ms"), scope.receipt()["deadline_ms"])
                        assertEquals(3, scope.claim("/jobs"))
                        physicalAttempts++
                        return AgentToolResult(callId, ToolResultContent.Text("Observed jobs"), false)
                    }
                }
                val firstSession = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                        emit(original)
                        emit(ProviderEvent.Completed)
                    }
                }
                val limits = AgentRunLimits(maxRounds = 2, maxToolCalls = 3)
                val interruption = runCatching {
                    if (bound) {
                        AgentRunner(limits, checkpoint = checkpoint).run(firstSession, listOf(ToolExecutionBudget(limits).bind(reader))).toList()
                    } else {
                        // Older code could persist a dispatch claim without its retry root.
                        // Restoring that journal must not invent missing attempt/deadline provenance.
                        checkpoint.enqueue(listOf(original))
                        checkpoint.execute(original, replayableRead = true) {
                            val scope = GitHubRetryAllowance(checkpoint.retryStorageFile, checkpoint.taskBinding).operation(
                                original.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(original.arguments),
                                60_000
                            )
                            repeat(priorAttempts) {
                                scope.claim("/jobs")
                                physicalAttempts++
                            }
                            originalReceipt = scope.receipt()
                            interrupted = true
                            throw CancellationException("Interrupted before older code retained a retry binding")
                        }
                    }
                }
                assertTrue(interruption.exceptionOrNull() is CancellationException)
                val retainedCall = checkpoint.pending().single()
                assertEquals(original.callId, retainedCall.callId)
                if (bound) {
                    assertEquals((originalReceipt?.get("root_operation") as JsonPrimitive).content, checkpoint.retainedRetryOperation(retainedCall))
                } else {
                    assertTrue(runCatching { checkpoint.retainedRetryOperation(retainedCall) }.exceptionOrNull() is dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted)
                }
                if (!keepLedger) assertTrue(requireNotNull(checkpoint.retryStorageFile).delete())
                val reopened = ToolBatchCheckpoint(file, "original-task")
                val resumedSession = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                        emit(ProviderEvent.TextDelta("The retained read has been checked."))
                        emit(ProviderEvent.Completed)
                    }
                }
                val events = AgentRunner(limits, checkpoint = reopened).run(resumedSession, listOf(ToolExecutionBudget(limits).bind(reader))).toList()
                val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().single { it.call.callId == original.callId }.result
                val allowed = bound && keepLedger && priorAttempts == 2
                assertEquals(priorAttempts + if (allowed) 1 else 0, physicalAttempts)
                assertEquals("bound=$bound, keepLedger=$keepLedger, priorAttempts=$priorAttempts", allowed, result.dispatched)
                assertEquals(!allowed, result.isError)
                assertEquals(1, reopened.dispatchedCount())
                assertEquals(1, ToolBatchCheckpoint(file, "original-task").recoverySnapshot().dispatchedCount)
                if (allowed) {
                    val receipt = result.executionReceipt?.get("retry_allowance") as JsonObject
                    assertEquals(originalReceipt?.get("root_operation"), receipt["root_operation"])
                    assertEquals(JsonPrimitive(2), receipt["retries_used"])
                } else if (!bound) {
                    assertEquals("TOOL_OUTCOME_UNKNOWN", result.errorCode)
                    val refusal = requireNotNull(result.executionReceipt)
                    assertEquals(JsonPrimitive(true), refusal["requires_reconciliation"])
                    assertEquals(JsonPrimitive(false), refusal["dispatched"])
                    assertEquals(JsonPrimitive("tool_recovery_precheck"), refusal["failed_stage"])
                } else {
                    assertEquals("RETRY_ALLOWANCE_EXHAUSTED", result.errorCode)
                    val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
                    assertEquals(JsonPrimitive(false), identity["dispatched"])
                }
                if (!keepLedger) assertFalse(requireNotNull(reopened.retryStorageFile).exists())
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun canonicalTransportWakeUsesTheRetainedDebtAndFailsClosedWhenItsLedgerDisappears() = runBlocking {
        for (keepLedger in listOf(true, false)) {
            val directory = Files.createTempDirectory("runner-transport-retry").toFile()
            try {
                val checkpoint = ToolBatchCheckpoint(directory.resolve("checkpoint.json"), "original-task")
                val submitted = buildJsonObject {
                    put("action", "jobs")
                    put("run_id", "7")
                }
                val canonical = JsonObject(submitted + ("run_id" to JsonPrimitive(7)))
                val original = ProviderEvent.ToolCall("original-read", "github_ci", submitted)
                val allowance = GitHubRetryAllowance(checkpoint.retryStorageFile, checkpoint.taskBinding).operation("submitted-arguments", 60_000)
                allowance.claim("/jobs")
                allowance.claim("/jobs")
                checkpoint.enqueue(listOf(original))
                checkpoint.execute(original) {
                    AgentToolResult(
                        original.callId,
                        ToolResultContent.Text("Temporary read failure"),
                        true,
                        errorCode = "READ_FAILED",
                        executionReceipt = buildJsonObject {
                            put("canonical_arguments", canonical)
                            put("retry_allowance", allowance.receipt())
                        }
                    )
                }
                val originalRoot = allowance.receipt()["root_operation"]
                if (!keepLedger) assertTrue(requireNotNull(checkpoint.retryStorageFile).delete())
                var physicalAttempts = 0
                val reader = object : AgentTool, ApprovedReadOnlyAgentTool {
                    override val definition = AgentToolDefinition("github_ci", "Approved read", JsonObject(emptyMap()))
                    override val approvedReadOnly = true
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        val scope = requireNotNull(currentCoroutineContext()[GitHubRetryAllowance.OperationScope])
                        assertEquals(originalRoot, scope.receipt()["root_operation"])
                        assertEquals(3, scope.claim("/jobs"))
                        physicalAttempts++
                        return AgentToolResult(callId, ToolResultContent.Text("Observed jobs"), false)
                    }
                }
                val binding = "a".repeat(64)
                val receiptId = "ev_" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding + "|" + original.callId).take(24)
                val wake = ProviderEvent.ToolCall("transport-wake-" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding + "|" + receiptId).take(24) + "-1", "github_ci", canonical)
                var offered = false
                val session = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                        if (!offered) {
                            offered = true
                            emit(wake)
                        } else {
                            emit(ProviderEvent.TextDelta("The retained read is settled."))
                        }
                        emit(ProviderEvent.Completed)
                    }
                }
                val events = withContext(GitHubTransportResumeContext(dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint(binding, "b".repeat(64)))) {
                    val managed = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3)).bind(reader)
                    AgentRunner(AgentRunLimits(maxRounds = 2, maxToolCalls = 3), checkpoint = checkpoint).run(session, listOf(managed)).toList()
                }
                val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().single { it.call.callId == wake.callId }.result
                assertEquals(if (keepLedger) 1 else 0, physicalAttempts)
                assertEquals(keepLedger, result.dispatched)
                assertEquals(!keepLedger, result.isError)
                if (keepLedger) {
                    val receipt = result.executionReceipt?.get("retry_allowance") as JsonObject
                    assertEquals(originalRoot, receipt["root_operation"])
                    assertEquals(JsonPrimitive(2), receipt["retries_used"])
                } else {
                    assertEquals("RETRY_ALLOWANCE_EXHAUSTED", result.errorCode)
                    assertTrue(!requireNotNull(checkpoint.retryStorageFile).exists())
                    val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
                    assertEquals(JsonPrimitive(false), identity["dispatched"])
                }
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun retainedRetryRefusalPreservesWhetherThisInvocationAlreadyStartedAPhysicalRead() = runBlocking {
        for ((managed, started) in listOf(false to false, false to true, true to false, true to true)) {
            val reader = object : AgentTool, ApprovedReadOnlyAgentTool {
                override val definition = AgentToolDefinition("read", "Approved read", JsonObject(emptyMap()))
                override val approvedReadOnly = true
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    val allowance = requireNotNull(currentCoroutineContext()[GitHubRetryAllowance.OperationScope])
                    if (started) GitHubDispatchAccounting.started(false, "/repository")
                    allowance.retainCooldown(60_000)
                    allowance.claim("/repository")
                    error("The retained cooldown must block the request")
                }
            }
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                    if (exchanges.isEmpty()) {
                        emit(ProviderEvent.ToolCall("read-call", "read", JsonObject(emptyMap())))
                    } else {
                        emit(ProviderEvent.TextDelta("The read remains blocked by the retained server cooldown."))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val limits = AgentRunLimits(maxRounds = 2, maxToolCalls = 1)
            val bound = if (managed) ToolExecutionBudget(limits).bind(reader) else reader
            val events = AgentRunner(limits).run(session, listOf(bound)).toList()
            val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
            assertEquals("managed=$managed, started=$started", "RETRY_ALLOWANCE_EXHAUSTED", result.errorCode)
            assertEquals("managed=$managed, started=$started", started, result.dispatched)
            val allowance = result.executionReceipt?.get("retry_allowance") as JsonObject
            assertEquals(JsonPrimitive(if (started) 1 else 0), allowance["physical_attempts"])
            assertTrue("retry_not_before_ms" in requireNotNull(result.executionReceipt))
            val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
            assertEquals(JsonPrimitive(started), identity["dispatched"])
            assertEquals(JsonPrimitive("FAILED"), identity["outcome"])
        }
    }

    @Test fun budgetBoundRetryRefusalWithoutOperationEvidenceKeepsDispatchConservative() = runBlocking {
        val reader = object : AgentTool, ApprovedReadOnlyAgentTool {
            override val definition = AgentToolDefinition("read", "Approved read", JsonObject(emptyMap()))
            override val approvedReadOnly = true
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("No invocation-local attempt evidence is available")
        }
        val result = ToolExecutionBudget(AgentRunLimits()).bind(reader).execute("read-call", JsonObject(emptyMap()))
        assertEquals("RETRY_ALLOWANCE_EXHAUSTED", result.errorCode)
        assertTrue(result.isError)
        assertTrue(result.dispatched)
        val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
        assertEquals(JsonPrimitive(true), identity["dispatched"])
        assertEquals(JsonPrimitive("FAILED"), identity["outcome"])
    }
}
