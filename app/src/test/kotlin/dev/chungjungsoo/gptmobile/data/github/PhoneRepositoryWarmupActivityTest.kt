package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneLease
import dev.chungjungsoo.gptmobile.data.voice.VoiceNativeEngineGate
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackWork
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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

    @Test fun cloudConversationDefersIndexingUntilLastForegroundRequestFinishes() = runTest {
        val first = dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.enter()
        val second = dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.enter()
        try {
            assertEquals(PhoneRepositoryWarmupQueue.Next.DEFERRED_FOREGROUND, PhoneRepositoryWarmupActivity.deferred(false))
            val ready = async { PhoneRepositoryWarmupActivity.awaitAvailable { !PhoneRepositoryWarmupActivity.foregroundBusy(false) } }
            runCurrent()
            first.close()
            runCurrent()
            assertFalse(ready.isCompleted)
            second.close()
            runCurrent()
            assertTrue(ready.await())
        } finally {
            first.close()
            second.close()
        }
    }

    @Test fun nativePreparationYieldsBackgroundWorkOnlyWhileTheGateIsOwned() {
        assertFalse(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        VoiceNativeEngineGate.exclusive {
            assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        }
        assertFalse(PhoneRepositoryWarmupActivity.foregroundBusy(false))
        assertTrue(PhoneRepositoryWarmupActivity.foregroundBusy(true))
    }

    @Test fun releaseWakesAnExistingWaiterWithoutPollingAndDoesNotAuthorizeWork() = runTest {
        var checks = 0
        val playback = VoicePlaybackWork.acquire()
        val waiting = async {
            PhoneRepositoryWarmupActivity.awaitAvailable {
                checks++
                !PhoneRepositoryWarmupActivity.foregroundBusy(false)
            }
        }
        try {
            runCurrent()
            assertFalse(waiting.isCompleted)
            val before = checks
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(before, checks)
            playback.close()
            runCurrent()
            assertTrue(waiting.await())
            assertTrue(checks > before)
        } finally {
            playback.close()
            waiting.cancel()
        }
    }

    @Test fun waitDeadlineIsBoundedAndCancellationDoesNotConvertIntoAvailability() = runTest {
        val timeout = async { PhoneRepositoryWarmupActivity.awaitAvailable(Long.MAX_VALUE) { false } }
        runCurrent()
        advanceTimeBy(29_999)
        assertFalse(timeout.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(timeout.await())
        val cancelled = async { PhoneRepositoryWarmupActivity.awaitAvailable { false } }
        runCurrent()
        cancelled.cancel()
        runCurrent()
        assertTrue(cancelled.isCancelled)
    }
}
