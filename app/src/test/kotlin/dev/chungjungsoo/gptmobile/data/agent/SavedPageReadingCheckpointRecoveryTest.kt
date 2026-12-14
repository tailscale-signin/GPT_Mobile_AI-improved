package dev.chungjungsoo.gptmobile.data.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SavedPageReadingCheckpointRecoveryTest {
    private val call = ProviderEvent.ToolCall("retained-read", "github_read", buildJsonObject { put("path", "README.md") }).captureProviderInvocation()
    private val body = "A complete retained source body with its original evidence and limitations."
    private val job = ToolBatchJobContext("Read exact source", "RESEARCH", "owner/repo", "main", "a".repeat(40))

    private suspend fun invalidNotes(file: File): Pair<JsonObject, String> {
        val checkpoint = ToolBatchCheckpoint(file, "accepted-scope", job)
        checkpoint.enqueue(listOf(call))
        checkpoint.execute(call) { AgentToolResult(call.callId, ToolResultContent.Text(body), false) }
        val digest = ReplayUtf8.observe(body).sha256
        val sources = JsonObject(
            mapOf(
                call.callId to buildJsonObject {
                    put("invocation_sha256", ToolHandoffReceipt.fingerprint(call))
                    put("body_sha256", digest)
                }
            )
        )
        assertTrue(checkpoint.markConsumed(setOf(call.callId), mapOf(call.callId to digest), SavedPageReading.append(null, sources, "A valid derived note.")))
        checkpoint.recordLoopRound("accepted-run", 7)
        assertTrue(checkpoint.tryReserveAnswerSynthesis("accepted-run"))
        val providerProof = GitHubProviderReplayEvidence.journalDigest(GitHubProviderReplayEvidence.receipts(checkpoint.recoverySnapshot().completedExchanges))
        checkpoint.compact()
        val before = Json.parseToJsonElement(file.readText()).jsonObject
        val invalid = SavedPageReading.append(null, sources, "界".repeat(600))
        val changed = JsonObject(before + ("savedPageReading" to invalid))
        file.writeText(changed.toString())
        return changed to requireNotNull(providerProof) { "Fixture must retain a provider journal digest" }
    }

    @Test fun oversizedNotesArePrivatelyQuarantinedWithoutResettingReceiptsOrReplayingCalls() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("reading-recovery").toFile()
        try {
            val file = File(directory, "checkpoint.json")
            val (before, providerProof) = invalidNotes(file)
            val recovered = ToolBatchCheckpoint(file, "accepted-scope", job, expectedProviderJournalDigest = providerProof)
            val snapshot = recovered.recoverySnapshot()
            assertNull(snapshot.savedPageReading)
            assertEquals(listOf("NOTE_CAPACITY_EXCEEDED"), snapshot.savedPageReadingRecovery?.reasons)
            assertEquals(setOf(call.callId), snapshot.savedPageReadingRecovery?.authorizedSourceIds)
            assertEquals(setOf(call.callId), snapshot.consumedCallIds)
            assertEquals(mapOf(call.callId to ReplayUtf8.observe(body).sha256), snapshot.deliveredResultDigests)
            assertEquals(1, snapshot.dispatchedCount)
            assertEquals(7, recovered.loopRounds("accepted-run"))
            assertFalse(recovered.tryReserveAnswerSynthesis("accepted-run"))
            val replay = recovered.execute(call) { error("Consumed calls must never dispatch during note recovery") }
            assertEquals(body, (replay.content as ToolResultContent.Text).text)
            recovered.compact()
            val after = Json.parseToJsonElement(file.readText()).jsonObject
            for (field in listOf("entries", "pending", "batches", "jobContext", "consumedCallIds", "deliveredResultDigests", "loopRoundsUsed", "answerSynthesisOwners")) {
                assertEquals(field, before[field], after[field])
            }
            assertEquals(JsonNull, after["savedPageReading"])
            assertEquals(before["savedPageReading"], after["quarantinedReading"]?.jsonObject?.get("original"))
            val again = ToolBatchCheckpoint(file, "accepted-scope", job, expectedProviderJournalDigest = providerProof).recoverySnapshot()
            assertEquals(snapshot.savedPageReadingRecovery, again.savedPageReadingRecovery)
            assertEquals(snapshot.deliveredResultDigests, again.deliveredResultDigests)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun changedAuthorityOrRawBodyFailsBeforeAnyDerivedNoteRecovery() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("reading-authority").toFile()
        try {
            val file = File(directory, "checkpoint.json")
            val (before, providerProof) = invalidNotes(file)
            val originalBytes = file.readText()
            assertTrue(runCatching { ToolBatchCheckpoint(file, "different-scope", job).recoverySnapshot() }.isFailure)
            assertEquals(originalBytes, file.readText())
            assertTrue(runCatching { ToolBatchCheckpoint(file, "accepted-scope", job.copy(objective = "Different task")).recoverySnapshot() }.isFailure)
            assertEquals(originalBytes, file.readText())
            val entries = before.getValue("entries").jsonObject
            val entry = entries.getValue(call.callId).jsonObject
            val result = entry.getValue("result").jsonObject
            val changedEntry = JsonObject(entry + ("result" to JsonObject(result + ("body" to JsonPrimitive("Changed source body")))))
            file.writeText(JsonObject(before + ("entries" to JsonObject(entries + (call.callId to changedEntry)))).toString())
            val failure = runCatching { ToolBatchCheckpoint(file, "accepted-scope", job, expectedProviderJournalDigest = providerProof).recoverySnapshot() }.exceptionOrNull()
            assertTrue(failure is ProviderRecoveryFailure)
            assertTrue(Json.parseToJsonElement(file.readText()).jsonObject["quarantinedReading"] in setOf(null, JsonNull))
        } finally {
            directory.deleteRecursively()
        }
    }
}
