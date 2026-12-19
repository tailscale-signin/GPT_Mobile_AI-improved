package dev.chungjungsoo.gptmobile.data.agent

import android.app.Application
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobObservation
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GatewayRecoveryCaptureEpochTest {
    private val owner = "gateway-recovery-capture-test"

    @Before fun reset() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(true)
        IssueReportIncidents.clearRecent()
    }

    @After fun release() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(false)
        IssueReportIncidents.clearRecent()
    }

    @Test fun delayedRecoveryObservationCannotEnterRestartedTrackingOrItsIssueContext() = runBlocking {
        AppLogRecorder.setEnabled(true)
        val events = delayedObservation {
            AppLogRecorder.setEnabled(false)
            AppLogRecorder.setEnabled(true)
        }
        assertTrue(events.isEmpty())
        assertNotNull(IssueReportIncidents.diagnosticSnapshot("GATEWAY"))
    }

    @Test fun privateEntryAndExitInvalidateTheOriginalRecoveryCapture() = runBlocking {
        AppLogRecorder.setEnabled(true)
        val events = delayedObservation {
            AppLogRecorder.setPrivateSession(owner, true)
            AppLogRecorder.setPrivateSession(owner, false)
        }
        assertTrue(events.isEmpty())
    }

    @Test fun sameEpochUntrackedObservationPreservesMinimalIssueContextAndReportSnapshot() = runBlocking {
        val events = delayedObservation {}
        assertEquals(1, events.size)
        assertTrue(events.single().endsWith(" I gateway"))
        assertNotNull(IssueReportIncidents.diagnosticSnapshot("GATEWAY"))
    }

    private suspend fun delayedObservation(transition: () -> Unit): List<String> = withTimeout(5_000) {
        coroutineScope {
            val requested = CompletableDeferred<Unit>()
            val respondNow = CompletableDeferred<Unit>()
            val run = AgentRun(
                "capture-run", 1, 1, 2, "profile", "LLAMA", "model", AgentRunStatus.INTERRUPTED,
                createdAt = System.currentTimeMillis() / 1000,
                gatewayJobId = "saved-job",
                gatewayBaseUrl = "http://127.0.0.1:8090"
            )
            val chats = mockk<ChatRepository>()
            coEvery { chats.getRecoverableGatewayRuns() } returns listOf(run)
            coEvery { chats.conversationPrivacyLocked(1) } returns false
            val settings = mockk<SettingRepository>()
            coEvery { settings.fetchPlatformV2s() } returns listOf(PlatformV2(uid = "profile", name = "Selected", model = "model", apiUrl = "http://127.0.0.1:8090"))
            coEvery { settings.getFeatureSettings() } returns AppFeatureSettings()
            val gateway = mockk<GatewayAPI>()
            coEvery { gateway.observeSavedJobResult("saved-job", any(), any(), any()) } coAnswers {
                val validate = arg<suspend () -> Unit>(3)
                validate()
                requested.complete(Unit)
                respondNow.await()
                validate()
                GatewayJobResult("saved-job", "running")
            }
            every { gateway.jobObservation("saved-job", any()) } returns GatewayJobObservation(progressRevision = 7, heartbeatAgeMillis = 0)
            val coordinator = AgentRunCoordinator(mockk(), chats, gateway, settings, mockk(relaxed = true))
            val recovery = async { coordinator.recoverInterruptedGatewayRuns() }
            requested.await()
            transition()
            IssueReportIncidents.clearRecent()
            respondNow.complete(Unit)
            recovery.await()
            coVerify(exactly = 0) { gateway.cancelJob(any(), any()) }
            IssueReportIncidents.recentEvents()
        }
    }
}
