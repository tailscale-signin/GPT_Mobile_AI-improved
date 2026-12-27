package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchRunProjectionTest {
    private val questions = listOf(ResearchQuestion("Q1", "What does the data show?"), ResearchQuestion("Q2", "What limitations remain?"))
    private val task = AcceptedResearchTask(
        taskId = researchHash("task:root"), rootWorkId = "root", chatId = 1, originatingUserMessageId = 3,
        taskText = "Compare results", intent = "REQUIRED", participantUids = listOf("one", "two"), primaryUid = "one",
        settingsRevision = "policy", sourceAuthorityRevision = "scope", acceptedAt = 10L, targetSources = 10,
        reviewedPlan = ReviewedResearchPlan(researchHash("Compare results"), questions.map { ReviewedResearchQuestion(it.id, it.text) }, ResearchOutputFormat.FULL_REPORT)
    )
    private val quote = "The group reported a consistent reduction in average time across the observed conditions."
    private val source = ResearchSource("S1", "https://first.org/source", "Study", "Read", "$quote Investigators limited the finding to this specific test, its participants and its equipment. The original measurements are supplied alongside the study design and limitations.", versionId = "v1")
    private val claim = ResearchClaim("Time fell", "S1", quote, "Supported", "Q1", "Relevant", exactQuoteVerified = true, sourceVersion = "v1", passageHash = researchHash(source.passage))
    private val snapshot = ResearchSnapshot(task.taskText, rootWorkId = "root", taskId = task.taskId, questionPlan = questions, claims = listOf(claim), sources = listOf(source))

    @Test fun everyLevelUsesTheAcceptedPlanAndKeepsCoverageSeparateFromDelivery() {
        val goals = listOf(2, 5, 10, 30, 100, 100)
        assertEquals(goals.size, IntelligenceEffort.entries.size)
        IntelligenceEffort.entries.forEachIndexed { i, effort ->
            val goal = requireNotNull(MultiSearchResearchSelection().withEffortPreset(effort).presetSourceTarget)
            assertEquals(goals[i], goal)
            val accepted = task.copy(effortPreset = effort, targetSources = goal)
            val fresh = projectResearchRunEvidence(accepted, emptyList(), null)
            assertEquals(questions, fresh.questions)
            assertTrue(fresh.covered.isEmpty())
            val start = ResearchExecutionRecord.accept(accepted)
            val full = start.transition(start.attempt.attemptId, 0, ResearchAttemptState.FETCHING, 20, readableSources = goal)
            assertEquals(ResearchRunStage.READ, full.attempt.state.runStage())
            assertFalse(full.attempt.state.terminal)
            val result = projectResearchRunEvidence(accepted, listOf(ResearchSession("1", 1, snapshot)), null)
            assertEquals(setOf("Q1"), result.covered)
            assertEquals(claim to source, result.finding)
        }
    }

    @Test fun unchangedIdsCannotBorrowAnotherProfilesSourceOrAnotherChatsClaims() {
        val one = ResearchSession("1", 1, snapshot.copy(sources = listOf(source.copy(versionId = "v2"))))
        val two = ResearchSession("2", 1, snapshot.copy(claims = emptyList()))
        val other = ResearchSession("3", 2, snapshot)
        val wrongTurn = ResearchSession("4", 1, snapshot.copy(originatingUserMessageId = 4))
        val result = projectResearchRunEvidence(task, listOf(one, two, other, wrongTurn), null)
        assertEquals(2, result.sources.size)
        assertTrue(result.covered.isEmpty())
        assertNull(result.finding)
    }

    @Test fun narrowingSupersedesANewerCopyOfTheOriginalPlan() {
        val old = ResearchSession("1", 1, snapshot.copy(updatedAt = 22L))
        val narrow = ResearchSession("2", 1, snapshot.copy(questionScopeRevision = 1, questionPlan = questions.drop(1), updatedAt = 11L))
        val result = projectResearchRunEvidence(task, listOf(old, narrow), null)
        assertEquals(questions.drop(1), result.questions)
        assertTrue(result.covered.isEmpty())
        assertNull(result.finding)
    }

    @Test fun receiptStatesControlTheStageAndRecoveryMessage() {
        val accepted = ResearchExecutionRecord.accept(task)
        val id = accepted.attempt.attemptId
        val started = accepted.transition(id, 0, ResearchAttemptState.SEARCHING, 11L, dispatched = true, runId = "one")
        val interrupted = started.transition(id, 0, ResearchAttemptState.INTERRUPTED, 12L)
        assertNull(interrupted.attempt.state.runStage())
        assertTrue(requireNotNull(interrupted.runNotice(false, 13L)).contains("provider"))
        val failed = started.transition(id, 0, ResearchAttemptState.FAILED_DELIVERY, 14L)
        assertTrue(requireNotNull(failed.runNotice(false, 15L)).contains("Writing stopped"))
        assertTrue(requireNotNull(started.runNotice(true, 15L)).contains("deadline"))
        assertEquals("4:57 / 15 min", researchTimeDetail(0L, 900_000L, 297_000L))
        assertEquals("15:00 / 15 min", researchTimeDetail(0L, 900_000L, 960_000L))
    }
}
