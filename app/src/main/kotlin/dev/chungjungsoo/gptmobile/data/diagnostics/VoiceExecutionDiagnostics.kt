package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Closed execution observations; selected hardware alone never proves the provider that ran. */
internal object VoiceExecutionDiagnostics {
    const val FEATURE = "VOICE_EXECUTION_EVIDENCE_V1"
    const val STREAMING_BACKEND_FEATURE = "VOICE_STREAMING_BACKEND_EVIDENCE_V1"
    const val STREAMING_PACK_FEATURE = "VOICE_STREAMING_PACK_EVIDENCE_V1"
    const val STREAMING_NPU_FEATURE = "VOICE_STREAMING_NPU_EVIDENCE_V1"
    const val POCKET_COMPILED_FEATURE = "VOICE_POCKET_COMPILED_EVIDENCE_V1"
    const val PORTUGUESE_FEATURE = "VOICE_PORTUGUESE_EVIDENCE_V1"
    const val FALLBACK_CAUSES_FEATURE = "VOICE_FALLBACK_CAUSES_V1"
    const val RECOGNITION_LIFECYCLE_FEATURE = "VOICE_RECOGNITION_LIFECYCLE_EVIDENCE_V1"
    const val MICROPHONE_OBSERVATION_FEATURE = "VOICE_MICROPHONE_OBSERVATION_V1"
    const val CAPTURE_RECOVERY_FEATURE = "VOICE_CAPTURE_RECOVERY_V1"
    const val RELEASE_UNCONFIRMED_CODE = "VOICE_MICROPHONE_RELEASE_UNCONFIRMED"
    private val captureGenerations = setOf("voice_microphone_owner_session_generation", "voice_microphone_owner_model_epoch", "voice_microphone_owner_capture_attempt", "voice_microphone_waiter_session_generation", "voice_microphone_waiter_model_epoch", "voice_microphone_waiter_capture_attempt")
    private val captureEnums = mapOf(
        "voice_microphone_generation_namespace" to setOf("LEGACY_UNTYPED", "CAPTURE_IDENTITY_V1"),
        "voice_capture_failure_cause" to setOf("INPUT_POLICY_SILENCED", "INTERNAL_OWNER_CONTENTION", "RELEASE_UNCONFIRMED", "PERMISSION_REVOKED", "SYSTEM_MUTED", "AUDIO_ROUTE_INTERRUPTED", "UNKNOWN"),
        "voice_capture_recovery" to setOf("WAIT_FOR_INPUT_CHANGE", "WAIT_FOR_OWNER_RELEASE", "RESTART_REQUIRED", "REVIEW_PERMISSION", "REVIEW_ROUTE", "EXPLICIT_RETRY")
    )
    val captureRecoveryFields = captureGenerations + captureEnums.keys
    private val microphoneHashes = setOf("voice_microphone_owner_hash", "voice_microphone_waiter_hash")
    private val microphoneGenerations = setOf("voice_microphone_lease_generation", "voice_microphone_owner_generation", "voice_microphone_waiter_generation")
    private val recognitionEnums = mapOf(
        "voice_recognition_phase" to setOf("SUPPORT_CHECK", "STARTING", "RECOGNITION"),
        "voice_recognition_classification" to setOf("SERVICE_START_OR_LIMIT", "SERVICE_REPORTED_LIMIT", "PLATFORM_FAILURE"),
        "voice_recognition_confidence" to setOf("CAUSE_UNCONFIRMED", "PLATFORM_REPORTED", "NOT_REPORTED"),
        "voice_recognition_reset_origin" to setOf("NOT_SUPPLIED"),
        "voice_microphone_owner_kind" to setOf("SYSTEM_RECOGNITION", "LOCAL_RECOGNITION", "INTERRUPTION_MONITOR", "UNKNOWN"),
        "voice_microphone_release_state" to setOf("HELD", "RELEASE_REQUESTED", "RELEASE_UNCONFIRMED"),
        "voice_microphone_observation" to setOf("BLOCKED_ADMISSION", "OWNED_CAPTURE"),
        "voice_microphone_prerequisite" to setOf("OWNER_RELEASE_CONFIRMED")
    )
    val recognitionLifecycleFields = recognitionEnums.keys + microphoneHashes + microphoneGenerations + setOf("voice_recognition_platform_code", "voice_microphone_held_ms")
    private val systemFailures = setOf(
        "INITIALIZATION_FAILED", "CATALOG_UNAVAILABLE", "OFFLINE_VOICE_UNAVAILABLE", "LANGUAGE_UNAVAILABLE", "VOICE_UNAVAILABLE",
        "SERVICE_FAILED", "NETWORK_FAILED", "NETWORK_TIMEOUT", "INVALID_REQUEST", "VOICE_NOT_INSTALLED"
    )
    val playbackFailures = setOf(
        "AUDIO_FOCUS_DENIED", "AUDIO_FOCUS_LOST", "AUDIO_FOCUS_TIMEOUT", "AUDIO_FOCUS_RESUME_FAILED",
        "TIMEOUT", "MEMORY_PRESSURE", "TEXT_QUEUE_FULL", "SYNTHESIS_FAILED", "ENGINE_FAILED", "AUDIO_FAILED",
        "PRONUNCIATION_UNAVAILABLE", "LEXICON_UNAVAILABLE"
    ) + systemFailures
    private val stages = setOf("PREPARATION", "SYNTHESIS", "PLAYBACK", "INITIALIZATION", "CATALOG", "AUDIO_FOCUS")
    val causeHashes = setOf("voice_primary_cause_fingerprint", "voice_fallback_cause_fingerprint")
    val fallbackCauseFields = causeHashes + setOf(
        "voice_primary_failure_stage",
        "voice_fallback_failure_stage",
        "voice_fallback_terminal_failure",
        "voice_failure_requested_backend",
        "voice_fallback_source_observation",
        "voice_system_error_code"
    )
    private val requestedBackends = setOf("AUTO", "CPU", "QNN_GPU", "QNN_HTP", "GATEWAY_CUDA", "LITERT_KOKORO_CPU", "LITERT_KOKORO_GPU", "LITERT_KOKORO_NPU", "LITERT_KOKORO_GPU_OPTIMIZED", "LITERT_KOKORO_SM8750", "PHONON_CPU", "POCKET_CPU", "POCKET_GPU", "POCKET_NPU", "POCKET_MULTILINGUAL_CPU", "PORTUGUESE_CPU")
    val enums = mapOf(
        "voice_selected_backend" to requestedBackends,
        "voice_effective_provider" to setOf("SYSTEM", "KOKORO_CPU", "QNN_GPU", "QNN_HTP", "GATEWAY_CUDA", "PORTUGUESE_CPU"),
        "voice_fallback_source" to setOf("KOKORO", "KOKORO_CPU", "QNN_GPU", "QNN_HTP", "GATEWAY_CUDA", "LITERT_KOKORO", "PHONON", "POCKET", "PORTUGUESE_CPU"),
        "voice_fallback_target" to setOf("SYSTEM", "KOKORO_CPU"),
        "voice_fallback_outcome" to setOf("STARTED", "SUCCEEDED", "FAILED"),
        "voice_fallback_failure" to playbackFailures,
        "voice_primary_failure_stage" to stages,
        "voice_fallback_failure_stage" to stages,
        "voice_fallback_terminal_failure" to playbackFailures,
        "voice_failure_requested_backend" to requestedBackends,
        "voice_fallback_source_observation" to setOf("INITIALIZED", "NOT_INITIALIZED")
    ) + recognitionEnums + captureEnums
    val fields = enums.keys + fallbackCauseFields + recognitionLifecycleFields + captureRecoveryFields + "voice_fallback_count"

