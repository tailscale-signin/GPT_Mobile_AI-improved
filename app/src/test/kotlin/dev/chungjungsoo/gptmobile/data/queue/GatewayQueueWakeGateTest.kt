package dev.chungjungsoo.gptmobile.data.queue

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayQueueWakeGateTest {
    @Test fun concurrentWakeSharesTheActiveWindowAndCancellationReleasesIt() = runBlocking {
        val gate = GatewayQueueWakeGate()
        val started = CompletableDeferred<Unit>()
        val owner = launch {
            gate.runIfIdle {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        started.await()
        assertFalse(gate.runIfIdle { error("A second worker must not start") })
        owner.cancelAndJoin()
        assertTrue(gate.runIfIdle {})
    }
}
