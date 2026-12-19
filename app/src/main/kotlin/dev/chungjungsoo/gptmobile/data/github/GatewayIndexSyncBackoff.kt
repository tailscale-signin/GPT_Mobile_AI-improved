package dev.chungjungsoo.gptmobile.data.github

/** Process-local scheduling hints only; the encrypted mirror remains the authority for continuation. */
internal class GatewayIndexSyncBackoff {
    internal data class State(val pageSize: Int = 16, val retryAtMillis: Long = 0, val failures: Int = 0, val checkpoint: String? = null)

    private val states = linkedMapOf<String, State>()

    fun pageSize(scope: String, nowMillis: Long): Int? = states[scope].let { state ->
        if (state != null && nowMillis < state.retryAtMillis) null else state?.pageSize ?: 16
    }

    fun record(scope: String, nowMillis: Long, completed: Boolean?, recovery: GatewayIndexSyncObservation.Recovery?, stage: GatewayIndexSyncProgress.Stage): State {
        if (completed == true) {
            states.remove(scope)
            return State()
        }
        val old = states[scope] ?: State()
        val mirror = recovery?.mirror
        val checkpoint = mirror?.takeIf { it.transferState == GatewayRepositoryIndexMirror.TransferObservation.RETAINED }
            ?.let { "${it.transferRevision}:${it.transferOffset}:${it.transferCursorHash}" }
        val advanced = recovery?.hasCommittedProgress == true &&
            recovery.remote.acceptance != GatewayIndexSyncObservation.RemoteAcceptance.UNKNOWN &&
            checkpoint != null &&
            checkpoint != old.checkpoint
        val stalledCommit = stage == GatewayIndexSyncProgress.Stage.TRANSFER_COMMIT && checkpoint != null && checkpoint == old.checkpoint && !advanced
        val failures = if (advanced) 0 else (old.failures + 1).coerceAtMost(5)
        val pageSize = when {
            stalledCommit -> (old.pageSize / 2).coerceAtLeast(1)
            advanced -> (old.pageSize * 2).coerceAtMost(16)
            else -> old.pageSize
        }
        val waitMillis = if (advanced) 0L else (5_000L shl (failures - 1)).coerceAtMost(60_000)
        val state = State(pageSize, nowMillis + waitMillis, failures, checkpoint ?: old.checkpoint)
        states.remove(scope)
        states[scope] = state
        while (states.size > 32) states.remove(states.keys.first())
        return state
    }
}
