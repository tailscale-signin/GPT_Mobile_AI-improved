package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilities
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayModelPreparationReceipt
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewaySelectedSendQualificationTest {
    private val profile = PlatformV2(uid = "pc", name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.3:8090/v1", model = "selected")
    private val mode = ReasoningMode.AUTO
    private val sleeping = ReasoningCapabilityObservation(profile.uid, profile.model, mode, ReasoningCapabilityStatus.SUPPORTED, "config", "runtime", 1, "SELECTED_MODEL_NOT_LOADED", false, true)
    private val loaded = sleeping.copy(routeVerified = true, safeReasonCode = null, verifiedContextTokens = 5632)

    @Test fun autoSendSharesOnlyFreshPositiveProofForTheSameBenchmarkRoute() = runTest {
        var now = 100L
        var probes = 0
        val readiness = ReasoningCapabilityRepository({ _, _ ->
            probes++
            ReasoningCapabilityProbe(true, contextTokens = 8192)
        }, { now })
        val config = ProviderRequestConfig(profile.apiUrl, profile.token, profileUid = profile.uid)
        GatewayClientDiagnostics.observeInstance(config, "c".repeat(32))
        val benchmark = readiness.check(profile, mode)
        suspend fun send(target: PlatformV2) = readiness.checkForSelectedSend(target, mode, null, false, {})
        assertEquals(benchmark, send(profile))
        now += 19_999L
        assertEquals(benchmark, send(profile))
        assertEquals(1, probes)
        now++
        send(profile)
        GatewayClientDiagnostics.observeInstance(config, "d".repeat(32))
        send(profile)
        send(profile.copy(model = "other"))
        send(profile.copy(token = "changed"))
        send(profile.copy(apiUrl = "http://192.168.1.4:8090/v1"))
        assertEquals(6, probes)
    }

    @Test fun autoSendRetriesAnUnverifiedProbeWithoutWaitingForCacheExpiry() = runTest {
        var probes = 0
        val readiness = ReasoningCapabilityRepository({ _, _ ->
            if (++probes == 1) ReasoningCapabilityProbe(false, safeReasonCode = "REASONING_CAPABILITY_TIMEOUT") else ReasoningCapabilityProbe(true)
        }, { 100L })
        assertEquals("REASONING_CAPABILITY_TIMEOUT", readiness.check(profile, mode).safeReasonCode)
        assertTrue(readiness.checkForSelectedSend(profile, mode, null, false, {}).routeVerified)
        assertEquals(2, probes)
    }

    @Test fun queuedSendCannotReuseAnObservationFromBeforeAGatewayRestart() = runTest {
        val config = ProviderRequestConfig(profile.apiUrl, profile.token, profileUid = profile.uid)
        GatewayClientDiagnostics.observeInstance(config, "e".repeat(32))
        val release = CompletableDeferred<Unit>()
        var probes = 0
        val readiness = ReasoningCapabilityRepository({ _, _ ->
            if (++probes == 1) release.await()
            ReasoningCapabilityProbe(true, runtimeRevision = "probe-$probes")
        }, { 100L })
        val benchmark = async(start = CoroutineStart.UNDISPATCHED) { readiness.check(profile, mode) }
        val send = async(start = CoroutineStart.UNDISPATCHED) { readiness.checkForSelectedSend(profile, mode, null, false, {}) }
        GatewayClientDiagnostics.observeInstance(config, "f".repeat(32))
        release.complete(Unit)
        assertEquals("probe-1", benchmark.await().runtimeRevision)
        assertEquals("probe-2", send.await().runtimeRevision)
        assertEquals(2, probes)
    }

    @Test fun queuedSleepingModelWakesOnceAndTheNextSendReusesItsExactQualification() = runTest {
        var observed = sleeping
        var loads = 0
        val readiness = mockk<ReasoningCapabilityRepository>()
        coEvery { readiness.check(profile, mode, false) } answers { observed }
        val preparation = GatewayModelPreparationRepository(
            discover = { GatewayCapabilities(features = mapOf("model_preparation_v1" to JsonPrimitive(true))) },
            check = { selected, requested ->
                assertEquals(profile, selected)
                assertEquals(mode, requested)
                observed
            },
            load = { selected, operation ->
                loads++
                observed = loaded
                GatewayModelPreparationReceipt("gptmobile.gateway.model-preparation.v1", operation, selected.model, "WAITING_FOR_MODEL", "DISPATCHED", true, 1, "LOADING")
            },
            now = { 1L },
            pause = {},
            maxPolls = 1
        )
        repeat(2) {
            val result = readiness.checkForSelectedSend(profile, mode, preparation, forceRefresh = false, validateSelection = {})
            assertEquals(loaded, result)
            assertTrue(result.permitsRequest)
        }
        assertEquals(1, loads)
    }

    @Test fun revokedSelectionStopsBeforeLoadingAndAMismatchedObservationCannotWake() = runTest {
        val readiness = mockk<ReasoningCapabilityRepository>()
        val preparation = mockk<GatewayModelPreparationRepository>()
        coEvery { readiness.check(profile, mode, false) } returns sleeping
        assertTrue(runCatching { readiness.checkForSelectedSend(profile, mode, preparation, false, { error("profile changed") }) }.isFailure)
        val other = sleeping.copy(model = "different")
        coEvery { readiness.check(profile, mode, false) } returns other
        assertEquals(other, readiness.checkForSelectedSend(profile, mode, preparation, false, { error("wrong target") }))
        io.mockk.confirmVerified(preparation)
    }
}
