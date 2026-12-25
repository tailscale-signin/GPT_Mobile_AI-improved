package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.research.researchHash
import io.mockk.coEvery
import io.mockk.mockk
import java.net.SocketTimeoutException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayCapabilityResumeNegotiationTest {
    private fun config(route: String) = ProviderRequestConfig(
        "https://$route.example/v1",
        "credential",
        profileUid = "p",
        profileRevision = "revision",
        selectedModel = "model",
        providerType = "LLAMA",
        extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "false")
    )

    private fun resume(config: ProviderRequestConfig) = GatewayCapabilityResumeContext(
        GatewayCapabilityWaitCheckpoint(
            routeDigest = researchHash(GatewayClientDiagnostics.routeIdentity(config)),
            profileDigest = researchHash(config.profileRevision.orEmpty()),
            modelDigest = researchHash("model"),
            observedNetworkEpoch = LocalServiceHealth.networkEpoch,
            taskDeadlineMillis = System.currentTimeMillis() + 90_000
        )
    )

    @Test fun concurrentWaitingTasksRefreshTheExistingNegotiationOwnerOnce() = runBlocking {
        val selected = config("resumed-negotiation")
        val api = mockk<GatewayAPI>()
        var probes = 0
        var failed = true
        coEvery { api.getCapabilities(any(), any()) } coAnswers {
            probes++
            delay(20)
            if (failed) throw GatewayCapabilityDiscoveryException("unavailable", SocketTimeoutException())
            GatewayCapabilities(gatewayVersion = "18.1.6", acceptedRequestHeaders = listOf("X-Gateway-Allow-Local-Tools"))
        }
        val owner = GatewayControlNegotiation(api, diagnostic = {})
        // One transient failure gets one recheck; later callers share its result.
        repeat(2) { assertTrue(runCatching { owner.prepare(selected) }.isFailure) }
        assertEquals(2, probes)
        failed = false
        val values = coroutineScope {
            (1..10).map {
                async(resume(selected)) {
                    owner.prepare(selected).also { kotlinx.coroutines.currentCoroutineContext()[GatewayCapabilityResumeContext]!!.beforeDispatch(it) }
                }
            }.map { it.await() }
        }
        assertEquals(10, values.size)
        assertEquals(3, probes)
        assertTrue(values.all { it.extraHeaders["X-Gateway-Allow-Local-Tools"] == "false" })
    }

    @Test fun cachedFailureRetainsOriginalProbeButRebindsEachRequestingProfile() = runBlocking {
        val selected = config("cached-profile-attribution")
        val background = selected.copy(profileUid = "background", requestRole = "health-details")
        val origin = dev.chungjungsoo.gptmobile.data.network.LocalServiceProbeIdentity(researchHash("background-route"), researchHash("background"), "probe-background", "health-details")
        val cooldown = dev.chungjungsoo.gptmobile.data.network.LocalServiceCooldownObservation(origin, "TCP_ORIGIN", LocalServiceHealth.networkEpoch, 50, 400)
        val cached = GatewayCapabilityDiscoveryException("unavailable", dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException(dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECT_TIMEOUT, "private", 400, cooldown = cooldown), requestedIdentity = dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity.capture(background))
        val api = mockk<GatewayAPI>()
        var probes = 0
        coEvery { api.getCapabilities(any(), any()) } answers {
            probes++
            throw cached
        }
        val owner = GatewayControlNegotiation(api, diagnostic = {})
        for (request in listOf(selected, selected.copy(profileUid = "second", requestRole = "github-final-explanation"))) {
            val failed = runCatching { owner.prepare(request) }.exceptionOrNull() as GatewayCapabilityDiscoveryException
            val details = GatewayCapabilityFailureEvidence.failureDetails(failed, false)
            val proof = details[GatewayCapabilityFailureEvidence.COOLDOWN] as kotlinx.serialization.json.JsonObject
            assertEquals(kotlinx.serialization.json.JsonPrimitive(researchHash("background")), proof["source_profile_digest"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(researchHash(request.profileUid.orEmpty())), proof["requested_profile_digest"])
            assertTrue(GatewayCapabilityFailureEvidence.retained(failed.code, details).isNotEmpty())
        }
        assertEquals(1, probes)
    }

    @Test fun waitingGatewayCannotBecomeADirectRouteWhenFreshCapabilitiesAreAbsent() = runBlocking {
        val selected = config("resumed-unsupported")
        val api = mockk<GatewayAPI>()
        coEvery { api.getCapabilities(any(), any()) } returns null
        withContext(resume(selected)) {
            val failure = runCatching { GatewayControlNegotiation(api, diagnostic = {}).prepare(selected) }.exceptionOrNull()
            assertTrue(failure is GatewayCapabilityDiscoveryException)
        }
    }

    @Test fun networkChangedDuringSuccessfulMetadataReadCannotAuthorizeInference() = runBlocking {
        val selected = config("resumed-network-fence")
        val api = mockk<GatewayAPI>()
        coEvery { api.getCapabilities(any(), any()) } coAnswers {
            LocalServiceHealth.networkChanged()
            GatewayCapabilities(gatewayVersion = "18.1.6", acceptedRequestHeaders = listOf("X-Gateway-Allow-Local-Tools"))
        }
        withContext(resume(selected)) {
            assertTrue(runCatching { GatewayControlNegotiation(api, diagnostic = {}).prepare(selected) }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { kotlinx.coroutines.currentCoroutineContext()[GatewayCapabilityResumeContext]!!.beforeDispatch(selected) }.isFailure)
        }
    }
}
