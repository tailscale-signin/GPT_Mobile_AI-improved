package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Both progress callbacks and retained tool results use the same versioned receipt. */
internal object SourceRetrievalProgress {
    fun text(envelope: JsonObject): String {
        val receipt = envelope["retrieval"] as? JsonObject ?: envelope
        fun count(key: String): String = (receipt[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toString() ?: "unknown"
        val stage = when ((receipt["stage"] as? JsonPrimitive)?.content) {
            "PLAN" -> "planning queries"
            "ACQUISITION" -> "acquiring evidence"
            "EXTRACT", "EXTRACTION" -> "extracting evidence"
            "REVIEW" -> "reviewing claims"
            "GAPS" -> "checking unresolved questions"
            "COMPLETE" -> "finished"
            else -> "activity reported"
        }
        if (receipt["helperFallback"] == JsonPrimitive("SOURCES_ONLY")) {
            return "Retrieval · $stage · ${count("queries")} queries · ${count("uniqueSources")} sources · " +
                "No selected retrieval model is available. Using sources directly. Choose a retrieval model or fallback in plugin settings to enable AI review."
        }
        val peak = if ((receipt["inferencePeakBasis"] as? JsonPrimitive)?.content == "CLIENT_INFLIGHT_REQUESTS_NOT_BACKEND_SLOTS") {
            "observed peak ${count("observedPeakInference")} requests in flight"
        } else {
            "inference peak not measured"
        }
        val limitation = when ((receipt["state"] as? JsonPrimitive)?.content) {
            "WORKER_TIMEOUT", "OPTIONAL_RETRIEVAL_TIMEOUT" -> " · optional AI preparation timed out; acquired evidence retained"
            "MODEL_UNAVAILABLE", "INVALID_MODEL_OUTPUT", "OPTIONAL_RETRIEVAL_FAILED", "WORKER_INPUT_LIMIT" -> " · optional AI preparation incomplete; acquired evidence retained"
            "POLICY_CHANGED" -> " · paused because permissions or settings changed"
            else -> ""
        }
        return "Retrieval · $stage · ${count("queries")} queries · ${count("uniqueSources")} sources · ${count("workerCalls")} worker calls · $peak$limitation"
    }
}
