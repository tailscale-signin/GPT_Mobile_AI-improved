package dev.chungjungsoo.gptmobile.data.voice

enum class VoicePlaybackFailureStage { PREPARATION, SYNTHESIS, PLAYBACK, INITIALIZATION, CATALOG, AUDIO_FOCUS }

/**
 * An observed output failure. Only a throwable caught by the producing backend is a cause.
 * Requested hardware is kept separately from an execution provider that actually initialized.
 */
data class VoicePlaybackFailure(
    val message: String,
    val cause: Throwable? = null,
    val code: String? = null,
    val sourceProvider: String? = null,
    val requestedBackend: String? = null,
    val stage: VoicePlaybackFailureStage? = null,
    val platformErrorCode: Int? = null,
    val fallbackFailure: VoicePlaybackFailure? = null
) {
    /** Keep both observed causes without treating the fallback as the original producer. */
    fun afterFallback(fallback: VoicePlaybackFailure): VoicePlaybackFailure {
        val terminal = fallback.copy(fallbackFailure = null)
        // Native acceleration can first fall back to CPU, then to Android. Keep
        // those three bounded stages without creating an unbounded cause graph.
        val next = fallbackFailure?.copy(fallbackFailure = terminal) ?: terminal
        return copy(message = fallback.message, fallbackFailure = next)
    }

    val terminalFallback: VoicePlaybackFailure? get() = fallbackFailure?.fallbackFailure ?: fallbackFailure
}

/** A closed native code may explain the failure; arbitrary exception messages never reach the UI. */
internal data class PortuguesePlaybackProblem(val reason: String, val message: String)

internal fun portuguesePlaybackProblem(
    nativeCode: String?,
    preparing: Boolean,
    packReady: Boolean,
    retirementPending: Boolean
): PortuguesePlaybackProblem = when {
    retirementPending -> PortuguesePlaybackProblem("engine_failed", "Portuguese speech is still releasing its previous model. Restart the app before replaying.")
    nativeCode == "PORTUGUESE_SPEECH_ALLOCATION_FAILED" -> PortuguesePlaybackProblem("memory_pressure", "Portuguese speech could not allocate enough memory. Close another large model and replay the reply.")
    preparing && !packReady -> PortuguesePlaybackProblem("engine_failed", "The Portuguese voice pack is not ready. Install or repair Portuguese voices, then replay the reply.")
    nativeCode in setOf("PORTUGUESE_SPEECH_INVALID_MODEL", "PORTUGUESE_SPEECH_MODEL_UNAVAILABLE", "PORTUGUESE_SPEECH_MODEL_SCHEMA") ->
        PortuguesePlaybackProblem("engine_failed", "The Portuguese speech model could not be opened. Repair the Portuguese voice pack and replay the reply.")
    nativeCode in setOf("PORTUGUESE_SPEECH_EMPTY_AUDIO", "PORTUGUESE_SPEECH_SILENT_PCM", "PORTUGUESE_SPEECH_NONFINITE_PCM", "PORTUGUESE_SPEECH_AUDIO_TIMING_MISMATCH", "PORTUGUESE_SPEECH_INVALID_DURATION") ->
        PortuguesePlaybackProblem("synthesis_failed", "The Portuguese voice produced invalid or silent audio. Your reply is saved; replay it or preview the voice in settings.")
    preparing -> PortuguesePlaybackProblem("engine_failed", "The local Portuguese speech engine could not start. Try its voice preview in settings before replaying.")
    else -> PortuguesePlaybackProblem("synthesis_failed", "The local Portuguese voice could not synthesize this reply. Your answer remains in chat; try replaying.")
}
