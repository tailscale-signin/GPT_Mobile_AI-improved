package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubFirstPageAllowanceTest {
    @Test fun onlyAWideWindowWithEnoughEffortSeesMoreOfAResult() {
        fun bytes(context: Int, effort: IntelligenceEffort?) = ReplayAllowance.githubFirstPageBytes(context, effort) / 1024
        assertEquals(32, bytes(461_000, IntelligenceEffort.PRO))
        assertEquals(24, bytes(461_000, IntelligenceEffort.DEEP))
        assertEquals(16, bytes(461_000, IntelligenceEffort.BALANCED))
        assertEquals(8, bytes(461_000, IntelligenceEffort.FAST))
        assertEquals(8, bytes(461_000, null))
        assertEquals(16, bytes(65_536, IntelligenceEffort.ULTRA))
        assertEquals(8, bytes(16_384, IntelligenceEffort.ULTRA))
        assertEquals("An unknown window is not a large one", 8, bytes(Int.MAX_VALUE, IntelligenceEffort.ULTRA))
    }
}
