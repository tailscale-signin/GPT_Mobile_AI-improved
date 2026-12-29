package dev.chungjungsoo.gptmobile.presentation.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHighlightTimelineTest {
    @Test
    fun progressWaitsForPlaybackAndCompletion() {
        val clip = VoiceHighlightTimeline("The new build is available.")
        clip.prepare(1f)
        clip.observe(550, 2_500, 1f)
        assertTrue(clip.state.preparing)
        assertEquals(0L, clip.state.positionMs)
        clip.started()
        clip.observe(1_000, 2_500, .3f)
        assertEquals(1_000L, clip.state.positionMs)
        assertEquals(.4f, clip.state.progress, .0001f)
        assertEquals(.3f, clip.state.level)
        assertFalse(clip.state.estimatedDuration)
        clip.observe(2_500, 2_500, 0f)
        assertTrue(clip.state.progress < 1f)
        assertFalse(clip.state.complete)
        clip.finish()
        assertTrue(clip.state.complete)
        assertFalse(clip.state.playing)
        assertEquals(1f, clip.state.progress)
        assertEquals(2_500L, clip.state.durationMs)
        assertNull(clip.state.level)
    }

    @Test
    fun resumeUsesSpokenWordAndTranslatesNewCaptionOffsets() {
        val clip = VoiceHighlightTimeline("🌲 Your scene is ready")
        clip.started()
        clip.observe(1_100, 2_000, 0f)
        clip.caption(0, clip.text, 8..12)
        assertEquals("scene", clip.text.substring(requireNotNull(clip.state.word)))
        clip.reposition()
        assertEquals("scene is ready", clip.suffix)
        assertFalse(clip.state.playing)
        clip.observe(3_000, 4_000, 1f)
        assertEquals(1_100L, clip.state.positionMs)
        clip.prepare(1f)
        clip.started()
        clip.observe(320, 975, .6f)
        clip.caption(0, clip.suffix, 6..7)
        assertEquals("is", clip.text.substring(requireNotNull(clip.state.word)))
        assertEquals(1_420L, clip.state.positionMs)
        clip.reposition(0f)
        assertEquals(clip.text, clip.suffix)
        assertEquals(0L, clip.state.positionMs)
        assertNull(clip.state.word)
    }

    @Test
    fun repeatedChunksAndUntrustedCuesCannotMoveTheWordIntoAnotherChunk() {
        val clip = VoiceHighlightTimeline("hello again hello again")
        clip.caption(0, "hello again", 0..4)
        assertEquals(0..4, clip.state.word)
        clip.caption(1, "hello again", 0..4)
        assertEquals(12..16, clip.state.word)
        clip.caption(0, "hello again", 6..10)
        assertEquals(12..16, clip.state.word)
        clip.caption(1, "hello again", 0..20)
        assertNull(clip.state.word)
        clip.caption(1, "hello again", null)
        assertNull(clip.state.word)
    }

    @Test
    fun seekSupportsPauseAndReplayWithoutSplittingUnicode() {
        val clip = VoiceHighlightTimeline("One  two  🎉  four")
        clip.started()
        clip.reposition(.5f)
        assertEquals("🎉  four", clip.suffix)
        assertFalse(clip.state.playing)
        clip.reposition(1.2f)
        assertTrue(clip.state.complete)
        clip.reposition(-1f)
        assertFalse(clip.state.complete)
        assertEquals("One  two  🎉  four", clip.suffix)
    }

    @Test
    fun seekingInsideALongWordPrefersTheRenderedRangeToAUniformWordEstimate() {
        val clip = VoiceHighlightTimeline("One two extraordinarily short")
        clip.started()
        clip.observe(3_600, 4_000, .4f)
        clip.caption(0, clip.text, 8..22, 720, 3_500)
        clip.reposition(.8f)
        assertEquals("extraordinarily short", clip.suffix)
        assertEquals(720L, clip.state.positionMs)
        clip.reposition(0f)
        assertEquals(0L, clip.state.positionMs)
    }

    @Test
    fun streamingEstimatesYieldToRealAudioEvenWhenDurationWasUnderestimated() {
        val clip = VoiceHighlightTimeline("A short sentence.")
        clip.prepare(2f)
        assertTrue(clip.state.estimatedDuration)
        clip.started()
        clip.observe(1_000, null, Float.NaN)
        assertNull(clip.state.level)
        assertTrue(clip.state.progress < 1f)
        clip.observe(860, 2_900, 1.5f)
        assertEquals(1_000L, clip.state.positionMs)
        assertEquals(1f, clip.state.level)
        assertEquals(2_900L, clip.state.durationMs)
        assertFalse(clip.state.estimatedDuration)
        clip.finish()
        assertEquals(2_900L, clip.state.positionMs)
    }

    @Test
    fun resumedSegmentKeepsItsRenderedEndEvenWhenTheLastClockTickArrivesEarly() {
        val clip = VoiceHighlightTimeline("The new willow is here")
        clip.started()
        clip.observe(850, 2_400, .3f)
        clip.caption(0, clip.text, 8..13, 700, 1_200)
        clip.reposition()
        assertEquals("willow is here", clip.suffix)
        assertEquals(700L, clip.state.positionMs)
        clip.prepare(1f)
        clip.started()
        clip.observe(1_488, 1_520, .2f)
        clip.finish()
        assertEquals(2_220L, clip.state.durationMs)
        assertEquals(2_220L, clip.state.positionMs)
        clip.reposition(0f)
        clip.started()
        clip.observe(2_100, null, null)
        clip.finish()
        assertEquals(2_100L, clip.state.durationMs)
    }

    @Test
    fun oldSegmentRetractionCannotEraseTheCurrentCaption() {
        val clip = VoiceHighlightTimeline("Watch this. Watch this.")
        clip.caption(0, "Watch this.", 0..4)
        clip.caption(1, "Watch this.", 0..4)
        clip.caption(0, "Watch this.", null)
        assertEquals(12..16, clip.state.word)
        clip.caption(1, "Watch this.", null)
        assertNull(clip.state.word)
    }

    @Test
    fun malformedCaptionCannotResumeInsideASurrogatePair() {
        val clip = VoiceHighlightTimeline("A 🌳 is here")
        clip.started()
        clip.observe(500, 2_000, null)
        clip.caption(0, clip.text, 3..3)
        assertNull(clip.state.word)
        clip.reposition()
        assertEquals("🌳 is here", clip.suffix)
    }

    @Test
    fun interruptionPreservesTheSpokenWordAndASecondFailureBeforeAudioKeepsThatPosition() {
        val clip = VoiceHighlightTimeline("The updated engine is here")
        clip.started()
        clip.observe(1_250, 3_000, .5f)
        clip.caption(0, clip.text, 12..17, 1_150, 1_520)
        clip.pause()
        assertEquals(1_150L, clip.state.positionMs)
        assertEquals("engine is here", clip.suffix)
        clip.prepare(1f)
        clip.pause()
        assertFalse(clip.state.preparing)
        assertEquals("engine is here", clip.suffix)
        clip.prepare(1f)
        clip.started()
        clip.caption(0, clip.suffix, 7..8)
        assertEquals(19..20, clip.state.word)
    }

    @Test
    fun completionBeforeFirstClockSampleRetainsTheEstimate() {
        val clip = VoiceHighlightTimeline("A short announcement")
        val estimate = clip.state.durationMs
        clip.started()
        clip.finish()
        assertEquals(estimate, clip.state.durationMs)
        assertEquals(estimate, clip.state.positionMs)
        assertTrue(clip.state.estimatedDuration)
        assertTrue(clip.state.complete)
    }
}
