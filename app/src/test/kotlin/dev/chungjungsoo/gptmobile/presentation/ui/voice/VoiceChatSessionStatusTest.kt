package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptureRecovery
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecoveryAction
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceChatSessionStatusTest {
    @Test fun observedInputWaitNeverLooksLikeActiveRecordingOrChatRetry() {
        assertEquals("Waiting for microphone access", status(VoiceState(phase = VoicePhase.ERROR, captureRecovery = VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE)))
        assertEquals("Waiting for microphone release", status(VoiceState(phase = VoicePhase.ERROR, captureRecovery = VoiceCaptureRecovery.WAIT_FOR_OWNER_RELEASE)))
        assertEquals("Restart needed for Voice", status(VoiceState(phase = VoicePhase.ERROR, captureRecovery = VoiceCaptureRecovery.RESTART_REQUIRED)))
        assertEquals("Check your audio route", status(VoiceState(phase = VoicePhase.ERROR, captureRecovery = VoiceCaptureRecovery.REVIEW_ROUTE)))
        assertEquals("Review your message", status(VoiceState(phase = VoicePhase.REVIEWING, captureRecovery = VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE, hasDraft = true)))
        assertEquals("Thinking", status(VoiceState(phase = VoicePhase.THINKING, captureRecovery = VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE)))
    }

    private fun status(
        state: VoiceState = VoiceState(),
        enabled: Boolean = true,
        profileFailed: Boolean = false,
        ready: Boolean = true,
        preferencesApplied: Boolean = true,
        waitingApproval: Boolean = false,
        recognitionReady: Boolean = true,
        translation: Boolean = false,
        remaining: Int = 0,
        stage: VoiceAdmissionStage? = null
    ) = voiceChatSessionStatus(
        enabled,
        state,
        profileFailed,
        ready,
        preferencesApplied,
        waitingApproval,
        recognitionReady,
        translation,
        remaining,
        stage
    )

    @Test fun playbackStatusTakesPrecedenceOverSetupAndApproval() {
        assertEquals("Voice chat is turned off", status(VoiceState(phase = VoicePhase.SPEAKING), enabled = false))
        assertEquals("Preparing voice", status(VoiceState(phase = VoicePhase.PREPARING), ready = false))
        assertEquals("Speaking", status(VoiceState(phase = VoicePhase.SPEAKING), profileFailed = true, waitingApproval = true))
    }

    @Test fun readinessAndReviewKeepTheirExistingPriority() {
        assertEquals("AI profile needs attention", status(profileFailed = true, ready = false))
        assertEquals("Getting ready", status(preferencesApplied = false, waitingApproval = true))
        assertEquals("Your attention is needed", status(VoiceState(phase = VoicePhase.REVIEWING), waitingApproval = true))
        assertEquals("Review your message", status(VoiceState(phase = VoicePhase.REVIEWING), recognitionReady = false))
        assertEquals("Set up speech languages", status(recognitionReady = false, translation = true))
        assertEquals("Set up local speech", status(recognitionReady = false))
        assertEquals("Retry in 3 seconds", status(VoiceState(recoveryAction = VoiceRecoveryAction.LOCAL_MODEL), remaining = 3))
        assertEquals("Speech setup needs attention", status(VoiceState(recoveryAction = VoiceRecoveryAction.LOCAL_MODEL)))
    }

    @Test fun captureAndAdmissionStatesRemainDistinct() {
        assertEquals("Preparing microphone", status(VoiceState(phase = VoicePhase.STARTING)))
        assertEquals("Preparing translation", status(VoiceState(phase = VoicePhase.FINALIZING, hasDraft = true), translation = true))
        assertEquals("Finishing your words", status(VoiceState(phase = VoicePhase.FINALIZING)))
        assertEquals("Checking your AI profile", status(VoiceState(phase = VoicePhase.THINKING), stage = VoiceAdmissionStage.CHECKING))
        assertEquals("Message queued", status(VoiceState(phase = VoicePhase.THINKING), stage = VoiceAdmissionStage.QUEUED))
        assertEquals("Thinking", status(VoiceState(phase = VoicePhase.THINKING)))
        assertEquals("Microphone muted", status(VoiceState(phase = VoicePhase.LISTENING, muted = true)))
        assertEquals("Listening", status(VoiceState(phase = VoicePhase.LISTENING)))
        assertEquals("Let’s try again", status(VoiceState(phase = VoicePhase.ERROR)))
        assertEquals("Ready when you are", status())
    }
}
