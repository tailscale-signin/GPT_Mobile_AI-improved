package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import java.io.IOException
import java.net.ConnectException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Executes exact repository workspace-route declaration slices with real coordinator/store/codec. */
class GatewayWorkspaceObservationRoutesHostTest {
    private val accepted = listOf(
        GatewayEngineeringAcceptance("R1", listOf("src/R1.kt"), listOf("behavior R1")),
        GatewayEngineeringAcceptance("R2", listOf("src/R2.kt"), listOf("behavior R2"), dependsOn = listOf("R1"))
    )
    private val binding = WorkspaceObservationFixture.binding().let {
        it.copy(
            request = it.request.copy(acceptance = accepted),
            job = it.job!!.copy(
                id = "eng_" + "a".repeat(32),
                acceptance = accepted,
                chatId = it.request.chatId,
                taskScope = it.request.taskScope,
                detachSafe = true,
                acceptedAt = 1.0,
                serverNow = 2.0,
                deadline = 300.0,
                pauseSupported = true
            )
        )
    }
    private val engineering = GatewayEngineeringStore(binding)
    private val workspace = WorkspaceRepository()
    private val jobs = GatewayJobRepository()
    private val observations = GatewayWorkspaceObservationStore(workspace, jobs, engineering, SettingRepository())
    private val client = WorkspaceHostClient(WorkspaceObservationFixture.board().copy(jobId = binding.job!!.id))
    private val history = WorkspaceHostHistory(WorkspaceHostIdentity(binding.gatewayId!!, binding.principalId!!))
    private fun repository() = GatewayEngineeringRepository(engineering, observations, client, history)

    @Test fun explicitOpenCapturesVerifiedWorkspaceAndRestoresAfterRepositoryRecreation() = runBlocking {
        val live = repository().openWorkspace(binding.request.requestId)
        assertNull(live.historicalObservation)
        assertEquals(true, live.observationRetained)
        assertEquals(1, workspace.saves)
        assertEquals(1, client.reads)
        client.workspaceFailure = ConnectException("lost response")
        val recreated = repository()
        val saved = recreated.openWorkspace(binding.request.requestId)
        assertNotNull(saved.historicalObservation)
        assertTrue(saved.availableActions.isEmpty())
        assertEquals(1, recreated.observations)
        assertEquals(2, client.reads)
        assertEquals(1, workspace.saves)
    }

    @Test fun jobReadOutageCanOpenHistoryWithoutTryingAnotherWorkspaceRequest() = runBlocking {
        repository().openWorkspace(binding.request.requestId)
        val recreated = repository().also { it.observationFailure = ConnectException("offline during job observation") }
        val saved = recreated.openWorkspace(binding.request.requestId)
        assertNotNull(saved.historicalObservation)
        assertEquals(1, recreated.observations)
        assertEquals(1, client.reads)
        assertEquals(1, workspace.saves)
    }

    @Test fun accountGatewayAndSourceMismatchesDoNotHydrateSavedHistory() = runBlocking {
        repository().openWorkspace(binding.request.requestId)
        val baseline = workspace.reads
        client.principal = "other-principal"
        assertTrue(runCatching { repository().openWorkspace(binding.request.requestId) }.isFailure)
        client.principal = binding.principalId!!
        history.observed = history.observed.copy(gatewayId = "other-gateway")
        assertTrue(runCatching { repository().openWorkspace(binding.request.requestId) }.isFailure)
        history.observed = history.observed.copy(gatewayId = binding.gatewayId!!)
        client.board = client.board.copy(headSha = "b".repeat(40))
        assertTrue(runCatching { repository().openWorkspace(binding.request.requestId) }.isFailure)
        assertEquals(baseline, workspace.reads)
        assertEquals(1, workspace.saves)
    }

