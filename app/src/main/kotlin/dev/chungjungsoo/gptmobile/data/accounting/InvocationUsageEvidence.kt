package dev.chungjungsoo.gptmobile.data.accounting

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Reservations, interim observations and final counts are distinct; absent totals stay absent. */
internal fun invocationUsageEvidence(invocation: JsonObject): JsonObject = buildJsonObject {
    put("invocation_id", invocation["id"] ?: JsonNull)
    val retained = (invocation["usageEvidenceJson"] as? JsonPrimitive)?.content?.let { raw -> runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() }?.takeIf { it["invocation_id"] == invocation["id"] }
    if (retained != null) put("immutable_observations", retained)
    // Legacy cost_confirmed could mean measured tokens multiplied by a catalog price.
    // The scalar stays estimated; exact provider money has its own decimal-valued field.
    val provenZero = retained?.get("cost_confirmed") == JsonPrimitive(true) &&
        retained?.get("cost_basis") == JsonPrimitive("not_dispatched") &&
        invocation["costMicros"] == JsonPrimitive(0) &&
        invocation["status"] == JsonPrimitive("NOT_DISPATCHED")
    put("cost_known", provenZero)
    put("cost_confirmed", provenZero)
    val charges = retained?.get("provider_reported_charges") as? JsonObject
    val reportedCost = (charges?.get("completeTotal") as? JsonPrimitive)?.content?.let { dev.chungjungsoo.gptmobile.data.network.providerChargeDecimal(it) }
        ?.takeIf {
            retained?.get("provider_reported_cost_confirmed") == JsonPrimitive(true) &&
                charges?.get("status") == JsonPrimitive("COMPLETE") &&
                charges["currency"] == JsonPrimitive("USD") &&
                charges["policy"] == JsonPrimitive("invocation-provider-reported-charges-v1") &&
                charges["captureTruncated"] == JsonPrimitive(false) &&
                (charges["exclusions"] as? JsonObject)?.isEmpty() == true
        }
    put("provider_reported_cost_confirmed", reportedCost != null)
    put("provider_reported_cost_final", reportedCost?.let(::JsonPrimitive) ?: JsonNull)
    put("provider_reported_currency", if (reportedCost != null) JsonPrimitive("USD") else JsonNull)
    for (dimension in listOf("Input", "Output")) {
        val accountingSource = (invocation[dimension.lowercase() + "TokenSource"] as? JsonPrimitive)?.content.orEmpty()
        val source = ((retained?.get(dimension.lowercase()) as? JsonObject)?.get("source") as? JsonPrimitive)?.content ?: accountingSource
        val observed = invocation["observed${dimension}Tokens"] ?: JsonNull
        val accounted = invocation[dimension.lowercase() + "Tokens"] ?: JsonNull
        put(dimension.lowercase() + "_accounted_or_reserved", accounted)
        put(dimension.lowercase() + "_accounting_source", if (accounted != observed && !dev.chungjungsoo.gptmobile.data.agent.measuredUsageSource(source)) "estimate_or_reservation_floor" else accountingSource)
        put(dimension.lowercase() + "_estimate", if (source == "estimated") accounted else JsonNull)
        put(dimension.lowercase() + "_interim_reported", if (source.endsWith("_interim")) observed else JsonNull)
        put(dimension.lowercase() + "_initial_reported", if (source.endsWith("_initial")) observed else JsonNull)
        put(dimension.lowercase() + "_known_partial", if (source.endsWith("_reported_partial")) observed else JsonNull)
        put(dimension.lowercase() + "_final_reported", if (dev.chungjungsoo.gptmobile.data.agent.measuredUsageSource(source)) observed else JsonNull)
        put(dimension.lowercase() + "_source", source)
    }
    put("cost_accounted_or_reserved", invocation["costMicros"] ?: JsonNull)
    put("cost_final", if (provenZero) invocation["costMicros"] ?: JsonNull else JsonNull)
    put("superseded_frames", if (retained != null) "Bounded immutable observations retained with omission counts" else "Historical frames unavailable in this legacy record")
}
