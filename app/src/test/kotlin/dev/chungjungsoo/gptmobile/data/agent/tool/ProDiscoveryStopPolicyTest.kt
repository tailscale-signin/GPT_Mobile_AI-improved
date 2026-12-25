package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProDiscoveryStopPolicyTest {
    @Test
    fun lowGainRequiresCoverageAndNoOutstandingConflict() {
        fun ready(round: Int = 2, gain: Int = 1, coverage: Int = 6, conflicts: Int = 0, corroborated: Boolean = true, publishers: Int = 2) =
            ProDiscoveryStopPolicy.readyForReading(round, gain, coverage, conflicts, corroborated, publishers)
        assertTrue(ready())
        assertFalse(ready(round = 1))
        assertFalse(ready(gain = 2))
        assertFalse(ready(gain = -1))
        assertFalse(ready(coverage = 5))
        assertFalse(ready(conflicts = 1))
        assertFalse(ready(corroborated = false))
        assertFalse(ready(publishers = 1))
    }
}
