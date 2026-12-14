package dev.chungjungsoo.gptmobile.data.voice

import java.io.IOException

/** Safe platform metadata; no recorded audio, transcript or raw platform message is exported. */
internal class LocalVoiceCaptureException(
    message: String,
    val code: String,
    val phase: String,
    val platformCode: Int? = null,
    val recorderState: Int? = null,
    val recordingState: Int? = null,
    val retryable: Boolean = false,
    cause: Throwable? = null,
    /** Includes partial microphone buffers that have not yet become a decoder chunk. */
    val capturedSamples: Long = 0,
    val audioFocusResult: Int? = null,
    microphoneObservation: VoiceMicrophoneLease.Observation? = null,
    val inputSilenced: Boolean? = null,
    val systemMicrophoneMuted: Boolean? = null
) : IOException(message, cause) {
    @Volatile private var retainedMicrophoneObservation = microphoneObservation
    val microphoneObservation: VoiceMicrophoneLease.Observation? get() = retainedMicrophoneObservation

    /** Keep the original throwable and the first observation, including across cleanup races. */
    @Synchronized fun withMicrophoneObservation(observed: VoiceMicrophoneLease.Observation?): LocalVoiceCaptureException {
        if (retainedMicrophoneObservation == null && observed != null) retainedMicrophoneObservation = observed
        return this
    }

    fun diagnosticFields(): Map<String, Any?> = mapOf(
        "captureErrorCode" to code,
        "failedStage" to phase,
        "audioReadResult" to platformCode,
        "audioFocusResult" to audioFocusResult,
        "recorderState" to recorderState,
        "recordingState" to recordingState,
        "capturedSamples" to capturedSamples,
        "retryable" to retryable,
        "exceptionType" to cause?.javaClass?.simpleName
    ) + reportFields()

    fun reportFields(): Map<String, Any?> = microphoneObservation?.reportFields().orEmpty() + mapOf(
        "voice_capture_failure_cause" to observedCaptureCause().name,
        "voice_capture_recovery" to observedCaptureCause().recovery().name
    ) + buildMap {
        inputSilenced?.let { put("voice_input_silenced", it) }
        systemMicrophoneMuted?.let { put("voice_silenced_system_mic_muted", it) }
    }
}

/** Never restart after accepting audio: replay could silently discard part of a spoken turn. */
internal fun mayRecreateVoiceCapture(failure: LocalVoiceCaptureException, attempts: Int, capturedChunks: Int): Boolean =
    failure.retryable && failure.phase != "audio_focus" && failure.code != "MICROPHONE_CAPTURE_SILENCED" && attempts == 1 && capturedChunks == 0 && failure.capturedSamples == 0L
