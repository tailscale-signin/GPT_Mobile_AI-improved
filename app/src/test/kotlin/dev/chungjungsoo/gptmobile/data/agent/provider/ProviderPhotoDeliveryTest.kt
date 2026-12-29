package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AttachmentProviderRef
import dev.chungjungsoo.gptmobile.data.model.AttachmentRemoteType
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class ProviderPhotoDeliveryTest {
    @Test fun storageUnavailableNeverBecomesATextOnlyRequest() {
        val encoder = ProviderAttachmentEncoder(null)
        val photo = ChatAttachment("original.jpg", "evicted.jpg", "original.jpg", "image/jpeg", 1024)
        for (caption in listOf("", "What is the meaning of this photo?")) {
            val message = MessageV2(content = caption, platformType = null, attachments = listOf(photo))
            val turns = listOf(ConversationTurn(message, null, true))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { encoder.openAIChatMessages(turns, null) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { encoder.responsesInput(turns, "openai") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { encoder.anthropicMessages(turns, "anthropic") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { encoder.googleContents(turns, "google") } }
        }
    }

    @Test fun onlyBoundPhotoReferencesSurviveProviderReplay() {
        val encoder = ProviderAttachmentEncoder(null)
        val digest = "a".repeat(64)
        val photo = ChatAttachment("original.jpg", "evicted.jpg", "original.jpg", "image/jpeg", 1024, preparedImageDigest = digest)
        fun encode(attachment: ChatAttachment, ref: AttachmentProviderRef) = runBlocking {
            val message = MessageV2(content = "Please compare", platformType = null, attachments = listOf(attachment.copy(providerRefs = listOf(ref))))
            val turns = listOf(ConversationTurn(message, null, true))
            when (ref.remoteType) {
                AttachmentRemoteType.OPENAI_FILE -> encoder.responsesInput(turns, "profile").single()
                AttachmentRemoteType.ANTHROPIC_FILE -> encoder.anthropicMessages(turns, "profile").single()
                AttachmentRemoteType.GOOGLE_FILE -> encoder.googleContents(turns, "profile").single()
            }
        }
        for (type in AttachmentRemoteType.entries) {
            val bound = AttachmentProviderRef("profile", type, "file-current", mimeType = photo.mimeType, uploadedAt = 1L, contentSha256 = digest)
            encode(photo, bound)
            val legacy = bound.copy(contentSha256 = null)
            assertThrows(IllegalArgumentException::class.java) { encode(photo.copy(preparedImageDigest = null), legacy) }
            for (stale in listOf(legacy, bound.copy(platformUid = "other"), bound.copy(contentSha256 = "b".repeat(64)), bound.copy(mimeType = "image/png"))) {
                assertThrows(IllegalArgumentException::class.java) { encode(photo, stale) }
            }
        }
    }
}
