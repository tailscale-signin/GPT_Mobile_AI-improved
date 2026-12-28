package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.memory.v2.AesGcmMemoryCipher
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReportLibraryTest {
    @Test fun retryArchiveIoWithTheSameIdAndSurfaceTerminalErrors() = runBlocking {
        val id = report().id
        var calls = 0
        val first = runCatching {
            ResearchArchiveWrites.save(id) {
                calls++
                throw java.io.IOException("disk full")
            }
        }
        assertTrue(first.exceptionOrNull() is java.io.IOException)
        assertEquals(3, calls)
        assertTrue(id in ResearchArchiveWrites.failures.value)
        assertTrue(ResearchArchiveWrites.save(id) { true })
        assertFalse(id in ResearchArchiveWrites.failures.value)
        calls = 0
        assertFalse(ResearchArchiveWrites.save(id) { calls++ == 1 })
        assertEquals(1, calls)
        val cancelled = runCatching { ResearchArchiveWrites.save(id) { throw kotlinx.coroutines.CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertFalse(id in ResearchArchiveWrites.failures.value)
    }

    private val cipher = AesGcmMemoryCipher(KeyGenerator.getInstance("AES").generateKey())

    private fun exercise(block: suspend (File, ResearchReportLibrary) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("research-library").toFile()
        try {
            block(directory, ResearchReportLibrary(directory, cipher))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun report(root: String = "root", answer: String = "Initial result", chatId: Int = 8): SavedResearchReport {
        val question = "How much GPU memory do the textures need?"
        val source = ResearchSource(
            id = "S1",
            url = "https://example.org/research",
            title = "Texture formats",
            status = "Read",
            passage = "An RGBA8 texture has four components and each component takes eight bits. A texture with 2048 by 2048 texels therefore requires sixteen mebibytes of storage for the top level alone.",
            versionId = "capture-1"
        )
        return SavedResearchReport(
            question, root, chatId, "run-$root", 1,
            ResearchSnapshot(question, sources = listOf(source), targetSources = 10, rootWorkId = root, taskChatId = chatId),
            answer,
            ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, true, "packet", researchHash(answer), sourceIds = listOf("S1")),
            savedAtMillis = 100L, messageId = 32, unread = true
        )
    }

    @Test fun effortBelongsToTheSpecificSavedRevisionEvenWhenTargetsMatch() = exercise { directory, library ->
        val base = report("legacy")
        val legacy = base.copy(snapshot = base.snapshot.copy(targetSources = 100))
        val pro = legacy.copy(rootWorkId = "pro", snapshot = legacy.snapshot.copy(rootWorkId = "pro"), effortPreset = IntelligenceEffort.PRO)
        val ultra = legacy.copy(rootWorkId = "ultra", snapshot = legacy.snapshot.copy(rootWorkId = "ultra"), effortPreset = IntelligenceEffort.ULTRA)
        assertTrue(library.retain(legacy, null) { true })
        assertTrue(library.retain(pro, legacy.id) { true })
        assertTrue(library.retain(ultra, pro.id) { true })
        val reopened = ResearchReportLibrary(directory, cipher)
        assertNull(requireNotNull(reopened.open(legacy.id)).effortPreset)
        assertEquals(IntelligenceEffort.PRO, reopened.open(pro.id)?.effortPreset)
        assertEquals(IntelligenceEffort.ULTRA, reopened.open(ultra.id)?.effortPreset)
        assertEquals(ultra.effortPreset, reopened.index().reports.single { it.id == ultra.id }.effortPreset)
        assertEquals(3L, reopened.open(ultra.id)?.revision)
    }

    @Test fun eachRevisionKeepsItsAcceptedScopeAcrossChatsWithoutInferringLegacyPermissions() = exercise { directory, library ->
        val legacy = report("legacy")
        assertTrue(library.retain(legacy, null) { true })
        var parent = legacy.id
        val revisions = ResearchContentScope.entries.mapIndexed { index, scope ->
            val item = report(root = "scope-$index", chatId = 9 + index).copy(sourceScope = scope)
            assertTrue(library.retain(item, parent) { true })
            val expected = item.copy(parentId = parent)
            parent = item.id
            expected
        }
        val reopened = ResearchReportLibrary(directory, cipher)
        assertNull(requireNotNull(reopened.open(legacy.id)).sourceScope)
        for (expected in revisions) {
            val actual = requireNotNull(reopened.open(expected.id))
            assertEquals(expected.parentId, actual.parentId)
            assertEquals(expected.sourceScope, actual.sourceScope)
            assertEquals(expected.sourceScope, reopened.index().reports.single { it.id == expected.id }.sourceScope)
        }
    }

    @Test fun linkedContinuationInheritsTopicAndDeletingOneRevisionDoesNotDamageTheOther() = exercise { directory, library ->
        val first = report()
        assertTrue(library.retain(first, null) { true })
        val topic = library.createTopic(" Game art ")
        assertEquals("Game art", library.createTopic("game ART"))
        library.move(first.id, topic)
        val second = report(root = "next", answer = "Further evidence", chatId = 9)
        assertTrue(library.retain(second, first.id) { true })
        val reopened = ResearchReportLibrary(directory, cipher)
        val index = reopened.index()
        assertEquals(2, index.matching("gpu", topic).size)
        assertEquals(2, index.matching("art", null).size)
        assertTrue(index.matching("unrelated", topic).isEmpty())
        val prior = requireNotNull(reopened.open(first.id))
        val revised = requireNotNull(reopened.open(second.id))
        assertEquals(first.text, prior.text)
        assertEquals(1L, prior.revision)
        assertEquals(first.id, revised.parentId)
        assertEquals(2L, revised.revision)
        assertEquals(second.text, revised.text)
        assertEquals(topic, revised.topic)
        val original = first.snapshot.sources.single()
        val evidence = revised.snapshot.sources.single()
        assertEquals(original.passage, evidence.passage)
        assertEquals(original.versionId, evidence.versionId)
        assertEquals(second.receipt, revised.receipt)
        assertFalse(revised.complete)
        reopened.remove(first.id)
        assertFalse(library.retain(first, null) { true })
        assertNull(library.open(first.id))
        assertEquals(revised.text, library.open(second.id)?.text)
        library.deleteChat(second.chatId)
        assertTrue(library.index().reports.isEmpty())
    }

    @Test fun duplicateCompletionIsIdempotentAndUnreadRequiresTheCorrectMessage() = exercise { directory, library ->
        val report = report()
        kotlinx.coroutines.coroutineScope {
            (1..10).map { async(Dispatchers.Default) { ResearchReportLibrary(directory, cipher).retain(report, null) { true } } }.awaitAll()
        }
        val row = library.index().reports.single()
        assertTrue(row.unread)
        assertNull(library.open(report.id, 99, report.messageId))
        assertNull(library.open(report.id, report.chatId, 87))
        val key = ResearchReportKey(report.chatId, report.rootWorkId, report.runId, report.receipt.revisionId)
        assertNull(library.openPublication(key.copy(chatId = 7)))
        assertNull(library.openPublication(key.copy(runId = "sibling")))
        assertNull(library.openPublication(key.copy(revisionId = researchHash("different publication"))))
        assertTrue(library.index().reports.single().unread)
        assertEquals(report.id, library.open(report.id, report.chatId, report.messageId)?.id)
        assertTrue(library.retain(report, null) { true })
        assertFalse(library.index().reports.single().unread)
        assertFalse(directory.listFiles().orEmpty().any { file -> file.readBytes().decodeToString().contains(report.question) })
    }

    @Test fun temporaryPrivateAndUnresolvedChatOwnersNeverPersist() = exercise { directory, library ->
        assertTrue(canArchiveResearchReport(true, false, false, false))
        assertFalse(canArchiveResearchReport(false, false, false, false))
        assertFalse(canArchiveResearchReport(true, true, false, false))
        assertFalse(canArchiveResearchReport(true, false, true, false))
        assertFalse(canArchiveResearchReport(true, false, false, true))
        assertFalse(canArchiveResearchReport(true, false, null, null))
        val report = report()
        assertFalse(library.retain(report, null) { false })
        var checks = 0
        assertFalse(library.retain(report, null) { ++checks == 1 })
        assertTrue(directory.listFiles().orEmpty().isEmpty())
        assertTrue(runCatching { library.retain(report.copy(text = "Changed"), null) { true } }.isFailure)
        assertTrue(runCatching { library.retain(report.copy(chatId = 2), null) { true } }.isFailure)
        assertTrue(runCatching { library.retain(report.copy(rootWorkId = "other"), null) { true } }.isFailure)
        assertTrue(library.index().reports.isEmpty())
    }

    @Test fun adaptiveCoverageSurvivesReopeningWithoutPromotingEarlyFinishes() = exercise { directory, library ->
        val first = report()
        val covered = first.copy(complete = true, receipt = first.receipt.copy(reportValidity = ResearchReportValidity.ACCEPTED))
        assertTrue(library.retain(covered, null) { true })
        val partial = covered.copy(runId = "partial", complete = false)
        assertTrue(library.retain(partial, null) { true })
        val empty = covered.copy(runId = "empty", snapshot = covered.snapshot.copy(sources = emptyList()))
        assertTrue(library.retain(empty, null) { true })
        val reopened = ResearchReportLibrary(directory, cipher)
        assertTrue(requireNotNull(reopened.open(covered.id)).complete)
        assertFalse(requireNotNull(reopened.open(partial.id)).complete)
        assertFalse(requireNotNull(reopened.open(empty.id)).complete)
    }

    @Test fun sourceBodiesSpanCipherFramesAndSurviveReopen() = exercise { directory, library ->
        val random = kotlin.random.Random(127)
        val first = report()
        val sources = List(38) { i ->
            first.snapshot.sources.single().copy(
                id = "S${i + 1}",
                url = "https://example.org/paper/$i",
                canonicalUrl = "https://example.org/paper/$i",
                versionId = "v-$i",
                passage = java.util.Base64.getEncoder().encodeToString(random.nextBytes(32000))
            )
        }
        val large = first.copy(snapshot = first.snapshot.copy(sources = sources))
        assertTrue(library.retain(large, null) { true })
        val reopened = ResearchReportLibrary(directory, cipher)
        assertEquals(sources.map { it.passage }, reopened.open(large.id)?.snapshot?.sources?.map { it.passage })
    }

    private fun accepted(report: SavedResearchReport): ResearchExecutionRecord {
        val task = AcceptedResearchTask(
            taskId = researchHash("task:${report.rootWorkId}"), rootWorkId = report.rootWorkId, chatId = report.chatId, originatingUserMessageId = 31,
            taskText = report.question, intent = "REQUIRED", participantUids = listOf("profile"), primaryUid = "profile", settingsRevision = "1",
            sourceAuthorityRevision = "2", acceptedAt = 1L, targetSources = 10
        )
        return ResearchExecutionRecord.accept(task)
    }

    @Test fun progressCardNeverFallsBackToAPreviousAttemptAfterRemoval() = exercise { _, library ->
        val first = report()
        val next = first.copy(runId = "retry", messageId = 33, revision = 2)
        val before = accepted(first)
        fun finish(record: ResearchExecutionRecord, result: SavedResearchReport) = record.transition(
            record.attempt.attemptId,
            record.attempt.generation,
            ResearchAttemptState.PARTIAL,
            100 + record.attempt.generation,
            runId = result.runId,
            checkpointId = result.receipt.revisionId
        )
        val original = finish(before, first)
        assertTrue(library.retain(first, null) { true })
        val resumed = original.resume("continue", 101)
        assertNull(resumed.publishedReportKey())
        val terminal = finish(resumed, next)
        assertNull(terminal.copy(receipts = original.receipts).publishedReportKey())
        val key = requireNotNull(terminal.publishedReportKey())
        // Two runs can produce identical text. Neither a stale transient report nor a
        // previous encrypted revision may satisfy the retry's progress card.
        assertFalse(key.matches(first))
        assertNull(library.openPublication(key))
        assertTrue(library.retain(next, null) { true })
        assertEquals(next.id, library.openPublication(key)?.id)
        library.remove(next.id)
        assertNull(library.openPublication(key))
        assertTrue(library.index().reports.single().unread)
        assertEquals(first.id, library.openPublication(requireNotNull(original.publishedReportKey()))?.id)
    }

    @Test fun settlementRequiresTerminalAttemptMessageAndExactRevision() {
        val report = report()
        val before = accepted(report)
        val attempt = before.attempt
        val terminal = before.transition(
            attempt.attemptId,
            attempt.generation,
            ResearchAttemptState.PARTIAL,
            100,
            runId = report.runId,
            checkpointId = report.receipt.revisionId
        )
        fun save(record: ResearchExecutionRecord, run: String = report.runId, id: Int = 32, text: String = report.text) =
            settledResearchReport(record, attempt, run, id, text, report.receipt, report.snapshot, complete = false, unread = true)
        assertNull(save(before))
        assertNull(save(terminal, run = "other"))
        assertNull(save(terminal, id = 0))
        assertNull(save(terminal, text = "Other report"))
        assertNull(save(terminal.copy(attempt = terminal.attempt.copy(generation = 2L))))
        assertEquals(report.id, save(terminal)?.id)
        assertNull(requireNotNull(save(terminal)).sourceScope)
        fun withScope(value: String) = requireNotNull(save(terminal.copy(accepted = terminal.accepted.copy(sourceScope = value))))
        assertNull(withScope("future-unknown").sourceScope)
        for (scope in ResearchContentScope.entries) {
            val saved = withScope(scope.name)
            assertEquals(scope, saved.sourceScope)
            assertEquals(report.id, saved.id)
        }
        assertTrue(save(terminal)?.unread == true)
        assertFalse(requireNotNull(save(terminal)).complete)
    }
}
