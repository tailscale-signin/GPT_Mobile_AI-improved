package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDeadlineRecoveryTest {
    private val expired = json("""{"task_outcome":"PARTIAL","original_failure":{"code":"GITHUB_TASK_INCOMPLETE","recovery_action":"RESUME_UNFINISHED_WORK","resume_allowed":true},"recovery_action":"RESUME_UNFINISHED_WORK","execution_ledger":{"recovery":"RESUME_UNFINISHED_WORK","remaining_criteria":1},"stop_reason":{"code":"ACCEPTED_TASK_DEADLINE_REACHED","recovery_action":"AUTHORIZE_NEW_TIME_WINDOW"},"evidence_retention_complete":true}""")

    @Test fun currentDeadlineStopOverridesAnOlderIncompleteTaskContinuation() {
        val decision = GitHubEffectiveRecovery.resolve(expired)
        assertEquals(GitHubEffectiveRecovery.Kind.INSPECT_FAILURE, decision.kind)
        assertEquals("AUTHORIZE_NEW_TIME_WINDOW", decision.action)
        assertFalse(decision.continueWork)
        assertFalse(decision.verificationOnly)

        val retained = GitHubEffectiveRecovery.attach(expired)
        assertEquals(expired["original_failure"], retained["original_failure"])
        assertEquals(expired["stop_reason"], retained["stop_reason"])
        val ledger = retained.getValue("execution_ledger") as JsonObject
        assertEquals(JsonPrimitive(1), ledger["remaining_criteria"])
        assertEquals(JsonPrimitive("RESUME_UNFINISHED_WORK"), ledger["recorded_recovery"])
        assertEquals(JsonPrimitive("AUTHORIZE_NEW_TIME_WINDOW"), ledger["recovery"])
        assertEquals(JsonPrimitive(false), retained["resume_allowed"])
        assertEquals(JsonPrimitive(false), retained["request_replay_allowed"])
        assertEquals(JsonPrimitive("AUTHORIZE_NEW_TIME_WINDOW"), retained["recovery_action"])
    }

    @Test fun deadlineRecoveryDoesNotHideAnUncertainWriteOrChangedAuthority() {
        val uncertain = JsonObject(expired + ("requires_reconciliation" to JsonPrimitive(true)))
        assertEquals(GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME, GitHubEffectiveRecovery.resolve(uncertain).kind)
        assertFalse(GitHubEffectiveRecovery.resolve(uncertain).continueWork)

        val changed = JsonObject(expired + ("task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED")))
        assertEquals(GitHubEffectiveRecovery.Kind.REFRESH_AUTHORITY, GitHubEffectiveRecovery.resolve(changed).kind)
        assertFalse(GitHubEffectiveRecovery.resolve(changed).continueWork)
    }

    @Test fun unrelatedStopTextCannotInventDeadlineExpiration() {
        val incomplete = JsonObject(expired + ("stop_reason" to json("""{"code":"ACCEPTANCE_EVIDENCE_MISSING","detail":"ACCEPTED_TASK_DEADLINE_REACHED"}""")))
        assertTrue(GitHubEffectiveRecovery.resolve(incomplete).continueWork)
        assertEquals("RESUME_UNFINISHED_WORK", GitHubEffectiveRecovery.resolve(incomplete).action)

        val malformed = JsonObject(expired + ("stop_reason" to JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")))
        assertTrue(GitHubEffectiveRecovery.resolve(malformed).continueWork)
    }

    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
}
