package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedRequestedPolicy
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptPresentationTest {
    private val prompt = MessageV2(chatId = 7, content = "Explain this design.", platformType = null)
    private val ultra = ChatMcpToolConfig(intelligenceEffort = IntelligenceEffort.ULTRA)
    private val converter = AssistantTimelineListConverter()

    @Test
    fun galleryMarkerSurvivesStorageWithoutPuttingReviewedKeywordsInThePrompt() {
        val options = dev.chungjungsoo.gptmobile.data.model.WebSearchOptions(query = "reviewed keywords")
        val tools = ultra.copy(galleryOnly = true, webSearch = options)
        val sent = prompt.withPromptPresentation(tools, true).withPromptPresentation(tools, true)
        val serialized = converter.fromList(sent.timeline)
        assertFalse(serialized.contains(options.query))
        assertEquals(1, converter.fromString(serialized).count { it.galleryRequest })
        assertTrue(sent.isUltraPrompt())
        assertFalse(converter.fromList(prompt.withPromptPresentation(ultra, true).timeline).contains("galleryRequest"))
    }

    @Test
    fun onlyAvailableUltraMarksUserPrompts() {
        for (level in IntelligenceEffort.entries) {
            val turn = prompt.withPromptPresentation(ChatMcpToolConfig(intelligenceEffort = level), ultraEnabled = true)
            assertEquals(level == IntelligenceEffort.ULTRA, turn.isUltraPrompt())
        }
        assertSame(prompt, prompt.withPromptPresentation(ChatMcpToolConfig(), ultraEnabled = true))
        // A disabled Ultra stop resolves to PRO at acceptance. Its prompt follows that same route.
        val fallback = prompt.withPromptPresentation(ultra, ultraEnabled = false)
        assertFalse(fallback.isUltraPrompt())
        assertEquals(IntelligenceEffort.PRO, fallback.promptPresentationEffort())
        assertSame(fallback, fallback.withPromptPresentation(ultra, ultraEnabled = true))
        val assistant = prompt.copy(platformType = "profile")
        assertSame(assistant, assistant.withPromptPresentation(ultra, ultraEnabled = true))
        assertFalse(prompt.withPromptPresentation(ultra, ultraEnabled = true).copy(platformType = "profile").isUltraPrompt())
    }

    @Test
    fun queuedCombinedUsesTheAcceptedLevelEvenWhenProHasTheSameNumericStop() {
        val context = CombinedExecutionContext(
            requested = CombinedRequestedPolicy(settings = ConversationCombinedSettings(effort = 100), userPrompt = prompt.content),
            rootBudgetId = "turn-7"
        )
        for (level in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val tools = ChatMcpToolConfig(intelligenceEffort = level, combined = context)
            val payload = Json.encodeToString(PendingPromptPayload(tools = tools))
            val queued = PendingPrompt("id", prompt.chatId, prompt.content, payload, 1L)
            val turn = prompt.withPromptPresentation(queued.details().tools, ultraEnabled = true)
            assertEquals(level == IntelligenceEffort.ULTRA, turn.isUltraPrompt())
        }
    }

    @Test
    fun submittedProAndUltraKeepTheirAppearanceAfterSliderChangesAndRestore() {
        for (level in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val tools = ChatMcpToolConfig(intelligenceEffort = level)
            val sent = prompt.withPromptPresentation(tools, ultraEnabled = true)
            val restored = sent.copy(timeline = converter.fromString(converter.fromList(sent.timeline)))
            val other = if (level == IntelligenceEffort.PRO) IntelligenceEffort.ULTRA else IntelligenceEffort.PRO
            assertEquals(level, restored.promptPresentationEffort())
            assertEquals(level, restored.withPromptPresentation(tools.copy(intelligenceEffort = other), true).promptPresentationEffort())
            assertEquals(1, restored.timeline.count { it.proPrompt || it.ultraPrompt })
        }
    }

    @Test
    fun roomAndBackupKeepOneMarkerAlongsideVoiceAndExistingMetadata() {
        val existing = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, content = "Saved notice")
        val source = prompt.copy(timeline = listOf(existing))
        val tools = ultra.copy(voiceResponsePolicy = VoiceResponsePolicy.CONVERSATIONAL)
        val sent = source.withPromptPresentation(tools, ultraEnabled = true)
        val saved = sent.copy(id = 11, timeline = converter.fromString(converter.fromList(sent.timeline)))
        val restored = Json.decodeFromString<MessageV2>(Json.encodeToString(saved))
        assertTrue(restored.isUltraPrompt())
        assertEquals(prompt.content, restored.content)
        assertEquals(existing, restored.timeline.first())
        assertEquals(VoiceResponsePolicy.CONVERSATIONAL, VoiceResponsePresentation.resolve(listOf(restored)))
        assertEquals("", restored.timeline.single { it.ultraPrompt }.content)
        assertEquals(1, restored.withPromptPresentation(tools, ultraEnabled = true).timeline.count { it.ultraPrompt })
        assertFalse(converter.fromList(source.timeline).contains("ultraPrompt"))
        assertFalse(prompt.copy(timeline = converter.fromString("""[{"type":"NOTICE"}]""")).isUltraPrompt())
    }
}
