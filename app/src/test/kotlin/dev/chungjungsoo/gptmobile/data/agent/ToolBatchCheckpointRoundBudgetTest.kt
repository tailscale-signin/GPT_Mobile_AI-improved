package dev.chungjungsoo.gptmobile.data.agent

import java.io.File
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
class ToolBatchCheckpointRoundBudgetTest {
    @Test fun missingSnapshotAfterRotationCannotResetUnsettledDispatchOrRoundDebt() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-missing-snapshot").toFile()
        val file = File(directory, "checkpoint.json")
        try {
            val checkpoint = ToolBatchCheckpoint(file, "task")
            val call = ProviderEvent.ToolCall("original-write", "github_commit", JsonObject(emptyMap()))
            checkpoint.enqueue(listOf(call))
            assertTrue(runCatching { checkpoint.execute(call) { error("Process stopped after dispatch") } }.isFailure)
            checkpoint.recordLoopRound("accepted-run", 7)
            checkpoint.compact()
            val journal = File(file.path + ".journal")
            val head = File(journal.path + ".head")
            val retainedHead = head.readBytes()
            val retainedSnapshot = file.readBytes()
            assertEquals(0L, journal.length())
            val intact = ToolBatchCheckpoint(file, "task")
            assertEquals(listOf(call), intact.recoverySnapshot().unsettledCalls)
            assertEquals(7, intact.loopRounds("accepted-run"))
            assertTrue(file.delete())
            val restarted = ToolBatchCheckpoint(file, "task")
            assertTrue(runCatching { restarted.recoverySnapshot() }.isFailure)
            assertTrue(runCatching { restarted.loopRounds("accepted-run") }.isFailure)
            assertTrue(runCatching { restarted.enqueue(listOf(call)) }.isFailure)
            assertTrue(runCatching { restarted.recordLoopRound("accepted-run", 1) }.isFailure)
            var dispatches = 0
            assertTrue(
                runCatching {
                    restarted.execute(call) {
                        dispatches++
                        AgentToolResult(call.callId, ToolResultContent.Text("Must not execute"), false)
                    }
                }.isFailure
            )
            assertEquals(0, dispatches)
            assertFalse(file.exists())
            assertEquals(0L, journal.length())
            assertTrue(retainedHead.contentEquals(head.readBytes()))
            file.writeBytes(retainedSnapshot)
            val restored = ToolBatchCheckpoint(file, "task")
            assertEquals(listOf(call), restored.recoverySnapshot().unsettledCalls)
            assertEquals(7, restored.loopRounds("accepted-run"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun orphanedAtomicJournalMarkersCannotInitializeAnEmptyCheckpoint() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-orphaned-journal").toFile()
        try {
            for (suffix in listOf(".journal", ".journal.bak", ".journal.new", ".journal.head", ".journal.head.bak", ".journal.head.new")) {
                val file = File(directory, "checkpoint${suffix.replace('.', '-')}.json")
                val marker = File(file.path + suffix)
                val retained = if (suffix == ".journal") byteArrayOf() else "retained checkpoint marker".toByteArray()
                marker.writeBytes(retained)
                val checkpoint = ToolBatchCheckpoint(file, "task")
                assertTrue(suffix, runCatching { checkpoint.recoverySnapshot() }.isFailure)
                assertTrue(suffix, runCatching { checkpoint.recordLoopRound("accepted-run", 1) }.isFailure)
                assertFalse(suffix, file.exists())
                assertTrue(suffix, retained.contentEquals(marker.readBytes()))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun loopDeltaSurvivesAutomaticSnapshotRotationWithoutLosingUnknownDispatch() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-loop-rotation").toFile()
        val file = File(directory, "checkpoint.json")
        try {
            val checkpoint = ToolBatchCheckpoint(file, "task")
            val call = ProviderEvent.ToolCall("write", "github_commit", JsonObject(emptyMap()))
            checkpoint.enqueue(listOf(call))
            assertTrue(runCatching { checkpoint.execute(call) { error("Process stopped after dispatch") } }.isFailure)
            for (round in 1..130) checkpoint.recordLoopRound("accepted-run", round)
            assertTrue(requireNotNull(checkpoint.storageWork()["snapshot_writes"]) >= 2)
            val restored = ToolBatchCheckpoint(file, "task")
            assertEquals(130, restored.loopRounds("accepted-run"))
            assertEquals(listOf(call), restored.recoverySnapshot().unsettledCalls)
            restored.recordLoopRound("accepted-run", 2)
            assertEquals(130, ToolBatchCheckpoint(file, "task").loopRounds("accepted-run"))
            restored.recordLoopRound("new-explicit-run", 1)
            assertEquals(1, ToolBatchCheckpoint(file, "task").loopRounds("new-explicit-run"))
            assertEquals(listOf(call), ToolBatchCheckpoint(file, "task").recoverySnapshot().unsettledCalls)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun acceptedRunKeepsMaximumChargedRoundAcrossJournalRestarts() = runBlocking {
        val file = File.createTempFile("github-loop-budget", ".json").apply { delete() }
        try {
            val checkpoint = ToolBatchCheckpoint(file, "task")
            checkpoint.recordLoopRound("accepted-run", 3)
            val restored = ToolBatchCheckpoint(file, "task")
            assertEquals(3, restored.loopRounds("accepted-run"))
            listOf(1, 5, 4).map { count -> async { ToolBatchCheckpoint(file, "task").recordLoopRound("accepted-run", count) } }.awaitAll()
            assertEquals(5, ToolBatchCheckpoint(file, "task").loopRounds("accepted-run"))
            assertEquals(0, restored.loopRounds("new-explicit-run"))
            restored.recordLoopRound("new-explicit-run", 1)
            assertEquals(1, ToolBatchCheckpoint(file, "task").loopRounds("new-explicit-run"))
            assertEquals(0, checkpoint.loopRounds("accepted-run"))
        } finally {
            file.delete()
        }
    }

    @Test fun chargingALoopKeepsTheSettledToolJournalIdentity() = runBlocking {
        val file = File.createTempFile("github-loop-receipts", ".json").apply { delete() }
        try {
            val checkpoint = ToolBatchCheckpoint(file, "task")
            val call = ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap())).captureProviderInvocation()
            checkpoint.enqueue(listOf(call))
            checkpoint.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text("Confirmed source"), false) }
            val digest = GitHubProviderReplayEvidence.journalDigest(checkpoint.providerWaitReceipts())
            assertTrue(digest != null)
            checkpoint.recordLoopRound("accepted-run", 7)
            val restored = ToolBatchCheckpoint(file, "task", expectedProviderJournalDigest = digest)
            assertEquals(7, restored.loopRounds("accepted-run"))
            assertEquals(digest, GitHubProviderReplayEvidence.journalDigest(restored.providerWaitReceipts()))
        } finally {
            file.delete()
        }
    }

    @Test fun legacyJournalHasNoLoopGrantAndMalformedCountersAreRejected() = runBlocking {
        val file = File.createTempFile("github-loop-invalid", ".json").apply { delete() }
        try {
            val checkpoint = ToolBatchCheckpoint(file, "task")
            assertTrue(runCatching { checkpoint.recordLoopRound("", 1) }.isFailure)
            assertTrue(runCatching { checkpoint.recordLoopRound("accepted-run", -1) }.isFailure)
            assertTrue(runCatching { checkpoint.loopRounds(" ") }.isFailure)
            checkpoint.recordLoopRound("accepted-run", 2)
            val saved = Json.parseToJsonElement(file.readText()).jsonObject
            file.writeText(JsonObject(saved - "loopOwner" - "loopRoundsUsed").toString())
            assertEquals(0, ToolBatchCheckpoint(file, "task").loopRounds("accepted-run"))
            for (changed in listOf(
                saved + ("loopRoundsUsed" to JsonPrimitive(-1)),
                saved + ("loopOwner" to JsonPrimitive("")),
                saved - "loopOwner"
            )) {
                file.writeText(JsonObject(changed).toString())
                assertTrue(runCatching { ToolBatchCheckpoint(file, "task").loopRounds("accepted-run") }.isFailure)
            }
        } finally {
            file.delete()
        }
    }
}
