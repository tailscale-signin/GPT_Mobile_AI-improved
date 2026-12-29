package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Inspect only bounded, already-redacted archive records in the stage digest pass.
 * No original log, exception, identifier or arbitrary reason enters the summary.
 */
internal class DiagnosticEvidencePreflight private constructor(private val invocation: Boolean) {
    private val line = ByteArray(32 * 1024)
    private var size = 0
    private var oversized = false
    private var inspected = 0L
    private var readable = 0L
    private var suppressed = 0L
    private var redactions = 0L
    private var unreadable = 0L
    private var chunks = 0L
    private var overflow = 0L
    private var metadata = 0L
    private var tracking: Boolean? = null
    private var dropped: Long? = null
    private var criticalDropped: Long? = null
    private var observedAt: Long? = null
    private var skippedSourceBytes: Long? = null
    private var failedSources: Long? = null
    private var expectedRows: Long? = null
    private var emittedRows: Long? = null
    private var sourceUnavailable = false
    private val reasons = sortedMapOf<String, Long>()

    fun append(buffer: ByteArray, start: Int, end: Int, complete: Boolean) {
        val length = end - start
        if (length > line.size - size) oversized = true
        if (!oversized) {
            buffer.copyInto(line, size, start, end)
            size += length
        }
        if (!complete) return
        try {
            if (oversized) {
                overflow++
            } else {
                val record = try {
                    val text = line.decodeToString(0, size, throwOnInvalidSequence = true)
                    // A retained legacy record can contain untrusted nested JSON.
                    if (!boundedNesting(text)) {
                        overflow++
                        return
                    }
                    Json.parseToJsonElement(text) as? JsonObject
                } catch (_: java.nio.charset.CharacterCodingException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
                when {
                    record == null -> unreadable++
                    record.text("kind") == "diagnostic_stage_reference" -> Unit
                    record.text("kind") == "diagnostic_record_chunk" -> chunks++
                    invocation -> invocation(record)
                    record.text("kind") == "log_capture_metadata" -> {
                        tracking = (record["trackingEnabled"] as? JsonPrimitive)?.booleanOrNull
                        dropped = record.count("droppedRecords")
                        criticalDropped = record.count("droppedCriticalRecords")
                        observedAt = record.count("capturedAtMillis")
                        skippedSourceBytes = record.count("skippedSourceBytes")
                        failedSources = record.count("failedSourceCount")
                    }
                    else -> log(record.text("line"))
                }
            }
        } finally {
            line.fill(0, 0, size)
            size = 0
            oversized = false
        }
    }

    private fun boundedNesting(text: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in text) {
            when {
                escaped -> escaped = false
                quoted && character == '\\' -> escaped = true
                character == '"' -> quoted = !quoted
                !quoted && (character == '{' || character == '[') -> if (++depth > 32) return false
                !quoted && (character == '}' || character == ']') -> depth--
            }
        }
        return true
    }

    private fun invocation(record: JsonObject) {
        if (record.text("table") != "model_invocations") {
            unreadable++
            return
        }
        if (record.text("kind") == "database_capture_coverage") {
            expectedRows = record.count("expectedRows")
            emittedRows = record.count("emittedRows")
            sourceUnavailable = record.text("availability") == "UNAVAILABLE"
            return
        }
        val fields = record["fields"] as? JsonObject
        inspected++
        if (fields != null && fields.count("startedAt") != null && fields.text("status")?.matches(status) == true) readable++ else unreadable++
    }

