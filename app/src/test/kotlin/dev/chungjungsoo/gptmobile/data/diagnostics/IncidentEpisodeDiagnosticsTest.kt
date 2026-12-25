package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentEpisodeDiagnosticsTest {
    @Test fun matchingFailuresFromDifferentInstalledCommitsKeepSeparateRecurrenceGroups() {
        val fields = mapOf("run_id" to "same-run", "call_id" to "same-call")
        val first = IncidentEpisodeDiagnostics.project(fields, "READ_FAILED", "tool_execution", "c".repeat(64), sourceRevision = "a".repeat(40))
        val second = IncidentEpisodeDiagnostics.project(fields, "READ_FAILED", "tool_execution", "c".repeat(64), sourceRevision = "b".repeat(40))
        assertEquals(first["incident_episode_hash"], second["incident_episode_hash"])
        assertNotEquals(first["incident_recurrence_group_hash"], second["incident_recurrence_group_hash"])
        assertTrue(first.keys.all { it in IncidentEpisodeDiagnostics.fields })
        assertFalse(first.containsKey("incident_source_revision"))
        val unknown = IncidentEpisodeDiagnostics.project(fields, "READ_FAILED", "tool_execution", null, sourceRevision = "build153")
        val absent = IncidentEpisodeDiagnostics.project(fields, "READ_FAILED", "tool_execution", null)
        assertEquals(absent["incident_recurrence_group_hash"], unknown["incident_recurrence_group_hash"])
        assertFalse(unknown.containsKey("incident_source_revision"))
        assertNull(IncidentEpisodeDiagnostics.validValue("incident_source_revision", JsonPrimitive("a".repeat(39))))
    }

    @Test fun actualCheckpointProjectionUsesOriginalAttemptAndKeepsCurrentAttemptSeparate() {
        fun receipt(current: String, version: Int = 1) = buildJsonObject {
            put("schema", "gptmobile.observed-outcome.v1")
            put("version", version)
            put("execution_authority", false)
            put("budget_authority", false)
            put("operation_hash", "a".repeat(64))
            put("original_attempt_hash", "b".repeat(64))
            put("attempt_hash", current.repeat(64))
        }
        val original = IncidentEpisodeDiagnostics.project(mapOf("run_id" to "run", "observed_outcome" to receipt("b")), "DISPATCH_OUTCOME_UNKNOWN", "tool_execution", null)
        val refusal = IncidentEpisodeDiagnostics.project(mapOf("run_id" to "run", "observed_outcome" to receipt("c")), "TOOL_RECONCILIATION_REQUIRED", "tool_precheck", null)
        assertEquals(original["incident_episode_hash"], refusal["incident_episode_hash"])
        assertNotEquals(original["incident_attempt_hash"], refusal["incident_attempt_hash"])
        assertEquals("RUN_OPERATION", refusal["incident_episode_basis"])
        assertFalse(refusal.containsKey("dispatched"))
        val future = IncidentEpisodeDiagnostics.project(mapOf("run_id" to "run", "observed_outcome" to receipt("c", 2)), "APP_ERROR", "unknown", null)
        assertEquals("UNAVAILABLE", future["incident_episode_basis"])
        assertFalse(future.containsKey("incident_episode_hash"))
    }

    @Test fun aLaterUnsentAttemptCannotReplaceTheOriginalOperationOrItsProcessObservation() {
        val original = IncidentEpisodeDiagnostics.project(mapOf("run_id" to "run", "call_id" to "original"), "DISPATCH_OUTCOME_UNKNOWN", "tool_execution", "a".repeat(64), "b".repeat(64))
        val next = IncidentEpisodeDiagnostics.project(mapOf("run_id" to "run", "call_id" to "next"), "APP_ERROR", "tool_precheck", "a".repeat(64), "b".repeat(64))
        assertEquals(original["incident_episode_hash"], next["incident_episode_hash"])
        assertNotEquals(original["incident_attempt_hash"], next["incident_attempt_hash"])
        assertNotEquals(original["incident_recurrence_group_hash"], next["incident_recurrence_group_hash"])
        val restored = IncidentEpisodeDiagnostics.project(mapOf("run_id" to "run", "call_id" to "original"), "DISPATCH_OUTCOME_UNKNOWN", "tool_execution", "a".repeat(64), "c".repeat(64))
        assertEquals(original["incident_episode_hash"], restored["incident_episode_hash"])
        assertNotEquals(original["incident_process_session_hash"], restored["incident_process_session_hash"])
        assertFalse(original.values.any { it == "run" || it == "original" })
    }

    @Test fun adjacentCrashesWithoutAnOperationStayUnlinkedEvenWithMatchingSignatures() {
        val first = IncidentEpisodeDiagnostics.project(emptyMap(), "JVM_CRASH", "unknown", null)
        val second = IncidentEpisodeDiagnostics.project(emptyMap(), "JVM_CRASH", "unknown", null)
        assertEquals("UNAVAILABLE", first["incident_episode_basis"])
        assertFalse(first.containsKey("incident_episode_hash"))
        assertFalse(first.containsKey("incident_attempt_hash"))
        assertEquals(first["incident_recurrence_group_hash"], second["incident_recurrence_group_hash"])
        assertFalse(IncidentEpisodeDiagnostics.duplicateEmitterEligible(null, null, null))
        assertFalse(IncidentEpisodeDiagnostics.duplicateEmitterEligible("a".repeat(64), null, null))
        assertTrue(IncidentEpisodeDiagnostics.duplicateEmitterEligible("a".repeat(64), "b".repeat(64), null))
    }

    @Test fun voiceCaptureLinksItsOwnTypedAttemptWithoutComparingModelAndSessionCounters() {
        val common = mapOf("voice_session_id_hash" to "d".repeat(64), "voice_generation" to 6L, "voice_microphone_owner_model_epoch" to 0L, "voice_microphone_owner_capture_attempt" to 1L, "voice_microphone_observation" to "OWNED_CAPTURE")
        val first = IncidentEpisodeDiagnostics.project(common, "VOICE_MICROPHONE_BUSY", "capture_read", null)
        val next = IncidentEpisodeDiagnostics.project(common + ("voice_microphone_owner_capture_attempt" to 2L), "VOICE_MICROPHONE_BUSY", "capture_read", null)
        assertEquals("VOICE_CAPTURE", first["incident_episode_basis"])
        assertNotEquals(first["incident_attempt_hash"], next["incident_attempt_hash"])
        assertEquals(first["incident_recurrence_group_hash"], next["incident_recurrence_group_hash"])
    }

    @Test fun blockedWaiterCannotBorrowTheOwnersCaptureAttempt() {
        val common = mapOf("voice_session_id_hash" to "d".repeat(64), "voice_generation" to 6L, "voice_microphone_observation" to "BLOCKED_ADMISSION", "voice_microphone_waiter_capture_attempt" to 0L)
        for (ownerAttempt in listOf(1L, 2L)) {
            val result = IncidentEpisodeDiagnostics.project(common + ("voice_microphone_owner_capture_attempt" to ownerAttempt), "VOICE_MICROPHONE_BUSY", "capture_start", null)
            assertEquals("UNAVAILABLE", result["incident_episode_basis"])
            assertFalse(result.containsKey("incident_episode_hash"))
            assertFalse(result.containsKey("incident_attempt_hash"))
        }
    }

    @Test fun oversizeIdentifiersAndUntrustedEpisodeProjectionsNeverEnterTheNewObservation() {
        val fields = mapOf("run_id" to "private".repeat(10000), "call_id" to "secret\nvalue", "incident_episode_hash" to "e".repeat(64))
        val result = IncidentEpisodeDiagnostics.project(fields, "APP_ERROR", "unknown", "a".repeat(64))
        assertEquals("UNAVAILABLE", result["incident_episode_basis"])
        assertFalse(result.containsKey("incident_episode_hash"))
        for (key in IncidentEpisodeDiagnostics.fields) {
            assertNull(IncidentEpisodeDiagnostics.validValue(key, JsonPrimitive("private message")))
            assertNull(IncidentEpisodeDiagnostics.validValue(key, JsonPrimitive(true)))
        }
    }
}
