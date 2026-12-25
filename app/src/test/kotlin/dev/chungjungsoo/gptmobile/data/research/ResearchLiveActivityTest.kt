package dev.chungjungsoo.gptmobile.data.research

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchLiveActivityTest {
    @Test
    fun onlyPublicHostIsShown() {
        assertEquals("example.org", researchDisplayHost("https://WWW.Example.Org:8443/account?token=private#section"))
        assertEquals("", researchDisplayHost("https://username:password@example.org/path"))
        assertEquals("", researchDisplayHost("file:///private"))
        assertEquals("", researchDisplayHost("paper:123"))
    }

    @Test
    fun concurrentReadsOnSameHostAreIsolatedByRootAndCleanedUpOnCancellation() = runBlocking {
        val root = "activity-test"
        val ready = CompletableDeferred<Unit>()
        val child = launch {
            ResearchLiveActivity.reading(root, "https://example.org/article", true) {
                ready.complete(Unit)
                awaitCancellation()
            }
        }
        ready.await()
        val active = ResearchLiveActivity.observe(root)
        ResearchLiveActivity.reading(root, "https://example.org/site", false) {
            assertEquals(
                listOf(
                    ResearchWorkerActivity(ResearchWorkerRole.PAPER_READER, "example.org"),
                    ResearchWorkerActivity(ResearchWorkerRole.READER, "example.org")
                ),
                active.first()
            )
            assertTrue(ResearchLiveActivity.observe("unrelated").first().isEmpty())
            child.cancelAndJoin()
            assertEquals(ResearchWorkerRole.READER, active.first().single().role)
        }
        assertTrue(active.first().isEmpty())
    }
}
