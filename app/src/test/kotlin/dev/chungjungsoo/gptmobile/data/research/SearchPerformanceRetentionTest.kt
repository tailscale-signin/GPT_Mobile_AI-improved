package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPerformanceRetentionTest {
    @Test fun unknownOrRevokedOwnersCannotRetainObservations() = runBlocking {
        assertFalse(searchPerformanceRetentionAllowed())
        var permitted = true
        withContext(SearchPerformanceRetention { permitted }) {
            assertTrue(searchPerformanceRetentionAllowed())
            permitted = false
            assertFalse(searchPerformanceRetentionAllowed())
        }
    }

    @Test fun privateConversationOverridesAnOtherwisePermittedOwner() = runBlocking {
        withContext(ConversationPrivacyContext(42, true) + SearchPerformanceRetention { true }) {
            assertFalse(searchPerformanceRetentionAllowed())
        }
    }

    @Test fun policyReadFailureFailsClosed() = runBlocking {
        withContext(SearchPerformanceRetention { throw IllegalStateException("room no longer available") }) {
            assertFalse(searchPerformanceRetentionAllowed())
        }
    }

    @Test fun cancellationFromLivePolicyReadPropagates() = runBlocking {
        var cancelled = false
        try {
            withContext(SearchPerformanceRetention { throw CancellationException("cancelled owner") }) {
                searchPerformanceRetentionAllowed()
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
