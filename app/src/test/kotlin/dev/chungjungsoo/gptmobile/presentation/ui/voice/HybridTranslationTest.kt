package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridTranslationTest {
    @Test fun dictationKeepsTypedContextAndPunctuation() {
        val original = "What about fog?"
        val at = original.lastIndex
        val addition = dictationInsertion(original, at, at, " at night ")
        assertEquals("What about fog at night?", original.replaceRange(at, at, addition))
        assertEquals("What about rain?", original.replaceRange(11, at, dictationInsertion(original, 11, at, "rain")))
        assertEquals("", dictationInsertion(original, at, at, "  "))
        assertEquals(", please", dictationInsertion("Help", 4, 4, ", please"))
        assertEquals("Hello ", dictationInsertion("world", 0, 0, "Hello"))
    }

    @Test fun swappingKeepsLanguageVoiceAndSpeedTogetherAndReversesManualDirection() {
        val pair = VoiceTranslationPair(sourceLanguage = "en-US", baseRate = 1.25f, translationRate = 0.75f).normalized()
        val swap = pair.swapped()
        assertEquals("fr-FR", swap.sourceLanguage)
        assertEquals("en-US", swap.resolve(null)?.targetLanguage)
        assertEquals(pair.baseVoiceId, swap.translationVoiceId)
        assertEquals(1.25f, swap.rateFor("en-US", 1f), 0f)
        assertEquals(0.75f, swap.rateFor("fr-FR", 1f), 0f)
        assertEquals(pair, swap.swapped())
        assertNull(pair.copy(sourceLanguage = null).swapped().sourceLanguage)
        assertNull(pair.withLanguage(false, "es-ES").translationRate)
        assertEquals(1f, pair.copy(baseRate = Float.NaN).rateFor("en-US", 1f), 0f)
    }

    @Test fun portugueseVarietiesNeedExplicitInputAndNeverGuessTheRegion() {
        val pair = VoiceTranslationPair().withLanguage(true, "pt-PT").withLanguage(false, "pt-BR")
        assertTrue(pair.requiresExplicitSource)
        assertNull(pair.resolve("pt"))
        assertEquals("pt-PT", pair.copy(sourceLanguage = "pt-BR").resolve(null)?.targetLanguage)
        assertEquals("pt-BR", pair.copy(sourceLanguage = "pt-PT").resolve(null)?.targetLanguage)
    }

    @Test fun bilingualExportUsesLinkedTranslationsOnlyWithinTheOpenRoom() {
        val directive = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, voiceResponsePolicy = VoiceResponsePolicy.TRANSLATE_EUROPEAN_PORTUGUESE)
        val user = MessageV2(id = 3, chatId = 7, platformType = null, content = "Does this train go to Porto?", timeline = listOf(directive))
        val answer = MessageV2(id = 9, chatId = 7, linkedMessageId = 3, platformType = "profile", content = "Este comboio vai para o Porto?")
        val ordinary = user.copy(id = 4, content = "unrelated", timeline = emptyList())
        val messages = ChatViewModel.GroupedMessages(
            userMessages = listOf(user, ordinary),
            assistantMessages = listOf(
                listOf(answer, answer.copy(chatId = 8, content = "wrong room")),
                listOf(answer.copy(id = 10, linkedMessageId = 4, content = "ordinary chat"))
            )
        )
        val lines = translationHistory(7, messages)
        assertEquals("pt-PT", lines.single().target)
        val exported = bilingualExport(lines)
        assertTrue(exported.contains(user.content))
        assertTrue(exported.contains(answer.content))
        assertFalse(exported.contains("wrong room"))
        assertFalse(exported.contains("ordinary chat"))
        assertTrue(translationHistory(8, messages).isEmpty())
    }
}
