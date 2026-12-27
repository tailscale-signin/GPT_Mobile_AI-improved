package dev.chungjungsoo.gptmobile.data.agent.provider

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.DocumentContent as AnthropicDocumentContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.DocumentSource
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ImageContent as AnthropicImageContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ImageSource
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.MediaType
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.MessageContent as AnthropicMessageContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.MessageRole
import dev.chungjungsoo.gptmobile.data.dto.anthropic.common.TextContent as AnthropicTextContent
import dev.chungjungsoo.gptmobile.data.dto.anthropic.request.InputMessage
import dev.chungjungsoo.gptmobile.data.dto.google.common.Content
import dev.chungjungsoo.gptmobile.data.dto.google.common.Part
import dev.chungjungsoo.gptmobile.data.dto.google.common.Role as GoogleRole
import dev.chungjungsoo.gptmobile.data.dto.openai.common.ImageContent as OpenAIImageContent
import dev.chungjungsoo.gptmobile.data.dto.openai.common.ImageUrl
import dev.chungjungsoo.gptmobile.data.dto.openai.common.MessageContent as OpenAIMessageContent
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role as OpenAIRole
import dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent as OpenAITextContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseContentPart
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage
import dev.chungjungsoo.gptmobile.data.model.AttachmentProviderRef
import dev.chungjungsoo.gptmobile.data.model.AttachmentRemoteType
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExclusiveTurn
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayTurnRejected
import dev.chungjungsoo.gptmobile.data.repository.sendableAssistantContent
import dev.chungjungsoo.gptmobile.data.repository.validateResponseInputPartsOrThrow
import dev.chungjungsoo.gptmobile.llama.GatewayPerformancePreferences
import dev.chungjungsoo.gptmobile.util.ChatPhotoFiles
import dev.chungjungsoo.gptmobile.util.FileUtils
import dev.chungjungsoo.gptmobile.util.GatewayPhotoBudget
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

