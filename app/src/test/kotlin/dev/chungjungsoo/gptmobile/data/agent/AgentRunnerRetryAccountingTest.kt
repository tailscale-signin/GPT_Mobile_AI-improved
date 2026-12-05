package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting
import dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance
import java.nio.file.Files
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class AgentRunnerRetryAccountingTest {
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
        for (started in listOf(false, true)) {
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
            val events = AgentRunner(AgentRunLimits(maxRounds = 2, maxToolCalls = 1)).run(session, listOf(reader)).toList()
            val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
            assertEquals("RETRY_ALLOWANCE_EXHAUSTED", result.errorCode)
            assertEquals(started, result.dispatched)
            val allowance = result.executionReceipt?.get("retry_allowance") as JsonObject
            assertEquals(JsonPrimitive(if (started) 1 else 0), allowance["physical_attempts"])
            assertTrue("retry_not_before_ms" in requireNotNull(result.executionReceipt))
            val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
            assertEquals(JsonPrimitive(started), identity["dispatched"])
            assertEquals(JsonPrimitive("FAILED"), identity["outcome"])
        }
    }
}
