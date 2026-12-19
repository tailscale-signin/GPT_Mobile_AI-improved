package dev.chungjungsoo.gptmobile.caption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionResourcesTest {
    private val identity = CaptionIdentity("play-1", "audio-1")

    @Test fun startupBudgetCannotBeRenewedByRetries() {
        val budget = CaptionStartupBudget(identity)
        assertEquals(250_000_000L, budget.request(identity, 1_000_000_000, true, false))
        assertEquals(150_000_000L, budget.request(identity, 1_100_000_000, true, false))
        assertEquals(0L, budget.request(identity, 1_250_000_000, true, false))
        assertEquals(0L, budget.request(identity, 2_000_000_000, true, false))
    }

    @Test fun coldModelAndAlreadyStartedAudioNeverCreateAPlaybackHold() {
        val budget = CaptionStartupBudget(identity)
        assertEquals(0L, budget.request(identity, 1_000_000_000, false, false))
        assertEquals(0L, budget.request(identity, 1_100_000_000, true, true))
        assertEquals(0L, budget.request(identity, 1_200_000_000, true, false))
    }

    @Test fun oldReplayCannotConsumeOrReleaseNewSessionsAllowance() {
        val next = CaptionIdentity("play-2", "audio-1")
        val budget = CaptionStartupBudget(next)
        assertEquals(0L, budget.request(identity, 1_000_000_000, true, false))
        assertEquals(250_000_000L, budget.request(next, 1_100_000_000, true, false))
        budget.release(identity)
        assertEquals(200_000_000L, budget.remaining(next, 1_150_000_000))
    }

    @Test fun rationalMappingCarriesFractionalFramesAcrossSmallChunks() {
        val map = CaptionFrameMapping(24_000, 44_100)
        var total = 0L
        repeat(24_000) { frame -> total += map.chunkFrames(SynthesisFrame(frame.toLong()), SynthesisFrame(frame + 1L)) }
        assertEquals(44_100L, total)
        assertEquals(79_380_000L, map.map(SynthesisFrame(43_200_000)).value)
    }

    @Test fun stereoBytesAndSamplesHaveOneFramePerChannelGroup() {
        assertEquals(120L, CaptionFrameMapping.framesFromSamples(240, 2).value)
        assertEquals(120L, CaptionFrameMapping.framesFromBytes(960, 2, 4).value)
    }

    @Test(expected = IllegalArgumentException::class)
    fun partialFrameIsNotAcceptedAsACompleteWrite() {
        CaptionFrameMapping.framesFromBytes(961, 2, 4)
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsafeFrameMultiplicationIsRejected() {
        CaptionFrameMapping(1, 384_000).map(SynthesisFrame(Long.MAX_VALUE))
    }

    @Test fun sourceAndCandidateLimitsDoNotGrowWithRejectedInput() {
        val session = CaptionSession(identity, 1_000, maxCues = 16, maxSourceCharacters = 100, maxSegments = 2)
        assertTrue(session.updateSource(identity, 0, "a ".repeat(20)))
        assertTrue(session.updateSource(identity, 1, "b"))
        assertFalse(session.updateSource(identity, 2, "c"))
        session.finalizedThrough(identity, 10_000)
        repeat(100) { index ->
            session.offer(identity, listOf(CaptionCue("candidate-$index", 0, 0, 1, index * 10L, index * 10L + 5, CaptionProvenance.ACOUSTIC_ALIGNMENT)), 10_000, 0)
        }
        assertEquals(84L, session.snapshot.diagnostics.evictedCues)
        assertEquals(16, session.offer(identity, emptyList(), 10_000, 10_000).accepted)
    }

    @Test fun completedSourcesRetireWithoutLimitingLongPlaybackToTheSourceCacheSize() {
        val session = CaptionSession(identity, 1_000, maxCues = 16, maxSourceCharacters = 20, maxSegments = 2)
        session.finalizedThrough(identity, 1_800_000)
        repeat(1_800) { segment ->
            assertTrue(session.updateSource(identity, segment, "word"))
            val start = segment * 1_000L
            val word = CaptionCue("word-$segment", segment, 0, 4, start, start + 900, CaptionProvenance.ACOUSTIC_ALIGNMENT)
            assertEquals(1, session.offer(identity, listOf(word), start + 1_000, start + 1_000).accepted)
            val current = session.present(CaptionClockSnapshot(identity, start + 500, 1_800_000, start * 1_000_000 + 500_000_000, true, CaptionClockQuality.TIMESTAMP_LOCKED))
            assertEquals(segment, current.segment)
            assertEquals(0..3, current.wordRange)
        }
        assertTrue(session.replayCues().size <= 16)
        assertFalse(session.updateSource(identity, 0, "stale"))
    }

    @Test fun authoritativeLaterSourceCanRetireAnEarlierSourceThatNeverAligned() {
        val session = CaptionSession(identity, 1_000, maxCues = 16, maxSourceCharacters = 20, maxSegments = 2)
        session.finalizedThrough(identity, 3_000)
        assertTrue(session.updateSource(identity, 0, "missed"))
        assertTrue(session.updateSource(identity, 1, "word"))
        val later = CaptionCue("later", 1, 0, 4, 1_000, 1_900, CaptionProvenance.ACOUSTIC_ALIGNMENT)
        session.offer(identity, listOf(later), 2_000, 2_000)
        // Generating or aligning future source alone cannot evict the first static transcript.
        assertFalse(session.updateSource(identity, 2, "next"))
        session.present(CaptionClockSnapshot(identity, 1_500, 3_000, 1_500_000_000, true, CaptionClockQuality.HEAD_APPROXIMATE))
        assertFalse(session.updateSource(identity, 2, "next"))
        val current = session.present(CaptionClockSnapshot(identity, 1_600, 3_000, 1_600_000_000, true, CaptionClockQuality.TIMESTAMP_LOCKED))
        assertEquals(1, current.segment)
        assertTrue(session.updateSource(identity, 2, "next"))
        assertFalse(session.updateSource(identity, 0, "stale"))
    }
}
