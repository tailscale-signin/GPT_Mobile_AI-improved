package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate
import java.net.UnknownHostException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProviderContinuationConnectivityTest {
    @Test fun availableButUnvalidatedNetworkWaitsForValidationOrTheSameService() = runTest {
        val gate = ProviderContinuationConnectivity { testScheduler.currentTime }
        gate.networkChanged("wifi-1", "UNVALIDATED")
        val recovery = async { gate.awaitUsable("provider.example", 3000) }
        runCurrent()
        gate.responseReceived("different.example")
        runCurrent()
        assertFalse(recovery.isCompleted)
        gate.responseReceived("provider.example")
        runCurrent()
        assertTrue(recovery.await())
    }

    @Test fun changingNetworksInvalidatesOldServiceSuccessAndOfflineWaitIsBounded() = runTest {
        val gate = ProviderContinuationConnectivity { testScheduler.currentTime }
        gate.networkChanged("wifi-1", "UNVALIDATED")
        gate.responseReceived("provider.example")
        assertTrue(gate.awaitUsable("provider.example", 0))
        gate.networkChanged("wifi-2", "UNVALIDATED")
        assertFalse(gate.awaitUsable("provider.example", 0))
        val recovery = async { gate.awaitUsable("provider.example", 3000) }
        runCurrent()
        advanceTimeBy(3000)
        runCurrent()
        assertFalse(recovery.await())
    }

    @Test fun validatedNetworkAllowsOnePolicyControlledContinuationAndStaleResponsesExpire() = runTest {
        val gate = ProviderContinuationConnectivity { testScheduler.currentTime }
        gate.networkChanged("wifi-1", "UNVALIDATED")
        gate.responseReceived("provider.example")
        advanceTimeBy(30_001)
        assertFalse(gate.awaitUsable("provider.example", 0))
        gate.networkChanged("wifi-1", "VALIDATED")
        assertTrue(gate.awaitUsable("provider.example", 0))
        gate.networkChanged("none", "DISCONNECTED")
        gate.responseReceived("provider.example")
        assertFalse(gate.awaitUsable("provider.example", 0))
    }

    @Test fun validatedNetworkDoesNotSpendTheOnlyContinuationInsideTheHostDnsCooldown() = runTest {
        val gate = ResearchConnectivityGate { testScheduler.currentTime }
        val network = ProviderContinuationConnectivity { testScheduler.currentTime }
        val host = "provider.example"
        network.networkChanged("wifi", "VALIDATED")
        network.responseReceived(host)
        gate.failed(host, UnknownHostException())
        val recovery = async { network.awaitUsable(host, 30_000, gate) }
        advanceTimeBy(5_000)
        assertFalse(recovery.isCompleted)
        assertTrue(network.awaitUsable("healthy.example", 0, gate))
        assertFalse(network.awaitUsable(host, 0, gate))
        assertTrue(recovery.await())
        assertEquals(15_000L, testScheduler.currentTime)
        assertEquals(0L, gate.acquire(host))
    }

    @Test fun dnsAndConnectivityShareOneDeadlineAndRecheckOfflineStateBeforeResuming() = runTest {
        val gate = ResearchConnectivityGate { testScheduler.currentTime }
        val network = ProviderContinuationConnectivity { testScheduler.currentTime }
        val host = "provider.example"
        network.networkChanged("wifi", "VALIDATED")
        gate.failed(host, UnknownHostException())
        val recovery = async { network.awaitUsable(host, 20_000, gate) }
        advanceTimeBy(12_000)
        network.networkChanged("none", "DISCONNECTED")
        assertFalse(recovery.await())
        assertEquals(20_000L, testScheduler.currentTime)
    }

    @Test fun recoveryDoesNotClaimTheSharedDnsProbeAndHonoursCancellation() = runTest {
        val gate = ResearchConnectivityGate { testScheduler.currentTime }
        val network = ProviderContinuationConnectivity { testScheduler.currentTime }
        network.networkChanged("wifi", "VALIDATED")
        gate.failed("a.example", UnknownHostException())
        gate.failed("b.example", UnknownHostException())
        val attempt = async { network.awaitUsable("a.example", 30_000, gate) }
        advanceTimeBy(1_000)
        attempt.cancel()
        runCurrent()
        assertTrue(attempt.isCancelled)
        assertTrue(network.awaitUsable("a.example", 30_000, gate))
        val probe = requireNotNull(gate.acquire("a.example"))
        assertTrue(probe > 0L)
        gate.release(probe)
    }
}
