package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Immutable
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File

@Immutable
data class ChatAttachmentDraft(
    val sourceFilePath: String,
    val preparedFilePath: String? = null,
    val attachment: ChatAttachment? = null,
    val mimeType: String = "",
    val status: Status = Status.Preparing,
    val cleanupOnDiscard: Boolean = true,
    val notice: String? = null,
    val errorMessage: String? = null
) {
    val id: String = sourceFilePath
    val displayName: String = attachment?.resolvedDisplayName ?: File(preparedFilePath ?: sourceFilePath).name

    enum class Status {
        Preparing,
        Ready,
        Failed
    }

    companion object {
        fun fromAttachment(attachment: ChatAttachment): ChatAttachmentDraft = ChatAttachmentDraft(
            sourceFilePath = attachment.localFilePath,
            preparedFilePath = attachment.preparedFilePath,
            attachment = attachment,
            mimeType = attachment.mimeType,
            status = Status.Ready,
            cleanupOnDiscard = false
        )
    }
}

internal fun ChatAttachment.isChatPhoto(): Boolean = mimeType.startsWith("image/", ignoreCase = true) ||
    (mimeType.isBlank() && chatImageName(filePathForDisplay))

internal fun ChatAttachmentDraft.isChatPhoto(): Boolean = attachment?.isChatPhoto() ?: (
    mimeType.startsWith("image/", ignoreCase = true) || (mimeType.isBlank() && chatImageName(sourceFilePath))
    )

/** A photo imported for extraction keeps that restriction even after unlocking a new chat. */
internal fun List<ChatAttachmentDraft>.studioPhotoPaths(extractionOnly: Set<String>): List<String> =
    filter { it.status == ChatAttachmentDraft.Status.Ready && it.sourceFilePath !in extractionOnly && it.isChatPhoto() }
        .map { it.sourceFilePath }

private fun chatImageName(path: String) = path.substringAfterLast('.', "").lowercase() in
    setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "avif")
