package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.caption.CaptionTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTimestampPollingTest {
    private val clock = VoicePlaybackClock(1_000)

    private fun probe(ms: Long, frame: Long?, stampMs: Long = ms, head: Long = ms, written: Long = head, interrupted: Boolean = false): VoicePlaybackPosition {
        assertTrue(clock.timestampDue(ms, true, interrupted))
        return clock.position(head, frame, stampMs.takeIf { frame != null }?.times(1_000_000), ms * 1_000_000, true, interrupted, written, ms)
    }

    @Test fun rejectedSuccessfulProbeCannotLoseAnEntireThreeSecondReply() {
        val stale = probe(20_000, 0, stampMs = 4_000, head = 0)
        assertEquals(CaptionClockQuality.HEAD_APPROXIMATE, stale.quality)
        val first = probe(20_100, 80, head = 100)
        assertEquals(CaptionClockQuality.HEAD_APPROXIMATE, first.quality)
        assertFalse(first.captionPresenting)
        assertEquals(100L, first.phraseFrames)
        val pair = probe(20_200, 180, head = 200)
        assertEquals("audio_timestamp", pair.basis)
        assertEquals(CaptionClockQuality.ACQUIRING, pair.quality)
        val locked = clock.position(212, null, null, 20_212_000_000L, true)
        assertEquals(192L, locked.captionFrames)
        assertTrue(locked.captionPresenting)
        assertFalse(clock.timestampDue(30_199, true, false))
        assertTrue(clock.timestampDue(30_200, true, false))
    }

    @Test fun repeatedRegressiveUnwrittenAndFutureReadingsCannotEstablishLock() {
        probe(100, 100)
        assertFalse(clock.timestampDue(199, true, false))
        assertFalse(probe(200, 100, stampMs = 100).captionPresenting)
        assertFalse(probe(300, 80).captionPresenting)
        assertFalse(probe(400, 390, written = 380).captionPresenting)
        assertFalse(probe(500, 420, stampMs = 701).captionPresenting)
        assertEquals("playback_head", probe(600, 580).basis)
        assertEquals("audio_timestamp", probe(700, 680).basis)
    }

    @Test fun routePauseAndInterruptionEachRequireFreshAdvancingSamples() {
        probe(100, 80)
        probe(200, 180)
        clock.routeChanged()
        assertEquals("playback_head", probe(212, 192).basis)
        assertEquals("audio_timestamp", probe(312, 292).basis)
        assertFalse(clock.timestampDue(320, false, false))
        clock.position(320, null, null, 320_000_000, false)
        assertEquals("playback_head", probe(332, 312).basis)
        assertEquals("audio_timestamp", probe(432, 412).basis)
        assertEquals("playback_head", probe(444, 424, interrupted = true).basis)
        assertEquals("audio_timestamp", probe(544, 524).basis)
    }

    @Test fun aFailedRefreshKeepsTheAnchorButRetriesBeforeItExpires() {
        probe(100, 80)
        probe(200, 180)
        val failed = probe(10_200, null)
        assertEquals("audio_timestamp", failed.basis)
        assertEquals(10_180L, failed.captionFrames)
        assertTrue(clock.timestampDue(10_300, true, false))
        probe(10_300, 10_280)
        probe(10_400, 10_380)
        assertFalse(clock.timestampDue(10_500, true, false))
    }

    @Test fun starvingTrackDropsTheLongPollIntervalAndCannotAdvanceFromQueuedPcm() {
        probe(100, 80)
        probe(200, 180)
        clock.position(212, null, null, 212_000_000, true)
        clock.position(212, null, null, 232_000_000, true)
        val stall = clock.position(212, null, null, 350_000_000, true, acceptedFrames = 800)
        assertEquals(CaptionClockQuality.STALLED, stall.quality)
        assertFalse(stall.presenting)
        assertTrue(clock.timestampDue(351, true, false))
        assertEquals("playback_head", probe(351, null, head = 212, written = 800).basis)
    }

    @Test fun coarseFrameFollowsHeadAfterRouteLossWithoutInventingMeasuredWords() {
        probe(100, 80)
        probe(200, 180)
        val trusted = clock.position(220, null, null, 220_000_000, true)
        clock.routeChanged()
        val approximate = probe(250, null, head = 350, written = 290)
        assertEquals(trusted.captionFrames, approximate.captionFrames)
        assertEquals(290L, approximate.phraseFrames)
        assertTrue(approximate.presenting)
        assertFalse(approximate.captionPresenting)
        val starved = probe(400, null, head = 350, written = 290)
        assertFalse(starved.presenting)
        assertEquals(290L, starved.phraseFrames)
        val acquired = probe(500, 260, head = 450)
        val corrected = probe(600, 360, head = 550)
        assertTrue(corrected.clockEpoch > acquired.clockEpoch)
        assertEquals(360L, corrected.captionFrames)
    }

    @Test fun livePocketSessionFollowsTheCorrectPhraseOnRouteLossThenOnlyTheCurrentWord() {
        val sync = PocketCaptionSync("route-test", 1_000)
        val text = "one two three"
        val phrases = listOf(
            VoiceStreamCue(0..2, 0, 260, VoiceWordCueProvenance.SYNTHESIS_SEGMENT),
            VoiceStreamCue(4..6, 260, 480, VoiceWordCueProvenance.SYNTHESIS_SEGMENT),
            VoiceStreamCue(8..12, 480, 900, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
        )
        sync.append(0, text, 0, phrases, 1_000)
        val words = phrases.map {
            VoicePcmCue(it.startFrame, 0, text, it.range, it.endFrame, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, it.range.first, it.range.last + 1)
        }
        sync.align(0, words, false)
        fun show(position: VoicePlaybackPosition, ms: Long) = sync.present(position, 1_000, ms * 1_000_000, clock.routeEpoch, CaptionTransport.PLAYING, false)

        assertEquals(0..2, show(probe(100, 80), 100).phraseRange)
        show(probe(200, 180), 200)
        val locked = show(clock.position(220, null, null, 220_000_000, true), 220)
        assertEquals(0..2, locked.wordRange)
        clock.routeChanged()
        val coarse = show(probe(300, null), 300)
        assertEquals(locked.presentedFrame, coarse.presentedFrame)
        assertEquals(CaptionPrecision.PHRASE_ONLY, coarse.precision)
        assertEquals(4..6, coarse.phraseRange)
        assertFalse(coarse.voiceTiming(1_000, 1_000)!!.second.allowsWordHighlight())
        show(probe(400, 380), 400)
        show(probe(500, 480), 500)
        val resumed = show(clock.position(520, null, null, 520_000_000, true), 520)
        assertEquals(CaptionPrecision.WORD_ALIGNED, resumed.precision)
        assertEquals(8..12, resumed.wordRange)
        assertTrue(resumed.voiceTiming(1_000, 1_000)!!.second.showsSpokenWord())
    }

    @Test fun unsupportedRouteBacksOffAndKeepsCheckingForRecovery() {
        repeat(10) { probe(it * 100L, null) }
        assertFalse(clock.timestampDue(1_000, true, false))
        assertEquals("playback_head", probe(1_900, 1_800).basis)
        assertEquals("audio_timestamp", probe(2_000, 1_900).basis)
    }
}
