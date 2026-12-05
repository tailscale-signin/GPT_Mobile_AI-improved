package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceMemoryPressureTest {
    @Test fun onePressureEpisodeReleasesEveryRegisteredOwnerOnceAndIsolatesFailures() {
        val releases = AtomicInteger()
        val owner = IntelligenceMemoryOwner {
            releases.incrementAndGet()
            17L
        }
        val unavailable = IntelligenceMemoryOwner { throw IllegalStateException("unavailable optional cache") }
        IntelligenceMemoryPressure.register(owner)
        IntelligenceMemoryPressure.register(owner)
        IntelligenceMemoryPressure.register(unavailable)
        val released = IntelligenceMemoryPressure.releaseOptional("test_local_pressure", force = true)
        assertEquals(1, releases.get())
        assertTrue(released.owners >= 2)
        assertTrue(released.estimatedBytes >= 17L)
        IntelligenceMemoryPressure.releaseOptional("test_concurrent_export")
        assertEquals(1, releases.get())
        // Strong locals keep the weakly registered owners alive for this assertion.
        assertEquals(17L, owner.releaseOptionalMemory())
        assertEquals(2, releases.get())
    }
}
