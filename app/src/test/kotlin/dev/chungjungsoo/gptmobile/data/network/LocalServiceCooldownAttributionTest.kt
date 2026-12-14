package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.ConnectException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LocalServiceCooldownAttributionTest {
    private val base = "http://100.64.0.2:8090"
    private fun probe(profile: String, path: String, purpose: String) = LocalServiceProbeIdentity(researchHash(base + path), researchHash(profile), "probe-$profile", purpose)

    @Before @After
    fun reset() = LocalServiceHealth.networkChanged()

    @Test fun sharedTcpRefusalKeepsBackgroundSourceAndSelectedRequesterDistinct() {
        val source = probe("background", "/", "health-details")
        val requested = probe("selected", "/v1", "github-final-explanation")
        LocalServiceHealth.recordFailure(base, ConnectException("refused"), source)
        val first = assertThrows(LocalServiceUnavailableException::class.java) { LocalServiceHealth.requireAvailable("$base/v1", requested) }
        val observation = requireNotNull(first.cooldown)
        assertEquals(source, observation.source)
        assertEquals(requested, observation.requested)
        assertEquals("TCP_ORIGIN", observation.scope)
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), observation.json()["shared_origin"])
        assertTrue(LocalServiceCooldownObservation.valid(observation.json()))
        repeat(3) { LocalServiceHealth.recordFailure("$base/v1", first, requested) }
        val next = assertThrows(LocalServiceUnavailableException::class.java) { LocalServiceHealth.requireAvailable("$base/v1", requested) }
        assertEquals("probe-background", next.cooldown?.source?.probeId)
        assertTrue(next.retryAfterMillis <= first.retryAfterMillis)
        assertFalse(observation.json().toString().contains("100.64.0.2"))
    }

    @Test fun authenticationIsPathScopedAndNetworkEpochRejectsLateProbeResults() {
        val old = probe("background", "/", "health-details")
        LocalServiceHealth.recordFailure(base, IllegalStateException("HTTP 401 unauthorized"), old)
        LocalServiceHealth.requireAvailable("$base/v1", probe("selected", "/v1", "primary"))
        val refusal = assertThrows(LocalServiceUnavailableException::class.java) { LocalServiceHealth.requireAvailable(base) }
        assertEquals("ENDPOINT", refusal.cooldown?.scope)
        LocalServiceHealth.networkChanged()
        LocalServiceHealth.recordFailure(base, ConnectException("late failure"), old)
        LocalServiceHealth.requireAvailable(base)
        assertEquals(0L, LocalServiceHealth.retryAfterMillis(base))
    }
}
