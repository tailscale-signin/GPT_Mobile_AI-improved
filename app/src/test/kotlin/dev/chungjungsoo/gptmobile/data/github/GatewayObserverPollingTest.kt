package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayObserverPollingTest {
    @Test fun aLargeQueueCannotHideOtherRegisteredInstances() {
        val first = (0..99).map { "a-${it.toString().padStart(3, '0')}" }
        val ids = first + listOf("b-one", "c-one")
        val instances = first.associateWith { "instance-a/account-a" } + mapOf("b-one" to "instance-b/account-b", "c-one" to "instance-c/account-c")
        val selected = GatewayObserverPolling.select(ids, emptyMap(), 4, instances)
        assertEquals(listOf("a-000", "b-one", "c-one", "a-001"), selected)
    }

    @Test fun recentInstanceActivityDoesNotHideAnUnobservedInstanceBehindNewJobs() {
        val ids = listOf("a-old", "a-new", "b-retained")
        val instances = mapOf("a-old" to "a", "a-new" to "a", "b-retained" to "b")
        val selected = GatewayObserverPolling.select(ids, mapOf("a-old" to 20L, "b-retained" to 10L), 1, instances)
        assertEquals(listOf("b-retained"), selected)
    }

    @Test fun repeatedSlicesRotateAcrossInstancesAndRetainPerJobFairness() {
        val ids = listOf("a-1", "a-2", "b-1", "b-2", "c-1")
        val instances = ids.associateWith { it.substringBefore('-') }
        val attempts = mutableMapOf<String, Long>()
        val observed = mutableListOf<String>()
        repeat(5) { round ->
            val selected = GatewayObserverPolling.select(ids, attempts, 1, instances).single()
            observed += selected
            GatewayObserverPolling.record(attempts, selected, round.toLong())
        }
        assertEquals(listOf("a-1", "b-1", "c-1", "a-2", "b-2"), observed)
    }

    @Test fun unregisteredIdentitiesRemainSeparateFromMatchingRegisteredNames() {
        val ids = listOf("registered-1", "registered-2", "saved-unknown")
        val instances = mapOf("registered-1" to "saved-unknown", "registered-2" to "saved-unknown")
        assertEquals(listOf("registered-1", "saved-unknown"), GatewayObserverPolling.select(ids, emptyMap(), 2, instances))
    }

    @Test fun selectionNeverAddsOtherAccountsOrDuplicateRequests() {
        val instances = mapOf("accepted" to "one", "outside" to "two")
        assertEquals(listOf("accepted"), GatewayObserverPolling.select(listOf("accepted", "accepted"), emptyMap(), 10, instances))
        assertTrue(GatewayObserverPolling.select(listOf("accepted"), emptyMap(), 0, instances).isEmpty())
        assertTrue(GatewayObserverPolling.select(listOf("accepted"), emptyMap(), -1, instances).isEmpty())
    }

    @Test fun oneInstanceKeepsTheExistingOldestAttemptOrdering() {
        val ids = listOf("old", "new", "never")
        val attempts = mapOf("old" to 5L, "new" to 10L)
        assertEquals(listOf("never", "old", "new"), GatewayObserverPolling.select(ids, attempts, 16, ids.associateWith { "same" }))
    }
}
