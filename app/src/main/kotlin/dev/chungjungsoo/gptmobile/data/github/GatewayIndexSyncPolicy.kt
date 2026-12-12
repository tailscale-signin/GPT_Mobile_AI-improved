package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Scheduling advice for optional phone mirror reads; never execution or repository authority. */
internal object GatewayIndexSyncPolicy {
    const val NORMAL_INTERVAL_MILLIS = 90_000L
    const val DEFERRED_INTERVAL_MILLIS = 300_000L

    enum class Reason(val message: String?) {
        READY(null),
        CACHE_DISABLED("Automatic phone map synchronization is disabled while repository caching is off."),
        NETWORK_UNAVAILABLE("Automatic phone map synchronization is waiting for a network route."),
        NETWORK_UNKNOWN("Automatic phone map synchronization is waiting for a network observation."),
        METERING_UNKNOWN("Automatic phone map synchronization is waiting for the network's metering status."),
        METERED_NETWORK("Automatic phone map synchronization is waiting for an unmetered network. Background preparation on metered networks is disabled in Advanced settings."),
        BATTERY_SAVER("Automatic phone map synchronization is paused while Battery Saver is on."),
        DEVICE_PRESSURE("Automatic phone map synchronization is waiting for battery or thermal pressure to ease."),
        HARDWARE_UNKNOWN("Automatic phone map synchronization is waiting for battery, charging, Battery Saver or temperature readings.")
    }

    data class Decision(val reason: Reason) {
        val allowed: Boolean get() = reason == Reason.READY
        val nextCheckMillis: Long get() = if (allowed) NORMAL_INTERVAL_MILLIS else DEFERRED_INTERVAL_MILLIS

        fun requireAllowed() {
            if (!allowed) throw GatewayIndexSyncDeferred(this)
        }

        fun status(): JsonObject = buildJsonObject {
            put("state", if (allowed) "READY" else "DEFERRED")
            put("reason", reason.name)
            put("scope", "AUTOMATIC_PHONE_MIRROR")
            put("observation", "CURRENT_CONDITIONS")
        }
    }

    /** Null observations are explicit unknowns. Existing optional-work pressure thresholds apply. */
    fun evaluate(routeAvailable: Boolean?, metered: Boolean?, hardware: DeviceHardwareState, allowMetered: Boolean): Decision = Decision(
        when {
            routeAvailable == null -> Reason.NETWORK_UNKNOWN
            !routeAvailable -> Reason.NETWORK_UNAVAILABLE
            metered == null -> Reason.METERING_UNKNOWN
            metered && !allowMetered -> Reason.METERED_NETWORK
            hardware.isPowerSaveMode == true -> Reason.BATTERY_SAVER
            hardware.isThrottlingRequired || hardware.isModeratePressure -> Reason.DEVICE_PRESSURE
            !hardware.telemetryAvailable -> Reason.HARDWARE_UNKNOWN
            else -> Reason.READY
        }
    )

    fun deferralMessage(status: JsonObject?): String? {
        if ((status?.get("state") as? JsonPrimitive)?.contentOrNull != "DEFERRED" ||
            (status["scope"] as? JsonPrimitive)?.contentOrNull != "AUTOMATIC_PHONE_MIRROR"
        ) {
            return null
        }
        return Reason.entries.firstOrNull { it.name == (status["reason"] as? JsonPrimitive)?.contentOrNull }?.message
    }

    /** This field belongs to local observation, including responses that reuse a saved remote job. */
    fun withLocalConditions(result: JsonObject, decision: Decision?): JsonObject =
        JsonObject(result - "phone_index_sync_conditions" + decision?.let { mapOf("phone_index_sync_conditions" to it.status()) }.orEmpty())
}

/** A scheduling deferral is neither a failed transfer nor revoked source authority. */
internal class GatewayIndexSyncDeferred(val decision: GatewayIndexSyncPolicy.Decision) : IllegalStateException(decision.reason.name)
