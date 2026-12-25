package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionPlaybackReceiptTest {
    @Test fun interruptionEmitsOneTerminalReceiptAndKeepsTheCompleteWrittenAnswer() {
        Fixture().use { fixture ->
            fixture.begin()
            val staleRange = requireNotNull(fixture.audio.timed)
            val staleCompletion = requireNotNull(fixture.audio.complete)
            fixture.audio.started?.invoke()
            fixture.emit(4..6, raw = 150)
            assertTrue(fixture.observations.isEmpty())
            fixture.session.stopSpeaking()
            val observation = fixture.observations.single()
            assertEquals(VoicePlaybackOutcome.INTERRUPTED, observation.outcome)
            assertEquals(fixture.owner, observation.owner)
            assertEquals(fixture.text, observation.sourceText)
            assertEquals(4, observation.presentedPrefixEnd)
            assertEquals(fixture.text, fixture.session.state.reply)
            assertNull(fixture.session.state.spokenRange)
            staleRange(0, fixture.text, 8..12, fixture.timing(250))
            staleCompletion()
            fixture.session.close()
            assertEquals(1, fixture.observations.size)
        }
    }

    @Test fun captionDisplayOffsetAndUntimedSystemCallbacksDoNotInventAHeardPrefix() {
        for (timed in listOf(false, true)) {
            Fixture().use { fixture ->
                fixture.begin()
                fixture.audio.started?.invoke()
                if (timed) fixture.emit(4..6, raw = 50) else fixture.audio.range?.invoke(0, fixture.text, 4..6)
                assertEquals(4..6, fixture.session.state.spokenRange)
                fixture.session.interrupt()
                assertNull(fixture.observations.single().presentedPrefixEnd)
            }
        }
    }

    @Test fun actualDrainCompletionIsDistinctFromWrittenGenerationCompletion() {
        Fixture().use { fixture ->
            fixture.begin()
            assertTrue(fixture.session.state.replyComplete)
            assertTrue(fixture.observations.isEmpty())
            fixture.audio.started?.invoke()
            fixture.audio.complete?.invoke()
            assertEquals(VoicePlaybackOutcome.COMPLETED, fixture.observations.single().outcome)
            fixture.session.close()
            assertEquals(1, fixture.observations.size)
        }
    }

    @Test fun supersededGenerationCannotPublishProgressOrCompletionIntoTheNewReply() {
        Fixture().use { fixture ->
            fixture.begin()
            fixture.audio.started?.invoke()
            val previous = requireNotNull(fixture.audio.timed)
            val completion = requireNotNull(fixture.audio.complete)
            val nextOwner = fixture.owner.copy(runId = "new-run", ownershipFence = 8)
            assertTrue(fixture.session.beginMessage(nextOwner.messageKey, manual = true, playbackOwner = nextOwner))
            fixture.session.reply(nextOwner.messageKey, fixture.text)
            previous(0, fixture.text, 8..12, fixture.timing(250))
            completion()
            assertEquals(1, fixture.observations.size)
            assertEquals(fixture.owner, fixture.observations.single().owner)
            fixture.session.stopSpeaking()
            assertEquals(nextOwner, fixture.observations.last().owner)
            assertNull(fixture.observations.last().presentedPrefixEnd)
        }
    }

    @Test fun anUnmatchedMessageOwnerCannotWritePlaybackEvidence() {
        Fixture().use { fixture ->
            assertTrue(fixture.session.beginMessage("unbound", manual = true, playbackOwner = fixture.owner))
            fixture.session.reply("unbound", fixture.text)
            fixture.session.stopSpeaking()
            assertTrue(fixture.observations.isEmpty())
        }
    }

    private class Fixture : AutoCloseable {
        val owner = VoicePlaybackOwner(1, 3, "voice-run", -1, 7)
        val text = "One two three."
        val audio = Audio()
        val observations = mutableListOf<VoicePlaybackObservation>()
        val session = VoiceSession(audio, { error("Unexpected prompt") }, {}).apply {
            playbackObserver = observations::add
            access(true, false, true)
        }
        fun begin() {
            assertTrue(session.beginMessage(owner.messageKey, manual = true, playbackOwner = owner))
            session.reply(owner.messageKey, text)
        }
        fun timing(raw: Long) = VoiceCaptionTiming("audio", 100, 200, 150, 1000, 1, true, rawPresentedFrame = raw)
        fun emit(range: IntRange, raw: Long) = requireNotNull(audio.timed).invoke(0, text, range, timing(raw))
        override fun close() = session.close()
    }

    private class Audio : VoiceAudio {
        override val streamsReplies = true
        override val reportsPlaybackStart = true
        var timed: TimedSpokenRangeObserver? = null
        var range: ((Int, String, IntRange) -> Unit)? = null
        var started: (() -> Unit)? = null
        var complete: (() -> Unit)? = null
        override fun listen(listener: VoiceAudio.Listener) = error("Unexpected microphone")
        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = kotlin.error("Expected streamed reply")
        override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
            timed = spoken
        }
        override fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) {
            range = spoken
        }
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            this.started = started
        }
        override fun openReply(complete: () -> Unit, error: (String) -> Unit): VoiceReplyPlayback {
            this.complete = complete
            return object : VoiceReplyPlayback {
                override fun enqueue(text: String) = Unit
                override fun finish() = Unit
            }
        }
        override fun stop() = Unit
        override fun close() = Unit
    }
}
