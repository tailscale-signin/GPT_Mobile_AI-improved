package dev.chungjungsoo.gptmobile.data.diagnostics

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Bounded observation only. A recurring signature never establishes a shared operation or repair. */
internal object IncidentEpisodeDiagnostics {
    const val FEATURE = "INCIDENT_EPISODE_EVIDENCE_V1"
    val hashes = setOf("incident_process_session_hash", "incident_episode_hash", "incident_attempt_hash", "incident_recurrence_group_hash")
    val fields = hashes + "incident_episode_basis"
    val bases = setOf("RUN_OPERATION", "VOICE_CAPTURE", "UNAVAILABLE")
    private val processSessionHash = digest("process:${UUID.randomUUID()}")

    fun validValue(key: String, value: JsonElement): JsonElement? {
        val primitive = (value as? JsonPrimitive)?.takeIf { it.isString } ?: return null
        return when {
            key in hashes -> primitive.takeIf { validDigest(it.content) }
            key == "incident_episode_basis" -> primitive.takeIf { it.content in bases }
            else -> null
        }
    }

    fun project(
        supplied: Map<String, Any?>,
        code: String,
        phase: String,
        causeHash: String?,
        process: String = processSessionHash,
        sourceRevision: String? = null
    ): Map<String, Any?> = buildMap {
        require(validDigest(process))
        put("incident_process_session_hash", process)
        val revision = sourceRevision?.takeIf(::validRevision)
        // The approved IssueReport already carries its app commit. Scope the
        // recurrence key here without extending the negotiated V1 wire fields.
        val run = boundedText(supplied["run_id"]) ?: boundedText(supplied["runId"])
        val attempt = boundedText(supplied["attempt_id"]) ?: boundedText(supplied["call_id"]) ?: boundedText(supplied["callId"])
            ?: boundedText(supplied["invocation_id"]) ?: boundedText(supplied["invocationId"])
        val voice = boundedText(supplied["voice_session_id_hash"])?.takeIf(::validDigest)
        val voiceGeneration = number(supplied["voice_generation"])
        val captureAttempt = number(supplied["voice_microphone_owner_capture_attempt"])
        val ownsCapture = boundedText(supplied["voice_microphone_observation"]) == "OWNED_CAPTURE"
        val outcome = (supplied["observed_outcome"] as? JsonObject)?.takeIf {
            it["schema"] == JsonPrimitive("gptmobile.observed-outcome.v1") &&
                it["version"] == JsonPrimitive(1) &&
                it["execution_authority"] == JsonPrimitive(false) &&
                it["budget_authority"] == JsonPrimitive(false)
        }
        fun observedHash(key: String): String? = boundedText(outcome?.get(key))?.takeIf(::validDigest)
        val operation = observedHash("operation_hash")
        val currentAttempt = observedHash("attempt_hash")
        val originalAttempt = observedHash("original_attempt_hash") ?: currentAttempt
        when {
            run != null && operation != null && originalAttempt != null -> {
                // The projection is observation only. Its original attempt cannot authorize a new dispatch.
                put("incident_episode_hash", digest("observed-operation:$run:$operation:$originalAttempt"))
                put("incident_episode_basis", "RUN_OPERATION")
                currentAttempt?.let { put("incident_attempt_hash", digest("observed-attempt:$run:$it")) }
            }
            run != null && causeHash != null && validDigest(causeHash) -> {
                // The operation scope deliberately survives a process restart. The process field does not.
                put("incident_episode_hash", digest("run-operation:$run:$causeHash"))
                put("incident_episode_basis", "RUN_OPERATION")
                attempt?.let { put("incident_attempt_hash", digest("run-attempt:$run:$it")) }
            }
            ownsCapture && voice != null && voiceGeneration != null && captureAttempt != null -> {
                put("incident_episode_hash", digest("voice-capture:$voice:$voiceGeneration:$captureAttempt"))
                put("incident_attempt_hash", digest("voice-attempt:$voice:$voiceGeneration:$captureAttempt"))
                put("incident_episode_basis", "VOICE_CAPTURE")
            }
            else -> put("incident_episode_basis", "UNAVAILABLE")
        }
        val fingerprint = boundedText(supplied["exception_fingerprint"])?.takeIf(::validDigest)
        // The caller supplies a closed public code and phase. Cap even those before hashing.
        put("incident_recurrence_group_hash", digest("signature:${revision.orEmpty()}:${code.take(64)}:${phase.take(64)}:${fingerprint.orEmpty()}"))
    }

    /** At least one concrete attempt plus run is required; same code/time/run alone is insufficient. */
    fun duplicateEmitterEligible(runHash: String?, callHash: String?, invocationHash: String?): Boolean =
        runHash?.let(::validDigest) == true && (callHash?.let(::validDigest) == true || invocationHash?.let(::validDigest) == true)

    private fun boundedText(value: Any?): String? = when (value) {
        is String -> value
        is JsonPrimitive -> value.takeIf { it.isString }?.contentOrNull
        else -> null
    }?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) }

    private fun number(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is JsonPrimitive -> value.takeUnless { it.isString }?.longOrNull
        else -> null
    }?.takeIf { it >= 0 }

    private fun validDigest(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
    private fun validRevision(value: String): Boolean = value.length == 40 && value.all { it in '0'..'9' || it in 'a'..'f' }
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
