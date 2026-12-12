package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticMemoryWaitTest {
    @Test fun blockedRecoveryRetainsItsActualReasonEvenWhenTheOldWaitModeOrScopeWasInvalid() {
        val blocked = JsonObject(
            saved() + mapOf(
                "mode" to JsonPrimitive("INITIAL"),
                "recoveryFailure" to buildJsonObject {
                    put("failure_origin", "LOCAL_RESOURCE")
                    put("code", "LOCAL_MEMORY_RESUME_BLOCKED")
                    put("failed_stage", "tool_replay")
                    put("memory_resume_reason", "WAIT_MODE_CHANGED")
                    put("observed_headroom_bytes", 99)
                    put("private_failure", "must not enter the projection")
                }
            )
        )
        val result = requireNotNull(DiagnosticMemoryWait.project("run", 7, "BLOCKED", "invalid-old-scope", blocked, "LOCAL_MEMORY_RESUME_BLOCKED"))
        assertEquals(JsonPrimitive("LOCAL_MEMORY_RESUME_BLOCKED"), result["failure_code"])
        assertEquals(JsonPrimitive("BLOCKED"), result["task_state"])
        assertEquals(JsonPrimitive("WAIT_MODE_CHANGED"), result["memory_resume_reason"])
        assertEquals(JsonPrimitive("REVIEW_SAVED_RECOVERY"), result["next_action"])
        assertEquals(JsonPrimitive(false), result["request_replay_allowed"])
        assertFalse(result.containsKey("observed_headroom_bytes"))
        assertFalse(result.toString().contains("private"))
        assertNull(DiagnosticMemoryWait.project("run", 8, "BLOCKED", "invalid-old-scope", blocked, "LOCAL_MEMORY_RESUME_BLOCKED"))
        assertNull(DiagnosticMemoryWait.project("run", 7, "BLOCKED", "invalid-old-scope", blocked, "DIFFERENT_FAILURE"))
        assertNull(DiagnosticMemoryWait.project("run", 7, "RUNNING", "invalid-old-scope", blocked, "LOCAL_MEMORY_RESUME_BLOCKED"))
    }

    @Test fun retainedWaitKeepsOnlyMeasuredLocalFieldsWithoutInferringProviderDispatch() {
        val result = requireNotNull(project(saved()))
        assertEquals(JsonPrimitive("JAVA_HEAP_WORK_DEFERRED"), result["failure_code"])
        assertEquals(JsonPrimitive("WAITING_MEMORY"), result["task_state"])
        assertEquals(JsonPrimitive("LOCAL_RESOURCE"), result["failure_origin"])
        assertEquals(JsonPrimitive("tool_replay"), result["failed_stage"])
        assertEquals(JsonPrimitive(1024), result["observed_headroom_bytes"])
        assertEquals(JsonPrimitive(256), result["reserved_bytes"])
        assertEquals(JsonPrimitive(1000), result["memory_wait_created_at_millis"])
        assertEquals(JsonPrimitive(30000), result["memory_wait_deadline_millis"])
        assertEquals(JsonPrimitive(false), result["request_replay_allowed"])
        assertFalse(result.containsKey("dispatched"))
        assertFalse(result.containsKey("http_request_dispatched"))
        assertFalse(result.toString().contains("private"))
        val changedRecovery = JsonObject(
            saved() + (
                "recoveryFailure" to buildJsonObject {
                    put("failure_origin", "LOCAL_RESOURCE")
                    put("failed_stage", "older_operation")
                    put("reserved_bytes", 999)
                }
                )
        )
        assertFalse(requireNotNull(project(changedRecovery)).containsKey("reserved_bytes"))
    }

    @Test fun cacheEvictionObservationRequiresMatchingCauseAndExactNumericMeasurement() {
        val source = saved()
        val cause = source.getValue("recoveryFailure") as JsonObject
        val observation = HeapEvictionObservation(2, 500, 100, 120).json()
        fun withCause(value: JsonObject) = JsonObject(source + ("recoveryFailure" to value))
        val recorded = JsonObject(cause + ("optional_cache_eviction" to observation))
        assertEquals(observation, requireNotNull(project(withCause(recorded)))["optional_cache_eviction"])
        val wrongCause = JsonObject(recorded + ("code" to JsonPrimitive("OTHER_FAILURE")))
        assertFalse(requireNotNull(project(withCause(wrongCause))).containsKey("optional_cache_eviction"))
        assertFalse(requireNotNull(project(withCause(wrongCause))).containsKey("reserved_bytes"))
        for ((key, invalid) in listOf(
            "owners_visited" to JsonPrimitive(0),
            "estimated_released_bytes" to JsonPrimitive("500"),
            "observed_java_headroom_delta_bytes" to JsonPrimitive(500),
            "java_headroom_before_bytes" to JsonPrimitive(-1),
            "attribution" to JsonPrimitive("EXCLUSIVE")
        )) {
            val tampered = JsonObject(observation + (key to invalid))
            val result = requireNotNull(project(withCause(JsonObject(cause + ("optional_cache_eviction" to tampered)))))
            assertFalse(result.containsKey("optional_cache_eviction"))
        }
        val extra = JsonObject(observation + ("private_value" to JsonPrimitive("do not export")))
        val projected = requireNotNull(project(withCause(JsonObject(cause + ("optional_cache_eviction" to extra)))))
        assertEquals(observation, projected["optional_cache_eviction"])
    }

    @Test fun completedOrClaimedRunsAndWrongScopeNeverAppearAsWaitingForMemory() {
        for (status in listOf("RUNNING", "QUEUED", "COMPLETED", "FAILED", "WAITING_PROVIDER_LIMIT")) {
            assertNull(DiagnosticMemoryWait.project("run", 7, status, "local-memory:run", saved()))
        }
        assertNull(DiagnosticMemoryWait.project("run", 7, "WAITING_MEMORY", "local-memory:other-run", saved()))
        assertNull(DiagnosticMemoryWait.project("run", 8, "WAITING_MEMORY", "local-memory:run", saved()))
        assertNull(project(JsonObject(saved() + ("decision" to buildJsonObject { put("retryAt", 30000) }))))
        assertNull(project(JsonObject(saved() + ("mode" to JsonPrimitive("INITIAL")))))
    }

    @Test fun malformedCountersAndMissingMemoryCauseDoNotAcquireDiagnosticAuthority() {
        val source = saved()
        val memory = source.getValue("localMemory") as JsonObject
        for ((key, value) in listOf(
            "requiredHeadroomBytes" to JsonPrimitive(-1),
            "estimatedAllocationBytes" to JsonPrimitive(0),
            "observedHeadroomBytes" to JsonPrimitive("1024"),
            "createdAtMillis" to JsonPrimitive(-1),
            "taskDeadlineMillis" to JsonPrimitive(999),
            "attempts" to JsonPrimitive(9),
            "operation" to JsonPrimitive("private argument text")
        )) {
            assertNull(project(JsonObject(source + ("localMemory" to JsonObject(memory + (key to value))))))
        }
        assertNull(project(JsonObject(source - "localMemory")))
    }

    private fun project(saved: JsonObject): JsonObject? = DiagnosticMemoryWait.project("run", 7, "WAITING_MEMORY", "local-memory:run", saved)

    private fun saved() = buildJsonObject {
        put("chatId", 7)
        put("mode", "LOCAL_MEMORY")
        put("decision", JsonNull)
        put("private_platform_token", "private fixture")
        put(
            "localMemory",
            buildJsonObject {
                put("operation", "tool_replay")
                put("requiredHeadroomBytes", 16 * 1024 * 1024)
                put("estimatedAllocationBytes", 1024 * 1024)
                put("observedHeadroomBytes", 1024)
                put("createdAtMillis", 1000)
                put("taskDeadlineMillis", 30000)
                put("attempts", 2)
                put("authority", buildJsonObject { put("private_binding", "private fixture") })
            }
        )
        put(
            "recoveryFailure",
            buildJsonObject {
                put("failure_origin", "LOCAL_RESOURCE")
                put("code", "JAVA_HEAP_WORK_DEFERRED")
                put("failed_stage", "tool_replay")
                put("required_headroom_bytes", 16 * 1024 * 1024)
                put("estimated_allocation_bytes", 1024 * 1024)
                put("observed_headroom_bytes", 1024)
                put("reserved_bytes", 256)
            }
        )
    }
}
