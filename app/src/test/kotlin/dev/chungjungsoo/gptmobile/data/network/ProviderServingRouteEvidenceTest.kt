package dev.chungjungsoo.gptmobile.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderServingRouteEvidenceTest {
    private val endpoint = "https://openrouter.ai/api/v1/chat/completions"

    @Test fun bodyProviderAndResponseIdentityFlowThroughImmutableTimingSnapshots() {
        var now = 0L
        val observer = ProviderResponseObserver(physicalAttemptId = "physical-one") { now }
        observer.headersReceived(200) { if (it == "X-Request-ID") "request-1" else null }
        assertNull(observer.snapshot().servingRoute)
        now = 10
        observer.observeChatRoute(endpoint, "gen-one", "DeepInfra")
        val first = observer.parsed(false)
        val route = requireNotNull(first.servingRoute)
        assertEquals(providerObservationHash("physical-one"), first.physicalAttemptIdHash)
        assertEquals(ProviderServingRouteStatus.OBSERVED, route.status)
        assertEquals("DeepInfra", route.servingProvider)
        assertTrue(requireNotNull(route.responseIdHash).matches(Regex("[a-f0-9]{64}")))
        assertNull(first.firstParsedPayloadMs)
        now = 20
        observer.observeChatRoute(endpoint, "gen-one", null)
        assertEquals(route, observer.parsed(true).servingRoute)
        assertNull(first.firstParsedPayloadMs)
        assertEquals(20L, observer.snapshot().firstParsedPayloadMs)
        assertTrue(observer.snapshot().evidence().toString().contains("openrouter.chat.response.provider.v1"))
    }

    @Test fun httpSuccessConfiguredAliasesAndOtherEndpointsCannotSupplyServingIdentity() {
        for (url in listOf("https://api.openai.com/v1/chat/completions", "https://openrouter.ai.proxy.invalid/api/v1/chat/completions", "https://user@openrouter.ai/api/v1/chat/completions", "http://openrouter.ai/api/v1/chat/completions", "https://openrouter.ai/api/v1/responses")) {
            val observer = ProviderResponseObserver { 0L }
            observer.headersReceived(200) { if (it == "Server") "OpenAI" else null }
            observer.observeChatRoute(url, "gen-one", "OpenAI")
            assertNull(observer.snapshot().servingRoute)
        }
        val absent = ProviderServingRouteCollector()
        absent.observe(endpoint, 200, "gen-one", null)
        assertNull(absent.snapshot())
        absent.observe(endpoint, 500, "gen-one", "OpenAI")
        assertNull(absent.snapshot())
        absent.observe(endpoint, 200, null, "OpenAI")
        assertNotNull(absent.snapshot())
        val noIdentity = ProviderServingRouteCollector()
        noIdentity.observe(endpoint, 200, null, "OpenAI")
        assertEquals(ProviderServingRouteStatus.UNKNOWN, noIdentity.snapshot()?.status)
    }

    @Test fun changedProvidersIdsAndMalformedMetadataNeverRecoverIntoAPassingRoute() {
        for ((id, provider) in listOf("gen-one" to "OtherProvider", "gen-two" to "DeepInfra")) {
            val collector = ProviderServingRouteCollector()
            collector.observe(endpoint, 200, "gen-one", "DeepInfra")
            collector.observe(endpoint, 200, id, provider)
            collector.observe(endpoint, 200, "gen-one", null)
            assertEquals(ProviderServingRouteStatus.CONFLICTING, collector.snapshot()?.status)
        }
        for (name in listOf("provider\nsecret", "x".repeat(129), " provider ")) {
            val collector = ProviderServingRouteCollector()
            collector.observe(endpoint, 200, "gen-one", name)
            collector.observe(endpoint, 200, "gen-one", "DeepInfra")
            assertEquals(ProviderServingRouteStatus.INVALID, collector.snapshot()?.status)
        }
    }
}
