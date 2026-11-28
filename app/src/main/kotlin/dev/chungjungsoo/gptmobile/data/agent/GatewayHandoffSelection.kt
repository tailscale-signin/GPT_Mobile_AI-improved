package dev.chungjungsoo.gptmobile.data.agent

/** A local failed retry cannot erase the identity of a still-owned remote handoff. */
internal object GatewayHandoffSelection {
    data class Owner(val runId: String, val chatId: Int, val profileUid: String, val userMessageId: Int, val assistantMessageId: Int, val jobId: String?, val createdAt: Long, val ownershipFence: Long)

    fun forTask(
        runs: List<Owner>,
        chatId: Int,
        profileUid: String,
        sourceMessageId: Int,
        taskMessageIds: Set<Int>,
        currentRunId: String,
        includeCurrent: Boolean = false
    ): Owner? {
        val candidates = runs.filter {
            it.chatId == chatId &&
                it.profileUid == profileUid &&
                !it.jobId.isNullOrBlank() &&
                (it.userMessageId == sourceMessageId || it.assistantMessageId in taskMessageIds)
        }
        if (includeCurrent) candidates.singleOrNull { it.runId == currentRunId }?.let { return it }
        // Keep a canceled/terminal bound owner in the selection. Only its verified
        // remote status can authorize another stage; never fall back to an older job.
        return candidates.filter { it.runId != currentRunId }
            .maxWithOrNull(compareBy<Owner> { it.createdAt }.thenBy { it.userMessageId }.thenBy { it.ownershipFence }.thenBy { it.runId })
    }
}
