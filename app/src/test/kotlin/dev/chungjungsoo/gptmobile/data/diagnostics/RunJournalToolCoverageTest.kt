package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunJournalToolCoverageTest {
    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    @Test fun correlatesOutOfOrderWithoutTreatingMissingResultsAsFailures() {
        val coverage = RunJournalToolCoverage()
        coverage.observe("TOOL_RESULT", id(1), true)
        coverage.observe("TOOL_ADMITTED", id(1), null)
        coverage.observe("TOOL_ADMITTED", id(2), null)
        coverage.observe("TOOL_RESULT", id(3), false)
        coverage.observe("TOOL_RESULT", id(4), null)
        coverage.observe("TOOL_RESULT", null, false)
        coverage.observe("RUN_TERMINAL", null, false)
        val snapshot = coverage.snapshot()
        assertEquals(2, snapshot.admittedCalls)
        assertEquals(3, snapshot.resultCalls)
        assertEquals(1, snapshot.pairedCalls)
        assertEquals(2, snapshot.resultWithoutAdmission)
        assertEquals(1, snapshot.admissionWithoutResult)
        assertEquals(1, snapshot.successfulResultCalls)
        assertEquals(1, snapshot.failedResultCalls)
        assertEquals(1, snapshot.unknownResultCalls)
        assertEquals(1L, snapshot.unidentifiedEvents)
        assertEquals("NOT_MEASURED", snapshot.taskCompletion)
        assertFalse(snapshot.identityLimitReached)
    }

    @Test fun duplicateIdentitiesAndCapacityRemainExplicit() {
        val coverage = RunJournalToolCoverage(maximumIdentities = 1)
        coverage.observe("TOOL_ADMITTED", id(1), null)
        coverage.observe("TOOL_RESULT", id(1), true)
        coverage.observe("TOOL_RESULT", id(1), false)
        coverage.observe("TOOL_ADMITTED", id(2), null)
        coverage.observe("TOOL_RESULT", "not-a-digest", null)
        val snapshot = coverage.snapshot()
        assertEquals(1, snapshot.ambiguousCalls)
        assertEquals(0, snapshot.pairedCalls)
        assertEquals(0, snapshot.successfulResultCalls)
        assertEquals(0, snapshot.failedResultCalls)
        assertEquals(1L, snapshot.unidentifiedEvents)
        assertTrue(snapshot.identityLimitReached)
    }

    @Test
    fun outcomesDistinguishDeferredAndBudgetStopsFromSuccessfulTransport() {
        fun outcome(identity: Boolean = true, pending: Boolean = false, dispatched: Boolean = true, error: Boolean = false, budget: Boolean = false) =
            classifyJournalToolOutcome(identity, pending, dispatched, error, budget)
        assertEquals(JournalToolOutcome.SUCCEEDED, outcome())
        assertEquals(true, outcome().successful)
        assertEquals(JournalToolOutcome.IDENTITY_MISMATCH, outcome(identity = false))
        assertEquals(JournalToolOutcome.PENDING, outcome(pending = true, dispatched = false))
        assertEquals(JournalToolOutcome.NOT_DISPATCHED, outcome(dispatched = false))
        assertEquals(null, outcome(dispatched = false).successful)
        assertEquals(JournalToolOutcome.BUDGET_EXHAUSTED, outcome(budget = true))
        assertEquals(false, outcome(budget = true).successful)
        assertEquals(JournalToolOutcome.FAILED, outcome(error = true))
        assertEquals(false, outcome(error = true).successful)
    }
}
