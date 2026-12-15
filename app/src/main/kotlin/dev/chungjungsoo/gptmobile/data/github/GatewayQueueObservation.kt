package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuePosition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal fun gatewayQueueReasonLabel(reason: String?): String? = when (reason) {
    "model_capacity" -> "Waiting for model capacity"
    "memory_capacity" -> "Waiting for available memory"
    "engineering_worker" -> "Waiting for a Gateway worker"
    "ci_wait" -> "Waiting for checks"
    "automatic_retry" -> "Waiting to retry the provider"
    null, "" -> null
    else -> reason.replace('_', ' ')
}

/** The server publishes a live scheduler observation, not a persisted promise of execution order. */
@Serializable
data class GatewayQueueObservation(
    val position: Int? = null,
    val scope: String = "",
    @SerialName("resource_id") val resourceId: String = "",
    val lane: String? = null,
    val revision: String = "",
    @SerialName("observed_at") val observedAt: Double = 0.0,
    /** Client-owned cache metadata; overwritten by the measured catalog round trip. */
    @SerialName("client_transit_ms") val clientTransitMillis: Long = 0
) {
    fun remainingFreshnessMillis(serverNow: Double?, elapsedSinceReceipt: Long): Long {
        if (position == null ||
            position < 1 ||
            scope !in setOf("generation_workers", "engineering_workers", "inference_lane") ||
            resourceId.isBlank() ||
            revision.isBlank() ||
            scope == "inference_lane" &&
            lane.isNullOrBlank() ||
            !observedAt.isFinite() ||
            serverNow == null ||
            !serverNow.isFinite() ||
            serverNow < observedAt ||
            elapsedSinceReceipt < 0 ||
            clientTransitMillis < 0
        ) {
            return 0
        }
        val age = (serverNow - observedAt) * 1000 + elapsedSinceReceipt.toDouble() + clientTransitMillis.toDouble()
        if (!age.isFinite() || age !in 0.0..<20_000.0) return 0
        return (20_000 - age).toLong()
    }

    fun position(serverNow: Double?, receivedAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): GatewayQueuePosition? {
        val remaining = remainingFreshnessMillis(serverNow, nowMillis - receivedAtMillis)
        if (remaining == 0L) return null
        return GatewayQueuePosition(requireNotNull(position), scope, resourceId, lane, revision, nowMillis, remaining)
    }

    fun label(serverNow: Double?, elapsedSinceReceipt: Long): String? {
        if (remainingFreshnessMillis(serverNow, elapsedSinceReceipt) == 0L) return null
        return GatewayQueuePosition(requireNotNull(position), scope, resourceId, lane, revision, 0).label(0)
    }
}
