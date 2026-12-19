package dev.chungjungsoo.gptmobile.data.github

/** One bounded synchronization slice; no source text, host, credential or execution authority. */
internal class GatewayIndexSyncProgress {
    enum class Stage { WAITING_FOR_SYNC, ADMISSION, CAPABILITIES, STATUS_READ, CHECKPOINT_READ, TRANSFER_READ, TRANSFER_COMMIT, COMPLETE }

    val operationId: String = java.util.UUID.randomUUID().toString().replace("-", "")

    @Volatile var stage: Stage = Stage.WAITING_FOR_SYNC
        private set

    fun entering(next: Stage) {
        stage = next
    }
}