    private fun log(text: String?) {
        inspected++
        if (text.isNullOrBlank()) {
            unreadable++
            return
        }
        val reason = omission.find(text)?.groupValues?.get(1)
        val omitted = reason != null ||
            text.contains("[diagnostic content omitted]") ||
            text.contains("DIAGNOSTIC_CONTENT_OMITTED") ||
            text.contains("contentOmitted=true") ||
            text.contains("[oversized diagnostic message omitted]") ||
            text.contains("\"contentOmitted\":true")
        if (text.contains("[redacted]") || text.contains("[private content omitted:") || text.contains("[private payload redacted]")) redactions++
        if (omitted) {
            suppressed++
            val code = reason?.takeIf { it in safeReasons } ?: "UNSPECIFIED"
            reasons[code] = (reasons[code] ?: 0L) + 1L
            if (text.contains("contentOmitted=true") && text.contains(" · ")) metadata++
        } else if (text.endsWith("[private content omitted: redacted export]") || text.endsWith("[redacted]") || text.endsWith("[private payload redacted]")) {
            unreadable++
        } else {
            readable++
        }
    }

    fun counts() = buildJsonObject {
        put("inspectedRecords", inspected)
        put("readableRecords", readable)
        put("unreadableRecords", unreadable)
        put("uninspectedChunks", chunks)
        put("overInspectionLimit", overflow)
        if (invocation) {
            put("expectedRetainedRows", expectedRows?.let(::JsonPrimitive) ?: JsonNull)
            put("exportedRetainedRows", emittedRows?.let(::JsonPrimitive) ?: JsonNull)
            put("sourceUnavailable", sourceUnavailable)
        } else {
            put("suppressedRecords", suppressed)
            put("suppressedWithMetadata", metadata)
            put("suppressionReasons", JsonObject(reasons.mapValues { JsonPrimitive(it.value) }))
            put("recordsWithRedaction", redactions)
            put("trackingEnabledAtCapture", tracking?.let(::JsonPrimitive) ?: JsonNull)
            put("counterObservedAtMillis", observedAt?.let(::JsonPrimitive) ?: JsonNull)
            put("recorderDropsAtCapture", dropped?.let(::JsonPrimitive) ?: JsonNull)
            put("criticalDropsAtCapture", criticalDropped?.let(::JsonPrimitive) ?: JsonNull)
            put("skippedSourceBytes", skippedSourceBytes?.let(::JsonPrimitive) ?: JsonNull)
            put("failedSourceCount", failedSources?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    companion object {
        private const val CRITICAL = "critical-app-logs.jsonl"
        private const val RECENT = "recent-app-logs.jsonl"
        private const val INVOCATIONS = "invocations.jsonl"
        private val status = Regex("[A-Za-z][A-Za-z_]{1,63}")
        private val omission = Regex("""diagnosticOmissionReason=([A-Z_]{1,48})\b""")
        private val safeReasons = setOf(
            "PRESSURE_CONSTRAINED", "PRESSURE_EMERGENCY", "PRODUCER_BUSY", "INPUT_CHARACTERS", "INPUT_BYTES",
            "TRAVERSAL_CHARACTERS", "TRAVERSAL_BYTES", "NODE_LIMIT", "DEPTH_LIMIT", "OUTPUT_CHARACTERS", "OUTPUT_BYTES",
            "JSON_INCOMPLETE", "JSON_INVALID", "SERIALIZATION_UNAVAILABLE", "PROCESSING_EXCEPTION",
            "LINKAGE_UNAVAILABLE", "SOURCE_CONTENT_OMITTED", "SOURCE_TRUNCATED", "RECORDING_RESERVE"
        )
        fun forFile(name: String?): DiagnosticEvidencePreflight? = when (name) {
            CRITICAL, RECENT -> DiagnosticEvidencePreflight(false)
            INVOCATIONS -> DiagnosticEvidencePreflight(true)
            else -> null
        }

        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.count(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0L }

        private fun section(row: JsonObject?): JsonObject {
            val counts = row?.get("readability") as? JsonObject ?: return buildJsonObject { put("state", "NOT_INSPECTED") }
            val omissions = row["omissions"] as? JsonObject
            val invocation = row.text("fileName") == INVOCATIONS
            val readable = counts.count("readableRecords") ?: 0L
            val state = when {
                row["sourceReference"] is JsonObject -> "REFERENCED"
                row["collectionCompleted"] != JsonPrimitive(true) -> "COLLECTION_INCOMPLETE"
                counts["sourceUnavailable"] == JsonPrimitive(true) -> "SOURCE_UNAVAILABLE"
                readable > 0 -> "READABLE"
                (counts.count("uninspectedChunks") ?: 0) > 0 || (counts.count("overInspectionLimit") ?: 0) > 0 -> "INSPECTION_INCOMPLETE"
                row["continuedFrom"] is JsonObject -> "CHECK_EARLIER_PART"
                invocation && counts.count("expectedRetainedRows") == 0L -> "NO_RETAINED_INVOCATIONS"
                invocation -> "NO_READABLE_INVOCATIONS"
                (counts.count("suppressedRecords") ?: 0) > 0 -> "CONTENT_SUPPRESSED"
                (counts.count("recordsWithRedaction") ?: 0) > 0 -> "CONTENT_REDACTED"
                counts["trackingEnabledAtCapture"] == JsonPrimitive(false) || omissions?.containsKey("TRACKING_DISABLED_NO_RETAINED_LOGS") == true -> "RECORDING_DISABLED_AT_CAPTURE"
                (counts.count("failedSourceCount") ?: 0) > 0 -> "SOURCE_UNAVAILABLE"
                (counts.count("unreadableRecords") ?: 0) > 0 -> "UNREADABLE_RECORDS"
                row.text("fileName") == CRITICAL &&
                    row["expectedEmpty"] == JsonPrimitive(true) &&
                    counts["trackingEnabledAtCapture"] == JsonPrimitive(true) &&
                    counts.count("criticalDropsAtCapture") == 0L -> "NO_RETAINED_CRITICAL_LOGS"
                else -> "NO_RETAINED_LOGS"
            }
            return buildJsonObject {
                put("state", state)
                put("counts", counts)
                put("retentionWindowLimited", omissions?.containsKey("LOG_SOURCE_WINDOW_LIMIT") == true)
                put("truncatedRecords", omissions?.count("LOG_RECORD_TRUNCATED") ?: 0L)
            }
        }

        fun summary(stages: List<JsonObject>): JsonObject? {
            if (stages.none { it["readability"] is JsonObject }) return null
            fun inspect(file: String) = section(stages.singleOrNull { it.text("fileName") == file })
            val critical = inspect(CRITICAL)
            val recent = inspect(RECENT)
            val calls = inspect(INVOCATIONS)
            val reasons = listOfNotNull(
                critical.text("state")?.takeIf { it in missingLogStates }?.let { "CRITICAL_$it" },
                recent.text("state")?.takeIf { it in missingLogStates }?.let { "RECENT_$it" },
                calls.text("state")?.takeIf { it in setOf("NO_RETAINED_INVOCATIONS", "NO_READABLE_INVOCATIONS", "SOURCE_UNAVAILABLE") }
            )
            return buildJsonObject {
                put("schema", "diagnostics.readability.v1")
                put("scope", "Redacted records in this archive part. Chunks and oversized records are unassessed. Recorder drop counters may overlap across sections.")
                put("historyComplete", false)
                put("counterClock", "UNIX_EPOCH_MILLISECONDS")
                put("invocationBasis", "Readability requires observed status and start time. Model calls and network logging cannot be inferred from retained rows.")
                put("newCaptureRequired", reasons.isNotEmpty())
                put("reasons", JsonArray(reasons.map(::JsonPrimitive)))
                put("criticalLogs", critical)
                put("recentLogs", recent)
                put("invocations", calls)
                put("totalModelCalls", JsonNull)
                put("executionTimeRecordingPolicy", "UNKNOWN_FROM_EXPORT")
            }
        }

        private val missingLogStates = setOf("CONTENT_SUPPRESSED", "RECORDING_DISABLED_AT_CAPTURE", "NO_RETAINED_LOGS", "UNREADABLE_RECORDS")
    }
}
