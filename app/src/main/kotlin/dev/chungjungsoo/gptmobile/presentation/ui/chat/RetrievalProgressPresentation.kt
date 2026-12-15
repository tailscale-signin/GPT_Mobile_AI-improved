package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal data class RetrievalProgressPresentation(
    val heading: String,
    val status: String?,
    val acquisition: String,
    val inference: String,
    val cloud: String,
    val verification: String,
    val measurementNote: String?,
    val sourceCoverage: String? = null,
    val costScope: String? = null
)

/** Only the versioned, top-level tool receipt is presented; source documents stay source data. */
internal fun retrievalProgressPresentation(toolName: String, modelToolName: String, result: String?, executionReceipt: JsonObject? = null): RetrievalProgressPresentation? {
    val supported = setOf("web_search", "crawler", "read_url", "read_file_slice")
    if (listOf(toolName, modelToolName).none { it.substringAfterLast("__").lowercase(Locale.ROOT) in supported }) return null
    val receipt = if (executionReceipt?.containsKey("retrieval") == true) {
        // A malformed or newer checkpoint must not fall back to conflicting display data.
        executionReceipt["retrieval"] as? JsonObject
    } else {
        if (result == null || result.length > 1_048_576) return null
        val envelope = runCatching { Json.parseToJsonElement(result) as? JsonObject }.getOrNull()
        envelope?.get("retrieval") as? JsonObject
    } ?: return null
    if (receipt.string("source") != "retrieval_intelligence" || receipt.number("schemaVersion") != 1L) return null
    val pageBasis = receipt.string("pageCountBasis")
    val peakBasis = receipt.string("inferencePeakBasis")
    val pages = when (pageBasis) {
        "RESERVED_ATTEMPTS" -> "${receipt.count("acquiredPages")} page attempts reserved"
        "ACQUIRED_PAGES" -> "${receipt.count("acquiredPages")} pages acquired"
        else -> "Page count unavailable"
    }
    val peak = if (peakBasis == "CLIENT_INFLIGHT_REQUESTS_NOT_BACKEND_SLOTS") {
        "observed peak ${receipt.count("observedPeakInference")} requests in flight"
    } else {
        "observed inference peak unavailable"
    }
    val slots = receipt.number("requestedInferenceSlots")?.takeIf { it in 1..8 }?.toString() ?: "unknown"
    val admitted = receipt.number("admittedInferenceSlots")?.takeIf { it in 1..8 }?.toString() ?: "unknown"
    val stage = when (receipt.string("stage")) {
        "PLAN" -> "Planning queries"
        "RANK" -> "Ranking sources"
        "ACQUISITION" -> "Acquiring evidence"
        "EXTRACT", "EXTRACTION" -> "Extracting evidence"
        "REVIEW" -> "Reviewing claims"
        "GAPS" -> "Checking unresolved questions"
        "COMPLETE" -> "Finished"
        else -> "Reported activity"
    }
    val state = receipt.string("state")
    val status = when (state) {
        "READY", "PLAN", "RANK", "EXTRACT", "REVIEW", "GAPS" -> null
        "ACQUISITION_FAILED" -> "Search failed. Check the source connection and tool permissions before trying again."
        "PARTIAL_ACQUISITION" -> "Some follow-up searches failed. Only available sources are included."
        "MODEL_UNAVAILABLE" -> "The selected AI profile was unavailable. Evidence preparation may be incomplete."
        "POLICY_CHANGED" -> "Retrieval paused because its permissions or settings changed."
        "INVALID_MODEL_OUTPUT" -> "An AI response could not be used. Evidence preparation may be incomplete."
        "WORKER_TIMEOUT", "OPTIONAL_RETRIEVAL_TIMEOUT" -> "Optional AI preparation timed out. Acquired source evidence was retained; review may be incomplete."
        "OPTIONAL_RETRIEVAL_FAILED" -> "Optional AI preparation failed. Acquired source evidence was retained; review may be incomplete."
        "WORKER_INPUT_LIMIT" -> "The AI worker input allowance was reached. Acquired source evidence remains available."
        "CANCELLED", "CANCELED" -> "Retrieval was canceled."
        else -> "Execution status unavailable."
    }
    val verification = when (receipt.string("verification")) {
        "REVIEWED_WITH_CITATION_CHECKS" -> "Quote matches checked; AI review is not independent."
        "PARTIAL_REVIEW" -> "Some claims remain unreviewed. AI review is not independent."
        "REVIEW_FOUND_ISSUES" -> "Review found unsupported claims or contradictions. Evidence requires further checking."
        "SNIPPETS_ONLY" -> "Search snippets only. Page contents were not checked."
        "DISABLED" -> "Verification disabled."
        "UNAVAILABLE" -> "Verification unavailable."
        "NOT_RUN" -> "Verification has not run."
        else -> "Verification status unavailable."
    }
    val retained = receipt.number("retainedSourceCount")?.takeIf { it <= Int.MAX_VALUE }
    val projected = receipt.number("projectedSourceCount")
    val heading = when {
        state == "ACQUISITION_FAILED" -> "Search failed"
        state in setOf("CANCELED", "CANCELLED") -> "Retrieval canceled"
        state == "POLICY_CHANGED" -> "Retrieval paused"
        stage == "Finished" && status != null -> "Retrieval incomplete"
        else -> "Retrieval intelligence · $stage"
    }
    return RetrievalProgressPresentation(
        heading = heading,
        sourceCoverage = if (retained != null && projected != null && projected < retained) {
            "$projected of $retained retained sources selected before the answer budget was applied."
        } else {
            null
        },
        costScope = if (receipt.string("cloudBudgetScope") == "HELPER_INFERENCE_ONLY") {
            "Helper model costs only. Search services and the final answer are excluded."
        } else {
            null
        },
        status = status,
        acquisition = "${receipt.count("queries")} queries · $pages · ${receipt.count("uniqueSources")} unique sources",
        inference = if (receipt.string("workerCountBasis") == "COMPLETED_MODEL_RESPONSES") {
            "${receipt.count("completedWorkerCalls")} completed AI worker calls · ${receipt.count("requestedWorkerStages")} requested stages · ${receipt.count("timedOutWorkerStages")} timed out · requested maximum $slots · admitted maximum $admitted · $peak"
        } else {
            "${receipt.count("workerCalls")} AI worker calls · requested maximum $slots · admitted maximum $admitted · $peak"
        },
        cloud = "Cloud reserved: ${receipt.money("cloudReservedMicros")} · Cost: ${receipt.money("cloudCostMicros")}",
        verification = verification,
        measurementNote = if (peakBasis == "CLIENT_INFLIGHT_REQUESTS_NOT_BACKEND_SLOTS") "The observed peak measures client requests. Backend inference concurrency was not measured." else null
    )
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

private fun JsonObject.count(key: String): String = number(key)?.takeIf { it <= Int.MAX_VALUE }?.toString() ?: "unknown"

private fun JsonObject.money(key: String): String {
    val micros = number(key) ?: return "not reported"
    val fraction = (micros % 1_000_000).toString().padStart(6, '0').trimEnd('0').padEnd(2, '0')
    return "USD ${micros / 1_000_000}.$fraction"
}
