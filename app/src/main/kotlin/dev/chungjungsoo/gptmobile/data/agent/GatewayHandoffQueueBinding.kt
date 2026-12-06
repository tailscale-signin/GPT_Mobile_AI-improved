package dev.chungjungsoo.gptmobile.data.agent

/** Identity of the original task that must settle before a later instruction is admitted. */
@kotlinx.serialization.Serializable
data class GatewayHandoffQueueBinding(
    val chatId: Int,
    val profileUid: String,
    val endpoint: String,
    val model: String,
    val gatewayId: String,
    val principalId: String,
    val conversationId: String,
    val conversationRevision: Long,
    val jobId: String,
    val runId: String,
    val sourceMessageId: Int,
    val assistantMessageId: Int,
    val remoteState: String = "waiting_for_client_tool"
) {
    val canReturnResults: Boolean get() = remoteState.equals("waiting_for_client_tool", true)

    fun recovery(): TaskResumeDescriptor = TaskResumeDescriptor("$chatId:$sourceMessageId", sourceMessageId, runId, TaskRecoveryAction.CONTINUE_RUN)

    fun matchesRecovery(text: String, descriptor: TaskResumeDescriptor?): Boolean =
        text == CONTINUATION_TEXT && descriptor == recovery()

    companion object {
        const val CONTINUATION_TEXT = "Continue the original Gateway task from its saved tool results. Return the exact pending results before starting another task; do not repeat completed operations."
    }
}
