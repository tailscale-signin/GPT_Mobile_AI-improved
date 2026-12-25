package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReplyAvailabilityTest {
    @Test fun selectingTugaoFromEnglishEnablesSpokenPortugueseAndPreservesTranslationDirection() {
        var voice = "alba"
        var language = "en-US"
        val select: (String) -> Unit = { voice = it }
        selectSpeakingVoice("tugao", false, select) { language = it }
        assertEquals("pt-PT", language)
        assertTrue(voiceReplyCanSpeak(language, VoiceLanguageOutput.SPOKEN, requireNotNull(MediaPipeSpeechVoices.forVoice(voice))))
        selectSpeakingVoice("rafael", true, select) { error("The translation pair owns its languages") }
        assertEquals("rafael", voice)
        assertEquals("pt-PT", language)
    }

    @Test fun portugalAndBrazilNeverShareTheSameVoicePermission() {
        val brazil = requireNotNull(MediaPipeSpeechVoices.forVoice("rafael"))
        assertTrue(voiceReplyCanSpeak("pt-BR", VoiceLanguageOutput.SPOKEN, brazil))
        assertFalse(voiceReplyCanSpeak("pt-PT", VoiceLanguageOutput.SPOKEN, brazil))
        assertFalse(voiceReplyCanSpeak("pt-PT-azores", VoiceLanguageOutput.SPOKEN, brazil))
        assertNotNull(voiceReplyAvailabilityNotice("pt-PT", VoiceLanguageOutput.SPOKEN, brazil))
        assertNull(voiceReplyAvailabilityNotice("pt-BR", VoiceLanguageOutput.SPOKEN, brazil))
    }

    @Test fun textOnlyPreferenceCannotOpenEvenAMatchingVoice() {
        val english = requireNotNull(MediaPipeSpeechVoices.forVoice("alba"))
        assertFalse(voiceReplyCanSpeak("en-US", VoiceLanguageOutput.TEXT_ONLY, english))
        assertFalse(voiceReplyCanSpeak("pt-PT", VoiceLanguageOutput.TEXT_ONLY, SpeechLanguage("pt-PT", "", listOf("candidate"))))
    }

    @Test fun supportedLanguageAliasesStillMatchTheirInstalledVoice() {
        val french = requireNotNull(MediaPipeSpeechVoices.forVoice("estelle"))
        assertTrue(voiceReplyCanSpeak("fr", VoiceLanguageOutput.SPOKEN, french))
        assertFalse(voiceReplyCanSpeak("en-US", VoiceLanguageOutput.SPOKEN, french))
        assertFalse(voiceReplyCanSpeak("unknown", VoiceLanguageOutput.SPOKEN, french))
        assertFalse(voiceReplyCanSpeak("fr", VoiceLanguageOutput.SPOKEN, french.copy(voices = emptyList())))
    }

    @Test fun azoresLabelsPreserveTheChosenIslandWithoutInventingAnAcousticVoice() {
        val azores = VoicePortugueseProfile(VoicePortugueseRegion.AZORES)
        assertEquals("Portuguese · Azores", voiceReplyLanguageLabel("pt-PT", azores))
        assertEquals("Portuguese · Azores · São Miguel", voiceReplyLanguageLabel("pt-PT", azores.copy(island = VoiceAzoresIsland.SAO_MIGUEL)))
        assertEquals("Portuguese · Azores · Terceira", voiceReplyLanguageLabel("pt-PT", azores.copy(island = VoiceAzoresIsland.TERCEIRA)))
    }
}
