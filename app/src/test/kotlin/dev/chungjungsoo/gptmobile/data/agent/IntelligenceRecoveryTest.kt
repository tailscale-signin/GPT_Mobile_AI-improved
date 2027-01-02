package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceRows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceRecoveryTest {
    @Test fun progressAndPrivateTextCannotReplaceAnAnswer() {
        for (raw in listOf("<progress_update>Waiting", "<progress_update>Done</progress_update>", "<think>private</think>", "<!-- chat_subject: Title -->")) {
            assertFalse(RoundAnswerPresence.visible(raw))
            val presence = RoundAnswerPresence()
            presence.replace("Original")
            presence.replace(raw)
            presence.finish()
            assertFalse(presence.hasAnswer)
        }
        assertTrue(RoundAnswerPresence.visible("<progress_update>Searching</progress_update>Answer"))
    }

    @Test fun completedTransportCanStillReturnNoEvidence() {
        fun declined(data: String) = IntelligenceRecovery.declinedLookup("lookup", Json.parseToJsonElement(data))
        assertTrue(declined("""{"lookup":{"answer":null,"evidence":null,"refusal_reason":"tool_error"}}"""))
        assertFalse(declined("""{"lookup":{"answer":null,"evidence":["excerpt"],"refusal_reason":"partial"}}"""))
        assertTrue(declined("""{"lookup":{"answer":" ","evidence":[],"refusal_reason":"tool_error"}}"""))
        assertFalse(declined("""{"lookup":{"answer":"partial answer","evidence":[],"refusal_reason":"partial"}}"""))
        assertFalse(declined("""{"lookup":{"answer":null,"evidence":null}}"""))
    }

    @Test fun reviewActionsDoNotGrantReplayOrGuessAtUnknownFailures() {
        assertEquals("INSPECT_SAVED_PROVIDER_ATTEMPT", IntelligenceRecovery.reviewAction("NETWORK_TIMEOUT"))
        assertEquals("UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST", IntelligenceRecovery.reviewAction("REASONING_BUDGET_EXHAUSTED"))
        assertEquals("INSPECT_VERIFICATION_FAILURE", IntelligenceRecovery.reviewAction("GITHUB_TASK_INCOMPLETE"))
        assertEquals("RECONCILE_TOOL_RECEIPTS", IntelligenceRecovery.reviewAction("DISPATCH_OUTCOME_UNKNOWN"))
        assertEquals("REPLAN_REQUEST_BUDGET", IntelligenceRecovery.reviewAction("PROVIDER_PAYLOAD_ERROR"))
        assertTrue(IntelligenceRecovery.guidance("INVALID_ARGUMENTS", false, true)!!.contains("schema"))
        assertEquals("REFRESH_TOOL_CATALOG", IntelligenceRecovery.reviewAction("PROVIDER_PAYLOAD_ERROR", rejectedTool = true))
        assertTrue(IntelligenceRecovery.guidance("tool_use_failed", true, true)!!.startsWith("Reconcile"))
        assertTrue(IntelligenceRecovery.guidance("READ_DEADLINE", false, true)!!.contains("preview"))
        assertNull(IntelligenceRecovery.reviewAction("UNKNOWN"))
    }

    @Test fun reconciliationPreemptsAllFallbacks() {
        for (code in listOf("OUTPUT_LIMIT", "TLS_FAILURE", "GITHUB_PAGINATION_INCOMPLETE", "TOOL_FAILURE")) {
            assertTrue(IntelligenceRecovery.guidance(code, true, true)!!.startsWith("Reconcile"))
        }
        assertTrue(IntelligenceRecovery.guidance("NETWORK_TIMEOUT", false, false)!!.contains("Inspect"))
        assertTrue(IntelligenceRecovery.guidance("NETWORK_TIMEOUT", false, true)!!.contains("different authorized read"))
        assertTrue(IntelligenceRecovery.guidance("OUTPUT_LIMIT", false, true)!!.contains("smaller page"))
        assertNull(IntelligenceRecovery.guidance("INVALID_ARGUMENTS", false, false))
    }

    @Test fun splitRowsRetainExactIdentitiesAndRejectInvalidOrOversizedEvidence() {
        fun normalize(ids: String, key: String = "r") = GitHubAcceptanceRows.normalize(
            Json.parseToJsonElement(
                """[{"requirement_id":"r","groups":[{"role":"tests","receipt_ids":["one"]}]},
                {"requirement_id":"$key","groups":[{"role":"tests","receipt_ids":$ids}]}]"""
            ).jsonArray,
            setOf("r"),
            2
        )
        assertEquals(Json.parseToJsonElement("""{"r":{"tests":["one","two"]}}"""), normalize("""["one","two"]"""))
        for (bad in listOf("[2]", """["two","three"]""", """[""]""", "null")) {
            assertTrue(runCatching { normalize(bad) }.isFailure)
        }
        assertTrue(runCatching { normalize("[]", "other") }.isFailure)
    }
}
