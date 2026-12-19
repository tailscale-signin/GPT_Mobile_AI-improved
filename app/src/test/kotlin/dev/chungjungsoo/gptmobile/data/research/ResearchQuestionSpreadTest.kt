package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchQuestionSpreadTest {
    private val spread = ResearchQuestionSpread(
        mapOf(
            "Q1" to setOf("device", "limits", "peak", "requests"),
            "Q2" to setOf("device", "limits", "restart", "recovery"),
            "Q3" to setOf("device", "limits", "translation")
        )
    )

    @Test fun commonSubjectAndPartialMatchDoNotDisplaceAnotherLead() {
        assertTrue(spread.matches(setOf("device", "limits", "restart")).isEmpty())
        assertEquals(setOf("Q2"), spread.matches(setOf("restart", "recovery")))
        assertEquals(setOf("Q1", "Q3"), spread.matches(setOf("peak", "requests", "translation")))
    }

    @Test fun newQuestionsGetAnEarlyReadWithoutReplacingTheLeaderOrDroppingOtherLeads() {
        val ranked = listOf("peak requests", "requests peak", "device limits", "translation", "restart recovery", "restart recovery")
        val actual = spread.prioritize(ranked) { spread.matches(it.split(' ').toSet()) }
        assertEquals(listOf("peak requests", "translation", "restart recovery", "requests peak", "device limits", "restart recovery"), actual)
    }

    @Test fun identicalQuestionVocabularyDoesNotReorderEvidence() {
        val same = ResearchQuestionSpread(mapOf("Q1" to setOf("memory"), "Q2" to setOf("memory")))
        val ranked = listOf("a", "b", "c")
        assertEquals(ranked, same.prioritize(ranked) { error("No distinctive terms") })
    }
}
