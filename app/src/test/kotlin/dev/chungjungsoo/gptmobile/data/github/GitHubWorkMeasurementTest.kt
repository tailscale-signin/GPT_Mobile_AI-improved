package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubWorkMeasurementTest {
    private fun partialVerdict() = buildJsonObject {
        put("task_outcome", "BLOCKED")
        put("completion_verified", false)
        put("response_delivered", true)
        put("evidence_retention_complete", true)
        put(
            "acceptance_ledger",
            buildJsonObject {
                put("schema", "github.acceptance-ledger.v1")
                put("completion_verified", false)
                put(
                    "requirements",
                    JsonArray(
                        (0 until 7).map { index ->
                            buildJsonObject {
                                put("id", "criterion-$index")
                                put("required", true)
                                put("state", if (index < 3) "PASS" else "BLOCKED")
                                put("receipt_ids", JsonArray(if (index < 3) listOf(JsonPrimitive("ev_" + index.toString().padStart(24, '0'))) else emptyList()))
                            }
                        }
                    )
                )
            }
        )
    }

    @Test fun aDurableMemoryWaitKeepsItsPassingReceiptsAndReportsTheActualWaitingResource() {
        for (field in listOf("task_state", "recovery_state")) {
            val report = JsonObject(partialVerdict() + (field to JsonPrimitive("WAITING_FOR_MEMORY")))
            val measured = GitHubWorkMeasurement.from(report)
            assertEquals("WAITING_FOR_MEMORY", measured.state)
            assertEquals(3, measured.passing)
            assertEquals(7, measured.required)
            assertTrue(measured.assessed)
            assertFalse(measured.completed)
            assertEquals(JsonPrimitive("WAITING_FOR_MEMORY"), measured.json()["task_state"])
            assertTrue(GitHubConversationWork(listOf(measured), false).description().contains("1 waiting for memory"))
            assertFalse("resume_allowed" in measured.json())
            assertFalse("request_replay_allowed" in measured.json())
        }
    }

    @Test fun aMemoryWaitRetainedBeforeAnyVerdictIsWaitingWithoutInventingAssessment() {
        val measured = GitHubWorkMeasurement.from(null, "WAITING_FOR_MEMORY")
        assertEquals("WAITING_FOR_MEMORY", measured.state)
        assertEquals(0, measured.passing)
        assertEquals(0, measured.required)
        assertFalse(measured.assessed)
        assertFalse(measured.completed)
    }

    @Test fun anOldMemoryWaitCannotReplaceCancellationInterruptionFailureOrChangedAuthority() {
        val waiting = JsonObject(partialVerdict() + ("task_state" to JsonPrimitive("WAITING_FOR_MEMORY")))
        for (state in listOf("CANCELED", "INTERRUPTED", "FAILED")) {
            val terminal = JsonObject(waiting + ("task_outcome" to JsonPrimitive(state)))
            assertEquals(state, GitHubWorkMeasurement.from(terminal, state).state)
        }
        val changed = JsonObject(waiting + ("task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED")))
        assertEquals("BLOCKED", GitHubWorkMeasurement.from(changed).state)
        assertEquals("BLOCKED", GitHubWorkMeasurement.from(partialVerdict()).state)
    }
}
