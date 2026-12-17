package dev.chungjungsoo.gptmobile.data.queue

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
    val blocker: GatewayQueueBlocker? = null
) {
    fun queuePositionLabel(nowMillis: Long = System.currentTimeMillis()): String? =
        if (state == GatewayQueuedState.QUEUED) position?.label(nowMillis) ?: "Position unavailable" else null

    val label: String get() = when (state) {
        GatewayQueuedState.SENDING -> "Sending…"
        GatewayQueuedState.PREPARING -> "Preparing model…"
        GatewayQueuedState.QUEUED -> "Queued"
        GatewayQueuedState.WAITING_FOR_GATEWAY -> "Queued — awaiting Gateway connection"
        GatewayQueuedState.RUNNING -> "Running"
        GatewayQueuedState.RECONCILING -> "Checking saved job"
        GatewayQueuedState.BLOCKED -> "Needs attention"
    }
}
