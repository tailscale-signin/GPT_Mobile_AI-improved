package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueReportBatchTest {
    private fun report(index: Int = 0) = IssueReport(
        UUID.randomUUID().toString(), "debug", "0.9.66.19", 153, "42aec14", "16", 36, "Fixture",
        feature = if (index % 2 == 0) "chat" else "gateway", errorCode = if (index % 2 == 0) "NETWORK_TIMEOUT" else "APP_ERROR"
    )

    @Test fun twelveIncidentsBecomeOneImmutableManifestWithDistinctCausalEvidence() {
        val originals = List(12, ::report)
        val snapshot = IssueReportBatch.snapshot(originals, 1_800_000_000_000)
        val batch = requireNotNull(snapshot.report.batch)
        assertEquals(12, batch.incidents.size)
        assertEquals(12, batch.occurrenceCount)
        assertEquals(originals.map { it.reportId }, batch.incidents.map { it.reportId })
        assertTrue(batch.incidents.all { it.complete })
        assertTrue(snapshot.valid())
        assertTrue(snapshot.report.approvedPayload().encodeToByteArray().size <= 8192)
        assertEquals(1, Regex("\"device\"").findAll(snapshot.report.approvedPayload()).count())
        val approved = snapshot.report.approvedPayload()
        val later = IssueReportBatch.snapshot(originals + report(12), 1_800_000_001_000)
        assertNotEquals(snapshot.report.reportId, later.report.reportId)
        assertEquals(approved, snapshot.report.approvedPayload())
        assertEquals(snapshot, IssueReport.json.decodeFromString(IssueReportBatchSnapshot.serializer(), snapshot.exportPayload()))
    }

    @Test fun fullIncidentExportSurvivesWireCompactionWithoutDroppingAnyMember() {
        val originals = List(24) { index ->
            report(index).copy(frames = List(8) { "dev.chungjungsoo.gptmobile." + "LongSymbol".repeat(10) + ".call:1234" })
        }
        val snapshot = IssueReportBatch.snapshot(originals, 1_800_000_000_000)
        assertTrue(snapshot.report.approvedPayload().encodeToByteArray().size <= 8192)
        assertEquals(originals, snapshot.originals)
        val batch = requireNotNull(snapshot.report.batch)
        assertEquals(24, batch.incidents.size)
        assertTrue(batch.incidents.any { !it.complete })
        batch.incidents.zip(originals).forEach { (member, original) ->
            assertEquals(IssueReportBatch.sha256(original.approvedPayload()), member.payloadSha256)
        }
        assertTrue(snapshot.valid())
    }

    @Test fun changedCompleteEvidenceCannotKeepTheOriginalDigestOrMixInManualText() {
        val snapshot = IssueReportBatch.snapshot(listOf(report(), report(1)), 1_800_000_000_000)
        val batch = requireNotNull(snapshot.report.batch)
        val changed = batch.incidents.first().copy(detail = JsonObject(mapOf("errorType" to JsonPrimitive("DifferentFailure"))))
        assertThrows(IllegalArgumentException::class.java) { snapshot.report.copy(batch = batch.copy(incidents = listOf(changed, batch.incidents.last()))).approvedPayload() }
        assertThrows(IllegalArgumentException::class.java) { IssueReportBatch.snapshot(listOf(report().copy(source = "manual"), report(1)), 1_800_000_000_000) }
        assertThrows(IllegalArgumentException::class.java) { snapshot.report.copy(batch = null).approvedPayload() }
    }

    @Test fun quietWindowExtendsForBurstButContinuousErrorsStopAtFifteenSeconds() {
        val window = IssueReportBurstWindow()
        val pending = mutableListOf(report())
        window.observe(pending, 1_000)
        assertEquals(2_000L, window.remainingMillis(1_000))
        for (second in 2L..15L) {
            pending += report(second.toInt())
            window.observe(pending, second * 1_000)
            assertNull(window.snapshot(second * 1_000))
        }
        val frozen = requireNotNull(window.snapshot(16_000))
        assertEquals(15, frozen.originals.size)
        window.reset()
        assertNull(window.snapshot(20_000))
        window.observe(listOf(report()), 20_000)
        assertNull(window.snapshot(21_999))
        assertEquals("debug", window.snapshot(22_000)?.report?.source)
    }

    @Test fun singleErrorRetainsLegacyPayloadAndGroupedCountsKeepFirstAndLastObservation() {
        val original = report()
        assertEquals(original, IssueReportBatch.snapshot(listOf(original), 10_000).report)
        val context = IssueReportContext.fromFields("CODE_ONLY", occurredAtMillis = 1_000)
        val grouped = original.copy(context = context)
        val snapshot = IssueReportBatch.snapshot(listOf(grouped, report(1)), 2_000)
        assertEquals(1_000L, snapshot.report.batch?.firstObservedMillis)
        assertEquals(2_000L, snapshot.report.batch?.lastObservedMillis)
        assertTrue(snapshot.valid())
    }

    @Test fun causalRunAndJobJoinsAreReservedAcrossTheWholeBurstBeforeFullCapsules() {
        val originals = List(12) { index ->
            report(index).copy(context = IssueReportContext.fromFields("CODE_ONLY", mapOf("run_id" to "run-$index", "job_id" to "job-$index"), 1_800_000_000_000 + index))
        }
        val snapshot = IssueReportBatch.snapshot(originals, 1_800_000_000_012)
        val batch = requireNotNull(snapshot.report.batch)
        batch.incidents.zip(originals).forEach { (member, original) ->
            assertEquals(original.context?.runIdHash, member.correlations["runIdHash"])
            assertEquals(original.context?.jobIdHash, member.correlations["jobIdHash"])
        }
        assertTrue(snapshot.report.approvedPayload().encodeToByteArray().size <= 8192)
        assertFalse(snapshot.report.approvedPayload().contains("run-0"))
    }
}
