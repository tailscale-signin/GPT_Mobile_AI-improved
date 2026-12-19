package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticCaptureRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun failureEnvelopeSurvivesBeforeCacheReleaseAndExpensiveReadWaitsForRecoveredHeadroom() = runBlocking {
        var headroom = 8L * 1024 * 1024
        val order = mutableListOf<String>()
        val result = StagedDiagnosticCapture.capture(
            temporary.newFolder(),
            "cache-recovery",
            listOf(
                DiagnosticCaptureStage("history", "history.jsonl") { sink ->
                    order += "history"
                    assertEquals(1, sink.sourcePageSize)
                    sink.record("{\"history\":true}")
                },
                DiagnosticCaptureStage("failure", "failure.jsonl", critical = true, lowMemorySafe = true) { sink ->
                    order += "failure"
                    sink.record("{\"failure\":true}")
                }
            ),
            DiagnosticCaptureOptions(
                reducedMemory = true,
                minimumHeadroomBytes = 16L * 1024 * 1024,
                memorySampler = { memory(headroom) },
                releaseOptionalCaches = {
                    order += "release"
                    headroom = 32L * 1024 * 1024
                }
            )
        )
        assertEquals(listOf("failure", "release", "history"), order)
        assertTrue(result.complete)
        val history = (result.manifest["stages"] as JsonArray).map { it.jsonObject }.single { it["id"] == JsonPrimitive("history") }
        assertEquals(JsonPrimitive(true), history["heapPressureRetry"])
        assertEquals(JsonPrimitive(16L * 1024 * 1024), history["retryRequiredHeadroomBytes"])
        assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
    }

    @Test fun unsuccessfulCacheReleaseCannotLoseCriticalEvidenceOrAdmitAnExpensiveRead() = runBlocking {
        var expensiveReads = 0
        var releases = 0
        val result = StagedDiagnosticCapture.capture(
            temporary.newFolder(),
            "cache-still-constrained",
            listOf(
                DiagnosticCaptureStage("failure", "failure.jsonl", critical = true) { it.record("{\"failure\":true}") },
                DiagnosticCaptureStage("history", "history.jsonl") { expensiveReads++ }
            ),
            DiagnosticCaptureOptions(
                minimumHeadroomBytes = 16L * 1024 * 1024,
                memorySampler = { memory(8L * 1024 * 1024) },
                releaseOptionalCaches = {
                    releases++
                    error("optional cache owner unavailable")
                }
            )
        )
        assertEquals(1, releases)
        assertEquals(0, expensiveReads)
        assertEquals(1L, result.usefulRecords)
        assertFalse(result.complete)
        assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
    }

    @Test fun unrecoveredPressureParksLaterCollectorsAndResumesTheirOriginalCursors() = runBlocking {
        val directory = temporary.newFolder()
        var constrained = false
        var deferHistory = true
        var laterReads = 0
        val starts = mutableListOf<Int>()
        val history = DiagnosticCaptureStage("history", "history.jsonl", resumableRecords = true) { sink ->
            val after = sink.resumeCursor?.get("after")?.jsonPrimitive?.content?.toInt() ?: 0
            starts += after
            for (row in after + 1..2) {
                sink.record("{\"row\":$row}")
                sink.checkpoint(buildJsonObject { put("after", row) })
                if (row == 1 && deferHistory) {
                    constrained = true
                    sink.checkBudget()
                }
            }
        }
        val stages = listOf(
            DiagnosticCaptureStage("failure", "failure.jsonl", critical = true) { it.record("{\"failure\":true}") },
            history,
            DiagnosticCaptureStage("later", "later.jsonl", resumableRecords = true) { sink ->
                laterReads++
                sink.record("{\"later\":true}")
                sink.checkpoint(buildJsonObject { put("after", 1) })
            }
        )
        val options = DiagnosticCaptureOptions(
            minimumHeadroomBytes = 16L * 1024 * 1024,
            memorySampler = { memory(if (constrained) 8L * 1024 * 1024 else 32L * 1024 * 1024) }
        )
        val partial = StagedDiagnosticCapture.capture(directory, "parked-history", stages, options)
        val parked = (partial.manifest["stages"] as JsonArray).map { it.jsonObject }.single { it["id"] == JsonPrimitive("later") }
        assertEquals(0, laterReads)
        assertEquals(listOf(0), starts)
        assertEquals(JsonPrimitive("PARTIAL"), parked["status"])
        assertEquals(JsonPrimitive("WAITING_MEMORY"), parked["collectionDisposition"])
        assertEquals(JsonPrimitive("history"), parked["parkedAfterStage"])
        assertEquals(JsonPrimitive(false), parked["collectorInvoked"])
        assertEquals(JsonNull, parked["errorClass"])
        assertEquals(JsonPrimitive(true), partial.manifest["collectionParkedForMemory"])
        assertEquals(partial.manifest, StagedDiagnosticCapture.verify(partial.file))
        constrained = false
        deferHistory = false
        val resumed = StagedDiagnosticCapture.capture(directory, "parked-history", stages, options, partial.sessionId)
        assertTrue(resumed.complete)
        assertEquals(listOf(0, 1), starts)
        assertEquals(1, laterReads)
        ZipFile(resumed.file).use { archive ->
            val rows = archive.getInputStream(archive.getEntry("history.jsonl")).bufferedReader().use { it.readLines() }
            assertEquals(listOf("{\"row\":2}"), rows)
        }
        assertEquals(resumed.manifest, StagedDiagnosticCapture.verify(resumed.file))
    }

    @Test fun committedIncidentPreambleSurvivesDeferralBeforeAnyDatabaseTableWasRead() = runBlocking {
        var constrained = false
        val boundary = buildJsonObject {
            put("schema", 1)
            put("section", "latest_state")
            put("chatId", 7)
            put("tables", JsonObject(emptyMap()))
        }
        val result = StagedDiagnosticCapture.capture(
            temporary.newFolder(),
            "incident-preamble",
            listOf(
                DiagnosticCaptureStage("latest_state", "latest-state.jsonl", critical = true, resumableRecords = true, refreshOnResume = true) { sink ->
                    sink.record("{\"kind\":\"diagnostic_incident_envelope\",\"run_id\":\"terminal\"}")
                    sink.checkpoint(boundary)
                    constrained = true
                    sink.checkBudget()
                }
            ),
            DiagnosticCaptureOptions(memorySampler = { memory(if (constrained) 128 * 1024 else 32L * 1024 * 1024) })
        )
        assertFalse(result.complete)
        assertEquals(1L, result.usefulRecords)
        val stage = (result.manifest["stages"] as JsonArray).single().jsonObject
        assertEquals(boundary, stage["cursor"])
        assertEquals(JsonPrimitive("PARTIAL"), stage["status"])
        ZipFile(result.file).use { archive ->
            val rows = archive.getInputStream(archive.getEntry("latest-state.jsonl")).bufferedReader().use { it.readLines() }
            assertEquals(listOf("{\"kind\":\"diagnostic_incident_envelope\",\"run_id\":\"terminal\"}"), rows)
        }
        assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
    }

    private fun memory(headroom: Long) = DiagnosticExportMemory(1, 64L * 1024 * 1024, 64L * 1024 * 1024, 64L * 1024 * 1024 - headroom, headroom)
}
