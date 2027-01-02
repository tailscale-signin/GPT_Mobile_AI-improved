package dev.chungjungsoo.gptmobile.data.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UsefulOutputBudgetTest {
    @Test fun intelligenceAnswersAndVerdictsRequireUsefulHeadroomBeforeDispatch() {
        for (role in listOf("primary", "provider_output_limit_continuation")) {
            assertEquals(512L, UsefulOutputBudget.minimum(role, 4096, null, false, false, intelligenceTurn = true))
            assertEquals(1024L, UsefulOutputBudget.minimum(role, 4096, null, false, true, intelligenceTurn = true))
        }
        for (role in listOf("intelligence-plan", "intelligence-review", "intelligence-repair")) {
            val minimum = UsefulOutputBudget.minimum(role, 2048, null, false, true)
            assertEquals(512L, minimum)
            assertEquals(256L, UsefulOutputBudget.minimum(role, 2048, null, false, false))
            // Positive output space is insufficient when it cannot hold a useful verdict.
            assertThrows(IllegalArgumentException::class.java) {
                LocalOutputAllocation.reserve(2048, 1536, 256, 2048, minimum = minimum.toInt())
            }
        }
        assertEquals(128L, UsefulOutputBudget.minimum("intelligence-review", 128, null, false, true))
        assertEquals(256L, UsefulOutputBudget.minimum("primary", 4096, 256, false, true, intelligenceTurn = true))
        assertEquals(256L, UsefulOutputBudget.minimum("primary", 256, null, false, true, intelligenceTurn = true))
        assertEquals(1L, UsefulOutputBudget.minimum("primary", 4096, null, false, true))
        assertEquals(1L, UsefulOutputBudget.minimum("instant-parallel-reader", 128, null, false, false, intelligenceTurn = true))
    }

    @Test fun usefulMinimumSurvivesAdaptiveDefaultAndNeverOverridesExplicitCeilings() {
        assertEquals(512, LocalOutputAllocation.reserve(1536, 400, 256, null, minimum = 512))
        assertEquals(128, LocalOutputAllocation.reserve(1536, 400, 256, 128, minimum = 512))
        assertEquals(256, LocalOutputAllocation.reserve(1536, 400, 256, null, workloadCeiling = 256, minimum = 512))
        assertThrows(IllegalArgumentException::class.java) {
            LocalOutputAllocation.reserve(5632, 4352, 1088, 1310, minimum = 512)
        }
    }

    @Test fun executionStagesReserveVisibleWorkAndPotentialReasoningTogether() {
        for (role in listOf("github-task-resume", "github-execution-continuation", "github-output-continuation", "github-visible-output-continuation")) {
            assertEquals(512L, UsefulOutputBudget.minimum(role, 1310, null, false, false))
            assertEquals(1024L, UsefulOutputBudget.minimum(role, 1310, null, false, true))
        }
        assertEquals(1024L, UsefulOutputBudget.minimum("primary", null, null, true, true))
        assertEquals(1L, UsefulOutputBudget.minimum("primary", null, null, false, true))
        assertEquals(256L, UsefulOutputBudget.minimum("github-review-repair", 4096, null, false, true))
        assertEquals(128L, UsefulOutputBudget.minimum("github-task-resume", 128, null, true, true))
        assertEquals(256L, UsefulOutputBudget.minimum("github-task-resume", 1310, 256, true, true))
    }

    @Test fun onlyBoundedAutomaticTaskReasoningMayPreferTheVerifiedOffControl() {
        fun prefer(mode: ReasoningMode = ReasoningMode.AUTO, context: Long? = 5632, requested: Long? = 1310, allowed: Boolean = true, maximize: Boolean = false, role: String = "github-task-resume", tools: Boolean = true) =
            UsefulOutputBudget.preferBoundedReasoning(role, tools, context, requested, mode, allowed, maximize)
        assertTrue(prefer())
        assertTrue(prefer(requested = null))
        assertFalse(prefer(mode = ReasoningMode.ON))
        assertFalse(prefer(mode = ReasoningMode.OFF))
        assertFalse(prefer(allowed = false))
        assertFalse(prefer(maximize = true))
        assertFalse(prefer(context = null))
        assertFalse(prefer(context = 32768))
        assertFalse(prefer(requested = 4096))
        assertFalse(prefer(role = "primary", tools = false))
    }
}
