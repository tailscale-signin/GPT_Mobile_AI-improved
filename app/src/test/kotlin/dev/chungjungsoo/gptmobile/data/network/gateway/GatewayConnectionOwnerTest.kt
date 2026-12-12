package dev.chungjungsoo.gptmobile.data.network.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayConnectionOwnerTest {
    private data class Client(val identity: String, var closed: Boolean = false, var evictions: Int = 0)

    private class Fixture(capacity: Int = 2) {
        var epoch = 0L
        var failClose = false
        val created = mutableListOf<Client>()
        val owner = GatewayConnectionOwner<String, Client>(
            capacity,
            { epoch },
            create = { Client(it).also(created::add) },
            evictIdle = {
                check(!it.closed)
                it.evictions++
            },
            close = {
                check(!failClose)
                check(!it.closed)
                it.closed = true
            }
        )
    }

    @Test fun sequentialHealthyRequestsReuseTheirAuthenticatedClient() {
        val f = Fixture()
        val first = f.owner.acquire("pc:owner:pin")
        first.begin()
        val client = first.resource
        first.release()
        val second = f.owner.acquire("pc:owner:pin")
        second.begin()
        assertSame(client, second.resource)
        second.release()
        assertEquals(1, f.created.size)
        assertFalse(client.closed)
    }

    @Test fun leastRecentlyUsedIdleIdentityIsRetiredAtTheBound() {
        val f = Fixture()
        fun read(key: String): Client = f.owner.acquire(key).let { lease ->
            lease.begin()
            lease.resource.also { lease.release() }
        }
        val a = read("a")
        val b = read("b")
        assertSame(a, read("a"))
        read("c")
        assertTrue(b.closed)
        assertFalse(a.closed)
        assertEquals(2, f.created.count { !it.closed })
    }

    @Test fun activeRequestsOccupyCapacityAndAreNeverEvictedToAdmitAnotherIdentity() {
        val f = Fixture(1)
        val active = f.owner.acquire("a")
        active.begin()
        assertThrows(IllegalStateException::class.java) { f.owner.acquire("b") }
        assertFalse(active.resource.closed)
        active.release()
        val next = f.owner.acquire("b")
        next.begin()
        assertTrue(f.created.first().closed)
        assertEquals("b", next.resource.identity)
        next.release()
    }

    @Test fun retirementRejectsPreparedRequestsButDoesNotInterruptAnActiveOutcome() {
        val f = Fixture()
        val active = f.owner.acquire("a")
        val prepared = f.owner.acquire("a")
        active.begin()
        val client = active.resource
        f.owner.retire("a")
        assertThrows(IllegalStateException::class.java) { prepared.begin() }
        prepared.release()
        assertFalse(client.closed)
        assertSame(client, active.resource)
        active.release()
        assertTrue(client.closed)
        assertThrows(IllegalStateException::class.java) { active.resource }
    }

    @Test fun aNetworkChangeSelectsANewClientWhileThePreviousResponseRemainsOwned() {
        val f = Fixture()
        val previous = f.owner.acquire("a")
        previous.begin()
        val old = previous.resource
        f.epoch++
        val current = f.owner.acquire("a")
        current.begin()
        assertNotSame(old, current.resource)
        assertFalse(old.closed)
        previous.release()
        assertTrue(old.closed)
        assertFalse(current.resource.closed)
        current.release()
    }

    @Test fun aNetworkChangeBeforeFirstDispatchCannotUseThePreparedClient() {
        val f = Fixture()
        val prepared = f.owner.acquire("a")
        f.epoch++
        assertThrows(IllegalStateException::class.java) { prepared.begin() }
        prepared.release()
        assertTrue(f.created.single().closed)
    }

    @Test fun staleEvictionUsesTheCompletedAttemptClientOnlyAndPreservesActiveRequests() {
        val f = Fixture()
        val a = f.owner.acquire("a")
        val b = f.owner.acquire("b")
        a.begin()
        b.begin()
        val selected = a.resource
        val unrelated = b.resource
        a.release()
        a.evictIdle()
        assertEquals(1, selected.evictions)
        assertEquals(0, unrelated.evictions)
        assertFalse(unrelated.closed)
        b.release()
    }

    @Test fun cleanupFailureKeepsCapacityReservedAndCannotReplaceTheObservedOutcome() {
        val f = Fixture(1)
        val active = f.owner.acquire("a")
        active.begin()
        f.owner.retire("a")
        f.failClose = true
        active.release()
        assertThrows(IllegalStateException::class.java) { f.owner.acquire("b") }
        assertFalse(f.created.single().closed)
        f.failClose = false
        val next = f.owner.acquire("b")
        next.begin()
        assertTrue(f.created.first().closed)
        next.release()
    }

    @Test fun duplicateReleaseIsHarmlessAndDuplicateDispatchIsRejected() {
        val f = Fixture(1)
        val lease = f.owner.acquire("a")
        assertThrows(IllegalStateException::class.java) { lease.resource }
        lease.begin()
        assertThrows(IllegalStateException::class.java) { lease.begin() }
        f.owner.retireAll()
        lease.release()
        lease.release()
        assertTrue(f.created.single().closed)
        assertThrows(IllegalStateException::class.java) { lease.begin() }
    }

    @Test fun concurrentUsersShareOneClientAndOnlyTheLastReleaseRetiresIt() {
        val f = Fixture(1)
        val executor = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val release = CountDownLatch(1)
        try {
            val tasks = (1..8).map {
                executor.submit<Client> {
                    val lease = f.owner.acquire("a")
                    lease.begin()
                    val client = lease.resource
                    ready.countDown()
                    try {
                        check(release.await(5, TimeUnit.SECONDS))
                        assertSame(client, lease.resource)
                        client
                    } finally {
                        lease.release()
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            f.owner.retireAll()
            assertFalse(f.created.single().closed)
            release.countDown()
            assertEquals(1, tasks.map { it.get(5, TimeUnit.SECONDS) }.distinct().size)
            assertTrue(f.created.single().closed)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
