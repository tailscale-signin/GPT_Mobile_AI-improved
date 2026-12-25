package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAnswerGuidanceTest {
    @Test fun onlyTheShortRouteLimitsTheNumberOfSentences() {
        val limit = "one to three sentences"
        assertTrue(limit in SearchAnswerGuidance.forAnswer(true, IntelligenceEffort.INSTANT))
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            assertFalse(limit in SearchAnswerGuidance.forAnswer(false, effort))
            assertTrue(limit in SearchAnswerGuidance.forAnswer(false, effort, ResponseDetail.CONCISE))
        }
    }

    @Test fun eachHigherLevelAsksForMoreContextAndNoneAsksForReadingNotes() {
        val levels = listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO).map { SearchAnswerGuidance.forAnswer(false, it) }
        assertEquals(3, levels.distinct().size)
        assertTrue(levels.all { "Do not describe previews" in it })
        assertEquals(levels.last(), SearchAnswerGuidance.forAnswer(false, IntelligenceEffort.ULTRA))
    }
}
