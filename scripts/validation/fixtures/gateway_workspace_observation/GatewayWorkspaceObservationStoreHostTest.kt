package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.repository.HostWorkspaceFeatures
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Executes the complete production store against declared storage/settings boundary ports. */
class GatewayWorkspaceObservationStoreHostTest {
    private val fixture = WorkspaceObservationFixture
    private val context = GitHubConversationContext("github", "owner", "repo", "main", "model")
    private val accepted = listOf(
        GatewayEngineeringAcceptance("R1", listOf("src/R1.kt"), listOf("behavior R1")),
        GatewayEngineeringAcceptance("R2", listOf("src/R2.kt"), listOf("behavior R2"), dependsOn = listOf("R1"))
    )
    private val binding = fixture.binding().let { it.copy(request = it.request.copy(acceptance = accepted), job = it.job!!.copy(acceptance = accepted), originalContext = context) }
    private val workspace = WorkspaceRepository()
    private val jobs = GatewayJobRepository()
    private val engineering = GatewayEngineeringStore(binding)
    private val settings = SettingRepository(HostWorkspaceFeatures(mapOf(1 to context)))
    private fun store() = GatewayWorkspaceObservationStore(workspace, jobs, engineering, settings)

    private suspend fun capture(): Boolean {
        val store = store()
        val owner = requireNotNull(store.prepare(binding))
        return store.retain(binding, owner, fixture.board(owner))
    }

    @Test fun actualStoreRecreationRestoresBoundGraphAndDoesNotHydrateDuringPreparation() = runBlocking {
        assertNotNull(store().prepare(binding))
        assertEquals(0, workspace.reads)
        assertTrue(capture())
        val restored = requireNotNull(store().read(binding))
        assertEquals(2, fixture.nodes(restored).size)
        assertEquals(binding.job!!.headSha, restored.headSha)
        assertTrue(restored.historicalObservation!!.graphComplete)
        assertTrue(restored.availableActions.isEmpty())
        assertEquals(1, workspace.saves)
    }

    @Test fun privacyProfileIdentityAndWorkspaceChangesDenyReadsBeforeDecrypting() = runBlocking {
        assertTrue(capture())
        val baseline = workspace.reads
        engineering.retentionAllowed = false
        assertNull(store().read(binding))
        engineering.retentionAllowed = true
        jobs.available = false
        assertNull(store().read(binding))
        jobs.available = true
        jobs.configurationRevision = null
        assertNull(store().read(binding))
        jobs.configurationRevision = "b".repeat(64)
        settings.features = HostWorkspaceFeatures(mapOf(1 to context.copy(connectionUid = "other")))
        assertNull(store().read(binding))
        settings.features = HostWorkspaceFeatures(mapOf(1 to context))
        engineering.retained = binding.copy(principalId = "other")
        assertNull(store().read(binding))
        assertEquals(baseline, workspace.reads)
    }

    @Test fun changedOrMissingCredentialRecordCannotAdoptOldObservation() = runBlocking {
        assertTrue(capture())
        jobs.configurationRevision = "c".repeat(64)
        assertNull(store().read(binding))
        assertTrue(capture())
        assertNotNull(store().read(binding))
        jobs.configurationRevision = "b".repeat(64)
        assertNull(store().read(binding))
    }

    @Test fun privacyOrBindingChangedDuringDecryptCannotPublishTheView() = runBlocking {
        assertTrue(capture())
        workspace.beforeRead = { engineering.retentionAllowed = false }
        assertNull(store().read(binding))
        engineering.retentionAllowed = true
        workspace.beforeRead = { engineering.retained = binding.copy(job = binding.job!!.copy(headSha = "b".repeat(40), revision = 6)) }
        assertNull(store().read(binding))
    }

    @Test fun newerSavedSourceCanReadEarlierHistoryWithoutClaimingCurrentState() = runBlocking {
        assertTrue(capture())
        val newer = binding.copy(job = binding.job!!.copy(headSha = "b".repeat(40), revision = 6))
        engineering.retained = newer
        val historical = requireNotNull(store().read(newer))
        assertFalse(historical.historicalObservation!!.sourceMatchesSavedJob)
        assertFalse(historical.historicalObservation!!.revisionMatchesSavedJob)
        assertEquals(5, historical.revision)
        assertTrue(historical.availableActions.isEmpty())
    }

    @Test fun captureCannotRaceCredentialRotationOrSourceReplacement() = runBlocking {
        val store = store()
        val owner = requireNotNull(store.prepare(binding))
        jobs.configurationRevision = "c".repeat(64)
        assertFalse(store.retain(binding, owner, fixture.board(owner)))
        assertEquals(0, workspace.saves)
        jobs.configurationRevision = "b".repeat(64)
        engineering.retained = binding.copy(job = binding.job!!.copy(revision = 6))
        assertFalse(store.retain(binding, owner, fixture.board(owner)))
        assertEquals(0, workspace.saves)
    }

    @Test fun everyOriginalRequestFieldParticipatesInTheObservationIdentity() = runBlocking {
        assertTrue(capture())
        for (request in listOf(binding.request.copy(durationHours = 6), binding.request.copy(repairAttempts = 1), binding.request.copy(expectedRevision = 4L), binding.request.copy(clientConversationId = "other"))) {
            val changed = binding.copy(request = request)
            engineering.retained = changed
            assertNull(store().read(changed))
        }
        engineering.retained = binding.copy(localAssistantMessageId = 33)
        assertNull(store().read(engineering.retained!!))
    }

    @Test fun uncertainWriteStorageCorruptionAndCancellationDoNotBecomeSuccessfulRecovery() = runBlocking {
        workspace.allowWrite = false
        assertFalse(capture())
        assertNull(store().read(binding))
        workspace.allowWrite = true
        assertTrue(capture())
        workspace.readFailure = IOException("encrypted record unavailable")
        assertNull(store().read(binding))
        val cancellation = CancellationException("cancelled")
        workspace.readFailure = cancellation
        assertEquals(cancellation, runCatching { store().read(binding) }.exceptionOrNull())
    }
}
