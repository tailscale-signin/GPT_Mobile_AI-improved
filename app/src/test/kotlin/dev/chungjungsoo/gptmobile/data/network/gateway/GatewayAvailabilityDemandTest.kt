package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import java.net.ConnectException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayAvailabilityDemandTest {
    @Test fun acceptedPreparationRefreshesImmediatelyOnceWithoutWaitingForThePollingCadence() = runTest {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val repository = repository { _, _, forced ->
            calls += testScheduler.currentTime to forced
            ready(testScheduler.currentTime)
        }
        backgroundScope.launch { repository.observe(listOf(target())).collect() }
        runCurrent()
        advanceTimeBy(250)
        repeat(5) { repository.requestRefresh(target(), testScheduler.currentTime) }
        runCurrent()
        assertEquals(listOf(0L to false, 250L to true), calls)
        repeat(5) { repository.requestRefresh(target(), testScheduler.currentTime) }
        runCurrent()
        assertEquals(2, calls.size)
    }

    @Test fun preparationRefreshCannotBypassAnUnavailableRoutesRetryBackoff() = runTest {
        val calls = mutableListOf<Long>()
        val repository = repository { _, _, _ ->
            calls += testScheduler.currentTime
            throw ConnectException("offline fixture")
        }
        backgroundScope.launch { repository.observe(listOf(target())).collect() }
        runCurrent()
        advanceTimeBy(100)
        repeat(10) { repository.requestRefresh(target(), testScheduler.currentTime) }
        runCurrent()
        assertEquals(listOf(0L), calls)
        advanceTimeBy(900)
        runCurrent()
        assertEquals("Accepted preparation cannot turn a network failure into rapid polling", 1, calls.size)
    }

    @Test fun queuedRecoveryUsesFreshProbesAndBoundedBackoffWithoutManualRetry() = runTest {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        var available = false
        val repository = repository { _, _, forced ->
            calls += testScheduler.currentTime to forced
            if (!available) throw ConnectException("offline fixture")
            ready(testScheduler.currentTime)
        }
        val observer = backgroundScope.launch { repository.observeQueued(listOf(target())).collect() }
        runCurrent()
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(listOf(0L to false, 5_000L to true, 15_000L to true), calls)
        available = true
        advanceTimeBy(1)
        runCurrent()
        assertEquals(30_000L to true, calls.last())
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(35_000L to false, calls.last())
        observer.cancel()
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(5, calls.size)
    }

    @Test fun savedMessageChecksAgainAfterAccessIsRestoredWithoutAnActiveChat() = runTest {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val repository = repository { _, _, forced ->
            val now = testScheduler.currentTime
            calls += now to forced
            if (now < 60_000L) throw GatewayDashboardAccessDenied()
            ready(now)
        }
        backgroundScope.launch { repository.observeQueued(listOf(target())).collect() }
        runCurrent()
        advanceTimeBy(59_999)
        runCurrent()
        assertEquals(listOf(0L to false), calls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L to false, 60_000L to false), calls)
    }

    @Test fun sleepingModelUsesFreshQueuedRecoveryButMissingModelRetainsNormalBackoff() = runTest {
        for (reason in listOf("SELECTED_MODEL_NOT_LOADED", "SELECTED_MODEL_NOT_AVAILABLE")) {
            val calls = mutableListOf<Pair<Long, Boolean>>()
            val start = testScheduler.currentTime
            val repository = repository { _, _, forced ->
                calls += (testScheduler.currentTime - start) to forced
                val probe = ready(testScheduler.currentTime)
                probe.copy(
                    readiness = requireNotNull(probe.readiness).copy(
                        ready = false,
                        generationReady = false,
                        selectedModelAvailable = false,
                        reasonCode = reason
                    )
                )
            }
            val observer = backgroundScope.launch { repository.observeQueued(listOf(target())).collect() }
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            val expected = if (reason == "SELECTED_MODEL_NOT_LOADED") {
                listOf(0L to false, 5_000L to true, 15_000L to true, 30_000L to true)
            } else {
                listOf(0L to false, 5_000L to false, 15_000L to false)
            }
            assertEquals(reason, expected, calls)
            observer.cancel()
            runCurrent()
        }
    }

    @Test fun definiteNotReadyBlockersRetainNormalBackoffWhileTransientBackendFailuresRecoverQuickly() = runTest {
        for (reason in listOf("SELECTED_MODEL_NOT_AVAILABLE", "BACKEND_CONFIGURATION_INVALID", "BACKEND_METADATA_DENIED", "BACKEND_TLS_FAILED", "BACKEND_ROUTE_UNSUPPORTED", "BACKEND_CONNECT_TIMEOUT")) {
            val calls = mutableListOf<Pair<Long, Boolean>>()
            val start = testScheduler.currentTime
            val repository = repository { _, _, forced ->
                calls += (testScheduler.currentTime - start) to forced
                val probe = ready(testScheduler.currentTime)
                probe.copy(
                    readiness = requireNotNull(probe.readiness).copy(
                        ready = false,
                        generationReady = false,
                        selectedModelAvailable = true,
                        reasonCode = reason
                    )
                )
            }
            val observer = backgroundScope.launch { repository.observeQueued(listOf(target())).collect() }
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            val expected = if (reason == "BACKEND_CONNECT_TIMEOUT") {
                listOf(0L to false, 5_000L to true, 15_000L to true, 30_000L to true)
            } else {
                listOf(0L to false, 5_000L to false, 15_000L to false)
            }
            assertEquals(reason, expected, calls)
            observer.cancel()
            runCurrent()
        }
    }

    private fun target() = GatewayAvailabilityTarget("exact", "gateway", "Gateway", "exact-model", ProviderRequestConfig("https://gateway.example/v1", "fixture", profileUid = "gateway"), false)
    private fun ready(at: Long) = GatewayAvailabilityProbe(GatewayCapabilities(gatewayVersion = "16.0.0", instanceId = "a".repeat(32)), GatewayReadinessObservation("a".repeat(32), true, true, true, false, at))
    private fun TestScope.repository(source: GatewayAvailabilitySource) = GatewayAvailabilityRepository(source, backgroundScope, { testScheduler.currentTime }, { testScheduler.currentTime }, { 0L }, { "unobserved" })
}
