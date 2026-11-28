package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.PocketForcedAlignment
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    private class Source : VoicePhraseEngine {
        private var voice = "estelle"
        var calls = 0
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
            tempo.accept(VoicePcmChunk(FloatArray(24_000) { (.2 * sin(2 * PI * 180 * it / VOICE_PCM_SAMPLE_RATE)).toFloat() }), sink)
            tempo.finish(sink)
            lastPcm = observed.toFloatArray()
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
                override fun align(text: String, samples: FloatArray, languageTag: String?, checkActive: () -> Unit): PocketCaptionAlignment {
                    languages += languageTag
                    return loaded.align(text, samples, languageTag, checkActive)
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
            engine.stream(text, 0, 1f) { true }
            val evidence = checkNotNull(engine.captionAlignmentEvidence)
            assertEquals(language, evidence.languageTag)
            assertEquals("ALIGNED", evidence.status)
            assertEquals(1, evidence.alignedWords)
            assertEquals(0, evidence.fallbackSegments)
            assertTrue(attempts.add(evidence.attemptId))
        }
        assertEquals(listOf("en-US", "fr-FR", "pt-BR", "nl-NL", "fr-FR"), languages)
        assertEquals(1, opens)
        assertThrows(IllegalArgumentException::class.java) { engine.prepareDelegate { it.selectVoice("unavailable") } }
        engine.stream("prêt", 0, 1f) { true }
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
        engine.stream("bonjour", 0, 1f) { true }
        assertEquals("PACK_UNAVAILABLE", engine.captionAlignmentEvidence?.status)
        assertEquals(1, engine.captionAlignmentEvidence?.fallbackSegments)
        installed = true
        engine.stream("bonjour", 0, 1f) { true }
        assertEquals("ALIGNED", engine.captionAlignmentEvidence?.status)
        assertEquals(0, engine.captionAlignmentEvidence?.fallbackSegments)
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
        engine.stream("bonjour", 0, 1f) { true }
        assertEquals("MEMORY_NOT_ADMITTED", engine.captionAlignmentEvidence?.status)
        assertEquals(1, released)
        available = true
        engine.stream("bonjour", 0, 1f) { true }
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
            val cues = mutableListOf<VoiceStreamCue>()
            val output = mutableListOf<Float>()
            engine.stream(projection.text, 0, speed) { chunk ->
                val mapped = frames.accept(chunk)
                cues += mapped
                captions.appendStream(0, input, 0, mapped, chunk.samples.size)
                output += chunk.samples.toList()
                true
            }
            frames.finish()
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
        engine.stream("mauvais texte", 0, 1f) {
            output += it.samples.toList()
            cues += it.wordCues
            true
        }
        assertArrayEquals(source.lastPcm, output.toFloatArray(), 0f)
        assertEquals(1, cues.size)
        assertEquals(VoiceWordCueProvenance.SYNTHESIS_SEGMENT, cues.single().provenance)
        assertEquals("ACOUSTIC_REJECTION", engine.captionAlignmentEvidence?.status)
        assertEquals(0, engine.captionAlignmentEvidence?.alignedWords)
        assertEquals(1, engine.captionAlignmentEvidence?.fallbackSegments)
        engine.close()
    }

    @Test fun cancelReachesOnlyTheActiveNativeOwnerAndCloseWaitsForItsReturn() {
        val entered = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        var cancels = 0
        var released = false
        var emitted = 0
        val native = object : PocketForcedCaptionNativeApi {
            override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray): PocketForcedAlignment.Result {
                entered.countDown()
                check(leave.await(3, TimeUnit.SECONDS))
                return forcedCaptionResult(tokens.size, samples.size)
            }
            override fun cancel() {
                cancels++
            }
            override fun close() {
                closed.countDown()
            }
        }
        val engine = wrapper(Source()) { checkActive -> aligner(checkActive, released = { released = true }, native = native) }
        engine.setCaptionAlignmentEnabled(true)
        val owner = Thread {
            try {
                engine.stream("bonjour", 0, 1f) {
                    emitted++
                    true
                }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.also(Thread::start)
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        engine.cancel()
        assertEquals(1, cancels)
        assertFalse(released)
        val closer = Thread { engine.close() }.also(Thread::start)
        assertFalse(closed.await(50, TimeUnit.MILLISECONDS))
        leave.countDown()
        owner.join(3_000)
        closer.join(3_000)
        assertFalse(owner.isAlive)
        assertFalse(closer.isAlive)
        assertTrue(failure.get() is CancellationException)
        assertEquals(0, emitted)
        assertTrue(released)
    }

    @Test fun incrementalEntryRaceStillPreservesGlobalForcedSourceAndAudioOffsets() {
        val source = Source()
        val engine = wrapper(source) { aligner(it) }
        assertTrue(engine.supportsIncrementalInput)
        engine.setCaptionAlignmentEnabled(true)
        assertFalse(engine.supportsIncrementalInput)
        val text = "Café one two three four five six seven. Bonjour à tous."
        val input = ArrayDeque(listOf("Ca", "fé one two three four five ", "six seven. Bon", "jour à tous."))
        val projection = VoiceIncrementalTextMap()
        val frames = VoiceStreamFrames.incremental(projection)
        val cues = mutableListOf<VoiceWordCue>()
        engine.streamInput({ input.removeFirstOrNull()?.also(projection::append) }, 0, 1f) { chunk ->
            frames.accept(chunk)
            cues += chunk.wordCues
            true
        }
        frames.finish()
        assertEquals(11, cues.size)
        assertEquals("Café", text.toByteArray().copyOfRange(cues.first().startByte, cues.first().endByte).decodeToString())
        assertEquals("Bonjour", text.toByteArray().copyOfRange(cues[8].startByte, cues[8].endByte).decodeToString())
        assertEquals(24_240L, cues[8].startFrame)
        assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.FORCED_ALIGNMENT })
        engine.close()
    }

    private fun wrapper(source: VoicePhraseEngine, open: (() -> Unit) -> PocketCaptionAlignmentEngine?) = PocketCaptionVoicePhraseEngine(
        source,
        open,
        captionImplementationId = PocketForcedAlignmentModelStore.IMPLEMENTATION_ID,
        captionModelSha256 = PocketForcedAlignmentModelStore.MODEL_SHA256
    )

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
