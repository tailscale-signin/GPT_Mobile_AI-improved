package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedCollectionPolicyTest {
    private val request = "Explain how a river forms"
    private fun failure(category: String) = CombinedCollectionPolicy.Failure("run-$category", category)

    @Test fun modelsThatNoLongerExistDoNotHoldBackTheFinishedReplies() {
        val gone = listOf(failure("ENDPOINT_RETIRED"), failure("MODEL_UNAVAILABLE"))
        assertEquals(setOf("run-ENDPOINT_RETIRED", "run-MODEL_UNAVAILABLE"), CombinedCollectionPolicy.withoutUserDecision(gone, 2, request))
    }

    @Test fun filteredReplyAndRetiredRouteCanSettleAlongsideUsableReplies() {
        val failures = listOf(failure(CombinedCollectionPolicy.CONTENT_FILTERED), failure("ENDPOINT_RETIRED"))
        assertEquals(failures.mapNotNull { it.attemptId }.toSet(), CombinedCollectionPolicy.withoutUserDecision(failures, 4, request))
        assertTrue(CombinedCollectionPolicy.withoutUserDecision(failures, 1, request).isEmpty())
        assertTrue(CombinedCollectionPolicy.withoutUserDecision(failures, 4, "Compare all selected models").isEmpty())
    }

    @Test fun everyOtherFailureStaysThePersonsDecision() {
        val gone = failure("ENDPOINT_RETIRED")
        assertTrue("One reply is no merge", CombinedCollectionPolicy.withoutUserDecision(listOf(gone), 1, request).isEmpty())
        assertTrue(CombinedCollectionPolicy.withoutUserDecision(listOf(gone), 3, "Compare all selected models").isEmpty())
        assertTrue(CombinedCollectionPolicy.withoutUserDecision(listOf(gone.copy(busy = true)), 3, request).isEmpty())
        assertTrue(CombinedCollectionPolicy.withoutUserDecision(listOf(gone.copy(attemptId = null)), 3, request).isEmpty())
        for (category in listOf("RATE_LIMIT", "BILLING_UNAVAILABLE", "AUTHENTICATION_FAILED", "TIMEOUT", "INCOMPLETE", "PRIVACY_CONFIGURATION", "WAITING_FOR_APPROVAL")) {
            assertTrue(category, CombinedCollectionPolicy.withoutUserDecision(listOf(gone, failure(category)), 3, request).isEmpty())
        }
        assertTrue(CombinedCollectionPolicy.withoutUserDecision(emptyList(), 3, request).isEmpty())
    }

    @Test fun theAnswerNamesTheModelsThatGaveNoUsableReply() {
        val requested = CombinedRequestedPolicy(participantUids = listOf("a", "b", "c", "d"), requestedModels = mapOf("a" to "one", "b" to "two", "c" to "vendor/old-model", "d" to "four"))
        val notice = requireNotNull(CombinedCollectionPolicy.notice(requested, setOf("a", "b"), setOf("d"), 1))
        assertTrue(notice, "2 replies" in notice && "No usable reply" in notice && "old-model" in notice && "vendor" !in notice && "four" !in notice)
        assertNull(CombinedCollectionPolicy.notice(requested, setOf("a", "b"), emptySet(), 0))
        assertNull(CombinedCollectionPolicy.notice(requested, setOf("a", "b", "c", "d"), emptySet(), 1))
    }
}
