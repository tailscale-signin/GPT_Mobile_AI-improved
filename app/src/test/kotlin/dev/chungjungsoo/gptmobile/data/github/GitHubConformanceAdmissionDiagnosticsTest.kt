package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubConformanceAdmissionDiagnosticsTest {
    @Test fun selectedActionKeepsItsIdentityAndReasonWithoutExportingArguments() {
        val snapshot = buildJsonObject {
            put("schema", "github.conformance-admission.v1")
            put("plan_current", true)
            put("remaining_tool_calls_known", true)
            put("remaining_tool_calls", 3)
            put("verification_reserve", 2)
            put("cleanup_reserve", 0)
            put("all_remaining_lanes_blocked", false)
            put("selection_reason", "WORKFLOW_JOB_PREREQUISITE")
            put(
                "selected_next_call",
                buildJsonObject {
                    put("tool", "github_ci__private-connection")
                    put(
                        "arguments",
                        buildJsonObject {
                            put("run_id", "private-run")
                            put("action", "jobs")
                        }
                    )
                }
            )
            put("receipt_set_digest", "a".repeat(64))
            put("readiness_is_execution_proof", false)
        }
        val result = requireNotNull(GitHubConformanceAdmissionDiagnostics.project(snapshot))
        assertEquals(JsonPrimitive(3), result["remaining_tool_calls"])
        assertEquals(JsonPrimitive(2), result["verification_reserve"])
        assertEquals(JsonPrimitive("WORKFLOW_JOB_PREREQUISITE"), result["selection_reason"])
        assertEquals(JsonPrimitive(false), result["all_remaining_lanes_blocked"])
        assertTrue((result["selected_call_sha256"] as JsonPrimitive).content.matches(Regex("[a-f0-9]{64}")))
        assertFalse(result.toString().contains("private"))
        assertFalse(result.containsKey("selected_next_call"))
        assertEquals(result, GitHubConformanceAdmissionDiagnostics.retained(result))
        assertNull(GitHubConformanceAdmissionDiagnostics.retained(kotlinx.serialization.json.JsonObject(result + ("selected_next_call" to snapshot.getValue("selected_next_call")))))
        assertNull(GitHubConformanceAdmissionDiagnostics.retained(kotlinx.serialization.json.JsonObject(result + ("readiness_is_execution_proof" to JsonPrimitive(true)))))
    }

    @Test fun unknownBudgetAndObsoletePlanDoNotBecomeZeroOrCurrentAdmission() {
        val result = requireNotNull(
            GitHubConformanceAdmissionDiagnostics.project(
                buildJsonObject {
                    put("schema", "github.conformance-admission.v1")
                    put("remaining_tool_calls_known", false)
                    put("remaining_tool_calls", 0)
                    put("plan_current", false)
                    put("all_remaining_lanes_blocked", JsonNull)
                    put("selection_reason", "READY_ACTION")
                    put("selected_next_call", buildJsonObject { put("tool", "github_read") })
                }
            )
        )
        assertNull(result["remaining_tool_calls"])
        assertNull(result["all_remaining_lanes_blocked"])
        assertNull(result["selection_reason"])
        assertNull(result["selected_call_sha256"])
    }
}
