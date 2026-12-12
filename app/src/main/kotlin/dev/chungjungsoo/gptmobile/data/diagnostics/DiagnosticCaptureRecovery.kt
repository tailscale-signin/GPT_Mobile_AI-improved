package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Source-size omissions cannot be repaired by replaying the same collector or enabling a recorder. */
internal object DiagnosticCaptureRecovery {
    const val SOURCE_LIMIT_REVIEW_REQUIRED = "SOURCE_LIMIT_REVIEW_REQUIRED"
    const val SOURCE_LIMIT_GUIDANCE = "Some protected records exceeded safe export limits. Keep this archive and inspect the listed omissions and retained summaries. Repeating the same capture or choosing smaller memory limits will not recover those oversized payloads."
    private val sourceLimitReasons = setOf("PROTECTED_PAYLOAD_BYTE_LIMIT", "PROTECTED_METADATA_LIMIT", "PROTECTED_CHUNK_SIZE_LIMIT")

    fun hasSourceLimits(stages: List<JsonObject>): Boolean = stages.any { stage ->
        stage.text("omissionReason") in sourceLimitReasons || omissions(stage).keys.any { it in sourceLimitReasons }
    }

    fun onlySourceLimits(stages: List<JsonObject>): Boolean {
        val incomplete = stages.filter {
            it.text("status") !in setOf("COMPLETED", "EMPTY") ||
                it["critical"] == JsonPrimitive(true) &&
                (it.text("evidenceRecords").toLongOrNull() ?: 0L) == 0L
        }
        return incomplete.isNotEmpty() &&
            incomplete.all { stage ->
                val reasons = omissions(stage).keys
                stage["collectionCompleted"] == JsonPrimitive(true) &&
                    stage.text("omissionReason") in sourceLimitReasons + "RETAINED_SOURCE_OMISSIONS" &&
                    reasons.isNotEmpty() &&
                    reasons.all { it in sourceLimitReasons }
            }
    }

    private fun omissions(stage: JsonObject): Map<String, kotlinx.serialization.json.JsonElement> =
        (stage["omissions"] as? JsonObject).orEmpty().filterValues { (it as? JsonPrimitive)?.content?.toLongOrNull()?.let { count -> count > 0 } == true }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.content.orEmpty()
}
