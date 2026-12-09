package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeakIdentityObservationsTest {
    private data class Key(val value: Int)

    @Test fun structurallyEqualBodiesKeepIndependentMetadata() {
        val cache = WeakIdentityObservations<Key, String>(2)
        val first = Key(1)
        val second = Key(1)
        cache[first] = "first"
        assertNull(cache[second])
        cache[second] = "second"
        assertEquals("first", cache[first])
        assertEquals("second", cache[second])
        cache.remove(first)
        assertNull(cache[first])
        assertEquals("second", cache[second])
    }

    @Test fun replacingAnObservationRefreshesItsBoundedInsertionOrder() {
        val cache = WeakIdentityObservations<Key, String>(2)
        val first = Key(1)
        val second = Key(2)
        val third = Key(3)
        cache[first] = "old"
        cache[second] = "second"
        cache[first] = "new"
        cache[third] = "third"
        assertNull(cache[second])
        assertEquals("new", cache[first])
        assertEquals("third", cache[third])
        cache.clear()
        assertNull(cache[first])
        assertNull(cache[third])
    }
}
