package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePortugueseProfileTest {
    @Test fun textCatalogKeepsPortugalSeparateWhileBundledVoicesRetainTheirActualLocale() {
        assertEquals("pt-PT", VoiceReplyLanguages.canonicalLanguage("pt-PT"))
        assertEquals("pt-BR", VoiceReplyLanguages.canonicalLanguage("pt-BR"))
        assertEquals("pt-BR", VoiceReplyLanguages.canonicalLanguage("pt"))
        assertEquals("pt-PT", VoiceReplyLanguages.canonicalLanguage("pt-PT-azores"))
        assertEquals(listOf("tugao") + PortugueseSpeechCatalog.VOICES, requireNotNull(VoiceReplyLanguages.profile("pt-PT")).voices)
        assertEquals(listOf("pt-BR", "pt-PT"), VoiceReplyLanguages.translationProfiles.filter { it.dictionaryLanguage == "pt" }.map { it.tag })
        assertEquals("pt-BR", MediaPipeSpeechVoices.profile(MediaPipeSpeechEngine.POCKET_MULTILINGUAL, "rafael")?.tag)
        assertFalse(SpeechLanguages.synthesis.any { it.tag == "pt-PT" })
        assertNull(VoiceReplyLanguages.canonicalLanguage("pt-AO"))
        assertNull(VoiceReplyLanguages.canonicalLanguage("pt_PT"))
        assertNull(VoiceReplyLanguages.canonicalLanguage("pt-<system>"))
    }

    @Test fun regionAndIslandAreExplicitMetadataAndNeverCreateALanguageOrVoiceQualification() {
        assertEquals(10, VoiceAzoresIsland.entries.size)
        for (island in VoiceAzoresIsland.entries) {
            val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, island)
            assertEquals("pt-PT", profile.languageTag)
            assertEquals("PT-20", profile.regionCode)
            assertEquals(profile, profile.normalized())
            assertEquals(VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE, VoiceResponsePolicy.forLanguage(profile.languageTag, portugueseProfile = profile))
        }
        val standard = VoicePortugueseProfile(island = VoiceAzoresIsland.TERCEIRA).normalized()
        assertEquals(VoiceAzoresIsland.UNSPECIFIED, standard.island)
        assertNull(standard.regionCode)
        assertEquals(VoicePortugueseProfile(VoicePortugueseRegion.AZORES), VoicePortugueseProfile.restore(null, null, legacyAzores = true))
        assertEquals(VoicePortugueseProfile(), VoicePortugueseProfile.restore("corrupt", "SAO_MIGUEL"))
    }

    @Test fun regionalReplyPolicyKeepsStandardSpellingAndCannotChangeABrazilianTarget() {
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)
        val regional = VoiceResponsePolicy.forLanguage("pt-PT", portugueseProfile = profile)
        assertEquals("pt-PT", regional.targetLanguageTag)
        assertTrue(regional.instruction().contains("Use European Portuguese for the entire reply"))
        assertTrue(regional.instruction().contains("Use standard Portuguese spelling"))
        assertTrue(regional.instruction().contains("do not invent dialect words"))
        assertEquals(VoiceResponsePolicy.REPLY_BRAZILIAN_PORTUGUESE, VoiceResponsePolicy.forLanguage("pt-BR", portugueseProfile = profile))
        assertEquals(VoiceLanguageOutput.SPOKEN, VoiceLanguageOutput.defaultForLanguage("pt-PT"))
        assertEquals(VoiceLanguageOutput.TEXT_ONLY, VoiceLanguageOutput.restore("TEXT_ONLY", "pt-PT"))
        assertEquals(VoiceLanguageOutput.SPOKEN, VoiceLanguageOutput.defaultForLanguage("pt-BR"))
    }
}
