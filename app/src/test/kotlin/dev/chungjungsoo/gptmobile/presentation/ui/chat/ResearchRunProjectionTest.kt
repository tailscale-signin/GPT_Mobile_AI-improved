package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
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
        assertEquals(goals.size, IntelligenceEffort.entries.take(6).size)
        IntelligenceEffort.entries.take(6).forEachIndexed { i, effort ->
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
            assertEquals(claim.text, compactResearchEvidence(accepted, listOf(ResearchSession("1", 1, snapshot)), null)?.finding)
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

    @Test fun compactPreviewAndCountersNeverBorrowAnotherProfilesCapture() {
        val reviewed = claim.copy(reviewInvocationId = "review", reviewedSourceVersion = "v1")
        val claimant = ResearchSession("one", 1, snapshot.copy(sources = listOf(source.copy(versionId = "v2")), claims = listOf(reviewed)))
        val reader = ResearchSession("two", 1, snapshot.copy(claims = emptyList()))
        val unrelated = ResearchSession("other", 2, snapshot.copy(claims = listOf(reviewed)))
        val compact = requireNotNull(compactResearchEvidence(task, listOf(claimant, reader, unrelated), null))
        assertNull(compact.finding)
        assertEquals(0, compact.counts.reviewedClaims)
        assertEquals(0, compact.counts.relevantSources)
    }

    @Test fun approvedQuestionTextWinsOverAReusedIdAndRemovedQuestionsStayHidden() {
        val replaced = snapshot.copy(questionPlan = listOf(ResearchQuestion("Q1", "A different topic"), questions.last()), updatedAt = 30L)
        val sessions = listOf(ResearchSession("one", 1, replaced))
        val projected = projectResearchRunEvidence(task, sessions, null)
        assertEquals(questions, projected.questions)
        assertTrue(projected.covered.isEmpty())
        assertNull(compactResearchEvidence(task, sessions, null)?.finding)
        val narrowed = ResearchSession("two", 1, snapshot.copy(questionScopeRevision = 1, questionPlan = questions.drop(1), updatedAt = 5L))
        assertNull(compactResearchEvidence(task, listOf(narrowed, ResearchSession("one", 1, snapshot)), null)?.finding)
    }

    @Test fun compactPreviewWaitsForTheSameIndependentReviewAsTheMonitor() {
        val profile = PlatformV2(uid = "fixture", name = "Fixture", model = "fixture", apiUrl = "https://example.org/v1")
        val policy = ResearchIntelligencePolicy.freeze(
            ResearchIntelligenceSettings(reviewRequirement = ResearchReviewRequirement.REQUIRED_INDEPENDENT),
            profile,
            listOf(profile),
            emptySet(),
            1000
        )
        val reviewed = claim.copy(
            independentReview = true,
            extractedBy = "openai/gpt-4.1",
            extractionInvocationId = "extract",
            reviewedBy = "anthropic/claude-sonnet-4",
            reviewInvocationId = "review",
            reviewedSourceVersion = "v1"
        )
        for (candidate in listOf(claim, reviewed.copy(reviewedBy = reviewed.extractedBy), reviewed.copy(reviewedSourceVersion = "stale"), reviewed)) {
            val sessions = listOf(ResearchSession("one", 1, snapshot.copy(claims = listOf(candidate))))
            val evidence = projectResearchRunEvidence(task, sessions, policy)
            val compact = requireNotNull(compactResearchEvidence(task, sessions, policy))
            assertEquals(evidence.finding?.first?.text, compact.finding)
            assertEquals(if (candidate == reviewed) claim.text else null, compact.finding)
            assertEquals(if (candidate == reviewed) 1 else 0, compact.counts.independentClaims)
        }
    }

    @Test fun recoveryShowsTheTypedFailureWithoutEchoingUntrustedText() {
        val accepted = ResearchExecutionRecord.accept(task)
        val id = accepted.attempt.attemptId
        val blocked = accepted.transition(id, 0, ResearchAttemptState.FAILED_NO_EVIDENCE, 12L, reason = "RESEARCH_WORKER_PRICE_UNKNOWN")
        assertTrue(requireNotNull(blocked.runNotice(false, 13L)).contains("prices"))
        val partial = accepted.transition(id, 0, ResearchAttemptState.PARTIAL, 12L, reason = "NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE", checkpointId = "report", readableSources = 1)
        assertEquals(dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RETRY_DELIVERY, partial.attempt.nextAction)
        assertTrue(requireNotNull(partial.runNotice(false, 13L)).contains("cited passage"))
        val unknown = accepted.transition(id, 0, ResearchAttemptState.FAILED_NO_EVIDENCE, 12L, reason = "private provider text")
        assertNull(unknown.deliveryGuidance())
        assertFalse(requireNotNull(unknown.runNotice(false, 13L)).contains("private provider text"))
    }

    @Test fun writingRetryKeepsTheAcceptedScopeAndGoalAtEveryLevel() {
        assertEquals(3, ResearchContentScope.entries.size)
        for (scope in ResearchContentScope.entries) {
            for (effort in IntelligenceEffort.entries.take(6)) {
                val goal = requireNotNull(MultiSearchResearchSelection().withEffortPreset(effort).presetSourceTarget)
                val accepted = task.copy(sourceScope = scope.name, effortPreset = effort, targetSources = goal)
                val original = ResearchExecutionRecord.accept(accepted)
                val id = original.attempt.attemptId
                val partial = original.transition(id, 0, ResearchAttemptState.PARTIAL, 20, reason = "RESEARCH_RETRY_WRITING_AVAILABLE", checkpointId = "report", readableSources = 1)
                assertEquals(dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RETRY_DELIVERY, partial.attempt.nextAction)
                val retry = partial.resume("research-write-retry:$id", 30)
                assertEquals(accepted, retry.accepted)
                assertEquals("report", retry.attempt.checkpointId)
                assertTrue(requireNotNull(retry.runNotice(false, 31)).contains("saved evidence"))
                assertTrue(requireNotNull(retry.runNotice(true, 32)).contains("deadline"))
                val waiting = retry.transition(retry.attempt.attemptId, 1, ResearchAttemptState.WAITING_PROVIDER_LIMIT, 33)
                assertTrue(requireNotNull(waiting.runNotice(false, 34)).contains("provider"))
                assertEquals(30L, waiting.writingRetryAtMillis())
            }
        }
    }

    @Test fun restoredNumericalPartialTargetsTheOriginalWriterOnly() {
        val accepted = ResearchExecutionRecord.accept(task)
        val writer = ResearchWriter(1, "writer-run", "two")
        val partial = accepted.transition(
            accepted.attempt.attemptId,
            0L,
            ResearchAttemptState.PARTIAL,
            12L,
            reason = "NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE",
            runId = writer.runId,
            profileUid = writer.profileUid,
            checkpointId = "report",
            readableSources = 1
        )
        val json = kotlinx.serialization.json.Json
        val serializer = ResearchExecutionRecord.serializer()
        val restored = json.decodeFromString(serializer, json.encodeToString(serializer, partial)).validated()
        val receipt = restored.receipts.last()
        val writers = listOf(ResearchWriter(0, "sibling", "one"), writer)
        assertEquals(ResearchDeliveryRetry.Direct(writer), researchDeliveryRetry(false, false, false, false, receipt.runId, receipt.profileUid, writers))
        assertEquals(ResearchDeliveryRetry.Unavailable, researchDeliveryRetry(false, false, false, false, receipt.runId, receipt.profileUid, writers.dropLast(1)))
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
