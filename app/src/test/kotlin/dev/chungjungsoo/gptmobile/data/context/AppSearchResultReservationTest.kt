package dev.chungjungsoo.gptmobile.data.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSearchResultReservationTest {
    private val settings = TokenBudgetSettings(contextTokens = 8192, outputTokens = 1024)

    @Test fun appOwnedSearchReservesCapacityWithoutAdvertisingSchemasOrChangingTheWriter() {
        val plan = ContextBudgetService.plan(emptyList(), "Preserve the current task.", emptyList(), settings)
        assertEquals(0, plan.toolResultBytes)
        assertEquals(3072, AppSearchResultReservation.bytes(plan, settings))
        assertEquals(1024, plan.outputTokens)
        assertTrue(plan.tools.isEmpty())
        assertTrue(plan.authorizedTools.isEmpty())
        assertEquals(0, plan.toolResultBytes)
    }

    @Test fun explicitSafetyFloorRemainsReservedForTheFutureEvidence() {
        val limits = settings.copy(contextTokens = 4096)
        val plan = ContextBudgetService.plan(emptyList(), "a".repeat(1500), emptyList(), limits, safetyReserveTokens = 2500)
        val bytes = AppSearchResultReservation.bytes(plan, limits)
        assertTrue(bytes in 1 until 1536)
        val input = maxOf(plan.promptTokens, ContextBudgetService.breakdown(plan.turns, plan.system, plan.tools).total) + bytes / 3L
        assertTrue(input + 2500 + requireNotNull(plan.outputTokens) <= 4096)
        assertTrue(input + RequestAdmission.estimateSafety(input) + requireNotNull(plan.outputTokens) <= 4096)
        assertEquals(2500, plan.planningSafetyTokens)
    }

    @Test fun saturatedPromptDoesNotInventAResultAllowance() {
        val plan = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), settings)
        val saturated = plan.copy(promptTokens = RequestAdmission.maximumEstimatedPrompt(8192L - 1024).toInt())
        assertEquals(0, AppSearchResultReservation.bytes(saturated, settings))
        assertEquals(0, AppSearchResultReservation.bytes(saturated.copy(promptTokens = Int.MAX_VALUE), settings))
    }

    @Test fun recordedCapacityCannotBeExpandedByLargerCurrentSettings() {
        val limits = settings.copy(contextTokens = 4096)
        val plan = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), limits)
        assertEquals(1536, AppSearchResultReservation.bytes(plan, settings))
        assertEquals(4096, plan.capacity?.tokens)
    }

    @Test(expected = IllegalArgumentException::class)
    fun smallerCurrentCeilingRequiresReplanningInsteadOfReusingTheLargerPlan() {
        val plan = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), settings)
        AppSearchResultReservation.bytes(plan, settings.copy(contextTokens = 4096))
    }

    @Test fun unknownCapacityOrUnretainedSafetyCannotFundSearch() {
        val plan = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), settings)
        assertEquals(0, AppSearchResultReservation.bytes(plan.copy(capacity = null), settings))
        assertEquals(0, AppSearchResultReservation.bytes(plan.copy(planningSafetyTokens = null), settings))
        assertEquals(0, AppSearchResultReservation.bytes(plan.copy(capacity = PlannedContextCapacity(Int.MAX_VALUE, CapacityProvenance.UNKNOWN)), settings.copy(contextTokens = Int.MAX_VALUE)))
    }

    @Test fun explicitAndImplicitOutputReservationsAreNotReduced() {
        val explicit = settings.copy(outputTokens = 7000)
        val plan = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), explicit)
        val bytes = AppSearchResultReservation.bytes(plan, explicit)
        assertTrue(bytes in 1 until 3072)
        assertEquals(7000, plan.outputTokens)
        val automatic = settings.copy(outputTokens = 0)
        val unpinned = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), automatic)
        assertEquals(null, unpinned.outputTokens)
        val available = AppSearchResultReservation.bytes(unpinned, automatic)
        val input = unpinned.promptTokens + available / 3L
        assertTrue(input + RequestAdmission.estimateSafety(input) + minOf(4096, automatic.contextTokens / 4) <= automatic.contextTokens)
    }

    @Test fun existingAllowanceIsNotReplacedOrReplenished() {
        val plan = ContextBudgetService.plan(emptyList(), "Current task.", emptyList(), settings)
        assertEquals(0, AppSearchResultReservation.bytes(plan.copy(toolResultBytes = 48), settings))
    }
}
