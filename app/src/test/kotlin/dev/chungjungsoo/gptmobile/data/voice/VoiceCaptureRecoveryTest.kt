package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptureRecoveryTest {
    @Test fun typedPermissionFailureSurvivesGenericNativeExceptionButNeverOverridesUnconfirmedRelease() {
        val unknown = LocalVoiceCaptureException("Capture failed", "MICROPHONE_READ_FAILED", "capture_read")
        val release = LocalVoiceCaptureException("Release failed", "MICROPHONE_RELEASE_TIMEOUT", "capture_read")
        assertEquals(VoiceCaptureFailureCause.PERMISSION_REVOKED, observedVoiceCaptureCause("VOICE_MICROPHONE_PERMISSION_REQUIRED", unknown))
        assertEquals(VoiceCaptureFailureCause.RELEASE_UNCONFIRMED, observedVoiceCaptureCause("VOICE_MICROPHONE_PERMISSION_REQUIRED", release))
        assertEquals(VoiceCaptureFailureCause.RELEASE_UNCONFIRMED, observedVoiceCaptureCause("VOICE_MICROPHONE_RELEASE_UNCONFIRMED", unknown))
        assertEquals(VoiceCaptureFailureCause.UNKNOWN, observedVoiceCaptureCause("UNKNOWN", unknown))
    }

    @Test fun inputPolicySilencingWithTheSameOwnerNeverBecomesInternalContention() {
        val identity = VoiceMicrophoneLease.CaptureIdentity(sessionGeneration = 6, modelEpoch = 0, captureAttempt = 1)
        try {
            assertTrue(VoiceMicrophoneLease.acquireObserved("capture", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 0, identity).acquired)
            val failure = LocalVoiceCaptureException(
                "Input silenced",
                "MICROPHONE_CAPTURE_SILENCED",
                "capture_read",
                retryable = true,
                microphoneObservation = VoiceMicrophoneLease.observeOwned("capture"),
                inputSilenced = true,
                systemMicrophoneMuted = false
            )
            assertEquals(VoiceCaptureFailureCause.INPUT_POLICY_SILENCED, failure.observedCaptureCause())
            assertEquals(VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE, failure.observedCaptureCause().recovery())
            assertEquals(6L, failure.reportFields()["voice_microphone_owner_session_generation"])
            assertEquals(0L, failure.reportFields()["voice_microphone_owner_model_epoch"])
            assertEquals(1L, failure.reportFields()["voice_microphone_owner_capture_attempt"])
            repeat(50) { assertFalse(mayRecreateVoiceCapture(failure, it + 1, 0)) }
            assertTrue(VoiceMicrophoneLease.isHeld())
            assertFalse(VoiceMicrophoneLease.acquire("replacement"))
        } finally {
            VoiceMicrophoneLease.release("capture")
            VoiceMicrophoneLease.release("replacement")
        }
    }

    @Test fun explicitObservedCausesRetainDifferentRecoveryConditions() {
        fun failure(code: String, muted: Boolean? = null) = LocalVoiceCaptureException("Capture failure", code, "capture_read", systemMicrophoneMuted = muted)
        assertEquals(VoiceCaptureFailureCause.SYSTEM_MUTED, failure("MICROPHONE_CAPTURE_SILENCED", true).observedCaptureCause())
        assertEquals(VoiceCaptureFailureCause.PERMISSION_REVOKED, failure("MICROPHONE_PERMISSION_CHANGED").observedCaptureCause())
        assertEquals(VoiceCaptureFailureCause.RELEASE_UNCONFIRMED, failure("MICROPHONE_RELEASE_TIMEOUT").observedCaptureCause())
        assertEquals(VoiceCaptureFailureCause.AUDIO_ROUTE_INTERRUPTED, failure("MICROPHONE_DEAD_OBJECT").observedCaptureCause())
        assertEquals(VoiceCaptureFailureCause.UNKNOWN, failure("MICROPHONE_LEASE_HELD").observedCaptureCause())
        assertEquals(VoiceCaptureFailureCause.UNKNOWN, failure("MICROPHONE_READ_FAILED").observedCaptureCause())
        assertFalse(failure("MICROPHONE_READ_FAILED").reportFields().containsKey("voice_input_silenced"))
    }

    @Test fun onlyAnotherObservedOwnerEstablishesInternalContentionAndFailedReleaseStaysBlocked() {
        try {
            assertTrue(VoiceMicrophoneLease.acquire("owner"))
            val other = requireNotNull(VoiceMicrophoneLease.acquireObserved("waiter", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 6).blocker)
            val failure = LocalVoiceCaptureException("Held", "MICROPHONE_LEASE_HELD", "capture_lease", microphoneObservation = other)
            assertEquals(VoiceCaptureFailureCause.INTERNAL_OWNER_CONTENTION, failure.observedCaptureCause())
            val same = requireNotNull(VoiceMicrophoneLease.acquireObserved("owner", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 6).blocker)
            assertEquals(VoiceCaptureFailureCause.UNKNOWN, LocalVoiceCaptureException("Held", failure.code, failure.phase, microphoneObservation = same).observedCaptureCause())
            VoiceMicrophoneLease.releaseUnconfirmed("owner")
            val blocked = requireNotNull(VoiceMicrophoneLease.acquireObserved("waiter", VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 6).blocker)
            assertEquals(VoiceCaptureFailureCause.RELEASE_UNCONFIRMED, LocalVoiceCaptureException("Held", failure.code, failure.phase, microphoneObservation = blocked).observedCaptureCause())
            assertEquals(VoiceMicrophoneLease.ReleaseState.HELD, other.releaseState)
        } finally {
            VoiceMicrophoneLease.release("owner")
            VoiceMicrophoneLease.release("waiter")
        }
    }

    @Test fun aTransientDeadRecorderCanRecoverOnceWithoutReplayingAcceptedPcm() {
        val failure = LocalVoiceCaptureException("Route stopped", "MICROPHONE_DEAD_OBJECT", "capture_read", retryable = true)
        assertTrue(mayRecreateVoiceCapture(failure, 1, 0))
        assertFalse(mayRecreateVoiceCapture(failure, 2, 0))
        assertFalse(mayRecreateVoiceCapture(failure, 1, 1))
        assertFalse(mayRecreateVoiceCapture(LocalVoiceCaptureException("Partial PCM", failure.code, failure.phase, retryable = true, capturedSamples = 1), 1, 0))
    }
}
