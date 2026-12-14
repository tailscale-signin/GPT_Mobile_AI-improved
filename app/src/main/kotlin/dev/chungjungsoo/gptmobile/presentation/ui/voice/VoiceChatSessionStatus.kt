package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptureRecovery
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState

/** Presentation-only status; keep the session composable below the packaged DEX method-size ceiling. */
internal fun voiceChatSessionStatus(
    enabled: Boolean,
    state: VoiceState,
    profilePreflightFailed: Boolean,
    voiceReady: Boolean,
    preferencesApplied: Boolean,
    waitingApproval: Boolean,
    recognitionReady: Boolean,
    translationMode: Boolean,
    remaining: Int,
    admissionStage: VoiceAdmissionStage?
): String = when {
    !enabled -> "Voice chat is turned off"
    state.phase == VoicePhase.PREPARING -> "Preparing voice"
    state.phase == VoicePhase.SPEAKING -> "Speaking"
    profilePreflightFailed -> "AI profile needs attention"
    !voiceReady || !preferencesApplied -> "Getting ready"
    waitingApproval -> "Your attention is needed"
    state.phase == VoicePhase.REVIEWING -> "Review your message"
    !recognitionReady -> if (translationMode) "Set up speech languages" else "Set up local speech"
    state.phase == VoicePhase.ERROR && state.captureRecovery == VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE -> "Waiting for microphone access"
    state.phase == VoicePhase.ERROR && state.captureRecovery == VoiceCaptureRecovery.WAIT_FOR_OWNER_RELEASE -> "Waiting for microphone release"
    state.phase == VoicePhase.ERROR && state.captureRecovery == VoiceCaptureRecovery.RESTART_REQUIRED -> "Restart needed for Voice"
    state.phase == VoicePhase.ERROR && state.captureRecovery == VoiceCaptureRecovery.REVIEW_ROUTE -> "Check your audio route"
    remaining > 0 -> "Retry in $remaining seconds"
    state.recoveryAction != null -> "Speech setup needs attention"
    state.phase == VoicePhase.STARTING -> "Preparing microphone"
    state.phase == VoicePhase.FINALIZING -> if (translationMode && state.hasDraft) "Preparing translation" else "Finishing your words"
    state.phase == VoicePhase.THINKING && admissionStage == VoiceAdmissionStage.CHECKING -> "Checking your AI profile"
    state.phase == VoicePhase.THINKING && admissionStage == VoiceAdmissionStage.QUEUED -> "Message queued"
    state.phase == VoicePhase.THINKING -> "Thinking"
    state.muted -> "Microphone muted"
    state.phase == VoicePhase.LISTENING -> "Listening"
    state.phase == VoicePhase.ERROR -> "Let’s try again"
    else -> "Ready when you are"
}
