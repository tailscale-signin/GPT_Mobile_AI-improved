package dev.chungjungsoo.gptmobile.presentation.service

import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchNotificationTargetTest {
    private fun task(userMessage: Int) = ResearchExecutionRecord.accept(
        AcceptedResearchTask(
            taskId = researchHash("task:7:$userMessage"), rootWorkId = "7:$userMessage",
            chatId = 7, originatingUserMessageId = userMessage, taskText = "task", intent = "REQUIRED",
            participantUids = listOf("writer"), primaryUid = "writer", settingsRevision = "v1",
            sourceAuthorityRevision = "web", acceptedAt = 1, targetSources = 10
        )
    )

    private fun ResearchExecutionRecord.finish(state: ResearchAttemptState, readable: Int = 10) =
        transition(attempt.attemptId, attempt.generation, state, 20, runId = "owner", checkpointId = "revision", readableSources = readable)

    private fun ResearchExecutionRecord.target(message: Int = 11) = researchNotificationTarget(this, attempt.attemptId, "owner", message, "revision")

    @Test fun simultaneousReportsInOneChatHaveIndependentStableIdsAndExactMessageTargets() {
        val full = task(10).finish(ResearchAttemptState.COMPLETED)
        val limited = task(14).finish(ResearchAttemptState.PARTIAL, 4)
        val first = requireNotNull(full.target())
        val second = requireNotNull(limited.target(15))
        assertFalse(first.partial)
        assertTrue(second.partial)
        assertEquals(11, first.messageId)
        assertEquals(15, second.messageId)
        assertEquals(4, second.readable)
        assertEquals(10, second.target)
        assertNotEquals(first.eventId, second.eventId)
        assertNotEquals(first.reportId, second.reportId)
        assertEquals(researchHash(listOf(7, "7:10", "owner", 11, "revision").joinToString("\u0000")), first.reportId)
        assertEquals(first.eventId, UUID.fromString(first.eventId).toString())
        assertEquals(first, full.target())
    }

    @Test fun retryHasItsOwnIdentityAndStaleContributorOrRevisionCannotEmit() {
        val first = task(10).finish(ResearchAttemptState.PARTIAL, 3)
        val next = first.resume("continue", 25).finish(ResearchAttemptState.COMPLETED)
        assertNotEquals(first.target()?.eventId, next.target()?.eventId)
        assertNull(researchNotificationTarget(next, first.attempt.attemptId, "owner", 11, "revision"))
        assertNull(researchNotificationTarget(next, next.attempt.attemptId, "other", 11, "revision"))
        assertNull(researchNotificationTarget(next, next.attempt.attemptId, "owner", 11, "old-revision"))
    }

    @Test fun cancelledPausedFailedAndUndeliveredWorkNeverSignalsCompletion() {
        val initial = task(12)
        for (state in ResearchAttemptState.entries - setOf(ResearchAttemptState.COMPLETED, ResearchAttemptState.PARTIAL)) {
            assertNull(state.name, initial.finish(state).target())
        }
        assertNull(initial.finish(ResearchAttemptState.COMPLETED).target(0))
        assertNull(initial.finish(ResearchAttemptState.PARTIAL, 0).target())
        assertTrue(requireNotNull(initial.finish(ResearchAttemptState.COMPLETED, 2).target()).partial)
    }
}
