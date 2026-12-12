package dev.chungjungsoo.gptmobile.data.readiness

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadinessWorkloadSignalsTest {
    @Test fun anAlreadyActiveReadIsInterruptedAndCanResumeAfterForegroundCompletes() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cleanedUp = CompletableDeferred<Unit>()
        val background = async {
            ReadinessWorkloadSignals.whileForegroundIdle<Unit> {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cleanedUp.complete(Unit)
                }
            }
        }
        started.await()
        val lease = ReadinessWorkloadSignals.enter()
        try {
            assertNull(background.await())
            assertTrue(cleanedUp.isCompleted)
            assertNull(ReadinessWorkloadSignals.whileForegroundIdle { error("An active foreground turn must keep new reads out") })
        } finally {
            lease.close()
        }
        assertEquals("resumed", ReadinessWorkloadSignals.whileForegroundIdle { "resumed" })
    }

    @Test fun overlappingRunsReleasePriorityExactlyOnce() {
        val baseline = ReadinessWorkloadSignals.active.value
        val first = ReadinessWorkloadSignals.enter()
        val second = ReadinessWorkloadSignals.enter()
        assertEquals(baseline + 2, ReadinessWorkloadSignals.active.value)
        first.close()
        first.close()
        assertEquals(baseline + 1, ReadinessWorkloadSignals.active.value)
        second.close()
        assertEquals(baseline, ReadinessWorkloadSignals.active.value)
    }
}
