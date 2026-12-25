package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReplyLanguageSelectionTest {
    @Test fun translatedPortugueseVoiceUsesItsOwnPackWithoutChangingTheOrdinaryVoice() {
        val ready = LocalVoiceModelState(LocalVoiceModelStatus.READY)
        val missing = LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED)
        val settings = VoiceBackendSettings(
            portugueseModel = ready,
            portugueseModels = mapOf("portuguese-m1" to ready, PortugueseSpeechCatalog.ENHANCED_FEMALE to missing)
        )
        assertTrue(settings.translationModelReady("pt-PT", "portuguese-m1"))
        assertFalse(settings.translationModelReady("pt-PT", PortugueseSpeechCatalog.ENHANCED_FEMALE))
        assertTrue(portugueseReplayPackAvailable(settings.portugueseModels, missing))
        assertFalse(settings.translationModelReady("pt-PT", PortugueseSpeechCatalog.ENHANCED_FEMALE))
        assertNull(settings.portugueseModelForVoice("unrecognized-voice"))
        val pair = VoiceTranslationPair(translationLanguage = "pt-PT", translationVoiceId = PortugueseSpeechCatalog.ENHANCED_FEMALE)
        assertEquals(PortugueseSpeechCatalog.ENHANCED_FEMALE, portugueseSettingsVoiceId(true, pair, "portuguese-m1"))
        assertEquals("portuguese-m1", portugueseSettingsVoiceId(false, pair, "portuguese-m1"))
        val reverse = pair.copy(baseLanguage = "pt-PT", baseVoiceId = PortugueseSpeechCatalog.ENHANCED_MALE, translationLanguage = "en-US")
        assertEquals(PortugueseSpeechCatalog.ENHANCED_MALE, portugueseSettingsVoiceId(true, reverse, "portuguese-m1"))
        assertFalse(VoiceBackendSettings(portugueseModel = ready).translationModelReady("pt-PT", PortugueseSpeechCatalog.ENHANCED_FEMALE))
    }

    @Test fun compiledPocketOffersSeparatePortugalVoicesWithoutChangingTheNativeLanguagePreference() {
        val native = VoiceSynthesisPreferences("ja", mapOf("ja" to "jf_nezumi"))
        for (engine in listOf(VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU)) {
            val settings = VoiceBackendSettings(backend = engine, streamingVoiceId = "mary")
            val profiles = settings.replyLanguageProfiles(native)
            assertEquals(listOf("en-US", "pt-PT"), profiles.map { it.tag })
            assertEquals(PocketCompiledSpeechCatalog.VOICES, profiles.first().voices)
            assertEquals(settings.synthesisProfile(native), profiles.first())
            assertEquals(PortugueseSpeechCatalog.VOICES, profiles.last().voices)
            val selectedVoices = mutableListOf<String>()
            val selectedLanguages = mutableListOf<VoiceSynthesisPreferences>()
            for (tag in listOf("ja", "fr", "en-US", "pt-PT", "unknown")) {
                settings.selectReplyLanguage(tag, native, selectedVoices::add, selectedLanguages::add)
            }
            assertTrue(selectedVoices.isEmpty())
            assertTrue(selectedLanguages.isEmpty())
            assertEquals("jf_nezumi", native.voiceId)
        }
    }

    @Test fun multilingualPocketChangesItsOwnVoiceWithoutChangingTheNativeLanguage() {
        val native = VoiceSynthesisPreferences("ja")
        val settings = VoiceBackendSettings(backend = VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, streamingVoiceId = "alba")
        val french = MediaPipeSpeechVoices.profiles(MediaPipeSpeechEngine.POCKET_MULTILINGUAL).single { it.tag == "fr-FR" }
        val selectedVoices = mutableListOf<String>()
        val selectedLanguages = mutableListOf<VoiceSynthesisPreferences>()
        settings.selectReplyLanguage("fr-FR", native, selectedVoices::add, selectedLanguages::add)
        settings.selectReplyLanguage("unknown", native, selectedVoices::add, selectedLanguages::add)
        assertEquals(listOf(french.voices.first()), selectedVoices)
        assertTrue(selectedLanguages.isEmpty())
    }

    @Test fun kokoroLanguageSelectionStillUsesItsSavedPerLanguageVoices() {
        val native = VoiceSynthesisPreferences("ja", mapOf("ja" to "jf_nezumi", "fr" to "ff_siwis"))
        val settings = VoiceBackendSettings(backend = VoiceSpeechBackend.LITERT_KOKORO_CPU)
        assertEquals(SpeechLanguages.synthesis, settings.replyLanguageProfiles(native).filterNot { it.tag == "pt-PT" })
        val selectedVoices = mutableListOf<String>()
        val selectedLanguages = mutableListOf<VoiceSynthesisPreferences>()
        settings.selectReplyLanguage("fr-FR", native, selectedVoices::add, selectedLanguages::add)
        settings.selectReplyLanguage("pt-PT", native, selectedVoices::add, selectedLanguages::add)
        settings.selectReplyLanguage("unknown", native, selectedVoices::add, selectedLanguages::add)
        assertTrue(selectedVoices.isEmpty())
        assertEquals(listOf(native.selectLanguage("fr")), selectedLanguages)
        assertEquals("ff_siwis", selectedLanguages.single().voiceId)
    }

    @Test fun portugalDoesNotSelectTheBundledBrazilianPocketVoice() {
        val settings = VoiceBackendSettings(backend = VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, streamingVoiceId = "alba")
        val selectedVoices = mutableListOf<String>()
        val selectedBackends = mutableListOf<VoiceSpeechBackend>()
        settings.selectReplyLanguage("pt-PT", VoiceSynthesisPreferences(), selectedVoices::add, { error("No native voice should change") }, selectedBackends::add)
        assertEquals(listOf("tugao"), selectedVoices)
        assertTrue(selectedBackends.isEmpty())
        settings.selectReplyLanguage("pt-BR", VoiceSynthesisPreferences(), selectedVoices::add) { error("No native voice should change") }
        assertEquals(listOf("tugao", "rafael"), selectedVoices)
    }
}
