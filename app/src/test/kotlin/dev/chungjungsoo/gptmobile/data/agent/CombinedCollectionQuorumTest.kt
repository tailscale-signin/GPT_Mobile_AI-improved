package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedCollectionQuorumTest {
    private val participants = setOf("a", "b", "c")
    private val requested = CombinedRequestedPolicy(
        settings = CombinedSynthesisPreferences(sourceDiversity = 75, quorumSynthesis = true).applyTo(ConversationCombinedSettings()),
        participantUids = participants.toList(),
        userPrompt = "Explain how a river forms",
        singlePass = true
    )

    @Test fun onlyAnExplicitToolsOffMajorityCanFreezeBeforeEveryReplyFinishes() {
        val receipt = requireNotNull(CombinedCollectionQuorum.capture(requested, true, participants, setOf("a", "b"), mapOf("c" to "c-1")))
        assertEquals(2, receipt.requiredReplies)
        assertTrue(receipt.matches(requested, true, participants, setOf("b", "a")))
        assertNull(CombinedCollectionQuorum.capture(requested, false, participants, setOf("a", "b"), mapOf("c" to "c-1")))
        assertNull(CombinedCollectionQuorum.capture(requested, true, participants, setOf("a"), mapOf("b" to "b-1", "c" to "c-1")))
        assertNull(CombinedCollectionQuorum.capture(requested, true, participants, setOf("a", "b"), emptyMap()))
        assertNull(CombinedCollectionQuorum.capture(requested, true, participants, setOf("a", "b"), mapOf("c" to "")))
        assertNull(CombinedCollectionQuorum.capture(requested.copy(participantUids = listOf("a", "b")), true, participants, setOf("a", "b"), mapOf("c" to "c-1")))
        assertFalse(CombinedCollectionQuorum.enabled(requested.copy(singlePass = false), true))
        assertFalse(CombinedCollectionQuorum.enabled(requested.copy(acceptedResearch = CombinedResearchRequirement(50, 10, "WEB_ONLY")), true))
    }

    @Test fun defaultAllContributorAndExplicitUserScopesKeepTheFullBarrier() {
        assertFalse(CombinedCollectionQuorum.enabled(requested.copy(settings = ConversationCombinedSettings()), true))
        val all = CombinedSynthesisPreferences(sourceDiversity = 100, quorumSynthesis = true).applyTo(requested.settings)
        assertFalse(CombinedCollectionQuorum.enabled(requested.copy(settings = all), true))
        for (prompt in listOf("Compare all selected models", "Use every contributor", "Ask both assistants to explain")) {
            assertFalse(CombinedCollectionQuorum.enabled(requested.copy(userPrompt = prompt), true))
        }
        assertEquals(2, CombinedCollectionQuorum.minimum(2))
        assertEquals(3, CombinedCollectionQuorum.minimum(4))
        assertEquals(4, CombinedCollectionQuorum.minimum(7))
    }

    @Test fun aFrozenDeferredAttemptCannotBecomeADifferentRetryOrATerminalFailure() {
        val receipt = requireNotNull(CombinedCollectionQuorum.capture(requested, true, participants, setOf("a", "b"), mapOf("c" to "c-1")))
        assertTrue(receipt.matchesDeferred("c", "c-1", "RUNNING"))
        assertTrue(receipt.matchesDeferred("c", "c-1", "WAITING_PROVIDER_LIMIT"))
        assertFalse(receipt.matchesDeferred("c", "c-2", "RUNNING"))
        assertFalse(receipt.matchesDeferred("outsider", "c-1", "RUNNING"))
        for (status in listOf("COMPLETED", "FAILED", "CANCELED", "WAITING_FOR_APPROVAL", "UNKNOWN", null)) {
            assertFalse(receipt.matchesDeferred("c", "c-1", status))
        }
        val restored = Json.decodeFromString<CombinedCollectionQuorum>(Json.encodeToString(CombinedCollectionQuorum.serializer(), receipt))
        assertEquals(receipt, restored)
        assertTrue(restored.notice().contains("2 completed replies"))
        assertTrue(restored.instruction().contains("do not claim every contributor"))
    }

    @Test fun membershipCoverageAndAttemptIdentityCannotBeForgedByOmissionsOrDuplicates() {
        val five = requested.copy(participantUids = listOf("a", "b", "c", "d", "e"))
        assertNotNull(CombinedCollectionQuorum.capture(five, true, five.participantUids.toSet(), setOf("a", "b", "c"), mapOf("d" to "d-1", "e" to "e-1")))
        assertNull(CombinedCollectionQuorum.capture(five, true, five.participantUids.toSet(), setOf("a", "b", "c"), mapOf("d" to "same", "e" to "same")))
        assertNull(CombinedCollectionQuorum.capture(five, true, five.participantUids.toSet(), setOf("a", "b", "c"), mapOf("d" to "d-1")))
        assertNull(CombinedCollectionQuorum.capture(five, true, five.participantUids.toSet(), setOf("a", "b", "c"), mapOf("c" to "c-1", "d" to "d-1", "e" to "e-1")))
    }
}
