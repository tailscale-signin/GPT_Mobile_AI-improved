package dev.chungjungsoo.gptmobile.data.network.gateway

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayReadSupervisorTest {
    @Test
    fun cancellationOfOneReaderDoesNotCancelAnother() = runBlocking {
        val supervisor = GatewayReadSupervisor<String>(isTransient = { it is IOException })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            supervisor.read("authorized-route") {
                calls.incrementAndGet()
                entered.complete(Unit)
                release.await()
                "ready"
            }
        }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            supervisor.read("authorized-route") { error("A compatible read should join") }
        }
        first.cancelAndJoin()
        release.complete(Unit)
        assertEquals("ready", second.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun transportFailuresOpenOnlyTheirAuthorityAndPermitOneRecoveryProbe() = runBlocking {
        var now = 0L
        val supervisor = GatewayReadSupervisor<String>(now = { now }, jitter = { 0 }, isTransient = { it is IOException })
        repeat(3) {
            assertTrue(runCatching { supervisor.read("route-a") { throw IOException("offline") } }.exceptionOrNull() is IOException)
        }
        val blocked = runCatching { supervisor.read("route-a") { error("No physical read during cooldown") } }.exceptionOrNull()
        assertTrue(blocked is GatewayReadCircuitOpen)
        assertEquals(5_000L, (blocked as GatewayReadCircuitOpen).remainingMillis)
        assertEquals("other", supervisor.read("route-b") { "other" })
        now = 5_000L
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val probe = async(start = CoroutineStart.UNDISPATCHED) {
            supervisor.read("route-a") {
                entered.complete(Unit)
                release.await()
                "ready"
            }
        }
        entered.await()
        assertTrue(runCatching { supervisor.read("route-a", refresh = true) { "unexpected" } }.exceptionOrNull() is GatewayReadCircuitOpen)
        release.complete(Unit)
        assertEquals("ready", probe.await())
        assertEquals("again", supervisor.read("route-a") { "again" })
    }

    @Test
    fun nonTransportFailuresAndOwnedReadsAreNeverCoalesced() = runBlocking {
        val supervisor = GatewayReadSupervisor<String>(isTransient = { it is IOException })
        repeat(4) {
            assertTrue(runCatching { supervisor.read("route") { throw IllegalArgumentException("denied") } }.exceptionOrNull() is IllegalArgumentException)
        }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            supervisor.read("route", owned = true) {
                entered.complete(Unit)
                release.await()
                "first"
            }
        }
        entered.await()
        assertEquals("second", supervisor.read("route", owned = true) { "second" })
        assertFalse(first.isCompleted)
        release.complete(Unit)
        assertEquals("first", first.await())
    }

    @Test
    fun cachedObservationsRespectRevisionAndExplicitRefresh() = runBlocking {
        var now = 0L
        var revision = 1
        val supervisor = GatewayReadSupervisor<Int>(now = { now }, isTransient = { false })
        var calls = 0
        suspend fun read(refresh: Boolean = false): Int = supervisor.read(
            "route",
            refresh = refresh,
            cacheMillis = 4_000,
            isCurrent = { it == revision }
        ) {
            calls++
            revision
        }
        assertEquals(1, read())
        assertEquals(1, read())
        assertEquals(1, calls)
        revision = 2
        assertEquals(2, read())
        assertEquals(2, read(refresh = true))
        now = 4_001
        assertEquals(2, read())
        assertEquals(4, calls)
    }
}
