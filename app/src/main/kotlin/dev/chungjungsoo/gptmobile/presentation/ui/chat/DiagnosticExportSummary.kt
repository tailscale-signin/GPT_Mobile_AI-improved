package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureRecovery
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Inform before capture. Exporting never enables the recorder or changes privacy settings. */
internal fun diagnosticRecordingWarning(recording: Boolean, privateSession: Boolean): String? = when {
    privateSession -> "A private session has paused application logging. This export cannot recover events from that session."
    !recording -> "App log recording is off. Critical events may be missing. To collect future events, enable Track app logs in Debug → Logs before reproducing the issue."
    else -> null
}

/** Sharing a structurally valid ZIP is not proof that it contains diagnostic evidence. */
internal fun diagnosticExportSummary(manifest: JsonObject): String {
    val stages = (manifest["stages"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    if (stages.singleOrNull()?.text("id") == "privacy_state") {
        return if (stages.single().text("status") == "COMPLETED") {
            "Privacy status only. Messages, profiles, workspace data and logs are excluded."
        } else {
            "Privacy status could not be captured. No conversation content was collected."
        }
    }
    val logs = stages.filter { it.text("id") in setOf("critical_logs", "recent_logs") }.sumOf { it.text("evidenceRecords").toLongOrNull() ?: 0 }
    val unfinished = stages.count { it.text("status") in setOf("FAILED", "PARTIAL") }
    val pendingSections = stages.filter { it.text("status") in setOf("FAILED", "PARTIAL") }.map { it.text("id") }.filter(String::isNotBlank)
    val applicationRecordingDisabled = stages.filter { it.text("id") in setOf("critical_logs", "recent_logs") }.any {
        (it["omissions"] as? JsonObject)?.containsKey("TRACKING_DISABLED_NO_RETAINED_LOGS") == true ||
            it.text("omissionReason") == "TRACKING_DISABLED_NO_RETAINED_LOGS"
    }
    val resumable = manifest["resumable"] != JsonPrimitive(false)
    val continuation = resumable && manifest["continuationAvailable"] == JsonPrimitive(true)
    val resume = if (continuation) "Choose Resume diagnostic capture to export the next archive part with new history records." else "Choose Resume diagnostic capture to retry unfinished sections in this capture. A separate history part is available only when the manifest identifies one."
    val newCapture = when {
        applicationRecordingDisabled -> "Enable application log recording, reproduce the issue, then start a new diagnostic capture. Network diagnostics uses a separate setting."
        manifest.text("recoveryAction") == DiagnosticCaptureRecovery.SOURCE_LIMIT_REVIEW_REQUIRED || DiagnosticCaptureRecovery.onlySourceLimits(stages) -> "This capture has no unfinished collection to resume."
        manifest.text("recoveryAction") == "NEW_CAPTURE_REQUIRED" -> "Start a new diagnostic capture after reproducing the issue. Missing historical evidence cannot be recovered by resuming this archive."
        else -> "Start a new diagnostic capture. This capture cannot be resumed. Low-memory diagnostics is available when memory limits prevent collection."
    }
    val retry = when {
        applicationRecordingDisabled && resumable -> "$newCapture $resume"
        applicationRecordingDisabled || !resumable -> newCapture
        else -> "$resume Low-memory diagnostics starts a new capture with smaller limits."
    }
    val preflight = manifest["exportPreflight"] as? JsonObject
    val summary = when {
        preflight != null -> {
            val guidance = diagnosticReadabilitySummary(preflight)
            val pending = when {
                unfinished == 0 -> ""
                resumable -> " Some sections are incomplete. $resume"
                else -> " Some sections are incomplete. Review the omissions in the manifest."
            }
            "$guidance$pending"
        }
        logs == 0L -> "No application log records were captured. The archive reports the available sections and missing evidence. $retry"
        unfinished > 0 ->
            "Partial diagnostics: $logs retained log records; " +
                (if (unfinished == 1) "1 section is incomplete. " else "$unfinished sections are incomplete. ") +
                retry +
                if (pendingSections.isNotEmpty()) " Pending sections: ${pendingSections.joinToString(", ")}." else ""
        manifest["reducedMemory"] == JsonPrimitive(true) -> "Low-memory diagnostics prepared with $logs retained log records. The manifest lists the captured sections and retention limits."
        else -> "Diagnostics prepared with $logs retained log records. The manifest lists the captured sections and retention limits."
    }
    val completed = stages.count { it.text("status") in setOf("COMPLETED", "EMPTY") }
    val coverage = "Section coverage: $completed of ${stages.size} requested sections are complete or referenced. This does not measure the percentage of history captured."
    val bundle = manifest["archiveBundle"] as? JsonObject
    val parts = when {
        bundle?.get("dependencyClosureComplete") == JsonPrimitive(false) -> {
            val missing = (bundle["missingParts"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { it.text("fileName") }.filter(String::isNotBlank).distinct()
            "This diagnostic bundle is incomplete: referenced archive parts are missing or could not be verified. " +
                (if (missing.isEmpty()) "See the bundle manifest for unresolved dependencies. " else "Missing or unverified: ${missing.joinToString(", ")}. ") +
                "Available parts remain included; referenced history is not considered recovered."
        }
        bundle?.get("dependencyClosureComplete") == JsonPrimitive(true) -> {
            val count = (bundle["parts"] as? JsonArray)?.size ?: 0
            "This bundle includes $count verified archive parts and their dependency manifest. Open the latest part first; earlier referenced history is included."
        }
        manifest["externalPartsRequired"] == JsonPrimitive(true) -> {
            val previous = (manifest["previousArchive"] as? JsonObject)?.text("fileName").orEmpty()
            "This is archive part ${manifest.text("archivePart")}. Keep it with ${previous.ifBlank { "the preceding archive" }} and earlier linked parts; their history records are not repeated here."
        }
        continuation -> "Keep this archive; later parts identify it by filename and digest. All parts are needed to read the captured history."
        else -> ""
    }
    val sourceLimits = DiagnosticCaptureRecovery.SOURCE_LIMIT_GUIDANCE.takeIf { DiagnosticCaptureRecovery.hasSourceLimits(stages) }.orEmpty()
    return listOf(summary, coverage, parts, sourceLimits).filter { it.isNotBlank() }.joinToString(" ")
}

private fun diagnosticReadabilitySummary(preflight: JsonObject): String {
    fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    fun section(key: String) = preflight[key] as? JsonObject ?: JsonObject(emptyMap())
    fun logs(key: String, label: String): String {
        val stage = section(key)
        val counts = stage["counts"] as? JsonObject ?: return ""
        fun count(name: String) = counts.text(name).toLongOrNull()?.coerceAtLeast(0) ?: 0
        if (stage.text("state") == "REFERENCED") return "$label logs are in a linked archive part."
        val details = buildList {
            if (count("suppressedRecords") > 0) add("${count("suppressedRecords")} suppressed")
            if (count("recordsWithRedaction") > 0) add("${count("recordsWithRedaction")} with redactions")
            if (stage["retentionWindowLimited"] == JsonPrimitive(true)) add("retention limit reached")
            if (count("overInspectionLimit") > 0 || count("uninspectedChunks") > 0) add("some records could not be inspected")
            if (stage.text("state") == "SOURCE_UNAVAILABLE") add("source unavailable")
            if (stage.text("state") == "RECORDING_DISABLED_AT_CAPTURE" || counts["trackingEnabledAtCapture"] == JsonPrimitive(false)) {
                add("recording off at capture")
            }
            val criticalDrops = count("criticalDropsAtCapture")
            if (key == "criticalLogs" && criticalDrops > 0) add("$criticalDrops critical events dropped by the recorder")
            if (count("failedSourceCount") > 0) add("some log sources were unavailable")
        }
        val detail = if (details.isEmpty()) "" else " (${details.joinToString(", ")})"
        return "$label logs had ${count("readableRecords")} readable lines out of ${count("inspectedRecords")} inspected$detail."
    }
    val calls = section("invocations")
    val invocation = when (calls.text("state")) {
        "NO_RETAINED_INVOCATIONS" -> "No invocation rows were retained. This cannot establish how many requests ran."
        "NO_READABLE_INVOCATIONS" -> "No readable invocation metadata was found."
        "SOURCE_UNAVAILABLE" -> "Invocation records were unavailable."
        "INSPECTION_INCOMPLETE" -> "Invocation coverage could not be established."
        "READABLE" -> "Readable invocation rows in this part total ${(calls["counts"] as? JsonObject)?.text("readableRecords")?.toLongOrNull() ?: 0}."
        else -> ""
    }
    val action = if (preflight["newCaptureRequired"] == JsonPrimitive(true)) {
        "New capture required. Check application logging and local invocation recording before reproducing the issue, then export again. Network diagnostics is separate. Missing history cannot be restored by resuming."
    } else {
        ""
    }
    return listOf(action, logs("criticalLogs", "Critical"), logs("recentLogs", "Recent"), invocation).filter(String::isNotEmpty).joinToString(" ")
}
