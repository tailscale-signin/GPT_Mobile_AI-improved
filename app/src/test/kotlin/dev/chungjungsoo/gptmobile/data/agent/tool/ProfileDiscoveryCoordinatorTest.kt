package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDiscoveryCoordinatorTest {
    @Test fun configurationFailureIsBoundToOneProfileSourceAndRevision() = runBlocking {
        var attempts = 0
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("MCP_ENDPOINT_CONFIGURATION", false) })
        suspend fun discover(key: String, force: Boolean = false) = runCatching {
            gate.refresh(key, force) {
                attempts++
                error("invalid endpoint")
            }
        }.exceptionOrNull()
        assertFalse(discover("profile-a/source-a/revision-1") is ProfileDiscoveryBlocked)
        assertTrue(discover("profile-a/source-a/revision-1") is ProfileDiscoveryBlocked)
        assertEquals(1, attempts)
        discover("profile-a/source-b/revision-1")
        discover("profile-b/source-a/revision-1")
        discover("profile-a/source-a/revision-2")
        assertEquals(4, attempts)
        discover("profile-a/source-a/revision-1", force = true)
        assertEquals(5, attempts)
    }

    @Test fun transientFailureHonorsBackoffAndSuccessResetsTheStreak() = runBlocking {
        var now = 10_000L
        var attempts = 0
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("CONNECTION_REFUSED", true) }, { now })
        suspend fun fail() = runCatching {
            gate.refresh("source", false) {
                attempts++
                error("down")
            }
        }.exceptionOrNull()
        fail()
        assertEquals(15_000L, (fail() as ProfileDiscoveryBlocked).retryAtMs)
        assertEquals(1, attempts)
        now = 15_000L
        fail()
        assertEquals(25_000L, (fail() as ProfileDiscoveryBlocked).retryAtMs)
        now = 25_000L
        assertEquals("ready", gate.refresh("source", false) { "ready" })
        fail()
        assertEquals(30_000L, (fail() as ProfileDiscoveryBlocked).retryAtMs)
    }

    @Test fun simultaneousExplicitRefreshesShareOneFailedAttempt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("MCP_DISCOVERY_CONFIGURATION", false) })
        val first = async {
            runCatching {
                gate.refresh("source", true) {
                    attempts++
                    started.complete(Unit)
                    release.await()
                    error("invalid response")
                }
            }
        }
        started.await()
        val second = async {
            runCatching {
                gate.refresh("source", true) {
                    attempts++
                    "unexpected"
                }
            }
        }
        yield()
        release.complete(Unit)
        assertTrue(first.await().isFailure)
        assertTrue(second.await().exceptionOrNull() is ProfileDiscoveryBlocked)
        assertEquals(1, attempts)
    }

    @Test fun unrelatedSourcesWithCollidingHashesDoNotWaitForSlowDiscovery() = runBlocking {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("TIMEOUT", true) })
        val slow = async {
            gate.refresh("Aa", false) {
                started.complete(Unit)
                release.await()
                "slow"
            }
        }
        started.await()
        try {
            val fast = async {
                gate.refresh("BB", false) { coalesced ->
                    assertFalse(coalesced)
                    "ready"
                }
            }
            assertEquals("ready", withTimeout(5_000) { fast.await() })
            assertFalse(slow.isCompleted)
        } finally {
            release.complete(Unit)
        }
        assertEquals("slow", slow.await())
    }

    @Test fun cancellationDoesNotBecomeAConfigurationFailure() = runBlocking {
        val gate = ProfileDiscoveryCoordinator<String>({ error("Cancellation must not be classified") })
        runCatching { gate.refresh("source", false) { throw CancellationException("turn stopped") } }
        assertEquals("ready", gate.refresh("source", false) { "ready" })
    }

    @Test fun forgettingAProfileDoesNotClearAnotherProfilesGate() = runBlocking {
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("AUTH_REQUIRED", false) })
        for (key in listOf("a/source", "b/source")) runCatching { gate.refresh(key, false) { error("sign in") } }
        gate.forget { it.startsWith("a/") }
        assertEquals("ready", gate.refresh("a/source", false) { "ready" })
        assertTrue(runCatching { gate.refresh("b/source", false) { "unexpected" } }.exceptionOrNull() is ProfileDiscoveryBlocked)
    }

    @Test fun providerRetryTimeAndClockRollbackCannotTriggerEarlyRetry() = runBlocking {
        var now = 10_000L
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("RATE_LIMITED", true, 90_000L) }, { now })
        runCatching { gate.refresh("source", false) { error("rate limit") } }
        now = 5_000L
        val blocked = runCatching { gate.refresh("source", false) { "unexpected" } }.exceptionOrNull() as ProfileDiscoveryBlocked
        assertEquals(90_000L, blocked.retryAtMs)
    }

    @Test fun timeoutBackoffStartsAfterTheFailureCompletes() = runBlocking {
        var now = 10_000L
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("TIMEOUT", true) }, { now })
        runCatching {
            gate.refresh("source", false) {
                now += 20_000L
                error("discovery timed out")
            }
        }
        val blocked = runCatching { gate.refresh("source", false) { "unexpected" } }.exceptionOrNull() as ProfileDiscoveryBlocked
        assertEquals(35_000L, blocked.retryAtMs)
        now = 35_000L
        assertEquals("ready", gate.refresh("source", false) { "ready" })
    }

    @Test fun forgottenInflightFailureCannotRepopulateTheNewLifetimeGate() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gate = ProfileDiscoveryCoordinator<String>({ ProfileDiscoveryFailurePolicy("AUTH_REQUIRED", false) })
        val old = async {
            runCatching {
                gate.refresh("source", true) {
                    started.complete(Unit)
                    release.await()
                    error("old authority failed")
                }
            }
        }
        started.await()
        val queued = async { runCatching { gate.refresh("source", true) { "stale" } } }
        yield()
        gate.forget { it == "source" }
        val fresh = async {
            gate.refresh("source", true) { coalesced ->
                assertFalse(coalesced)
                "ready"
            }
        }
        yield()
        release.complete(Unit)
        assertTrue(old.await().isFailure)
        assertTrue(queued.await().exceptionOrNull() is CancellationException)
        assertEquals("ready", fresh.await())
    }

    @Test fun forgottenInflightSuccessCannotReturnStaleDiscovery() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gate = ProfileDiscoveryCoordinator<String>({ error("Invalidation must not be cached") })
        val old = async {
            runCatching {
                gate.refresh("source", false) {
                    started.complete(Unit)
                    release.await()
                    "stale"
                }
            }
        }
        started.await()
        gate.forget { it == "source" }
        release.complete(Unit)
        assertTrue(old.await().exceptionOrNull() is CancellationException)
        assertEquals("ready", gate.refresh("source", false) { "ready" })
    }
}
