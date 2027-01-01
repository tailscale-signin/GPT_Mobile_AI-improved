package dev.chungjungsoo.gptmobile.data.research.academic

import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchConnectivityGateTest {
    @Test fun singleFailedHostCoolsWithoutBlockingHealthyOrNewPublishers() {
        var time = 1_000L
        val gate = ResearchConnectivityGate { time }
        gate.success("healthy.example")
        gate.failed("broken.example", UnknownHostException())
        assertFalse(gate.available("broken.example"))
        assertEquals(null, gate.acquire("broken.example"))
        assertTrue(gate.available("healthy.example"))
        assertTrue(gate.available("new.example"))
        time += 5_000
        gate.failed("broken.example", UnknownHostException())
        assertEquals(10_000L, gate.recoveryDelayMillis("broken.example"))
        time += 10_000
        assertTrue(gate.available("broken.example"))
    }

    /** Two filtered domains beside a working one used to hide every publisher that was not contacted yet. */
    @Test fun aFreshAnswerForOneHostKeepsOtherFailuresToThemselves() {
        var time = 1_000L
        val gate = ResearchConnectivityGate { time }
        gate.resolved("apnews.example")
        time += 500
        gate.failed("filtered-a.example", UnknownHostException())
        gate.failed("filtered-b.example", UnknownHostException())
        assertFalse(gate.available("filtered-a.example"))
        assertFalse(gate.available("filtered-b.example"))
        assertTrue(gate.available("never-tried.example"))
        assertEquals(0L, gate.acquire("never-tried.example"))
        time += 15_000
        assertTrue(gate.available("filtered-a.example"))
    }

    @Test fun aLateAnswerReopensTheOthersAndAnOldOneProvesNothing() {
        var time = 0L
        val gate = ResearchConnectivityGate { time }
        gate.failed("a.example", UnknownHostException())
        gate.failed("b.example", UnknownHostException())
        assertFalse(gate.available("new.example"))
        gate.resolved("c.example")
        assertTrue(gate.available("new.example"))
        assertFalse(gate.available("a.example"))
        // The network goes away for good: the last answer is too old to vouch for the resolver.
        time = 20_000
        gate.failed("d.example", UnknownHostException())
        gate.failed("e.example", UnknownHostException())
        assertFalse(gate.available("new.example"))
    }

    @Test fun losingTheHostThatJustAnsweredCountsAsAnOutage() {
        val gate = ResearchConnectivityGate { 0L }
        gate.resolved("a.example")
        gate.failed("a.example", UnknownHostException())
        assertTrue(gate.available("new.example"))
        gate.failed("b.example", UnknownHostException())
        assertFalse(gate.available("new.example"))
    }

    @Test fun successfulProbeReopensNewHostsWithoutRetryingFailedHosts() {
        var time = 0L
        val gate = ResearchConnectivityGate { time }
        gate.failed("a.example", UnknownHostException())
        gate.failed("b.example", UnknownHostException())
        time = 15_000
        val probe = requireNotNull(gate.acquire("c.example"))
        gate.success("c.example")
        gate.release(probe)
        assertTrue(gate.available("new.example"))
        assertFalse(gate.available("a.example"))
        assertEquals(null, gate.acquire("b.example"))
        assertEquals(15_000L, gate.recoveryDelayMillis("a.example"))
        time += 15_000
        assertTrue(gate.available("a.example"))
    }

    @Test fun unrelatedInflightFailureDoesNotExtendProbeBackoff() {
        var time = 0L
        val gate = ResearchConnectivityGate { time }
        gate.failed("a", UnknownHostException())
        gate.failed("b", UnknownHostException())
        time = 15_000
        val probe = requireNotNull(gate.acquire("probe"))
        gate.failed("old", UnknownHostException())
        gate.release(probe)
        assertTrue(gate.available("new"))
        assertEquals(0L, gate.recoveryDelayMillis("new"))
    }

    @Test fun abandonedDiscoveryProbeReportsBoundedDelayAndCannotReleaseItsReplacement() {
        var time = 0L
        val gate = ResearchConnectivityGate { time }
        gate.failed("a", UnknownHostException())
        gate.failed("b", UnknownHostException())
        time = 15_000
        val old = requireNotNull(gate.acquire("a"))
        org.junit.Assert.assertEquals(120_000L, gate.recoveryDelayMillis("a"))
        time += 120_000
        val replacement = requireNotNull(gate.acquire("a"))
        gate.release(old)
        org.junit.Assert.assertNull(gate.acquire("a"))
        gate.release(replacement)
        org.junit.Assert.assertNotNull(gate.acquire("a"))
    }

    @Test fun publicDnsOutageDoesNotSuppressLiteralLocalOrTailscaleEndpoints() {
        val gate = ResearchConnectivityGate { 0L }
        gate.failed("first.example", java.net.UnknownHostException())
        gate.failed("second.example", java.net.UnknownHostException())
        for (host in listOf("192.168.1.20", "100.80.0.2", "127.0.0.1", "localhost", "[::1]", "fd7a:115c:a1e0::1")) {
            assertTrue(gate.available(host))
            assertEquals(0L, gate.acquire(host))
        }
        assertFalse(gate.available("third.example"))
        assertEquals(null, gate.acquire("third.example"))
    }

    @Test fun inFlightFailuresDoNotExtendAnOpenRecoveryWindow() {
        var time = 0L
        val gate = ResearchConnectivityGate { time }
        gate.failed("a", UnknownHostException())
        gate.failed("b", UnknownHostException())
        time = 10_000
        repeat(10) { gate.failed("other-$it", UnknownHostException()) }
        assertEquals(5_000L, gate.recoveryDelayMillis())
        time = 15_000
        assertTrue(gate.available())
    }

    @Test fun distinctDnsFailuresOpenOneRecoveryWindow() {
        var now = 0L
        val gate = ResearchConnectivityGate { now }
        gate.failed("a", UnknownHostException())
        assertTrue(gate.available())
        gate.failed("a", UnknownHostException())
        assertTrue(gate.available())
        gate.failed("b", IllegalStateException("wrapped", UnknownHostException()))
        assertFalse(gate.available())
        now = 15_000
        assertTrue(gate.available())
    }

    @Test fun siteErrorsDoNotBlockOtherProvidersAndSuccessClearsOutage() {
        val gate = ResearchConnectivityGate { 0 }
        gate.failed("a", IllegalStateException("403"))
        gate.failed("b", IllegalStateException("timeout"))
        assertTrue(gate.available())
        gate.failed("a", UnknownHostException())
        gate.failed("b", UnknownHostException())
        assertFalse(gate.available())
        gate.success()
        assertTrue(gate.available())
    }

    @Test fun healthyHostBypassesCorrelatedDnsLossWithoutClearingOtherFailedHosts() {
        var time = 1000L
        val gate = ResearchConnectivityGate { time }
        gate.success("healthy.example")
        gate.failed("failed-a.example", UnknownHostException())
        gate.failed("failed-b.example", UnknownHostException())
        assertTrue(gate.available("healthy.example"))
        assertFalse(gate.available("new.example"))
        org.junit.Assert.assertEquals(0L, gate.acquire("healthy.example"))
        gate.success("healthy.example")
        assertFalse(gate.available("failed-a.example"))
        time += 15000
        val probe = requireNotNull(gate.acquire("new.example"))
        assertTrue(probe > 0)
        org.junit.Assert.assertNull(gate.acquire("failed-a.example"))
        assertTrue(gate.available("healthy.example"))
        gate.success("new.example")
        gate.release(probe)
        assertFalse(gate.available("failed-a.example"))
        assertTrue(gate.available("new.example"))
        gate.reset()
        assertTrue(gate.available("failed-a.example"))
    }

    @Test fun abandonedProbeCannotStrandRecoveryAndFailureBackoffIsBounded() {
        var time = 0L
        val gate = ResearchConnectivityGate { time }
        gate.failed("a", UnknownHostException())
        gate.failed("b", UnknownHostException())
        time = 15000
        val probe = requireNotNull(gate.acquire("a"))
        gate.release(probe)
        org.junit.Assert.assertNotNull(gate.acquire("a"))
        time += 120001
        org.junit.Assert.assertNotNull(gate.acquire("a"))
        repeat(20) { gate.failed("b", UnknownHostException()) }
        assertFalse(gate.available("unknown"))
        time += 120001
        assertTrue(gate.available("unknown"))
    }
}
