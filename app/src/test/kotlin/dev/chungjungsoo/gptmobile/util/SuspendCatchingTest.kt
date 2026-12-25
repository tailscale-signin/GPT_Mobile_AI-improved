package dev.chungjungsoo.gptmobile.util

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuspendCatchingTest {
    @Test fun canceledCallerDoesNotContinueWithAFailedResult() = runTest {
        var continued = false
        val work = launch(start = CoroutineStart.UNDISPATCHED) {
            runSuspendCatching { awaitCancellation() }
            continued = true
        }
        work.cancelAndJoin()
        assertFalse(continued)
    }

    @Test fun timeoutsAndCanceledChildrenRemainFailuresOfAnActiveCaller() = runTest {
        assertTrue(runSuspendCatching { withTimeout(10) { awaitCancellation() } }.exceptionOrNull() is TimeoutCancellationException)
        val child = CompletableDeferred<Unit>().apply { cancel() }
        assertTrue(runSuspendCatching { child.await() }.isFailure)
    }

    @Test fun ordinaryResultsMatchRunCatching() = runTest {
        assertEquals("value", runSuspendCatching { "value" }.getOrThrow())
        assertTrue(runSuspendCatching { throw IOException("offline") }.exceptionOrNull() is IOException)
    }
}
