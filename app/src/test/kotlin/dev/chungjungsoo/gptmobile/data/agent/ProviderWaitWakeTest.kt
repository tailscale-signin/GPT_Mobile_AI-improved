package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderWaitWakeTest {
    @Test fun expiredMemoryWaitSettlesInTheBackgroundWithoutOpeningDispatch() = runBlocking {
        var settled = false
        val outcome = providerWaitWake(
            settleExpiredMemory = {
                settled = true
                true
            },
            canStart = { error("an expired wait does not need foreground startup") },
            resume = { error("an expired wait cannot dispatch") }
        )
        assertTrue(settled)
        assertEquals(ProviderWaitWakeResult.COMPLETE, outcome)
    }

    @Test fun unexpiredOrForeignWaitRetainsTheBackgroundDispatchRestriction() = runBlocking {
        var inspected = false
        val outcome = providerWaitWake(
            settleExpiredMemory = {
                inspected = true
                false
            },
            canStart = {
                assertTrue(inspected)
                false
            },
            resume = { error("background startup has no grant") }
        )
        assertEquals(ProviderWaitWakeResult.RETRY, outcome)
    }

    @Test fun eligibleWakeReconcilesFirstAndResumesOnlyOnce() = runBlocking {
        val events = mutableListOf<String>()
        val outcome = providerWaitWake(
            settleExpiredMemory = {
                events += "inspect"
                false
            },
            canStart = {
                events += "eligible"
                true
            },
            resume = { events += "resume" }
        )
        assertEquals(listOf("inspect", "eligible", "resume"), events)
        assertEquals(ProviderWaitWakeResult.COMPLETE, outcome)
    }

    @Test fun interruptedSettlementCannotFallThroughToAProviderResume() = runBlocking {
        var resumed = false
        val interrupted = CancellationException("cancelled")
        val failure = runCatching {
            providerWaitWake(
                settleExpiredMemory = { throw interrupted },
                canStart = { true },
                resume = { resumed = true }
            )
        }.exceptionOrNull()
        assertEquals(interrupted, failure)
        assertFalse(resumed)
    }
}
