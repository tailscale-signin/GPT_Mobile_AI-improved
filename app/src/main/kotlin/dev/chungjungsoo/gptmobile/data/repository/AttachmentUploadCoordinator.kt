package dev.chungjungsoo.gptmobile.data.repository

import android.content.Context
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localmodel.PackageDigest
import dev.chungjungsoo.gptmobile.data.model.AttachmentProviderRef
import dev.chungjungsoo.gptmobile.data.model.AttachmentRemoteType
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.AnthropicAPI
import dev.chungjungsoo.gptmobile.data.network.GoogleAPI
import dev.chungjungsoo.gptmobile.data.network.OpenAIAPI
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.UploadedProviderFile
import dev.chungjungsoo.gptmobile.util.DocumentExtraction
import dev.chungjungsoo.gptmobile.util.FileUtils
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AttachmentUploadCoordinator @Inject constructor(
    private val openAIAPI: OpenAIAPI,
    private val anthropicAPI: AnthropicAPI,
    private val googleAPI: GoogleAPI
) {
    suspend fun prepareLocalAttachment(context: Context, filePath: String): ChatAttachment? = withContext(Dispatchers.IO) {
        val preparationResult = FileUtils.prepareAttachmentForUpload(context, filePath) ?: return@withContext null
        val preparedFilePath = preparationResult.preparedFilePath
        val dimensions = FileUtils.getImageDimensionsForDisplay(context, preparedFilePath)
        val document = if (FileUtils.isImage(preparationResult.mimeType) || FileUtils.isAudioUpload(preparationResult.mimeType)) {
            null
        } else {
            // PDFs can still use native visual understanding when no text layer is present.
            if (preparationResult.mimeType == "application/pdf") {
                runCatching { DocumentExtraction.extract(context, File(preparedFilePath), preparationResult.mimeType) }.getOrNull()
            } else {
                DocumentExtraction.extract(context, File(preparedFilePath), preparationResult.mimeType)
            }
        }
        ChatAttachment(
            localFilePath = filePath,
            preparedFilePath = preparedFilePath,
            displayName = File(filePath).name,
            preparedImageDigest = preparationResult.imageDigest,
            mimeType = preparationResult.mimeType,
            sizeBytes = FileUtils.getFileSize(context, preparedFilePath),
            width = dimensions?.first,
            height = dimensions?.second,
            extractedText = document?.text,
            extractionNote = document?.note,
            wasResized = preparationResult.wasResized
        )
    }

    /** Prepare as a batch on IO. No uploads should start while any selected image is unreadable. */
    internal suspend fun resolveProviderImages(context: Context, messages: List<MessageV2>): List<MessageV2> = withContext(Dispatchers.IO) {
        messages.map { message ->
            val attachments = message.attachments.map { attachment ->
                ensureActive()
                if (FileUtils.isImage(resolveMimeType(attachment))) {
                    val verified = FileUtils.resolveChatImage(context, attachment)
                    // Old file IDs have no binding to the normalized bytes, including after a cache rebuild.
                    verified.copy(
                        providerRefs = verified.providerRefs.filter {
                            it.mimeType == verified.mimeType && !it.contentSha256.isNullOrBlank() && it.contentSha256 == verified.preparedImageDigest
                        }
                    )
                } else {
                    attachment
                }
            }
            if (attachments == message.attachments) message else message.copy(attachments = attachments)
        }
    }

    private suspend fun imageDigest(attachment: ChatAttachment): String? = withContext(Dispatchers.IO) {
        if (!FileUtils.isImage(resolveMimeType(attachment))) return@withContext null
        val file = File(resolveUploadFilePath(attachment))
        if (!file.isFile || file.length() !in 1..FileUtils.MAX_UPLOAD_SIZE_BYTES) return@withContext null
        PackageDigest.sha256(file) { ensureActive() }
    }

    suspend fun ensureMessageAttachmentsForPlatform(message: MessageV2, platform: PlatformV2): MessageV2 {
        if (message.attachments.isEmpty()) return message
        val config = ProviderRequestConfig(platform.apiUrl, platform.token)
        val type = when (platform.compatibleType) {
            ClientType.OPENAI -> AttachmentRemoteType.OPENAI_FILE
            ClientType.ANTHROPIC -> AttachmentRemoteType.ANTHROPIC_FILE
            ClientType.GOOGLE -> AttachmentRemoteType.GOOGLE_FILE
            else -> return message
        }
        // Cache eviction can occur between preparing the turn and starting uploads. Verify the
        // whole selection before a single remote lookup, including references from old backups.
        val digests = message.attachments.map { attachment ->
            val digest = imageDigest(attachment)
            require(!FileUtils.isImage(resolveMimeType(attachment)) || digest != null) {
                "IMAGE_UNAVAILABLE: The photo is no longer readable. Retry or choose it again."
            }
            require(attachment.preparedImageDigest == null || attachment.preparedImageDigest == digest) {
                "IMAGE_UNAVAILABLE: The photo changed or could not be read. Choose it again before sending."
            }
            digest
        }
        val updatedAttachments = coroutineScope {
            message.attachments.mapIndexed { index, attachment ->
                async { ensureReference(attachment, digests[index], platform.uid, type, config) }
            }.awaitAll()
        }
        return if (updatedAttachments == message.attachments) message else message.copy(attachments = updatedAttachments)
    }

    suspend fun validateInlineAttachmentBudget(
        contextTurns: List<ConversationTurn>,
        maxInlineBytes: Long = MAX_SAFE_INLINE_BYTES
    ) {
        var remaining = maxInlineBytes
        for (turn in contextTurns) {
            for (message in listOfNotNull(turn.userMessage, turn.assistantMessage)) {
                for (attachment in message.attachments) {
                    val file = File(resolveUploadFilePath(attachment))
                    val length = if (file.isFile) file.length() else 0L
                    // A truncated photo will be rebuilt. Do not allow it to evade the batch budget.
                    val size = if (length == 0L || FileUtils.isImage(resolveMimeType(attachment))) {
                        maxOf(length, attachment.sizeBytes)
                    } else {
                        length
                    }
                    check(size <= remaining) {
                        "These attachments are too large to upload safely on this provider. Remove some files or use OpenAI, Anthropic, or Google."
                    }
                    remaining -= size
                }
            }
        }
    }

    private suspend fun ensureReference(
        attachment: ChatAttachment,
        digest: String?,
        platformUid: String,
        type: AttachmentRemoteType,
        config: ProviderRequestConfig
    ): ChatAttachment {
        val mimeType = resolveMimeType(attachment)
        val existing = attachment.providerRefFor(platformUid)
        if (existing != null &&
            existing.remoteId.isNotBlank() &&
            existing.remoteType == type &&
            existing.contentSha256 == digest &&
            existing.mimeType == mimeType
        ) {
            val available = when (type) {
                AttachmentRemoteType.OPENAI_FILE -> openAIAPI.isFileAvailable(existing.remoteId, config)
                AttachmentRemoteType.ANTHROPIC_FILE -> anthropicAPI.isFileAvailable(existing.remoteId, config)
                AttachmentRemoteType.GOOGLE_FILE -> !existing.remoteName.isNullOrBlank() && googleAPI.isFileAvailable(existing.remoteName, config)
            }
            if (available) return attachment
        }

        val path = resolveUploadFilePath(attachment)
        // Retain the original filename locally, without disclosing it to the provider.
        val name = if (digest == null) attachment.resolvedDisplayName else "photo." + mimeType.substringAfter('/')
        val upload: UploadedProviderFile = when (type) {
            AttachmentRemoteType.OPENAI_FILE -> openAIAPI.uploadFile(path, name, mimeType, config)
            AttachmentRemoteType.ANTHROPIC_FILE -> anthropicAPI.uploadFile(path, name, mimeType, config)
            AttachmentRemoteType.GOOGLE_FILE -> googleAPI.uploadFile(path, name, mimeType, config)
        }
        val id = if (type == AttachmentRemoteType.GOOGLE_FILE) upload.uri?.takeIf { it.isNotBlank() } ?: upload.id else upload.id
        require(id.isNotBlank() && (digest == null || upload.mimeType == mimeType && digest == imageDigest(attachment))) {
            "ATTACHMENT_CHANGED: The upload could not be verified. Check the attachment before retrying."
        }
        return attachment.upsertProviderRef(
            AttachmentProviderRef(
                platformUid = platformUid,
                remoteType = type,
                remoteId = id,
                remoteName = upload.name.takeIf { type == AttachmentRemoteType.GOOGLE_FILE },
                mimeType = upload.mimeType,
                uploadedAt = System.currentTimeMillis() / 1000,
                contentSha256 = digest
            )
        )
    }

    private fun resolveUploadFilePath(attachment: ChatAttachment): String = attachment.preparedFilePath.ifBlank { attachment.localFilePath }

    private fun resolveMimeType(attachment: ChatAttachment): String = attachment.mimeType.ifBlank {
        FileUtils.getMimeTypeFromPath(resolveUploadFilePath(attachment))
    }

    companion object {
        const val MAX_SAFE_INLINE_BYTES = 12L * 1024 * 1024
    }
}
