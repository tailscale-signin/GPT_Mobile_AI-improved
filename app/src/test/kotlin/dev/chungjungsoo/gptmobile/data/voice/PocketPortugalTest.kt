package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketPortugalTest {
    @Test fun regionalReadingsAreLimitedToTheSelectedIslandAndStrength() {
        val miguel = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)
        assertTrue(PocketPortugal.readings(VoicePortugueseProfile()).isEmpty())
        assertTrue(PocketPortugal.readings(miguel.copy(island = VoiceAzoresIsland.TERCEIRA)).isEmpty())
        assertTrue(PocketPortugal.readings(miguel.copy(accentStrength = 0f)).isEmpty())
        assertEquals("comê", PocketPortugal.readings(miguel.copy(accentStrength = .5f))["comer"])
        assertEquals("passeá", PocketPortugal.readings(miguel)["passear"])
        assertTrue(PocketPortugal.readings(miguel).size > PocketPortugal.readings(miguel.copy(accentStrength = .5f)).size)
    }
}
