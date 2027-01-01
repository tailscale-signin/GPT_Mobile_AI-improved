package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttempt
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction
import dev.chungjungsoo.gptmobile.data.research.ResearchOperationalReceipt
import dev.chungjungsoo.gptmobile.data.research.ResearchSchedulingAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchProgressPresentationTest {
    private fun execution(state: ResearchAttemptState = ResearchAttemptState.SEARCHING): ResearchExecutionRecord = ResearchExecutionRecord(
        accepted = AcceptedResearchTask(
            taskId = "task", rootWorkId = "work", chatId = 1, originatingUserMessageId = 2,
            taskText = "Compare sources", intent = "research", participantUids = listOf("profile"), primaryUid = "profile",
            settingsRevision = "settings", sourceAuthorityRevision = "authority", acceptedAt = 1, targetSources = 5
        ),
        attempt = ResearchAttempt("attempt", "task", 2, state, readableSources = 3, updatedAt = 4),
        scheduling = ResearchSchedulingAction("schedule", "attempt", 2, ResearchNextAction.SCHEDULE)
    )

    @Test fun historyUsesOnlyThisAttemptAndRetainsChangesAcrossAWaitCycle() {
        fun receipt(sequence: Long, state: ResearchAttemptState) = ResearchOperationalReceipt(sequence, "attempt", 2, state, time = sequence)
        val records = listOf(
            receipt(1, ResearchAttemptState.ACCEPTED),
            receipt(2, ResearchAttemptState.SEARCHING),
            receipt(3, ResearchAttemptState.SEARCHING),
            receipt(4, ResearchAttemptState.WAITING_RESOURCE),
            receipt(5, ResearchAttemptState.SEARCHING),
            receipt(6, ResearchAttemptState.COMPLETED).copy(attemptId = "older"),
            receipt(7, ResearchAttemptState.COMPLETED).copy(generation = 1)
        )
        assertEquals(listOf(1L, 2L, 4L, 5L), researchActivityHistory(execution().copy(receipts = records.reversed())).map { it.sequence })
        assertTrue(researchActivityHistory(execution()).isEmpty())
    }

    @Test fun waitingAndPartialStatesKeepMeasuredSourceCountsWithoutClaimingCompletion() {
        val waiting = researchProgressPresentation(execution(ResearchAttemptState.WAITING_RESOURCE))
        assertFalse(waiting.working)
        assertEquals("3 of 5 readable sources retained", waiting.detail)
        val partial = researchProgressPresentation(execution(ResearchAttemptState.PARTIAL))
        assertTrue(partial.needsAttention)
        assertEquals("Partial research report delivered", partial.headline)
        assertFalse(partial.working)
        assertEquals(ResearchAttemptState.entries.size, ResearchAttemptState.entries.map(::researchAttemptTitle).distinct().size)
    }

    @Test fun adaptiveTargetsAreNotDisplayedAsMandatoryQuotasAtAnyEffort() {
        IntelligenceEffort.entries.take(6).forEach { effort ->
            assertEquals("3 readable sources retained · adaptive target: 5", researchSourceProgressDetail(3, 5, effort))
        }
        assertEquals("3 of 5 readable sources retained", researchSourceProgressDetail(3, 5, null))
        assertEquals("3 readable sources retained", researchSourceProgressDetail(3, 0, IntelligenceEffort.PRO))
    }

    @Test fun unreadableAcceptedPolicyKeepsLegacySourceGoalPresentation() {
        val record = execution()
        val invalid = record.copy(accepted = record.accepted.copy(researchIntelligencePolicyJson = "invalid"))
        assertEquals("3 of 5 readable sources retained", researchProgressPresentation(invalid).detail)
    }

    @Test fun receiptHistoryPreservesAllStagesWithoutCopyingRawProviderDiagnostics() {
        val records = (1L..50L).map { sequence ->
            ResearchOperationalReceipt(sequence, "attempt", 2, if (sequence % 2L == 0L) ResearchAttemptState.SEARCHING else ResearchAttemptState.WAITING_RESOURCE, code = "PRIVATE PROVIDER DATA", time = sequence)
        }
        val history = researchActivityHistory(execution().copy(receipts = records))
        assertEquals(50, history.size)
        assertEquals(1L, history.first().sequence)
        assertTrue(history.none { researchAttemptTitle(it.state).contains("PRIVATE") })
    }
}
