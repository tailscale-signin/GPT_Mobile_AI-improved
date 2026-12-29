package dev.chungjungsoo.gptmobile.data.readiness

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Test

class MemoryPreviewFallbackTest {
    @Test fun listeningSearchReusesExactWordsAndRejectsChangedHistoryScopePermissionsAndOwners() = runTest {
        val vault = mockk<FactVaultRepository>(relaxed = true)
        val snapshot = MutableStateFlow(FactVaultSnapshot(enabled = true))
        var boundary = MemoryScope()
        val words = "What did I say about the costume?"
        val remembered = FactRecall(includesHistory = true)
        coEvery { vault.state } returns snapshot
        coEvery { vault.scopeForChat(1) } answers { boundary }
        coEvery { vault.recallReadOnly(words, 1, 0, true, false, "previous", any()) } returns remembered
        val coordinator = MemoryPreviewCoordinator(vault, backgroundScope)
        val owner = coordinator.openVoice(1, "profile")
        coordinator.previewVoice(owner, words, true, false, "previous")
        coordinator.previewVoice(owner, words, true, false, "previous")
        io.mockk.coVerify(exactly = 2) { vault.recallReadOnly(words, 1, 0, true, false, "previous", any()) }
        suspend fun recall(text: String = words, history: String = "previous") = coordinator.voiceRecall(1, "profile", text, 17, true, false, history)
        org.junit.Assert.assertEquals(remembered, recall())
        org.junit.Assert.assertNull(recall("What did I say about the custom?"))
        org.junit.Assert.assertNull(recall(history = "another turn"))
        boundary = MemoryScope(key = "project:other")
        org.junit.Assert.assertNull(recall())
        boundary = MemoryScope()
        snapshot.value = snapshot.value.copy(enabled = false)
        org.junit.Assert.assertNull(recall())
        snapshot.value = snapshot.value.copy(enabled = true)
        val replacement = coordinator.openVoice(1, "profile")
        coordinator.closeVoice(owner)
        org.junit.Assert.assertNull(recall())
        coordinator.previewVoice(replacement, words, true, false, "previous")
        coordinator.closeVoice(replacement)
        org.junit.Assert.assertNull(recall())
    }

    @Test fun slowSemanticLookupReturnsCompletedLexicalFallbackAtDeadline() = runTest {
        val vault = mockk<FactVaultRepository>()
        val lexical = FactRecall()
        coEvery { vault.state } returns MutableStateFlow(FactVaultSnapshot(enabled = true))
        coEvery { vault.scopeForChat(1) } returns MemoryScope()
        coEvery { vault.recallReadOnly("toolbar", 1, 7, true, false, "", false) } returns lexical
        coEvery { vault.recallReadOnly("toolbar", 1, 7, true, false, "", true) } coAnswers { awaitCancellation() }
        val coordinator = MemoryPreviewCoordinator(vault, backgroundScope)
        assertSame(lexical, coordinator.submitted(1, "local", "toolbar", 7, true, false, "", 50))
    }

