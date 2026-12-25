package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLiveCaptionHealthTest {
    private fun key(word: Int) = VoiceCaptionCueIdentity(0, 0, word * 4, word * 4 + 3)

    @Test fun visibleFallbackIsIdentifiedSeparatelyFromOptionalAcousticQualification() {
        val health = VoiceLiveCaptionHealth()
        health.presented(key(0), VoiceWordCueProvenance.ESTIMATED, 100, 200, 150, 0, true)
        assertEquals("Estimated word timing · refining", health.snapshot(true).timingLabel)
        health.alignmentStatus(0, PocketCaptionStatus.PACK_UNAVAILABLE)
        assertEquals("Estimated word timing · alignment unavailable", health.snapshot(true).timingLabel)
        health.alignmentStatus(0, PocketCaptionStatus.ACOUSTIC_REJECTION)
        assertEquals("Estimated word timing · refinement incomplete", health.snapshot(true).timingLabel)
        health.alignmentStatus(0, PocketCaptionStatus.ALIGNED)
        health.aligned(key(0), 100, 200, 300, 0)
        assertEquals("Estimated word timing · alignment arrived late", health.snapshot(true).timingLabel)
        health.aligned(key(1), 300, 400, 300, 0)
        health.presented(key(1), VoiceWordCueProvenance.FORCED_ALIGNMENT, 300, 400, 350, 0, true)
        assertEquals("Acoustic word timing observed", health.snapshot(true).timingLabel)
        assertEquals(1, health.snapshot(true).presentedEstimatedSpans)
        assertEquals(1, health.snapshot(true).presentedAlignedWords)
    }

    @Test fun phraseDeliveryIsRouteScopedAndNeverCountedAsAWord() {
        val health = VoiceLiveCaptionHealth()
        health.phraseDelivered(key(0), 1, false)
        health.phraseDelivered(key(0), 0, true)
        assertEquals(0, health.snapshot(true).presentedPhraseSpans)
        repeat(2) { health.phraseDelivered(key(1), 1, true) }
        val snapshot = health.snapshot(true)
        assertEquals(1, snapshot.presentedPhraseSpans)
        assertEquals(0, snapshot.presentedEstimatedSpans)
        assertEquals(0, snapshot.presentedAlignedWords)
        assertEquals(0, snapshot.analyzedWords)
        assertTrue(snapshot.timingLabel.startsWith("Phrase timing"))
        health.route(2)
        assertEquals(0, health.snapshot(true).presentedPhraseSpans)
    }

    @Test fun arrivalUsesPresentedAudioAndCountsRepeatedCorrectionsOnlyOnce() {
        val health = VoiceLiveCaptionHealth()
        health.aligned(key(0), 100, 200, 50, 0)
        health.aligned(key(0), 100, 200, 250, 0)
        health.aligned(key(1), 300, 400, 350, 0)
        health.aligned(key(2), 500, 600, 600, 0)
        val snapshot = health.snapshot(true)
        assertEquals(3, snapshot.analyzedWords)
        assertEquals(1, snapshot.beforeOnsetWords)
        assertEquals(1, snapshot.duringWordWords)
        assertEquals(1, snapshot.expiredWords)
    }

    @Test fun stalePausedExpiredAndRepeatedPresentationCallbacksCannotInflateLiveWords() {
        val health = VoiceLiveCaptionHealth()
        health.presented(key(0), VoiceWordCueProvenance.FORCED_ALIGNMENT, 100, 200, 150, 0, false)
        health.presented(key(0), VoiceWordCueProvenance.FORCED_ALIGNMENT, 100, 200, 200, 0, true)
        assertEquals(0, health.snapshot(true).presentedAlignedWords)
        repeat(3) { health.presented(key(0), VoiceWordCueProvenance.FORCED_ALIGNMENT, 100, 200, 150, 0, true) }
        assertEquals(1, health.snapshot(true).presentedAlignedWords)
        health.route(1)
        health.presented(key(1), VoiceWordCueProvenance.FORCED_ALIGNMENT, 200, 300, 250, 0, true)
        assertEquals(0, health.snapshot(true).presentedAlignedWords)
    }

    @Test fun replayAndOutputRouteChangesDoNotReuseEarlierTimingOrStatus() {
        val first = VoiceLiveCaptionHealth()
        first.alignmentStatus(0, PocketCaptionStatus.ALIGNED)
        first.aligned(key(0), 100, 200, 50, 0)
        val replay = VoiceLiveCaptionHealth()
        assertEquals(0, replay.snapshot(true).analyzedWords)
        first.route(2)
        first.alignmentStatus(1, PocketCaptionStatus.NATIVE_ERROR)
        first.aligned(key(1), 200, 300, 100, 1)
        assertEquals(2L, first.snapshot(true).routeEpoch)
        assertEquals(0, first.snapshot(true).analyzedWords)
        assertNull(first.snapshot(true).alignmentStatus)
    }

    @Test fun missingPacksAndLateAnalysisHaveDifferentActionableHealth() {
        val health = VoiceLiveCaptionHealth()
        health.alignmentStatus(0, PocketCaptionStatus.PACK_UNAVAILABLE)
        assertEquals("Word alignment unavailable", health.snapshot(true).timingLabel)
        health.alignmentStatus(0, PocketCaptionStatus.ALIGNED)
        health.aligned(key(0), 100, 200, 300, 0)
        assertEquals("Word alignment arrived after speech", health.snapshot(true).timingLabel)
        assertFalse(health.snapshot(false).timingLabel.contains("Acoustic"))
    }

    @Test fun boundedCountsDiscloseIncompleteObservationWithoutEvictingAndRecountingWords() {
        val health = VoiceLiveCaptionHealth(1)
        health.aligned(key(0), 100, 200, 50, 0)
        health.aligned(key(1), 200, 300, 50, 0)
        health.aligned(key(0), 100, 200, 300, 0)
        assertEquals(1, health.snapshot(true).analyzedWords)
        assertTrue(health.snapshot(true).observationsLimited)
    }

    @Test fun acousticQueueKeepsAudioFramesAndReportsOnlyUsefulLiveWordIntervals() {
        val queue = VoicePcmCaptions(preferAcousticCorrections = true)
        queue.appendStream(0, "one two", 0, listOf(VoiceStreamCue(0..6, 0, 1_000, VoiceWordCueProvenance.SYNTHESIS_SEGMENT, startByte = 0, endByte = 7)), 1_000)
        queue.consumed(300)
        val cues = listOf(
            VoicePcmCue(50, 0, "one two", 0..2, 150, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3),
            VoicePcmCue(400, 0, "one two", 4..6, 600, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 4, 7)
        )
        val observed = requireNotNull(queue.replaceStreamObserved(0, 0, 7, cues))
        assertEquals(1, observed.expiredWords)
        val health = VoiceLiveCaptionHealth()
        for (cue in cues) health.aligned(cue.healthIdentity(), cue.frame, cue.endFrame, 300, 0)
        val live = requireNotNull(queue.consumed(450))
        health.presented(live.healthIdentity(), live.provenance, live.frame, live.endFrame, 450, 0, true)
        assertEquals(1, health.snapshot(true).presentedAlignedWords)
        assertEquals(1, health.snapshot(true).expiredWords)
        assertEquals(1_000L, queue.streamStart())
        assertNull(queue.consumed(500, advancing = false))
    }
}
