package dev.chungjungsoo.gptmobile.data.diagnostics

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Hash only bounded immutable sanitized copies; timestamps name the counter observation boundary. */
internal fun diagnosticSnapshotMetadata(snapshot: DiagnosticLogSnapshot, exportedAtMillis: Long, exportEpoch: Long?, exportDropped: Long, exportCriticalDropped: Long): JsonObject = buildJsonObject {
    put("schema", "gptmobile.diagnostic-snapshot.v1")
    put("kind", "diagnostic_snapshot")
    put("countAsIssue", false)
    put("snapshotId", snapshot.snapshotId)
    put("captureEpoch", snapshot.captureEpoch)
    put("exportCounterEpoch", exportEpoch)
    put("capturedAtMillis", snapshot.capturedAtMillis)
    put("exportCounterObservedAtMillis", exportedAtMillis)
    put("captureDroppedRecords", snapshot.droppedRecords)
    put("captureDroppedCriticalRecords", snapshot.droppedCriticalRecords)
    put("exportDroppedRecords", exportDropped)
    put("exportDroppedCriticalRecords", exportCriticalDropped)
    val sameEpoch = snapshot.captureEpoch != null && snapshot.captureEpoch == exportEpoch
    put("counterEpochsMatch", sameEpoch)
    put("droppedAfterCapture", (exportDropped - snapshot.droppedRecords).coerceAtLeast(0).takeIf { sameEpoch })
    put("criticalDroppedAfterCapture", (exportCriticalDropped - snapshot.droppedCriticalRecords).coerceAtLeast(0).takeIf { sameEpoch })
    put("trackingEnabledAtCapture", snapshot.trackingEnabled)
    put("retainedSourceOccurrences", snapshot.recordCount)
    put("snapshotBytes", snapshot.byteCount)
    put("failedSources", snapshot.sourceFailures.size)
    put("hashScope", "IMMUTABLE_SANITIZED_SNAPSHOT_SOURCE")
    put("processingBudgetDomain", "DIAGNOSTIC_PROCESSING")
    put("processingCounterScope", "PROCESS_LIFETIME_GATE_REFUSALS_NOT_DISTINCT_RECORDS")
    put("processingRejectionsAtExport", JsonObject(DiagnosticProcessingBudget.admission.rejectionCounts().mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
    put("criticalMetadataRejectionsAtExport", JsonObject(DiagnosticProcessingBudget.criticalMetadataAdmission.rejectionCounts().mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
    put(
        "sources",
        JsonArray(
            snapshot.sources.take(4).map { source ->
                buildJsonObject {
                    put("source", source.name.takeIf { it in setOf("current.log", "previous.log", "critical.log", "critical-previous.log") } ?: "unknown")
                    put("recordCount", source.recordCount)
                    put("byteCount", source.byteCount)
                    put("firstSourceLine", 1L.takeIf { source.recordCount > 0 })
                    put("lastSourceLine", source.recordCount.takeIf { it > 0 })
                    put("skippedSourceBytes", source.skippedSourceBytes)
                    put("truncatedRecords", source.truncatedRecords)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var failure = false
                    try {
                        source.file.inputStream().use { input ->
                            val buffer = ByteArray(DiagnosticLogFiles.BUFFER_BYTES)
                            var remaining = source.byteCount.coerceAtMost(2 * DiagnosticLogFiles.RECENT_FILE_BYTES)
                            while (remaining > 0) {
                                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                if (read < 0) {
                                    failure = true
                                    break
                                }
                                digest.update(buffer, 0, read)
                                remaining -= read
                            }
                            if (input.read() != -1 || source.byteCount > 2 * DiagnosticLogFiles.RECENT_FILE_BYTES) failure = true
                        }
                    } catch (_: java.io.IOException) {
                        failure = true
                    }
                    put("sha256", if (failure) null else digest.digest().joinToString("") { byte -> "%02x".format(byte) })
                    put("hashCoverage", if (failure) "UNAVAILABLE" else "COMPLETE_CAPTURED_SOURCE")
                }
            }
        )
    )
    put("sourceListCoverage", if (snapshot.sources.size <= 4) "COMPLETE" else "BOUNDED")
}
