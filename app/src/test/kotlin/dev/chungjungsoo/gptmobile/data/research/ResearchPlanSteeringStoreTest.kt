package dev.chungjungsoo.gptmobile.data.research

import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the real temporary-chat store, including its task mutex, serialization and fences. */
class ResearchPlanSteeringStoreTest {
    private val plan = ResearchPlanContract(
        listOf(ResearchQuestion("Q1", "First objective"), ResearchQuestion("Q2", "Second objective"), ResearchQuestion("Q3", "Third objective")),
        listOf(ResearchQuery("search1", "first evidence", listOf("Q1")), ResearchQuery("search2", "second evidence", listOf("Q2")), ResearchQuery("mixed", "first and third evidence", listOf("Q1", "Q3")))
    )
    private fun task(chat: Int) = AcceptedResearchTask(taskId = researchHash("task:$chat:10"), rootWorkId = "$chat:10", chatId = chat, originatingUserMessageId = 10, taskText = "Compare all three objectives", intent = "REQUIRED", participantUids = listOf("worker"), primaryUid = "worker", settingsRevision = "settings", sourceAuthorityRevision = "authority", acceptedAt = 1, targetSources = 4)

    @Test fun narrowingPreservesEvidenceBudgetAuthorityAndIndependentTasks() = runBlocking {
        val directory = Files.createTempDirectory("temporary-research-steering").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val first = store.accept(task(1), false)
            val second = store.accept(task(2), false)
            store.plan(first.rootWorkId, plan.json().toString(), false)
            store.plan(second.rootWorkId, plan.json().toString(), false)
            val evidence = ResearchSnapshot(first.taskText, sources = listOf(ResearchSource("S1", "https://example.org/source", "Study", "Read", "Useful captured evidence stays available.")), questionPlan = plan.questions, questions = plan.questions.map { it.text }, searches = 7, attempts = 9)
            store.checkpoint(first, "run", "public", 0, evidence, false)
            val live = requireNotNull(store.execution(first.rootWorkId, false))
            store.transition(first.rootWorkId, live.attempt.attemptId, live.attempt.generation, ResearchAttemptState.CANCELLED, false)
            val execution = store.execution(first.rootWorkId, false)
            val manifest = store.manifest(first.rootWorkId, false)
            val review = requireNotNull(store.questionPlanReview(first.rootWorkId, false))
            val saved = store.narrowQuestionPlan(review, setOf("Q2"), false)
            assertEquals(1, saved.revision)
            assertEquals(listOf("Q2"), saved.plan.questions.map { it.id })
            assertEquals(listOf("search2"), saved.plan.queries.map { it.id })
            assertEquals(first, store.accepted(first.rootWorkId, false))
            assertEquals(execution, store.execution(first.rootWorkId, false))
            assertEquals(manifest, store.manifest(first.rootWorkId, false))
            assertEquals(evidence.copy(updatedAt = 0), store.retainedEvidence(first.rootWorkId, setOf("public"), false).single().snapshot.copy(updatedAt = 0))
            assertEquals(plan, store.questionPlanReview(second.rootWorkId, false)?.plan)
            assertTrue(runCatching { store.narrowQuestionPlan(review, setOf("Q1"), false) }.isFailure)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun activeStaleExpandedAndEmptySelectionsCannotChangeThePlan() = runBlocking {
        val directory = Files.createTempDirectory("research-steering-guards").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val accepted = store.accept(task(1), false)
            store.plan(accepted.rootWorkId, plan.json().toString(), false)
            val active = requireNotNull(store.questionPlanReview(accepted.rootWorkId, false))
            assertTrue(runCatching { store.narrowQuestionPlan(active, setOf("Q1"), false) }.isFailure)
            store.transition(accepted.rootWorkId, active.attempt.attemptId, active.attempt.generation, ResearchAttemptState.CANCELLED, false)
            assertTrue(runCatching { store.narrowQuestionPlan(active, setOf("Q1"), false) }.isFailure)
            val paused = requireNotNull(store.questionPlanReview(accepted.rootWorkId, false))
            listOf(emptySet(), setOf("outside"), setOf("Q1", "Q2", "Q3")).forEach { ids -> assertTrue(runCatching { store.narrowQuestionPlan(paused, ids, false) }.isFailure) }
            assertTrue(runCatching { store.narrowQuestionPlan(paused.copy(planDigest = "changed"), setOf("Q1"), false) }.isFailure)
            val narrowed = store.narrowQuestionPlan(paused, setOf("Q1", "Q2"), false)
            assertTrue(runCatching { store.narrowQuestionPlan(narrowed, setOf("Q1", "Q3"), false) }.isFailure)
            val latest = store.narrowQuestionPlan(narrowed, setOf("Q1"), false)
            assertEquals(2, latest.revision)
            val stored = ResearchPlanContract.parse(Json.parseToJsonElement(requireNotNull(store.plan(accepted.rootWorkId, persistent = false))).jsonObject)
            assertEquals(latest.plan, stored)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun simultaneousScopeSavesHaveOneWinnerAndNeverDispatch() = runBlocking {
        val directory = Files.createTempDirectory("research-steering-concurrency").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val accepted = store.accept(task(1), false)
            store.plan(accepted.rootWorkId, plan.json().toString(), false)
            val active = requireNotNull(store.execution(accepted.rootWorkId, false)).attempt
            store.transition(accepted.rootWorkId, active.attemptId, active.generation, ResearchAttemptState.CANCELLED, false)
            val review = requireNotNull(store.questionPlanReview(accepted.rootWorkId, false))
            val results = listOf("Q1", "Q2").map { question -> async { runCatching { store.narrowQuestionPlan(review, setOf(question), false) } } }.awaitAll()
            assertEquals(1, results.count { it.isSuccess })
            assertEquals(review.attempt, store.execution(accepted.rootWorkId, false)?.attempt)
            assertFalse(store.execution(accepted.rootWorkId, false)!!.receipts.any { it.dispatched })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun writingOnlyRecoveryProjectsSelectedQuestionsAndClaimsWithoutChangingArchive() = runBlocking {
        val directory = Files.createTempDirectory("research-writing-scope").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val accepted = store.accept(task(1), false)
            store.plan(accepted.rootWorkId, plan.json().toString(), false)
            val source = ResearchSource("S1", "https://example.org/objectives", "First and second objective evidence", "Read", "The first objective has captured support. The second objective also has captured support.", versionId = "version-original")
            val claims = listOf("Q1", "Q2").map { id ->
                ResearchClaim("Finding for $id", source.id, source.passage, "Supported", questionId = id, relevance = "Relevant", exactQuoteVerified = true, sourceVersion = capturedResearchVersion(source), passageHash = researchHash(source.passage))
            }
            val original = ResearchSnapshot(accepted.taskText, sources = listOf(source), claims = claims, questionPlan = plan.questions, questions = plan.questions.map { it.text }, taskId = accepted.taskId, rootWorkId = accepted.rootWorkId, taskChatId = accepted.chatId)
            store.checkpoint(accepted, "primary-writer", "public", 0, original, false)
            val active = requireNotNull(store.execution(accepted.rootWorkId, false)).attempt
            store.transition(accepted.rootWorkId, active.attemptId, active.generation, ResearchAttemptState.FAILED_DELIVERY, false, runId = "primary-writer")
            store.narrowQuestionPlan(requireNotNull(store.questionPlanReview(accepted.rootWorkId, false)), setOf("Q2"), false)
            val archived = store.retainedEvidence(accepted.rootWorkId, setOf("public"), false).single().snapshot
            val delivery = store.deliveryProjection(accepted.rootWorkId, accepted.chatId, archived, false)
            assertEquals(listOf("Q2"), delivery.questionPlan.map { it.id })
            assertEquals(listOf("Q2"), delivery.claims.map { it.questionId })
            assertEquals(source, delivery.sources.single())
            assertEquals(accepted.taskText, delivery.task)
            assertEquals(1, delivery.questionScopeRevision)
            assertEquals(1, ResearchSnapshot.parse(delivery.json())?.questionScopeRevision)
            val packet = dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPacket.build(delivery)
            assertEquals(listOf("Q2"), packet.json().rows("questions").map { it.text("id") })
            assertTrue(packet.claims.isNotEmpty())
            assertTrue(packet.claims.all { it.questionId == "Q2" })
            assertTrue(packet.instruction().contains("Answer only the questions"))
            assertEquals(1, ResearchCorpus.freeze(delivery).json().number("questionScopeRevision"))
            val scope = requireNotNull(ResearchCorpus.freeze(delivery).activeQuestionScope(accepted.taskText, accepted.chatId, accepted.rootWorkId))
            assertEquals("RESEARCH_SUBTASK_ONLY", scope.text("effect"))
            assertEquals(listOf("Q2"), scope.rows("selected_questions").map { it.text("id") })
            assertTrue(scope.text("instruction").contains("Preserve all independent original goals"))
            assertEquals(null, ResearchCorpus.freeze(delivery).copy(questionScopeRevision = 0).activeQuestionScope("unrelated legacy request"))
            assertTrue(runCatching { ResearchCorpus.freeze(delivery).activeQuestionScope(accepted.taskText, 2, accepted.rootWorkId) }.isFailure)
            assertTrue(runCatching { ResearchCorpus.freeze(delivery).activeQuestionScope(accepted.taskText, accepted.chatId, "another-root") }.isFailure)
            assertEquals(plan.questions, archived.questionPlan)
            assertEquals(claims.map { it.questionId }, archived.claims.map { it.questionId })
            assertEquals(0, archived.questionScopeRevision)
            assertEquals(archived, store.retainedEvidence(accepted.rootWorkId, setOf("public"), false).single().snapshot)
            assertTrue(runCatching { store.deliveryProjection(accepted.rootWorkId, 2, archived, false) }.isFailure)
            assertTrue(runCatching { store.deliveryProjection(accepted.rootWorkId, 1, archived.copy(taskId = "another-task"), false) }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun frozenCombinedWriterRejectsScopeChangesAndOlderWriterCannotBypassNewSelection() = runBlocking {
        val directory = Files.createTempDirectory("research-frozen-scope").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val accepted = store.accept(task(1), false)
            store.plan(accepted.rootWorkId, plan.json().toString(), false)
            val active = requireNotNull(store.execution(accepted.rootWorkId, false)).attempt
            val frozen = "combined-synthesis:original"
            store.transition(accepted.rootWorkId, active.attemptId, active.generation, ResearchAttemptState.FAILED_DELIVERY, false, runId = frozen)
            val review = requireNotNull(store.questionPlanReview(accepted.rootWorkId, false))
            assertEquals(FROZEN_RESEARCH_SCOPE_MESSAGE, runCatching { store.narrowQuestionPlan(review, setOf("Q2"), false) }.exceptionOrNull()?.message)
            store.requireFrozenDeliveryScope(accepted.rootWorkId, accepted.chatId, frozen, false)
            assertEquals(0, store.questionPlanReview(accepted.rootWorkId, false)?.revision)

            val resumed = requireNotNull(store.resumeAttempt(accepted.rootWorkId, "new-acquisition", false, expectedAttempt = review.attempt)).attempt
            store.transition(accepted.rootWorkId, resumed.attemptId, resumed.generation, ResearchAttemptState.FAILED_NO_EVIDENCE, false, runId = "new-primary")
            store.narrowQuestionPlan(requireNotNull(store.questionPlanReview(accepted.rootWorkId, false)), setOf("Q2"), false)
            assertEquals(FROZEN_RESEARCH_SCOPE_MESSAGE, runCatching { store.requireFrozenDeliveryScope(accepted.rootWorkId, accepted.chatId, frozen, false) }.exceptionOrNull()?.message)
            assertTrue(runCatching { store.requireFrozenDeliveryScope(accepted.rootWorkId, 2, frozen, false) }.isFailure)

            val selectedAttempt = requireNotNull(store.questionPlanReview(accepted.rootWorkId, false)).attempt
            val next = requireNotNull(store.resumeAttempt(accepted.rootWorkId, "selected-scope-writer", false, expectedAttempt = selectedAttempt)).attempt
            store.transition(accepted.rootWorkId, next.attemptId, next.generation, ResearchAttemptState.FAILED_DELIVERY, false, runId = "combined-synthesis:selected")
            store.requireFrozenDeliveryScope(accepted.rootWorkId, accepted.chatId, "combined-synthesis:selected", false)
            assertEquals(1, store.questionPlanReview(accepted.rootWorkId, false)?.revision)
        } finally {
            directory.deleteRecursively()
        }
    }
}
