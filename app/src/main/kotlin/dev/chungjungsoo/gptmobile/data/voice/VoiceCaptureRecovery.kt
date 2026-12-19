package dev.chungjungsoo.gptmobile.data.voice

/** Observed capture causes are independent of output focus, model readiness and chat completion. */
enum class VoiceCaptureFailureCause {
    INPUT_POLICY_SILENCED,
    INTERNAL_OWNER_CONTENTION,
    RELEASE_UNCONFIRMED,
    PERMISSION_REVOKED,
    SYSTEM_MUTED,
    AUDIO_ROUTE_INTERRUPTED,
    UNKNOWN
}

/** Guidance never grants microphone ownership or resubmits a conversation turn. */
enum class VoiceCaptureRecovery {
    WAIT_FOR_INPUT_CHANGE,
    WAIT_FOR_OWNER_RELEASE,
    RESTART_REQUIRED,
    REVIEW_PERMISSION,
    REVIEW_ROUTE,
    EXPLICIT_RETRY
}

internal fun observedVoiceCaptureCause(code: String, cause: Throwable?): VoiceCaptureFailureCause? {
    val native = (cause as? LocalVoiceCaptureException)?.observedCaptureCause()
    // Never hide an unconfirmed release behind a permission or route error.
    if (native == VoiceCaptureFailureCause.RELEASE_UNCONFIRMED || code == "VOICE_MICROPHONE_RELEASE_UNCONFIRMED") return VoiceCaptureFailureCause.RELEASE_UNCONFIRMED
    if (native != null && native != VoiceCaptureFailureCause.UNKNOWN) return native
    return when (code) {
        "VOICE_MICROPHONE_PERMISSION_REQUIRED" -> VoiceCaptureFailureCause.PERMISSION_REVOKED
        "VOICE_MICROPHONE_POLICY_SILENCED" -> VoiceCaptureFailureCause.INPUT_POLICY_SILENCED
        "VOICE_MICROPHONE_SYSTEM_MUTED" -> VoiceCaptureFailureCause.SYSTEM_MUTED
        else -> native
    }
}

internal fun LocalVoiceCaptureException.observedCaptureCause(): VoiceCaptureFailureCause = when {
    code == "MICROPHONE_PERMISSION_CHANGED" -> VoiceCaptureFailureCause.PERMISSION_REVOKED
    code in setOf("MICROPHONE_RELEASE_UNCONFIRMED", "MICROPHONE_RELEASE_TIMEOUT") || microphoneObservation?.releaseState == VoiceMicrophoneLease.ReleaseState.RELEASE_UNCONFIRMED -> VoiceCaptureFailureCause.RELEASE_UNCONFIRMED
    code == "MICROPHONE_CAPTURE_SILENCED" && systemMicrophoneMuted == true -> VoiceCaptureFailureCause.SYSTEM_MUTED
    code == "MICROPHONE_CAPTURE_SILENCED" -> VoiceCaptureFailureCause.INPUT_POLICY_SILENCED
    code == "MICROPHONE_LEASE_HELD" &&
        microphoneObservation?.let {
            it.observationKind == VoiceMicrophoneLease.ObservationKind.BLOCKED_ADMISSION && it.ownerHash != it.waiterHash
        } == true -> VoiceCaptureFailureCause.INTERNAL_OWNER_CONTENTION
    code in setOf("MICROPHONE_DEAD_OBJECT", "MICROPHONE_FOCUS_LOST", "MICROPHONE_FOCUS_DENIED") -> VoiceCaptureFailureCause.AUDIO_ROUTE_INTERRUPTED
    else -> VoiceCaptureFailureCause.UNKNOWN
}

internal fun VoiceCaptureFailureCause.recovery(): VoiceCaptureRecovery = when (this) {
    VoiceCaptureFailureCause.INPUT_POLICY_SILENCED, VoiceCaptureFailureCause.SYSTEM_MUTED -> VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE
    VoiceCaptureFailureCause.INTERNAL_OWNER_CONTENTION -> VoiceCaptureRecovery.WAIT_FOR_OWNER_RELEASE
    VoiceCaptureFailureCause.RELEASE_UNCONFIRMED -> VoiceCaptureRecovery.RESTART_REQUIRED
    VoiceCaptureFailureCause.PERMISSION_REVOKED -> VoiceCaptureRecovery.REVIEW_PERMISSION
    VoiceCaptureFailureCause.AUDIO_ROUTE_INTERRUPTED -> VoiceCaptureRecovery.REVIEW_ROUTE
    VoiceCaptureFailureCause.UNKNOWN -> VoiceCaptureRecovery.EXPLICIT_RETRY
}

internal fun VoiceCaptureFailureCause.recoveryMessage(): String = when (this) {
    VoiceCaptureFailureCause.INPUT_POLICY_SILENCED -> "Android has paused microphone input. Finish any call or other recording, keep Voice open, then tap the microphone to retry. You can continue typing."
    VoiceCaptureFailureCause.SYSTEM_MUTED -> "System microphone access is off. Turn it on, then tap the microphone to retry. You can continue typing."
    VoiceCaptureFailureCause.INTERNAL_OWNER_CONTENTION -> "Another voice capture is still releasing the microphone. Wait for it to finish, then tap to retry. Your chat is retained."
    VoiceCaptureFailureCause.RELEASE_UNCONFIRMED -> "Microphone release could not be confirmed. Restart the app before using Voice again. Your conversation and captured words are retained."
    VoiceCaptureFailureCause.PERMISSION_REVOKED -> "Microphone permission changed. Allow microphone access, then tap to retry. You can continue typing."
    VoiceCaptureFailureCause.AUDIO_ROUTE_INTERRUPTED -> "The audio route was interrupted. Check the selected audio device, then tap the microphone to retry. Your chat is retained."
    VoiceCaptureFailureCause.UNKNOWN -> "Microphone capture stopped. Check microphone access and your audio route, then tap to retry. You can continue typing."
}
