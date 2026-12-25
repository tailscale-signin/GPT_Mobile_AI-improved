package dev.chungjungsoo.gptmobile.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRouteHealthTest {
    private var now = 0L
    private val routes = ProviderRouteHealth({ now }, 2)
    private fun result(first: Long? = 800, duration: Long = 1000, hit: Boolean? = null) = ProviderRouteHealth.Result(duration, first, 500, 100, hit)

    @Test fun threeTransientFailuresOpenOnlyAutomaticRetriesAndTheNextSuccessRecovers() {
        for (failure in 1..3) {
            val profile = routes.transientFailure("a")
            assertEquals(if (failure < 3) 2 else 1, profile.attempts(3))
            assertEquals(1, profile.attempts(1))
            assertEquals(750L, profile.initialDelay(250, 1000))
            assertNull(routes.current("b"))
        }
        now += 14_000L
        assertTrue(routes.transientFailure("a").retryCircuitOpen)
        now += 1000L
        assertFalse(requireNotNull(routes.current("a")).retryCircuitOpen)
        assertTrue(routes.transientFailure("a").retryCircuitOpen)
        now += 29_000L
        assertTrue(requireNotNull(routes.current("a")).retryCircuitOpen)
        val reset = requireNotNull(routes.success("a", result()))
        assertFalse(reset.retryCircuitOpen)
        assertEquals(3, reset.attempts(3))
    }

    @Test fun incompleteAndContradictoryTimingDoesNotTrainTheSelectedRoute() {
        assertNull(routes.success("a", result(first = null)))
        assertNull(routes.success("a", result(first = 2000)))
        assertNull(routes.success("a", result(duration = -1)))
        assertNull(routes.current("a"))
        repeat(2) { assertNull(routes.success("a", result())?.medianFirstTextMillis) }
        val profile = requireNotNull(routes.success("a", result(hit = true)))
        assertEquals(800L, profile.medianFirstTextMillis)
        assertEquals(ProviderRouteHealth.Bottleneck.HTTP_HEADERS, profile.longestPhase)
        assertEquals(1, profile.cacheObservations)
        assertEquals(1, profile.cacheHits)
        assertNull(profile.charactersPerSecond)
    }

    @Test fun performanceHistoryHasBoundedSamplesRoutesAndFreshness() {
        repeat(40) { routes.success("a", result(first = 4000, duration = 10_000)) }
        val profile = requireNotNull(routes.current("a"))
        assertEquals(16, profile.samples)
        assertEquals(16L, profile.charactersPerSecond)
        assertEquals(10_000L, profile.p90Millis)
        assertEquals(ProviderRouteHealth.Bottleneck.STREAM, profile.longestPhase)
        assertEquals(800L, profile.initialDelay(250, 800))
        routes.transientFailure("b")
        routes.transientFailure("c")
        assertNull(routes.current("a"))
        now = 600_001
        assertNull(routes.current("b"))
        now = -1
        assertNull(routes.current("c"))
    }
}
