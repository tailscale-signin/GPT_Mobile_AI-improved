package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.presentation.ui.chat.diagnosticExportSummary
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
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

class DiagnosticEvidencePreflightTest {
    private fun capture(vararg stages: DiagnosticCaptureStage, check: (File, DiagnosticCaptureResult, JsonObject) -> Unit) {
        val directory = Files.createTempDirectory("preflight").toFile()
        try {
            val result = runBlocking { StagedDiagnosticCapture.capture(directory, "preflight", stages.toList(), DiagnosticCaptureOptions(minimumHeadroomBytes = 0)) }
            assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
            check(directory, result, result.manifest.getValue("exportPreflight").jsonObject)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun JsonObject.section(key: String) = getValue(key).jsonObject
    private fun JsonObject.counts(key: String) = section(key).section("counts")
    private suspend fun DiagnosticStageSink.line(text: String) = record(buildJsonObject { put("line", text) }.toString())

    @Test fun allStagesCompleteCannotHideSuppressionOrProveZeroCalls() {
        capture(
            DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true) { sink ->
                sink.note("""{"kind":"log_capture_metadata","trackingEnabled":true,"droppedCriticalRecords":12,"capturedAtMillis":123}""")
                repeat(233) { sink.line("FAILED · contentOmitted=true · diagnosticOmissionReason=PRESSURE_EMERGENCY") }
            },
            DiagnosticCaptureStage("recent_logs", "recent-app-logs.jsonl") { sink ->
                repeat(1553) { sink.line("[diagnostic content omitted]") }
            },
            DiagnosticCaptureStage("invocations", "invocations.jsonl") { sink ->
                sink.note("""{"kind":"database_capture_coverage","table":"model_invocations","expectedRows":0,"emittedRows":0,"availability":"EMPTY"}""")
            }
        ) { directory, result, report ->
            assertTrue(result.complete)
            assertTrue(result.retryRecommended)
            assertEquals(JsonPrimitive(100), result.manifest["captureCompletionPercent"])
            assertEquals(JsonPrimitive("NEW_CAPTURE_REQUIRED"), result.manifest["recoveryAction"])
            assertEquals(JsonPrimitive(false), report["historyComplete"])
            assertEquals(JsonPrimitive(233), report.counts("criticalLogs")["suppressedRecords"])
            assertEquals(JsonPrimitive(233), report.counts("criticalLogs").section("suppressionReasons")["PRESSURE_EMERGENCY"])
            assertEquals(JsonPrimitive(12), report.counts("criticalLogs")["criticalDropsAtCapture"])
            assertEquals(JsonPrimitive(1553), report.counts("recentLogs")["suppressedRecords"])
            assertEquals(JsonPrimitive("NO_RETAINED_INVOCATIONS"), report.section("invocations")["state"])
            assertEquals(JsonNull, report["totalModelCalls"])
            assertNull(StagedDiagnosticCapture.findResumableSession(directory, "preflight"))
            val summary = diagnosticExportSummary(result.manifest)
            assertTrue(summary.contains("New capture required"))
            assertTrue(summary.contains("0 readable lines out of 233"))
            assertTrue(summary.contains("No invocation rows"))
            assertFalse(summary.contains("Choose Resume"))
        }
    }

    @Test fun redactionDropsInspectionLimitsAndSuppressionRemainDistinct() {
        capture(
            DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true) { sink ->
                sink.note("""{"kind":"log_capture_metadata","skippedSourceBytes":8192,"failedSourceCount":0}""")
                sink.line("2026-12-19 E/Engine: Corrected")
                sink.line("[private content omitted: redacted export]")
                sink.line("contentOmitted=true · diagnosticOmissionReason=UNKNOWN_SECRET")
                sink.line("x".repeat(40_000))
                sink.record("[".repeat(2000) + "]".repeat(2000))
                sink.record("""{"kind":"diagnostic_record_chunk","content":"[redacted]"}""")
                sink.omit("LOG_SOURCE_WINDOW_LIMIT")
                sink.omit("LOG_RECORD_TRUNCATED", 3)
            },
            DiagnosticCaptureStage("invocations", "invocations.jsonl") { sink ->
                sink.record("""{"table":"model_invocations","fields":{"startedAt":12,"status":"COMPLETED","id":"HIDDEN_ID"}}""")
                sink.note("""{"kind":"database_capture_coverage","table":"model_invocations","expectedRows":1,"emittedRows":1}""")
            }
        ) { _, result, report ->
            assertFalse(result.complete)
            val counts = report.counts("criticalLogs")
            assertEquals(JsonPrimitive(1), counts["readableRecords"])
            assertEquals(JsonPrimitive(8192), counts["skippedSourceBytes"])
            assertEquals(JsonPrimitive(1), counts["suppressedRecords"])
            assertEquals(JsonPrimitive(1), counts["recordsWithRedaction"])
            assertEquals(JsonPrimitive(1), counts["uninspectedChunks"])
            assertEquals(JsonPrimitive(2), counts["overInspectionLimit"])
            assertEquals(JsonPrimitive(3), report.section("criticalLogs")["truncatedRecords"])
            assertEquals(JsonPrimitive(true), report.section("criticalLogs")["retentionWindowLimited"])
            assertEquals(JsonPrimitive(1), report.counts("invocations")["readableRecords"])
            assertFalse(report.toString().contains("UNKNOWN_SECRET"))
            assertFalse(report.toString().contains("HIDDEN_ID"))
        }
    }

    @Test fun disabledRecorderIsDistinctFromUnavailableInvocationSource() {
        capture(
            DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true) { sink ->
                sink.note("""{"kind":"log_capture_metadata","trackingEnabled":false}""")
            },
            DiagnosticCaptureStage("invocations", "invocations.jsonl") { sink ->
                sink.note("""{"kind":"database_capture_coverage","table":"model_invocations","availability":"UNAVAILABLE"}""")
            }
        ) { _, _, report ->
            assertEquals(JsonPrimitive("RECORDING_DISABLED_AT_CAPTURE"), report.section("criticalLogs")["state"])
            assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), report.section("invocations")["state"])
            assertEquals(JsonNull, report.counts("invocations")["expectedRetainedRows"])
        }
    }

    @Test fun changedCountsCannotPassVerificationWithUnchangedStageDigest() {
        capture(DiagnosticCaptureStage("critical_logs", "critical-app-logs.jsonl", critical = true) { it.line("Readable observation") }) { directory, result, _ ->
            val changed = File(directory, "changed.zip")
            ZipFile(result.file).use { input ->
                ZipOutputStream(changed.outputStream()).use { output ->
                    input.entries().asSequence().forEach { entry ->
                        output.putNextEntry(ZipEntry(entry.name))
                        val data = input.getInputStream(entry).reader().readText()
                        output.write(data.replace("\"readableRecords\":1", "\"readableRecords\":9").toByteArray())
                        output.closeEntry()
                    }
                }
            }
            assertEquals("DIAGNOSTIC_READABILITY_MISMATCH", runCatching { StagedDiagnosticCapture.verify(changed) }.exceptionOrNull()?.message)
        }
    }
}
