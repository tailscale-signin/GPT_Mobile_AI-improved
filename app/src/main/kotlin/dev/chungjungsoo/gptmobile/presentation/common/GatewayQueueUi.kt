package dev.chungjungsoo.gptmobile.presentation.common

import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedChatState
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedState

internal object GatewayQueueUi {
    const val SAVED_LOCALLY = "Saved on this device"

    // A new Gateway chat acquires a remote conversation only after its first submission.
    fun showRoom(attached: Boolean, pending: Int, active: Boolean, queue: GatewayQueuedChatState?): Boolean =
        attached || pending > 0 || active || queue != null

    // An active local run can also own a waiting or blocked dispatch.
    fun isGenerating(active: Boolean, queue: GatewayQueuedChatState?, serverWorking: Boolean): Boolean =
        serverWorking || (queue?.let { it.state == GatewayQueuedState.RUNNING } ?: active)

    fun showDetails(queue: GatewayQueuedChatState): Boolean = when (queue.state) {
        GatewayQueuedState.RUNNING, GatewayQueuedState.SENDING -> false
        GatewayQueuedState.PREPARING -> queue.canCancelUnsubmitted
        GatewayQueuedState.QUEUED, GatewayQueuedState.WAITING_FOR_GATEWAY, GatewayQueuedState.RECONCILING, GatewayQueuedState.BLOCKED -> true
    }

    /** Ordinary reconnects are automatic; retain explicit recovery for blocked or uncertain jobs. */
    fun showManualCheck(queue: GatewayQueuedChatState, debugMode: Boolean): Boolean = when (queue.state) {
        GatewayQueuedState.WAITING_FOR_GATEWAY -> debugMode
        GatewayQueuedState.RECONCILING, GatewayQueuedState.BLOCKED -> true
        else -> false
    }

    // Keep background model preparation silent even when a saved message can be stopped.
    fun message(queue: GatewayQueuedChatState): String? =
        queue.message?.takeUnless { queue.state == GatewayQueuedState.PREPARING || it == queue.label }
}
