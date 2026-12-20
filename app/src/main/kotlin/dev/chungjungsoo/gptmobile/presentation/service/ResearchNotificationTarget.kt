package dev.chungjungsoo.gptmobile.presentation.service

import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.savedResearchReportId
import java.util.UUID

/** Build the target from the committed owner, never the foreground service's last seen chat. */
internal data class ResearchNotificationTarget(
    val eventId: String,
    val chatId: Int,
    val messageId: Int,
    val partial: Boolean,
    val readable: Int,
    val target: Int,
    val reportId: String
)

internal fun researchNotificationTarget(
    settled: ResearchExecutionRecord,
    attemptId: String,
    runId: String,
    messageId: Int,
    revision: String?
): ResearchNotificationTarget? {
    val attempt = settled.attempt
    val accepted = settled.accepted
    if (attempt.attemptId != attemptId || revision.isNullOrBlank() || attempt.checkpointId != revision) return null
    if (accepted.chatId <= 0 || messageId <= 0 || attempt.readableSources <= 0) return null
    if (attempt.state != ResearchAttemptState.COMPLETED && attempt.state != ResearchAttemptState.PARTIAL) return null
    val receipt = settled.receipts.lastOrNull() ?: return null
    if (receipt.attemptId != attemptId || receipt.generation != attempt.generation || receipt.runId != runId || receipt.state != attempt.state) return null
    // MainActivity accepts a UUID. Separate turns and continuations keep distinct intents, even in one chat.
    val eventId = UUID.nameUUIDFromBytes("research/${accepted.taskId}/$attemptId/$revision".toByteArray()).toString()
    return ResearchNotificationTarget(
        eventId,
        accepted.chatId,
        messageId,
        attempt.state != ResearchAttemptState.COMPLETED || attempt.readableSources < accepted.targetSources,
        attempt.readableSources,
        accepted.targetSources,
        savedResearchReportId(accepted.chatId, accepted.rootWorkId, runId, messageId, revision)
    )
}
