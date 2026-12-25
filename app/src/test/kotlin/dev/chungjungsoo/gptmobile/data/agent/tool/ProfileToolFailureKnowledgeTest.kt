package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileToolFailureKnowledgeTest {
    private val now = 1_000_000L
    private fun observation(error: String?, action: String? = "jobs", at: Long = now - 1, fingerprint: String = "schema", version: Int = 1, sequence: Long = 0) =
        ProfileToolFailureKnowledge.Observation(fingerprint, action, error, at, version, sequence)

    @Test fun changedSchemasOldPoliciesExpiredAndFutureEventsCannotTeachCurrentCalls() {
        val rows = listOf(
            observation("INVALID_ARGUMENTS", fingerprint = "old-schema"),
            observation("INVALID_ARGUMENTS", version = 0),
            observation("INVALID_ARGUMENTS", at = now - ProfileToolFailureKnowledge.MAX_AGE_MS),
            observation("INVALID_ARGUMENTS", at = now + 1),
            observation("secret provider text")
        )
        assertTrue(ProfileToolFailureKnowledge.lessons(rows, setOf("schema"), now).isEmpty())
    }

    @Test fun onlyALaterSuccessOfTheSameActionClearsItsFailure() {
        val failed = observation("INVALID_ARGUMENTS", at = now - 10)
        val otherSuccess = observation(null, action = "logs")
        assertEquals(1, ProfileToolFailureKnowledge.lessons(listOf(failed, otherSuccess), setOf("schema"), now).size)
        assertTrue(ProfileToolFailureKnowledge.lessons(listOf(failed, observation(null)), setOf("schema"), now).isEmpty())
    }

    @Test fun sameMillisecondOutcomesUseDurableSequenceAndUnknownOrderStaysConservative() {
        val rows = listOf(observation(null, sequence = 2), observation("INVALID_ARGUMENTS", sequence = 3))
        assertEquals(1, ProfileToolFailureKnowledge.lessons(rows, setOf("schema"), now).size)
        assertTrue(ProfileToolFailureKnowledge.lessons(rows + observation(null, sequence = 4), setOf("schema"), now).isEmpty())
        assertEquals(1, ProfileToolFailureKnowledge.lessons(listOf(observation(null), observation("INVALID_ARGUMENTS")), setOf("schema"), now).size)
    }

    @Test fun unknownDispatchAlwaysSuggestsReconciliationAndNeverGrantsAuthority() {
        for (error in listOf("TIMEOUT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH", "GATEWAY_OUTCOME_UNKNOWN")) {
            val lesson = ProfileToolFailureKnowledge.lessons(listOf(observation(error)), setOf("schema"), now).single()
            assertEquals(ProfileToolFailureKnowledge.Remedy.RECONCILE_OUTCOME, lesson.remedy)
            assertEquals("false", lesson.receipt(now).getValue("execution_authority").toString())
            assertFalse(lesson.receipt(now).containsKey("arguments"))
        }
        assertNull(ProfileToolFailureKnowledge.remedy("arbitrary model repair"))
    }

    @Test fun missingCatalogAndBlockedConnectionAdviseDistinctRecoveryWithoutGrantingAccess() {
        for ((error, expected) in listOf(
            "MCP_DISCOVERY_REQUIRED" to ProfileToolFailureKnowledge.Remedy.REFRESH_CONTRACT,
            "MCP_CONNECTION_UNAVAILABLE" to ProfileToolFailureKnowledge.Remedy.CHECK_AUTHORITY,
            "MCP_BACKOFF_ACTIVE" to ProfileToolFailureKnowledge.Remedy.WAIT_FOR_CAPACITY
        )) {
            val lesson = ProfileToolFailureKnowledge.lessons(listOf(observation(error)), setOf("schema"), now).single()
            assertEquals(expected, lesson.remedy)
            assertEquals("false", lesson.receipt(now).getValue("execution_authority").toString())
        }
    }

    @Test fun lessonCountIsBoundedAndCorrectionsRemainActionSpecific() {
        val lessons = ProfileToolFailureKnowledge.lessons((1..80).map { observation("INVALID_ARGUMENTS", action = "action_$it") }, setOf("schema"), now)
        assertEquals(32, lessons.size)
        assertTrue(lessons.all { it.failures == 1 })
    }

    @Test fun profileQualificationSeparatesUntestedStaleFailedAndToolOnlyEvidence() {
        fun state(health: ProfileToolHealth?, available: Boolean = true) = ProfileOperationalQualification.evaluate(available, health, now)
        assertEquals(ProfileOperationalQualification.State.UNTESTED, state(null).state)
        assertEquals(ProfileOperationalQualification.State.UNAVAILABLE, state(null, false).state)
        val success = ProfileToolHealth(3, 0, now - 1, null, lastSuccessAt = now - 1)
        assertEquals(ProfileOperationalQualification.State.OBSERVED_RELIABLE, state(success).state)
        assertEquals("false", state(success).receipt().getValue("engineering_workflow_qualified").toString())
        assertEquals(ProfileOperationalQualification.State.STALE, state(success.copy(lastAt = now + 1)).state)
        assertEquals(ProfileOperationalQualification.State.STALE, state(success.copy(lastAt = now - ProfileToolFailureKnowledge.MAX_AGE_MS)).state)
        val failed = success.copy(failures = 2, consecutiveFailures = 2)
        assertFalse(state(failed).automaticRecoveryEligible)
        assertFalse(ProfileOperationalQualification.Result(ProfileOperationalQualification.State.EVIDENCE_UNAVAILABLE, 0, 0, null).automaticRecoveryEligible)
        assertTrue(state(null).automaticRecoveryEligible) // An explicit configured choice remains allowed; unknown is not qualified.
    }
}
