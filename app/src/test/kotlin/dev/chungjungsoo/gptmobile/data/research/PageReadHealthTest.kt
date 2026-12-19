package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageReadHealthTest {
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
