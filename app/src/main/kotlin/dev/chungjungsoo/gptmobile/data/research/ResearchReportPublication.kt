package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import kotlinx.serialization.Serializable

@Serializable
enum class ResearchPublicationState { SAVED, ATTACHED, DRAWN }

/** Bytes and the attachment outbox are one atomic record, fenced by the accepted attempt. */
@Serializable
data class ResearchReportPublication(
    val schemaVersion: Int = 1,
    val rootWorkId: String,
    val chatId: Int,
    val attemptId: String,
    val attemptGeneration: Long,
    val runId: String,
    val revision: Long,
    val previousDigest: String?,
    val policyDigest: String,
    val text: String,
    val receipt: ResearchDeliveryReceipt,
    val state: ResearchPublicationState = ResearchPublicationState.SAVED,
    val messageId: Int? = null,
    val savedAtMillis: Long,
    val attachedAtMillis: Long? = null,
    val drawnAtMillis: Long? = null
) {
    init {
        require(schemaVersion == 1 && rootWorkId.isNotBlank() && chatId > 0 && attemptId.isNotBlank() && attemptGeneration >= 0 && revision > 0)
        require(text.isNotBlank() && text.length <= 120_000 && receipt.matchesRevision(text)) { "RESEARCH_REPORT_BYTES_CHANGED" }
        require(state == ResearchPublicationState.SAVED || messageId != null && messageId > 0 && attachedAtMillis != null)
        require(state != ResearchPublicationState.DRAWN || drawnAtMillis != null)
    }

    fun acknowledge(messageId: Int, digest: String, drawn: Boolean, now: Long): ResearchReportPublication {
        require(messageId > 0 && digest == receipt.revisionId) { "RESEARCH_REPORT_ATTACHMENT_CHANGED" }
        require(this.messageId == null || this.messageId == messageId) { "RESEARCH_REPORT_ATTACHMENT_OWNER_CHANGED" }
        return copy(
            state = if (drawn || state == ResearchPublicationState.DRAWN) ResearchPublicationState.DRAWN else ResearchPublicationState.ATTACHED,
            messageId = messageId,
            attachedAtMillis = attachedAtMillis ?: now,
            drawnAtMillis = if (drawn) drawnAtMillis ?: now else drawnAtMillis
        )
    }
}
