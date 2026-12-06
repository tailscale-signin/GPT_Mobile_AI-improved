package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderWaitOwnershipTest {
    private val saved = ProviderWait("run", 7, "private-scope", 30_000, "protected checkpoint")

    @Test fun aDurableWaitDoesNotImplyAnActiveScheduler() = runBlocking {
        val observations = observeProviderWaitOwners(listOf(saved)) { flowOf(emptyList()) }.first { it.single().state != ProviderWaitOwnerState.UNKNOWN }
        assertEquals(ProviderWaitOwnerState.NOT_SCHEDULED, observations.single().state)
        assertTrue(observations.single().matches(ProviderWaitDeadline("run", 7, 30_000)))
        assertFalse(observations.single().matches(ProviderWaitDeadline("run", 8, 30_000)))
        assertFalse(observations.single().matches(ProviderWaitDeadline("run", 7, 40_000)))
    }

    @Test fun anActiveReplacementWinsOverHistoricalCancelledWork() = runBlocking {
        val observed = observeProviderWaitOwners(listOf(saved)) { flowOf(listOf("CANCELLED", "SUCCEEDED", "ENQUEUED")) }.first { it.single().state == ProviderWaitOwnerState.ENQUEUED }
        assertEquals("run", observed.single().runId)
        assertEquals(7L, observed.single().fence)
        assertEquals(30_000L, observed.single().retryAt)
    }

    @Test fun independentScopesCannotInheritEachOthersEnqueuedState() = runBlocking {
        val second = saved.copy(runId = "other", scope = "other-scope")
        val result = observeProviderWaitOwners(listOf(saved, second)) { scope -> flowOf(if (scope == saved.scope) listOf("RUNNING") else listOf("FAILED")) }
            .first { rows -> rows.none { it.state == ProviderWaitOwnerState.UNKNOWN } }.associateBy { it.runId }
        assertEquals(ProviderWaitOwnerState.RUNNING, result.getValue("run").state)
        assertEquals(ProviderWaitOwnerState.NOT_SCHEDULED, result.getValue("other").state)
    }

    @Test fun unavailableSchedulerObservationRemainsUnknown() = runBlocking {
        val rows = observeProviderWaitOwners(listOf(saved)) { flow { throw java.io.IOException("scheduler unavailable") } }.first()
        assertEquals(ProviderWaitOwnerState.UNKNOWN, rows.single().state)
        assertEquals(ProviderWaitOwnerState.UNKNOWN, ProviderWaitOwnership.state(listOf("UNRECOGNIZED")))
    }

    @Test fun boundedObservationDoesNotInventOwnershipForUnobservedScopes() = runBlocking {
        val rows = (1..65).map { saved.copy(runId = "run-$it", scope = "scope-$it") }
        val results = observeProviderWaitOwners(rows) { flowOf(listOf("ENQUEUED")) }.first { it.count { row -> row.state == ProviderWaitOwnerState.ENQUEUED } == 64 }
        assertEquals(65, results.size)
        assertEquals(ProviderWaitOwnerState.UNKNOWN, results.last().state)
    }
}
