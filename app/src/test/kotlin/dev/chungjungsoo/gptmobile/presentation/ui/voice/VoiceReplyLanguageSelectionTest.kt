package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PocketCompiledSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReplyLanguageSelectionTest {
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
        assertTrue(selectedVoices.isEmpty())
        assertEquals(listOf(VoiceSpeechBackend.PORTUGUESE_CPU), selectedBackends)
        settings.selectReplyLanguage("pt-BR", VoiceSynthesisPreferences(), selectedVoices::add) { error("No native voice should change") }
        assertEquals(listOf("rafael"), selectedVoices)
    }
}
