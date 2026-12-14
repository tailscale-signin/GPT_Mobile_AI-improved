package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubCapabilityStateCountsTest {
    @Test fun archivedScopeKeepsThirtySevenVerifiedSeparateFromBlockedAndSixtySevenExcluded() {
        val rows = (1..142).map { number ->
            buildJsonObject {
                put("id", "capability-$number")
                put("required", number <= 75)
                put(
                    "status",
                    if (number <= 37) {
                        "PASSED"
                    } else if (number <= 75) {
                        "BLOCKED"
                    } else {
                        "OUT_OF_SCOPE"
                    }
                )
                put("acceptance_state", if (number <= 37) "PASS" else "BLOCKED")
                put("attempted", if (number <= 37) 1 else 0)
            }
        }
        val summary = GitHubQualificationSummary.capabilityStates(JsonArray(rows))
        assertEquals(JsonPrimitive(142), summary["catalog_rows_available"])
        assertEquals(JsonPrimitive(37), summary["attempted"])
        assertEquals(JsonPrimitive(37), summary["verified"])
        assertEquals(JsonPrimitive(38), summary["prerequisite_blocked"])
        assertEquals(JsonPrimitive(67), summary["policy_skipped"])
        assertEquals(JsonPrimitive(0), summary["execution_failed"])
        assertEquals(JsonPrimitive(false), summary["availability_is_execution_proof"])
    }

    @Test fun preflightRejectionDoesNotCountAsAnExecutedFailure() {
        val row = buildJsonObject {
            put("required", true)
            put("status", "PREFLIGHT_REJECTED")
            put("attempted", 1)
        }
        val summary = GitHubQualificationSummary.capabilityStates(JsonArray(listOf(row)))
        assertEquals(JsonPrimitive(1), summary["attempted"])
        assertEquals(JsonPrimitive(1), summary["prerequisite_blocked"])
        assertEquals(JsonPrimitive(0), summary["execution_failed"])
    }
}
