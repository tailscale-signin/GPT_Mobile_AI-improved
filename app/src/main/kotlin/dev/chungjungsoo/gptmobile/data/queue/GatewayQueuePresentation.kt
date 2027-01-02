package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus

enum class GatewayQueuedState { SENDING, PREPARING, QUEUED, WAITING_FOR_GATEWAY, RUNNING, RECONCILING, BLOCKED }

enum class GatewayQueueBlockerKind { ACTIVE_TASK, DECISION, CAPACITY, CONNECTION, CONFIGURATION, RECONCILIATION, DELIVERY, PAUSED }

data class GatewayQueueBlocker(
    val kind: GatewayQueueBlockerKind,
    val chatId: Int? = null,
    val runId: String? = null,
    val jobId: String? = null,
    val connectionProfileUid: String? = null,
    val title: String? = null
)

/** Rank is an observation of a named dispatcher, never a count of this chat's messages. */
data class GatewayQueuePosition(
    val position: Int,
    val scope: String,
    val resourceId: String,
    val lane: String? = null,
    val revision: String,
    val observedAtMillis: Long,
    val validForMillis: Long = 20_000
) {
    fun label(nowMillis: Long = System.currentTimeMillis()): String? {
        if (position < 1 || nowMillis - observedAtMillis !in 0..validForMillis) return null
        return when (scope) {
            "local_dispatcher" -> "#$position on this device"
            "generation_workers" -> "#$position in Gateway generation queue"
            "engineering_workers" -> "#$position in Gateway engineering queue"
            "inference_lane" -> lane?.let { "#$position in $it model queue" }
            else -> null
        }
    }
}

data class GatewayQueuedChatState(
    val state: GatewayQueuedState,
    val queuedCount: Int = 0,
    val message: String? = null,
    val runId: String? = null,
    val canCancelUnsubmitted: Boolean = false,
    val canRetryModelPreparation: Boolean = false,
    val position: GatewayQueuePosition? = null,
    val blocker: GatewayQueueBlocker? = null,
    val waitingForSelectedModel: Boolean = false
) {
    fun queuePositionLabel(nowMillis: Long = System.currentTimeMillis()): String? =
        if (state == GatewayQueuedState.QUEUED) position?.label(nowMillis) ?: "Position unavailable" else null

    val label: String get() = when (state) {
        GatewayQueuedState.SENDING -> "Sending…"
        GatewayQueuedState.PREPARING -> "Queued"
        GatewayQueuedState.QUEUED -> "Queued"
        GatewayQueuedState.WAITING_FOR_GATEWAY -> if (waitingForSelectedModel) "Getting your model ready…" else "Reconnecting automatically…"
        GatewayQueuedState.RUNNING -> "Running"
        GatewayQueuedState.RECONCILING -> "Checking saved job"
        GatewayQueuedState.BLOCKED -> "Needs attention"
    }
}

internal fun gatewayQueueWaitingState(
    observation: GatewayAvailability?,
    profileUid: String,
    now: Long,
    count: Int = 0,
    runId: String? = null,
    gallery: Boolean = false
): GatewayQueuedChatState {
    val route = observation?.takeIf { profileUid.isNotBlank() && it.gatewayProfileUid == profileUid }?.fresh(now)
    val missingModel = !gallery && GatewayQueueModelAdmission.selectedModelMissing(route, profileUid, now)
    val unsupported = route?.isOnline == true && !route.conversationSyncSupported && route.freshnessRemainingMillis(now) > 0
    val phoneSettingsRequired = route?.status in setOf(
        GatewayAvailabilityStatus.ACCESS_DENIED,
        GatewayAvailabilityStatus.CONFIGURATION_REQUIRED,
        GatewayAvailabilityStatus.INCOMPATIBLE
    )
    val backendSettingsRequired = route?.status == GatewayAvailabilityStatus.NOT_READY &&
        route.freshnessRemainingMillis(now) > 0 &&
        route.failureCode in setOf("BACKEND_CONFIGURATION_INVALID", "BACKEND_METADATA_DENIED", "BACKEND_TLS_FAILED", "BACKEND_ROUTE_UNSUPPORTED")
    val needsAttention = missingModel || unsupported || phoneSettingsRequired || backendSettingsRequired
    return GatewayQueuedChatState(
        state = if (needsAttention) GatewayQueuedState.BLOCKED else GatewayQueuedState.WAITING_FOR_GATEWAY,
        queuedCount = count,
        message = when {
            missingModel -> "Restore the selected model on your computer. Your saved message will continue when it is ready."
            unsupported -> "Update Gateway on your computer to send this saved message."
            phoneSettingsRequired -> "Check the connection and access settings for this Gateway. Your message is saved."
            backendSettingsRequired -> "Check the AI Engine settings in Gateway on your computer. Your message is saved."
            else -> "Your message is saved and will continue automatically."
        },
        runId = runId,
        blocker = GatewayQueueBlocker(
            kind = if (needsAttention) GatewayQueueBlockerKind.CONFIGURATION else GatewayQueueBlockerKind.CONNECTION,
            connectionProfileUid = profileUid.takeIf { phoneSettingsRequired }
        ),
        waitingForSelectedModel = !gallery && route?.status == GatewayAvailabilityStatus.MODEL_LOADING && route.freshnessRemainingMillis(now) > 0
    )
}
