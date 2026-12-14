package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A probe owner is observational metadata. It never changes a request's selected destination. */
internal data class LocalServiceProbeIdentity(val routeDigest: String, val profileDigest: String?, val probeId: String, val purpose: String, val networkEpoch: Long = LocalServiceHealth.networkEpoch) {
    companion object {
        fun unknown(url: String) = LocalServiceProbeIdentity(researchHash(url), null, java.util.UUID.randomUUID().toString(), "unspecified")
    }
}

internal data class LocalServiceCooldownObservation(
    val source: LocalServiceProbeIdentity,
    val scope: String,
    val observedNetworkEpoch: Long,
    val ageMillis: Long,
    val remainingMillis: Long,
    val requested: LocalServiceProbeIdentity? = null,
    private val capturedAtMillis: Long = System.nanoTime() / 1_000_000
) {
    fun json(): JsonObject = buildJsonObject {
        put("schema", "local-service.cooldown.v1")
        put("source_route_digest", source.routeDigest)
        source.profileDigest?.let { put("source_profile_digest", it) }
        put("probe_id", source.probeId)
        put("probe_purpose", source.purpose)
        put("scope", scope)
        put("network_epoch", observedNetworkEpoch)
        val elapsed = (System.nanoTime() / 1_000_000 - capturedAtMillis).coerceAtLeast(0)
        put("age_ms", (ageMillis.coerceAtLeast(0) + elapsed).coerceAtLeast(0))
        put("remaining_ms", (remainingMillis - elapsed).coerceAtLeast(0))
        requested?.let {
            put("requested_route_digest", it.routeDigest)
            it.profileDigest?.let { profile -> put("requested_profile_digest", profile) }
            put("shared_origin", scope in setOf("TCP_ORIGIN", "DNS_HOST") && source.routeDigest != it.routeDigest)
        }
    }

    companion object {
        fun valid(value: JsonObject): Boolean {
            fun text(key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun digest(key: String, required: Boolean = false) = if (key !in value) !required else text(key)?.matches(Regex("[a-f0-9]{64}")) == true
            return value["schema"] == JsonPrimitive("local-service.cooldown.v1") &&
                text("scope") in setOf("TCP_ORIGIN", "DNS_HOST", "ENDPOINT") &&
                digest("source_route_digest", true) &&
                digest("source_profile_digest") &&
                digest("requested_route_digest") &&
                digest("requested_profile_digest") &&
                text("probe_id")?.matches(Regex("[A-Za-z0-9_-]{1,128}")) == true &&
                text("probe_purpose")?.matches(Regex("[a-zA-Z0-9_-]{1,100}")) == true &&
                listOf("network_epoch", "age_ms", "remaining_ms").all { (value[it] as? JsonPrimitive)?.longOrNull?.let { number -> number >= 0 } == true } &&
                value.keys.all { it in setOf("schema", "source_route_digest", "source_profile_digest", "probe_id", "probe_purpose", "scope", "network_epoch", "age_ms", "remaining_ms", "requested_route_digest", "requested_profile_digest", "shared_origin") } &&
                ("shared_origin" !in value || value["shared_origin"] in setOf(JsonPrimitive(true), JsonPrimitive(false)))
        }
    }
}
