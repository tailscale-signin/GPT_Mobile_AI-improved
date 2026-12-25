package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubDeadlineAdmissionTest {
    @Test fun sameContractTransitionsFromOpenToExpiredAtItsExactDeadline() {
        val contract = buildJsonObject {
            put("accepted_at_ms", 1000)
            put("deadline_at_ms", 61_000)
        }
        val open = GitHubExecutionLimits.admission(contract, 60_999)
        assertEquals(1L, open.remainingMillis)
        assertNull(open.failure())
        val expired = GitHubExecutionLimits.admission(contract, 61_000)
        assertEquals(0L, expired.remainingMillis)
        val failure = requireNotNull(expired.failure())
        assertEquals(JsonPrimitive("ADMISSION"), failure.failureDetails?.get("task_deadline_check"))
        assertEquals(JsonPrimitive("AUTHORIZE_NEW_TIME_WINDOW"), failure.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("resume_allowed"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("resume_requires_time_grant"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("remaining_tool_calls_preserved"))
    }

    @Test fun expiredActiveClockDoesNotClaimThatUserDecisionWaitsCounted() {
        val timing = buildJsonObject {
            put("task_deadline_observation", "WINDOW_EXPIRED")
            put("task_deadline_clock", "ACTIVE_EXCLUDING_USER_CHOICES")
        }
        val admission = GitHubExecutionLimits.Admission("WINDOW_EXPIRED", 0L, timing, true)
        val details = requireNotNull(admission.failure()?.failureDetails)
        assertEquals(JsonPrimitive(false), details["time_window_counts_waits"])
        assertEquals(JsonPrimitive(true), details["resume_requires_time_grant"])
        assertEquals(JsonPrimitive(false), details["dispatched"])
    }

    @Test fun missingOrMalformedAcceptedTimestampCannotBecomeAnUnlimitedContract() {
        val invalid = listOf(
            buildJsonObject {},
            buildJsonObject { put("accepted_at_ms", "1000") },
            buildJsonObject { put("accepted_at_ms", -1) },
            buildJsonObject { put("accepted_at_ms", 2001) }
        )
        for (contract in invalid) {
            val blocked = GitHubExecutionLimits.admission(contract, 2000)
            assertEquals(0L, blocked.remainingMillis)
            assertEquals("TIMING_UNAVAILABLE", blocked.observation)
            assertEquals("GITHUB_TASK_IDENTITY_CHANGED", blocked.failure()?.errorCode)
        }
        val optional = GitHubExecutionLimits.admission(invalid.first(), 2000, contractRequired = false)
        assertNull(optional.remainingMillis)
        assertNull(optional.failure())
    }

    @Test fun explicitContinuationDurationAcceptsEquivalentUnitsWithoutChangingAuthorityLimits() {
        for (request in listOf("Continue for 2 minutes", "Resume for 120 seconds", "Please continue for another 2 minutes.")) {
            assertEquals(120_000L, GitHubExecutionLimits.renewedDuration(request))
        }
        assertEquals(60_000L, GitHubExecutionLimits.renewedDuration("Continue for 60 seconds"))
        assertEquals(86_400_000L, GitHubExecutionLimits.renewedDuration("Resume for 86400 seconds"))
        assertEquals(86_400_000L, GitHubExecutionLimits.renewedDuration("Continue for 24 hours"))
        for (request in listOf("Continue", "Continue for 59 seconds", "Continue for 86401 seconds", "Continue for 25 hours", "Continue for 2 minutes and merge", "Can you continue for 2 minutes?")) {
            assertNull(GitHubExecutionLimits.renewedDuration(request))
        }
    }

    @Test fun unavailableOrInvalidAcceptedClockNeverBecomesAnUnboundedWindow() {
        val malformed = buildJsonObject {
            put("accepted_at_ms", 1000)
            put("deadline_at_ms", "61000")
        }
        for (contract in listOf(null, malformed)) {
            val blocked = GitHubExecutionLimits.admission(contract, 2000)
            assertEquals(0L, blocked.remainingMillis)
            assertEquals("GITHUB_TASK_IDENTITY_CHANGED", blocked.failure()?.errorCode)
        }
        val unbounded = GitHubExecutionLimits.admission(buildJsonObject { put("accepted_at_ms", 1000) }, 2000)
        assertNull(unbounded.remainingMillis)
        assertNull(unbounded.failure())
    }
}