    @Test fun changedRouteDuringWorkspaceResponseCannotPublishOrRetainIt() = runBlocking {
        val repository = repository()
        client.onRead = { repository.configurationRevision = "c".repeat(64) }
        assertTrue(runCatching { repository.openWorkspace(binding.request.requestId) }.isFailure)
        assertEquals(0, workspace.saves)
        assertEquals(0, workspace.reads)
    }

    @Test fun credentialRotationOrPrivacyRevocationBlocksOfflineReadAtActualCaller() = runBlocking {
        repository().openWorkspace(binding.request.requestId)
        jobs.configurationRevision = "c".repeat(64)
        val recreated = repository().also { it.observationFailure = ConnectException("offline") }
        assertTrue(runCatching { recreated.openWorkspace(binding.request.requestId) }.isFailure)
        jobs.configurationRevision = "b".repeat(64)
        engineering.retentionAllowed = false
        assertTrue(runCatching { recreated.openWorkspace(binding.request.requestId) }.isFailure)
        assertNull(recreated.savedWorkspace(binding.request.requestId))
        assertEquals(1, client.reads)
        assertFalse(workspace.records.isEmpty())
    }

    @Test fun explicitObservationUsesOneControlLockAndOnlyACommittedReadMintsFreshness() = runBlocking {
        val repository = repository()
        engineering.beforeSave = { assertFalse(repository.project(binding).job!!.controls.isCurrent) }
        val observed = withTimeout(1_000) { repository.observe(binding.request.requestId) }
        assertTrue(observed.job!!.controls.isCurrent)
        assertTrue(observed.job.controls.canPause)
        assertEquals(1, client.jobReads)
        assertEquals(1, engineering.saves)
        assertNull(engineering.retained!!.job!!.controlObservation)
        val serialized = Json.encodeToString(GatewayEngineeringJob.serializer(), observed.job)
        assertFalse(serialized.contains("controlObservation"))
        val restored = Json.decodeFromString(GatewayEngineeringJob.serializer(), serialized)
        assertNull(restored.controlObservation)
        assertFalse(restored.controls.isCurrent)
    }

    @Test fun failedJobReadInvalidatesAnAlreadyRenderedControlReference() = runBlocking {
        val repository = repository()
        val shown = repository.observe(binding.request.requestId).job!!
        assertTrue(shown.controls.isCurrent)
        client.jobFailure = ConnectException("connection lost")
        assertTrue(runCatching { repository.observe(binding.request.requestId) }.isFailure)
        assertFalse(shown.controls.isCurrent)
        assertFalse(repository.project(engineering.retained!!).job!!.controls.isCurrent)
        assertEquals(1, engineering.saves)
    }

    @Test fun failedWorkspaceReadAndNonthrowingHistoricalFallbackCannotKeepControlAuthority() = runBlocking {
        val repository = repository()
        repository.openWorkspace(binding.request.requestId)
        val shown = repository.project(engineering.retained!!).job!!
        assertTrue(shown.controls.isCurrent)
        client.workspaceFailure = ConnectException("workspace lost")
        val history = repository.openWorkspace(binding.request.requestId)
        assertNotNull(history.historicalObservation)
        assertTrue(history.availableActions.isEmpty())
        assertFalse(shown.controls.isCurrent)
        assertFalse(repository.project(engineering.retained!!).job!!.controls.isCurrent)
        client.workspaceFailure = null
        val live = repository.openWorkspace(binding.request.requestId)
        val refreshed = repository.project(engineering.retained!!).job!!
        assertTrue(refreshed.controls.isCurrent)
        val saved = GatewayWorkspaceTransportFallback.afterObservation(null, live, transportUnavailable = true) {
            repository.savedWorkspace(binding.request.requestId)
        }
        assertNotNull(saved!!.historicalObservation)
        assertTrue(saved.availableActions.isEmpty())
        assertFalse(refreshed.controls.isCurrent)
    }

