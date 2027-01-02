package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchRoutingPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SearchPerformanceLearningTest {
    private class MemoryStorage(@Volatile var value: JsonObject? = null) : SearchPerformanceStorage {
        var readGate: CompletableDeferred<Unit>? = null
        var writeGate: CompletableDeferred<Unit>? = null
        val reading = CompletableDeferred<Unit>()
        val writing = CompletableDeferred<Unit>()
        override suspend fun read(): JsonObject? {
            reading.complete(Unit)
            readGate?.await()
            return value
        }
        override suspend fun write(value: JsonObject) {
            if (writeGate != null) writing.complete(Unit)
            writeGate?.await()
            this.value = value
        }
        override suspend fun remove() {
            value = null
        }
    }

    private lateinit var storage: MemoryStorage

    @Before fun prepare() = runBlocking {
        SearchPerformanceLearning.reset()
        storage = MemoryStorage()
        SearchPerformanceLearning.attach(storage)
    }

    @After fun cleanUp() = runBlocking {
        storage.readGate?.complete(Unit)
        storage.writeGate?.complete(Unit)
        SearchPerformanceLearning.reset()
        SearchPerformanceLearning.attach(storage, canRetain = { false })
    }

    private fun observe(identity: String = "android|provider", mode: String = "INSTANT", millis: Long = 500, count: Int = 4) {
        repeat(count) {
            val ticket = SearchPerformanceLearning.beginEngine(identity, mode, "general", true)
            SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, millis, 90)
        }
    }

    private suspend fun saved(): JsonObject = withTimeout(3_000) {
        while (!SearchPerformanceLearning.status.value.persisted || storage.value == null) delay(10)
        requireNotNull(storage.value)
    }

    @Test fun durablePreferencesRestoreAndDisabledStartupCanEnableLater() = runBlocking {
        observe()
        val previous = SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true)
        val snapshot = saved()
        SearchPerformanceLearning.reset()
        storage = MemoryStorage(snapshot)
        var allowed = false
        SearchPerformanceLearning.attach(storage, canRetain = { allowed })
        assertNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
        assertFalse(SearchPerformanceLearning.status.value.enabled)
        allowed = true
        SearchPerformanceLearning.attach(storage, canRetain = { allowed })
        val restored = requireNotNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
        assertEquals(previous?.samples, restored.samples)
        assertEquals(previous?.predictedMillis, restored.predictedMillis)
        assertTrue(SearchPerformanceLearning.status.value.enabled)
        // Reattaching the same store must not duplicate its observations.
        SearchPerformanceLearning.attach(storage, canRetain = { allowed })
        assertEquals(restored.samples, requireNotNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true)).samples)
    }

    @Test fun proUsefulnessHelpsInstantWithoutBorrowingSlowModeLatencyOrOtherRoutes() = runBlocking {
        var network = "wifi"
        SearchPerformanceLearning.attach(storage, networkClass = { network })
        observe(mode = "PRO", millis = 12_000)
        val prior = requireNotNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
        assertTrue(prior.pooled)
        assertEquals(1_500L, prior.predictedMillis)
        assertNull(prior.p90Millis)
        val cold = SearchRoutingPolicy.rank(null, null, null, 50, true, 1_000)
        assertTrue(SearchRoutingPolicy.rank(null, null, null, 50, true, 1_000, prior) < cold)
        assertNull(SearchPerformanceLearning.engineEstimate("gateway|provider", "INSTANT", "general", true))
        assertNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "fresh", true))
        network = "cellular"
        assertNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
        network = "wifi"
        observe(millis = 200)
        val exact = requireNotNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
        assertFalse(exact.pooled)
        assertEquals(200L, exact.predictedMillis)
    }

    @Test fun deeperPageReadsSupplyUsefulnessWithoutChangingInstantTimeouts() {
        val url = "https://example.org/article"
        repeat(4) {
            val slow = SearchPerformanceLearning.beginPage(url, allowed = true, mode = "ULTRA")
            SearchPerformanceLearning.record(slow, SearchPerformanceOutcome.USEFUL, 20_000L, 100)
        }
        assertTrue(SearchPerformanceLearning.pagePriority(url) < 0L)
        assertNull(SearchPerformanceLearning.predictedPageMillis(url))
        repeat(4) {
            val fast = SearchPerformanceLearning.beginPage(url, allowed = true)
            SearchPerformanceLearning.record(fast, SearchPerformanceOutcome.USEFUL, 110L, 100)
        }
        assertEquals(110L, SearchPerformanceLearning.predictedPageMillis(url))
        assertEquals(20_000L, SearchPerformanceLearning.predictedPageMillis(url, mode = "ULTRA"))
    }

    @Test fun resetRejectsLateCompletionsAndRemovesAnAlreadyRunningWrite() = runBlocking {
        storage.writeGate = CompletableDeferred()
        val ticket = SearchPerformanceLearning.beginEngine("old-route", "INSTANT", "general", true)
        observe()
        withTimeout(3_000) { storage.writing.await() }
        val resetting = async(start = CoroutineStart.UNDISPATCHED) { SearchPerformanceLearning.reset() }
        repeat(5) { SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, 10, 100) }
        storage.writeGate?.complete(Unit)
        withTimeout(3_000) { resetting.await() }
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
        assertNull(SearchPerformanceLearning.engineEstimate("old-route", "INSTANT", "general", true))
        assertFalse(storage.value?.toString()?.contains(requireNotNull(ticket).key) == true)
    }

    @Test fun resetDuringRestoreCannotResurrectTheDeletedBook() = runBlocking {
        observe()
        val snapshot = saved()
        SearchPerformanceLearning.reset()
        storage = MemoryStorage(snapshot).also { it.readGate = CompletableDeferred() }
        val attaching = async(start = CoroutineStart.UNDISPATCHED) { SearchPerformanceLearning.attach(storage) }
        storage.reading.await()
        val resetting = async(start = CoroutineStart.UNDISPATCHED) { SearchPerformanceLearning.reset() }
        storage.readGate?.complete(Unit)
        withTimeout(3_000) {
            attaching.await()
            resetting.await()
        }
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
        assertNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
    }

    @Test fun cancellingTheResetCallerCannotLeaveEarlierObservationsOnDisk() = runBlocking {
        storage.writeGate = CompletableDeferred()
        observe()
        withTimeout(3_000) { storage.writing.await() }
        val resetting = async(start = CoroutineStart.UNDISPATCHED) { SearchPerformanceLearning.reset() }
        resetting.cancel()
        storage.writeGate?.complete(Unit)
        withTimeout(3_000) { resetting.join() }
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
        val restored = SearchPerformanceBook()
        storage.value?.let(restored::restore)
        assertEquals(0 to 0, restored.counts())
    }

    @Test fun startupRestoreMergesObservationsCapturedWhileDiskReadIsPending() = runBlocking {
        observe(millis = 1_000)
        val snapshot = saved()
        SearchPerformanceLearning.reset()
        storage = MemoryStorage(snapshot).also { it.readGate = CompletableDeferred() }
        val attaching = async(start = CoroutineStart.UNDISPATCHED) { SearchPerformanceLearning.attach(storage) }
        storage.reading.await()
        observe(millis = 200)
        storage.readGate?.complete(Unit)
        withTimeout(3_000) { attaching.await() }
        val merged = requireNotNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", true))
        assertEquals(8, merged.samples)
        assertTrue(merged.predictedMillis in 599..600)
    }

    @Test fun storeAndPerOperationPolicyBothGateRecordingAndLookup() = runBlocking {
        var enabled = true
        SearchPerformanceLearning.attach(storage, canRetain = { enabled })
        val ticket = SearchPerformanceLearning.beginEngine("private", "INSTANT", "general", true)
        enabled = false
        repeat(5) { SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, 10, 100) }
        assertFalse(SearchPerformanceLearning.status.value.enabled)
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
        enabled = true
        assertNull(SearchPerformanceLearning.beginEngine("private", "INSTANT", "general", false))
        repeat(5) { SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, 10, 100, allowed = false) }
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
        observe()
        assertNull(SearchPerformanceLearning.engineEstimate("android|provider", "INSTANT", "general", false))
    }

    @Test fun readerFailuresDoNotBlamePublishersAndCacheOrOfflineFailuresStayNeutral() = runBlocking {
        var network = "wifi"
        SearchPerformanceLearning.attach(storage, networkClass = { network })
        val url = "https://source.example/report"
        val ticket = SearchPerformanceLearning.beginPage(url, allowed = true)
        repeat(4) { SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, 300, 100) }
        val preference = SearchPerformanceLearning.pagePriority(url, true)
        repeat(6) { SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.FAILURE, 10, readerFailure = true) }
        assertEquals(preference, SearchPerformanceLearning.pagePriority(url, true))
        assertEquals(300L, SearchPerformanceLearning.predictedPageMillis(url, true))
        assertEquals(0L, SearchPerformanceLearning.pagePriority(url, false))
        val count = SearchPerformanceLearning.status.value.observations
        SearchPerformanceLearning.record(null, SearchPerformanceOutcome.USEFUL, 0, 100)
        network = "cellular"
        SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, 4_000, 100)
        assertEquals(count, SearchPerformanceLearning.status.value.observations)
        network = "offline"
        SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.TIMEOUT, 10)
        assertEquals(count, SearchPerformanceLearning.status.value.observations)
    }
}
