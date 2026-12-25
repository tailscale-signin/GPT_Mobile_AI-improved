package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchHandoffDecisionTest {
    private fun decision(outcome: LocalResearchOutcome, text: String) = ResearchHandoffDecision.from(LocalResearchResult(text, 0, 0, 0, outcome))

    @Test fun blankDelegateResultCannotBecomeAnAnswerOrAnUnnecessarySearch() {
        for (outcome in LocalResearchOutcome.entries) {
            val result = decision(outcome, "  ")
            val skipped = outcome == LocalResearchOutcome.NO_RESEARCH_NEEDED
            assertFalse(result.complete)
            assertFalse(result.partial)
            assertEquals(!skipped, result.failed)
            assertEquals(skipped, result.traceText.contains("No external research was needed"))
            assertTrue(result.traceText.isNotBlank())
        }
    }

    @Test fun preservePartialEvidenceAndFailedDiagnosticsWithoutCreditingCompletion() {
        val brief = "Observed one source"
        val partial = decision(LocalResearchOutcome.PARTIAL_USEFUL, brief)
        assertFalse(partial.complete)
        assertFalse(partial.failed)
        assertTrue(partial.partial)
        assertEquals(brief, partial.traceText)
        val failure = decision(LocalResearchOutcome.FAILED, "Review rejected")
        assertTrue(failure.failed)
        assertFalse(failure.complete)
        assertEquals("Review rejected", failure.traceText)
        assertTrue(decision(LocalResearchOutcome.SUCCESS, brief).complete)
    }
}