open class ProviderAttachmentEncoder @Inject constructor(
    @param:ApplicationContext private val context: Context?
) {
    data class EncodedToolMedia(val callId: String, val mimeType: String, val base64: String)

    /** Resolve only current managed references, verify immutable bytes, and bound each next-round payload. */
    open suspend fun toolMedia(exchanges: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange>, audio: Boolean = false): List<EncodedToolMedia> = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext emptyList()
        var remaining = 8L * 1024 * 1024
        exchanges.lastOrNull()?.results.orEmpty().flatMap { result ->
            result.media.take(4).mapNotNull { media ->
                if (!(media.mimeType in setOf("image/jpeg", "image/png", "image/webp", "image/gif") || audio && media.mimeType.startsWith("audio/")) ||
                    media.sizeBytes !in 1..minOf(4L * 1024 * 1024, remaining) ||
                    dev.chungjungsoo.gptmobile.data.agent.tool.McpMediaStore.managedReference(media.uri) != media
                ) {
                    return@mapNotNull null
                }
                val name = media.uri.removePrefix("gptmobile://media/")
                if (name == media.uri || '/' in name || '\\' in name || name in setOf(".", "..")) return@mapNotNull null
                val file = File(File(ctx.cacheDir, "mcp-media"), name)
                if (!file.isFile || file.length() != media.sizeBytes) return@mapNotNull null
                val bytes = file.readBytes()
                try {
                    check(dev.chungjungsoo.gptmobile.data.localmodel.PackageDigest.sha256(bytes) == media.sha256) { "Tool media changed before dispatch." }
                    remaining -= bytes.size
                    EncodedToolMedia(result.callId, media.mimeType, java.util.Base64.getEncoder().encodeToString(bytes))
                } finally {
                    bytes.fill(0)
                }
            }
        }
    }

    open fun gatewayPerformanceHeaders(): Map<String, String> =
        GatewayPerformancePreferences.headers(context)

    open suspend fun openAIChatMessages(
        turns: List<ConversationTurn>,
        systemPrompt: String?
    ): List<ChatMessage> = buildList {
        systemPrompt?.takeIf { it.isNotBlank() }?.let { prompt ->
            add(ChatMessage(OpenAIRole.SYSTEM, listOf(OpenAITextContent(prompt))))
        }
        turns.forEach { turn ->
            if (turn.userMessage.hasRenderableContent(isUser = true)) {
                add(openAIChatMessage(turn.userMessage, isUser = true))
            }
            turn.assistantMessage?.takeIf { it.hasRenderableContent(isUser = false) }?.let { message ->
                add(openAIChatMessage(message, isUser = false))
            }
        }
    }

    open suspend fun responsesInput(
        turns: List<ConversationTurn>,
        platformUid: String
    ): List<ResponseInputMessage> = buildList {
        turns.forEach { turn ->
            if (turn.userMessage.hasRenderableContent(isUser = true)) {
                add(responseInput(turn.userMessage, isUser = true, platformUid))
            }
            turn.assistantMessage?.takeIf { it.hasRenderableContent(isUser = false) }?.let { message ->
                add(responseInput(message, isUser = false, platformUid))
            }
        }
    }

    open suspend fun anthropicMessages(
        turns: List<ConversationTurn>,
        platformUid: String
    ): List<InputMessage> = buildList {
        turns.forEach { turn ->
            if (turn.userMessage.hasRenderableContent(isUser = true)) {
                add(anthropicMessage(turn.userMessage, MessageRole.USER, platformUid))
            }
            turn.assistantMessage?.takeIf { it.hasRenderableContent(isUser = false) }?.let { message ->
                add(anthropicMessage(message, MessageRole.ASSISTANT, platformUid))
            }
        }
    }

    open suspend fun googleContents(
        turns: List<ConversationTurn>,
        platformUid: String
    ): List<Content> = buildList {
        turns.forEach { turn ->
            if (turn.userMessage.hasRenderableContent(isUser = true)) {
                add(googleContent(turn.userMessage, GoogleRole.USER, platformUid))
            }
            turn.assistantMessage?.takeIf { it.hasRenderableContent(isUser = false) }?.let { message ->
                add(googleContent(message, GoogleRole.MODEL, platformUid))
            }
        }
    }

    private suspend fun openAIChatMessage(message: MessageV2, isUser: Boolean): ChatMessage {
        val content = mutableListOf<OpenAIMessageContent>()
        val text = message.modelVisibleText(isUser)
        if (text.isNotBlank()) content += OpenAITextContent(text)
        val exclusive = currentCoroutineContext()[GatewayExclusiveTurn]
        val budgets = if (isUser && message.attachments.isNotEmpty() && exclusive != null) {
            if (exclusive.photoCount !in 1..10 || message.attachments.size != exclusive.photoCount) {
                throw GatewayTurnRejected(GatewayTurnRejected.Reason.PHOTO)
            }
            GatewayPhotoBudget.shares(message.attachments.map { it.sizeBytes })
        } else {
            null
        }
        message.attachments.forEachIndexed { index, attachment ->
            val mimeType = attachment.uploadMimeType()
            if (!FileUtils.isImage(mimeType)) {
                throw IllegalStateException(
                    "This OpenAI-compatible Chat Completions provider supports image attachments only. " +
                        "Use an OpenAI Responses, Anthropic, or Gemini profile for document attachments."
                )
            }
            encodedAttachment(attachment, mimeType, budgets?.get(index)).let { encoded ->
                content += OpenAIImageContent(ImageUrl("data:${encoded.mimeType};base64,${encoded.base64Data}"))
            }
        }
        return ChatMessage(
            role = if (isUser) OpenAIRole.USER else OpenAIRole.ASSISTANT,
            content = content
        )
    }

    private suspend fun responseInput(
        message: MessageV2,
        isUser: Boolean,
        platformUid: String
    ): ResponseInputMessage {
        val text = message.modelVisibleText(isUser)
        if (message.attachments.isEmpty()) {
            return ResponseInputMessage(
                role = if (isUser) "user" else "assistant",
                content = ResponseInputContent.text(text)
            )
        }

        val parts = buildList {
            if (text.isNotBlank()) add(ResponseContentPart.text(text))
            message.attachments.forEach { attachment ->
                val mimeType = attachment.uploadMimeType()
                val providerRef = attachment.boundReference(platformUid, AttachmentRemoteType.OPENAI_FILE, mimeType)
                if (providerRef != null) {
                    if (FileUtils.isImage(mimeType)) {
                        add(ResponseContentPart.imageFile(providerRef.remoteId))
                    } else {
                        add(ResponseContentPart.file(providerRef.remoteId))
                    }
                } else if (FileUtils.isImage(mimeType)) {
                    encodedAttachment(attachment, mimeType).let { encoded ->
                        add(ResponseContentPart.image("data:${encoded.mimeType};base64,${encoded.base64Data}"))
                    }
                } else {
                    throw IllegalStateException("A document upload is missing. Retry the attachment before sending.")
                }
            }
        }
        validateResponseInputPartsOrThrow(text, parts.size, message.id)
        return ResponseInputMessage(
            role = if (isUser) "user" else "assistant",
            content = ResponseInputContent.parts(parts)
        )
    }

    private suspend fun anthropicMessage(
        message: MessageV2,
        role: MessageRole,
        platformUid: String
    ): InputMessage {
        val content = mutableListOf<AnthropicMessageContent>()
        val text = message.modelVisibleText(role == MessageRole.USER)
        if (text.isNotBlank()) content += AnthropicTextContent(text)
        message.attachments.forEach { attachment ->
            val mimeType = attachment.uploadMimeType()
            val providerRef = attachment.boundReference(platformUid, AttachmentRemoteType.ANTHROPIC_FILE, mimeType)
            if (providerRef != null) {
                when {
                    FileUtils.isImage(mimeType) ->
                        content += AnthropicImageContent(ImageSource.file(providerRef.remoteId))
                    mimeType == "application/pdf" || mimeType.startsWith("text/") ->
                        content += AnthropicDocumentContent(DocumentSource.file(providerRef.remoteId))
                    else -> throw IllegalStateException(
                        "Anthropic document attachments currently support PDF and text files. " +
                            "Convert ${attachment.resolvedDisplayName} to PDF or text before sending."
                    )
                }
            } else if (FileUtils.isImage(mimeType)) {
                encodedAttachment(attachment, mimeType).let { encoded ->
                    content += AnthropicImageContent(
                        ImageSource.base64(encoded.mimeType.toAnthropicMediaType(), encoded.base64Data)
                    )
                }
            } else if (mimeType == "application/pdf") {
                encodedAttachment(attachment, mimeType).let { encoded ->
                    content += AnthropicDocumentContent(
                        DocumentSource.base64(encoded.mimeType, encoded.base64Data)
                    )
                }
            } else {
                throw IllegalStateException("A document upload is missing. Retry the attachment before sending.")
            }
        }
        return InputMessage(role, content)
    }

    private suspend fun googleContent(
        message: MessageV2,
        role: GoogleRole,
        platformUid: String
    ): Content {
        val parts = mutableListOf<Part>()
        val text = message.modelVisibleText(role == GoogleRole.USER)
        if (text.isNotBlank()) parts += Part.text(text)
        message.attachments.forEach { attachment ->
            val mimeType = attachment.uploadMimeType()
            val providerRef = attachment.boundReference(platformUid, AttachmentRemoteType.GOOGLE_FILE, mimeType)
            if (providerRef != null) {
                parts += Part.fileData(providerRef.mimeType, providerRef.remoteId)
            } else {
                encodedAttachment(attachment, mimeType).let { encoded ->
                    parts += Part.inlineData(encoded.mimeType, encoded.base64Data)
                }
            }
        }
        return Content(role, parts)
    }

    // Replayed provider inputs can arrive without a new upload pass. A remote photo must
    // still identify this exact normalized attachment. Rebuild from local storage otherwise.
    private fun ChatAttachment.boundReference(platformUid: String, type: AttachmentRemoteType, mime: String): AttachmentProviderRef? {
        val ref = providerRefFor(platformUid)?.takeIf { it.remoteType == type && it.remoteId.isNotBlank() } ?: return null
        if (!FileUtils.isImage(mime) && !FileUtils.isImage(ref.mimeType)) return ref
        return ref.takeIf {
            mime == it.mimeType && !preparedImageDigest.isNullOrBlank() && it.contentSha256 == preparedImageDigest
        }
    }

    private fun ChatAttachment.uploadMimeType(): String = mimeType.ifBlank {
        context?.let { FileUtils.getMimeType(it, filePathForDisplay) } ?: FileUtils.getMimeTypeFromPath(filePathForDisplay)
    }

    // A missing media part is a failed request, even when the caption alone is renderable.
    // Never reuse a path-keyed payload across sends. A retry may see regenerated or replaced bytes.
    private suspend fun encodedAttachment(attachment: ChatAttachment, mimeType: String, gatewayBytes: Int? = null): FileUtils.EncodedImage = withContext(Dispatchers.IO) {
        val ctx = requireNotNull(context) { "Attachment storage is unavailable. Reopen this chat and retry." }
        require(FileUtils.isSupportedUploadMimeType(mimeType)) { "Unsupported attachment format. Choose another file." }
        val image = FileUtils.isImage(mimeType)
        val source = if (image) FileUtils.resolveChatImage(ctx, attachment) else attachment
        try {
            val encoded = if (gatewayBytes != null && image && source.sizeBytes > gatewayBytes) {
                ChatPhotoFiles.encodeGateway(ctx, File(source.preparedFilePath), gatewayBytes)
                    ?: throw GatewayTurnRejected(GatewayTurnRejected.Reason.SIZE)
            } else {
                FileUtils.encodeFileForUpload(ctx, source.filePathForDisplay, source.mimeType.ifBlank { mimeType })
            }
            requireNotNull(encoded?.takeIf { it.base64Data.isNotBlank() && (!image || FileUtils.isImage(it.mimeType)) }) {
                "ATTACHMENT_UNAVAILABLE: An attachment could not be read. Retry it or choose the file again."
            }
        } finally {
            // A regenerated inline derivative belongs only to this encoding attempt.
            if (image && source.preparedFilePath != attachment.preparedFilePath && source.preparedFilePath != attachment.localFilePath) {
                File(source.preparedFilePath).delete()
            }
        }
    }

    private fun MessageV2.hasRenderableContent(isUser: Boolean): Boolean = modelVisibleText(isUser).isNotBlank() || attachments.isNotEmpty()

    private fun MessageV2.modelVisibleText(isUser: Boolean): String = if (isUser) content else sendableAssistantContent()

    private fun String.toAnthropicMediaType(): MediaType = when {
        contains("png") -> MediaType.PNG
        contains("gif") -> MediaType.GIF
        contains("webp") -> MediaType.WEBP
        else -> MediaType.JPEG
    }
}
