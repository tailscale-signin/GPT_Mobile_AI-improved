package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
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
}
