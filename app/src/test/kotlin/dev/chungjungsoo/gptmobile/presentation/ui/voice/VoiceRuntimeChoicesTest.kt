package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRuntimeChoicesTest {
    @Test fun standaloneVoiceListsOnlyBackendsImplementedByTheCompanion() {
        assertEquals(listOf(VoiceSpeechBackend.CPU, VoiceSpeechBackend.GATEWAY_CUDA), VoiceRuntimeChoices.speech(false))
        assertEquals(listOf(VoiceRecognitionModel.MOONSHINE_TINY, VoiceRecognitionModel.MOONSHINE_SMALL, VoiceRecognitionModel.MOONSHINE_MEDIUM), VoiceRuntimeChoices.recognition(false))
        assertEquals(VoiceSpeechBackend.entries, VoiceRuntimeChoices.speech(true))
        assertEquals(VoiceRecognitionModel.entries, VoiceRuntimeChoices.recognition(true))
    }

    @Test fun switchingDeliveryKeepsTheSelectedMoonshinePackAndKokoroVariant() {
        val saved = VoicePreferences(
            language = "en-US",
            recognitionModel = VoiceRecognitionModel.MOONSHINE_SMALL,
            nativeModelVariant = KokoroModelVariant.ORIGINAL_FP32
        )
        val android = VoiceRuntimeChoices.select(saved, plugin = false)
        assertEquals(VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, android.recognitionBackend)
        assertFalse(android.spokenReplies)
        val plugin = VoiceRuntimeChoices.select(android, plugin = true)
        assertEquals(saved.recognitionModel, plugin.recognitionModel)
        assertEquals(saved.nativeModelVariant, plugin.nativeModelVariant)
        assertEquals(VoiceSetupSelection.EXISTING, plugin.setupSelection)
        assertEquals(VoiceRecognitionBackend.LOCAL_MOONSHINE, plugin.recognitionBackend)
        assertTrue(plugin.spokenReplies)
    }

    @Test fun pluginSelectionOffersAWorkingEnglishRouteWithoutChangingPersistedInput() {
        val saved = VoicePreferences(language = "pt-PT", recognitionModel = VoiceRecognitionModel.NEMOTRON_3_5)
        val plugin = VoiceRuntimeChoices.select(saved, plugin = true)
        assertEquals(VoiceRecognitionModel.MOONSHINE_TINY, plugin.recognitionModel)
        assertEquals("en-US", plugin.language)
        assertEquals("pt-PT", saved.language)
        assertEquals(VoiceRecognitionModel.NEMOTRON_3_5, saved.recognitionModel)
    }
}
