package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackStartTest {
    @Test fun aCompletedWordReachesTheVisualCursorEvenWhenItsOnsetWasCoalesced() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("Read this")
        val text = "These are the spoken words."
        session.reply("first", text)
        val timed = audio.timedRanges.single()
        audio.starts.last().invoke()
        val end = VoiceCaptionTiming("first", 200, 200, 250, 1_000, 1, true, completedWordRange = 6..8)
        timed(0, text, IntRange.EMPTY, end)
        assertEquals(null, session.state.spokenRange)
        assertEquals(null, session.captionCursors.value.range)
        assertEquals(6..8, session.captionCursors.value.timing?.completedWordRange)
        val next = end.copy(wordStartFrame = 300, wordEndFrame = 400, presentedFrame = 300, completedWordRange = null)
        timed(0, text, 10..12, next)
        assertEquals(10..12, session.captionCursors.value.range)
        assertEquals(null, session.captionCursors.value.timing?.completedWordRange)
        session.stopSpeaking()
        timed(0, text, IntRange.EMPTY, end)
        assertEquals(null, session.captionCursors.value.timing)
        session.close()
    }

    @Test fun failedFallbackReplaysTheSavedAnswerWithoutSubmittingAnotherPromptAndFencesCaptionTiming() {
        val system = ObservedAudio()
        val output = ObservedKokoro()
        val plugin = plugin(system, output).apply { recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE }
        var submissions = 0
        val session = VoiceSession(plugin, {
            submissions++
            true
        }, {}).apply {
            autoContinue = true
            access(true, true, true)
            resume()
        }
        system.listeners.last().final("Read this")
        session.reply("first", "The retained answer.")
        output.errors.single().invoke("Primary failed before audio", true)
        val staleStart = system.starts.single()
        val staleRange = system.ranges.last()
        system.errors.single().invoke("Offline voice unavailable")
        assertEquals(VoicePhase.ERROR, session.state.phase)
        assertEquals("The retained answer.", session.state.reply)
        val originalSubmissions = submissions
        plugin.kokoroVoice = null
        session.replay()
        assertEquals(originalSubmissions, submissions)
        assertEquals(listOf("The retained answer.", "The retained answer."), system.spoken)
        assertEquals(VoicePhase.PREPARING, session.state.phase)
        staleStart()
        staleRange(0, "The retained answer.", 0..2)
        assertEquals(VoicePhase.PREPARING, session.state.phase)
        assertEquals(null, session.state.spokenRange)
        system.starts.last().invoke()
        system.ranges.last()(0, "The retained answer.", 4..11)
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        assertEquals(4..11, session.state.spokenRange)
        session.close()
    }

    @Test fun timedCaptionRefreshesOnlyPresentationSignalsAndRejectsCancelledPlayback() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("Read this")
        val text = "These are the spoken words."
        session.reply("first", text)
        val timed = audio.timedRanges.single()
        val sample = VoiceCaptionTiming("playback", 100, 400, 150, 1_000, 1_000_000_000, true, bufferedEndFrame = 1_000)
        timed(0, text, 6..8, sample)
        assertEquals(null, session.captionCursors.value.timing)
        audio.starts.last().invoke()
        timed(0, text, 6..8, sample)
        assertEquals(6..8, session.captionCursors.value.range)
        assertEquals(sample, session.captionCursors.value.timing)
        val state = session.presentationStates.value
        val frozen = sample.copy(presentedFrame = 200, playing = false)
        timed(0, text, 6..8, frozen)
        assertEquals(frozen, session.captionCursors.value.timing)
        assertEquals(state, session.presentationStates.value)
        session.stopSpeaking()
        timed(0, text, 10..12, sample)
        assertEquals(null, session.captionCursors.value.timing)
        assertEquals(null, session.captionCursors.value.range)
        session.close()
    }

    @Test fun preparingPersistsUntilTheOutputStartsForWholeAndStreamedReplies() {
        for (streaming in listOf(false, true)) {
            val audio = ObservedAudio().apply { streamsReplies = streaming }
            val session = session(audio)
            audio.listeners.last().final("Read my answer")
            session.reply("first", "The complete answer.")
            assertEquals(VoicePhase.PREPARING, session.state.phase)
            session.resume()
            assertEquals("Preparation still owns the half-duplex session", 1, audio.listeners.size)

            audio.starts.last().invoke()
            assertEquals(VoicePhase.SPEAKING, session.state.phase)
            audio.completions.last().invoke()
            assertEquals(VoicePhase.LISTENING, session.state.phase)
            assertEquals(2, audio.listeners.size)
            session.close()
        }
    }

    @Test fun captionsHighlightOnlyAnObservedRangeFromTheCurrentUtterance() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("Read this")
        session.reply("first", "These are the spoken words.")
        val range = audio.ranges.single()
        range(0, "These are the spoken words.", 6..8)
        assertEquals(null, session.state.spokenRange)
        audio.starts.last().invoke()
        range(0, "These are the spoken words.", 6..8)
        assertEquals(6..8, session.state.spokenRange)
        range(0, "These are the spoken words.", 0..4)
        assertEquals(6..8, session.state.spokenRange)
        range(1, "A different utterance", 0..0)
        assertEquals(6..8, session.state.spokenRange)
        range(0, "These are the spoken words.", 10..12)
        assertEquals(10..12, session.state.spokenRange)
        session.stopSpeaking()
        range(0, "These are the spoken words.", 10..12)
        assertEquals(null, session.state.spokenRange)
        session.close()
    }

    @Test fun markupUsesTheSpokenCaptionOffsetsAndClearsDuringSilence() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("Read this")
        session.reply("first", "**Read** the [guide](https://example.org).")
        audio.starts.last().invoke()
        val range = audio.ranges.single()
        range(0, "Read the guide.", 9..13)
        assertEquals("Read the guide.", session.state.playbackCaption)
        assertEquals(9..13, session.state.spokenRange)
        range(0, "Read the guide.", IntRange.EMPTY)
        assertEquals(null, session.state.spokenRange)
        session.close()
    }

    @Test fun cancelledPreparationCannotMarkTheNextTurnAsSpeaking() {
        for (streaming in listOf(false, true)) {
            val audio = ObservedAudio().apply { streamsReplies = streaming }
            val session = session(audio)
            audio.listeners.last().final("First question")
            session.reply("first", "The first answer.")
            val cancelledStart = audio.starts.last()
            val cancelledCompletion = audio.completions.last()
            session.stopSpeaking()
            assertEquals(VoicePhase.LISTENING, session.state.phase)
            audio.listeners.last().final("Second question")
            session.reply("second", "The second answer.")
            cancelledStart()
            cancelledCompletion()
            assertEquals(VoicePhase.PREPARING, session.state.phase)
            assertEquals(2, audio.listeners.size)
            audio.starts.last().invoke()
            assertEquals(VoicePhase.SPEAKING, session.state.phase)
            session.close()
        }
    }

    @Test fun anEarlierChunkStartCannotSkipPreparationOfTheNextChunk() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("Explain this")
        session.streamReply("reply", "Here are four words. ")
        val firstStart = audio.starts.single()
        firstStart()
        session.reply("reply", "Here are four words. This is the final answer.")
        audio.completions.first().invoke()
        assertEquals(2, audio.starts.size)
        assertEquals(VoicePhase.PREPARING, session.state.phase)
        firstStart()
        assertEquals(VoicePhase.PREPARING, session.state.phase)
        audio.starts.last().invoke()
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        session.close()
    }

    @Test fun offlineFallbackUsesItsOwnStartAndRejectsBothCancelledCallbacks() {
        val system = ObservedAudio()
        val output = ObservedKokoro()
        val plugin = plugin(system, output)
        var starts = 0
        plugin.bindPlaybackStarted { starts++ }
        plugin.speak("Read this", {}, { error(it) })
        val nativeStart = output.starts.single()
        assertTrue(plugin.reportsPlaybackStart)
        assertEquals(0, starts)
        output.errors.single().invoke("Use the installed voice", true)
        nativeStart()
        assertEquals(0, starts)
        val fallbackStart = system.starts.single()
        fallbackStart()
        assertEquals(1, starts)
        plugin.stop()
        nativeStart()
        fallbackStart()
        assertEquals(1, starts)
        plugin.close()
    }

    @Test fun streamedFallbackStaysPreparingUntilTheFallbackActuallyStarts() {
        val system = ObservedAudio()
        val output = ObservedKokoro()
        val plugin = plugin(system, output)
        var starts = 0
        plugin.bindPlaybackStarted { starts++ }
        val reply = requireNotNull(plugin.openReply({}, { error(it) }))
        reply.enqueue("Complete words ")
        val nativeStart = output.starts.single()
        output.errors.single().invoke("Use the installed voice", true)
        reply.enqueue("stay in order.")
        assertTrue(system.spoken.isEmpty())
        reply.finish()
        assertEquals(listOf("Complete words stay in order."), system.spoken)
        nativeStart()
        assertEquals(0, starts)
        system.starts.single().invoke()
        assertEquals(1, starts)
        plugin.close()
        system.starts.single().invoke()
        assertEquals(1, starts)
    }

    @Test fun bindingAStartObserverDoesNotCreateTheDeferredNativeEngine() {
        val delegate = ObservedKokoro()
        var created = 0
        var starts = 0
        val output = DeferredKokoroOutput {
            created++
            delegate
        }
        output.bindPlaybackStarted { starts++ }
        assertTrue(output.reportsPlaybackStart)
        assertEquals(0, created)
        output.speak("Hello", KokoroVoice.HEART, {}, { _, _ -> error("Unexpected failure") })
        assertEquals(1, created)
        assertEquals(0, starts)
        delegate.starts.single().invoke()
        assertEquals(1, starts)
        output.close()
    }

    @Test fun anAnswerPreemptsAnUnheardLookupAndIgnoresItsLateCallbacks() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("What is the forecast?")
        assertTrue(session.beginMessage("current"))
        session.offerOpening("other", VoiceThinkingCue("Wrong topic.", lookup = true))
        session.offerOpening("current", VoiceThinkingCue("I’m checking the forecast.", lookup = true))
        val oldStart = audio.starts.single()
        val oldFinish = audio.completions.single()
        session.streamReply("current", "Rain is likely. ")
        oldStart()
        oldFinish()
        assertEquals(listOf("I’m checking the forecast.", "Rain is likely. "), audio.spoken)
        assertEquals(VoicePhase.PREPARING, session.state.phase)
        assertEquals("Rain is likely. ", session.state.reply)
        audio.starts.last().invoke()
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        session.close()
    }

    @Test fun audibleLookupFinishesOnceWhileTheFullAnswerContinuesArriving() {
        val audio = ObservedAudio().apply { streamsReplies = true }
        val session = session(audio)
        audio.listeners.last().final("What is the forecast?")
        session.beginMessage("current")
        val line = "I’m checking the forecast."
        session.offerOpening("current", VoiceThinkingCue(line, lookup = true))
        audio.starts.single().invoke()
        session.streamReply("current", "Rain is likely. ")
        session.reply("current", "Rain is likely. Bring an umbrella.")
        assertEquals(listOf(line), audio.spoken)
        audio.completions.single().invoke()
        assertEquals("Rain is likely. Bring an umbrella.", audio.spoken.drop(1).joinToString(""))
        session.offerOpening("current", VoiceThinkingCue(line, lookup = true))
        assertEquals(1, audio.spoken.count { it == line })
        session.close()
    }

    @Test fun aHeardFrenchAcknowledgmentIsSpokenOnceAndLeavesTheFullReplyInChat() {
        val audio = ObservedAudio().apply { streamsReplies = true }
        val session = session(audio)
        audio.listeners.last().final("Quelle est la capitale ?")
        session.beginMessage("current")
        val cue = VoiceThinkingCue("Un instant.")
        session.offerOpening("current", cue)
        audio.starts.single().invoke()
        assertTrue(session.state.reply.isEmpty())
        session.streamReply("current", "Un inst")
        val answer = "Un instant. La capitale est Paris."
        session.reply("current", answer)
        assertEquals(listOf(cue.text), audio.spoken)
        audio.completions.single().invoke()
        assertEquals(listOf(cue.text, "La capitale est Paris."), audio.spoken)
        assertEquals(answer, session.state.reply)
        session.close()
    }

    @Test fun stoppedLookupCannotResumeSpeechOrConsumeTheReply() {
        val audio = ObservedAudio()
        val session = session(audio)
        audio.listeners.last().final("What is the forecast?")
        session.beginMessage("current")
        session.offerOpening("current", VoiceThinkingCue("I’m checking the forecast.", lookup = true))
        val stale = audio.completions.single()
        session.stopSpeaking()
        session.reply("current", "Rain.")
        stale()
        assertEquals(1, audio.spoken.size)
        assertEquals("Rain.", session.state.reply)
        session.close()
    }

    private fun session(audio: VoiceAudio) = VoiceSession(audio, { true }, {}).apply {
        autoContinue = true
        access(true, true, true)
        resume()
    }

    private fun plugin(system: ObservedAudio, output: KokoroOutput): VoicePluginAudio {
        val local = object : VoiceRecognitionInput {
            override var languageTag = "en-US"
            override fun listen(listener: VoiceAudio.Listener) = listener.ready()
            override fun stop() = Unit
            override fun close() = Unit
        }
        return VoicePluginAudio(system, local, output, system::speakWithFailure) {}.apply { kokoroVoice = KokoroVoice.HEART }
    }

    private class ObservedAudio : VoiceAudio {
        override val reportsPlaybackStart = true
        override var streamsReplies = false
        private var observer: (() -> Unit)? = null
        val listeners = mutableListOf<VoiceAudio.Listener>()
        val ranges = mutableListOf<(Int, String, IntRange) -> Unit>()
        val timedRanges = mutableListOf<(Int, String, IntRange, VoiceCaptionTiming) -> Unit>()
        override fun bindTimedSpokenRange(spoken: ((Int, String, IntRange, VoiceCaptionTiming) -> Unit)?) {
            spoken?.let(timedRanges::add)
        }
        override fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) {
            spoken?.let(ranges::add)
        }
        val starts = mutableListOf<() -> Unit>()
        val completions = mutableListOf<() -> Unit>()
        val errors = mutableListOf<(String) -> Unit>()
        val spoken = mutableListOf<String>()
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            observer = started
        }
        override fun listen(listener: VoiceAudio.Listener) {
            listeners += listener
            listener.ready()
        }
        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
            starts += requireNotNull(observer)
            completions += complete
            errors += error
            spoken += text
        }
        override fun openReply(complete: () -> Unit, error: (String) -> Unit): VoiceReplyPlayback? {
            if (!streamsReplies) return null
            starts += requireNotNull(observer)
            completions += complete
            return object : VoiceReplyPlayback {
                override fun enqueue(text: String) {
                    spoken += text
                }
                override fun finish() = Unit
            }
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    private class ObservedKokoro : KokoroOutput {
        override val reportsPlaybackStart = true
        private var observer: (() -> Unit)? = null
        val starts = mutableListOf<() -> Unit>()
        val errors = mutableListOf<(String, Boolean) -> Unit>()
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            observer = started
        }
        override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) {
            starts += requireNotNull(observer)
            errors += error
        }
        override fun openReply(voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit): VoiceReplyPlayback {
            starts += requireNotNull(observer)
            errors += error
            return object : VoiceReplyPlayback {
                override fun enqueue(text: String) = Unit
                override fun finish() = Unit
            }
        }
        override fun stop() = Unit
        override fun close() = Unit
    }
}
