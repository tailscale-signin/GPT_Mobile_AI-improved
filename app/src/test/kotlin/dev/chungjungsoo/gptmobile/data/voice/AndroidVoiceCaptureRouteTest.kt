package dev.chungjungsoo.gptmobile.data.voice

import android.Manifest
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34, 36])
class AndroidVoiceCaptureRouteTest {
    @Test fun appSelectedCommunicationRouteCanSettleBeforeTheFirstRead() {
        val fixture = Fixture()
        fixture.owned = true
        var observations = 0
        fixture.silencing = { ++observations == 1 }
        try {
            fixture.capture.start()
            assertEquals(0, fixture.reads)
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
            assertEquals(1, fixture.reads)
            verify(exactly = 1) { fixture.record.startRecording() }
            verify(exactly = 0) { fixture.record.stop() }
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun unrelatedCommunicationModeCannotAcquireTheRouteGrace() {
        val fixture = Fixture()
        fixture.silencing = { true }
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertEquals("MICROPHONE_CAPTURE_SILENCED", failure.code)
            assertFalse(failure.retryable)
            assertEquals(0, fixture.reads)
            assertTrue(fixture.capture.read().isEmpty())
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun exhaustedOwnedRouteWaitRequiresManualRetryAfterAvailabilityChanges() {
        val blocked = Fixture()
        blocked.owned = true
        var observations = 0
        blocked.silencing = {
            observations++
            true
        }
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { blocked.capture.start() }
            assertEquals("MICROPHONE_CAPTURE_SILENCED", failure.code)
            assertFalse(failure.retryable)
            assertFalse(mayRecreateVoiceCapture(failure, 1, 0))
            assertTrue(observations in 2..42)
            assertEquals(0, blocked.reads)
            verify(exactly = 1) { blocked.record.startRecording() }
        } finally {
            blocked.capture.close()
        }
        verify(exactly = 1) { blocked.record.release() }

        val restored = Fixture()
        restored.owned = true
        try {
            restored.capture.start()
            assertArrayEquals(FloatArray(1600) { .5f }, restored.capture.read(), 0f)
            assertEquals(1, restored.reads)
        } finally {
            restored.capture.close()
        }
    }

    @Test fun privateCaptureStillHonorsSystemMuteAndTelephoneCalls() {
        for ((mode, muted) in listOf(AudioManager.MODE_IN_CALL to false, AudioManager.MODE_IN_COMMUNICATION to true)) {
            val fixture = Fixture()
            fixture.owned = true
            fixture.mode = mode
            fixture.muted = muted
            fixture.silencing = { true }
            try {
                val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
                assertFalse(failure.retryable)
                assertEquals(0, fixture.reads)
            } finally {
                fixture.capture.close()
            }
        }
    }

    @Test fun withdrawnRouteOwnershipEndsTheWaitWithoutReadingAudio() {
        val fixture = Fixture()
        fixture.owned = true
        var observations = 0
        fixture.silencing = {
            if (++observations > 1) fixture.owned = false
            true
        }
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertFalse(failure.retryable)
            assertEquals(0, fixture.reads)
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun cancellationWhileAnOwnedRouteSettlesNeverReadsPcm() {
        val fixture = Fixture()
        fixture.owned = true
        var observations = 0
        fixture.silencing = {
            if (++observations > 1) fixture.capture.stop()
            true
        }
        try {
            fixture.capture.start()
            assertTrue(fixture.capture.read().isEmpty())
            assertEquals(0, fixture.reads)
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun aSilencedFirstBufferIsDiscardedWhileTheOwnedRouteRecovers() {
        val fixture = Fixture()
        fixture.owned = true
        try {
            fixture.capture.start()
            fixture.duringRead = {
                fixture.duringRead = null
                var observations = 0
                fixture.silencing = { ++observations == 1 }
            }
            assertTrue(fixture.capture.read().isEmpty())
            assertEquals(1, fixture.reads)
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
            assertEquals(2, fixture.reads)
            verify(exactly = 1) { fixture.record.startRecording() }
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun anOwnedRouteCannotRestartAfterAcceptingEvenAPartialBuffer() {
        val fixture = Fixture()
        fixture.owned = true
        fixture.readLimit = 800
        try {
            fixture.capture.start()
            assertTrue(fixture.capture.read().isEmpty())
            fixture.silencing = { true }
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.read() }
            assertEquals(800L, failure.capturedSamples)
            assertFalse(failure.retryable)
            assertFalse(mayRecreateVoiceCapture(failure, 1, 0))
            assertEquals(1, fixture.reads)
            assertArrayEquals(FloatArray(800) { .5f }, fixture.capture.drainPending(), 0f)
        } finally {
            fixture.capture.close()
        }
    }

    private class Fixture {
        val context = RuntimeEnvironment.getApplication()
        val manager = mockk<AudioManager>(relaxed = true)
        val record = mockk<AudioRecord>(relaxed = true)
        private val configuration = mockk<AudioRecordingConfiguration>()
        var owned = false
        var mode = AudioManager.MODE_IN_COMMUNICATION
        var muted = false
        var silencing: () -> Boolean = { false }
        var duringRead: (() -> Unit)? = null
        var reads = 0
        var readLimit = 1600
        private var recording = false
        val capture = AndroidVoiceCapture(context, manager, { 3200 }, ownsCommunicationRoute = { owned }) { record }

        init {
            shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
            every { manager.mode } answers { mode }
            every { manager.isMicrophoneMute } answers { muted }
            every { manager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            every { record.state } returns AudioRecord.STATE_INITIALIZED
            every { record.recordingState } answers { if (recording) AudioRecord.RECORDSTATE_RECORDING else AudioRecord.RECORDSTATE_STOPPED }
            every { record.activeRecordingConfiguration } returns configuration
            every { configuration.isClientSilenced } answers { silencing() }
            every { record.startRecording() } answers { recording = true }
            every { record.stop() } answers { recording = false }
            every { record.read(any<ShortArray>(), any(), any(), AudioRecord.READ_NON_BLOCKING) } answers {
                reads++
                duringRead?.invoke()
                val buffer = firstArg<ShortArray>()
                val offset = secondArg<Int>()
                val count = minOf(thirdArg<Int>(), readLimit)
                buffer.fill(16_384, offset, offset + count)
                count
            }
        }
    }
}
