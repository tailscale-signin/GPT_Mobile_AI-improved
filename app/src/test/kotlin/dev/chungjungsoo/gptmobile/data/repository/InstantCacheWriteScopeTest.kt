package dev.chungjungsoo.gptmobile.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InstantCacheWriteScopeTest {
    @Test
    fun pageReadOverlapsCacheWriteAndInvalidationWaitsForIt() = runTest {
        val events = mutableListOf<String>()
        coroutineScope {
            val scope = InstantCacheWriteScope(this)
            scope.schedule {
                delay(150)
                events += "saved preview"
            }
            delay(100)
            events += "page read"
            scope.awaitPending()
            events += "invalidate contradictory preview"
        }
        assertEquals(listOf("page read", "saved preview", "invalidate contradictory preview"), events)
        assertEquals(150L, testScheduler.currentTime)
    }

    @Test
    fun optionalStorageFailureDoesNotDiscardLiveEvidence() = runTest {
        coroutineScope {
            val scope = InstantCacheWriteScope(this)
            scope.schedule { error("storage unavailable") }
            scope.awaitPending()
        }
    }

    @Test
    fun preparationCancellationCancelsTheOwnedWrite() = runTest {
        val started = CompletableDeferred<Unit>()
        var saved = false
        val job = launch {
            coroutineScope {
                val scope = InstantCacheWriteScope(this)
                scope.schedule {
                    started.complete(Unit)
                    delay(150)
                    saved = true
                }
                scope.awaitPending()
            }
        }
        started.await()
        job.cancel()
        job.join()
        assertFalse(saved)
    }
}
