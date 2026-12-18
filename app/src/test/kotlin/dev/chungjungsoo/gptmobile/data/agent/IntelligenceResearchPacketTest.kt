package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceResearchPacketTest {
    @Test fun relevantIndependentHostsCanDisplaceRepeatedReports() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery results https://a.example/one", true),
            IntelligenceResearchPacket.Observation("battery results https://a.example/two", true),
            IntelligenceResearchPacket.Observation("battery results https://b.example/three", true)
        )
        assertEquals(listOf(0, 2), IntelligenceResearchPacket.select("battery results", rows, 2))
    }

    @Test fun failuresRemainVisibleAndSelectionIsBounded() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("access denied", false),
            IntelligenceResearchPacket.Observation("thermal results", true)
        )
        assertTrue(0 in IntelligenceResearchPacket.select("thermal results", rows, 1))
        assertTrue(IntelligenceResearchPacket.select("thermal", rows, 0).isEmpty())
        assertEquals(2, IntelligenceResearchPacket.select("thermal", rows, 1000).distinct().size)
    }

    @Test fun multilingualTermsAndStableTiesAreSupported() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("informe energía", true),
            IntelligenceResearchPacket.Observation("informe energía", true),
            IntelligenceResearchPacket.Observation("unrelated", true)
        )
        assertEquals(listOf(0, 1), IntelligenceResearchPacket.select("informe energía", rows, 2))
    }
}
