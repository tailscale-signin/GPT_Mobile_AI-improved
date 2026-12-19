package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackWorkTest {
    @Test fun overlappingPlaybackAndWorkerOwnersRemainBusyUntilBothRetire() {
        assertFalse(VoicePlaybackWork.hasActiveWork())
        val playback = VoicePlaybackWork.acquire()
        val worker = VoicePlaybackWork.acquire()
        try {
            assertTrue(VoicePlaybackWork.hasActiveWork())
            playback.close()
            assertTrue(VoicePlaybackWork.hasActiveWork())
            playback.close()
            assertTrue(VoicePlaybackWork.hasActiveWork())
            worker.close()
            assertFalse(VoicePlaybackWork.hasActiveWork())
            val successor = VoicePlaybackWork.acquire()
            try {
                worker.close()
                playback.close()
                assertTrue(VoicePlaybackWork.hasActiveWork())
            } finally {
                successor.close()
            }
            assertFalse(VoicePlaybackWork.hasActiveWork())
        } finally {
            playback.close()
            worker.close()
        }
    }
}
