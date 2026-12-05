package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance
import dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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
class ToolBatchJournalTest {
    private fun call(id: String) = ProviderEvent.ToolCall(id, "workspace_read", JsonObject(emptyMap())).captureProviderInvocation()

    @Test fun interruptedOriginalReadKeepsItsRetryBindingThroughCompactionAndLedgerLoss() = runBlocking {
        for ((keepLedger, priorAttempts) in listOf(true to 2, true to 3, false to 2)) {
            val directory = Files.createTempDirectory("original-read-retry-binding").toFile()
            try {
                val file = directory.resolve("batch.json")
                val checkpoint = ToolBatchCheckpoint(file, "accepted-task")
                val original = ProviderEvent.ToolCall("original-read", "github_ci", buildJsonObject { put("run_id", "7") }).captureProviderInvocation()
                val canonical = buildJsonObject { put("run_id", 7) }
                val ledger = GitHubRetryAllowance(checkpoint.retryStorageFile, checkpoint.taskBinding) { 1_000L }
                val operation = ledger.operation("original-operation", 60_000)
                checkpoint.enqueue(listOf(original))
                val interrupted = runCatching {
                    checkpoint.execute(original, replayableRead = true) {
                        checkpoint.retainRetryOperation(original, canonical, operation.rootOperationKey)
                        repeat(priorAttempts) { operation.claim("/jobs") }
                        throw CancellationException("Interrupted before the result was retained")
                    }
                }
                assertTrue(interrupted.exceptionOrNull() is CancellationException)
                checkpoint.compact()
                if (!keepLedger) assertTrue(requireNotNull(checkpoint.retryStorageFile).delete())
                val reopened = ToolBatchCheckpoint(file, "accepted-task")
                val retainedKey = requireNotNull(reopened.retainedRetryOperation(original.copy(arguments = canonical)))
                assertEquals(operation.rootOperationKey, retainedKey)
                assertEquals(setOf(original.callId), reopened.pendingDispatchedIds())
                var physicalRequests = 0
                val retainedLedger = reopened.retryStorageFile?.takeIf { it.isFile }?.readBytes()
                val result = reopened.execute(original, replayableRead = true) {
                    try {
                        val restored = GitHubRetryAllowance(reopened.retryStorageFile, reopened.taskBinding) { 2_000L }.resumeOperation(retainedKey, 60_000)
                        reopened.retainRetryOperation(original, canonical, restored.rootOperationKey)
                        assertEquals(JsonPrimitive(61_000L), restored.receipt()["deadline_ms"])
                        assertEquals(3, restored.claim("/jobs"))
                        physicalRequests++
                        AgentToolResult(original.callId, ToolResultContent.Text("Observed jobs"), false)
                    } catch (_: GitHubRetryAllowanceExhausted) {
                        AgentToolResult(original.callId, ToolResultContent.Text("Retained retry allowance is unavailable"), true, errorCode = "RETRY_ALLOWANCE_EXHAUSTED", dispatched = false)
                    }
                }
                val allowed = keepLedger && priorAttempts == 2
                assertEquals(if (allowed) 1 else 0, physicalRequests)
                assertEquals(allowed, result.dispatched)
                assertEquals(!allowed, result.isError)
                if (!allowed) {
                    assertEquals("RETRY_ALLOWANCE_EXHAUSTED", result.errorCode)
                    if (retainedLedger != null) assertTrue(retainedLedger.contentEquals(requireNotNull(reopened.retryStorageFile).readBytes()))
                }
                // The current refusal is truthful, but it cannot refund the call
                // already claimed by the interrupted original execution.
                for (compact in listOf(false, true)) {
                    if (compact) reopened.compact()
                    val restored = ToolBatchCheckpoint(file, "accepted-task")
                    assertEquals(1, restored.dispatchedCount())
                    assertEquals(1, restored.recoverySnapshot().dispatchedCount)
                    assertEquals(setOf(original.callId), restored.pendingDispatchedIds())
                    val receipt = restored.execute(original, replayableRead = true) { error("A retained result cannot dispatch again") }
                    assertEquals(result.dispatched, receipt.dispatched)
                    assertEquals(result.errorCode, receipt.errorCode)
                }
                if (!keepLedger) assertFalse(requireNotNull(reopened.retryStorageFile).exists())
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun restoredLocalBudgetRefusalsCannotReopenAnInterruptedClaimAsFreshWork() = runBlocking {
        for (code in listOf("BUDGET_EXHAUSTED", "DEPENDENCY_DEFERRED")) {
            for (bindRetry in listOf(false, true)) {
                val directory = Files.createTempDirectory("interrupted-budget-refusal").toFile()
                try {
                    val file = directory.resolve("batch.json")
                    val checkpoint = ToolBatchCheckpoint(file, "accepted-task")
                    val original = call("interrupted-read")
                    val scope = GitHubRetryAllowance(checkpoint.retryStorageFile, checkpoint.taskBinding) { 1_000L }.operation("original-operation", 60_000)
                    checkpoint.enqueue(listOf(original))
                    val interrupted = runCatching {
                        checkpoint.execute(original, replayableRead = true) {
                            if (bindRetry) checkpoint.retainRetryOperation(original, original.arguments, scope.rootOperationKey)
                            scope.claim("/contents")
                            throw CancellationException("Interrupted after the original request")
                        }
                    }
                    assertTrue(interrupted.exceptionOrNull() is CancellationException)
                    assertTrue(requireNotNull(checkpoint.retryStorageFile).delete())
                    val resumed = ToolBatchCheckpoint(file, "accepted-task")
                    val result = resumed.execute(original, replayableRead = true) {
                        AgentToolResult(original.callId, ToolResultContent.Text("Current attempt refused locally"), true, errorCode = code, dispatched = false, toolCallBudgetExhausted = true)
                    }
                    assertFalse(result.dispatched)
                    for (compact in listOf(false, true)) {
                        if (compact) resumed.compact()
                        val restored = ToolBatchCheckpoint(file, "accepted-task")
                        restored.prepareExplicitBudgetRetry()
                        assertEquals(1, restored.dispatchedCount())
                        val snapshot = ToolBatchCheckpoint(file, "accepted-task").recoverySnapshot()
                        assertEquals(1, snapshot.dispatchedCount)
                        assertEquals(0, snapshot.queuedCount)
                        if (bindRetry) {
                            assertEquals(scope.rootOperationKey, restored.retainedRetryOperation(original))
                        } else {
                            assertTrue(runCatching { restored.retainedRetryOperation(original) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
                        }
                        val retained = restored.execute(original, replayableRead = true) { error("A later local refusal cannot reopen the interrupted operation") }
                        assertEquals(code, retained.errorCode)
                        assertFalse(retained.dispatched)
                        assertFalse(retained.toolCallBudgetExhausted)
                        assertFalse(requireNotNull(restored.retryStorageFile).exists())
                    }
                } finally {
                    directory.deleteRecursively()
                }
            }
        }
    }

    @Test fun freshLocalBudgetRefusalsStillReopenWithNoInterruptedCharge() = runBlocking {
        for (code in listOf("BUDGET_EXHAUSTED", "DEPENDENCY_DEFERRED")) {
            val directory = Files.createTempDirectory("fresh-budget-refusal").toFile()
            try {
                val file = directory.resolve("batch.json")
                val checkpoint = ToolBatchCheckpoint(file, "accepted-task")
                val original = call("unstarted-read")
                checkpoint.enqueue(listOf(original))
                for (compact in listOf(false, true)) {
                    val current = ToolBatchCheckpoint(file, "accepted-task")
                    current.execute(original, replayableRead = true) {
                        assertEquals(null, current.retainedRetryOperation(original))
                        AgentToolResult(original.callId, ToolResultContent.Text("No call allowance"), true, errorCode = code, dispatched = false, toolCallBudgetExhausted = true)
                    }
                    assertEquals(0, current.dispatchedCount())
                    if (compact) current.compact()
                    val restored = ToolBatchCheckpoint(file, "accepted-task")
                    restored.prepareExplicitBudgetRetry()
                    val snapshot = ToolBatchCheckpoint(file, "accepted-task").recoverySnapshot()
                    assertEquals(0, snapshot.dispatchedCount)
                    assertEquals(1, snapshot.queuedCount)
                    assertEquals(listOf(original), snapshot.pending)
                    assertTrue(snapshot.pendingDispatchedIds.isEmpty())
                }
                val admitted = ToolBatchCheckpoint(file, "accepted-task")
                admitted.execute(original, replayableRead = true) {
                    assertEquals(null, admitted.retainedRetryOperation(original))
                    AgentToolResult(original.callId, ToolResultContent.Text("First execution"), false)
                }
                assertEquals(1, ToolBatchCheckpoint(file, "accepted-task").dispatchedCount())
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun originalReadRetryBindingRejectsChangedArgumentsAndReplacementOperations() = runBlocking {
        val checkpoint = ToolBatchCheckpoint(null, "accepted-task")
        val original = call("original-read")
        checkpoint.enqueue(listOf(original))
        checkpoint.execute(original, replayableRead = true) {
            checkpoint.retainRetryOperation(original, original.arguments, "a".repeat(64))
            assertTrue(runCatching { checkpoint.retainRetryOperation(original, original.arguments, "b".repeat(64)) }.isFailure)
            assertTrue(
                runCatching { checkpoint.retainedRetryOperation(original.copy(arguments = buildJsonObject { put("path", "different.kt") })) }.exceptionOrNull() is GitHubRetryAllowanceExhausted
            )
            assertEquals("a".repeat(64), checkpoint.retainedRetryOperation(original))
            AgentToolResult(original.callId, ToolResultContent.Text("Observed original read"), false)
        }
        Unit
    }

    @Test fun legacyInterruptedReadWithoutRetryBindingCannotCreateANewAllowance() = runBlocking {
        val directory = Files.createTempDirectory("legacy-unbound-read").toFile()
        try {
            val file = directory.resolve("batch.json")
            val checkpoint = ToolBatchCheckpoint(file, "accepted-task")
            val original = call("unbound-original-read")
            val ledger = GitHubRetryAllowance(checkpoint.retryStorageFile, checkpoint.taskBinding) { 1_000L }
            checkpoint.enqueue(listOf(original))
            val interrupted = runCatching {
                checkpoint.execute(original, replayableRead = true) {
                    val scope = ledger.operation("legacy-operation", 60_000)
                    repeat(3) { scope.claim("/contents") }
                    throw CancellationException("Interrupted before older code retained a retry binding")
                }
            }
            assertTrue(interrupted.exceptionOrNull() is CancellationException)
            assertTrue(requireNotNull(checkpoint.retryStorageFile).delete())
            val reopened = ToolBatchCheckpoint(file, "accepted-task")
            var physicalRequests = 0
            val refused = runCatching {
                reopened.execute(original, replayableRead = true) {
                    val root = reopened.retainedRetryOperation(original)
                    val restoredLedger = GitHubRetryAllowance(reopened.retryStorageFile, reopened.taskBinding) { 2_000L }
                    val scope = if (root != null) restoredLedger.resumeOperation(root, 60_000) else restoredLedger.operation("legacy-operation", 60_000)
                    scope.claim("/contents")
                    physicalRequests++
                    AgentToolResult(original.callId, ToolResultContent.Text("Unexpectedly reopened read"), false)
                }
            }
            assertTrue(refused.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertEquals(0, physicalRequests)
            assertFalse(requireNotNull(reopened.retryStorageFile).exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun memoryOnlyCheckpointRetainsCompletedReceiptsWithoutAFileIdentity() = runBlocking {
        val checkpoint = ToolBatchCheckpoint(null, "memory-task")
        val read = call("memory-read")
        checkpoint.enqueue(listOf(read))
        checkpoint.execute(read) { AgentToolResult(read.callId, ToolResultContent.Text("retained"), false) }
        checkpoint.finish()
        val restored = checkpoint.recoverySnapshot()
        assertEquals(1, restored.completedCount)
        assertEquals(1, restored.dispatchedCount)
        assertTrue(restored.pending.isEmpty())
        assertTrue(checkpoint.execute(read) { error("Completed RAM receipt must be reused") }.sharedResult)
        assertEquals(0L, checkpoint.storageWork()["disk_reads"])
        assertEquals(0L, checkpoint.storageWork()["snapshot_writes"])
    }

    @Test fun fortyResultsUseOneSnapshotAndRestoreWithoutRepeatingAnyDispatch() = runBlocking {
        val directory = Files.createTempDirectory("incremental-tool-batch").toFile()
        try {
            val file = File(directory, "batch.json")
            val checkpoint = ToolBatchCheckpoint(file, "task-and-authority")
            val calls = (1..40).map { call("source-$it") }
            checkpoint.enqueue(calls)
            val originalSnapshot = file.readBytes()
            for (call in calls) checkpoint.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("source ${call.callId} ".repeat(150)), false) }
            checkpoint.finish()
            assertTrue(originalSnapshot.contentEquals(file.readBytes()))
            assertEquals(1L, checkpoint.storageWork()["snapshot_writes"])
            assertEquals(81L, checkpoint.storageWork()["transition_writes"])
            assertEquals(0L, checkpoint.storageWork()["disk_reads"])
            val reopened = ToolBatchCheckpoint(file, "task-and-authority")
            val restored = reopened.recoverySnapshot()
            assertEquals(40, restored.completedCount)
            assertEquals(40, restored.dispatchedCount)
            assertTrue(restored.pending.isEmpty())
            for (call in calls) {
                val result = reopened.execute(call) { error("A completed invocation cannot dispatch again") }
                assertTrue(result.sharedResult)
                assertEquals("source ${call.callId} ".repeat(150), (result.content as ToolResultContent.Text).text)
            }
            assertEquals(1L, reopened.storageWork()["disk_reads"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun legacySnapshotsMigrateWithoutReopeningAnUnknownWrite() = runBlocking {
        for (version in listOf(1, 2)) {
            val directory = Files.createTempDirectory("legacy-tool-journal").toFile()
            try {
                val file = File(directory, "batch.json")
                file.writeText("""{"binding":"legacy","schemaVersion":$version,"pending":["write"],"entries":{"write":{"call":{"id":"write","name":"github_write","arguments":{}},"started":true}}}""")
                val checkpoint = ToolBatchCheckpoint(file, "legacy")
                val write = ProviderEvent.ToolCall("write", "github_write", JsonObject(emptyMap()))
                assertEquals("TOOL_OUTCOME_UNKNOWN", checkpoint.execute(write) { error("Unknown legacy mutations cannot repeat") }.errorCode)
                checkpoint.finish()
                assertEquals(JsonPrimitive(3), Json.parseToJsonElement(file.readText()).jsonObject["schemaVersion"])
                val reopened = ToolBatchCheckpoint(file, "legacy")
                assertEquals(1, reopened.recoverySnapshot().unknownCount)
                assertEquals("TOOL_OUTCOME_UNKNOWN", reopened.execute(write) { error("Migration cannot grant dispatch") }.errorCode)
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun periodicSnapshotsBoundJournalReplayWithoutLosingPriorReceipts() = runBlocking {
        val directory = Files.createTempDirectory("rotating-tool-batch").toFile()
        try {
            val file = File(directory, "batch.json")
            val checkpoint = ToolBatchCheckpoint(file, "authority")
            val calls = (1..90).map { call("source-$it") }
            checkpoint.enqueue(calls)
            calls.forEach { call -> checkpoint.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("retained ${call.callId}"), false) } }
            assertEquals(2L, checkpoint.storageWork()["snapshot_writes"])
            val savedSequence = Json.parseToJsonElement(file.readText()).jsonObject.getValue("journalSequence")
            assertEquals(JsonPrimitive(128), savedSequence)
            val restored = ToolBatchCheckpoint(file, "authority").recoverySnapshot()
            assertEquals(90, restored.completedCount)
            assertEquals(calls, restored.completedExchanges.single().calls)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun durableClaimSurvivesLostResponseAndMissingCommittedTailFailsClosed() = runBlocking {
        val directory = Files.createTempDirectory("unknown-tool-journal").toFile()
        try {
            val file = File(directory, "batch.json")
            val checkpoint = ToolBatchCheckpoint(file, "authority")
            val write = call("write").copy(name = "github_write", originalInvocation = null, originalInvocationFingerprint = null)
            checkpoint.enqueue(listOf(write))
            var dispatches = 0
            assertTrue(
                runCatching {
                    checkpoint.execute(write) {
                        dispatches++
                        throw java.io.IOException("Lost remote write response")
                    }
                }.isFailure
            )
            val restarted = ToolBatchCheckpoint(file, "authority")
            assertEquals(
                "TOOL_OUTCOME_UNKNOWN",
                restarted.execute(write) {
                    dispatches++
                    error("Unknown write repeated")
                }.errorCode
            )
            assertEquals(1, dispatches)
            File(file.path + ".journal").writeBytes(byteArrayOf())
            assertTrue(
                runCatching {
                    ToolBatchCheckpoint(file, "authority").execute(write) {
                        dispatches++
                        error("Missing claim repeated")
                    }
                }.isFailure
            )
            assertEquals(1, dispatches)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun independentInstancesMergeTransitionsAndCompactionRetainsProtectedDelivery() = runBlocking {
        val directory = Files.createTempDirectory("shared-tool-journal").toFile()
        try {
            val file = File(directory, "batch.json")
            val first = ToolBatchCheckpoint(file, "authority")
            val second = ToolBatchCheckpoint(file, "authority")
            val calls = listOf(call("first"), call("second"))
            first.enqueue(calls)
            assertEquals(2, second.pending().size)
            listOf(first, second).mapIndexed { index, checkpoint ->
                async { checkpoint.execute(calls[index]) { AgentToolResult(calls[index].callId, ToolResultContent.Text("exact ${calls[index].callId}"), false) } }
            }.awaitAll()
            val completed = first.recoverySnapshot().completedExchanges
            val proof = ToolResultDeliveryProof.capture(completed.flatMap { it.results })
            first.markConsumed(proof.keys, proof)
            second.compact()
            val receipts = GitHubProviderReplayEvidence.receipts(completed)
            val digest = requireNotNull(GitHubProviderReplayEvidence.journalDigest(receipts))
            val reopened = ToolBatchCheckpoint(file, "authority", expectedProviderJournalDigest = digest)
            assertEquals(proof, reopened.recoverySnapshot().deliveredResultDigests)
            assertEquals(0L, File(file.path + ".journal").length())
            assertTrue(runCatching { ToolBatchCheckpoint(file, "another-authority").recoverySnapshot() }.isFailure)
            val snapshot = Json.parseToJsonElement(file.readText()).jsonObject
            val entries = snapshot.getValue("entries").jsonObject
            val entry = entries.getValue("first").jsonObject
            val result = entry.getValue("result").jsonObject
            file.writeText(JsonObject(snapshot + ("entries" to JsonObject(entries + ("first" to JsonObject(entry + ("result" to JsonObject(result + ("body" to JsonPrimitive("changed source"))))))))).toString())
            assertTrue(runCatching { ToolBatchCheckpoint(file, "authority", expectedProviderJournalDigest = digest).recoverySnapshot() }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun deletingChatFencesExistingInstancesAndDeletesJournalAndRetrySiblings() = runBlocking {
        val directory = Files.createTempDirectory("delete-tool-journal").toFile()
        try {
            val checkpoint = ToolBatchCheckpoint.forTurn(directory, 7, "authority", true)
            checkpoint.enqueue(listOf(call("first")))
            val retry = requireNotNull(checkpoint.retryStorageFile)
            listOf(retry, File(retry.path + ".new"), File(retry.path + ".bak")).forEach { it.writeText("retained retry allowance") }
            ToolBatchCheckpoint.deleteChat(directory, 7)
            assertTrue(File(directory, "tool-batches/7").listFiles().orEmpty().isEmpty())
            assertTrue(runCatching { checkpoint.pending() }.isFailure)
            assertFalse(retry.exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
