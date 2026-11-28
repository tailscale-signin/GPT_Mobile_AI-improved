package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeVoiceDiagnosticClassificationTest {
    @Test fun exportedPreparationOutcomesCountOnePhysicalFailureAndNoExpectedCancellation() {
        val tracker = DiagnosticIncidentTracker()
        val events = listOf(
            "speech_preparation_start · operationId=preparation-1",
            "speech_preparation_outcome · operationId=preparation-1 · outcome=FAILED · cleanupPending=false",
            "speech_preparation_outcome · operationId=preparation-1 · outcome=FAILED · cleanupPending=false",
            "speech_preparation_outcome · operationId=preparation-2 · outcome=CANCELLED · cleanupPending=false"
        )
        val exported = events.mapIndexed { index, event ->
            val line = "2026-11-28T18:00:00Z I/VoiceEngine: $event"
            val association = tracker.accept(line, "event-$index", null)
            Json.parseToJsonElement(structuredDiagnosticLine(line, incidentId = association.id, incidentRoot = association.first)).jsonObject
        }
        assertEquals(1, exported.count { it["countAsIssue"] == JsonPrimitive(true) })
        assertEquals(exported[1]["incidentId"], exported[2]["incidentId"])
        assertEquals(JsonPrimitive(false), exported.last()["observedFailure"])
        val retired = structuredDiagnosticEventMessage("recognition_capture_release_unconfirmed", mapOf("cancelled" to true, "incidentId" to "capture-1"))
        val capture = Json.parseToJsonElement(structuredDiagnosticLine("2026-11-28T18:00:00Z I/VoiceEngine: $retired")).jsonObject
        assertEquals(JsonPrimitive(true), capture["countAsIssue"])
    }

    @Test fun typedPreparationOutcomesSeparateExpectedCancellationFromUnconfirmedRetirement() {
        assertFalse(classifyDiagnostic("I", "VoiceEngine", "speech_preparation_outcome · outcome=CANCELLED · cleanupPending=false").actionable)
        assertFalse(classifyDiagnostic("I", "VoiceEngine", "speech_preparation_outcome · outcome=READY · cleanupPending=false · executionQualification=NOT_OBSERVED").actionable)
        assertTrue(classifyDiagnostic("W", "VoiceEngine", "speech_preparation_outcome · outcome=CANCELLED · cleanupPending=true").actionable)
        assertTrue(classifyDiagnostic("W", "VoiceEngine", "speech_preparation_outcome · outcome=FAILED · cleanupPending=false").actionable)
        assertTrue(classifyDiagnostic("I", "VoiceEngine", "recognition_capture_release_unconfirmed · cancelled=true").actionable)
        assertTrue(classifyDiagnostic("I", "VoiceEngine", "recognition_failure · failureCode=MICROPHONE_READ_FAILED · cancelled=false").actionable)
    }

    @Test fun optInNetworkHeadersAreSupplementalEvidenceAndDoNotCreateASecondFailureRoot() {
        assertFalse(classifyDiagnostic("W", "NetworkHeaders", "HTTP 503 request failed").actionable)
        assertTrue(classifyDiagnostic("W", "Network", "HTTP 503 request failed").actionable)
        assertEquals("critical", classifyDiagnostic("F", "NetworkHeaders", "fatal exception").severity)
    }

    @Test fun unavailablePronunciationAndLexiconAreActionablePlaybackFailures() {
        for (reason in listOf("pronunciation_unavailable", "lexicon_unavailable")) {
            val failure = classifyDiagnostic("I", "VoiceTiming", "kokoro_terminal · reason=$reason · knownWords=4 · unknownWords=1")
            assertEquals("voice_playback_failure", failure.category)
            assertTrue(failure.actionable)
        }
        assertFalse(classifyDiagnostic("I", "VoiceTiming", "kokoro_terminal · reason=complete · unknownWords=0").actionable)
    }

    @Test fun codecServiceMessageDoesNotConcealResourceOrPlaybackFailures() {
        assertFalse(classifyDiagnostic("E", "Android", "E/MediaCodec(2623): Media Quality Service not found.").actionable)
        assertTrue(classifyDiagnostic("E", "Android", "E/MediaCodec(2623): Codec start failed.").actionable)
        assertFalse(classifyDiagnostic("E", "Android", "E/mobile.improved(2623): Failed to query component interface for required system resources: 6").actionable)
    }

    @Test fun documentedSherpaHeaderAndCompleteTypedDumpsAreConfigurationRatherThanFailures() {
        // k2-fsa/sherpa-onnx jni/offline-tts.cc emits config:\n%s through LOGE.
        val records = listOf(
            "config:",
            "OfflineTtsConfig(model=OfflineTtsModelConfig(kokoro=OfflineTtsKokoroModelConfig(model=\"model.onnx\", voices=\"voices.bin\")))",
            "config:\nOfflineTtsConfig(model=OfflineTtsModelConfig(provider=\"cpu\"))",
            "OfflineTtsKokoroModelConfig(model=\"path with (balanced).onnx\")"
        )
        for (record in records) {
            val result = classifyDiagnostic("E", "Android", "eventId=record-1 · monoNs=42 · E/sherpa-onnx(123): $record")
            assertEquals("native_voice_configuration", result.category)
            assertFalse(result.actionable)
        }
    }

    @Test fun configurationNamesCannotDowngradeRealFailuresOrUnrecognizedFragments() {
        for (record in listOf(
            "Errors found in config!",
            "Failed to load OfflineTtsConfig(model=missing)",
            "OfflineTtsConfig(model=missing) failed validation",
            "OfflineTtsConfig(model=missing)\nFailed to allocate 4096 bytes",
            "OfflineTtsConfig(model=OfflineTtsModelConfig(",
            "config: model validation failed",
            "Unsupported native configuration header"
        )) {
            assertTrue(record, classifyDiagnostic("E", "Android", "E/sherpa-onnx(123): $record").actionable)
        }
        assertTrue(classifyDiagnostic("E", "Android", "E/OtherNative(123): OfflineTtsConfig(model=\"cpu\")").actionable)
        assertEquals("critical", classifyDiagnostic("F", "Android", "F/sherpa-onnx(123): OfflineTtsConfig(model=\"cpu\")").severity)
        assertEquals("critical", classifyDiagnostic("E", "AppCrash", "OfflineTtsConfig(model=\"cpu\")").severity)
    }

    @Test fun typedMoonshineCaptureFailureCleanupAndCancellationRemainDistinct() {
        val failure = classifyDiagnostic("W", "VoiceEngine", "MOONSHINE_FAILURE · failureCode=MICROPHONE_CAPTURE_FAILED · cancelled=false")
        assertEquals("voice_capture_or_recognition_failure", failure.category)
        assertTrue(failure.actionable)
        for (record in listOf("MOONSHINE_RELEASED · failureCode=NONE", "MOONSHINE_DECODER_CLOSE · cancelled=false", "MOONSHINE_FAILURE · failureCode=NONE · cancelled=true")) {
            assertEquals("native_voice_cleanup", classifyDiagnostic("I", "VoiceEngine", record).category)
            assertFalse(classifyDiagnostic("I", "VoiceEngine", record).actionable)
        }
        val success = classifyDiagnostic("E", "Android", "E/MoonshineJni(123): Transcription error: 0")
        val failureCode = classifyDiagnostic("E", "Android", "E/MoonshineJni(123): Transcription error: -4")
        assertEquals("native_transcription_success", success.category)
        assertEquals(0, success.nativeReturnCode)
        assertEquals("native_operation_failure", failureCode.category)
        assertEquals(-4, failureCode.nativeReturnCode)
    }

    @Test fun encryptedDatabaseWaitsAreSeparatedFromGenericFrameworkWarnings() {
        val result = classifyDiagnostic("W", "Android", "W/SQLiteConnectionPool: database is locked; connection pool wait exceeded")
        assertEquals("encrypted_database_stall", result.category)
        assertTrue(result.actionable)
    }
}
