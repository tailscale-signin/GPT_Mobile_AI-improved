package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneLease
import dev.chungjungsoo.gptmobile.data.voice.VoiceNativeEngineGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRepositoryWarmupActivityTest {
    @Test fun microphoneReleaseRequestsAndUnconfirmedCleanupKeepBackgroundPreparationDeferred() {
        val owner = "warmup-microphone-test"
        assertFalse(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        assertTrue(VoiceMicrophoneLease.acquire(owner))
        try {
            assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(false))
            VoiceMicrophoneLease.requestRelease(owner)
            assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(false))
            VoiceMicrophoneLease.releaseUnconfirmed(owner)
            VoiceMicrophoneLease.release("stale-owner")
            assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        } finally {
            VoiceMicrophoneLease.release(owner)
        }
        assertFalse(PhoneRepositoryWarmupActivity.foregroundBusy(false))
    }

    @Test fun nativePreparationYieldsBackgroundWorkOnlyWhileTheGateIsOwned() {
        assertFalse(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        VoiceNativeEngineGate.exclusive {
            assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        }
        assertFalse(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(true))
    }
}
