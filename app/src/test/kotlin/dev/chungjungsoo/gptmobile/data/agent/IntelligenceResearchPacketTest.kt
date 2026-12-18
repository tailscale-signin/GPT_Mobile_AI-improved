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

    @Test fun laterRelevantPassagesAndCorrectionsSurviveFitting() {
        val text = "A long introduction about unrelated scenery. ".repeat(15) +
            "The battery estimate was 80 percent. The estimate was later corrected to 60 percent."
        val excerpt = IntelligenceResearchPacket.excerpt("battery estimate", text, 110)
        assertTrue(excerpt.length <= 110)
        assertTrue(excerpt.contains("80 percent"))
        assertTrue(excerpt.contains("60 percent"))
    }

    @Test fun correctionThatCannotFitDoesNotLeaveUnqualifiedClaim() {
        val text = "The battery estimate was 80 percent. Correction: the estimate was 60 percent."
        assertEquals("", IntelligenceResearchPacket.excerpt("battery estimate", text, 40))
    }

    @Test fun reviewPrioritizesPassagesCheckingTheDraft() {
        val text = "Battery colors vary widely. Battery capacity measured 60 watt hours. Battery colors vary widely."
        val excerpt = IntelligenceResearchPacket.excerpt("battery", text, 50, "Capacity measured 60 watt hours")
        assertTrue(excerpt.contains("60 watt hours"))
        assertTrue(!excerpt.contains("colors"))
    }

    @Test fun noMatchPrefixDoesNotSplitSurrogatePairs() {
        val excerpt = IntelligenceResearchPacket.excerpt("unrelated", "a😀b", 2)
        assertEquals("a", excerpt)
    }
}
