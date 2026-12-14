package dev.chungjungsoo.gptmobile.data.voice

import android.Manifest
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class AndroidVoiceCaptureTest {
    @Test fun silencedInputNeverReopensWithoutAnExplicitNewAttempt() {
        val silenced = LocalVoiceCaptureException("silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true)
        assertFalse(mayRecreateVoiceCapture(silenced, 1, 0))
        assertFalse(mayRecreateVoiceCapture(silenced, 2, 0))
        assertFalse(mayRecreateVoiceCapture(silenced, 3, 0))
        assertFalse(mayRecreateVoiceCapture(silenced, 2, 1))
        assertFalse(mayRecreateVoiceCapture(LocalVoiceCaptureException("partial", silenced.code, silenced.phase, retryable = true, capturedSamples = 1), 2, 0))
    }

    @Test fun diagnosticCountsFollowActualReadsAndDeniedFocusWithoutCapturingAudio() {
        val fixture = Fixture()
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        val probe = trace.advance(1, reset = true)
        probe.engine(VoiceDiagnosticTrace.Engine.LOCAL)
        probe.captureAttempt()
        fixture.capture.bindDiagnostics(probe)
        doAnswer {
            val buffer = it.getArgument<ShortArray>(0)
            val offset = it.getArgument<Int>(1)
            buffer.fill(0, offset, offset + 800)
            buffer.fill(1, offset, offset + 400)
            800
        }.`when`(fixture.record).read(any(ShortArray::class.java), anyInt(), anyInt(), eq(AudioRecord.READ_NON_BLOCKING))
        try {
            fixture.capture.start()
            assertTrue(fixture.capture.read().isEmpty())
            assertEquals(1600, fixture.capture.read().size)
            val fields = trace.incidentFields()
            assertEquals("DENIED", fields["voice_focus_result"])
            assertEquals(true, fields["voice_permission_granted"])
            assertEquals(false, fields["voice_input_silenced"])
            assertEquals(2L, fields["voice_read_calls"])
            assertEquals(1600L, fields["voice_captured_samples"])
            assertEquals(800L, fields["voice_nonzero_samples"])
            trace.advance(2, reset = true).engine(VoiceDiagnosticTrace.Engine.LOCAL)
            fixture.capture.read()
            assertFalse("voice_read_calls" in trace.incidentFields())
        } finally {
            fixture.capture.close()
            trace.close()
        }
    }

    @Test fun deniedOutputFocusDoesNotBlockPermittedRecordingOrPcm() {
        val fixture = Fixture()
        try {
            fixture.capture.start()
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record).startRecording()
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
            val request = ArgumentCaptor.forClass(AudioFocusRequest::class.java)
            verify(fixture.manager).requestAudioFocus(request.capture())
            verify(fixture.manager).abandonAudioFocusRequest(request.value)
        } finally {
            fixture.capture.close()
        }
        verify(fixture.record).release()
    }

    @Test fun microphonePermissionStillPreventsFocusAndRecorderAdmission() {
        val fixture = Fixture()
        shadowOf(fixture.context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        try {
            assertThrows(SecurityException::class.java) { fixture.capture.start() }
            assertEquals(0, fixture.recorderCreations)
            verify(fixture.manager, never()).requestAudioFocus(any(AudioFocusRequest::class.java))
            verify(fixture.record, never()).startRecording()
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun permissionRevokedDuringConfigurationBlocksTheDefaultRecorderFactory() {
        val context = RuntimeEnvironment.getApplication()
        val manager = mock(AudioManager::class.java)
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        `when`(manager.requestAudioFocus(any(AudioFocusRequest::class.java))).thenReturn(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val capture = AndroidVoiceCapture(
            context = context,
            manager = manager,
            minimumBufferSize = {
                shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
                3200
            }
        )
        capture.bindDiagnostics(trace.advance(1, reset = true))
        val request = ArgumentCaptor.forClass(AudioFocusRequest::class.java)
        try {
            val failure = assertThrows(SecurityException::class.java) { capture.start() }
            assertEquals("Microphone permission was revoked before recorder creation.", failure.message)
            val incident = IssueReportContext.fromFields("VOICE_STATE", trace.incidentFields(), 1000)
            assertEquals(5, incident.schemaVersion)
            assertEquals(JsonPrimitive(false), incident.diagnostics?.values?.get("voice_permission_granted"))
            assertTrue(capture.read().isEmpty())
            verify(manager).requestAudioFocus(request.capture())
            verify(manager, never()).abandonAudioFocusRequest(any(AudioFocusRequest::class.java))
        } finally {
            capture.close()
            trace.close()
        }
        verify(manager).abandonAudioFocusRequest(request.value)
    }

    @Test fun recorderSecurityExceptionDoesNotInventPermissionRevocation() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        fixture.capture.bindDiagnostics(trace.advance(1, reset = true))
        val original = SecurityException("Android denied recording while permission remained granted")
        doThrow(original).`when`(fixture.record).startRecording()
        try {
            val failure = assertThrows(SecurityException::class.java) { fixture.capture.start() }
            assertSame(original, failure)
            val incident = IssueReportContext.fromFields("VOICE_STATE", trace.incidentFields(), 1000)
            assertEquals(5, incident.schemaVersion)
            assertEquals(JsonPrimitive(true), incident.diagnostics?.values?.get("voice_permission_granted"))
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
        } finally {
            fixture.capture.close()
            trace.close()
        }
        verify(fixture.record).release()
        verify(fixture.manager).abandonAudioFocusRequest(any(AudioFocusRequest::class.java))
    }

    @Test fun permissionRegrantAllowsANewCaptureAfterPermissionRejection() {
        val rejected = Fixture()
        shadowOf(rejected.context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        try {
            assertThrows(SecurityException::class.java) { rejected.capture.start() }
            assertEquals(0, rejected.recorderCreations)
            verify(rejected.manager, never()).requestAudioFocus(any(AudioFocusRequest::class.java))
        } finally {
            rejected.capture.close()
        }
        val restored = Fixture()
        try {
            restored.capture.start()
            assertEquals(1, restored.recorderCreations)
            verify(restored.record).startRecording()
            assertArrayEquals(FloatArray(1600) { .5f }, restored.capture.read(), 0f)
        } finally {
            restored.capture.close()
        }
        verify(restored.record).release()
        verify(rejected.record, never()).startRecording()
    }

    @Test fun focusLossDuringTheFocusRequestCannotStartARecorder() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        `when`(fixture.manager.requestAudioFocus(any(AudioFocusRequest::class.java))).thenAnswer {
            val request = it.getArgument<AudioFocusRequest>(0)
            val listener = ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(request, "getOnAudioFocusChangeListener")
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertEquals("MICROPHONE_FOCUS_LOST", failure.code)
            assertEquals(0, fixture.recorderCreations)
            verify(fixture.record, never()).startRecording()
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun cancellationDuringTheFocusRequestCannotStartARecorder() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        `when`(fixture.manager.requestAudioFocus(any(AudioFocusRequest::class.java))).thenAnswer {
            fixture.capture.stop()
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        try {
            fixture.capture.start()
            assertEquals(0, fixture.recorderCreations)
            assertTrue(fixture.capture.read().isEmpty())
            verify(fixture.record, never()).startRecording()
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun deniedOutputFocusDoesNotHideAnUninitializedRecorder() {
        val fixture = Fixture()
        `when`(fixture.record.state).thenReturn(AudioRecord.STATE_UNINITIALIZED)
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertEquals("MICROPHONE_UNINITIALIZED", failure.code)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, failure.audioFocusResult)
            verify(fixture.record, never()).startRecording()
        } finally {
            fixture.capture.close()
        }
        verify(fixture.record).release()
    }

    @Test fun deniedOutputFocusDoesNotHideARecorderStartFailure() {
        val fixture = Fixture()
        doThrow(IllegalStateException("unavailable")).`when`(fixture.record).startRecording()
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertEquals("MICROPHONE_START_FAILED", failure.code)
            assertEquals("capture_start", failure.phase)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, failure.audioFocusResult)
        } finally {
            fixture.capture.close()
        }
        verify(fixture.record).release()
    }

    @Test fun aRecorderThatDidNotEnterRecordingCannotProducePcm() {
        val fixture = Fixture()
        `when`(fixture.record.recordingState).thenReturn(AudioRecord.RECORDSTATE_STOPPED)
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertEquals("MICROPHONE_NOT_RECORDING", failure.code)
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun systemSilencedInputStopsBeforeAnyPcmIsRead() {
        val fixture = Fixture()
        fixture.silenced = true
        try {
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.start() }
            assertEquals("MICROPHONE_CAPTURE_SILENCED", failure.code)
            assertEquals("capture_start", failure.phase)
            assertFalse(failure.retryable)
            assertFalse(mayRecreateVoiceCapture(failure, 1, 0))
            assertEquals(0L, failure.capturedSamples)
            assertTrue(fixture.capture.read().isEmpty())
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
            verify(fixture.record).stop()
        } finally {
            fixture.capture.close()
        }
        verify(fixture.record).release()
    }

    @Test fun persistentSilencingAfterRecordingStartsIsNotAnAppLeaseConflict() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        try {
            fixture.capture.start()
            fixture.silenced = true
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.read() }
            assertEquals("MICROPHONE_CAPTURE_SILENCED", failure.code)
            assertEquals("capture_read", failure.phase)
            assertEquals(0L, failure.capturedSamples)
            assertFalse(failure.retryable)
            assertFalse(mayRecreateVoiceCapture(failure, 1, 0))
            assertTrue(requireNotNull(failure.message).contains("even though recording started"))
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
        } finally {
            fixture.capture.close()
        }
        verify(fixture.record).release()
    }

    @Test fun inputRouteCanRecoverBeforeTheFirstReadWithoutRecreatingTheRecorder() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        try {
            fixture.capture.start()
            var observations = 0
            fixture.observeSilence = { ++observations == 1 }
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).stop()
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun silencedInputReportsPermissionRevocationInsteadOfBusyBeforeReading() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        fixture.capture.bindDiagnostics(trace.advance(1, reset = true))
        try {
            fixture.capture.start()
            fixture.silenced = true
            shadowOf(fixture.context).denyPermissions(Manifest.permission.RECORD_AUDIO)
            assertThrows(SecurityException::class.java) { fixture.capture.read() }
            assertEquals(false, trace.incidentFields()["voice_permission_granted"])
            assertTrue(fixture.capture.read().isEmpty())
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
            verify(fixture.record).stop()
        } finally {
            fixture.capture.close()
            trace.close()
        }
    }

    @Test fun permissionRevokedDuringRouteSettlingCannotAdmitTheRecoveredInput() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        fixture.capture.bindDiagnostics(trace.advance(1, reset = true))
        try {
            fixture.capture.start()
            var observations = 0
            fixture.observeSilence = {
                if (++observations == 1) {
                    true
                } else {
                    shadowOf(fixture.context).denyPermissions(Manifest.permission.RECORD_AUDIO)
                    false
                }
            }
            assertThrows(SecurityException::class.java) { fixture.capture.read() }
            assertEquals(false, trace.incidentFields()["voice_permission_granted"])
            assertTrue(fixture.capture.read().isEmpty())
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
            verify(fixture.record).stop()
        } finally {
            fixture.capture.close()
            trace.close()
        }
    }

    @Test fun permissionRevokedDuringASilencedReadDiscardsItsPcm() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        fixture.capture.bindDiagnostics(trace.advance(1, reset = true))
        fixture.beforeRead = {
            fixture.silenced = true
            shadowOf(fixture.context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        }
        try {
            fixture.capture.start()
            assertThrows(SecurityException::class.java) { fixture.capture.read() }
            assertEquals(false, trace.incidentFields()["voice_permission_granted"])
            assertEquals(1L, trace.incidentFields()["voice_read_calls"])
            assertEquals(0L, trace.incidentFields()["voice_captured_samples"])
            assertTrue(fixture.capture.drainPending().isEmpty())
            assertTrue(fixture.capture.read().isEmpty())
            verify(fixture.record).stop()
        } finally {
            fixture.capture.close()
            trace.close()
        }
    }

    @Test fun stoppingWhileTheInputRouteIsSettlingDoesNotReadAudio() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        try {
            fixture.capture.start()
            var observations = 0
            fixture.observeSilence = {
                if (++observations == 2) fixture.capture.stop()
                true
            }
            assertTrue(fixture.capture.read().isEmpty())
            verify(fixture.record, never()).read(any(ShortArray::class.java), anyInt(), anyInt(), anyInt())
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun twoBriefSilencesBeforeFirstAcceptedAudioShareTheSameRecorder() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        var observations = 0
        fixture.observeSilence = { ++observations in setOf(1, 4) }
        try {
            fixture.capture.start()
            assertTrue(fixture.capture.read().isEmpty())
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).stop()
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun transientSilencingDuringFirstReadDiscardsThatBufferAndKeepsTheRecorder() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        fixture.capture.bindDiagnostics(trace.advance(1, reset = true))
        try {
            fixture.capture.start()
            var observations = 0
            fixture.beforeRead = {
                fixture.beforeRead = null
                fixture.observeSilence = { ++observations == 1 }
            }
            assertTrue(fixture.capture.read().isEmpty())
            assertEquals(1L, trace.incidentFields()["voice_read_calls"])
            assertEquals(0L, trace.incidentFields()["voice_captured_samples"])
            assertEquals(0L, trace.incidentFields()["voice_nonzero_samples"])
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
            assertEquals(2L, trace.incidentFields()["voice_read_calls"])
            assertEquals(1600L, trace.incidentFields()["voice_captured_samples"])
            assertEquals(1600L, trace.incidentFields()["voice_nonzero_samples"])
            assertEquals(1, fixture.recorderCreations)
            verify(fixture.record, never()).stop()
        } finally {
            fixture.capture.close()
            trace.close()
        }
    }

    @Test fun inputSilencedDuringReadNeverReachesTheSpeechDecoder() {
        val fixture = Fixture()
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        val probe = trace.advance(1, reset = true)
        fixture.capture.bindDiagnostics(probe)
        `when`(fixture.manager.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
        `when`(fixture.manager.isMicrophoneMute).thenReturn(false)
        fixture.beforeRead = { fixture.silenced = true }
        try {
            fixture.capture.start()
            val failure = assertThrows(LocalVoiceCaptureException::class.java) { fixture.capture.read() }
            assertEquals("MICROPHONE_CAPTURE_SILENCED", failure.code)
            assertEquals("capture_read", failure.phase)
            assertEquals(0L, failure.capturedSamples)
            assertTrue(fixture.capture.read().isEmpty())
            val report = requireNotNull(IssueReportContext.fromFields("VOICE_STATE", trace.incidentFields(), 1000).diagnostics)
            assertEquals(JsonPrimitive(false), report.values["voice_silenced_system_mic_muted"])
            assertEquals(JsonPrimitive("IN_COMMUNICATION"), report.values["voice_silenced_audio_mode"])
            assertEquals(JsonPrimitive(1), report.values["voice_read_calls"])
            assertEquals(JsonPrimitive(0), report.values["voice_captured_samples"])
            assertEquals(JsonPrimitive(0), report.values["voice_nonzero_samples"])
            assertTrue(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics.SILENCED_INPUT_FEATURE in report.requiredServiceFeatures())
            probe.captureAttempt()
            assertFalse("voice_silenced_audio_mode" in trace.incidentFields())
            assertFalse("voice_silenced_system_mic_muted" in trace.incidentFields())
            verify(fixture.record).stop()
        } finally {
            fixture.capture.close()
            trace.close()
        }
    }

    @Test fun cancellationDuringReadDiscardsPcmWithoutReportingAPolicyFailure() {
        val fixture = Fixture()
        fixture.beforeRead = {
            fixture.silenced = true
            fixture.capture.stop()
        }
        try {
            fixture.capture.start()
            assertTrue(fixture.capture.read().isEmpty())
            verify(fixture.record).stop()
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun missingRecordingConfigurationDoesNotInventAnInputPolicyDenial() {
        val fixture = Fixture()
        `when`(fixture.record.activeRecordingConfiguration).thenReturn(null)
        try {
            fixture.capture.start()
            assertArrayEquals(FloatArray(1600) { .5f }, fixture.capture.read(), 0f)
        } finally {
            fixture.capture.close()
        }
    }

    @Test fun grantedOutputFocusIsAbandonedWhenCaptureCloses() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        fixture.capture.start()
        val request = ArgumentCaptor.forClass(AudioFocusRequest::class.java)
        verify(fixture.manager).requestAudioFocus(request.capture())
        verify(fixture.manager, never()).abandonAudioFocusRequest(any(AudioFocusRequest::class.java))
        fixture.capture.close()
        verify(fixture.manager).abandonAudioFocusRequest(request.value)
        verify(fixture.record).release()
    }

    @Test fun failedRecorderReleaseRemainsUnconfirmedAndIsNeverRetried() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        fixture.capture.start()
        val original = IllegalStateException("native recorder release failed")
        doThrow(original).`when`(fixture.record).release()
        assertSame(original, assertThrows(IllegalStateException::class.java) { fixture.capture.close() })
        assertSame(original, assertThrows(IllegalStateException::class.java) { fixture.capture.close() })
        assertTrue(fixture.capture.read().isEmpty())
        verify(fixture.record).release()
        verify(fixture.manager).abandonAudioFocusRequest(any(AudioFocusRequest::class.java))
    }

    @Test fun failedFocusCleanupDoesNotReplaceTheRecorderReleaseFailure() {
        val fixture = Fixture(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        fixture.capture.start()
        val original = IllegalStateException("native recorder release failed")
        val focusFailure = IllegalStateException("focus cleanup failed")
        doThrow(original).`when`(fixture.record).release()
        doThrow(focusFailure).`when`(fixture.manager).abandonAudioFocusRequest(any(AudioFocusRequest::class.java))
        val failure = assertThrows(IllegalStateException::class.java) { fixture.capture.close() }
        assertSame(original, failure)
        assertEquals(listOf(focusFailure), failure.suppressed.toList())
        assertSame(original, assertThrows(IllegalStateException::class.java) { fixture.capture.close() })
        verify(fixture.record).release()
        verify(fixture.manager).abandonAudioFocusRequest(any(AudioFocusRequest::class.java))
    }

    private class Fixture(focusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
        val context = RuntimeEnvironment.getApplication()
        val manager = mock(AudioManager::class.java)
        val record = mock(AudioRecord::class.java)
        private val configuration = mock(AudioRecordingConfiguration::class.java)
        var recorderCreations = 0
        var silenced = false
        var observeSilence: (() -> Boolean)? = null
        var beforeRead: (() -> Unit)? = null
        private var recording = false
        val capture = AndroidVoiceCapture(context, manager, { 3200 }) {
            recorderCreations++
            assertEquals(16_000, it)
            record
        }

        init {
            shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
            `when`(manager.requestAudioFocus(any(AudioFocusRequest::class.java))).thenReturn(focusResult)
            `when`(record.state).thenReturn(AudioRecord.STATE_INITIALIZED)
            `when`(record.recordingState).thenAnswer { if (recording) AudioRecord.RECORDSTATE_RECORDING else AudioRecord.RECORDSTATE_STOPPED }
            `when`(record.activeRecordingConfiguration).thenReturn(configuration)
            `when`(configuration.isClientSilenced).thenAnswer { observeSilence?.invoke() ?: silenced }
            doAnswer {
                recording = true
                null
            }.`when`(record).startRecording()
            doAnswer {
                recording = false
                null
            }.`when`(record).stop()
            `when`(record.read(any(ShortArray::class.java), anyInt(), anyInt(), eq(AudioRecord.READ_NON_BLOCKING))).thenAnswer {
                beforeRead?.invoke()
                val buffer = it.getArgument<ShortArray>(0)
                val offset = it.getArgument<Int>(1)
                val count = it.getArgument<Int>(2)
                buffer.fill(16_384, offset, offset + count)
                count
            }
        }
    }
}
