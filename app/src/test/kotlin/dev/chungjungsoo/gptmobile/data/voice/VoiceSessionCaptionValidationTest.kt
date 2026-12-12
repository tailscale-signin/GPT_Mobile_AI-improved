package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionCaptionValidationTest {
    @Test fun malformedRangesCannotClearTheCurrentWordOrPoisonFollowingCues() {
        for (timed in listOf(false, true)) {
            for (invalid in listOf(-1..1, 30..33, 1..100, Int.MAX_VALUE..Int.MAX_VALUE)) {
                Fixture(timed).use { fixture ->
                    fixture.emit(0..2)
                    val before = fixture.session.state
                    val cursor = fixture.session.captionCursors.value
                    fixture.emit(invalid)
                    assertEquals(before, fixture.session.state)
                    assertEquals(cursor, fixture.session.captionCursors.value)
                    fixture.emit(4..6)
                    assertEquals(4..6, fixture.session.state.spokenRange)
                }
            }
        }
    }

    @Test fun splitSurrogateRangesCannotHideOrBlockTheFollowingValidEmoji() {
        for (timed in listOf(false, true)) {
            for (invalid in listOf(4..4, 5..5)) {
                Fixture(timed, "One 🙂 two.").use { fixture ->
                    fixture.emit(0..2)
                    val cursor = fixture.session.captionCursors.value
                    fixture.emit(invalid)
                    assertEquals(0..2, fixture.session.state.spokenRange)
                    assertEquals(cursor, fixture.session.captionCursors.value)
                    fixture.emit(4..5)
                    assertEquals(4..5, fixture.session.state.spokenRange)
                    fixture.emit(7..9)
                    assertEquals(7..9, fixture.session.state.spokenRange)
                }
            }
        }
    }

    @Test fun mismatchedMappedTextCannotReplaceOrClearTheCurrentWord() {
        for (timed in listOf(false, true)) {
            for (range in listOf(4..6, IntRange.EMPTY)) {
                Fixture(timed).use { fixture ->
                    fixture.emit(0..2)
                    val before = fixture.session.state
                    val cursor = fixture.session.captionCursors.value
                    fixture.emit(range, text = "Six ten four.")
                    assertEquals(before, fixture.session.state)
                    assertEquals(cursor, fixture.session.captionCursors.value)
                    fixture.emit(4..6)
                    assertEquals(4..6, fixture.session.state.spokenRange)
                }
            }
        }
    }

    @Test fun unmappedLaterSegmentCannotPreventTheNextRealCue() {
        for (timed in listOf(false, true)) {
            Fixture(timed).use { fixture ->
                fixture.emit(0..2)
                val before = fixture.session.state
                val cursor = fixture.session.captionCursors.value
                fixture.emit(0..3, index = 5, text = "Foreign segment.")
                assertEquals(before, fixture.session.state)
                assertEquals(cursor, fixture.session.captionCursors.value)
                fixture.emit(8..12, index = 999)
                assertEquals(before, fixture.session.state)
                assertEquals(cursor, fixture.session.captionCursors.value)
                fixture.emit(4..6)
                assertEquals(4..6, fixture.session.state.spokenRange)
            }
        }
    }

    @Test fun invalidFirstCallbackCannotClaimTheStreamBeforeItsRealSource() {
        for (timed in listOf(false, true)) {
            Fixture(timed).use { fixture ->
                val before = fixture.session.state
                val cursor = fixture.session.captionCursors.value
                fixture.emit(0..2, index = 3, text = "Different reply.")
                assertEquals(before, fixture.session.state)
                assertEquals(cursor, fixture.session.captionCursors.value)
                fixture.emit(0..2, index = 999)
                assertEquals(before, fixture.session.state)
                assertEquals(cursor, fixture.session.captionCursors.value)
                fixture.emit(0..2, index = -1)
                assertEquals(before, fixture.session.state)
                assertEquals(cursor, fixture.session.captionCursors.value)
                fixture.emit(0..2)
                assertEquals(0..2, fixture.session.state.spokenRange)
            }
        }
    }

    @Test fun rejectedFutureRangesLeaveTheNextRealUtteranceEligible() {
        val first = "One two three. "
        val second = "Four five six."
        for (timed in listOf(false, true)) {
            Fixture(timed, first + second, first).use { fixture ->
                assertEquals(listOf(first, second), fixture.segments)
                fixture.emit(0..2, text = first)
                val before = fixture.session.state
                val cursor = fixture.session.captionCursors.value
                fixture.emit(30..33, index = 1, text = second)
                assertEquals(before, fixture.session.state)
                assertEquals(cursor, fixture.session.captionCursors.value)
                fixture.emit(0..3, index = 1, text = second)
                assertEquals(first.length..first.length + 3, fixture.session.state.spokenRange)
                fixture.emit(IntRange.EMPTY, text = first)
                assertEquals(first.length..first.length + 3, fixture.session.state.spokenRange)
                fixture.emit(5..8, index = 1, text = second)
                assertEquals(first.length + 5..first.length + 8, fixture.session.state.spokenRange)
            }
        }
    }

    @Test fun currentSourceSilenceAndPlaybackReplacementKeepTheirLifecycle() {
        for (timed in listOf(false, true)) {
            Fixture(timed).use { fixture ->
                fixture.emit(0..2)
                fixture.emit(IntRange.EMPTY)
                assertNull(fixture.session.state.spokenRange)
                fixture.emit(4..6)
                assertEquals(4..6, fixture.session.state.spokenRange)
                val oldTimed = fixture.timedObserver
                val oldUntimed = fixture.observer
                val oldPresentation = fixture.session.state.captionPresentationId
                fixture.session.replay()
                assertTrue(fixture.session.state.captionPresentationId != oldPresentation)
                assertNull(fixture.session.state.spokenRange)
                if (timed) {
                    requireNotNull(oldTimed)(0, fixture.text, 8..12, fixture.timing)
                } else {
                    requireNotNull(oldUntimed)(0, fixture.text, 8..12)
                }
                assertNull(fixture.session.state.spokenRange)
                fixture.emit(0..2)
                assertEquals(0..2, fixture.session.state.spokenRange)
            }
        }
    }

    @Test fun staleTimedCallbacksCannotAdvanceOrClearTheCurrentCaption() {
        Fixture(true).use { fixture ->
            val observer = requireNotNull(fixture.timedObserver)
            val current = fixture.timing.copy(presentedFrame = 200, observedAtNanos = 100, routeEpoch = 2, rawPresentedFrame = 200)
            observer(0, fixture.text, 0..2, current)
            assertEquals(0..2, fixture.session.state.spokenRange)
            val accepted = fixture.session.captionCursors.value
            for (stale in listOf(
                current.copy(playbackId = "retired", presentedFrame = 250, observedAtNanos = 110),
                current.copy(routeEpoch = 1, presentedFrame = 250, observedAtNanos = 110),
                current.copy(observedAtNanos = 99, presentedFrame = 250),
                current.copy(presentedFrame = 199, observedAtNanos = 110),
                current.copy(presentedFrame = 250, observedAtNanos = 110, rawPresentedFrame = 199)
            )) {
                observer(0, fixture.text, 4..6, stale)
                observer(0, fixture.text, IntRange.EMPTY, stale)
                assertEquals(0..2, fixture.session.state.spokenRange)
                assertEquals(accepted, fixture.session.captionCursors.value)
            }

            val silence = current.copy(presentedFrame = 350, observedAtNanos = 150)
            observer(0, fixture.text, IntRange.EMPTY, silence)
            assertNull(fixture.session.state.spokenRange)
            observer(0, fixture.text, 4..6, current.copy(presentedFrame = 300, observedAtNanos = 140))
            assertNull(fixture.session.state.spokenRange)
            observer(0, fixture.text, 4..6, silence.copy(presentedFrame = 400, observedAtNanos = 160))
            assertEquals(4..6, fixture.session.state.spokenRange)

            fixture.session.replay()
            val replay = requireNotNull(fixture.timedObserver)
            replay(0, fixture.text, 0..2, fixture.timing.copy(playbackId = "replay"))
            assertEquals(0..2, fixture.session.state.spokenRange)
        }
    }

    private class Fixture(private val timed: Boolean, val text: String = "One two three.", firstSegment: String? = null) : AutoCloseable {
        var observer: ((Int, String, IntRange) -> Unit)? = null
        var timedObserver: TimedSpokenRangeObserver? = null
        val segments = mutableListOf<String>()
        val timing = VoiceCaptionTiming("current", 0, 1_000, 10, 1_000, 1, true)
        private val audio = object : VoiceAudio {
            override val streamsReplies = true
            override fun listen(listener: VoiceAudio.Listener) = error("Unexpected microphone")
            override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = kotlin.error("Expected streaming")
            override fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) {
                observer = spoken
            }
            override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
                timedObserver = spoken
            }
            override fun openReply(complete: () -> Unit, error: (String) -> Unit) = object : VoiceReplyPlayback {
                override fun enqueue(text: String) {
                    segments += text
                }
                override fun finish() = Unit
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val session = VoiceSession(audio, { error("Unexpected prompt") }, {})

        init {
            session.access(true, false, true)
            assertTrue(session.beginMessage("caption-validation", manual = true))
            firstSegment?.let { session.streamReply("caption-validation", it) }
            session.reply("caption-validation", text)
            assertEquals(text, segments.joinToString(""))
            assertEquals(VoicePhase.SPEAKING, session.state.phase)
        }

        fun emit(range: IntRange, index: Int = 0, text: String = this.text) {
            if (timed) requireNotNull(timedObserver)(index, text, range, timing) else requireNotNull(observer)(index, text, range)
        }

        override fun close() = session.close()
    }
}
