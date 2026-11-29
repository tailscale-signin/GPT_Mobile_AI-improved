package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoicePronunciationLocales
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoicePortuguesePreferenceTest {
    @Test fun explicitPortugalReplyDoesNotRewriteRecognitionOrThePhysicalBrazilianVoice() {
        val saved = readVoicePreferences(mapOf("reply_language" to "pt-PT", "language" to "pt-BR", "synthesis_language" to "pt-BR"))
        assertEquals("pt-PT", saved.replyLanguage)
        assertTrue(saved.replyLanguageExplicit)
        assertEquals(VoiceLanguageOutput.SPOKEN, saved.replyOutput)
        assertEquals("pt-BR", saved.language)
        assertEquals("pt-BR", saved.synthesis.language)
        assertEquals(VoicePortugueseProfile(), saved.portugueseProfile)
    }

    @Test fun oldReplyLanguageUsesTheSelectedBackendVoiceAndRemainsEligibleForHydration() {
        for (voiceLocale in listOf("fr-FR", "de-DE", "en-US", "pt-BR")) {
            val saved = readVoicePreferences(mapOf("language" to "en-GB", "synthesis_language" to "ja"), legacyReplyLanguage = voiceLocale)
            assertEquals(voiceLocale, saved.replyLanguage)
            assertFalse(saved.replyLanguageExplicit)
            assertEquals("en-GB", saved.language)
            assertEquals("ja", saved.synthesis.language)
        }
        val explicit = readVoicePreferences(mapOf("reply_language" to "pt-PT", "reply_language_explicit" to true), legacyReplyLanguage = "fr-FR")
        assertEquals("pt-PT", explicit.replyLanguage)
        assertTrue(explicit.replyLanguageExplicit)
        val inferred = readVoicePreferences(mapOf("reply_language" to "en-US", "reply_language_explicit" to false), legacyReplyLanguage = "fr-FR")
        assertEquals("fr-FR", inferred.replyLanguage)
        assertFalse(inferred.replyLanguageExplicit)
    }

    @Test fun ordinaryReplyMigrationCanReadTheBackendWithoutReplacingAnExistingTranslationPair() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val disk = context.getSharedPreferences("portuguese-existing-pair-migration", Context.MODE_PRIVATE)
        disk.edit().clear()
            .putString("language", "en-US")
            .putString("synthesis_language", "en-US")
            .putString("translation_base_language", "en-US")
            .putString("translation_target_language", "pt-BR")
            .putString("translation_target_voice", "rafael")
            .commit()
        var reads = 0
        val store = VoicePreferenceStore({ disk }, backgroundScope, legacyReplyLanguage = {
            reads++
            "fr-FR"
        })
        runCurrent()
        val restored = requireNotNull(store.preferences.value)
        assertEquals(1, reads)
        assertEquals("fr-FR", restored.replyLanguage)
        assertFalse(restored.replyLanguageExplicit)
        assertEquals(VoiceTranslationPair(translationLanguage = "pt-BR", translationVoiceId = "rafael"), restored.translationPair)
        assertEquals("en-US", restored.language)
    }

    @Test fun legacyAzoresTagMigratesToPortugalAndUnspecifiedIslandWithoutLosingDictionaries() {
        val saved = readVoicePreferences(
            mapOf(
                "language" to "pt-PT-azores",
                "synthesis_language" to "pt-BR",
                "pronunciation_locales" to """{"pt":"pt-PT-azores"}""",
                "localized_pronunciations" to """{"pt":{"São":"são"},"pt-PT-azores":{"Melo":"mê lo"}}"""
            ),
            legacyReplyLanguage = "pt-BR"
        )
        assertEquals("pt-PT", saved.language)
        assertEquals("pt-PT", saved.replyLanguage)
        assertTrue(saved.replyLanguageExplicit)
        assertEquals(VoiceLanguageOutput.SPOKEN, saved.replyOutput)
        assertEquals(VoicePortugueseProfile(VoicePortugueseRegion.AZORES), saved.portugueseProfile)
        assertEquals(VoicePronunciationLocales.AZORES, saved.tuning.pronunciationLanguage("pt-PT"))
        assertEquals(mapOf("São" to "são", "Melo" to "mê lo"), saved.tuning.dictionary("pt-PT"))
        assertFalse(saved.tuning.localizedPronunciations.containsKey("pt-PT-azores"))
        assertEquals("pt-BR", saved.synthesis.language)
    }

    @Test fun malformedRegionalMetadataAndMissingOutputCannotAuthorizeAnUnavailableVoice() {
        val saved = readVoicePreferences(
            mapOf("reply_language" to "pt-PT", "portuguese_region" to "unknown", "portuguese_island" to "SAO_MIGUEL", "reply_output" to "unknown", "translation_target_language" to "pt-PT", "translation_target_voice" to "rafael", "translation_target_output" to "SPOKEN")
        )
        assertEquals(VoicePortugueseProfile(), saved.portugueseProfile)
        assertEquals(VoiceLanguageOutput.SPOKEN, saved.replyOutput)
        assertEquals("pt-PT", saved.translationPair.translationLanguage)
        assertEquals(VoiceLanguageOutput.SPOKEN, saved.translationPair.translationOutput)
        assertEquals(PortugueseSpeechCatalog.VOICES.first(), saved.translationPair.translationVoiceId)
        assertTrue(requireNotNull(saved.translationPair.resolve("en")).canSpeak)
    }

    @Test fun legacyRegionalTranslationTargetKeepsItsProfileWithoutChangingTheOrdinaryReplyLanguage() {
        val saved = readVoicePreferences(mapOf("synthesis_language" to "en-US", "translation_target_language" to "pt-PT-azores", "translation_target_voice" to "rafael"))
        assertEquals("en-US", saved.replyLanguage)
        assertFalse(saved.replyLanguageExplicit)
        assertEquals("pt-PT", saved.translationPair.translationLanguage)
        assertEquals(VoicePortugueseProfile(VoicePortugueseRegion.AZORES), saved.portugueseProfile)
        assertEquals(saved.portugueseProfile, saved.translationPair.portugueseProfile)
        assertTrue(requireNotNull(saved.translationPair.resolve("en")).canSpeak)
    }

    @Test fun regionalPreferenceAndTextOnlyPairPersistWithoutChangingExplicitNpuSelection() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val disk = context.getSharedPreferences("portuguese-profile-round-trip", Context.MODE_PRIVATE)
        disk.edit().clear().commit()
        val store = VoicePreferenceStore({ disk }, backgroundScope)
        runCurrent()
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
        val request = requireNotNull(store.preferences.value).copy(
            language = "pt-PT",
            replyLanguage = "pt-PT",
            replyLanguageExplicit = true,
            replyOutput = VoiceLanguageOutput.TEXT_ONLY,
            portugueseProfile = profile,
            recognitionModel = VoiceRecognitionModel.NEMOTRON_3_5,
            recognitionCompute = VoiceRecognitionCompute.NPU,
            recognitionComputeAutomatic = false,
            translationPair = VoiceTranslationPair(translationLanguage = "pt-PT", translationOutput = VoiceLanguageOutput.TEXT_ONLY).normalized()
        )
        store.save(request)
        runCurrent()
        val restored = readVoicePreferences(disk.all)
        assertEquals(request.copy(translationPair = request.translationPair.copy(portugueseProfile = profile)), restored)
        assertEquals(restored, store.preferences.value)
        assertEquals(VoiceRecognitionCompute.NPU, restored.recognitionConfiguration.compute)
        assertFalse(restored.recognitionComputeAutomatic)
        assertEquals(profile, requireNotNull(restored.translationPair.resolve("en")).portugueseProfile)
        assertEquals("pt-PT", disk.getString("reply_language", null))
        assertEquals("TEXT_ONLY", disk.getString("translation_target_output", null))
        assertEquals(.5f, disk.getFloat("portuguese_accent_strength", -1f), 0f)
    }
}
