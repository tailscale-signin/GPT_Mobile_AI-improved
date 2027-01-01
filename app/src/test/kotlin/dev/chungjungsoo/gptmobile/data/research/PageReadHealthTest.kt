package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageReadHealthTest {
    @Test fun resetGenerationForgetsLatencyAndLateReadersButPreservesTheCircuit() {
        val health = PageReadHealth { 0L }
        val beforeReset = requireNotNull(health.acquire("quick", generation = 1))
        repeat(2) { health.success(beforeReset, 200, generation = 1) }
        assertEquals(3_000L, health.deadline("quick", 20_000, generation = 1))
        health.timeout("blocked")
        health.timeout("blocked")
        assertEquals(20_000L, health.deadline("quick", 20_000, generation = 2))
        repeat(2) { health.success(beforeReset, 200, generation = 2) }
        assertEquals(20_000L, health.deadline("quick", 20_000, generation = 2))
        val current = requireNotNull(health.acquire("quick", generation = 2))
        repeat(2) { health.success(current, 600, generation = 2) }
        health.success(beforeReset, 200, generation = 2)
        assertEquals(3_000L, health.deadline("quick", 20_000, generation = 2))
        assertFalse(health.available("blocked"))
        assertEquals(null, health.acquire("blocked", generation = 2))
    }

    @Test fun durablePredictionStaysInsideEffortCeilingAndCannotOverrideAFreshTimeout() {
        val health = PageReadHealth()
        assertEquals(3_000L, health.deadline("host", 20_000, 400))
        assertEquals(2_000L, health.deadline("host", 2_000, 400))
        assertEquals(20_000L, health.deadline("host", 20_000, Long.MAX_VALUE))
        health.timeout("host")
        assertEquals(20_000L, health.deadline("host", 20_000, 400))
    }

    @Test fun halfOpenAllowsOneProbeAndIgnoresLateResultsFromEarlierReaders() {
        var time = -1000L
        val health = PageReadHealth { time }
        val early = requireNotNull(health.acquire("example"))
        val late = requireNotNull(health.acquire("example"))
        health.timeout(early)
        health.timeout(late)
        // Two failures from the closed circuit open it.
        time = 19_000
        val probe = requireNotNull(health.acquire("EXAMPLE"))
        assertFalse(health.available("example"))
        assertEquals(null, health.acquire("example"))
        health.success(late, 100)
        assertFalse(health.available("example"))
        health.timeout(probe)
        health.release(probe)
        assertFalse(health.available("example"))
        time = 59_000
        val recovery = requireNotNull(health.acquire("example"))
        health.success(recovery, 100)
        health.release(recovery)
        assertTrue(health.available("example"))
    }

    @Test fun timeoutsOpenOnlyTheAffectedHostAndRecoverAfterCooldown() {
        var time = 0L
        val health = PageReadHealth { time }
        health.timeout("slow.example")
        assertTrue(health.available("slow.example"))
        health.timeout("SLOW.example")
        assertFalse(health.available("slow.example"))
        assertTrue(health.available("other.example"))
        time = 20_000
        assertTrue(health.available("slow.example"))
        health.success("slow.example", 500)
        assertTrue(health.available("slow.example"))
    }

    @Test fun repeatedTimeoutsBackOffWithoutExtendingAnOpenCircuit() {
        var time = 0L
        val health = PageReadHealth { time }
        health.timeout("example")
        health.timeout("example")
        time = 10_000
        health.timeout("example")
        time = 20_000
        assertTrue(health.available("example"))
        health.timeout("example")
        time = 59_999
        assertFalse(health.available("example"))
        time = 60_000
        assertTrue(health.available("example"))
        health.success("example", 50)
        health.timeout("example")
        assertTrue(health.available("example"))
    }

    @Test fun timeoutResetsTheFastEstimateAndLetsTheRecoveryProbeUseItsOriginalWindow() {
        var time = 0L
        val health = PageReadHealth { time }
        repeat(2) { health.success("host", 350) }
        assertEquals(3_000L, health.deadline("host", 15_000))
        health.timeout("host")
        assertEquals(15_000L, health.deadline("host", 15_000))
        health.timeout("host")
        assertFalse(health.available("host"))
        time += 20_000
        val probe = requireNotNull(health.acquire("host"))
        assertEquals(15_000L, health.deadline("host", 15_000))
        health.success(probe, 4_000)
        health.release(probe)
        assertEquals(15_000L, health.deadline("host", 15_000))
        health.success("host", 4_000)
        assertEquals(13_000L, health.deadline("host", 15_000))
        assertEquals(3_000L, health.deadline("host", 3_000))
    }

    @Test fun deadlinesStayWithinTheSelectedEffortAndAdaptAfterObservations() {
        val health = PageReadHealth()
        val ceiling = PageReadHealth.ceiling(IntelligenceEffort.PRO)
        assertEquals(20_000L, health.deadline("a", ceiling))
        health.success("a", 500)
        health.success("a", 500)
        assertEquals(3_000L, health.deadline("a", ceiling))
        assertEquals(1_000L, health.deadline("a", 1_000))
        assertEquals(3_000L, PageReadHealth.ceiling(IntelligenceEffort.INSTANT))
    }
}
