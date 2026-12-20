package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionVoicePhraseEngineTest {
    private class Source(private val produce: (String, (VoicePcmChunk) -> Boolean) -> Unit) : VoicePhraseEngine {
        val texts = ArrayList<String>()

        @Volatile var closed = false

        @Volatile var cancelled = false
        override val supportsStreaming = true
        override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
            texts += text
            produce(text, emit)
        }
        override fun resetCancellation() {
            cancelled = false
        }
        override fun cancel() {
            cancelled = true
        }
        override fun close() {
            closed = true
        }
    }

    private fun aligner(block: (String, FloatArray) -> PocketCaptionAlignment) = object : PocketCaptionAlignmentEngine {
        override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
            checkActive()
            return block(text, samples).also { checkActive() }
        }
        override fun close() = Unit
    }

    @Test fun timelineAcknowledgementStartsAlignmentBeforePlaybackBackpressureReturns() {
        val pcm = FloatArray(30_000) { .25f }
        val cue = VoiceWordCue(0, 6, 0, 24_000)
        val measured = cue.copy(startFrame = 240, endFrame = 23_760, provenance = VoiceWordCueProvenance.FORCED_ALIGNMENT)
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val calls = AtomicInteger()
        val acknowledgements = AtomicInteger()
        val source = Source { _, emit -> emit(VoicePcmChunk(pcm, wordCues = listOf(cue), onTimelineAccepted = { acknowledgements.incrementAndGet() })) }
        PocketCaptionVoicePhraseEngine(source, {
            aligner { text, audio ->
                calls.incrementAndGet()
                assertEquals("Hello.", text)
                assertArrayEquals(pcm, audio, 0f)
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(measured))
            }
        }, sourceWordTiming = true, acousticContextFrames = 6_000).use { engine ->
            engine.setCaptionAlignmentEnabled(true)
            engine.streamCaptioned("Hello.", 0, 1f, updates::add) { chunk ->
                assertEquals(0, calls.get())
                assertTrue(chunk.samples === pcm)
                // The real output invokes this only after its source/frame map exists,
                // before waiting for queue space. Alignment can finish during that wait.
                requireNotNull(chunk.onTimelineAccepted).invoke()
                assertEquals(listOf(measured), updates.poll(3, TimeUnit.SECONDS)?.wordCues)
                chunk.onTimelineAccepted?.invoke()
                true
            }
            // EOS also checks the complete source against its true PCM endpoints;
            // the earlier acknowledgement still starts the first rolling request.
            assertEquals(listOf(measured), updates.poll(3, TimeUnit.SECONDS)?.wordCues)
            assertEquals(2, calls.get())
            assertEquals(1, acknowledgements.get())
            assertEquals(.25f, pcm.first())
            assertNull(updates.poll())
        }
    }

    @Test fun knownNeighborAlignmentUpdatesOnlyItsTargetThroughTheLivePlaybackQueue() {
        val text = "One. Two."
        val timeline = VoiceStreamPause(VoiceStreamFrames(text), null)
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val played = ArrayList<Float>()
        val source = Source { _, emit ->
            emit(VoicePcmChunk(FloatArray(30_000) { .25f }, wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            val update = requireNotNull(updates.poll(3, TimeUnit.SECONDS))
            assertEquals(0, update.startByte)
            assertEquals(4, update.endByte)
            assertEquals(listOf(0..2), requireNotNull(timeline.captionUpdate(update)).cues.map { it.range })
            assertEquals(0..2, captions.consumed(1_000)?.range)
            assertEquals(VoiceWordCueProvenance.FORCED_ALIGNMENT, captions.active()?.provenance)
            emit(VoicePcmChunk(FloatArray(18_000) { .5f }, wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
        }
        val engine = PocketCaptionVoicePhraseEngine(
            source,
            {
                object : PocketCaptionAlignmentEngine {
                    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment =
                        error("Known neighboring source must reach its typed alignment path")

                    override fun alignNeighborhood(text: String, samples: FloatArray, languageTag: String?, neighborhood: PocketCaptionNeighborhood, checkActive: () -> Unit): PocketCaptionAlignment {
                        checkActive()
                        assertEquals("One. Two.", text)
                        val cue = if (neighborhood.targetStartByte == 0) {
                            VoiceWordCue(0, 3, 480, 20_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)
                        } else {
                            VoiceWordCue(5, 8, 12_000, 30_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)
                        }
                        return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(cue))
                    }

                    override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment =
                        PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)

                    override fun close() = Unit
                }
            },
            sourceWordTiming = true,
            acousticContextFrames = 6_000,
            maxPendingCaptionWindows = 3
        )
        engine.use {
            it.setCaptionAlignmentEnabled(true)
            it.streamCaptioned(text, 0, 1f, { update ->
                val mapped = requireNotNull(timeline.captionUpdate(update))
                val replacement = mapped.cues.map { cue ->
                    VoicePcmCue(cue.startFrame, 0, text, cue.range, cue.endFrame, cue.provenance, 0, cue.startByte, cue.endByte)
                }
                assertTrue(captions.replaceStream(0, mapped.startByte, mapped.endByte, replacement))
                updates.add(update)
            }) { chunk ->
                val mapped = timeline.accept(chunk)
                captions.appendStream(0, text, 0, mapped.cues, mapped.samples.size)
                chunk.onTimelineAccepted?.invoke()
                played.addAll(mapped.samples.asList())
                true
            }
            timeline.finish()
            // The second window completes after producer EOS and still updates
            // the active presentation timeline without changing any played PCM.
            val tail = requireNotNull(updates.poll(3, TimeUnit.SECONDS))
            assertEquals(5, tail.startByte)
            assertEquals(9, tail.endByte)
            assertEquals(listOf(5..7), requireNotNull(timeline.captionUpdate(tail)).cues.map { it.range })
            assertEquals(5..7, captions.consumed(26_000)?.range)
            assertEquals(44_000L, captions.active()?.endFrame)
            assertEquals(IntRange.EMPTY, captions.consumed(44_000)?.range)
            assertArrayEquals(FloatArray(48_000) { index -> if (index < 30_000) .25f else .5f }, played.toFloatArray(), 0f)
        }
    }

    @Test fun declinedChunkAndItsLateTimelineAcknowledgementCannotStartCaptionWork() {
        val calls = AtomicInteger()
        val late = AtomicReference<(() -> Unit)?>()
        val source = Source { _, emit ->
            emit(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 6, 0, 24_000))))
        }
        PocketCaptionVoicePhraseEngine(source, {
            calls.incrementAndGet()
            aligner { _, _ -> error("Declined audio must not enter inference") }
        }, sourceWordTiming = true, acousticContextFrames = 6_000).use { engine ->
            engine.setCaptionAlignmentEnabled(true)
            assertThrows(CancellationException::class.java) {
                engine.streamCaptioned("Hello.", 0, 1f, { error("Retired playback cannot publish") }) { chunk ->
                    late.set(chunk.onTimelineAccepted)
                    false
                }
            }
            requireNotNull(late.get()).invoke()
            assertEquals(0, calls.get())
        }
    }

    @Test fun multilingualPhrasePreservesSdkFallbackUntilItsOwnAcousticPcmCanRefineIt() {
        val text = "São Miguel"
        val pcm = FloatArray(8_000) { .2f }
        val source = Source { _, emit ->
            emit(VoicePcmChunk(pcm, wordCues = listOf(VoiceWordCue(5, 11, 0, 400))))
        }
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val measured = VoiceWordCue(5, 11, 4_800, 7_200, VoiceWordCueProvenance.FORCED_ALIGNMENT)
        val engine = PocketCaptionVoicePhraseEngine(source, {
            aligner { phrase, audio ->
                assertEquals(text, phrase)
                assertArrayEquals(pcm, audio, 0f)
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(measured))
            }
        }, sourceWordTiming = true, phraseClock = true)
        engine.use {
            it.setCaptionAlignmentEnabled(true)
            val chunks = ArrayList<VoicePcmChunk>()
            it.streamCaptioned(text, 0, 1f, updates::add) { chunk -> chunks.add(chunk) }
            assertEquals(listOf(text), source.texts)
            assertArrayEquals(pcm, chunks.flatMap { chunk -> chunk.samples.toList() }.toFloatArray(), 0f)
            assertEquals(listOf(VoiceWordCue(5, 11, 0, 400)), chunks.flatMap { chunk -> chunk.wordCues })
            assertEquals(listOf(measured), updates.poll(3, TimeUnit.SECONDS)?.wordCues)
        }
    }

    @Test fun cueLessPhraseMetadataSurvivesDisabledAcousticWorkAndReplay() {
        val source = Source { _, emit ->
            emit(VoicePcmChunk(FloatArray(4_000) { .25f }))
            emit(VoicePcmChunk(FloatArray(4_000) { .5f }))
        }
        PocketCaptionVoicePhraseEngine(source, { error("Disabled alignment must not load a pack") }, sourceWordTiming = false).use { engine ->
            repeat(3) {
                engine.resetCancellation()
                engine.setCaptionAlignmentEnabled(false)
                val timeline = VoiceStreamPause(VoiceStreamFrames("Hello world"), null)
                val captions = VoicePcmCaptions(preferAcousticCorrections = true)
                var samples = 0
                engine.streamCaptioned("Hello world", 0, 1f, { error("Disabled acoustic work must not publish") }) { chunk ->
                    val mapped = timeline.accept(chunk)
                    captions.appendStream(0, "Hello world", 0, mapped.cues, mapped.samples.size)
                    samples += mapped.samples.size
                    true
                }
                timeline.finish()
                assertEquals(8_000, samples)
                val cue = requireNotNull(captions.consumed(2_000))
                assertEquals("Hello world", cue.text)
                assertEquals(0..10, cue.range)
                assertEquals(VoiceWordCueProvenance.SYNTHESIS_SEGMENT, cue.provenance)
                assertNull(captions.consumed(3_000, advancing = false))
                assertEquals(cue.range, captions.active()?.range)
                assertEquals(IntRange.EMPTY, captions.consumed(8_000)?.range)
                assertEquals(PocketCaptionStatus.DISABLED, engine.captionStatus)
            }
        }
    }

    @Test fun fourReplaysVerifyWordsAcrossDifferentPacketBoundariesBeforeThePhraseFinishes() {
        val pcm = FloatArray(1440) { it * .0001f }
        val word = VoiceWordCue(0, 4, 150, 560, VoiceWordCueProvenance.FORCED_ALIGNMENT)
        val observed = LinkedBlockingQueue<VoiceCaptionUpdate>()
        var pass = 0
        val source = Source { _, emit ->
            val audio = pcm.copyOf()
            if (pass == 5) audio[217] = .9f
            emit(VoicePcmChunk(audio.copyOfRange(0, 360)))
            emit(VoicePcmChunk(audio.copyOfRange(360, 720)))
            if (pass in 1..4) assertEquals(listOf(word), observed.poll(2, TimeUnit.SECONDS)?.wordCues)
            if (pass == 5) assertNull(observed.poll(100, TimeUnit.MILLISECONDS))
            emit(VoicePcmChunk(audio.copyOfRange(720, 1440)))
        }
        PocketCaptionVoicePhraseEngine(source, {
            aligner { _, _ -> PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(word)) }
        }, sourceWordTiming = false, phraseClock = true).use { engine ->
            for (number in 0..5) {
                pass = number
                engine.resetCancellation()
                engine.setCaptionAlignmentEnabled(true)
                engine.updateCaptionPlaybackState(VoiceCaptionPlaybackState(0, 400, number > 0))
                val played = mutableListOf<Float>()
                engine.streamCaptioned("São Miguel", 0, 1f, observed::add) {
                    played.addAll(it.samples.asList())
                    true
                }
                val expected = pcm.copyOf().also { if (number == 5) it[217] = .9f }
                assertArrayEquals(expected, played.toFloatArray(), 0f)
                if (number == 0) assertEquals(listOf(word), observed.poll(2, TimeUnit.SECONDS)?.wordCues)
            }
        }
    }

    @Test fun incrementalReplayRequiresTheCurrentUtf8WordAndMatchingAudio() {
        val pcm = floatArrayOf(.1f, .2f, .3f, .4f)
        val cue = VoiceWordCue(0, 4, 0, 4, VoiceWordCueProvenance.FORCED_ALIGNMENT)
        PocketCaptionReplay().use { replay ->
            val original = requireNotNull(replay.begin(null, "pt-PT", 0, 1f))
            original.append("São Miguel")
            original.remember(listOf(cue), 0, pcm)
            for (text in listOf("Sais", "São")) {
                val pass = requireNotNull(replay.begin(null, "pt-PT", 0, 1f))
                pass.append(text)
                val seen = LinkedBlockingQueue<VoiceWordCue>()
                pass.observe(0, pcm, { true }, seen::add)
                if (text == "São") assertEquals(cue, seen.poll(2, TimeUnit.SECONDS)) else assertNull(seen.poll(100, TimeUnit.MILLISECONDS))
            }
        }
    }

    @Test fun longRegionalClauseUsesBoundedCopiesOfItsOwnPcmWithoutChangingSynthesis() {
        val phrase = "um dois três quatro cinco seis sete oito nove dez onze doze treze catorze quinze dezasseis"
        val audio = FloatArray(12 * VOICE_PCM_SAMPLE_RATE) { (it % 257) / 257f }
        val matches = LinkedBlockingQueue<Pair<String, FloatArray>>()
        val source = Source { _, emit ->
            for (offset in audio.indices step 4_800) assertTrue(emit(VoicePcmChunk(audio.copyOfRange(offset, offset + 4_800))))
        }
        PocketCaptionVoicePhraseEngine(source, {
            aligner { text, pcm ->
                matches.add(text to pcm.copyOf())
                PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)
            }
        }, sourceWordTiming = false, maxPendingCaptionWindows = 3, phraseClock = true).use { engine ->
            engine.setCaptionAlignmentEnabled(true)
            var frames = 0
            engine.streamCaptioned(phrase, 0, 1f, { assertTrue(it.wordCues.isEmpty()) }) { chunk ->
                assertArrayEquals(audio.copyOfRange(frames, frames + chunk.samples.size), chunk.samples, 0f)
                frames += chunk.samples.size
                true
            }
            assertEquals(listOf(phrase), source.texts)
            assertEquals(audio.size, frames)
            val first = requireNotNull(matches.poll(3, TimeUnit.SECONDS))
            val last = requireNotNull(matches.poll(3, TimeUnit.SECONDS))
            assertEquals(phrase, first.first + last.first)
            assertTrue(first.second.size <= PocketCaptionPolicy.MAX_PHRASE_FRAMES)
            assertTrue(last.second.size <= PocketCaptionPolicy.MAX_PHRASE_FRAMES)
            assertArrayEquals(audio.copyOfRange(0, first.second.size), first.second, 0f)
            assertArrayEquals(audio.copyOfRange(audio.size - last.second.size, audio.size), last.second, 0f)
        }
    }

    @Test fun aCaptionTextLimitCannotInterruptTheProducer() {
        val statuses = mutableListOf<PocketCaptionStatus>()
        PocketCaptionCapture(false, { _, _, _, _, _, _ -> error("Truncated text cannot own the whole phrase") }, statuses::add).use { capture ->
            capture.appendText("início")
            capture.appendText("á".repeat(VoiceIncrementalStreamLimits.MAX_INPUT_BYTES))
            capture.accept(VoicePcmChunk(floatArrayOf(.25f)))
            capture.finish()
        }
        assertEquals(listOf(PocketCaptionStatus.TEXT_LIMIT), statuses)
    }

    @Test fun captionsOffPreserveImmediateUnsplitPcm() {
        val original = VoicePcmChunk(floatArrayOf(.1f, -.2f))
        val source = Source { _, emit -> emit(original) }
        var opens = 0
        val engine = PocketCaptionVoicePhraseEngine(source, {
            opens++
            null
        })
        engine.setCaptionAlignmentEnabled(false)
        val text = "one two three four five six seven eight nine ten"
        engine.stream(text, 0, 1f) {
            assertTrue(it === original)
            true
        }
        assertEquals(listOf(text), source.texts)
        assertEquals(0, opens)
        assertEquals(PocketCaptionStatus.DISABLED, engine.captionStatus)
        engine.close()
    }

    @Test fun liveCaptionOffCancelsSlowAlignmentWithoutTakingTheSpeechOwnerOrChangingPcm() {
        assertSlowAlignmentLeavesSpeechUnchanged(disableCaptions = true)
    }

    @Test fun lowAudioReservePreemptsSlowAlignmentWhileCaptionsStayEnabledAndPcmMatchesCaptionsOff() {
        assertSlowAlignmentLeavesSpeechUnchanged(disableCaptions = false)
    }

    private fun assertSlowAlignmentLeavesSpeechUnchanged(disableCaptions: Boolean) {
        val expected = listOf(
            VoicePcmChunk(FloatArray(4_000) { .1f }, wordCues = listOf(VoiceWordCue(0, 6, 0, 4_000))),
            VoicePcmChunk(FloatArray(4_000) { .2f }, wordCues = listOf(VoiceWordCue(7, 13, 4_000, 8_000)))
        )
        val results = ArrayList<List<VoicePcmChunk>>()
        for (captionsEnabled in listOf(false, true)) {
            val firstEmitted = CountDownLatch(1)
            val releaseSpeech = CountDownLatch(1)
            val enteredAlignment = CountDownLatch(1)
            val cancelledAlignment = CountDownLatch(1)
            val stoppedCaptions = CountDownLatch(1)
            val returned = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            val observed = ArrayList<VoicePcmChunk>()
            val calls = AtomicInteger()
            val source = Source { text, emit ->
                if (text == "warm.") {
                    check(emit(VoicePcmChunk(FloatArray(4_000) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, 4_000)))))
                } else {
                    check(emit(expected[0]))
                    firstEmitted.countDown()
                    check(releaseSpeech.await(5, TimeUnit.SECONDS))
                    check(emit(expected[1]))
                }
            }
            val engine = PocketCaptionVoicePhraseEngine(source, {
                object : PocketCaptionAlignmentEngine {
                    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                        if (calls.incrementAndGet() == 1) return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                        enteredAlignment.countDown()
                        check(cancelledAlignment.await(5, TimeUnit.SECONDS))
                        throw CancellationException("Optional analysis cancelled")
                    }
                    override fun cancel() {
                        cancelledAlignment.countDown()
                    }
                    override fun close() = Unit
                }
            }, sourceWordTiming = true)
            engine.setCaptionAlignmentEnabled(captionsEnabled)
            if (captionsEnabled) {
                val warmed = CountDownLatch(1)
                engine.updateCaptionPlaybackState(VoiceCaptionPlaybackState(4_000, 400, false))
                engine.streamCaptioned("warm.", 0, 1f, { warmed.countDown() }) { true }
                assertTrue(warmed.await(3, TimeUnit.SECONDS))
                engine.resetCancellation()
            }
            engine.updateCaptionPlaybackState(VoiceCaptionPlaybackState(4_000, 400, true))
            val speechOwner = Thread {
                try {
                    engine.streamCaptioned("Hello. Voice.", 0, 1f, { error("Disabled acoustic metadata escaped") }) {
                        // A one-shot timeline acknowledgement is ownership metadata;
                        // audio and source-owned cues must still be identical.
                        observed += it.copy(onTimelineAccepted = null)
                        true
                    }
                } catch (error: Throwable) {
                    failure.set(error)
                } finally {
                    returned.countDown()
                }
            }.also(Thread::start)
            var toggle: Thread? = null
            try {
                assertTrue(firstEmitted.await(3, TimeUnit.SECONDS))
                if (captionsEnabled) {
                    assertTrue(enteredAlignment.await(3, TimeUnit.SECONDS))
                    toggle = Thread {
                        if (disableCaptions) {
                            engine.stopCaptionAlignment()
                        } else {
                            engine.updateCaptionPlaybackState(VoiceCaptionPlaybackState(100, 400, true))
                        }
                        stoppedCaptions.countDown()
                    }.also(Thread::start)
                    assertTrue("Optional work cannot acquire the active speech monitor", stoppedCaptions.await(1, TimeUnit.SECONDS))
                    assertEquals(0L, cancelledAlignment.count)
                    if (disableCaptions) assertEquals(PocketCaptionStatus.DISABLED, engine.captionStatus)
                }
                assertEquals(1L, returned.count)
                assertFalse("Optional cancellation must leave the speech delegate running", source.cancelled)
                releaseSpeech.countDown()
                assertTrue(returned.await(3, TimeUnit.SECONDS))
                assertEquals(null, failure.get())
                assertEquals(expected, observed)
                results += observed
            } finally {
                releaseSpeech.countDown()
                cancelledAlignment.countDown()
                toggle?.join(3_000)
                speechOwner.join(3_000)
                engine.close()
            }
        }
        assertEquals("Captions on/off retain the same PCM and source-owned word cues", results[0], results[1])
    }

    @Test fun captionsOnPreserveOneUnsplitSynthesisAndNeverOpenAlignmentWithoutAConsumer() {
        val pcm = FloatArray(9_000) { (it % 71 - 35) / 100f }
        val source = Source { _, emit -> emit(VoicePcmChunk(pcm)) }
        val engine = PocketCaptionVoicePhraseEngine(source, { error("No acoustic consumer exists") })
        engine.setCaptionAlignmentEnabled(true)
        val text = "Café one two three four five six seven eight nine. A whole second sentence."
        val chunks = mutableListOf<VoicePcmChunk>()
        engine.stream(text, 0, 1f) {
            chunks += it
            true
        }
        assertEquals(listOf(text), source.texts)
        assertArrayEquals(pcm, chunks.flatMap { it.samples.toList() }.toFloatArray(), 0f)
        val finished = chunks.flatMap { it.wordCues }.filter(VoiceWordCue::finalEnd)
        assertEquals(1, finished.size)
        assertEquals(0L to pcm.size.toLong(), finished.single().let { it.startFrame to it.endFrame })
        assertEquals(text, text.toByteArray().copyOfRange(finished.single().startByte, finished.single().endByte).decodeToString())
        engine.close()
    }

    @Test fun delayedAcousticCuesMapThroughTheAlreadyEmittedPauseFilteredAudio() {
        val pcm = FloatArray(20_000) { if (it < 4_000 || it >= 16_000) .25f else 0f }
        val source = Source { _, emit -> emit(VoicePcmChunk(pcm)) }
        val engine = PocketCaptionVoicePhraseEngine(source, {
            aligner { text, audio ->
                assertArrayEquals(pcm, audio, 0f)
                PocketCaptionPolicy.align(text, audio.size, PocketCaptionTranscript(listOf(PocketCaptionWord("Hello", 0.0, 4_000.0 / 24_000), PocketCaptionWord("world", 16_000.0 / 24_000, 20_000.0 / 24_000)), true))
            }
        })
        engine.setCaptionAlignmentEnabled(true)
        val timeline = VoiceStreamPause(VoiceStreamFrames("Hello world"), VoiceQuietLimiter(24_000, 100))
        val raw = ArrayList<Float>()
        val retained = ArrayList<Float>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned("Hello world", 0, .5f, { updates.add(it) }) { chunk ->
            raw.addAll(chunk.samples.toList())
            val mapped = timeline.accept(chunk)
            retained.addAll(mapped.samples.toList())
            true
        }
        timeline.finish()
        val update = checkNotNull(updates.poll(3, TimeUnit.SECONDS))
        val finalCues = checkNotNull(timeline.captionUpdate(update)).cues
        assertArrayEquals(pcm, raw.toFloatArray(), 0f)
        assertTrue(retained.size < pcm.size)
        assertEquals(listOf(0..4, 6..10), finalCues.map { it.range })
        assertEquals((retained.size - 4_000).toLong(), finalCues.last().startFrame)
        assertEquals(retained.size.toLong(), finalCues.last().endFrame)
        assertTrue(finalCues.all { it.provenance == VoiceWordCueProvenance.ASR_ALIGNMENT })
        assertEquals(PocketCaptionStatus.ALIGNED, engine.captionStatus)
        engine.close()
    }

    @Test fun wholeUtteranceAcousticUpdateRetainsUtf8OffsetsWithoutSplittingSynthesis() {
        val pcm = FloatArray(12_000) { .25f }
        val source = Source { _, emit -> emit(VoicePcmChunk(pcm)) }
        val engine = PocketCaptionVoicePhraseEngine(source, {
            aligner { text, audio ->
                val tokens = Regex("\\S+").findAll(text).map { it.value }.toList()
                PocketCaptionPolicy.align(text, audio.size, PocketCaptionTranscript(tokens.mapIndexed { index, word -> PocketCaptionWord(word, index * .05, (index + 1) * .05) }, true))
            }
        })
        engine.setCaptionAlignmentEnabled(true)
        val text = "Café one two three four five six seven eight nine"
        val chunks = ArrayList<VoicePcmChunk>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned(text, 0, 1f, { updates.add(it) }) {
            chunks += it
            true
        }
        assertEquals(listOf(text), source.texts)
        assertArrayEquals(pcm, chunks.flatMap { it.samples.toList() }.toFloatArray(), 0f)
        val update = checkNotNull(updates.poll(3, TimeUnit.SECONDS))
        assertEquals(10, update.wordCues.size)
        assertEquals(9_600L, update.wordCues[8].startFrame)
        assertEquals("eight", text.toByteArray().copyOfRange(update.wordCues[8].startByte, update.wordCues[8].endByte).decodeToString())
        val frames = VoiceStreamFrames(text)
        chunks.forEach { frames.accept(it) }
        frames.finish()
        assertEquals(10, checkNotNull(frames.captionUpdate(update)).cues.size)
        engine.close()
    }

    @Test fun unavailablePrefixPackReportsStatusWithoutReplacingSdkTimingOnWarmReuse() {
        val source = Source { text, emit ->
            emit(VoicePcmChunk(FloatArray(2_400) { .2f }, wordCues = listOf(VoiceWordCue(0, text.toByteArray().size, 0, 2_400))))
        }
        PocketCaptionVoicePhraseEngine(
            source,
            { null },
            captionImplementationId = PocketCaptionPolicy.IMPLEMENTATION_ID,
            captionModelSha256 = "a".repeat(64),
            sourceWordTiming = true,
            acousticContextFrames = 6_000,
            phraseClock = true,
            openPrefixAlignment = true
        ).use { engine ->
            val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
            for (text in listOf("Bonjour", "Olá")) {
                engine.resetCancellation()
                engine.setCaptionAlignmentEnabled(true)
                val frames = VoiceStreamFrames(text)
                engine.streamCaptioned(text, 0, 1f, updates::add) { chunk ->
                    frames.accept(chunk)
                    chunk.onTimelineAccepted?.invoke()
                    true
                }
                frames.finish()
                val update = requireNotNull(updates.poll(3, TimeUnit.SECONDS))
                assertEquals("PACK_UNAVAILABLE", update.alignmentEvidence?.status)
                assertEquals(text.toByteArray().size, update.endByte)
                assertEquals(2_400L, update.endFrame)
                assertTrue(update.wordCues.isEmpty())
                assertNull(frames.captionUpdate(update))
                assertTrue(updates.isEmpty())
            }
        }
    }

    @Test fun blockedModelOpeningCannotHoldAnyPcmOrTheSynthesisOwner() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val observed = AtomicInteger()
        val source = Source { _, emit ->
            emit(VoicePcmChunk(FloatArray(4_000) { .2f }))
            emit(VoicePcmChunk(FloatArray(4_000) { .3f }))
        }
        val engine = PocketCaptionVoicePhraseEngine(source, {
            entered.countDown()
            check(release.await(3, TimeUnit.SECONDS))
            null
        })
        engine.setCaptionAlignmentEnabled(true)
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val owner = Thread {
            try {
                engine.streamCaptioned("hello", 0, 1f, { updates.add(it) }) {
                    observed.addAndGet(it.samples.size)
                    true
                }
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                returned.countDown()
            }
        }.also(Thread::start)
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(returned.await(3, TimeUnit.SECONDS))
            assertEquals(null, failure.get())
            assertEquals(8_000, observed.get())
            assertEquals(1L, release.count)
            release.countDown()
            assertTrue(checkNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isEmpty())
            assertEquals(PocketCaptionStatus.PACK_UNAVAILABLE, engine.captionStatus)
        } finally {
            release.countDown()
            owner.join(3_000)
            engine.close()
        }
    }

    @Test fun aSlowAlignmentCannotBlockLaterSpeechOrAccumulateUnboundedPendingWindows() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val source = Source { _, emit -> emit(VoicePcmChunk(FloatArray(4_000) { .2f })) }
        val engine = PocketCaptionVoicePhraseEngine(source, {
            aligner { _, _ ->
                if (calls.incrementAndGet() == 1) {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                }
                PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH)
            }
        })
        engine.setCaptionAlignmentEnabled(true)
        val completed = LinkedBlockingQueue<Int>()
        var frames = 0
        try {
            engine.streamCaptioned("first", 0, 1f, { completed.add(0) }) {
                frames += it.samples.size
                true
            }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            for (index in 1..5) {
                engine.streamCaptioned("later $index", 0, 1f, { completed.add(index) }) {
                    frames += it.samples.size
                    true
                }
            }
            assertEquals(24_000, frames)
            assertEquals(6, source.texts.size)
            assertEquals(1L, release.count)
            release.countDown()
            assertEquals(0, completed.poll(3, TimeUnit.SECONDS))
            assertEquals(5, completed.poll(3, TimeUnit.SECONDS))
            assertTrue(completed.isEmpty())
            assertEquals(2, calls.get())
        } finally {
            release.countDown()
            engine.close()
        }
    }

    @Test fun mismatchedAcousticsLeaveEveryAlreadyEmittedSampleAndPhraseCueIntact() {
        val pcm = FloatArray(4_000) { .125f }
        val source = Source { _, emit -> emit(VoicePcmChunk(pcm)) }
        val engine = PocketCaptionVoicePhraseEngine(source, { aligner { _, _ -> PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH) } })
        engine.setCaptionAlignmentEnabled(true)
        val output = ArrayList<Float>()
        val cues = ArrayList<VoiceWordCue>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned("hello", 0, .5f, { updates.add(it) }) {
            output.addAll(it.samples.toList())
            cues.addAll(it.wordCues.filter(VoiceWordCue::finalEnd))
            true
        }
        assertArrayEquals(pcm, output.toFloatArray(), 0f)
        assertEquals(listOf(0L to 4_000L), cues.map { it.startFrame to it.endFrame })
        assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT })
        assertTrue(checkNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isEmpty())
        assertEquals(PocketCaptionStatus.TEXT_MISMATCH, engine.captionStatus)
        engine.close()
    }

    @Test fun cancellationSuppressesLateMetadataAndCloseWaitsForNativeReturnAfterAudioCompleted() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val nativeReturned = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closeStarted = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val updates = AtomicInteger()
        val source = Source { _, emit -> emit(VoicePcmChunk(FloatArray(4_000) { .2f })) }
        val engine = PocketCaptionVoicePhraseEngine(source, {
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    entered.countDown()
                    try {
                        check(release.await(3, TimeUnit.SECONDS))
                        return PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH)
                    } finally {
                        nativeReturned.countDown()
                    }
                }
                override fun close() {
                    check(nativeReturned.count == 0L) { "Native owner was freed while align was still running" }
                    closed.countDown()
                }
            }
        })
        engine.setCaptionAlignmentEnabled(true)
        var emitted = 0
        engine.streamCaptioned("hello", 0, 1f, { updates.incrementAndGet() }) {
            emitted += it.samples.size
            true
        }
        assertEquals(4_000, emitted)
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        engine.cancel()
        val closer = Thread {
            try {
                closeStarted.countDown()
                engine.close()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.also(Thread::start)
        try {
            assertTrue(closeStarted.await(3, TimeUnit.SECONDS))
            assertEquals(1L, nativeReturned.count)
            assertEquals(1L, closed.count)
            release.countDown()
            closer.join(3_000)
            assertFalse(closer.isAlive)
            assertEquals(null, failure.get())
            assertEquals(0, updates.get())
            assertTrue(source.closed)
            assertEquals(0L, closed.count)
        } finally {
            release.countDown()
            closer.join(3_000)
        }
    }

    @Test fun failedAlignmentRetirementQuarantinesWrapperButStillClosesDelegate() {
        val source = Source { _, emit -> emit(VoicePcmChunk(FloatArray(4_000) { .2f })) }
        var quarantined: Any? = null
        val engine = PocketCaptionVoicePhraseEngine(source, {
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit) = PocketCaptionAlignment(PocketCaptionStatus.TEXT_MISMATCH)
                override fun close() = throw IllegalStateException("unconfirmed native close")
            }
        }, { quarantined = it })
        engine.setCaptionAlignmentEnabled(true)
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned("hello", 0, 1f, { updates.add(it) }) { true }
        checkNotNull(updates.poll(3, TimeUnit.SECONDS))
        assertThrows(PocketCaptionCleanupFailure::class.java) { engine.close() }
        assertTrue(quarantined === engine)
        assertTrue(source.closed)
        assertThrows(IllegalStateException::class.java) { engine.resetCancellation() }
    }
}