    fun requiresFallbackCauseSupport(values: Map<String, JsonElement>, omitted: Collection<String>): Boolean =
        (values.keys + omitted).any { it in fallbackCauseFields } ||
            listOf("voice_playback_failure", "voice_fallback_failure").any { (values[it] as? JsonPrimitive)?.contentOrNull in systemFailures }

    private val streamingBackendValues = mapOf(
        "voice_engine" to setOf("MEDIAPIPE", "COMPILED_POCKET"),
        "voice_selected_backend" to setOf("LITERT_KOKORO_CPU", "LITERT_KOKORO_GPU", "LITERT_KOKORO_NPU", "LITERT_KOKORO_GPU_OPTIMIZED", "LITERT_KOKORO_SM8750", "PHONON_CPU", "POCKET_CPU", "POCKET_GPU", "POCKET_NPU", "POCKET_MULTILINGUAL_CPU"),
        "voice_fallback_source" to setOf("LITERT_KOKORO", "PHONON", "POCKET")
    )

    private val pocketCompiledValues = mapOf(
        "voice_engine" to setOf("COMPILED_POCKET"),
        "voice_selected_backend" to setOf("POCKET_GPU", "POCKET_NPU"),
        "voice_failure_requested_backend" to setOf("POCKET_GPU", "POCKET_NPU"),
        "voice_install_pack" to setOf("POCKET")
    )

    private val portugueseValues = mapOf(
        "voice_engine" to setOf("PORTUGUESE"),
        "voice_selected_backend" to setOf("PORTUGUESE_CPU"),
        "voice_failure_requested_backend" to setOf("PORTUGUESE_CPU"),
        "voice_effective_provider" to setOf("PORTUGUESE_CPU"),
        "voice_fallback_source" to setOf("PORTUGUESE_CPU")
    )

    /** A Portugal voice requires a receiver that accepts its distinct closed identity. */
    fun requiresPortugueseSupport(values: Map<String, JsonElement>): Boolean =
        portugueseValues.any { (field, choices) ->
            (values[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull in choices
        }

    /** Older streaming receivers do not understand compiled Pocket or its newly reported install pack. */
    fun requiresPocketCompiledSupport(values: Map<String, JsonElement>): Boolean =
        pocketCompiledValues.any { (field, choices) ->
            (values[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull in choices
        }

    /** Existing field names alone do not require support for newly introduced enum values. */
    fun requiresStreamingBackendSupport(values: Map<String, JsonElement>): Boolean =
        streamingBackendValues.any { (field, choices) ->
            (values[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull in choices
        }

    fun validValue(key: String, value: JsonElement): JsonElement? {
        val primitive = value as? JsonPrimitive ?: return null
        if (key in causeHashes || key in microphoneHashes) return primitive.takeIf { it.isString && it.content.matches(Regex("[a-f0-9]{64}")) }
        if (key == "voice_system_error_code") return primitive.takeUnless { it.isString }?.longOrNull?.takeIf { it in -9L..-1L }?.let(::JsonPrimitive)
        if (key == "voice_recognition_platform_code") return primitive.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0L..255L }?.let(::JsonPrimitive)
        if (key in microphoneGenerations || key in captureGenerations) return primitive.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0L }?.let(::JsonPrimitive)
        if (key == "voice_microphone_held_ms") return primitive.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0L..600_000L }?.let(::JsonPrimitive)
        enums[key]?.let { choices ->
            return primitive.takeIf { it.isString }?.contentOrNull?.takeIf { it in choices }?.let(::JsonPrimitive)
        }
        if (key != "voice_fallback_count" || primitive.isString) return null
        return primitive.longOrNull?.takeIf { it in 0L..100L }?.let(::JsonPrimitive)
    }
}
