package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Presentation and refresh selection only; original verification/acceptance decisions remain unchanged. */
internal object GitHubReportFreshness {
    fun retainedHistorical(current: JsonObject, historical: JsonObject, now: Long): JsonObject? {
        if (current["status"] != JsonPrimitive("STALE") ||
            current["reason"] != JsonPrimitive("MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED") ||
            historical["status"] != JsonPrimitive("HISTORICAL") ||
            historical["reason"] != JsonPrimitive("HISTORICAL_OBSERVATION") ||
            "observed" !in historical ||
            listOf("receipt_id", "pointer", "resource_type", "field_type", "observed_at_ms").any { current[it] != historical[it] }
        ) {
            return null
        }
        val time = (historical["observed_at_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
        if (time <= 0 || time > now) return null
        return JsonObject(historical + mapOf("presentation_scope" to JsonPrimitive("TIME_QUALIFIED_OBSERVATION"), "current_state_verified" to JsonPrimitive(false)))
    }

    /** Missing or malformed maps retain the conservative refresh-all behavior. */
    fun requiredRefresh(checked: List<JsonObject>, required: List<String>, mapping: JsonObject?): JsonObject? {
        if (required.isEmpty() || mapping == null) return null
        val indexes = linkedSetOf<Int>()
        for (id in required) {
            val rows = mapping[id] as? JsonArray ?: return null
            for (entry in rows) {
                val index = (entry as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
                if (index !in checked.indices) return null
                indexes += index
            }
        }
        val ids = linkedSetOf<String>()
        fun include(claim: JsonObject) {
            if (claim["status"] == JsonPrimitive("STALE")) {
                (claim["receipt_id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content?.let(ids::add)
            }
        }
        indexes.forEach { index ->
            val claim = checked[index]
            include(claim)
            (claim["sources"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach(::include)
        }
        return buildJsonObject {
            put("refresh_scope", "COMPLETE_REQUIRED_CLAIM_MAPPING")
            put("refresh_required_receipt_ids", JsonArray(ids.map(::JsonPrimitive)))
        }
    }
}
