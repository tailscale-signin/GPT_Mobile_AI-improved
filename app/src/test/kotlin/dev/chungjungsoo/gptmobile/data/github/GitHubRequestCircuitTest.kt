package dev.chungjungsoo.gptmobile.data.github

import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRequestCircuitTest {
    @Test fun cooldownWithNegativeClockOriginCannotSilentlyAdmitWritesAtZeroDeadline() {
        var time = -100L
        val circuit = GitHubRequestCircuit(1, 100, now = { time })
        circuit.failed(circuit.admit(), IOException("connection failure"))
        assertEquals(100L, circuit.retryAfterMillis())
        assertTrue(runCatching { circuit.admit(readOnly = false) }.exceptionOrNull() is GitHubRequestCircuit.Open)
        time = -1L
        assertEquals(1L, circuit.retryAfterMillis())
        assertTrue(runCatching { circuit.admit() }.exceptionOrNull() is GitHubRequestCircuit.Open)
        time = 0L
        assertEquals(0L, circuit.retryAfterMillis())
        assertTrue(runCatching { circuit.admit(readOnly = false) }.exceptionOrNull() is GitHubRequestCircuit.Open)
        val probe = circuit.admit()
        assertTrue(probe.probe)
        circuit.succeeded(probe)
        assertFalse(circuit.admit(readOnly = false).probe)
    }

    @Test fun cooldownAtZeroOriginAndNearMaximumClockReadingRemainsBounded() {
        for (origin in listOf(0L, Long.MAX_VALUE - 50)) {
            var time = origin
            val circuit = GitHubRequestCircuit(1, 100, now = { time })
            circuit.failed(circuit.admit(), IOException("connection failure"))
            assertEquals(100L, circuit.retryAfterMillis())
            time += 25
            assertEquals(75L, circuit.retryAfterMillis())
            assertTrue(runCatching { circuit.admit() }.exceptionOrNull() is GitHubRequestCircuit.Open)
        }
    }

    @Test fun writesCannotOwnAHalfOpenProbeAndLateCallbacksCannotHealItsReplacement() {
        var time = 10L
        val circuit = GitHubRequestCircuit(1, 100, now = { time })
        circuit.failed(circuit.admit(), IOException("dns"))
        time += 100
        assertTrue(runCatching { circuit.admit(readOnly = false) }.exceptionOrNull() is GitHubRequestCircuit.Open)
        val old = circuit.admit()
        circuit.failed(old, CancellationException())
        val current = circuit.admit()
        circuit.succeeded(old)
        assertTrue(runCatching { circuit.admit() }.exceptionOrNull() is GitHubRequestCircuit.Open)
        circuit.succeeded(current)
        assertFalse(circuit.admit(readOnly = false).probe)
    }

    @Test fun policyDenialDoesNotTripHealOrExtendARealTransportCircuit() {
        var time = 0L
        val circuit = GitHubRequestCircuit(1, 100, now = { time })
        val denied = IOException("wrapper", dev.chungjungsoo.gptmobile.data.network.PrivateMetadataDenied())
        repeat(4) { circuit.failed(circuit.admit(), denied) }
        assertEquals(0L, circuit.retryAfterMillis())
        circuit.failed(circuit.admit(), IOException("real connection failure"))
        time = 100
        val recovery = circuit.admit()
        assertTrue(recovery.probe)
        circuit.failed(recovery, denied)
        assertTrue(circuit.admit().probe)
        assertEquals(0L, circuit.retryAfterMillis())
    }

    @Test fun transientFailuresOpenTheCircuitAndOneProbeRecoversIt() {
        var time = 1000L
        val circuit = GitHubRequestCircuit(threshold = 2, cooldownMillis = 5000, now = { time })
        repeat(2) { circuit.failed(circuit.admit(), IOException("upstream unavailable")) }
        val blocked = runCatching { circuit.admit() }.exceptionOrNull()
        assertTrue(blocked is GitHubRequestCircuit.Open)
        assertEquals(5000L, (blocked as GitHubRequestCircuit.Open).retryAfterMs)
        time += 5000
        val probe = circuit.admit()
        assertTrue(probe.probe)
        assertTrue(runCatching { circuit.admit() }.exceptionOrNull() is GitHubRequestCircuit.Open)
        circuit.succeeded(probe)
        assertFalse(circuit.admit().probe)
        assertTrue(circuit.metrics().toString().contains("CLOSED"))
    }

    @Test fun staleConcurrentSuccessCannotReopenAnAlreadyTrippedCircuit() {
        val circuit = GitHubRequestCircuit(threshold = 1)
        val earlier = circuit.admit()
        val failing = circuit.admit()
        circuit.failed(failing, GitHubReadRetry.HttpFailure(503, null))
        circuit.succeeded(earlier)
        assertTrue(runCatching { circuit.admit() }.exceptionOrNull() is GitHubRequestCircuit.Open)
    }

    @Test fun authenticationTlsAndCancellationDoNotCountAsTransientFailures() {
        val circuit = GitHubRequestCircuit(threshold = 1)
        for (failure in listOf(IllegalStateException("HTTP 403"), SSLException("Untrusted certificate"), CancellationException())) {
            circuit.failed(circuit.admit(), failure)
            assertFalse(circuit.admit().probe)
        }
    }

    @Test fun cancelledProbeReleasesItsSlotAndFailedProbeRestartsCooldown() {
        var time = 10L
        val circuit = GitHubRequestCircuit(1, 5000, now = { time })
        circuit.failed(circuit.admit(), IOException())
        time += 5000
        circuit.failed(circuit.admit(), CancellationException())
        val replacement = circuit.admit()
        assertTrue(replacement.probe)
        circuit.failed(replacement, IOException())
        assertEquals(5000L, (runCatching { circuit.admit() }.exceptionOrNull() as GitHubRequestCircuit.Open).retryAfterMs)
    }

    @Test fun observedHttpRejectionBreaksTheTransientFailureStreakButLocalAdmissionDoesNot() {
        val circuit = GitHubRequestCircuit(threshold = 2)
        circuit.failed(circuit.admit(), IOException())
        circuit.failed(circuit.admit(), GitHubRequestRejected(422, "Validation Failed"))
        circuit.failed(circuit.admit(), IOException())
        assertFalse(circuit.admit().probe)
        circuit.failed(circuit.admit(), GitHubRequestRejected(0, "Local admission failed"))
        circuit.failed(circuit.admit(), IOException())
        assertTrue(runCatching { circuit.admit() }.exceptionOrNull() is GitHubRequestCircuit.Open)
    }

    @Test fun recoveryProbeNeedsAnObservedResponseAndTlsOrLocalValidationCannotCloseIt() {
        var time = 10L
        val circuit = GitHubRequestCircuit(1, 5000, now = { time })
        circuit.failed(circuit.admit(), IOException())
        time += 5000
        for (failure in listOf(SSLException("certificate"), IllegalArgumentException("bad input"), GitHubRequestRejected(0, "local admission"))) {
            val probe = circuit.admit()
            assertTrue(probe.probe)
            circuit.failed(probe, failure)
            assertTrue(circuit.metrics().toString().contains("OPEN"))
        }
        circuit.failed(circuit.admit(), GitHubRequestRejected(403, "Permission denied"))
        assertFalse(circuit.admit().probe)
    }

    @Test fun deterministicReadHttpFailureIsAnObservedResponseThatCanRecoverTheCircuit() {
        var time = 0L
        val circuit = GitHubRequestCircuit(1, 100, now = { time })
        circuit.failed(circuit.admit(), IOException("network"))
        time = 100
        val probe = circuit.admit()
        assertTrue(probe.probe)
        circuit.failed(probe, GitHubReadRetry.HttpFailure(404, null))
        assertFalse(circuit.admit().probe)
    }
}
