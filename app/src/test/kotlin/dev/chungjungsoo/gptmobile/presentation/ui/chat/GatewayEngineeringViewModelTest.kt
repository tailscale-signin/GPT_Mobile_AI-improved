package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.lifecycle.viewModelScope
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringActivityPage
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringCheckpoints
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequest
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringSettings
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringUpdate
import dev.chungjungsoo.gptmobile.data.github.GatewayObservationPolicy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayEngineeringViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = mockk<GatewayEngineeringRepository>()
    private val first = binding(1)
    private val second = binding(2)
    private lateinit var model: GatewayEngineeringViewModel

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        coEvery { repository.bindings(first.chatId) } returns listOf(first)
        coEvery { repository.bindings(second.chatId) } returns listOf(second)
        coEvery { repository.options() } returns GatewayEngineeringSettings()
        coEvery { repository.retainedOutputDownloads(any()) } returns emptyMap()
        coEvery { repository.observeVisible(any(), any(), any()) } returns GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, 60_000)
        model = GatewayEngineeringViewModel(repository, dispatcher)
    }

    @After fun tearDown() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun lateDownloadMetadataCannotEnterAnotherConversation() = runTest(dispatcher) {
        val ready = CompletableDeferred<Unit>()
        val retained = dev.chungjungsoo.gptmobile.data.github.GatewayOutputDownloadStatus("original-output", 65536, 140000, verified = false)
        coEvery { repository.retainedOutputDownloads(first.chatId) } coAnswers {
            withContext(NonCancellable) { ready.await() }
            mapOf(retained.key to retained)
        }
        model.bind(first.chatId)
        runCurrent()
        model.bind(second.chatId)
        runCurrent()
        ready.complete(Unit)
        runCurrent()
        assertEquals(listOf(second), model.state.value.bindings)
        assertTrue(model.state.value.outputDownloads.isEmpty())
        assertNull(model.state.value.error)
    }

    @Test fun pendingDownloadMetadataDoesNotHideCachedJobsOrOverwriteNewerObservations() = runTest(dispatcher) {
        val ready = CompletableDeferred<Unit>()
        val retained = dev.chungjungsoo.gptmobile.data.github.GatewayOutputDownloadStatus("original-output", 65536, 140000, verified = false)
        coEvery { repository.retainedOutputDownloads(first.chatId) } coAnswers {
            ready.await()
            mapOf(retained.key to retained)
        }
        model.bind(first.chatId)
        runCurrent()
        assertEquals(listOf(first), model.state.value.bindings)
        val updated = first.copy(seenRevision = 42)
        coEvery { repository.bindings(first.chatId) } returns listOf(updated)
        model.setVisible("download-fixture", first.chatId, true)
        try {
            runCurrent()
            assertEquals(listOf(updated), model.state.value.bindings)
            ready.complete(Unit)
            runCurrent()
            assertEquals(listOf(updated), model.state.value.bindings)
            assertEquals(mapOf(retained.key to retained), model.state.value.outputDownloads)
        } finally {
            model.setVisible("download-fixture", first.chatId, false)
        }
    }

    @Test fun queuedCheckpointsCannotPublishIntoAnotherChatAndDuplicateTapsRemainReserved() = runTest(dispatcher) {
        val firstResult = GatewayEngineeringCheckpoints("job-1", 1, state = "RUNNING")
        val secondResult = GatewayEngineeringCheckpoints("job-2", 2, state = "COMPLETED")
        coEvery { repository.checkpoints(first.request.requestId) } returns firstResult
        coEvery { repository.checkpoints(second.request.requestId) } returns secondResult
        model.bind(first.chatId)
        runCurrent()
        assertEquals(listOf(first), model.state.value.bindings)

        model.checkpoints(first)
        model.checkpoints(first)
        assertTrue(model.state.value.busy)
        coVerify(exactly = 0) { repository.checkpoints(any()) }
        model.bind(second.chatId)
        assertTrue(model.state.value.busy)
        assertTrue(model.state.value.bindings.isEmpty())
        assertNull(model.state.value.checkpoints)
        runCurrent()

        coVerify(exactly = 1) { repository.checkpoints(first.request.requestId) }
        assertEquals(listOf(second), model.state.value.bindings)
        assertNull(model.state.value.checkpoints)
        assertNull(model.state.value.error)
        assertFalse(model.state.value.busy)

        model.checkpoints(second)
        runCurrent()
        coVerify(exactly = 1) { repository.checkpoints(second.request.requestId) }
        assertEquals(second to secondResult, model.state.value.checkpoints)
        assertEquals(listOf(second), model.state.value.bindings)
        assertFalse(model.state.value.busy)
    }

    @Test fun queuedCandidateDetailsCannotPublishIntoAnotherChat() = runTest(dispatcher) {
        coEvery { repository.candidatePage(first.request.requestId, "candidate-1", 0) } returns ("first chat candidate" to null)
        coEvery { repository.candidatePage(second.request.requestId, "candidate-2", 0) } returns ("second chat candidate" to null)
        model.bind(first.chatId)
        runCurrent()
        assertEquals(listOf(first), model.state.value.bindings)

        model.inspectCandidate(first, "candidate-1")
        assertTrue(model.state.value.busy)
        coVerify(exactly = 0) { repository.candidatePage(any(), any(), any()) }
        model.bind(second.chatId)
        assertNull(model.state.value.evidencePreview)
        assertNull(model.state.value.candidateCursor)
        runCurrent()

        coVerify(exactly = 1) { repository.candidatePage(first.request.requestId, "candidate-1", 0) }
        assertEquals(listOf(second), model.state.value.bindings)
        assertNull(model.state.value.evidencePreview)
        assertNull(model.state.value.candidateCursor)
        assertNull(model.state.value.error)
        assertFalse(model.state.value.busy)

        model.inspectCandidate(second, "candidate-2")
        runCurrent()
        coVerify(exactly = 1) { repository.candidatePage(second.request.requestId, "candidate-2", 0) }
        assertEquals("second chat candidate", model.state.value.evidencePreview)
        assertEquals(CandidatePageCursor(second, "candidate-2", 0, null), model.state.value.candidateCursor)
        assertEquals(listOf(second), model.state.value.bindings)
        assertFalse(model.state.value.busy)
    }

    @Test fun queuedEvidenceCannotPublishIntoAnotherChat() = runTest(dispatcher) {
        coEvery { repository.evidence(first.request.requestId, "receipt-1") } returns "first chat evidence"
        coEvery { repository.evidence(second.request.requestId, "receipt-2") } returns "second chat evidence"
        model.bind(first.chatId)
        runCurrent()
        assertEquals(listOf(first), model.state.value.bindings)

        model.evidence(first, "receipt-1")
        assertTrue(model.state.value.busy)
        coVerify(exactly = 0) { repository.evidence(any(), any()) }
        model.bind(second.chatId)
        assertNull(model.state.value.evidencePreview)
        runCurrent()

        coVerify(exactly = 1) { repository.evidence(first.request.requestId, "receipt-1") }
        assertEquals(listOf(second), model.state.value.bindings)
        assertNull(model.state.value.evidencePreview)
        assertNull(model.state.value.error)
        assertFalse(model.state.value.busy)

        model.evidence(second, "receipt-2")
        runCurrent()
        coVerify(exactly = 1) { repository.evidence(second.request.requestId, "receipt-2") }
        assertEquals("second chat evidence", model.state.value.evidencePreview)
        assertEquals(listOf(second), model.state.value.bindings)
        assertFalse(model.state.value.busy)
    }

    @Test fun aFailedAutomaticSliceStillPublishesSavedChangesAndItsError() = runTest(dispatcher) {
        val later = second.copy(request = second.request.copy(chatId = first.chatId))
        val refreshed = later.copy(job = GatewayEngineeringJob("job-2", "owner/repo-2", "work-2", state = "REVIEW", revision = 2, createdAt = 1.0, deadline = 10.0, message = "Reviewing"))
        var saved = listOf(first, later)
        var failing = true
        coEvery { repository.bindings(first.chatId) } answers { saved }
        coEvery { repository.observeVisible(first.chatId, any(), any()) } coAnswers {
            saved = listOf(first, refreshed)
            GatewayObservationPolicy.Observation(if (failing) GatewayObservationPolicy.Status.FAILED else GatewayObservationPolicy.Status.OBSERVED, 60_000, failure = if (failing) java.io.IOException("Original gateway unavailable") else null)
        }
        model.setVisible("test", first.chatId, true)
        try {
            runCurrent()
            coVerify(exactly = 1) { repository.observeVisible(first.chatId, any(), any()) }
            assertEquals(listOf(first, refreshed), model.state.value.bindings)
            assertEquals("Original gateway unavailable", model.state.value.error)
            coVerify(exactly = 0) { repository.reconnect(any(), any()) }
            failing = false
            advanceTimeBy(30_000)
            runCurrent()
            coVerify(exactly = 2) { repository.observeVisible(first.chatId, any(), any()) }
            assertNull(model.state.value.error)
        } finally {
            model.setVisible("test", first.chatId, false)
        }
    }

    @Test fun foregroundCancellationStopsBeforeTheNextJob() = runTest(dispatcher) {
        coEvery { repository.bindings(first.chatId) } returns listOf(first, second)
        coEvery { repository.observeVisible(first.chatId, any(), any()) } throws CancellationException("Surface closed")
        model.setVisible("test", first.chatId, true)
        try {
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()
            coVerify(exactly = 1) { repository.observeVisible(first.chatId, any(), any()) }
            coVerify(exactly = 0) { repository.observe(second.request.requestId) }
            assertNull(model.state.value.error)
        } finally {
            model.setVisible("test", first.chatId, false)
        }
    }

    @Test fun reviewPromotionAndCancellationKeepForegroundUpdatesResponsive() = runTest(dispatcher) {
        for (phase in listOf("REVIEW", "PROMOTE", "CANCELLING")) {
            val active = first.copy(job = GatewayEngineeringJob("job-1", "owner/repo-1", "work-1", state = phase, revision = 1, createdAt = 1.0, deadline = 10.0, message = phase))
            coEvery { repository.bindings(first.chatId) } returns listOf(active)
            var observations = 0
            coEvery { repository.observeVisible(first.chatId, any(), any()) } coAnswers {
                observations++
                GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, 60_000)
            }
            model.setVisible("test", first.chatId, true)
            try {
                runCurrent()
                assertEquals(1, observations)
                advanceTimeBy(5_000)
                runCurrent()
                assertEquals(2, observations)
            } finally {
                model.setVisible("test", first.chatId, false)
            }
            runCurrent()
        }
    }

    @Test fun conservingAutomaticPollingDoesNotDelayExplicitCheck() = runTest(dispatcher) {
        coEvery { repository.observeVisible(first.chatId, any(), any()) } returns GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, 300_000, GatewayObservationPolicy.Reason.BATTERY_SAVER)
        coEvery { repository.observe(first.request.requestId) } returns first
        model.setVisible("test", first.chatId, true)
        try {
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            coVerify(exactly = 1) { repository.observeVisible(first.chatId, any(), any()) }
            model.check(first)
            runCurrent()
            coVerify(exactly = 1) { repository.observe(first.request.requestId) }
            advanceTimeBy(25_000)
            runCurrent()
            coVerify(exactly = 2) { repository.observeVisible(first.chatId, any(), any()) }
        } finally {
            model.setVisible("test", first.chatId, false)
        }
    }

    @Test fun offlineActivityPagingKeepsOnlyOneWindowAndFailedReadsKeepThePreviousCursor() = runTest(dispatcher) {
        model.bind(first.chatId)
        runCurrent()
        coEvery { repository.openWorkspace(first.request.requestId) } throws java.io.IOException("Gateway offline")
        model.openWorkspace(first)
        runCurrent()
        assertEquals(first.request.requestId, model.state.value.workspaceRequestId)
        assertNull(model.state.value.workspace)
        assertEquals("Gateway offline", model.state.value.error)
        val older = GatewayEngineeringActivityPage(first.request.requestId, 302, listOf(GatewayEngineeringUpdate(301, "READ", "Saved observation", 301.0)), true)
        coEvery { repository.activityPage(first.request.requestId, 302) } returns older
        model.activityPage(first, 302)
        runCurrent()
        assertEquals(older, model.state.value.activityPage)
        assertEquals(listOf(null, 302), model.state.value.activityCursors)
        assertNull(model.state.value.error)

        coEvery { repository.activityPage(first.request.requestId, 301) } throws java.io.IOException("History unavailable")
        model.activityPage(first, 301)
        runCurrent()
        assertEquals(older, model.state.value.activityPage)
        assertEquals(listOf(null, 302), model.state.value.activityCursors)
        assertEquals("History unavailable", model.state.value.error)

        coEvery { repository.activityPage(first.request.requestId, null) } returns GatewayEngineeringActivityPage(first.request.requestId, null, emptyList(), false)
        model.activityPage(first, null, newer = true)
        runCurrent()
        assertNull(model.state.value.activityPage)
        assertEquals(listOf<Int?>(null), model.state.value.activityCursors)
        coVerify(exactly = 1) { repository.openWorkspace(first.request.requestId) }
        coVerify(exactly = 0) { repository.observe(any()) }
        coVerify(exactly = 0) { repository.reconnect(any(), any()) }
        coVerify(exactly = 0) { repository.workspace(any()) }
    }

    @Test fun lateHistoryPageCannotEnterAnotherChat() = runTest(dispatcher) {
        model.bind(first.chatId)
        runCurrent()
        coEvery { repository.openWorkspace(first.request.requestId) } throws java.io.IOException("Gateway offline")
        model.openWorkspace(first)
        runCurrent()
        val ready = CompletableDeferred<Unit>()
        coEvery { repository.activityPage(first.request.requestId, 302) } coAnswers {
            withContext(NonCancellable) { ready.await() }
            GatewayEngineeringActivityPage(first.request.requestId, 302, listOf(GatewayEngineeringUpdate(301, "READ", "Saved observation", 301.0)), true)
        }
        model.activityPage(first, 302)
        runCurrent()
        model.bind(second.chatId)
        runCurrent()
        ready.complete(Unit)
        runCurrent()
        assertNull(model.state.value.activityPage)
        assertNull(model.state.value.workspaceRequestId)
        assertEquals(listOf<Int?>(null), model.state.value.activityCursors)
        assertEquals(listOf(second), model.state.value.bindings)
    }

    private fun binding(chatId: Int) = GatewayEngineeringBinding(
        profileUid = "gateway-$chatId",
        endpoint = "https://gateway-$chatId.invalid/v1",
        request = GatewayEngineeringRequest(
            repository = "owner/repo-$chatId",
            branch = "work-$chatId",
            base = "main",
            objective = "Saved task $chatId",
            model = "model-$chatId",
            chatId = chatId,
            requestId = "request-$chatId"
        )
    )
}
