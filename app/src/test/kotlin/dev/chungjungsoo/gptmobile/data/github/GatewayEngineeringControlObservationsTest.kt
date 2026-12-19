package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class GatewayEngineeringControlObservationsTest {
    private val snapshot = GatewayEngineeringControlPolicy.Snapshot(
        "eng_" + "a".repeat(32), "original-request", "owner/repo", "feature/work", "implement", "IMPLEMENT", 4,
        "b".repeat(40), acceptedOwner = true, supported = true, deadline = 200.0, observedAt = 100.0, pause = null
    )
    private val key = GatewayEngineeringControlObservations.Key("original-request", "principal", "gateway", "https://gateway", "profile", snapshot)

    @Test fun aRestoredTaskHasNoCurrentAuthorityUntilAnActualObservationIsRecorded() {
        val original = GatewayEngineeringControlObservations(now = { 1_000 })
        assertNull(original.read(key))
        val observed = original.record(key, 7)
        assertSame(observed, original.read(key))
        assertEquals(1_500L, observed.ageMillis(2_500, 7))
        assertNull(GatewayEngineeringControlObservations(now = { 2_500 }).read(key))
    }

    @Test fun failedObservationInvalidatesAlreadyRenderedReferences() {
        val cache = GatewayEngineeringControlObservations(now = { 1_000 })
        val shown = cache.record(key, 7)
        cache.invalidate(key.requestId)
        assertNull(cache.read(key))
        assertNull(shown.ageMillis(1_001, 7))
    }

    @Test fun unavailableNetworkInvalidatesEveryAlreadyRenderedTaskUntilARealRead() {
        val cache = GatewayEngineeringControlObservations(now = { 1_000 })
        val first = cache.record(key, 7)
        val otherKey = key.copy(requestId = "other")
        val other = cache.record(otherKey, 7)
        cache.invalidateAll()
        assertNull(cache.read(key))
        assertNull(cache.read(otherKey))
        assertNull(first.ageMillis(1_001, 7))
        assertNull(other.ageMillis(1_001, 7))
        val refreshed = cache.record(key, 7)
        assertSame(refreshed, cache.read(key))
        assertNull(cache.read(otherKey))
    }

    @Test fun routeChangeAndMonotonicClockRegressionCannotPreserveEligibility() {
        val observed = GatewayEngineeringControlObservations(now = { 1_000 }).record(key, 7)
        assertNull(observed.ageMillis(1_001, 8))
        assertNull(observed.ageMillis(999, 7))
    }

    @Test fun changedAccountRouteSourceOrCheckpointCannotAdoptAnotherObservation() {
        for (changed in listOf(
            key.copy(principalId = "another"),
            key.copy(gatewayId = "another"),
            key.copy(endpoint = "https://another"),
            key.copy(profileUid = "another"),
            key.copy(snapshot = snapshot.copy(headSha = "c".repeat(40))),
            key.copy(snapshot = snapshot.copy(revision = 5)),
            key.copy(snapshot = snapshot.copy(deadline = 205.0))
        )) {
            val cache = GatewayEngineeringControlObservations(now = { 1_000 })
            val shown = cache.record(key, 7)
            assertNull(cache.read(changed))
            assertNull(shown.ageMillis(1_001, 7))
        }
    }

    @Test fun aNewSuccessfulResponseSupersedesOnlyItsOriginalTask() {
        var now = 1_000L
        val cache = GatewayEngineeringControlObservations(now = { now })
        val first = cache.record(key, 7)
        val other = cache.record(key.copy(requestId = "other"), 7)
        now = 2_000
        val replacement = cache.record(key, 7)
        assertNull(first.ageMillis(now, 7))
        assertEquals(1_000L, other.ageMillis(now, 7))
        assertEquals(0L, replacement.ageMillis(now, 7))
    }

    @Test fun boundedEvictionInvalidatesTheDiscardedRenderedObservation() {
        val cache = GatewayEngineeringControlObservations(now = { 1_000 }, limit = 1)
        val evicted = cache.record(key, 7)
        val retained = cache.record(key.copy(requestId = "other"), 7)
        assertNull(cache.read(key))
        assertNull(evicted.ageMillis(1_001, 7))
        assertEquals(1L, retained.ageMillis(1_001, 7))
    }

    @Test fun networkRoundTripTimeCountsAgainstFreshnessAndDeadline() {
        val cache = GatewayEngineeringControlObservations(now = { 5_000 })
        val observed = cache.record(key, networkEpoch = 7, sampledAt = 1_000)
        assertEquals(4_000L, observed.ageMillis(5_000, 7))
        val current = snapshot.copy(deadline = 103.0, observationAgeMillis = observed.ageMillis(5_000, 7))
        assertEquals(26_001L, GatewayEngineeringControlPolicy.refreshAfterMillis(current))
    }
}
