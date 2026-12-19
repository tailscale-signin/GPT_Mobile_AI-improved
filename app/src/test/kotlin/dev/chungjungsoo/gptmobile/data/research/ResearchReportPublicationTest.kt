package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReportPublicationTest {
    private val text = "A complete nonempty partial report retained with its unresolved criteria."
    private fun receipt(value: String = text) = ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(value))
    private fun accepted() = AcceptedResearchTask(taskId = researchHash("task:7:10"), rootWorkId = "7:10", chatId = 7, originatingUserMessageId = 10, taskText = "Research the accepted task", intent = "REQUIRED", participantUids = listOf("worker"), primaryUid = "worker", settingsRevision = "settings", sourceAuthorityRevision = "authority", acceptedAt = 1)

    @Test fun publicationRequiresExactBytesAndAcknowledgmentCannotRegressOrChangeOwner() {
        val saved = ResearchReportPublication(rootWorkId = "7:10", chatId = 7, attemptId = "attempt", attemptGeneration = 0, runId = "run", revision = 1, previousDigest = null, policyDigest = "policy", text = text, receipt = receipt(), savedAtMillis = 1)
        assertTrue(runCatching { saved.copy(text = "$text Changed") }.isFailure)
        assertTrue(runCatching { saved.copy(text = "", receipt = receipt("")) }.isFailure)
        val attached = saved.acknowledge(42, saved.receipt.revisionId, false, 2)
        val drawn = attached.acknowledge(42, saved.receipt.revisionId, true, 3)
        val repeated = drawn.acknowledge(42, saved.receipt.revisionId, false, 4)
        assertEquals(ResearchPublicationState.DRAWN, repeated.state)
        assertEquals(2L, repeated.attachedAtMillis)
        assertEquals(3L, repeated.drawnAtMillis)
        assertTrue(runCatching { drawn.acknowledge(43, saved.receipt.revisionId, true, 5) }.isFailure)
        assertTrue(runCatching { drawn.acknowledge(42, "other-revision", true, 5) }.isFailure)
    }

    @Test fun realTemporaryStoreAllowsOneConcurrentFinalizerAndIdempotentOwnerRetry() = runBlocking {
        val directory = Files.createTempDirectory("research-publication-cas").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val task = store.accept(accepted(), persistent = false)
            val attempt = requireNotNull(store.execution(task.rootWorkId, false)).attempt
            val attempts = (1..16).map { index ->
                async(Dispatchers.Default) { runCatching { store.savePublication(task.rootWorkId, "writer-$index", attempt, null, text, receipt(), persistent = false) }.getOrNull() }
            }.awaitAll()
            assertEquals(1, attempts.count { it != null })
            val winner = requireNotNull(attempts.single { it != null })
            assertEquals(winner, store.publication(task.rootWorkId, false))
            assertEquals(winner, store.savePublication(task.rootWorkId, winner.runId, attempt, null, text, receipt(), false))
            assertTrue(runCatching { store.savePublication(task.rootWorkId, "other-finalizer", attempt, winner.receipt.revisionId, text, receipt(), false) }.isFailure)
            assertFalse(store.acknowledgePublication(task.rootWorkId, winner.runId, attempt, 42, "wrong-digest", true, false))
            assertTrue(store.acknowledgePublication(task.rootWorkId, winner.runId, attempt, 42, winner.receipt.revisionId, false, false))
            assertEquals(ResearchPublicationState.ATTACHED, store.publication(task.rootWorkId, false)?.state)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun newerAttemptFencesOldWriterAndRequiresPriorRevisionDigest() = runBlocking {
        val directory = Files.createTempDirectory("research-publication-generation").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val task = store.accept(accepted(), false)
            val first = requireNotNull(store.execution(task.rootWorkId, false)).attempt
            val saved = store.savePublication(task.rootWorkId, "first", first, null, text, receipt(), false)
            store.transition(task.rootWorkId, first.attemptId, first.generation, ResearchAttemptState.INTERRUPTED, false)
            val next = requireNotNull(store.resumeAttempt(task.rootWorkId, "explicit-resume", false)).attempt
            val revised = "$text A later authorized revision."
            assertTrue(runCatching { store.savePublication(task.rootWorkId, "first", first, saved.receipt.revisionId, revised, receipt(revised), false) }.isFailure)
            assertTrue(runCatching { store.savePublication(task.rootWorkId, "second", next, null, revised, receipt(revised), false) }.isFailure)
            val final = store.savePublication(task.rootWorkId, "second", next, saved.receipt.revisionId, revised, receipt(revised), false)
            assertEquals(2L, final.revision)
            assertEquals(saved.receipt.revisionId, final.previousDigest)
            assertFalse(store.acknowledgePublication(task.rootWorkId, "first", first, 42, saved.receipt.revisionId, true, false))
            assertEquals(revised, store.publication(task.rootWorkId, false)?.text)
        } finally {
            directory.deleteRecursively()
        }
    }
}