    @Test fun coldSendAndConcurrentInterestLearningKeepRelevantRecallWithoutSharingAfterRevocation() = runTest {
        val vault = mockk<FactVaultRepository>()
        val initial = FactVaultSnapshot(enabled = true)
        val state = MutableStateFlow(FactVaultSnapshot())
        coEvery { vault.state } returns state
        coEvery { vault.ensureLoadedReadOnly() } coAnswers { state.value = initial }
        val coordinator = MemoryPreviewCoordinator(vault, backgroundScope)
        val selected = FactRecall(includesHistory = true)
        val topic = dev.chungjungsoo.gptmobile.data.rag.MemoryTopicEvidence("coffee", "personal", setOf("1:2"), 20L)
        coEvery { vault.recallReadOnly("coffee", 1, 2, true, false, "", false) } coAnswers {
            state.value = initial.copy(topics = listOf(topic))
            selected
        }
        coEvery { vault.recallReadOnly("coffee", 1, 2, true, false, "", true) } coAnswers { awaitCancellation() }
        assertSame(selected, coordinator.submitted(1, "local", "coffee", 2, true, false, "", 50))
        coEvery { vault.recallReadOnly("coffee", 1, 2, true, false, "", true) } coAnswers {
            state.value = initial.copy(enabled = false)
            selected
        }
        org.junit.Assert.assertEquals(FactRecall(), coordinator.submitted(1, "local", "coffee", 2, true, false, "", 50))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun draftsReuseOnlyAnAuthorizedMatchingLevelAndNeverCrossInvalidation() = runTest {
        val vault = mockk<FactVaultRepository>(relaxed = true)
        val words = "What was the last decision about the costume?"
        val snapshot = FactVaultSnapshot(enabled = true)
        coEvery { vault.state } returns MutableStateFlow(snapshot)
        coEvery { vault.scopeForChat(1) } returns MemoryScope()
        val coordinator = MemoryPreviewCoordinator(vault, backgroundScope)
        coordinator.draft(1, "selected", words, true, false) { null }
        advanceTimeBy(301)
        io.mockk.coVerify(exactly = 0) { vault.ensureLoadedReadOnly() }
        for (level in IntelligenceEffort.entries) {
            val prepared = FactRecall(includesHistory = true)
            val submitted = FactRecall()
            coEvery { vault.recallReadOnly(words, 1, 0, true, false, "", any(), level) } returns prepared
            coEvery { vault.recallReadOnly(words, 1, 17, true, false, "", any(), level) } returns submitted
            coordinator.draft(1, "selected", words, true, false) { level }
            advanceTimeBy(301)
            assertSame(prepared, coordinator.submitted(1, "selected", words, 17, true, false, "", 50, level))
            ReadinessInvalidation.advance(invalidateCatalogues = false)
            assertSame(submitted, coordinator.submitted(1, "selected", words, 17, true, false, "", 50, level))
        }
    }

    @Test fun acceptedCaptureDeduplicatesOnlyTheCurrentVersionAndIgnoresSupersededEdits() = runTest {
        val vault = mockk<FactVaultRepository>(relaxed = true)
        val coordinator = MemoryPreviewCoordinator(vault, backgroundScope)
        val original = "How does machine learning work?"
        val edit = "How does astrophotography work?"
        for (text in listOf(original, edit, original, original)) {
            coordinator.captureAccepted(text, 1, 17, true, "")
            kotlinx.coroutines.yield()
        }
        io.mockk.coVerify(exactly = 2) { vault.prepareTurn(original, 1, 17, isLocal = true, recall = false) }
        io.mockk.coVerify(exactly = 1) { vault.prepareTurn(edit, 1, 17, isLocal = true, recall = false) }
        val pending = kotlinx.coroutines.CompletableDeferred<Boolean>()
        coordinator.captureAccepted(edit, 1, 17, true, "") { pending.await() }
        kotlinx.coroutines.yield()
        coordinator.captureAccepted(original, 1, 17, true, "")
        pending.complete(true)
        kotlinx.coroutines.yield()
        kotlinx.coroutines.yield()
        coordinator.captureAccepted(original, 1, 17, true, "")
        kotlinx.coroutines.yield()
        io.mockk.coVerify(exactly = 1) { vault.prepareTurn(edit, 1, 17, isLocal = true, recall = false) }
        io.mockk.coVerify(exactly = 3) { vault.prepareTurn(original, 1, 17, isLocal = true, recall = false) }
    }

    @Test fun instantVoiceReusesLexicalResultAndRevokedAcceptedCaptureCanBeRetried() = runTest {
        val vault = mockk<FactVaultRepository>(relaxed = true)
        val words = "Remember I prefer a short answer"
        val level = IntelligenceEffort.INSTANT
        coEvery { vault.state } returns MutableStateFlow(FactVaultSnapshot(enabled = true))
        coEvery { vault.scopeForChat(1) } returns MemoryScope()
        val prepared = FactRecall(includesHistory = true)
        coEvery { vault.recallReadOnly(words, 1, 0, true, false, "", false, level) } returns prepared
        val coordinator = MemoryPreviewCoordinator(vault, backgroundScope)
        val owner = coordinator.openVoice(1, "selected")
        coordinator.previewVoice(owner, words, true, false, "", level)
        org.junit.Assert.assertEquals(prepared, coordinator.voiceRecall(1, "selected", words, 17, true, false, "", true, level))
        org.junit.Assert.assertNull(coordinator.voiceRecall(1, "selected", words, 17, true, false, "", false, IntelligenceEffort.PRO))
        coordinator.closeVoice(owner)
        coordinator.captureAccepted(words, 1, 17, true, "", level) { false }
        kotlinx.coroutines.yield()
        io.mockk.coVerify(exactly = 0) { vault.prepareTurn(words, 1, 17, isLocal = true, recall = false, effort = level) }
        coordinator.captureAccepted(words, 1, 17, true, "", level) { true }
        kotlinx.coroutines.yield()
        io.mockk.coVerify(exactly = 1) { vault.prepareTurn(words, 1, 17, isLocal = true, recall = false, effort = level) }
    }
}
