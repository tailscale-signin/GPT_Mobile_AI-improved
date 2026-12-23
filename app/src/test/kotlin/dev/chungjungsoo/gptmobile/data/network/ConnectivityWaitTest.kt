package dev.chungjungsoo.gptmobile.data.network

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityWaitTest {
    private val lost = NetworkFailureSnapshot("lost", "DISCONNECTED")

    @Test fun workContinuesAsSoonAsAWorkingNetworkReturns() = runTest {
        val reconnected = ConnectivityWait.untilChanged(20_000, lost) {
            when {
                testScheduler.currentTime < 3_000 -> lost
                testScheduler.currentTime < 5_000 -> NetworkFailureSnapshot("joined", "UNVALIDATED")
                else -> NetworkFailureSnapshot("ready", "VALIDATED")
            }
        }
        assertTrue(reconnected)
        assertEquals(5_500L, testScheduler.currentTime)
    }

    @Test fun theWaitStaysInsideItsBoundWhenNothingChanges() = runTest {
        assertFalse(ConnectivityWait.untilChanged(4_100, lost) { lost })
        assertEquals(4_100L, testScheduler.currentTime)
        assertFalse(ConnectivityWait.untilChanged(1_000, NetworkFailureSnapshot("same", "VALIDATED")) { NetworkFailureSnapshot("same", "VALIDATED") })
        assertTrue(ConnectivityWait.offline(lost))
        assertFalse(ConnectivityWait.offline(NetworkFailureSnapshot("x", "UNKNOWN")))
    }
}
