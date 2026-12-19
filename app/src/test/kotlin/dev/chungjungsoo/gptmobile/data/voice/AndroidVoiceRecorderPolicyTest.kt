package dev.chungjungsoo.gptmobile.data.voice

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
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
class AndroidVoiceRecorderPolicyTest {
    @Test fun foregroundRecognitionRequestsPrivateInputWithoutChangingItsSpeechFormat() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val recorder = createAudioRecorder(context, 16_000)
        try {
            assertTrue(recorder.isPrivacySensitive)
            assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, recorder.audioSource)
            assertEquals(16_000, recorder.sampleRate)
            assertEquals(AudioFormat.ENCODING_PCM_16BIT, recorder.audioFormat)
            assertEquals(1, recorder.channelCount)
        } finally {
            recorder.release()
        }
    }

    @Test fun interruptionMonitoringKeepsItsPrivateCommunicationSource() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val recorder = createAudioRecorder(context, 16_000, echoCancellation = true)
        try {
            assertTrue(recorder.isPrivacySensitive)
            assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, recorder.audioSource)
        } finally {
            recorder.release()
        }
    }

    @Test fun privateInputDoesNotBypassRevokedMicrophonePermission() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertThrows(SecurityException::class.java) { createAudioRecorder(context, 16_000) }
        assertThrows(SecurityException::class.java) { createAudioRecorder(context, 16_000, echoCancellation = true) }
    }

    @Test fun platformRecognitionDefaultsAreNotPrivateWithoutTheExplicitRequest() {
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(16_000)
            .build()
        try {
            assertTrue(!recorder.isPrivacySensitive)
        } finally {
            recorder.release()
        }
    }
}
