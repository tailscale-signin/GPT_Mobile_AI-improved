package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceExecutionDiagnosticsTest {
    @Test fun captureRecoveryKeepsTypedCounterNamespacesAndClosedCauses() {
        val fields = mapOf(
            "voice_microphone_owner_session_generation" to JsonPrimitive(6),
            "voice_microphone_owner_model_epoch" to JsonPrimitive(0),
            "voice_microphone_owner_capture_attempt" to JsonPrimitive(1),
            "voice_microphone_waiter_session_generation" to JsonPrimitive(8),
            "voice_microphone_waiter_model_epoch" to JsonPrimitive(1),
            "voice_microphone_waiter_capture_attempt" to JsonPrimitive(1),
            "voice_microphone_generation_namespace" to JsonPrimitive("CAPTURE_IDENTITY_V1"),
            "voice_capture_failure_cause" to JsonPrimitive("INPUT_POLICY_SILENCED"),
            "voice_capture_recovery" to JsonPrimitive("WAIT_FOR_INPUT_CHANGE")
        )
        assertEquals(VoiceExecutionDiagnostics.captureRecoveryFields, fields.keys)
        for ((field, value) in fields) {
            assertEquals(value, VoiceExecutionDiagnostics.validValue(field, value))
            for (invalid in listOf(JsonPrimitive(true), JsonPrimitive(-1), JsonPrimitive("private speech or account"))) {
                assertNull(VoiceExecutionDiagnostics.validValue(field, invalid))
            }
        }
    }

    @Test fun portugueseIdentityRequiresItsOwnReceiverAndRejectsFreeText() {
        val fields = listOf("voice_selected_backend", "voice_effective_provider", "voice_fallback_source", "voice_failure_requested_backend")
        for (field in fields) {
            val value = JsonPrimitive("PORTUGUESE_CPU")
            assertEquals(value, VoiceExecutionDiagnostics.validValue(field, value))
            assertTrue(VoiceExecutionDiagnostics.requiresPortugueseSupport(mapOf(field to value)))
            assertFalse(VoiceExecutionDiagnostics.requiresStreamingBackendSupport(mapOf(field to value)))
            assertNull(VoiceExecutionDiagnostics.validValue(field, JsonPrimitive("PORTUGUESE_CPU_private_speech")))
        }
        assertTrue(VoiceExecutionDiagnostics.requiresPortugueseSupport(mapOf("voice_engine" to JsonPrimitive("PORTUGUESE"))))
        assertFalse(VoiceExecutionDiagnostics.requiresPortugueseSupport(mapOf("private_text" to JsonPrimitive("PORTUGUESE_CPU"))))
        assertFalse(VoiceExecutionDiagnostics.requiresPortugueseSupport(mapOf("voice_effective_provider" to JsonPrimitive("tiny-voca-portuguese-cpu"))))
        assertFalse(VoiceExecutionDiagnostics.requiresPortugueseSupport(emptyMap()))
    }

    @Test fun recognitionAndLeaseEvidenceRejectsRawIdentityFreeTextAndInventedResetSources() {
        val accepted = mapOf(
            "voice_recognition_platform_code" to JsonPrimitive(10),
            "voice_recognition_phase" to JsonPrimitive("SUPPORT_CHECK"),
            "voice_recognition_classification" to JsonPrimitive("SERVICE_START_OR_LIMIT"),
            "voice_recognition_confidence" to JsonPrimitive("CAUSE_UNCONFIRMED"),
            "voice_recognition_reset_origin" to JsonPrimitive("NOT_SUPPLIED"),
            "voice_microphone_owner_kind" to JsonPrimitive("INTERRUPTION_MONITOR"),
            "voice_microphone_owner_hash" to JsonPrimitive("a".repeat(64)),
            "voice_microphone_waiter_hash" to JsonPrimitive("b".repeat(64)),
            "voice_microphone_lease_generation" to JsonPrimitive(9),
            "voice_microphone_owner_generation" to JsonPrimitive(3),
            "voice_microphone_waiter_generation" to JsonPrimitive(4),
            "voice_microphone_held_ms" to JsonPrimitive(600_000),
            "voice_microphone_release_state" to JsonPrimitive("RELEASE_UNCONFIRMED"),
            "voice_microphone_observation" to JsonPrimitive("BLOCKED_ADMISSION"),
            "voice_microphone_prerequisite" to JsonPrimitive("OWNER_RELEASE_CONFIRMED")
        )
        assertEquals(VoiceExecutionDiagnostics.recognitionLifecycleFields, accepted.keys)
        for ((field, value) in accepted) {
            assertEquals(value, VoiceExecutionDiagnostics.validValue(field, value))
            assertNull(VoiceExecutionDiagnostics.validValue(field, JsonPrimitive("private speech or session identity")))
            assertNull(VoiceExecutionDiagnostics.validValue(field, JsonPrimitive(true)))
        }
        assertNull(VoiceExecutionDiagnostics.validValue("voice_microphone_held_ms", JsonPrimitive(600_001)))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_microphone_owner_generation", JsonPrimitive(-1)))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_recognition_platform_code", JsonPrimitive(256)))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_recognition_reset_origin", JsonPrimitive("PROVIDER_RESET")))
    }

    @Test fun fallbackCauseCapabilityAndHashesAreStrictlyBounded() {
        assertTrue(VoiceExecutionDiagnostics.requiresFallbackCauseSupport(mapOf("voice_playback_failure" to JsonPrimitive("SERVICE_FAILED")), emptyList()))
        assertFalse(VoiceExecutionDiagnostics.requiresFallbackCauseSupport(mapOf("voice_playback_failure" to JsonPrimitive("SYNTHESIS_FAILED")), emptyList()))
        assertTrue(VoiceExecutionDiagnostics.requiresFallbackCauseSupport(emptyMap(), listOf("voice_fallback_terminal_failure")))
        for (field in VoiceExecutionDiagnostics.causeHashes) {
            assertEquals(JsonPrimitive("a".repeat(64)), VoiceExecutionDiagnostics.validValue(field, JsonPrimitive("a".repeat(64))))
            assertNull(VoiceExecutionDiagnostics.validValue(field, JsonPrimitive("private exception text")))
        }
        for (code in -9..-1) assertEquals(JsonPrimitive(code), VoiceExecutionDiagnostics.validValue("voice_system_error_code", JsonPrimitive(code)))
        for (invalid in listOf(JsonPrimitive("-4"), JsonPrimitive(-10), JsonPrimitive(0), JsonPrimitive(true))) {
            assertNull(VoiceExecutionDiagnostics.validValue("voice_system_error_code", invalid))
        }
    }

    @Test fun streamingCapabilityIsRequiredOnlyForNewClosedValuesInTheirOwnFields() {
        val additions = mapOf(
            "voice_engine" to setOf("MEDIAPIPE", "COMPILED_POCKET"),
            "voice_selected_backend" to setOf("LITERT_KOKORO_CPU", "LITERT_KOKORO_GPU", "LITERT_KOKORO_NPU", "LITERT_KOKORO_GPU_OPTIMIZED", "LITERT_KOKORO_SM8750", "PHONON_CPU", "POCKET_CPU", "POCKET_GPU", "POCKET_NPU", "POCKET_MULTILINGUAL_CPU"),
            "voice_fallback_source" to setOf("LITERT_KOKORO", "PHONON", "POCKET")
        )
        for ((field, choices) in additions) {
            for (value in choices) {
                assertTrue(VoiceExecutionDiagnostics.requiresStreamingBackendSupport(mapOf(field to JsonPrimitive(value))))
                for (unrelated in listOf("voice_effective_provider", "voice_fallback_target", "private_value")) {
                    assertFalse(VoiceExecutionDiagnostics.requiresStreamingBackendSupport(mapOf(unrelated to JsonPrimitive(value))))
                }
            }
            for (invalid in listOf(JsonPrimitive("private speech or request-id"), JsonPrimitive(1), JsonPrimitive(true), JsonNull, JsonArray(emptyList()), JsonObject(emptyMap()))) {
                assertFalse(VoiceExecutionDiagnostics.requiresStreamingBackendSupport(mapOf(field to invalid)))
            }
        }
        val legacy = VoiceExecutionDiagnostics.enums + ("voice_engine" to setOf("SYSTEM", "LOCAL", "KOKORO"))
        for ((field, choices) in legacy) {
            for (value in choices - additions[field].orEmpty()) {
                assertFalse(VoiceExecutionDiagnostics.requiresStreamingBackendSupport(mapOf(field to JsonPrimitive(value))))
            }
        }
        assertFalse(VoiceExecutionDiagnostics.requiresStreamingBackendSupport(emptyMap()))
    }

    @Test fun selectedBackendAndObservedProviderHaveDifferentClosedVocabularies() {
        assertEquals(JsonPrimitive("AUTO"), VoiceExecutionDiagnostics.validValue("voice_selected_backend", JsonPrimitive("AUTO")))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_effective_provider", JsonPrimitive("AUTO")))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_effective_provider", JsonPrimitive("CPU")))
        assertEquals(JsonPrimitive("KOKORO_CPU"), VoiceExecutionDiagnostics.validValue("voice_effective_provider", JsonPrimitive("KOKORO_CPU")))
        assertEquals(JsonPrimitive("KOKORO"), VoiceExecutionDiagnostics.validValue("voice_fallback_source", JsonPrimitive("KOKORO")))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_effective_provider", JsonPrimitive("KOKORO")))
        for (selected in listOf("LITERT_KOKORO_CPU", "LITERT_KOKORO_GPU", "LITERT_KOKORO_NPU", "LITERT_KOKORO_GPU_OPTIMIZED", "LITERT_KOKORO_SM8750", "PHONON_CPU", "POCKET_CPU", "POCKET_GPU", "POCKET_NPU", "POCKET_MULTILINGUAL_CPU")) {
            assertEquals(JsonPrimitive(selected), VoiceExecutionDiagnostics.validValue("voice_selected_backend", JsonPrimitive(selected)))
            assertEquals(JsonPrimitive(selected), VoiceExecutionDiagnostics.validValue("voice_failure_requested_backend", JsonPrimitive(selected)))
            assertNull(VoiceExecutionDiagnostics.validValue("voice_effective_provider", JsonPrimitive(selected)))
        }
    }

    @Test fun compiledPocketAndItsInstallPackRequireNewReceiverSupportWithoutInventingAProvider() {
        val additions = mapOf(
            "voice_engine" to setOf("COMPILED_POCKET"),
            "voice_selected_backend" to setOf("POCKET_GPU", "POCKET_NPU"),
            "voice_failure_requested_backend" to setOf("POCKET_GPU", "POCKET_NPU"),
            "voice_install_pack" to setOf("POCKET")
        )
        for ((field, choices) in additions) {
            for (value in choices) {
                assertTrue(VoiceExecutionDiagnostics.requiresPocketCompiledSupport(mapOf(field to JsonPrimitive(value))))
                for (unrelated in listOf("voice_effective_provider", "voice_fallback_target", "private_value")) {
                    assertFalse(VoiceExecutionDiagnostics.requiresPocketCompiledSupport(mapOf(unrelated to JsonPrimitive(value))))
                    assertNull(VoiceExecutionDiagnostics.validValue(unrelated, JsonPrimitive(value)))
                }
            }
            for (invalid in listOf(JsonPrimitive("private model path"), JsonPrimitive(1), JsonPrimitive(true), JsonNull, JsonArray(emptyList()), JsonObject(emptyMap()))) {
                assertFalse(VoiceExecutionDiagnostics.requiresPocketCompiledSupport(mapOf(field to invalid)))
            }
        }
        val legacy = VoiceExecutionDiagnostics.enums + mapOf(
            "voice_engine" to setOf("SYSTEM", "LOCAL", "KOKORO", "MEDIAPIPE"),
            "voice_install_pack" to setOf("MOONSHINE", "KOKORO", "LITERT_KOKORO")
        )
        for ((field, choices) in legacy) {
            for (value in choices - additions[field].orEmpty()) {
                assertFalse(VoiceExecutionDiagnostics.requiresPocketCompiledSupport(mapOf(field to JsonPrimitive(value))))
            }
        }
        assertFalse(VoiceExecutionDiagnostics.requiresPocketCompiledSupport(emptyMap()))
    }

    @Test fun fallbackFailureAndOutcomeAreIndependentClosedObservations() {
        for ((field, choices) in VoiceExecutionDiagnostics.enums) {
            for (choice in choices) assertEquals(JsonPrimitive(choice), VoiceExecutionDiagnostics.validValue(field, JsonPrimitive(choice)))
            for (privateValue in listOf(JsonPrimitive("private speech or request-id"), JsonPrimitive(1), JsonPrimitive(true), JsonNull, JsonArray(emptyList()), JsonObject(emptyMap()))) {
                assertNull(VoiceExecutionDiagnostics.validValue(field, privateValue))
            }
        }
        assertNull(VoiceExecutionDiagnostics.validValue("voice_fallback_target", JsonPrimitive("QNN_HTP")))
        assertNull(VoiceExecutionDiagnostics.validValue("voice_provider_request_id", JsonPrimitive("private-id")))
    }

    @Test fun gatewayFallbackRetainsTheRemoteSourceWithoutExpandingRecoveryTargets() {
        for (field in listOf("voice_selected_backend", "voice_effective_provider", "voice_fallback_source")) {
            assertEquals(JsonPrimitive("GATEWAY_CUDA"), VoiceExecutionDiagnostics.validValue(field, JsonPrimitive("GATEWAY_CUDA")))
        }
        assertNull(VoiceExecutionDiagnostics.validValue("voice_fallback_target", JsonPrimitive("GATEWAY_CUDA")))
        for (unclosed in listOf("gateway-cuda", "CUDA", "https://private.gateway.example/voice?request=private-id")) {
            assertNull(VoiceExecutionDiagnostics.validValue("voice_fallback_source", JsonPrimitive(unclosed)))
        }
    }

    @Test fun fallbackCountRetainsOnlyBoundedTypedIntegers() {
        for (count in listOf(0, 1, 100)) assertEquals(JsonPrimitive(count), VoiceExecutionDiagnostics.validValue("voice_fallback_count", JsonPrimitive(count)))
        for (invalid in listOf(JsonPrimitive(-1), JsonPrimitive(101), JsonPrimitive(Long.MAX_VALUE), JsonPrimitive("1"), JsonPrimitive(1.5), JsonPrimitive(false), JsonNull)) {
            assertNull(VoiceExecutionDiagnostics.validValue("voice_fallback_count", invalid))
        }
    }
}
