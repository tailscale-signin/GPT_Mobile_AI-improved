package dev.chungjungsoo.gptmobile.data.github

import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GatewayGraphReadRecoveryTest {
    @Test fun typedRateWaitRetainsTheReportedDelayAndTemporaryServerFailuresUseBoundedBackoff() {
        val rate = requireNotNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(429, 12_000), 1000))
        assertEquals("WAIT_FOR_REPORTED_RATE_LIMIT", rate.kind)
        assertEquals(12_000L, rate.retryAfterMillis)
        assertEquals(13_000L, rate.retryAtMillis)
        for (status in listOf(408, 500, 502, 503, 504)) {
            val wait = requireNotNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(status), 1000))
            assertEquals("GATEWAY_READ_TRANSPORT", wait.kind)
            assertEquals(6000L, wait.retryAtMillis)
        }
    }

    @Test fun wrappedTransportIsRecoverableButTlsCancellationAndConfigurationAreNot() {
        val transport = GatewayGraphUnavailableException("Transport", listOf(GatewayGraphPrerequisite.TRANSPORT_UNAVAILABLE)).apply { initCause(UnknownHostException()) }
        assertEquals(6000L, requireNotNull(GatewayGraphReadRecovery.from(transport, 1000)).retryAtMillis)
        for (failure in listOf(
            GatewayGraphHttpFailure(401),
            GatewayGraphHttpFailure(403),
            GatewayGraphUnavailableException("Journal", listOf(GatewayGraphPrerequisite.JOURNAL_DISABLED)),
            IOException("Wrapped", SSLHandshakeException("Certificate rejected")),
            IOException("Wrapped", CancellationException())
        )) {
            assertNull(failure.javaClass.simpleName, GatewayGraphReadRecovery.from(failure, 1000))
        }
    }

    @Test fun invalidLongOrOverflowingWaitsNeverBecomeEarlierReplays() {
        for (delay in listOf(-1L, 86_400_001L, Long.MAX_VALUE)) assertNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(429, delay), 1000))
        assertNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(429, 1), Long.MAX_VALUE))
        assertNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(503), -1))
    }
}
