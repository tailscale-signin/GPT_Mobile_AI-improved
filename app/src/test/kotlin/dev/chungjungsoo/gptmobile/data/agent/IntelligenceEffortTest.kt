package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceEffortTest {
    @Test
    fun lookupDemandRespectsEveryModeAndSmallerHardLimits() {
        IntelligenceEffort.entries.forEach { effort ->
            assertEquals(768, effort.budget.lookupOutput(32768, ResponseDetail.NORMAL))
            assertEquals(384, effort.budget.lookupOutput(384, ResponseDetail.DETAILED))
            assertEquals(512, effort.budget.lookupOutput(0, ResponseDetail.CONCISE))
        }
    }

    @Test
    fun everyEffortPreservesTheRouteWindowAndAnswerReserve() {
        for (effort in IntelligenceEffort.entries) {
            val (window, answer) = effort.budget.generation(98_304, 0, 40, concise = true)
            assertEquals(98_304, window)
            assertTrue(answer >= 512)
            for (required in listOf(6661, 6697, 9765)) assertTrue(window >= required + answer)
            assertEquals(256, effort.budget.generation(8192, 256, 100).second)
        }
    }

    @Test
    fun constrainedGenerationPreservesCurrentInputBeforeOptionalOutput() {
        for (effort in IntelligenceEffort.entries) {
            assertEquals(4096 to 296, effort.budget.generation(4096, 2048, 3800, requiredWords = 2000))
            assertEquals(4096 to 128, effort.budget.generation(4096, 128, 3800, requiredWords = 2000))
            assertEquals(4096 to 1, effort.budget.generation(4096, 2048, 4096))
            assertEquals(4096 to 1, effort.budget.generation(4096, 2048, Int.MAX_VALUE))
            assertEquals(4096 to 128, effort.budget.generation(4096, 128, 64))
        }
    }

    @Test
    fun sliderHasFiveStableOrderedStops() {
        assertEquals(IntelligenceEffort.INSTANT, IntelligenceEffort.fromSlider(-1))
        assertEquals(IntelligenceEffort.BALANCED, IntelligenceEffort.fromSlider(2))
        assertEquals(IntelligenceEffort.PRO, IntelligenceEffort.fromSlider(100))
        IntelligenceEffort.standardLevels.zipWithNext().forEach { (left, right) ->
            assertTrue(left.targetSeconds.last < right.targetSeconds.last)
            assertTrue(left.optionalToolCalls < right.optionalToolCalls)
            assertTrue(left.optionalSpecialists <= right.optionalSpecialists)
            assertTrue(left.optionalVerificationPasses <= right.optionalVerificationPasses)
        }
    }

    @Test
    fun requiredWorkAndExistingHardCeilingsTakePrecedence() {
        assertEquals(22, IntelligenceEffortController.toolAllowance(IntelligenceEffort.INSTANT, 40, 20))
        assertEquals(8, IntelligenceEffortController.toolAllowance(IntelligenceEffort.PRO, 8, 20))
        assertEquals(0, IntelligenceEffortController.toolAllowance(IntelligenceEffort.PRO, 0, 0))
        assertEquals(Int.MAX_VALUE, IntelligenceEffortController.toolAllowance(IntelligenceEffort.PRO, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(0, IntelligenceEffortController.specialists(IntelligenceEffort.PRO, 0, 2))
        assertEquals(2, IntelligenceEffortController.reviewPasses(IntelligenceEffort.INSTANT, 3, 2))
    }

    @Test
    fun doesNotForceWaitingOrAbandonRequiredWorkAtTarget() {
        assertFalse(IntelligenceEffortController.shouldContinueOptionalWork(IntelligenceEffort.PRO, 10L, true, true, false))
        assertFalse(IntelligenceEffortController.shouldContinueOptionalWork(IntelligenceEffort.INSTANT, 5_000L, true, true, true))
        assertTrue(IntelligenceEffortController.shouldContinueOptionalWork(IntelligenceEffort.DEEP, 10L, true, true, true))
        assertTrue(IntelligenceEffortController.shouldContinueOptionalWork(IntelligenceEffort.INSTANT, 5_001L, false, true, true))
        assertTrue(IntelligenceEffortController.shouldContinueOptionalWork(IntelligenceEffort.INSTANT, 5_001L, true, false, true))
    }
}
