package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.PocketForcedAlignment
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses real source projection, Sonic and caption queues with controlled native alignment results. */
class PocketForcedCaptionIntegrationTest {
    private class Source(private val sampleCount: Int = 24_000) : VoicePhraseEngine {
        private var voice = "estelle"
        var calls = 0
        val inputDeltas = mutableListOf<String>()
        var lastPcm = FloatArray(0)
        override val supportsStreaming = true
        override val supportsIncrementalInput = true
        override val synthesisLanguageTag get() = SpeechLanguages.forVoice(voice)?.tag
        override fun selectVoice(voiceId: String) {
            require(SpeechLanguages.forVoice(voiceId) != null)
            voice = voiceId
        }
        override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
            calls++
            val observed = ArrayList<Float>()
            val tempo = VoiceTempoProcessor(speed)
            val sink: (VoicePcmChunk) -> Unit = { chunk ->
                observed += chunk.samples.toList()
                check(emit(chunk))
            }
            tempo.accept(VoicePcmChunk(FloatArray(sampleCount) { (.2 * sin(2 * PI * 180 * it / VOICE_PCM_SAMPLE_RATE)).toFloat() }), sink)
            tempo.finish(sink)
            lastPcm = observed.toFloatArray()
        }
        override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
            val text = StringBuilder()
            while (true) {
                val next = nextText() ?: break
                inputDeltas += next
                text.append(next)
            }
            stream(text.toString(), speaker, speed, emit)
        }
        override fun resetCancellation() = Unit
        override fun cancel() = Unit
        override fun close() = Unit
    }

    @Test fun warmReuseReadsActualLanguageAfterEverySuccessfulVoiceChange() {
        val source = Source()
        var opens = 0
        val languages = mutableListOf<String?>()
        val engine = wrapper(source) { checkActive ->
            opens++
            val loaded = aligner(checkActive)
            object : PocketCaptionAlignmentEngine by loaded {
                override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                    languages += languageTag
                    return loaded.alignWindow(text, samples, languageTag, leadingContextFrames, trailingContextFrames, checkActive)
                }
            }
        }
        engine.setCaptionAlignmentEnabled(true)
        val attempts = mutableSetOf<Long>()
        for ((voice, text, language) in listOf(
            Triple("alba", "hello", "en-US"),
            Triple("estelle", "été", "fr-FR"),
            Triple("rafael", "coração", "pt-BR"),
            Triple("daan", "hallo", "nl-NL"),
            Triple("estelle", "prêt", "fr-FR")
        )) {
            engine.prepareDelegate { it.selectVoice(voice) }
            streamAndAwait(engine, text)
            val evidence = checkNotNull(engine.captionAlignmentEvidence)
            assertEquals(language, evidence.languageTag)
            assertEquals("ALIGNED", evidence.status)
            assertEquals(1, evidence.alignedWords)
            assertEquals(1, evidence.fallbackSegments)
            assertTrue(attempts.add(evidence.attemptId))
        }
        assertEquals(listOf("en-US", "fr-FR", "pt-BR", "nl-NL", "fr-FR"), languages)
        assertEquals(1, opens)
        assertThrows(IllegalArgumentException::class.java) { engine.prepareDelegate { it.selectVoice("unavailable") } }
        streamAndAwait(engine, "prêt")
        assertEquals("fr-FR", engine.captionAlignmentEvidence?.languageTag)
        engine.close()
    }

    @Test fun installingAMissingPackIsRetriedWithoutRecreatingTheSpeechEngine() {
        val source = Source()
        var installed = false
        var opens = 0
        val engine = wrapper(source) { checkActive ->
            opens++
            if (installed) aligner(checkActive) else null
        }
        engine.setCaptionAlignmentEnabled(true)
        streamAndAwait(engine, "bonjour")
        assertEquals("PACK_UNAVAILABLE", engine.captionAlignmentEvidence?.status)
        assertEquals(1, engine.captionAlignmentEvidence?.fallbackSegments)
        installed = true
        streamAndAwait(engine, "bonjour")
        assertEquals("ALIGNED", engine.captionAlignmentEvidence?.status)
        assertEquals(1, engine.captionAlignmentEvidence?.fallbackSegments)
        assertEquals(2, opens)
        assertEquals(2, source.calls)
        engine.close()
    }

    @Test fun residentMemoryRejectionRetiresTheLeaseAndTheNextStreamCanRecover() {
        val source = Source()
        var available = false
        var opens = 0
        var released = 0
        val engine = wrapper(source) { checkActive ->
            opens++
            aligner(checkActive, { resident -> !resident || available }, { released++ })
        }
        engine.setCaptionAlignmentEnabled(true)
        streamAndAwait(engine, "bonjour")
        assertEquals("MEMORY_NOT_ADMITTED", engine.captionAlignmentEvidence?.status)
        assertEquals(1, released)
        available = true
        streamAndAwait(engine, "bonjour")
        assertEquals("ALIGNED", engine.captionAlignmentEvidence?.status)
        assertEquals(2, opens)
        engine.close()
        assertEquals(2, released)
    }

    @Test fun actualPostSonicAudioIsAlignedOnceAndItsCuesProjectToOriginalPronunciationRanges() {
        for (speed in listOf(.5f, 1f, 2f)) {
            val source = Source()
            val input = "Le CPU fonctionne."
            val projection = VoicePronunciationDictionary(mapOf("CPU" to "processeur"), "fr-FR").project(input)
            val engine = wrapper(source) { checkActive ->
                aligner(
                    checkActive,
                    native = object : PocketForcedCaptionNativeApi {
                        override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray): PocketForcedAlignment.Result {
                            assertEquals(24_000, sampleRate)
                            assertArrayEquals(source.lastPcm, samples, 0f)
                            return forcedCaptionResult(tokens.size, samples.size)
                        }
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                )
            }
            engine.setCaptionAlignmentEnabled(true)
            val frames = VoiceStreamFrames(projection.text, sourceCharacters = projection.sourceCharacters)
            val captions = VoicePcmCaptions()
            val output = mutableListOf<Float>()
            val update = streamAndAwait(engine, projection.text, speed) { chunk ->
                val mapped = frames.accept(chunk)
                captions.appendStream(0, input, 0, mapped, chunk.samples.size)
                output += chunk.samples.toList()
                true
            }
            frames.finish()
            val mapped = checkNotNull(frames.captionUpdate(update))
            val cues = mapped.cues
            assertTrue(
                captions.replaceStream(
                    0,
                    mapped.startByte,
                    mapped.endByte,
                    cues.map {
                        VoicePcmCue(it.startFrame, 0, input, it.range, it.endFrame, it.provenance, 0, it.startByte, it.endByte)
                    }
                )
            )
            assertArrayEquals(source.lastPcm, output.toFloatArray(), 0f)
            assertEquals(listOf("Le", "CPU", "fonctionne"), cues.map { input.slice(it.range) })
            assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.FORCED_ALIGNMENT })
            for (cue in cues) {
                captions.consumed(cue.startFrame)
                assertEquals(cue.range, captions.active()?.range)
            }
            engine.close()
        }
    }

    @Test fun acousticRejectionPreservesEverySampleAndOnlyEmitsCountedPhraseFallback() {
        val source = Source()
        val engine = wrapper(source) { checkActive ->
            aligner(
                checkActive,
                native = object : PocketForcedCaptionNativeApi {
                    override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray) = forcedCaptionResult(0, samples.size, "TEXT_MISMATCH")
                    override fun cancel() = Unit
                    override fun close() = Unit
                }
            )
        }
        engine.setCaptionAlignmentEnabled(true)
        val output = mutableListOf<Float>()
        val cues = mutableListOf<VoiceWordCue>()
        val update = streamAndAwait(engine, "mauvais texte") {
            output += it.samples.toList()
            cues += it.wordCues.filter(VoiceWordCue::finalEnd)
            true
        }
        assertArrayEquals(source.lastPcm, output.toFloatArray(), 0f)
        assertEquals(1, cues.size)
        assertEquals(VoiceWordCueProvenance.SYNTHESIS_SEGMENT, cues.single().provenance)
        assertTrue(update.wordCues.isEmpty())
        assertEquals("ACOUSTIC_REJECTION", engine.captionAlignmentEvidence?.status)
        assertEquals(0, engine.captionAlignmentEvidence?.alignedWords)
        assertEquals(1, engine.captionAlignmentEvidence?.fallbackSegments)
        engine.close()
    }

    @Test fun aCorrectedFutureOnsetClearsPrematureEmphasisWithoutRevivingEarlierWords() {
        val text = "Hello world"
        val frames = VoiceStreamFrames(text)
        val captions = VoicePcmCaptions()
        val provisional = frames.accept(
            VoicePcmChunk(
                FloatArray(3_000) { .2f },
                wordCues = listOf(VoiceWordCue(0, 5, 0, 1_000), VoiceWordCue(6, 11, 1_000, 2_000))
            )
        )
        captions.appendStream(0, text, 0, provisional, 3_000)
        captions.consumed(1_500)
        assertEquals(6..10, captions.active()?.range)
        assertEquals(1_000L, captions.active()?.frame)

        // The old word now overlaps the clock and the current word moves into the future.
        // Do not replay the earlier word or keep highlighting the prematurely displayed one.
        val update = checkNotNull(
            frames.captionUpdate(
                VoiceCaptionUpdate(
                    0,
                    11,
                    0,
                    3_000,
                    listOf(
                        VoiceWordCue(0, 5, 0, 1_800, VoiceWordCueProvenance.FORCED_ALIGNMENT),
                        VoiceWordCue(6, 11, 1_800, 2_800, VoiceWordCueProvenance.FORCED_ALIGNMENT)
                    )
                )
            )
        )
        assertTrue(
            captions.replaceStream(
                0,
                update.startByte,
                update.endByte,
                update.cues.map {
                    VoicePcmCue(it.startFrame, 0, text, it.range, it.endFrame, it.provenance, 0, it.startByte, it.endByte)
                }
            )
        )
        // A pause cannot consume new events. As soon as presentation resumes, the
        // premature word clears, and only the acoustically measured onset restores it.
        assertEquals(null, captions.consumed(1_500, advancing = false))
        assertEquals(6..10, captions.active()?.range)
        captions.consumed(1_501)
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        captions.consumed(1_799)
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        for (frame in listOf(1_800L, 2_799L)) {
            captions.consumed(frame)
            assertEquals(6..10, captions.active()?.range)
            assertEquals(1_800L, captions.active()?.frame)
        }
        captions.consumed(2_800)
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        assertEquals(3_000L, frames.frames)
    }

    @Test fun suppressedNativeRevisionStillReleasesItsRawTailForTheFollowingWord() {
        val text = "Hello world"
        val frames = VoiceStreamFrames(text)
        val captions = VoicePcmCaptions()
        val audio = FloatArray(3_000) { .2f }
        captions.appendStream(0, text, 0, frames.accept(VoicePcmChunk(audio, wordCues = listOf(VoiceWordCue(0, 5, 0, 2_000)))), audio.size)
        val acoustic = checkNotNull(frames.captionUpdate(VoiceCaptionUpdate(0, 5, 0, 3_000, listOf(VoiceWordCue(0, 5, 0, 900, VoiceWordCueProvenance.FORCED_ALIGNMENT)))))
        assertTrue(
            captions.replaceStream(
                0,
                acoustic.startByte,
                acoustic.endByte,
                acoustic.cues.map {
                    VoicePcmCue(it.startFrame, 0, text, it.range, it.endFrame, it.provenance, 0, it.startByte, it.endByte)
                }
            )
        )

        // The provisional correction is hidden by acoustic timing, but its raw frontier
        // still determines whether the producer's following word is a valid append.
        val revision = frames.accept(VoicePcmChunk(FloatArray(0), wordCues = listOf(VoiceWordCue(0, 5, 0, 1_000, revision = 1))))
        captions.appendStream(0, text, 0, revision, 0)
        val following = frames.accept(VoicePcmChunk(FloatArray(0), wordCues = listOf(VoiceWordCue(6, 11, 1_000, 2_500))))
        captions.appendStream(0, text, 0, following, 0)
        frames.finish()
        captions.consumed(1_000)
        assertEquals(6..10, captions.active()?.range)
        assertEquals(1_000L, captions.active()?.frame)
        assertEquals(3_000L, frames.frames)
        assertTrue(audio.all { it == .2f })
    }

    @Test fun cancelReachesOnlyTheActiveNativeOwnerAndCloseWaitsForItsReturn() {
        val entered = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closeStarted = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val updates = AtomicInteger()
        var cancels = 0
        var released = false
        var emitted = 0
        val native = object : PocketForcedCaptionNativeApi {
            override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray): PocketForcedAlignment.Result {
                entered.countDown()
                try {
                    check(leave.await(3, TimeUnit.SECONDS))
                    return forcedCaptionResult(tokens.size, samples.size)
                } finally {
                    returned.countDown()
                }
            }
            override fun cancel() {
                cancels++
            }
            override fun close() {
                check(returned.count == 0L)
                closed.countDown()
            }
        }
        val engine = wrapper(Source()) { checkActive -> aligner(checkActive, released = { released = true }, native = native) }
        engine.setCaptionAlignmentEnabled(true)
        engine.streamCaptioned("bonjour", 0, 1f, { updates.incrementAndGet() }) {
            emitted += it.samples.size
            true
        }
        assertTrue(emitted > 0)
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        engine.cancel()
        assertEquals(1, cancels)
        assertFalse(released)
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
            assertEquals(1L, returned.count)
            assertEquals(1L, closed.count)
            leave.countDown()
            closer.join(3_000)
            assertFalse(closer.isAlive)
            assertEquals(null, failure.get())
            assertEquals(0, updates.get())
            assertTrue(released)
        } finally {
            leave.countDown()
            closer.join(3_000)
        }
    }

    @Test fun incrementalNativeEntryPreservesSplitWordsAndRefinesOneContinuousAudioTimeline() {
        val source = Source(48_000)
        val engine = wrapper(source) { aligner(it) }
        assertTrue(engine.supportsIncrementalInput)
        engine.setCaptionAlignmentEnabled(true)
        assertTrue(engine.supportsIncrementalInput)
        val text = "Café one two three four five six seven. Bonjour à tous."
        val deltas = listOf("Ca", "fé one two three four five ", "six seven. Bon", "jour à tous.")
        val input = ArrayDeque(deltas)
        val projection = VoiceIncrementalTextMap()
        val frames = VoiceStreamFrames.incremental(projection)
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamInputCaptioned({ input.removeFirstOrNull()?.also(projection::append) }, 0, 1f, { updates.add(it) }) { chunk ->
            frames.accept(chunk)
            true
        }
        frames.finish()
        val update = checkNotNull(updates.poll(3, TimeUnit.SECONDS))
        val cues = update.wordCues
        assertEquals(deltas, source.inputDeltas)
        assertEquals(1, source.calls)
        assertEquals(source.lastPcm.size.toLong(), frames.frames)
        assertEquals(11, cues.size)
        assertEquals("Café", text.toByteArray().copyOfRange(cues.first().startByte, cues.first().endByte).decodeToString())
        assertEquals("Bonjour", text.toByteArray().copyOfRange(cues[8].startByte, cues[8].endByte).decodeToString())
        assertTrue(cues[8].startFrame < source.lastPcm.size)
        assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.FORCED_ALIGNMENT })
        assertEquals(11, checkNotNull(frames.captionUpdate(update)).cues.size)
        engine.close()
    }

    private fun wrapper(source: VoicePhraseEngine, open: (() -> Unit) -> PocketCaptionAlignmentEngine?) = PocketCaptionVoicePhraseEngine(
        source,
        open,
        sourceWordTiming = false,
        captionImplementationId = PocketForcedAlignmentModelStore.IMPLEMENTATION_ID,
        captionModelSha256 = PocketForcedAlignmentModelStore.MODEL_SHA256
    )

    private fun streamAndAwait(
        engine: PocketCaptionVoicePhraseEngine,
        text: String,
        speed: Float = 1f,
        emit: (VoicePcmChunk) -> Boolean = { true }
    ): VoiceCaptionUpdate {
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned(text, 0, speed, { updates.add(it) }, emit)
        return checkNotNull(updates.poll(3, TimeUnit.SECONDS))
    }

    private fun aligner(
        checkActive: () -> Unit,
        admission: (Boolean) -> Boolean = { true },
        released: () -> Unit = {},
        native: PocketForcedCaptionNativeApi = object : PocketForcedCaptionNativeApi {
            override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray) = forcedCaptionResult(tokens.size, samples.size)
            override fun cancel() = Unit
            override fun close() = Unit
        }
    ) = PocketForcedCaptionAligner.open(
        PocketForcedAlignmentModelStore.ModelLease(File("unused"), released),
        forcedCaptionTestVocabulary(),
        checkActive,
        admission = admission
    ) { native }
}
