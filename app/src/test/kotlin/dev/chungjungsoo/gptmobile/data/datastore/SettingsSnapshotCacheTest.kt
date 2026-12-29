package dev.chungjungsoo.gptmobile.data.datastore

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSnapshotCacheTest {
    @Test fun concurrentReadersDecodeTheSameSettingsOnce() = runTest {
        val reads = AtomicInteger()
        val snapshots = SettingsSnapshotCache { _: String ->
            reads.incrementAndGet()
            Any()
        }
        val start = CompletableDeferred<Unit>()
        val readers = List(32) {
            async(Dispatchers.Default) {
                start.await()
                snapshots.read(String("same".toCharArray()))
            }
        }
        start.complete(Unit)
        val results = readers.awaitAll()
        assertEquals(1, reads.get())
        results.forEach { assertSame(results.first(), it) }
    }

    @Test fun externalChangesAndRestoresUseExactBytesAndOnlyOneRetainedSnapshot() = runTest {
        val decoded = mutableListOf<String>()
        val snapshots = SettingsSnapshotCache { raw -> raw.also { decoded += it } }
        // These keys have the same JVM hash. A collision must not select the old permissions.
        for (raw in listOf("FB", "Ea", "Ea", "FB")) assertEquals(raw, snapshots.read(raw))
        assertEquals(listOf("FB", "Ea", "FB"), decoded)
    }

    @Test fun failedDecodesRemainFailuresAndCanBeRetried() = runTest {
        var attempts = 0
        val snapshots = SettingsSnapshotCache { raw ->
            if (raw == "new" && ++attempts <= 2) error("Unreadable")
            raw
        }
        assertEquals("old", snapshots.read("old"))
        repeat(2) { assertTrue(runCatching { snapshots.read("new") }.isFailure) }
        assertEquals("new", snapshots.read("new"))
        assertEquals(3, attempts)
    }
}
