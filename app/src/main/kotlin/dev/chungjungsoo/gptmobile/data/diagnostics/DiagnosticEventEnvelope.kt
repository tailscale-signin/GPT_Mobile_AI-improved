package dev.chungjungsoo.gptmobile.data.diagnostics

import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Fixed-size metadata survives optional payload processing. It never copies a free-form message. */
internal class DiagnosticEventEnvelope private constructor(
    private val identity: String?,
    private val parent: String?,
    private val incident: String?,
    private val incidentOutcome: String?,
    private val incidentRoot: Boolean,
    private val duplicate: Boolean,
    private val sequence: Int,
    private val source: String,
    private val sourceLine: Long?,
    private val at: Long?,
    private val exportedAt: Long?,
    private val tag: String?,
    private val event: String?,
    private val fields: Map<String, String>,
    private val inputLength: Int,
    private val originalLength: Long?,
    private val sourceRecordKind: String,
    val sourceOmitted: Boolean
) {
    fun omitted(reason: DiagnosticProcessingBudget.Reason, counters: DiagnosticProcessingBudget.Counters? = null): String {
        val waiting = fields["waitingForChoice"] == "true" || fields["errorCode"] == "GITHUB_CHOICE_PENDING" || fields["status"] == "WAITING_FOR_USER"
        val failure = when {
            waiting -> false
            tag == "ToolCatalog" && fields["discoveryState"] == "FAILED" -> true
            tag == "Tool" && fields["error"] == "true" -> true
            tag in setOf("Agent", "Model") && event in setOf("RUN_TERMINAL", "INVOCATION_FAILED", "INVOCATION_FINISHED") && fields["status"] in setOf("FAILED", "PARTIAL", "BLOCKED", "EVIDENCE_MISSING") -> true
            event == "PROVIDER_TRANSPORT_TERMINAL" && fields["transport_outcome"] == "FAILED" -> true
            else -> null
        }
        return buildJsonObject {
            put("schema", 7)
            put("kind", "omitted_event")
            put("eventId", identity)
            put("parentEventId", parent)
            put("incidentId", incident ?: identity)
            put("incidentRoot", incidentRoot)
            put("incidentOutcome", incidentOutcome)
            put("duplicate", duplicate)
            put("sequence", sequence)
            put("captureSource", source)
            put("sourceLine", sourceLine)
            put("sourceOccurrenceCount", 1)
            put("sourceRecordKind", sourceRecordKind)
            put("identityCoverage", if (identity == null) "UNAVAILABLE" else "RETAINED_METADATA")
            put("occurredAtMillis", at)
            put("exportedAtMillis", exportedAt)
            put("tag", tag)
            put("eventName", event ?: "DIAGNOSTIC_CONTENT_OMITTED")
            put("runId", fields["runId"] ?: fields["run_id"])
            put("invocationId", fields["invocationId"] ?: fields["invocation_id"])
            put("toolCallId", fields["callId"] ?: fields["toolCallId"])
            put("stage", fields["stage"] ?: fields["failedStage"])
            put("errorCode", fields["errorCode"]?.takeUnless { it == "none" })
            put("observedFailure", failure?.takeUnless { duplicate })
            put("countAsIssue", failure == true && !duplicate && incidentRoot && (incident ?: identity) != null)
            put(
                "classification",
                when {
                    failure == true && !duplicate -> "OBSERVED_FAILURE"
                    failure == false -> "OBSERVED_NON_FAILURE"
                    else -> "UNAVAILABLE"
                }
            )
            put("outcomeCoverage", if (failure != null) "TYPED_METADATA_ONLY" else "UNKNOWN")
            put("dispatchState", if (waiting) "WAITING_FOR_USER" else fields["executionState"] ?: fields["dispatchState"])
            put("dispatched", fields["dispatched"]?.toBooleanStrictOrNull())
            put("contentOmitted", true)
            put("diagnosticProcessing", "OMITTED")
            put("omissionReason", reason.name)
            put("omissionStage", if (sourceOmitted) "BEFORE_EXPORT" else "EXPORT")
            put("sourceOmissionReason", fields["diagnosticOmissionReason"])
            put("inputLength", inputLength)
            put("originalLength", originalLength)
            put("originalLengthKnown", originalLength != null)
            put("sanitizedLength", null as Int?)
            put("retainedLength", null as Int?)
            put("truncatedAtSource", fields["truncatedAtSource"]?.toBooleanStrictOrNull() ?: false)
            put("truncatedAtExport", false)
            put(
                "fields",
                JsonObject(
                    fields.mapValues { (key, value) ->
                        when {
                            key in BOOLEAN_FIELDS -> value.toBooleanStrictOrNull()?.let(::JsonPrimitive) ?: JsonNull
                            key in NUMBER_FIELDS -> value.toLongOrNull()?.let(::JsonPrimitive) ?: JsonNull
                            else -> JsonPrimitive(value)
                        }
                    }
                )
            )
            counters?.let {
                put("remainingNodes", it.remainingNodes)
                put("remainingCharacters", it.remainingCharacters)
                put("remainingBytes", it.remainingBytes)
            }
        }.toString()
    }

    fun compactMessage(reason: DiagnosticProcessingBudget.Reason, originalCharacters: Int): String = buildString {
        append(event ?: "DIAGNOSTIC_CONTENT_OMITTED")
        fields.filterKeys { it != "eventId" && it != "diagnosticOmissionReason" }.forEach { (key, value) ->
            if (length + key.length + value.length + 4 <= COMPACT_CHARACTERS) append(" · $key=$value")
        }
        append(" · contentOmitted=true · diagnosticOmissionReason=${reason.name} · originalLength=$originalCharacters")
    }

    companion object {
        private const val PREFIX_CHARACTERS = 1536
        private const val COMPACT_CHARACTERS = 1024
        private val header = Regex("^(\\S{1,40}) ([VDIWEF])/([A-Za-z][A-Za-z0-9_.-]{0,63}): ")
        private val identifier = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
        private val eventName = Regex("[A-Za-z][A-Za-z0-9_.:-]{0,127}")
        private val BOOLEAN_FIELDS = setOf("providerTransportComplete", "transportConflict", "error", "dispatched", "waitingForChoice", "truncatedAtSource", "http_request_body_completed", "http_response_headers_observed", "http_connection_reused")
        private val IDENTIFIER_FIELDS = setOf("eventId", "runId", "run_id", "invocationId", "invocation_id", "callId", "toolCallId", "processSessionId", "connection", "tool", "physicalAttemptId")
        private val TOKEN_FIELDS = setOf("completionDisposition", "recovery", "stage", "failedStage", "errorCode", "executionState", "dispatchState", "status", "discoveryState", "transport_outcome", "inference_success", "http_last_observed_phase")
        private val NUMBER_FIELDS = setOf("http_request_body_bytes", "elapsedMs", "durationMs", "outputCap", "visibleBytes", "reasoningBytes", "reportedReasoningTokens", "usefulBytes", "seamOffset", "addedCharacters", "httpStatus", "inspectionLimitBytes", "declaredBytes", "inspectedBytes")
        private val PROTOCOL_FIELDS = setOf("http_protocol", "http_tls_version")
        private val typedHeader = Regex("^\\{\\s*\"schema\"\\s*:\\s*\"gptmobile\\.diagnostic-event\\.v1\"\\s*,\\s*\"event\"\\s*:\\s*\"([A-Za-z][A-Za-z0-9_.:-]{0,127})\"\\s*,\\s*\"fields\"\\s*:\\s*\\{")
        private val tags = setOf("Agent", "Model", "Tool", "ToolCatalog", "GitHub", "GitHubToolTrace", "GitHubAcceptance", "GitHubEvidencePhase", "ProtectedCheckpointPhase", "Gateway", "Network", "Provider", "LocalConnection", "LocalRuntimeIncident", "VoiceEngine", "AppCrash", "ProcessExit", "Export", "AndroidBuild", "DiagnosticLogCapture", "Lifecycle", "Application", "Android", "Database", "DiagnosticPhase")

        fun capture(line: String, source: String, duplicate: Boolean, parent: String?, sequence: Int, identity: String?, incident: String?, incidentRoot: Boolean, exportedAt: Long?, sourceLine: Long?, incidentOutcome: String? = null): DiagnosticEventEnvelope {
            val prefix = line.take(PREFIX_CHARACTERS)
            val match = header.find(prefix)
            val values = linkedMapOf<String, String>()
            var event: String? = null
            var sourceLength: Long? = null
            val body = prefix.substring(match?.range?.last?.plus(1) ?: 0)
            for (part in body.split(" · ").take(24)) {
                if (part == DiagnosticProcessingBudget.OMITTED) continue
                // JSON, quoted text and unknown fields are not metadata to recover under pressure.
                if (part.any { it == '{' || it == '[' || it == '"' || it == '\n' || it == '\r' }) break
                val separator = part.indexOf('=')
                if (separator < 0) {
                    if (event == null && eventName.matches(part) && safeDiagnosticMetadataLabel(part)) event = part
                    continue
                }
                val key = part.substring(0, separator)
                val value = part.substring(separator + 1)
                when {
                    key in BOOLEAN_FIELDS && value.toBooleanStrictOrNull() != null -> values[key] = value
                    key in IDENTIFIER_FIELDS && identifier.matches(value) && safeDiagnosticMetadataLabel(value) -> values[key] = value
                    key in TOKEN_FIELDS && identifier.matches(value) && safeDiagnosticMetadataLabel(value) -> values[key] = value
                    key in NUMBER_FIELDS && value.toLongOrNull()?.let { it >= 0 } == true -> values[key] = value
                    key in PROTOCOL_FIELDS && value in diagnosticTransportProtocolLabels -> values[key] = value
                    key == "originalLength" -> sourceLength = value.toLongOrNull()?.takeIf { it >= 0 }
                    key == "diagnosticOmissionReason" && DiagnosticProcessingBudget.Reason.entries.any { it.name == value } -> values[key] = value
                    key == "contentOmitted" -> Unit
                    key in setOf("monoNs", "bootMs", "processId", "processName") -> Unit
                    else -> break
                }
            }
            val typedStart = body.indexOf('{')
            if (typedStart == 0 || typedStart > 0 && body.substring(0, typedStart).endsWith(" · ")) {
                typedMetadata(body.substring(typedStart), values)?.let { event = it }
            }
            val omitted = line.length <= DiagnosticProcessingBudget.MAXIMUM_INPUT_CHARACTERS &&
                (line.endsWith(DiagnosticProcessingBudget.OMITTED) || line.contains("DIAGNOSTIC_CONTENT_OMITTED") || line.contains("diagnosticOmissionReason="))
            val at = match?.groupValues?.get(1)?.let { timestamp ->
                try {
                    Instant.parse(timestamp).toEpochMilli()
                } catch (_: DateTimeParseException) {
                    null
                } catch (_: ArithmeticException) {
                    null
                }
            }
            fun safe(value: String?) = value?.takeIf { identifier.matches(it) && safeDiagnosticMetadataLabel(it) }
            val safeSource = source.takeIf { it in setOf("current.log", "previous.log", "critical.log", "critical-previous.log", "runtime_incident_history", "android_exit_history", "provider_failure", "unknown") } ?: "unknown"
            return DiagnosticEventEnvelope(
                safe(identity) ?: values["eventId"] ?: sourceLine?.takeIf { it > 0 }?.let { "$safeSource:$it" },
                safe(parent), incident?.takeIf { safeDiagnosticMetadataLabel(it, 384) && it.all { char -> char.isLetterOrDigit() && char.code < 128 || char in "_.:-" } }, incidentOutcome?.takeIf { it in setOf("RECOVERED_TOOL_DISCOVERY", "TOOL_DISCOVERY_UNRESOLVED", "RECOVERED_METADATA_READ", "METADATA_RETRY_EXHAUSTED") }, incidentRoot, duplicate, sequence.coerceAtLeast(0), safeSource,
                sourceLine?.takeIf { it > 0 }, at, exportedAt, match?.groupValues?.get(3)?.takeIf { it in tags }, event,
                values, line.length, sourceLength ?: line.length.toLong().takeUnless { omitted },
                when {
                    match != null -> "EVENT"
                    parent != null || sequence > 0 -> "CONTINUATION"
                    else -> "UNKNOWN"
                },
                omitted
            )
        }

        /** Scan a fixed prefix of our ordered typed envelope without constructing its optional JSON tree. */
        private fun typedMetadata(source: String, values: MutableMap<String, String>): String? {
            val header = typedHeader.find(source) ?: return null
            if (!safeDiagnosticMetadataLabel(header.groupValues[1])) return null
            var offset = header.range.last + 1
            fun whitespace() {
                while (offset < source.length && source[offset].isWhitespace()) offset++
            }
            fun string(): Pair<String?, Boolean>? {
                if (offset >= source.length || source[offset++] != '"') return null
                val start = offset
                var escaped = false
                var hasEscape = false
                while (offset < source.length) {
                    val character = source[offset++]
                    if (escaped) {
                        escaped = false
                    } else if (character == '\\') {
                        escaped = true
                        hasEscape = true
                    } else if (character == '"') {
                        return (source.substring(start, offset - 1).takeIf { offset - start - 1 <= 128 && !hasEscape }) to true
                    }
                }
                return null
            }
            repeat(32) {
                whitespace()
                if (offset >= source.length || source[offset] == '}') return header.groupValues[1]
                val key = string()?.first ?: return header.groupValues[1]
                whitespace()
                if (offset >= source.length || source[offset++] != ':') return header.groupValues[1]
                whitespace()
                val quoted = source.getOrNull(offset) == '"'
                val value = if (quoted) {
                    string()?.first
                } else {
                    val start = offset
                    while (offset < source.length && source[offset] !in charArrayOf(',', '}', ' ', '\t', '\r', '\n')) offset++
                    source.substring(start, offset).takeIf { it.length <= 128 && it.none { character -> character in "{}[]\"" } }
                }
                whitespace()
                if (offset >= source.length || source[offset] !in charArrayOf(',', '}')) return header.groupValues[1]
                if (value != null && key !in values) {
                    when {
                        key in IDENTIFIER_FIELDS + TOKEN_FIELDS && quoted && identifier.matches(value) && safeDiagnosticMetadataLabel(value) -> values[key] = value
                        key in BOOLEAN_FIELDS && !quoted && value.toBooleanStrictOrNull() != null -> values[key] = value
                        key in NUMBER_FIELDS && !quoted && value.toLongOrNull()?.let { it >= 0 } == true -> values[key] = value
                        key in PROTOCOL_FIELDS && quoted && value in diagnosticTransportProtocolLabels -> values[key] = value
                    }
                }
                if (source[offset++] == '}') return header.groupValues[1]
            }
            return header.groupValues[1]
        }

        fun criticalMetadata(tag: String, message: String, reason: DiagnosticProcessingBudget.Reason): String {
            val bounded = "2000-01-01T00:00:00Z I/${tag.take(64)}: ${message.take(PREFIX_CHARACTERS)}"
            return capture(bounded, "unknown", false, null, 0, null, null, true, null, null).compactMessage(reason, message.length)
        }

        fun criticalEvent(eventName: String, fields: Map<String, Any?>, reason: DiagnosticProcessingBudget.Reason): String = buildString {
            append(eventName.takeIf { Companion.eventName.matches(it) && safeDiagnosticMetadataLabel(it) } ?: "DIAGNOSTIC_CONTENT_OMITTED")
            for (key in IDENTIFIER_FIELDS + TOKEN_FIELDS + BOOLEAN_FIELDS + NUMBER_FIELDS + PROTOCOL_FIELDS) {
                val value = fields[key]
                val safe = when {
                    key in BOOLEAN_FIELDS && value is Boolean -> value.toString()
                    key in NUMBER_FIELDS && value is Number && value.toLong() >= 0 -> value.toLong().toString()
                    key in PROTOCOL_FIELDS && value is String && value in diagnosticTransportProtocolLabels -> value
                    key in IDENTIFIER_FIELDS + TOKEN_FIELDS && value is String && identifier.matches(value) && safeDiagnosticMetadataLabel(value) -> value
                    else -> null
                }
                if (safe != null && length + key.length + safe.length + 4 <= COMPACT_CHARACTERS) append(" · $key=$safe")
            }
            append(" · contentOmitted=true · diagnosticOmissionReason=${reason.name}")
        }
    }
}
