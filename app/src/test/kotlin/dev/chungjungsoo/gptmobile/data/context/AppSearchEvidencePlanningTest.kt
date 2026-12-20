package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSearchEvidencePlanningTest {
    @Test fun normalAndDetailedWritersReserveEvidenceBeforeOptionalHistory() {
        for (output in listOf(768, 1536)) {
            val limits = TokenBudgetSettings(contextTokens = 4096, outputTokens = output)
            val current = turn("Search the current release notes for Orion.", current = true)
            val history = (1..12).map { turn("Earlier topic $it " + "historical context ".repeat(70)) }
            val turns = history + current
            val minimum = AppSearchResultReservation.minimumTokens(limits)
            val ordinary = ContextBudgetService.plan(turns, "Preserve the current question.", emptyList(), limits)
            val plan = ContextBudgetService.plan(turns, "Preserve the current question.", emptyList(), limits, minimumResultTokens = minimum)

            assertEquals(1024, minimum)
            assertTrue(plan.toolResultBytes >= minimum * 3)
            assertEquals(current, plan.turns.last())
            assertEquals(output, plan.outputTokens)
            assertTrue(plan.turns.size < ordinary.turns.size)
            assertTrue(plan.tools.isEmpty())
            assertTrue(plan.authorizedTools.isEmpty())
            val futureInput = ContextBudgetService.breakdown(plan.turns, plan.system, plan.tools).total + plan.toolResultBytes / 3L
            assertTrue(futureInput + maxOf(RequestAdmission.estimateSafety(futureInput), requireNotNull(plan.planningSafetyTokens).toLong()) + output <= limits.contextTokens)
            assertEquals(0, AppSearchResultReservation.bytes(plan, limits, appAcquisition = true))
        }
    }

    @Test fun evidenceReservationRetainsExplicitlyRequiredConversation() {
        val prior = turn("Use the Canadian release and retain metric units.")
        val current = turn("Review the previous response and search the current Orion release.", current = true)
        val limits = TokenBudgetSettings(contextTokens = 4096, outputTokens = 768)
        val plan = ContextBudgetService.plan(
            listOf(prior, current),
            "Retain the user's source and unit constraints.",
            emptyList(),
            limits,
            minimumResultTokens = AppSearchResultReservation.minimumTokens(limits)
        )
        assertEquals(listOf(prior, current), plan.turns)
        assertTrue(requireNotNull(plan.conversationCoverage).complete)
        assertTrue(plan.toolResultBytes >= 3072)
    }

    @Test fun unusedInitialCapacityCanStillDeepenTheEvidencePacket() {
        val limits = TokenBudgetSettings(contextTokens = 8192, outputTokens = 1024)
        val plan = ContextBudgetService.plan(
            listOf(turn("Search the current Orion release.", current = true)),
            "Keep the answer relevant.",
            emptyList(),
            limits,
            minimumResultTokens = AppSearchResultReservation.minimumTokens(limits)
        )
        assertEquals(4096 * 3, plan.toolResultBytes)
        assertEquals(1024, plan.outputTokens)
        assertEquals(0, AppSearchResultReservation.bytes(plan, limits, appAcquisition = true))
    }

    @Test fun ordinaryTextOnlyTurnsRetainTheirExistingNoResultReservation() {
        val limits = TokenBudgetSettings(contextTokens = 4096, outputTokens = 768)
        val plan = ContextBudgetService.plan(listOf(turn("Hello.", current = true)), "", emptyList(), limits)
        assertEquals(0, plan.toolResultBytes)
        assertEquals(0, AppSearchResultReservation.minimumTokens(TokenBudgetSettings()))
    }

    private fun turn(text: String, current: Boolean = false) = ConversationTurn(MessageV2(content = text, platformType = null), null, current)
}
