package dev.chungjungsoo.gptmobile.data.agent

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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