    @Test fun unknownAndUnavailableNetworkDeferralsInvalidateWithoutIssuingARead() = runBlocking {
        val repository = repository()
        for (available in listOf(null, false)) {
            repository.observationConditions.route = true
            val shown = repository.observe(binding.request.requestId).job!!
            assertTrue(shown.controls.isCurrent)
            val reads = client.jobReads
            repository.observationConditions.route = available
            assertFalse(repository.observeConditions().allowed)
            assertFalse(shown.controls.isCurrent)
            assertNull(repository.observeWorkspace(binding.request.requestId))
            assertFalse(shown.controls.isCurrent)
            assertEquals(reads, client.jobReads)
            assertEquals(0, client.reads)
        }
    }

    @Test fun responseTimeAndNetworkEpochStartBeforeTheGet() = runBlocking {
        val repository = repository()
        client.onGet = { Thread.sleep(40) }
        val delayed = repository.observe(binding.request.requestId).job!!
        val age = delayed.controlObservation!!.ageMillis(System.nanoTime() / 1_000_000, LocalServiceHealth.networkEpoch)
        assertTrue(age != null && age >= 35)
        client.onGet = { LocalServiceHealth.networkChanged() }
        val changed = repository.observe(binding.request.requestId).job!!
        assertFalse(changed.controls.isCurrent)
        assertFalse(delayed.controls.isCurrent)
        client.onGet = {}
        assertTrue(repository.observe(binding.request.requestId).job!!.controls.isCurrent)
    }

    @Test fun perPageNetworkDeferralCommitsReceivedCursorButDropsFreshControlStamp() = runBlocking {
        val repository = repository()
        val original = client.job
        client.pages += original.copy(revision = 6, nextRevision = 6, hasMoreUpdates = true)
        client.pages += original.copy(revision = 7, nextRevision = 7, hasMoreUpdates = false)
        client.onGet = { repository.observationConditions.route = null }
        val observed = repository.automaticPoll(binding.request.requestId)
        assertEquals(1, client.jobReads)
        assertEquals(6, observed.syncedRevision)
        assertEquals(6, engineering.retained!!.syncedRevision)
        assertFalse(observed.job!!.controls.isCurrent)
        assertEquals(1, client.pages.size)
        repository.observationConditions.route = true
        client.onGet = {}
        val refreshed = repository.observe(binding.request.requestId)
        assertEquals(7, refreshed.syncedRevision)
        assertTrue(refreshed.job!!.controls.isCurrent)
    }

    @Test fun aRecoveredCommandGetIsBoundBeforeItCanSupplyControlFreshness() = runBlocking {
        val repository = repository()
        val original = client.job.copy(conversationId = "saved-conversation")
        client.job = original
        engineering.retained = binding.copy(job = null)
        engineering.state = "OUTCOME_UNKNOWN"
        history.receipt = WorkspaceHostCommandReceipt(binding.request.requestId, original.id, original.conversationId!!, binding.gatewayId!!, binding.principalId!!)
        client.onGet = { repository.observationConditions.route = null }
        val observed = repository.automaticPoll(binding.request.requestId)
        assertEquals(original.id, observed.job!!.id)
        assertEquals(1, client.jobReads)
        assertEquals(1, engineering.saves)
        assertFalse(observed.job.controls.isCurrent)
    }

    @Test fun anUnverifiedOrUncommittedResponseCannotRefreshControls() = runBlocking {
        val repository = repository()
        val shown = repository.observe(binding.request.requestId).job!!
        client.job = client.job.copy(executionBindingId = "foreign-binding")
        assertTrue(runCatching { repository.observe(binding.request.requestId) }.isFailure)
        assertFalse(shown.controls.isCurrent)
        assertEquals(1, engineering.saves)
        client.job = binding.job!!
        engineering.beforeSave = { throw IOException("journal unavailable") }
        assertTrue(runCatching { repository.observe(binding.request.requestId) }.isFailure)
        assertFalse(repository.project(engineering.retained!!).job!!.controls.isCurrent)
        assertEquals(1, engineering.saves)
    }
}
