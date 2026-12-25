package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class PocketPortugalTest {
    @Test fun regionalSpeechRetainsCompleteWordsAndExplicitPersonalReadings() {
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)
        val original = "Queres comer ou passear? Vamos falar, andar e cantar."
        val dictionary = VoicePronunciationDictionary(emptyMap())
        for (strength in listOf(0f, .5f, 1f)) {
            assertEquals(original, dictionary.forPocketPortugal(profile.copy(accentStrength = strength)).project(original).text)
        }
        val personal = VoicePronunciationDictionary(mapOf("sigla" to "minha leitura"))
        assertEquals("minha leitura", personal.forPocketPortugal(profile).project("sigla").text)
    }
}
