package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceCaption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionTest {
    @Test fun switchingModesKeepsReviewDraftIsolatedAndDoesNotStartRecording() {
        val output = Audio()
        val voice = VoiceSession(output, { error("Nothing submitted") }, {})
        try {
            voice.access(true, false, true)
            voice.restore("Draft for chat", "", review = true, pending = false)
            voice.switchTranslationDraft(true)
            assertFalse(voice.state.hasDraft)
            assertTrue(voice.state.transcript.isEmpty())
            voice.prepareDraft = { _, ready -> ready(VoiceDraftPreparation()) }
            assertTrue(voice.stageTranslation("Abrir a porta"))
            voice.switchTranslationDraft(false)
            assertEquals("Draft for chat", voice.state.transcript)
            assertNull(voice.state.translationPrompt)
            assertTrue(voice.state.hasDraft)
            voice.switchTranslationDraft(true)
            assertEquals("Abrir a porta", voice.state.transcript)
            assertEquals("Abrir a porta", voice.state.translationPrompt?.text)
            assertTrue(output.listeners.isEmpty())
        } finally {
            voice.close()
        }
    }

    @Test fun typedTranslationNeverNeedsRecordingPermissionOrStudioApproval() {
        val output = Audio()
        val admitted = mutableListOf<String>()
        var finish: ((VoiceDraftPreparation) -> Unit)? = null
        val voice = VoiceSession(output, { admitted.add(it) }, {})
        try {
            voice.access(true, false, true)
            assertFalse(voice.stageTranslation("Open the door."))
            voice.translationOnly = true
            assertFalse(voice.stageTranslation("Open the door."))
            voice.prepareDraft = { _, ready -> finish = ready }
            voice.reviewStudio = { error("A translation is never an action") }
            assertTrue(voice.stageTranslation("Open the door."))
            assertTrue(voice.stageTranslation("Close the door."))
            voice.sendDraft()
            assertEquals(VoicePhase.FINALIZING, voice.state.phase)
            voice.access(true, false, true)
            assertFalse(voice.stageTranslation("Interrupt"))
            requireNotNull(finish)(VoiceDraftPreparation())
            requireNotNull(finish)(VoiceDraftPreparation())
            assertEquals(listOf("Close the door."), admitted)
            assertEquals(VoicePhase.THINKING, voice.state.phase)
            assertTrue(output.listeners.isEmpty())
            assertFalse(voice.stageTranslation("Interrupt"))
        } finally {
            voice.close()
        }
    }

    @Test fun restoringMicrophoneAccessCannotReviveAnAutomaticTranslation() {
        val output = Audio()
        val admitted = mutableListOf<String>()
        val callbacks = mutableListOf<(VoiceDraftPreparation) -> Unit>()
        val voice = VoiceSession(output, { admitted.add(it) }, {})
        try {
            voice.access(true, true, true)
            voice.translationOnly = true
            voice.editBeforeSend = false
            voice.prepareDraft = { _, ready -> callbacks += ready }
            voice.listenForConversation()
            output.listeners.single().final("Bom dia")
            assertEquals(VoicePhase.FINALIZING, voice.state.phase)
            voice.access(true, false, true)
            assertEquals(VoicePhase.PAUSED, voice.state.phase)
            assertEquals("Bom dia", voice.state.transcript)
            voice.access(true, true, true)
            callbacks.single()(VoiceDraftPreparation(commit = { error("Revoked capture committed") }))
            assertTrue(admitted.isEmpty())
            assertTrue(voice.stageTranslation("Good morning"))
            voice.sendDraft()
            voice.access(true, false, true)
            assertEquals(2, callbacks.size)
            callbacks.first()(VoiceDraftPreparation(commit = { error("Stale capture replaced typed text") }))
            callbacks.last()(VoiceDraftPreparation())
            assertEquals(listOf("Good morning"), admitted)
            assertEquals(1, output.listeners.size)
        } finally {
            voice.close()
        }
    }

    @Test fun editingTranslationDropsRecognizedLanguageAndLatePreparationCannotSubmitAfterStop() {
        val output = Audio()
        var finish: ((VoiceDraftPreparation) -> Unit)? = null
        val voice = VoiceSession(output, { error("Stale or cancelled turn") }, {})
        try {
            voice.access(true, true, true)
            voice.translationOnly = true
            voice.prepareDraft = { _, ready -> finish = ready }
            voice.editBeforeSend = true
            voice.listenForConversation()
            assertFalse(voice.stageTranslation("Type over live capture"))
            output.listeners.single().detectedLanguage("pt-PT")
            output.listeners.single().final("Bom dia")
            assertTrue(voice.stageTranslation("Bom dia"))
            assertEquals("pt-PT", voice.state.recognitionLanguage?.languageTag)
            assertTrue(voice.stageTranslation("Good morning"))
            assertNull(voice.state.recognitionLanguage)
            assertNull(voice.state.recognitionTranscript)
            assertEquals("Good morning", voice.state.translationPrompt?.text)
            voice.sendDraft()
            voice.stopTurn()
            requireNotNull(finish)(VoiceDraftPreparation())
            assertEquals(VoicePhase.PAUSED, voice.state.phase)
            voice.access(true, false, false)
            assertFalse(voice.stageTranslation("From background"))
        } finally {
            voice.close()
        }
    }

    @Test fun studioHandoffPausesCaptureWithoutASecondTextAdmission() {
        val reviewed = mutableListOf<String>()
        val session = VoiceSession(Audio(), { error("Unexpected text admission") }, {})
        try {
            session.access(true, false, true)
            session.reviewStudio = { reviewed.add(it) }
            session.restore("Make an image", "", review = true, pending = false)
            session.sendDraft()
            session.sendDraft()
            assertEquals(listOf("Make an image"), reviewed)
            assertEquals(VoicePhase.PAUSED, session.state.phase)
        } finally {
            session.close()
        }
    }

    @Test fun followUpsRequireNaturalCompletionAndCannotSubmitTwice() {
        val audio = Audio()
        val sent = mutableListOf<String>()
        val session = VoiceSession(audio, {
            sent += it
            true
        }, {})
        try {
            session.access(true, false, true)
            assertTrue(session.beginMessage("answer", manual = true))
            session.reply("answer", "A useful answer.")
            session.sendFollowUp("A useful answer.", "Expand")
            assertTrue(sent.isEmpty())
            audio.done?.invoke()
            assertTrue(session.state.followUpsReady)
            session.sendFollowUp("An older answer.", "Expand")
            assertTrue(sent.isEmpty())
            session.sendFollowUp("A useful answer.", "Expand")
            session.sendFollowUp("A useful answer.", "Expand")
            assertEquals(listOf("Expand"), sent)
            assertFalse(session.state.followUpsReady)
        } finally {
            session.close()
        }
    }

    @Test fun interruptedPlaybackDoesNotOfferFollowUps() {
        val audio = Audio()
        val session = VoiceSession(audio, { true }, {})
        try {
            session.access(true, false, true)
            assertTrue(session.beginMessage("answer", manual = true))
            session.reply("answer", "A useful answer.")
            session.pause()
            audio.done?.invoke()
            assertFalse(session.state.followUpsReady)
        } finally {
            session.close()
        }
    }

    @Test fun silencedInputWaitsWithoutResendingAndExplicitRetryFencesOldCallbacks() {
        val output = Audio()
        val sent = mutableListOf<String>()
        var time = 1_000L
        val voice = VoiceSession(output, {
            sent += it
            true
        }, {}, { time }).apply { autoContinue = true }
        try {
            voice.access(true, true, true)
            voice.resume()
            val first = output.listeners.single()
            first.failure(
                "Input silenced",
                "VOICE_MICROPHONE_BUSY",
                retryable = true,
                cause = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true, inputSilenced = true, systemMicrophoneMuted = false)
            )
            assertEquals(VoiceCaptureFailureCause.INPUT_POLICY_SILENCED, voice.state.captureFailureCause)
            assertEquals(VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE, voice.state.captureRecovery)
            assertTrue(voice.state.notice.orEmpty().contains("continue typing"))
            repeat(50) {
                time += 60_000
                voice.tick()
            }
            assertEquals(1, output.listeners.size)
            assertTrue(sent.isEmpty())
            voice.resume()
            assertEquals(2, output.listeners.size)
            assertNull(voice.state.captureRecovery)
            first.final("Stale captured words")
            first.error("Stale failure")
            assertEquals(VoicePhase.LISTENING, voice.state.phase)
            assertTrue(sent.isEmpty())
        } finally {
            voice.close()
        }
    }

    @Test fun pocketPrecisionDowngradeClearsAWordEvenWhenItsPhraseStartsEarlier() {
        var observer: TimedSpokenRangeObserver? = null
        val segments = mutableListOf<String>()
        var completed: (() -> Unit)? = null
        val audio = object : VoiceAudio {
            override val streamsReplies = true
            override fun listen(listener: VoiceAudio.Listener) = error("Unexpected microphone")
            override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = kotlin.error("Expected streaming")
            override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
                observer = spoken
            }
            override fun openReply(complete: () -> Unit, error: (String) -> Unit): VoiceReplyPlayback {
                completed = complete
                return object : VoiceReplyPlayback {
                    override fun enqueue(text: String) {
                        segments += text
                    }
                    override fun finish() = Unit
                }
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val session = VoiceSession(audio, { error("Unexpected prompt") }, {})
        session.access(true, false, true)
        assertTrue(session.beginMessage("pocket-sync", manual = true))
        session.reply("pocket-sync", "One two three.")
        val utterance = segments.single()
        val timed = requireNotNull(observer)
        val originalWord = VoiceCaptionTiming(
            "current", 100, 300, 200, 1_000, 1, true,
            cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT, captionSyncPrecision = CaptionPrecision.WORD_ALIGNED
        )
        val estimated = originalWord.copy(
            observedAtNanos = 0,
            presentedFrame = 150,
            rawPresentedFrame = 150,
            estimatedFallback = true,
            cueProvenance = VoiceWordCueProvenance.ESTIMATED,
            captionSyncClockQuality = CaptionClockQuality.TIMESTAMP_LOCKED,
            captionSyncPrecision = CaptionPrecision.ESTIMATED_WORD
        )
        timed(0, utterance, 0..2, estimated)
        assertEquals(0..2, session.state.spokenRange)
        assertEquals(CaptionPrecision.ESTIMATED_WORD, session.captionCursors.value.timing?.captionSyncPrecision)
        timed(0, utterance, 4..6, originalWord)
        assertEquals(4..6, session.state.spokenRange)
        timed(
            0,
            utterance,
            IntRange.EMPTY,
            originalWord.copy(
                presentedFrame = 110,
                observedAtNanos = 2,
                captionSyncPrecision = CaptionPrecision.REACQUIRING,
                captionSyncClockEpoch = 1
            )
        )
        assertNull(session.state.spokenRange)
        timed(0, utterance, 0..2, originalWord.copy(presentedFrame = 150, observedAtNanos = 3, captionSyncClockEpoch = 1))
        assertEquals(0..2, session.state.spokenRange)
        val word = originalWord.copy(observedAtNanos = 4, captionSyncClockEpoch = 1)
        timed(0, utterance, 4..6, word)
        val phrase = word.copy(observedAtNanos = 5, captionSyncPrecision = CaptionPrecision.PHRASE_ONLY, captionSyncPhraseRange = 0..12)
        timed(0, utterance, 0..12, phrase)
        assertNull(session.state.spokenRange)
        assertEquals(CaptionPrecision.PHRASE_ONLY, session.captionCursors.value.timing?.captionSyncPrecision)
        assertEquals(0..12, session.captionCursors.value.timing?.captionSyncPhraseRange)
        val held = word.copy(observedAtNanos = 6, completedWordRange = 4..6, captionSyncHeldWord = true)
        timed(0, utterance, IntRange.EMPTY, held)
        assertEquals(4..6, session.captionCursors.value.timing?.completedWordRange)
        val terminal = held.copy(observedAtNanos = 7, playing = false, captionSyncPrecision = CaptionPrecision.TEXT_ONLY, captionSyncCompleted = true)
        timed(0, utterance, IntRange.EMPTY, terminal)
        requireNotNull(completed).invoke()
        assertEquals(VoicePhase.PAUSED, session.state.phase)
        assertEquals(true, session.captionCursors.value.timing?.captionSyncCompleted)
        assertEquals(4..6, session.captionCursors.value.timing?.completedWordRange)
        session.close()
    }

    @Test fun firstAcousticCueCanBelongToALaterRepeatedSegment() {
        val segments = mutableListOf<String>()
        var observer: TimedSpokenRangeObserver? = null
        val audio = object : VoiceAudio {
            override val streamsReplies = true
            override fun listen(listener: VoiceAudio.Listener) = error("Unexpected microphone")
            override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = kotlin.error("Expected streaming")
            override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
                observer = spoken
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
        session.access(true, false, true)
        assertTrue(session.beginMessage("sparse-captions", manual = true))
        val first = "Repeat this sentence. "
        session.streamReply("sparse-captions", first)
        session.reply("sparse-captions", first + first.trimEnd())
        assertEquals(2, segments.size)
        val timing = VoiceCaptionTiming("current", 100, 200, 130, 1_000, 1, true, cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT)
        requireNotNull(observer)(1, segments[1], 0..5, timing)
        assertEquals(first.length..first.length + 5, session.state.spokenRange)
        session.close()
    }

    @Test fun onlyCurrentPlaybackAcousticEvidenceCanCorrectAnEstimatedSourceJump() {
        var observer: TimedSpokenRangeObserver? = null
        val spoken = mutableListOf<String>()
        val output = object : VoiceAudio {
            override val streamsReplies = true
            override fun listen(listener: VoiceAudio.Listener) = error("Playback must not open the microphone")
            override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = kotlin.error("Streaming playback expected")
            override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
                observer = spoken
            }

            override fun openReply(complete: () -> Unit, error: (String) -> Unit) = object : VoiceReplyPlayback {
                override fun enqueue(text: String) {
                    spoken += text
                }

                override fun finish() = Unit
            }

            override fun stop() = Unit
            override fun close() = Unit
        }
        val playback = VoiceSession(output, { error("Playback must not dispatch a prompt") }, {})
        playback.access(true, false, true)
        val input = "One two three."
        assertTrue(playback.beginMessage("caption-correction", manual = true))
        playback.reply("caption-correction", input)
        val utterance = spoken.single()
        val timed = requireNotNull(observer)
        val estimate = VoiceCaptionTiming("current", 200, 300, 250, 1_000, 1, true, cueProvenance = VoiceWordCueProvenance.ESTIMATED)
        timed(0, utterance, 8..12, estimate)
        assertEquals(8..12, playback.state.spokenRange)
        val correction = estimate.copy(wordStartFrame = 200, wordEndFrame = 400, presentedFrame = 251, cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT, reconcilesEstimate = true)
        timed(0, utterance, 0..2, correction.copy(playbackId = "foreign"))
        assertEquals(8..12, playback.state.spokenRange)
        timed(0, utterance, 0..2, correction.copy(cueProvenance = VoiceWordCueProvenance.ESTIMATED))
        assertEquals(8..12, playback.state.spokenRange)
        timed(0, utterance, 0..2, correction.copy(presentedFrame = 400))
        assertEquals(8..12, playback.state.spokenRange)
        timed(0, utterance, 0..2, correction)
        assertEquals(0..2, playback.state.spokenRange)

        // The UI can receive only the completion of a short measured word.
        // It must correct the premature later estimate without replaying audio.
        val laterEstimate = estimate.copy(
            wordStartFrame = 420,
            wordEndFrame = 500,
            presentedFrame = 450,
            observedAtNanos = 2,
            routeEpoch = 1
        )
        timed(0, utterance, 8..12, laterEstimate)
        assertEquals(8..12, playback.state.spokenRange)
        val completedCorrection = laterEstimate.copy(
            wordStartFrame = 520,
            wordEndFrame = 520,
            presentedFrame = 520,
            observedAtNanos = 3,
            cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT,
            reconcilesEstimate = true,
            completedWordRange = 4..6
        )
        for (invalid in listOf(
            completedCorrection.copy(playbackId = "foreign"),
            completedCorrection.copy(routeEpoch = 0),
            completedCorrection.copy(observedAtNanos = 1),
            completedCorrection.copy(presentedFrame = 440),
            completedCorrection.copy(presentedFrame = 510),
            completedCorrection.copy(wordStartFrame = 510),
            completedCorrection.copy(cueProvenance = VoiceWordCueProvenance.ESTIMATED),
            completedCorrection.copy(retractsWord = true),
            completedCorrection.copy(reconcilesEstimate = false)
        )) {
            timed(0, utterance, IntRange.EMPTY, invalid)
            assertEquals(8..12, playback.state.spokenRange)
        }
        timed(0, utterance, IntRange.EMPTY, completedCorrection)
        assertNull(playback.state.spokenRange)
        assertEquals(4..6, playback.captionCursors.value.timing?.completedWordRange)
        assertEquals(listOf(utterance), spoken)
        playback.close()
    }

    @Test fun literalPlaybackCaptionUsesTheSameProjectionForLiveAndReplayAndRejectsOldCallbacks() {
        var observer: ((Int, String, IntRange) -> Unit)? = null
        val spoken = mutableListOf<String>()
        val output = object : VoiceAudio {
            override val streamsReplies = true
            override fun listen(listener: VoiceAudio.Listener) = error("Playback must not open the microphone")
            override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = kotlin.error("Streaming playback expected")
            override fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) {
                observer = spoken
            }
            override fun openReply(complete: () -> Unit, error: (String) -> Unit) = object : VoiceReplyPlayback {
                override fun enqueue(text: String) {
                    spoken += text
                }
                override fun finish() = Unit
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val playback = VoiceSession(output, { error("Playback must not dispatch a prompt") }, {})
        playback.access(true, false, true)
        val input = "Read snake_case and R#1."
        assertTrue(playback.beginMessage("literal", manual = true))
        playback.streamReply("literal", "$input ")
        val liveText = spoken.single()
        assertEquals("$input ", liveText)
        val liveObserver = requireNotNull(observer)
        liveObserver(0, liveText, 5..14)
        assertEquals(5..14, playback.state.spokenRange)
        assertEquals(liveText, VoiceCaption.from(playback.state)?.text)
        playback.reply("literal", input)
        val beforeReplay = spoken.size
        playback.replay()
        assertEquals(input, spoken.drop(beforeReplay).joinToString("").trim())
        assertNull(playback.state.spokenRange)
        liveObserver(0, liveText, 20..22)
        assertNull(playback.state.spokenRange)
        requireNotNull(observer)(0, input, 20..22)
        assertEquals(20..22, playback.state.spokenRange)
        assertEquals(input, VoiceCaption.from(playback.state)?.text)
        playback.close()
        requireNotNull(observer ?: liveObserver)(0, input, 5..14)
        assertNull(playback.state.spokenRange)
    }

    @Test fun fullDetailsPlaybackIsExplicitAndTheNextAnswerResetsItsProjection() {
        val output = Audio().apply { streamsReplies = true }
        val playback = VoiceSession(output, { error("Manual replay must not dispatch a prompt") }, {})
        playback.access(true, false, true)
        val source = "<think>Private planning</think>The short answer. <details>Extra facts and context.</details>"
        assertTrue(playback.beginMessage("details", manual = true, includeDetails = true))
        playback.reply("details", source)
        assertTrue(playback.state.readingDetails)
        assertTrue(output.spoken.joinToString("").contains("Extra facts and context."))
        assertFalse(output.spoken.joinToString("").contains("Private planning"))
        val staleCompletion = output.done
        val priorChunks = output.spoken.size

        assertTrue(playback.beginMessage("answer", manual = true))
        playback.reply("answer", source)
        assertFalse(playback.state.readingDetails)
        assertEquals("The short answer.", output.spoken.drop(priorChunks).joinToString("").trim())
        staleCompletion?.invoke()
        assertEquals(VoicePhase.SPEAKING, playback.state.phase)
        assertEquals(source, playback.state.reply)
        output.done?.invoke()
        assertEquals(VoicePhase.PAUSED, playback.state.phase)
        assertTrue(output.listeners.isEmpty())
    }

    @Test fun automaticPlaybackCannotOptIntoFullDetails() {
        val output = Audio().apply { streamsReplies = true }
        val playback = VoiceSession(output, { true }, {})
        playback.access(true, false, true)
        assertTrue(playback.beginMessage("automatic", includeDetails = true))
        playback.reply("automatic", "Answer first. <details>Read only on request.</details>")
        assertFalse(playback.state.readingDetails)
        assertEquals("Answer first.", output.spoken.joinToString("").trim())
    }

    @Test fun qualityStreamsSixStableWordsAndPlaysTheRemainingReplyOnce() {
        audio.streamsReplies = true
        start()
        session.performanceMode = VoicePerformanceMode.QUALITY
        audio.listeners.last().final("Explain solar panels")
        val opening = "Solar panels turn sunlight into electricity "
        session.streamReply("quality", opening + "as light reaches ")
        assertEquals(listOf(opening), audio.spoken)
        val final = opening + "as light reaches each cell."
        session.reply("quality", final)
        assertEquals(final, audio.spoken.joinToString(""))
        assertEquals(1, audio.sealed)
    }

    @Test fun disablingEarlySpeechKeepsCaptionsLiveAndWaitsForTheTerminalReply() {
        audio.streamsReplies = true
        start()
        session.speakWhileGenerating = false
        audio.listeners.last().final("Explain this")
        val partial = "Here is the answer "
        session.streamReply("run", partial)
        assertEquals(partial, session.state.reply)
        val caption = requireNotNull(VoiceCaption.from(session.state))
        assertEquals(partial, caption.text)
        assertEquals("AI reply", caption.speaker)
        assertFalse(caption.live)
        assertNull(caption.highlightRange(session.state.spokenRange))
        assertTrue(audio.spoken.isEmpty())
        assertEquals(0, audio.opened)

        val final = partial + "with the full details."
        session.reply("run", final)
        assertEquals(final, audio.spoken.joinToString(""))
        assertEquals(1, audio.opened)
        assertEquals(1, audio.sealed)
    }

    @Test fun aNewCapturedTurnClearsThePriorAnswerAndDetailsBeforeItsFirstResponse() {
        val output = Audio().apply { streamsReplies = true }
        val accepted = mutableListOf<String>()
        val playback = VoiceSession(output, {
            accepted += it
            true
        }, {}).apply { autoContinue = true }
        playback.access(true, true, true)
        val previous = "The previous answer. <details>Previous extra facts.</details>"
        assertTrue(playback.beginMessage("previous", manual = true, includeDetails = true))
        playback.reply("previous", previous)
        assertTrue(playback.state.readingDetails)
        requireNotNull(output.done).invoke()
        assertEquals(VoicePhase.LISTENING, playback.state.phase)

        val capture = output.listeners.last()
        capture.partial("My next question")
        assertEquals("My next question", VoiceCaption.from(playback.state)?.text)
        capture.final("My next question")
        assertEquals(listOf("My next question"), accepted)
        assertEquals(VoicePhase.THINKING, playback.state.phase)
        assertEquals("", playback.state.reply)
        assertFalse(playback.state.readingDetails)
        assertEquals("You", VoiceCaption.from(playback.state)?.speaker)
        assertEquals("My next question", VoiceCaption.from(playback.state)?.text)

        playback.speakWhileGenerating = false
        val spokenBefore = output.spoken.toList()
        playback.streamReply("current", "The current answer. ")
        val caption = requireNotNull(VoiceCaption.from(playback.state))
        assertEquals("The current answer.", caption.text.trim())
        assertEquals("AI reply", caption.speaker)
        assertFalse(caption.live)
        assertNull(caption.highlightRange(playback.state.spokenRange))
        assertEquals(spokenBefore, output.spoken)
    }

    @Test fun `Android speech starts at a stable word boundary before the final answer and stays sequential`() {
        start()
        audio.listeners.last().final("Explain this")
        val opening = "Here is the answer. "
        session.streamReply("run", opening)
        assertEquals(listOf(opening), audio.spoken)
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        assertEquals(0, audio.opened)
        assertEquals(1, audio.listeners.size)

        val final = opening + "Read [the guide](https://private.example/path?token=opaque)."
        session.streamReply("run", final)
        session.reply("run", final)
        assertEquals(final, session.state.reply)
        assertEquals(listOf(opening), audio.spoken)
        requireNotNull(audio.done).invoke()
        assertEquals(listOf(opening, "Read the guide."), audio.spoken)
        assertEquals(1, audio.listeners.size)
        requireNotNull(audio.done).invoke()
        assertEquals(2, audio.listeners.size)
        assertEquals(VoicePhase.LISTENING, session.state.phase)
    }

    @Test fun `completed Android speech preserves the full caption while hiding URLs and fenced code`() {
        start()
        audio.listeners.last().final("Read the answer")
        val final = "Read [the guide](https://private.example/path) or https://other.example/opaque.\n```code\nopaqueIdentifier()\n```\nDone."
        session.reply("run", final)
        assertEquals(final, session.state.reply)
        assertEquals("Read the guide or . Code is available in the chat. Done.", audio.spoken.single().replace(Regex("\\s+"), " ").trim())
        assertEquals(1, audio.listeners.size)
        requireNotNull(audio.done).invoke()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `completed replies speak readable prose and link labels while captions retain the original`() {
        start()
        audio.listeners.last().final("Read the answer")
        val reply = "## Answer\nRead [the setup guide](https://example.com/very/long?secret=value) and visit https://example.com/raw/path?x=1.\n```kotlin\nprintln(\"nonsense code\")\n```\nThen **restart** and skip `rm -rf scratch` now."
        session.reply("run", reply)
        assertEquals(reply, session.state.reply)
        assertEquals("Answer Read the setup guide and visit . Code is available in the chat. Then restart and skip now.", audio.spoken.joinToString("").replace(Regex("\\s+"), " ").trim())
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        audio.done?.invoke()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `split streamed links and code never leak or replay text at the speech boundary`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Read the answer")
        val reply = "Here are the steps [open the guide](https://example.com/long/path?x=1) and **follow them**.\n```sh\necho hidden_code\n```\nUse <https://example.com/private> with ![the diagram](https://example.com/chart.png), then skip `hidden_inline` and finish."
        for (end in 1..reply.length) {
            session.streamReply("run", reply.take(end))
            session.streamReply("run", reply.take(end))
        }
        session.reply("run", reply)
        assertEquals(reply, session.state.reply)
        assertEquals("Here are the steps open the guide and follow them. Code is available in the chat. Use with the diagram, then skip and finish.", audio.spoken.joinToString("").replace(Regex("\\s+"), " ").trim())
        assertEquals(1, audio.opened)
        assertEquals(1, audio.sealed)
        assertEquals(1, audio.listeners.size)
        audio.done?.invoke()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `first streamed speech has a bounded eight word fallback without punctuation`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Read the answer")
        session.streamReply("run", "Here are eight complete words before the ans")
        assertTrue(audio.spoken.isEmpty())
        session.streamReply("run", "Here are eight complete words before the answer ")
        assertEquals(listOf("Here are eight complete words before the answer "), audio.spoken)
        session.streamReply("run", "Here are eight complete words before the answer ")
        val reply = "Here are eight complete words before the answer followed by [the final answer](https://example.test/private)."
        session.reply("run", reply)
        assertEquals(reply, session.state.reply)
        assertEquals("Here are eight complete words before the answer followed by the final answer.", audio.spoken.joinToString(""))
        assertEquals(1, audio.opened)
        assertEquals(1, audio.sealed)
    }

    @Test fun `Android speech also starts at a complete first phrase and drains without duplicate words`() {
        start()
        audio.listeners.last().final("Read the answer")
        session.streamReply("run", "Here are four wor")
        assertTrue(audio.spoken.isEmpty())
        session.streamReply("run", "Here are four words. ")
        assertEquals(listOf("Here are four words. "), audio.spoken)
        session.streamReply("run", "Here are four words. ")
        session.reply("run", "Here are four words. Followed by the final answer.")
        assertEquals(1, audio.listeners.size)
        audio.done?.invoke()
        assertEquals("Here are four words. Followed by the final answer.", audio.spoken.joinToString(""))
        assertEquals(0, audio.opened)
        audio.done?.invoke()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `technical replies speak only descriptive notices with their captions intact`() {
        for (streaming in listOf(false, true)) {
            val audio = Audio().apply { streamsReplies = streaming }
            val session = VoiceSession(audio, { true }, {}).apply { autoContinue = true }
            session.access(true, true, true)
            session.resume()
            audio.listeners.last().final("Read the answer")
            val reply = "https://example.com/raw/path\n```sh\necho hidden_code\n```"
            session.reply("run", reply)
            assertEquals(reply, session.state.reply)
            assertEquals("Code is available in the chat.", audio.spoken.joinToString("").replace(Regex("\\s+"), " ").trim())
            assertEquals(if (streaming) 1 else 0, audio.opened)
            assertEquals(1, audio.listeners.size)
            assertEquals(VoicePhase.SPEAKING, session.state.phase)
            audio.done?.invoke()
            assertEquals(2, audio.listeners.size)
            session.close()
        }
    }

    @Test fun `explicit replay also cleans links while retaining the original answer`() {
        session.autoContinue = false
        start()
        audio.listeners.last().final("Read the answer")
        val text = "See [the guide](https://example.test/private) and https://example.test/other now."
        session.reply("run", text)
        assertEquals(text, session.state.reply)
        assertEquals(listOf("See the guide and  now."), audio.spoken)
        audio.done?.invoke()
        session.replay()
        assertEquals(listOf("See the guide and  now.", "See the guide and  now."), audio.spoken)
        assertEquals(text, session.state.reply)
        assertEquals(listOf("Read the answer"), prompts)
    }

    @Test fun `terminal trimming seals the reply and lets audio drain before the next microphone turn`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Tell me more")
        session.streamReply("run", "The complete answer. ")
        val stoppedBeforeCompletion = audio.stopped
        session.reply("run", "The complete answer.")
        assertEquals(stoppedBeforeCompletion, audio.stopped)
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        assertEquals(1, audio.sealed)
        assertEquals(1, audio.listeners.size)
        session.reply("run", "The complete answer.")
        assertEquals(1, audio.sealed)
        audio.done?.invoke()
        assertEquals(2, audio.listeners.size)
    }

    private class Audio : VoiceAudio {
        val listeners = mutableListOf<VoiceAudio.Listener>()
        val spoken = mutableListOf<String>()
        var done: (() -> Unit)? = null
        var audioError: ((String) -> Unit)? = null
        var stopped = 0
        val stopReasons = mutableListOf<String>()
        var closed = false
        override var streamsReplies = false
        var opened = 0
        var sealed = 0
        override fun openReply(complete: () -> Unit, error: (String) -> Unit): VoiceReplyPlayback? {
            if (!streamsReplies) return null
            opened++
            done = complete
            audioError = error
            return object : VoiceReplyPlayback {
                override fun enqueue(text: String) {
                    spoken += text
                }
                override fun finish() {
                    sealed++
                }
            }
        }
        override fun listen(listener: VoiceAudio.Listener) {
            listeners += listener
            listener.ready()
        }
        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
            spoken += text
            done = complete
            audioError = error
        }
        override fun stop() {
            stopped++
        }
        override fun stop(reason: String) {
            stopReasons += reason
            stop()
        }
        override fun close() {
            closed = true
        }
    }
    private val audio = Audio()
    private val prompts = mutableListOf<String>()
    private val session = VoiceSession(audio, {
        prompts += it
        true
    }, {}).apply { autoContinue = true }
    private fun start() {
        session.access(true, true, true)
        session.resume()
    }

    @Test fun `admission checking and queuing preserve a turn until its accepted run replies`() {
        val drafts = mutableListOf<String>()
        val pending = VoiceSession(audio, { true }, { if (it.hasDraft) drafts += it.transcript }, awaitsAdmission = true)
        pending.access(true, true, true)
        pending.resume()
        audio.listeners.last().final("Keep my exact words")
        assertTrue(pending.state.hasDraft)
        pending.admission(VoiceAdmissionStage.CHECKING)
        pending.pause()
        pending.resume()
        assertEquals(VoicePhase.THINKING, pending.state.phase)
        assertEquals(1, audio.listeners.size)
        pending.admission(VoiceAdmissionStage.QUEUED)
        assertTrue(pending.state.awaitingReply)
        assertEquals(false, pending.state.hasDraft)
        pending.admission(VoiceAdmissionStage.ACCEPTED)
        pending.reply("accepted", "The final answer")
        assertEquals("The final answer", pending.state.reply)
        assertEquals(listOf("Keep my exact words"), drafts.distinct())
    }

    @Test fun `rejected admission keeps dictated text for an explicit retry`() {
        val pending = VoiceSession(audio, { true }, {}, awaitsAdmission = true)
        pending.access(true, true, true)
        pending.resume()
        audio.listeners.last().final("Retain this draft")
        pending.admission(VoiceAdmissionStage.FAILED, "SELECTED_MODEL_NOT_LOADED")
        assertEquals(VoicePhase.ERROR, pending.state.phase)
        assertTrue(pending.state.hasDraft)
        assertEquals(false, pending.state.awaitingReply)
        pending.resume()
        assertEquals(VoicePhase.REVIEWING, pending.state.phase)
        assertEquals("Retain this draft", pending.state.transcript)
    }

    @Test fun `typed upstream failure keeps recognized input and never restarts or resends the accepted turn`() {
        val failures = listOf(
            ProfileFailureRecord("GATEWAY_ENGINEERING_UNAVAILABLE", retryAllowed = false, dispatched = false, remoteAcceptance = RemoteRequestAcceptance.NO, phase = "connection_preflight"),
            ProfileFailureRecord("GATEWAY_OUTCOME_UNKNOWN", retryAllowed = false, dispatched = true, requestReplayAllowed = false, phase = "gateway_dispatch"),
            ProfileFailureRecord("TOOL_OUTCOME_UNKNOWN", retryAllowed = false, dispatched = true, requestReplayAllowed = false, phase = "tool_dispatch")
        )
        for (failure in failures) {
            val audio = Audio().apply { streamsReplies = true }
            var time = 1_000L
            val submitted = mutableListOf<String>()
            val session = VoiceSession(audio, {
                submitted += it
                true
            }, {}, { time }, awaitsAdmission = true).apply { autoContinue = true }
            session.access(true, true, true)
            session.resume()
            audio.listeners.single().final("Keep this recognized request")
            session.admission(VoiceAdmissionStage.ACCEPTED)
            session.streamReply("accepted", "A retained partial answer, ")
            val lateCompletion = requireNotNull(audio.done)
            val latePlaybackFailure = requireNotNull(audio.audioError)
            session.reply("accepted", "A retained partial answer, ", failed = true, failure = failure)
            lateCompletion()
            latePlaybackFailure("Stale audio callback")
            time += 60_000
            session.tick()
            assertEquals(VoicePhase.ERROR, session.state.phase)
            assertTrue(session.state.hasDraft)
            assertFalse(session.state.awaitingReply)
            assertEquals("Keep this recognized request", session.state.transcript)
            assertEquals("A retained partial answer, ", session.state.reply)
            assertTrue(session.state.notice.orEmpty().contains("original failure"))
            assertEquals(1, audio.listeners.size)
            assertEquals(listOf("Keep this recognized request"), submitted)
            session.resume()
            assertEquals(VoicePhase.REVIEWING, session.state.phase)
            assertEquals(1, audio.listeners.size)
            assertEquals(1, submitted.size)
            session.close()
        }
    }

    @Test fun `failed or empty reply without metadata keeps a draft for explicit review`() {
        for (failed in listOf(false, true)) {
            val audio = Audio()
            val submitted = mutableListOf<String>()
            val session = VoiceSession(audio, {
                submitted += it
                true
            }, {}, awaitsAdmission = true).apply { autoContinue = true }
            session.access(true, true, true)
            session.resume()
            audio.listeners.single().final("Keep this unclassified turn")
            session.admission(VoiceAdmissionStage.ACCEPTED)
            session.reply("accepted", "", failed = failed)
            assertEquals(VoicePhase.ERROR, session.state.phase)
            assertTrue(session.state.hasDraft)
            assertFalse(session.state.awaitingReply)
            session.tick()
            session.resume()
            assertEquals(VoicePhase.REVIEWING, session.state.phase)
            assertEquals("Keep this unclassified turn", session.state.transcript)
            assertEquals(1, audio.listeners.size)
            assertEquals(listOf("Keep this unclassified turn"), submitted)
            session.close()
        }
    }

    @Test fun `stopping streamed speech waits for final text before restarting the microphone`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Explain this")
        session.streamReply("accepted", "This is the first clause, ")
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        session.resume()
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        val lateCompletion = requireNotNull(audio.done)
        session.stopSpeaking()
        lateCompletion()
        assertEquals(VoicePhase.THINKING, session.state.phase)
        assertEquals(1, audio.listeners.size)
        val final = "This is the first clause, followed by the final answer."
        session.reply("accepted", final)
        assertEquals(final, session.state.reply)
        assertEquals(1, audio.opened)
        assertEquals(VoicePhase.LISTENING, session.state.phase)
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `audio failure does not cut off final streamed captions or restart microphone`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Explain this")
        session.streamReply("accepted", "This is the first clause, ")
        val lateCompletion = requireNotNull(audio.done)
        requireNotNull(audio.audioError)("Audio device disconnected")
        assertTrue(session.state.awaitingReply)
        lateCompletion()
        session.streamReply("accepted", "This is the first clause, followed by more text.")
        session.reply("accepted", "This is the first clause, followed by more text. Complete answer.")
        assertEquals("This is the first clause, followed by more text. Complete answer.", session.state.reply)
        assertEquals(false, session.state.awaitingReply)
        assertEquals(1, audio.listeners.size)
    }

    @Test fun unclassifiedUpstreamFailureAfterAudioDenialRetainsPartialAnswerWithoutResending() {
        audio.streamsReplies = true
        start()
        audio.listeners.single().final("Keep this interrupted request")
        session.streamReply("accepted", "The answer has started, ")
        val lateCompletion = requireNotNull(audio.done)
        val lateAudioFailure = requireNotNull(audio.audioError)
        lateAudioFailure("Android denied audio focus. Tap replay when audio is available.")
        assertEquals(VoicePhase.THINKING, session.state.phase)
        assertTrue(session.state.awaitingReply)

        val partialAnswer = "The answer has started, and these additional words arrived after audio stopped."
        session.streamReply("accepted", partialAnswer)
        // #3661 has no producer code or causal metadata. Its visible text remains
        // useful, but neither that text nor the preceding audio error permits a resend.
        session.reply("accepted", partialAnswer, failed = true)
        lateCompletion()
        lateAudioFailure("A retired callback must not replace the chat failure.")
        session.tick()

        assertEquals(VoicePhase.ERROR, session.state.phase)
        assertFalse(session.state.awaitingReply)
        assertTrue(session.state.hasDraft)
        assertEquals(partialAnswer, session.state.reply)
        assertEquals("Keep this interrupted request", session.state.transcript)
        assertTrue(session.state.notice.orEmpty().contains("This turn did not finish"))
        assertEquals(1, audio.opened)
        assertEquals(1, audio.listeners.size)
        assertEquals(listOf("Keep this interrupted request"), prompts)

        session.resume()
        assertEquals(VoicePhase.REVIEWING, session.state.phase)
        assertEquals(partialAnswer, session.state.reply)
        assertEquals(1, audio.listeners.size)
        assertEquals(1, prompts.size)
        session.close()
    }

    @Test fun `permission denial exposes app permission repair`() {
        session.permissionDenied()
        assertEquals(VoiceRecoveryAction.MICROPHONE_PERMISSION, session.state.recoveryAction)
        assertEquals(VoicePhase.ERROR, session.state.phase)
        assertTrue(audio.listeners.isEmpty())
    }

    @Test fun `disabled permissionless or background sessions cannot listen`() {
        for (flags in listOf(Triple(false, true, true), Triple(true, false, true), Triple(true, true, false))) {
            session.access(flags.first, flags.second, flags.third)
            session.resume()
        }
        assertTrue(audio.listeners.isEmpty())
    }

    @Test fun `stream playback starts at a stable first clause and enqueues the rest in one reply`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Tell me more")
        session.streamReply("run", "Here is the short answer, ")
        assertEquals(listOf("Here is the short answer, "), audio.spoken)
        session.streamReply("run", "Here is the short answer, with more detail. ")
        session.reply("run", "Here is the short answer, with more detail. The last sentence.")
        assertEquals(1, audio.opened)
        assertEquals(1, audio.sealed)
        assertEquals(listOf("Here is the short answer, ", "with more detail. ", "The last sentence."), audio.spoken)
        assertEquals(1, audio.listeners.size)
        audio.done?.invoke()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `interrupt fences late callbacks from the prior reply stream`() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Tell me more")
        session.streamReply("run", "Here is the short answer, ")
        val stale = audio.done
        session.interrupt()
        stale?.invoke()
        assertEquals(2, audio.listeners.size)
        assertEquals(VoicePhase.LISTENING, session.state.phase)
    }

    @Test fun `partial results never submit and final callbacks submit once`() {
        start()
        val listener = audio.listeners.last()
        listener.partial("Draft speech")
        assertTrue(prompts.isEmpty())
        listener.final("  Hello  ")
        listener.final("Duplicate")
        assertEquals(listOf("Hello"), prompts)
        assertEquals(VoicePhase.THINKING, session.state.phase)
    }

    @Test fun `speech never overlaps microphone and completion starts next turn`() {
        start()
        audio.listeners.last().final("Hello")
        assertEquals(1, audio.listeners.size)
        session.reply("run-1", "Welcome")
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        assertEquals(listOf("Welcome"), audio.spoken)
        audio.done?.invoke()
        assertEquals(2, audio.listeners.size)
        assertEquals(VoicePhase.LISTENING, session.state.phase)
        session.reply("run-1", "Welcome")
        assertEquals(1, audio.spoken.size)
    }

    @Test fun `mute fences late recognition and unmute starts fresh capture`() {
        start()
        val old = audio.listeners.last()
        session.mute()
        old.final("Late private audio")
        assertTrue(prompts.isEmpty())
        assertEquals(VoicePhase.PAUSED, session.state.phase)
        session.mute()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `microphone mute still permits the pending assistant response`() {
        start()
        audio.listeners.last().final("Hello")
        session.mute()
        session.reply("run", "Reply")
        assertEquals(listOf("Reply"), audio.spoken)
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        audio.done?.invoke()
        assertEquals(1, audio.listeners.size)
        assertEquals(VoicePhase.PAUSED, session.state.phase)
        session.mute()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `stopping the microphone keeps partial speech for explicit review`() {
        start()
        val capture = audio.listeners.single()
        capture.partial("Keep this draft")
        session.mute()
        capture.final("Ignore this late result")
        assertEquals(VoicePhase.PAUSED, session.state.phase)
        assertTrue(session.state.hasDraft)
        assertTrue(prompts.isEmpty())

        session.mute()
        assertEquals(VoicePhase.REVIEWING, session.state.phase)
        assertEquals("Keep this draft", session.state.transcript)
        assertEquals(1, audio.listeners.size)
        assertTrue(prompts.isEmpty())
        session.sendDraft()
        assertEquals(listOf("Keep this draft"), prompts)
    }

    @Test fun `muting during playback preserves speech and prevents automatic capture`() {
        start()
        audio.listeners.last().final("Hello")
        session.reply("run", "Reply")
        val stopped = audio.stopped
        session.mute()
        assertEquals(stopped, audio.stopped)
        assertEquals(VoicePhase.SPEAKING, session.state.phase)
        audio.done?.invoke()
        assertEquals(1, audio.listeners.size)
    }

    @Test fun interruptedCaptureWaitsForExplicitSendAndPlaysItsReply() {
        for (streams in listOf(false, true)) {
            val output = Audio().apply { streamsReplies = streams }
            val sent = mutableListOf<String>()
            var time = 1_000L
            val voice = VoiceSession(output, {
                sent += it
                true
            }, {}, { time }).apply { autoContinue = true }
            val capture = interruptCaptureForReview(voice, output)
            time += 60_000
            voice.tick()
            voice.resume()
            capture.partial("Stale partial")
            capture.final("Stale final")
            capture.error("Stale error")
            assertEquals(VoicePhase.REVIEWING, voice.state.phase)
            assertEquals("Keep my captured words", voice.state.transcript)
            assertTrue(voice.state.hasDraft)
            assertFalse(voice.state.awaitingReply)
            assertTrue(sent.isEmpty())
            assertTrue(output.spoken.isEmpty())
            assertEquals(1, output.listeners.size)

            voice.editDraft("Keep my edited words")
            voice.sendDraft()
            voice.sendDraft()
            assertEquals(listOf("Keep my edited words"), sent)
            assertEquals(VoicePhase.THINKING, voice.state.phase)
            assertTrue(voice.state.awaitingReply)
            assertEquals(1, output.listeners.size)
            if (streams) {
                voice.streamReply("reviewed", "The answer is ready, ")
                assertEquals(listOf("The answer is ready, "), output.spoken)
                assertEquals(VoicePhase.SPEAKING, voice.state.phase)
                assertEquals(1, output.opened)
            }
            val answer = "The answer is ready, and complete."
            voice.reply("reviewed", answer)
            assertEquals(answer, output.spoken.joinToString(""))
            assertEquals(answer, voice.state.reply)
            assertTrue(voice.state.replyComplete)
            assertEquals(VoicePhase.SPEAKING, voice.state.phase)
            assertEquals(1, output.listeners.size)
            if (streams) assertEquals(1, output.sealed)
            val completion = requireNotNull(output.done)
            completion()
            assertEquals(VoicePhase.LISTENING, voice.state.phase)
            assertEquals(2, output.listeners.size)
            completion()
            capture.final("Another stale final")
            assertEquals(2, output.listeners.size)
            assertEquals(listOf("Keep my edited words"), sent)
            voice.close()
        }
    }

    @Test fun sendingAnInterruptedDraftPreservesMutedAndPermissionlessCaptureGates() {
        for (streams in listOf(false, true)) {
            for (permissionDenied in listOf(false, true)) {
                val output = Audio().apply { streamsReplies = streams }
                val sent = mutableListOf<String>()
                var time = 1_000L
                val voice = VoiceSession(output, {
                    sent += it
                    true
                }, {}, { time }).apply { autoContinue = true }
                interruptCaptureForReview(voice, output)
                time += 60_000
                voice.tick()
                if (permissionDenied) voice.access(true, false, true) else voice.mute()
                voice.sendDraft()
                voice.reply("reviewed", "This reply can be heard.")
                assertEquals(listOf("Keep my captured words"), sent)
                assertEquals("This reply can be heard.", output.spoken.joinToString(""))
                assertEquals(VoicePhase.SPEAKING, voice.state.phase)
                requireNotNull(output.done).invoke()
                assertEquals(VoicePhase.PAUSED, voice.state.phase)
                assertEquals(1, output.listeners.size)
                assertEquals(1, sent.size)
                voice.close()
            }
        }
    }

    @Test fun interruptedDraftSendStillRequiresNonemptyTextAndCurrentAccess() {
        for (gate in listOf("empty", "disabled", "background", "audio_held", "closed")) {
            val output = Audio()
            val sent = mutableListOf<String>()
            var time = 1_000L
            val voice = VoiceSession(output, {
                sent += it
                true
            }, {}, { time }).apply { autoContinue = true }
            val capture = interruptCaptureForReview(voice, output)
            when (gate) {
                "disabled" -> voice.access(false, true, true)
                "background" -> voice.access(true, true, false)
                "audio_held" -> voice.holdAudio(true)
                "closed" -> voice.close()
            }
            voice.sendDraft(if (gate == "empty") " \n " else voice.state.transcript)
            capture.final("Stale final")
            voice.reply("unsent", "Must remain silent.")
            time += 60_000
            voice.tick()
            assertTrue("Unexpected submission for $gate", sent.isEmpty())
            assertTrue("Unexpected speech for $gate", output.spoken.isEmpty())
            assertEquals(1, output.listeners.size)
            if (gate == "empty") {
                assertEquals(VoicePhase.REVIEWING, voice.state.phase)
                assertEquals("Keep my captured words", voice.state.transcript)
                assertTrue(voice.state.hasDraft)
            }
            voice.close()
        }
    }

    @Test fun rejectedInterruptedDraftSubmissionKeepsWordsWithoutPlaybackOrRetry() {
        for (acceptedForAdmission in listOf(false, true)) {
            val output = Audio().apply { streamsReplies = true }
            val attempted = mutableListOf<String>()
            var time = 1_000L
            val voice = VoiceSession(
                output,
                {
                    attempted += it
                    acceptedForAdmission
                },
                {},
                { time },
                awaitsAdmission = true,
                submittedRequestId = { "reviewed-request" }
            ).apply {
                autoContinue = true
                submissionRejection = { "PROFILE_UNAVAILABLE" }
            }
            interruptCaptureForReview(voice, output)
            voice.sendDraft()
            voice.sendDraft()
            if (acceptedForAdmission) {
                voice.admission(VoiceAdmissionStage.ACCEPTED, requestId = "stale-request")
                assertTrue(voice.state.hasDraft)
                assertEquals("reviewed-request", voice.state.submittedDraftRequestId)
                voice.admission(VoiceAdmissionStage.FAILED, "SELECTED_MODEL_NOT_LOADED", "reviewed-request")
            }
            assertEquals(VoicePhase.ERROR, voice.state.phase)
            assertTrue(voice.state.hasDraft)
            assertFalse(voice.state.awaitingReply)
            assertEquals("Keep my captured words", voice.state.transcript)
            voice.streamReply("rejected", "Must remain silent.")
            voice.reply("rejected", "Must remain silent.")
            time += 60_000
            voice.tick()
            assertEquals(VoicePhase.ERROR, voice.state.phase)
            assertEquals(listOf("Keep my captured words"), attempted)
            assertTrue(output.spoken.isEmpty())
            assertEquals(1, output.listeners.size)
            voice.resume()
            assertEquals(VoicePhase.REVIEWING, voice.state.phase)
            assertEquals("Keep my captured words", voice.state.transcript)
            assertEquals(1, output.listeners.size)
            assertEquals(1, attempted.size)
            voice.close()
        }
    }

    private fun interruptCaptureForReview(voice: VoiceSession, output: Audio): VoiceAudio.Listener {
        voice.access(true, true, true)
        voice.resume()
        val capture = output.listeners.single()
        capture.partial("Keep my captured words")
        capture.failure(
            "Microphone input was interrupted",
            "VOICE_MICROPHONE_BUSY",
            retryMillis = 500,
            retryable = true,
            cause = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true)
        )
        assertEquals(VoicePhase.REVIEWING, voice.state.phase)
        assertTrue(voice.state.hasDraft)
        assertFalse(voice.state.awaitingReply)
        return capture
    }

    @Test fun foregroundServiceKeepsOneStreamingReplyAndNeverReopensTheMicrophoneInBackground() {
        audio.streamsReplies = true
        start()
        audio.listeners.last().final("Bonjour")
        assertTrue(session.beginMessage("one"))
        val first = "Bonjour tout le monde. "
        session.streamReply("one", first)
        assertEquals(1, audio.opened)
        session.backgroundPlayback = true
        val stops = audio.stopped
        session.access(true, true, false)
        session.resume()
        assertEquals(stops, audio.stopped)
        assertFalse(session.beginMessage("different"))
        val final = first + "La réponse continue en arrière-plan."
        session.reply("one", final)
        session.streamReply("one", first)
        assertEquals(final, audio.spoken.joinToString(""))
        assertEquals(1, audio.sealed)
        requireNotNull(audio.done).invoke()
        assertEquals(1, audio.listeners.size)
        assertEquals(VoicePhase.PAUSED, session.state.phase)
    }

    @Test fun `background stops playback and ignores late completion`() {
        start()
        audio.listeners.last().final("Hello")
        session.reply("run", "Reply")
        val callback = audio.done
        session.access(true, true, false)
        assertEquals("lifecycle_background", audio.stopReasons.last())
        callback?.invoke()
        assertEquals(1, audio.listeners.size)
        assertEquals(VoicePhase.PAUSED, session.state.phase)
        session.access(true, true, true)
        assertEquals(1, audio.listeners.size)
    }

    @Test fun `reply arriving while backgrounded stays silent`() {
        start()
        audio.listeners.last().final("Hello")
        session.access(true, true, false)
        session.reply("run", "Reply")
        assertTrue(audio.spoken.isEmpty())
        assertEquals("Reply", session.state.reply)
    }

    @Test fun `returning to foreground needs an explicit resume before audio restarts`() {
        start()
        audio.listeners.last().final("Hello")
        session.access(true, true, false)
        session.access(true, true, true)
        session.reply("run", "Reply")
        assertTrue(audio.spoken.isEmpty())
        assertEquals(1, audio.listeners.size)
        session.resume()
        assertEquals(2, audio.listeners.size)
    }

    @Test fun `speaker off keeps captions and restarts listening`() {
        start()
        session.speaker()
        audio.listeners.last().final("Hello")
        session.reply("run", "Reply")
        assertTrue(audio.spoken.isEmpty())
        assertEquals("Reply", session.state.reply)
        assertEquals(VoicePhase.LISTENING, session.state.phase)
    }

    @Test fun `interrupt invalidates old speech completion and close prevents resurrection`() {
        start()
        audio.listeners.last().final("Hello")
        session.reply("run", "Reply")
        val old = audio.done
        session.stopSpeaking()
        assertEquals(2, audio.listeners.size)
        old?.invoke()
        assertEquals(2, audio.listeners.size)
        val listener = audio.listeners.last()
        session.close()
        listener.final("Late")
        old?.invoke()
        session.mute()
        session.speaker()
        session.mute()
        session.resume()
        assertEquals(listOf("Hello"), prompts)
        assertEquals(2, audio.listeners.size)
        assertTrue(audio.closed)
        assertEquals(VoicePhase.CLOSED, session.state.phase)
    }

    @Test fun aRoomThatIsStillOpeningKeepsTheDictatedDraftAndExplainsWhenToRetry() {
        val pending = VoiceSession(audio, { false }, {}).also { it.submissionRejection = { "CONVERSATION_STARTING" } }
        pending.access(true, true, true)
        pending.resume()
        audio.listeners.last().final("Keep this question")
        assertEquals("Keep this question", pending.state.transcript)
        assertTrue(pending.state.hasDraft)
        assertTrue(pending.state.notice.orEmpty().contains("finishes opening"))
    }

    @Test fun `failed dispatch and recognition error never retry automatically`() {
        val rejecting = VoiceSession(audio, { false }, {})
        rejecting.access(true, true, true)
        rejecting.resume()
        audio.listeners.last().final("Hello")
        assertEquals(VoicePhase.ERROR, rejecting.state.phase)
        assertEquals(1, audio.listeners.size)
        rejecting.discardDraft()
        rejecting.resume()
        audio.listeners.last().error("Network unavailable")
        assertEquals(2, audio.listeners.size)
        assertEquals(VoicePhase.ERROR, rejecting.state.phase)
    }

    @Test fun speechChunksPreferWholeWordsAtTheEngineLimit() {
        val original = "Speak these phrases clearly."
        val chunks = speechChunks(original, 14)
        assertEquals("Speak these ", chunks.first())
        assertEquals(original, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 14 })
    }

    @Test fun `chunking preserves all text and unicode boundaries`() {
        val original = "ab😀cd".repeat(2000)
        val chunks = speechChunks(original, 7)
        assertEquals(original, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 7 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
    }
}
