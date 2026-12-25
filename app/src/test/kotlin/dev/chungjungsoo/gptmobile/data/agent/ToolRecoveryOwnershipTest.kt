package dev.chungjungsoo.gptmobile.data.agent

import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolRecoveryOwnershipTest {
    private fun call(id: String = "read") = ProviderEvent.ToolCall(id, "read_source", JsonObject(emptyMap()))
    private fun success(id: String) = AgentToolResult(id, ToolResultContent.Text("retained evidence"), false)

    @Test fun nativeReadReasonsSurviveQueuedCompletedAndCompactedCheckpoints() = runBlocking {
        val directory = Files.createTempDirectory("saved-read-reason").toFile()
        try {
            for (reason in listOf("FIRST_READ", "ISSUED_UNREAD_RANGE", "ADVANCED_DELIVERED_RANGE", "ALREADY_DELIVERED_RANGE", "EXPLICIT_REREAD", "FAILED_DELIVERY", "CHANGED_REPRESENTATION")) {
                val file = directory.resolve("$reason.json")
                val owner = ToolBatchCheckpoint(file, "accepted-run")
                val read = call().copy(localReadReason = reason).captureProviderInvocation()
                owner.enqueue(listOf(read))
                assertEquals(read, ToolBatchCheckpoint(file, "accepted-run").recoverySnapshot().pending.single())
                var dispatches = 0
                val result = owner.execute(read, replayableRead = true) {
                    dispatches++
                    success(read.callId)
                }
                assertFalse(result.isError)
                owner.compact()
                val restored = ToolBatchCheckpoint(file, "accepted-run")
                val exchange = restored.recoverySnapshot().completedExchanges.single()
                assertEquals(read, exchange.calls.single())
                assertEquals(reason, exchange.calls.single().localReadReason)
                assertTrue(restored.execute(read, replayableRead = true) { error("Completed saved read was dispatched again") }.sharedResult)
                assertEquals(1, dispatches)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun changedNativeReadReasonCannotReplaceTheEnqueuedCallIdentity() = runBlocking {
        val owner = ToolBatchCheckpoint(null, "accepted-run")
        val read = call().copy(localReadReason = "ISSUED_UNREAD_RANGE")
        owner.enqueue(listOf(read))
        var dispatches = 0
        val failure = runCatching {
            owner.execute(read.copy(localReadReason = "EXPLICIT_REREAD"), replayableRead = true) {
                dispatches++
                success(read.callId)
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(0, dispatches)
        assertEquals(read, owner.recoverySnapshot().pending.single())
        assertEquals(0, owner.dispatchedCount())
        owner.execute(read, replayableRead = true) {
            dispatches++
            success(read.callId)
        }
        assertEquals(1, dispatches)
    }

    @Test fun capabilityWaitCapturesOnlyAnUnstartedTaskUnderTheJournalOwner() = runBlocking {
        val directory = Files.createTempDirectory("capability-wait").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val empty = requireNotNull(owner.capabilityWaitCheckpointIfUnstarted())
            assertTrue(owner.matchesMemoryWait(empty))
            val call = call()
            owner.enqueue(listOf(call))
            assertNull(owner.capabilityWaitCheckpointIfUnstarted())
            assertFalse(owner.matchesMemoryWait(empty))
            owner.execute(call, replayableRead = true) { success(call.callId) }
            assertNull(ToolBatchCheckpoint(file, "accepted-run").capabilityWaitCheckpointIfUnstarted())
            owner.finish()
            assertNull(owner.capabilityWaitCheckpointIfUnstarted())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun concurrentCheckpointOwnersDispatchOneReadAndRestoreItsResult() = runBlocking {
        val directory = Files.createTempDirectory("claim-owner").toFile()
        try {
            val file = directory.resolve("tool.json")
            val first = ToolBatchCheckpoint(file, "accepted-run")
            val second = ToolBatchCheckpoint(file, "accepted-run")
            val call = call()
            first.enqueue(listOf(call))
            var dispatches = 0
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val running = async {
                first.execute(call, replayableRead = true) {
                    dispatches++
                    entered.complete(Unit)
                    release.await()
                    success(call.callId)
                }
            }
            withTimeout(2_000) { entered.await() }
            val duplicate = second.execute(call, replayableRead = true) {
                dispatches++
                success(call.callId)
            }
            assertEquals("TOOL_EXECUTION_IN_PROGRESS", duplicate.errorCode)
            assertFalse(duplicate.dispatched)
            release.complete(Unit)
            val result = running.await()
            assertFalse(result.isError)
            val restored = ToolBatchCheckpoint(file, "accepted-run").execute(call, replayableRead = true) { error("settled result was replayed") }
            assertEquals("retained evidence", (restored.content as ToolResultContent.Text).text)
            assertEquals(1, dispatches)
            assertEquals(result.executionReceipt?.get("attempt_hash"), restored.executionReceipt?.get("attempt_hash"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun interruptedReadRetainsOriginalClaimAndAdvancesAttemptFence() = runBlocking {
        val directory = Files.createTempDirectory("claim-retry").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val call = call()
            owner.enqueue(listOf(call))
            val entered = CompletableDeferred<Unit>()
            val first = launch {
                owner.execute(call, replayableRead = true) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
            withTimeout(2_000) { entered.await() }
            first.cancelAndJoin()
            val retryEntered = CompletableDeferred<Unit>()
            val retryRelease = CompletableDeferred<Unit>()
            var retryDispatches = 0
            val retry = async {
                ToolBatchCheckpoint(file, "accepted-run").execute(call, replayableRead = true) {
                    retryDispatches++
                    retryEntered.complete(Unit)
                    retryRelease.await()
                    success(call.callId)
                }
            }
            withTimeout(2_000) { retryEntered.await() }
            val concurrent = ToolBatchCheckpoint(file, "accepted-run").execute(call, replayableRead = true) {
                retryDispatches++
                success(call.callId)
            }
            assertEquals("TOOL_EXECUTION_IN_PROGRESS", concurrent.errorCode)
            retryRelease.complete(Unit)
            val result = retry.await()
            assertEquals(1, retryDispatches)
            val receipt = requireNotNull(result.executionReceipt)
            assertEquals(JsonPrimitive(2), receipt["attempt_sequence"])
            assertEquals(receipt["original_attempt_hash"], receipt["parent_attempt_hash"])
            assertNotEquals(receipt["original_attempt_hash"], receipt["attempt_hash"])
            assertEquals(1, ToolBatchCheckpoint(file, "accepted-run").recoverySnapshot().dispatchedCount)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun interruptedMutationNeverReplaysAndLocalRefusalKeepsOriginalIdentity() = runBlocking {
        val directory = Files.createTempDirectory("claim-write").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val call = call("write")
            owner.enqueue(listOf(call))
            var count = 0
            val entered = CompletableDeferred<Unit>()
            val first = launch {
                owner.execute(call) {
                    count++
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
            withTimeout(2_000) { entered.await() }
            first.cancelAndJoin()
            val resumed = ToolBatchCheckpoint(file, "accepted-run")
            val refusal = resumed.execute(call) {
                count++
                success(call.callId)
            }
            assertEquals("TOOL_OUTCOME_UNKNOWN", refusal.errorCode)
            assertFalse(refusal.dispatched)
            assertEquals(1, count)
            assertNotNull(refusal.executionReceipt?.get("original_attempt_hash"))
            assertNotEquals(refusal.executionReceipt?.get("original_attempt_hash"), refusal.executionReceipt?.get("attempt_hash"))
            assertFalse(resumed.hasSettledAnswerEvidence())
            assertFalse(resumed.tryReserveAnswerSynthesis("accepted-run"))
            assertEquals(1, resumed.recoverySnapshot().unknownCount)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun interruptedOperationCannotBecomeReplayableThroughChangedEffectExecutorOrObjective() = runBlocking {
        val directory = Files.createTempDirectory("bound-attempt").toFile()
        try {
            val task = "a".repeat(64)
            val schema = "b".repeat(64)
            for (initialRead in listOf(true, false)) {
                val target = directory.resolve("tool-$initialRead.json")
                val owner = ToolBatchCheckpoint(target, "accepted")
                val request = call("sensitive")
                owner.enqueue(listOf(request))
                val entered = CompletableDeferred<Unit>()
                val first = launch {
                    owner.executeAdmitted(request, initialRead, task, schema) {
                        entered.complete(Unit)
                        awaitCancellation()
                    }
                }
                withTimeout(2_000) { entered.await() }
                first.cancelAndJoin()
                owner.compact()
                val restored = ToolBatchCheckpoint(target, "accepted")
                for ((objective, contract) in listOf(task to task, schema to schema, null to null)) {
                    val blocked = restored.executeAdmitted(request, true, objective, contract) { error("changed binding dispatched") }
                    assertFalse(blocked.dispatched)
                    assertEquals("TOOL_OUTCOME_UNKNOWN", blocked.errorCode)
                    assertTrue(ToolReconciliationEvidence.requiresReconciliation(blocked))
                }
                val last = restored.executeAdmitted(request, true, task, schema) {
                    assertTrue("A write must never become a read", initialRead)
                    success(request.callId)
                }
                assertEquals(initialRead, last.dispatched)
                assertEquals(initialRead, last.executionReceipt?.containsKey("admission_digest"))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun answerSynthesisReservationSurvivesNewOwnerAndCompaction() = runBlocking {
        val directory = Files.createTempDirectory("answer-reservation").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val call = call()
            assertFalse(owner.hasSettledAnswerEvidence())
            owner.enqueue(listOf(call))
            assertFalse(owner.tryReserveAnswerSynthesis("accepted-run"))
            owner.execute(call, replayableRead = true) { success(call.callId) }
            assertTrue(owner.hasSettledAnswerEvidence())
            assertTrue(owner.tryReserveAnswerSynthesis("accepted-run"))
            assertFalse(ToolBatchCheckpoint(file, "accepted-run").tryReserveAnswerSynthesis("accepted-run"))
            owner.compact()
            assertFalse(ToolBatchCheckpoint(file, "accepted-run").tryReserveAnswerSynthesis("accepted-run"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun legacyVersionsKeepUnknownOperationsAndRoundDebtWhenUpgraded() = runBlocking {
        val directory = Files.createTempDirectory("legacy-debt").toFile()
        try {
            for (version in 1..3) {
                val file = directory.resolve("legacy-$version.json")
                val digest = combinedDigest("tool-journal:accepted-run")
                if (version == 3) DurableTransitionJournal(directory.resolve("legacy-$version.json.journal")).initialize(DurableTransitionJournal.Position(0, digest))
                file.writeText("""{"binding":"accepted-run","schemaVersion":$version,"journalDigest":"$digest","loopOwner":"accepted-run","loopRoundsUsed":6,"pending":["read"],"entries":{"read":{"call":{"id":"read","name":"read_source","arguments":{}},"started":true}}}""")
                val owner = ToolBatchCheckpoint(file, "accepted-run")
                assertEquals(6, owner.loopRounds("accepted-run"))
                owner.recordLoopRound("accepted-run", 7)
                val restored = ToolBatchCheckpoint(file, "accepted-run")
                assertEquals(7, restored.loopRounds("accepted-run"))
                assertEquals(1, restored.recoverySnapshot().dispatchedCount)
                assertEquals(1, restored.recoverySnapshot().unknownCount)
                assertEquals("TOOL_OUTCOME_UNKNOWN", restored.execute(call()) { error("legacy mutation replay") }.errorCode)
                assertFalse(restored.tryReserveAnswerSynthesis("accepted-run"))
                assertTrue(file.readText().contains("\"schemaVersion\":4"))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun laterUnsentReceiptCannotReplaceSavedUnknownWriteOrItsDebt() = runBlocking {
        val directory = Files.createTempDirectory("unknown-receipt").toFile()
        try {
            val file = directory.resolve("tool.json")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val call = call("write")
            owner.enqueue(listOf(call))
            val unknown = owner.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("response lost"), true, errorCode = "DISPATCH_OUTCOME_UNKNOWN") }
            owner.complete(call, ToolResultEnvelope.error(call.callId, "AUTH_REQUIRED", "locally refused"))
            val restored = ToolBatchCheckpoint(file, "accepted-run")
            val receipt = restored.execute(call) { error("unknown write replay") }
            assertEquals("DISPATCH_OUTCOME_UNKNOWN", receipt.errorCode)
            assertEquals(unknown.executionReceipt?.get("original_attempt_hash"), receipt.executionReceipt?.get("original_attempt_hash"))
            assertEquals(1, restored.recoverySnapshot().dispatchedCount)
            assertEquals(1, restored.recoverySnapshot().unknownCount)
            assertFalse(restored.tryReserveAnswerSynthesis("accepted-run"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun legacyUnknownClaimRemainsUnknownAndNewerSchemaIsNeverDowngraded() = runBlocking {
        val directory = Files.createTempDirectory("claim-migration").toFile()
        try {
            val file = directory.resolve("tool.json")
            file.writeText("""{"binding":"accepted-run","schemaVersion":2,"pending":["read"],"entries":{"read":{"call":{"id":"read","name":"read_source","arguments":{}},"started":true}}}""")
            val owner = ToolBatchCheckpoint(file, "accepted-run")
            val refused = owner.execute(call()) { error("legacy unknown write replayed") }
            assertEquals("TOOL_OUTCOME_UNKNOWN", refused.errorCode)
            assertNull(refused.executionReceipt?.get("original_attempt_hash"))
            assertFalse(owner.tryReserveAnswerSynthesis("accepted-run"))
            val newer = directory.resolve("future.json")
            val bytes = """{"binding":"accepted-run","schemaVersion":99,"answerSynthesisOwners":["accepted-run"]}"""
            newer.writeText(bytes)
            try {
                ToolBatchCheckpoint(newer, "accepted-run").tryReserveAnswerSynthesis("accepted-run")
                fail("future schema accepted")
            } catch (_: IllegalArgumentException) { }
            assertEquals(bytes, newer.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun restartKeepsFailedSearchSeparateFromUnsettledMutationWithoutReplay() = runBlocking {
        val directory = Files.createTempDirectory("search-restart").toFile()
        try {
            val file = directory.resolve("receipts.json")
            val journal = ToolBatchCheckpoint(file, "owner")
            val read = call("read")
            val write = call("write").copy(name = "update_issue")
            journal.enqueue(listOf(read, write))
            for (item in listOf(read, write)) {
                journal.execute(item) {
                    val failure = ToolResultEnvelope.error(item.callId, "TIMEOUT_OUTCOME_UNKNOWN", "timed out", dispatched = true)
                    ObservedExecutionOutcome.attach(failure, if (item === read) ToolOperationEffect.READ_ONLY else ToolOperationEffect.MUTATION)
                }
            }
            journal.compact()
            val reopened = ToolBatchCheckpoint(file, "owner")
            val snapshot = reopened.recoverySnapshot()
            assertEquals(listOf("write"), snapshot.unsettledCalls.map { it.callId })
            assertEquals(1, snapshot.failedCount)
            assertEquals(0, snapshot.completedCount)
            assertTrue(reopened.execute(read) { error("no redispatch") }.isError)
            assertTrue(reopened.execute(write) { error("no redispatch") }.isError)
        } finally {
            directory.deleteRecursively()
        }
    }
}
