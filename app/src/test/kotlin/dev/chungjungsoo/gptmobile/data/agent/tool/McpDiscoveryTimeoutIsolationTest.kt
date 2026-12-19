package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpDiscoveryTimeoutIsolationTest {
    @Test fun nestedTimeoutDoesNotCancelSiblingDiscovery() = runBlocking {
        val results = listOf(
            async {
                try {
                    withMcpDiscoveryTimeoutIsolation {
                        withTimeout(1) {
                            delay(1000)
                            "late"
                        }
                    }
                } catch (_: McpCatalogueTimeoutException) {
                    "unavailable"
                }
            },
            async {
                delay(10)
                "ready"
            }
        ).awaitAll()
        assertEquals(listOf("unavailable", "ready"), results)
    }

    @Test fun parentCancellationRemainsCancellation() = runBlocking {
        var cancelled = false
        val job = launch {
            try {
                withMcpDiscoveryTimeoutIsolation { withTimeout(10_000) { delay(10_000) } }
            } catch (failure: CancellationException) {
                cancelled = true
                throw failure
            }
        }
        kotlinx.coroutines.yield()
        job.cancelAndJoin()
        assertTrue(cancelled)
    }
}
