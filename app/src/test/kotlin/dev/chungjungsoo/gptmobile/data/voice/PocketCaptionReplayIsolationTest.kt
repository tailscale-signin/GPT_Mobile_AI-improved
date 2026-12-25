package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PocketCaptionReplayIsolationTest {
    private val pcm = FloatArray(16) { it * .01f }

    private fun word(startByte: Int, endByte: Int, startFrame: Long, endFrame: Long) =
        VoiceWordCue(startByte, endByte, startFrame, endFrame, VoiceWordCueProvenance.FORCED_ALIGNMENT)

    @Test fun lateMeasurementsCannotMixDifferentPlaybackTimelines() {
        PocketCaptionReplay().use { replay ->
            val first = requireNotNull(replay.begin("one two", "en-US", 0, 1f))
            val oldFirst = word(0, 3, 0, 4)
            val oldSecond = word(4, 7, 5, 8)
            first.remember(listOf(oldFirst, oldSecond), 0, pcm)
            val second = requireNotNull(replay.begin("one two", "en-US", 0, 1f))
            val newFirst = word(0, 3, 1, 6)
            second.remember(listOf(newFirst), 0, pcm)
            // An older alignment callback completes after the new run measured its word.
            first.remember(listOf(oldSecond), 0, pcm)

            val third = requireNotNull(replay.begin("one two", "en-US", 0, 1f))
            val seen = LinkedBlockingQueue<VoiceWordCue>()
            third.observe(0, pcm, { true }, seen::add)
            assertEquals(newFirst, seen.poll(2, TimeUnit.SECONDS))
            assertNull(seen.poll(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun conflictingAcousticWindowsCannotLeaveOverlappingCachedWords() {
        PocketCaptionReplay().use { replay ->
            val phrase = requireNotNull(replay.begin("one two", "en-US", 0, 1f))
            val first = word(0, 3, 0, 7)
            val second = word(4, 7, 7, 12)
            phrase.remember(listOf(first, second), 0, pcm)
            val correctedSecond = word(4, 7, 5, 12)
            phrase.remember(listOf(correctedSecond), 0, pcm)

            val repeated = requireNotNull(replay.begin("one two", "en-US", 0, 1f))
            val seen = LinkedBlockingQueue<VoiceWordCue>()
            repeated.observe(0, pcm, { true }, seen::add)
            assertEquals(correctedSecond, seen.poll(2, TimeUnit.SECONDS))
            assertNull(seen.poll(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun identicalWordAudioDoesNotAuthorizeAnUnrelatedIncrementalPrefix() {
        PocketCaptionReplay().use { replay ->
            val initial = requireNotNull(replay.begin(null, "en-US", 0, 1f))
            initial.append("one two")
            val cue = word(4, 7, 5, 12)
            initial.remember(listOf(cue), 0, pcm)

            for (prefix in listOf("six two", "one two")) {
                val repeated = requireNotNull(replay.begin(null, "en-US", 0, 1f))
                repeated.append(prefix)
                val seen = LinkedBlockingQueue<VoiceWordCue>()
                repeated.observe(0, pcm, { true }, seen::add)
                if (prefix == "one two") {
                    assertEquals(cue, seen.poll(2, TimeUnit.SECONDS))
                } else {
                    assertNull(seen.poll(100, TimeUnit.MILLISECONDS))
                }
            }
        }
    }
}
