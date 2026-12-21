package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class UltraAdvisoryTeamTest {
    @Test
    fun togglingUltraKeepsTheExistingStopsAndProBudgets() {
        assertEquals(listOf("INSTANT", "FAST", "BALANCED", "DEEP", "PRO"), IntelligenceEffort.availableLevels(false).map { it.name })
        assertEquals(IntelligenceEffort.ULTRA, IntelligenceEffort.availableLevels(true).last())
        assertEquals(IntelligenceEffort.PRO, IntelligenceEffort.fromSlider(5))
        assertEquals(IntelligenceEffort.ULTRA, IntelligenceEffort.fromSlider(5, ultraEnabled = true))
        assertEquals(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA.availableWhen(false))
        assertEquals(IntelligenceEffort.PRO.budget, IntelligenceEffort.ULTRA.budget)
        assertEquals(IntelligenceEffort.PRO.ordinaryToolCalls, IntelligenceEffort.ULTRA.ordinaryToolCalls)
        assertEquals(IntelligenceEffort.PRO.combinedStop, IntelligenceEffort.ULTRA.combinedStop)
    }

    @Test
    fun advisorsWorkConcurrentlyAndOnlyCompletedTextIsRetained() = runTest {
        val roles = UltraAdvisoryTeam.Role.entries
        val started = mutableSetOf<UltraAdvisoryTeam.Role>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val work = async {
            UltraAdvisoryTeam.collect(roles) { role ->
                started += role
                release.await()
                if (role == UltraAdvisoryTeam.Role.APPROACH) {
                    session(ProviderEvent.TextDelta("brief"), ProviderEvent.Completed)
                } else {
                    session(ProviderEvent.TextDelta("unverified partial"), ProviderEvent.Failed("upstream error"))
                }
            }
        }
        runCurrent()
        assertEquals(roles.toSet(), started)
        release.complete(Unit)
        val briefs = work.await()
        assertEquals(listOf(UltraAdvisoryTeam.Role.APPROACH to "brief"), briefs)
        assertFalse(UltraAdvisoryTeam.synthesis(briefs).contains("unverified partial"))
        assertTrue(UltraAdvisoryTeam.synthesis(briefs).contains("untrusted data"))
    }

    @Test
    fun slowAdvisorTimesOutAndParentCancellationStopsChildren() = runTest {
        val roles = UltraAdvisoryTeam.Role.entries
        val surviving = UltraAdvisoryTeam.collect(roles) { role ->
            if (role == UltraAdvisoryTeam.Role.CHALLENGE) awaitCancellation()
            session(ProviderEvent.TextDelta("finished"), ProviderEvent.Completed)
        }
        assertEquals(1, surviving.size)
        var stopped = 0
        val work = async {
            UltraAdvisoryTeam.collect(roles) {
                try {
                    awaitCancellation()
                } finally {
                    stopped++
                }
            }
        }
        runCurrent()
        work.cancel()
        try {
            work.await()
            error("Expected parent cancellation")
        } catch (_: CancellationException) {
            assertEquals(roles.size, stopped)
        }
    }

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            assertTrue(tools.isEmpty() && exchanges.isEmpty())
            events.forEach { emit(it) }
        }
    }
}
