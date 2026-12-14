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
        repeat(2) { assertTrue(runCatching { owner.prepare(selected) }.isFailure) }
        assertEquals(1, probes)
        failed = false
        val values = coroutineScope {
            (1..10).map {
                async(resume(selected)) {
                    owner.prepare(selected).also { kotlinx.coroutines.currentCoroutineContext()[GatewayCapabilityResumeContext]!!.beforeDispatch(it) }
                }
            }.map { it.await() }
        }
        assertEquals(10, values.size)
        assertEquals(2, probes)
        assertTrue(values.all { it.extraHeaders["X-Gateway-Allow-Local-Tools"] == "false" })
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
