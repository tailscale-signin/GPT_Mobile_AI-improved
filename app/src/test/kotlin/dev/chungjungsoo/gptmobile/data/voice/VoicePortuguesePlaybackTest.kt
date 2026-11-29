package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePortuguesePlaybackTest {
    @Test fun restartRetainsBothSpeakerChoicesAndExactIslandCoverageIndependentlyOfCurrentPair() {
        for (voice in PortugueseSpeechCatalog.VOICES) {
            for (strength in listOf(0f, .5f, 1f)) {
                val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, strength)
                val target = requireNotNull(VoiceTranslationPair(translationLanguage = "pt-PT", translationVoiceId = voice, portugueseProfile = profile).resolve("en"))
                val captured = requireNotNull(VoicePortuguesePlayback.capture(target.responsePolicy, voice, target.output, profile, target.sourceLanguage))
                val restored = Json.decodeFromString<VoicePortuguesePlayback>(Json.encodeToString(VoicePortuguesePlayback.serializer(), captured))
                val changedPair = VoiceTranslationPair(translationLanguage = "es-ES", translationVoiceId = "lola")
                assertEquals(captured, restored.validated(target.responsePolicy))
                assertEquals(VoiceTranslationPlaybackSelection.Translated(target), selectTranslationPlayback(target.responsePolicy, changedPair, portuguesePlayback = restored))
            }
        }
    }

    @Test fun explicitTextOnlySurvivesNewlyInstalledVoicesAndChangedPreferences() {
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.TERCEIRA, .5f)
        val accepted = requireNotNull(VoicePortuguesePlayback.capture(VoiceResponsePolicy.TRANSLATE_AZOREAN_PORTUGUESE, "", VoiceLanguageOutput.TEXT_ONLY, profile, "en-US"))
        val selected = selectTranslationPlayback(VoiceResponsePolicy.TRANSLATE_AZOREAN_PORTUGUESE, VoiceTranslationPair(translationLanguage = "pt-PT").normalized(), portuguesePlayback = accepted) as VoiceTranslationPlaybackSelection.Translated
        assertFalse(selected.target.canSpeak)
        assertEquals("", selected.target.voiceId)
        assertEquals(profile, selected.target.portugueseProfile)
    }

    @Test fun malformedOrUnrelatedMetadataCannotAuthorizePortugueseSpeech() {
        val policy = VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE
        val valid = requireNotNull(VoicePortuguesePlayback.capture(policy, PortugueseSpeechCatalog.DEFAULT_VOICE, VoiceLanguageOutput.SPOKEN, VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)))
        assertTrue(valid.canSpeak)
        for (invalid in listOf(
            valid.copy(voiceId = "rafael"), valid.copy(voiceId = "alba"), valid.copy(voiceId = "missing"),
            valid.copy(region = "STANDARD"), valid.copy(island = "unknown"), valid.copy(output = "unknown"),
            valid.copy(accentStrength = Float.NaN), valid.copy(accentStrength = -1f), valid.copy(accentStrength = 1.1f),
            valid.copy(sourceLanguage = "en-US"), valid.copy(output = "TEXT_ONLY")
        )) {
            assertNull(invalid.validated(policy))
        }
        assertNull(valid.validated(null))
        assertNull(valid.validated(VoiceResponsePolicy.REPLY_BRAZILIAN_PORTUGUESE))
        assertNull(valid.validated(VoiceResponsePolicy.TRANSLATE_AZOREAN_PORTUGUESE))
        assertNull(valid.translationTarget(policy))
    }

    @Test fun legacyUnknownVoiceNeverAcquiresCurrentIslandStrengthOrSpeaker() {
        val pair = VoiceTranslationPair(translationLanguage = "pt-PT", portugueseProfile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)).normalized()
        val unownedRetained = requireNotNull(pair.resolve("en"))
        val selected = selectTranslationPlayback(VoiceResponsePolicy.TRANSLATE_AZOREAN_PORTUGUESE, pair, unownedRetained) as VoiceTranslationPlaybackSelection.Translated
        assertFalse(selected.target.canSpeak)
        assertEquals("", selected.target.voiceId)
        assertEquals(VoiceAzoresIsland.UNSPECIFIED, selected.target.portugueseProfile.island)
        assertEquals(0f, selected.target.portugueseProfile.accentStrength, 0f)
    }
}
