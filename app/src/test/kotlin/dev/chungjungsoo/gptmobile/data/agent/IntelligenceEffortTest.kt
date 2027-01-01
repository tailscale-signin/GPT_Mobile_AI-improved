package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceEffortTest {
    @Test fun profileTeamsFollowTheSliderOnlyForFreshOrdinaryWork() {
        val normal = IntelligenceEffortController.ProfileWorkers.STANDARD
        val solo = IntelligenceEffortController.ProfileWorkers.PRIMARY_ONLY
        val team = IntelligenceEffortController.ProfileWorkers.TEAM_ELIGIBLE
        assertEquals(
            listOf(solo, normal, normal, normal, normal, solo, team),
            IntelligenceEffort.orderedLevels.map { IntelligenceEffortController.profileWorkers(it, false, false, false) }
        )
        assertEquals(team, IntelligenceEffortController.profileWorkers(null, false, false, false))
        for (effort in IntelligenceEffort.orderedLevels) {
            assertEquals(team, IntelligenceEffortController.profileWorkers(effort, true, false, false))
            assertEquals(team, IntelligenceEffortController.profileWorkers(effort, false, true, false))
            assertEquals(team, IntelligenceEffortController.profileWorkers(effort, false, false, true))
        }
    }

    @Test fun ordinaryInstantKeepsRoomForReasoningAndSharesOneTurnLimit() {
        assertTrue(InstantAnswerBudget.simple("History of France"))
        assertFalse(InstantAnswerBudget.simple("Write a comprehensive history of France in 3000 words"))
        val budget = IntelligenceEffort.INSTANT.budget
        assertEquals(1024, budget.generation(8192, 4096, 40, concise = true, reserveReasoning = true).second)
        assertEquals(400, budget.generation(8192, 400, 40, concise = true, reserveReasoning = true).second)
        var now = 0L
        val turn = InstantAnswerBudget { now }
        turn.observe(512, 397, 201)
        assertEquals(781, turn.recoveryTokens(4096))
        assertEquals(201L, turn.usefulBytes)
        assertEquals(300, turn.recoveryTokens(300))
        now = 30_000_000_000
        assertFalse(turn.acquire())
        val full = InstantAnswerBudget()
        full.observe(2048, 1024, 1024)
        assertFalse(full.acquire())
        for (effort in listOf(IntelligenceEffort.INSTANT, IntelligenceEffort.ULTRA)) {
            val primary = dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints(intelligenceEffort = effort)
            for (role in listOf("provider_output_limit_continuation", "answer_contract_rewrite")) {
                val recovery = primary.copy(requestRole = role)
                assertEquals(primary.preferredIntelligenceEffort(), recovery.preferredIntelligenceEffort())
                assertEquals(null, recovery.copy(allowReasoning = false).preferredIntelligenceEffort())
            }
        }
    }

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
    fun sliderHasSevenStableOrderedStops() {
        assertEquals(IntelligenceEffort.INSTANT, IntelligenceEffort.fromSlider(-1))
        assertEquals(IntelligenceEffort.MEDIUM, IntelligenceEffort.fromSlider(2))
        assertEquals(IntelligenceEffort.BALANCED, IntelligenceEffort.fromSlider(3))
        assertEquals((0..6).toList(), IntelligenceEffort.orderedLevels.map { it.rank })
        assertEquals(IntelligenceEffort.PRO, IntelligenceEffort.fromSlider(100))
        IntelligenceEffort.standardLevels.zipWithNext().forEach { (left, right) ->
            assertTrue(left.targetSeconds.last < right.targetSeconds.last)
            // Persisted nominal allowances can tie. New chats use the ordered ordinary limits.
            assertTrue(left.optionalToolCalls <= right.optionalToolCalls)
            assertTrue(left.ordinaryToolCalls < right.ordinaryToolCalls)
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
