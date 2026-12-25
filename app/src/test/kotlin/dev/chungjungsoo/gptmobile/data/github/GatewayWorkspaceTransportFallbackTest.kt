package dev.chungjungsoo.gptmobile.data.github

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayWorkspaceTransportFallbackTest {
    private val owner = WorkspaceObservationFixture.owner()
    private val board = WorkspaceObservationFixture.board(owner)
    private val history = requireNotNull(GatewayWorkspaceObservation.restore(owner, GatewayWorkspaceObservation.capture(owner, board, 1234), board.headSha, board.revision))

    @Test fun transportLossCanReadOneHistoricalObservationWithoutAnyDispatch() = runBlocking {
        for (failure in listOf(ConnectException("offline"), SocketTimeoutException("timeout"), IOException("connection closed"), GatewayAdmissionException(GatewayAdmissionReason.TRANSPORT_INTERRUPTED, null, null, GatewayAdmissionSurface.IDENTITY))) {
            var liveReads = 0
            var savedReads = 0
            val restored = GatewayWorkspaceTransportFallback.read({
                liveReads++
                throw failure
            }, {
                savedReads++
                history
            })
            assertEquals(history, restored)
            assertEquals(1, liveReads)
            assertEquals(1, savedReads)
            assertTrue(restored.availableActions.isEmpty())
        }
    }

    @Test fun httpIdentityPrivacyTlsAndCancellationFailuresNeverFallBack() = runBlocking {
        val failures = listOf(
            GatewayEngineeringRequestRejected(403, "rejected"),
            GatewayAdmissionException(GatewayAdmissionReason.IDENTITY_MISMATCH, null, null, GatewayAdmissionSurface.IDENTITY),
            GatewayAdmissionException(GatewayAdmissionReason.TRANSPORT_INTERRUPTED, 503, null, GatewayAdmissionSurface.IDENTITY),
            GatewayAdmissionException(GatewayAdmissionReason.MISSING_SCOPE, 403, null, GatewayAdmissionSurface.IDENTITY),
            SecurityException("private", IOException("connection")), SSLException("certificate"), CertificateException("certificate"),
            CancellationException("cancelled"), IllegalStateException("Gateway identity changed")
        )
        for (failure in failures) {
            var savedReads = 0
            assertFalse(GatewayWorkspaceTransportFallback.allowed(failure))
            val result = runCatching {
                GatewayWorkspaceTransportFallback.read({ throw failure }, {
                    savedReads++
                    history
                })
            }
            assertEquals(failure, result.exceptionOrNull())
            assertEquals(0, savedReads)
        }
    }

    @Test fun successfulLiveReadDoesNotHydrateHistoryAndMissingHistoryPreservesOutage() = runBlocking {
        var savedReads = 0
        assertEquals(
            board,
            GatewayWorkspaceTransportFallback.read({ board }, {
                savedReads++
                history
            })
        )
        assertEquals(0, savedReads)
        val outage = ConnectException("offline")
        assertEquals(outage, runCatching { GatewayWorkspaceTransportFallback.read({ throw outage }, { null }) }.exceptionOrNull())
    }

    @Test fun liveAndSavedRoutesCannotExchangeAuthority() = runBlocking {
        assertTrue(runCatching { GatewayWorkspaceTransportFallback.read({ history }, { history }) }.isFailure)
        assertTrue(runCatching { GatewayWorkspaceTransportFallback.read({ throw IOException("offline") }, { board }) }.isFailure)
        assertTrue(runCatching { GatewayWorkspaceTransportFallback.read({ throw IOException("offline") }, { history.copy(availableActions = listOf("worker_wave")) }) }.isFailure)
    }

    @Test fun observationReportedTransportFailureDowngradesExistingPositiveView() = runBlocking {
        var savedReads = 0
        val result = requireNotNull(
            GatewayWorkspaceTransportFallback.afterObservation(IOException("reported by poller"), board) {
                savedReads++
                history
            }
        )
        assertEquals(1, savedReads)
        assertEquals(history, result)
        assertTrue(result.availableActions.isEmpty())
        assertTrue(result.requirements.none { it.workspaceText("state") == "PASSED" })
        assertFalse(result.environment.workspaceFlag("qualified"))
        assertFalse(result.toString().contains("live-only-receipt"))
        assertEquals("HISTORICAL", result.state)
    }

    @Test fun passiveNetworkDeferralDowngradesWithoutInventingARequestOrOverridingRejection() = runBlocking {
        var savedReads = 0
        val result = GatewayWorkspaceTransportFallback.afterObservation(null, board, transportUnavailable = true) {
            savedReads++
            history
        }
        assertEquals(history, result)
        assertEquals(1, savedReads)
        val rejected = GatewayAdmissionException(GatewayAdmissionReason.IDENTITY_MISMATCH, null, null, GatewayAdmissionSurface.IDENTITY)
        assertEquals(
            null,
            GatewayWorkspaceTransportFallback.afterObservation(rejected, board, transportUnavailable = true) {
                savedReads++
                history
            }
        )
        assertEquals(1, savedReads)
        assertEquals(null, GatewayWorkspaceTransportFallback.afterObservation(null, board, transportUnavailable = true) { board })
    }

    @Test fun observationReportedIdentityFailureClearsViewAndMissingHistoryNeverKeepsLiveBoard() = runBlocking {
        var savedReads = 0
        val identity = GatewayAdmissionException(GatewayAdmissionReason.IDENTITY_MISMATCH, null, null, GatewayAdmissionSurface.IDENTITY)
        assertEquals(
            null,
            GatewayWorkspaceTransportFallback.afterObservation(identity, board) {
                savedReads++
                history
            }
        )
        assertEquals(0, savedReads)
        assertEquals(null, GatewayWorkspaceTransportFallback.afterObservation(IOException("offline"), board) { null })
        assertEquals(null, GatewayWorkspaceTransportFallback.afterObservation(IOException("offline"), board) { board })
        assertEquals(null, GatewayWorkspaceTransportFallback.afterObservation(IOException("offline"), board) { throw IOException("vault read failed") })
        assertEquals(
            board,
            GatewayWorkspaceTransportFallback.afterObservation(null, board) {
                savedReads++
                history
            }
        )
        assertEquals(0, savedReads)
    }
}
