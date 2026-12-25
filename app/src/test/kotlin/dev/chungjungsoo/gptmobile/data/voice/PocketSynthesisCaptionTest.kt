package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Controlled PCM proves source ownership and playback delivery, not human acoustic word accuracy. */
class PocketSynthesisCaptionTest {
    private class Source(private val produce: (String, Float, (VoicePcmChunk) -> Boolean) -> Unit) : VoicePhraseEngine {
        val texts = mutableListOf<String>()
        val inputDeltas = mutableListOf<String>()
        var incrementalCalls = 0
        var nativeCaptionBuffer = false
        var cancelled = false

        @Volatile private var inputOwner: Thread? = null
        override val supportsStreaming = true
        override val supportsIncrementalInput = true
        override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
            texts += text
            produce(text, speed, emit)
        }
        override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
            incrementalCalls++
            inputOwner = Thread.currentThread()
            try {
                while (true) {
                    val text = nextText() ?: break
                    inputDeltas += text
                    produce(text, speed, emit)
                }
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Native input owner cancelled").also { it.initCause(failure) }
            } finally {
                inputOwner = null
            }
        }
        override fun setCaptionAlignmentEnabled(enabled: Boolean) {
            nativeCaptionBuffer = enabled
        }
        override fun resetCancellation() {
            cancelled = false
        }
        override fun cancel() {
            cancelled = true
            inputOwner?.takeUnless { it === Thread.currentThread() }?.interrupt()
        }
        override fun close() = Unit
    }

    @Test fun missingPackHighlightsTheWholeCurrentPhraseBeforeSynthesisFinishes() {
        val text = "Café est prêt. Bonjour à tous."
        var receivedAudio = 0
        val source = Source { _, _, emit ->
            val before = receivedAudio
            // These deliberately incorrect native estimates must never drive Pocket captions.
            emit(VoicePcmChunk(FloatArray(3_000) { .2f }, wordCues = listOf(VoiceWordCue(0, 1, 90_000, 96_000))))
            assertEquals(before + 3_000, receivedAudio)
            emit(VoicePcmChunk(FloatArray(2_000) { .3f }))
        }
        val engine = PocketCaptionVoicePhraseEngine(source, { null }, sourceWordTiming = false)
        engine.setCaptionAlignmentEnabled(true)
        val stream = VoiceStreamPause(VoiceStreamFrames(text), null)
        val captions = VoicePcmCaptions()
        val finalCues = mutableListOf<VoiceStreamCue>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned(text, 0, 1f, { updates.add(it) }) { chunk ->
            val mapped = stream.accept(chunk)
            assertTrue(mapped.cues.all { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT })
            captions.appendStream(7, text, 0, mapped.cues, mapped.samples.size)
            receivedAudio += mapped.samples.size
            finalCues += mapped.cues.filter { it.finalEnd }
            if (mapped.samples.isNotEmpty()) {
                captions.consumed(receivedAudio.toLong())
                val active = checkNotNull(captions.active())
                assertTrue(active.range.count() > 1)
                assertEquals(mapped.cues.single().range, active.range)
                assertEquals(7, active.segment)
            }
            true
        }
        stream.finish()
        assertEquals(listOf(text), source.texts)
        assertEquals(1, finalCues.size)
        assertEquals(5_000L, finalCues.last().endFrame)
        assertEquals(IntRange.EMPTY, captions.consumed(receivedAudio.toLong(), advancing = false, completedThrough = receivedAudio.toLong())?.range)
        assertFalse(source.nativeCaptionBuffer)
        assertTrue(checkNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isEmpty())
        assertEquals(PocketCaptionStatus.PACK_UNAVAILABLE, engine.captionStatus)
        engine.close()
    }

    @Test fun multilingualPhraseTimingNeverLoadsTheEnglishAlignerAndPreservesEverySample() {
        val text = "Bonjour à tous. Grüß Gott. 你好世界。"
        val original = FloatArray(7_891) { (it % 301 - 150) / 1_000f }
        val source = Source { _, _, emit -> emit(VoicePcmChunk(original)) }
        val engine = PocketCaptionVoicePhraseEngine(source, { error("The English attention pack must not open for multilingual Pocket") }, wordAlignmentSupported = false, sourceWordTiming = false)
        engine.setCaptionAlignmentEnabled(true)
        val output = mutableListOf<Float>()
        val frames = VoiceStreamFrames(text)
        val completed = mutableListOf<VoiceWordCue>()
        engine.stream(text, 0, 1f) {
            frames.accept(it)
            output += it.samples.toList()
            completed += it.wordCues.filter(VoiceWordCue::finalEnd)
            true
        }
        frames.finish()
        assertArrayEquals(source.texts.flatMap { original.toList() }.toFloatArray(), output.toFloatArray(), 0f)
        assertEquals(source.texts.map(String::trim), completed.map { text.toByteArray().copyOfRange(it.startByte, it.endByte).decodeToString() })
        assertEquals(PocketCaptionStatus.PHRASE_TIMING, engine.captionStatus)
        engine.close()
    }

    @Test fun finalCaptionClosesAfterCompletelyTrimmedTailWithoutAdvancingThePausedClock() {
        val text = "Une phrase entière"
        val pcm = FloatArray(10_000) { if (it < 1_000) .2f else 0f }
        val source = Source { _, _, emit ->
            emit(VoicePcmChunk(pcm.copyOfRange(0, 4_000)))
            emit(VoicePcmChunk(pcm.copyOfRange(4_000, 8_000)))
            emit(VoicePcmChunk(pcm.copyOfRange(8_000, 10_000)))
        }
        val engine = PocketCaptionVoicePhraseEngine(source, { null }, wordAlignmentSupported = false, sourceWordTiming = false)
        engine.setCaptionAlignmentEnabled(true)
        val stream = VoiceStreamPause(VoiceStreamFrames(text), VoiceQuietLimiter(VOICE_PCM_SAMPLE_RATE, 0))
        val captions = VoicePcmCaptions()
        var trimmedPackets = 0
        engine.stream(text, 0, 1f) { chunk ->
            val mapped = stream.accept(chunk)
            if (chunk.samples.isNotEmpty() && mapped.samples.isEmpty()) trimmedPackets++
            captions.appendStream(0, text, 0, mapped.cues, mapped.samples.size)
            if (mapped.samples.isNotEmpty()) {
                captions.consumed(stream.retainedFrames)
                assertEquals(text.indices, captions.active()?.range)
            } else if (chunk.wordCues.any { it.finalEnd }) {
                assertNull(captions.consumed(stream.retainedFrames, advancing = false))
                assertEquals(text.indices, captions.active()?.range)
                assertEquals(IntRange.EMPTY, captions.consumed(stream.retainedFrames, advancing = false, completedThrough = stream.retainedFrames)?.range)
            }
            true
        }
        stream.finish()
        assertTrue(trimmedPackets >= 2)
        assertTrue(stream.retainedFrames < pcm.size)
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        engine.close()
    }

    @Test fun phraseBoundariesUseActualPostTempoFramesAtEverySupportedRate() {
        for (speed in listOf(.5f, 1f, 1.5f, 2f)) {
            val text = "Café est prêt. Bonne journée."
            val expected = mutableListOf<Float>()
            val source = Source { _, requestedSpeed, emit ->
                val tempo = VoiceTempoProcessor(requestedSpeed)
                val pcm = FloatArray(9_000) { (.25 * sin(2 * PI * 180 * it / VOICE_PCM_SAMPLE_RATE)).toFloat() }
                val sink: (VoicePcmChunk) -> Unit = {
                    expected += it.samples.toList()
                    emit(it)
                }
                tempo.accept(VoicePcmChunk(pcm), sink)
                tempo.finish(sink)
            }
            val engine = PocketCaptionVoicePhraseEngine(source, { null }, wordAlignmentSupported = false, sourceWordTiming = false)
            engine.setCaptionAlignmentEnabled(true)
            val frames = VoiceStreamFrames(text)
            val actual = mutableListOf<Float>()
            val cues = mutableListOf<VoiceWordCue>()
            engine.stream(text, 0, speed) {
                frames.accept(it)
                actual += it.samples.toList()
                cues += it.wordCues.filter(VoiceWordCue::finalEnd)
                true
            }
            frames.finish()
            assertArrayEquals("speed=$speed", expected.toFloatArray(), actual.toFloatArray(), 0f)
            assertEquals(1, source.texts.size)
            assertEquals(1, cues.size)
            assertEquals(0L, cues.first().startFrame)
            assertEquals(actual.size.toLong(), cues.last().endFrame)
            engine.close()
        }
    }

    @Test fun captionsPreserveTheIncrementalEntryPointAndEverySplitWordDelta() {
        val text = "Café one two three four five six seven. Bonjour à tous."
        val source = Source { _, _, emit -> emit(VoicePcmChunk(FloatArray(4_000) { .15f })) }
        val engine = PocketCaptionVoicePhraseEngine(source, { null }, wordAlignmentSupported = false, sourceWordTiming = false)
        assertTrue(engine.supportsIncrementalInput)
        engine.setCaptionAlignmentEnabled(true)
        assertTrue(engine.supportsIncrementalInput)
        val deltas = listOf("Ca", "fé one two three four five ", "six seven. Bon", "jour à tous.")
        val chunks = ArrayDeque(deltas)
        val projection = VoiceIncrementalTextMap()
        val frames = VoiceStreamFrames.incremental(projection)
        val finished = mutableListOf<VoiceWordCue>()
        engine.streamInput({ chunks.removeFirstOrNull()?.also(projection::append) }, 0, 1f) {
            frames.accept(it)
            finished += it.wordCues.filter(VoiceWordCue::finalEnd)
            true
        }
        frames.finish()
        assertEquals(1, source.incrementalCalls)
        assertEquals(deltas, source.inputDeltas)
        assertTrue(source.texts.isEmpty())
        assertEquals(text, source.inputDeltas.joinToString(""))
        assertEquals(16_000L, frames.frames)
        assertTrue(finished.all { it.endFrame <= frames.frames })
        engine.setCaptionAlignmentEnabled(false)
        assertTrue(engine.supportsIncrementalInput)
        val off = ArrayDeque(listOf("plain", " text"))
        engine.streamInput({ off.removeFirstOrNull() }, 0, 1f) { true }
        assertEquals(2, source.incrementalCalls)
        engine.close()
    }

    @Test fun nativeAlignmentFailureDoesNotInterruptTheCompleteUnsplitUtterance() {
        var closed = false
        val source = Source { _, _, emit -> emit(VoicePcmChunk(FloatArray(2_000) { .2f })) }
        val engine = PocketCaptionVoicePhraseEngine(source, {
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("controlled native failure")
                override fun close() {
                    closed = true
                }
            }
        }, sourceWordTiming = false)
        engine.setCaptionAlignmentEnabled(true)
        val text = "Hello there. Another phrase."
        val frames = VoiceStreamFrames(text)
        val cues = mutableListOf<VoiceWordCue>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        engine.streamCaptioned(text, 0, 1f, { updates.add(it) }) {
            frames.accept(it)
            cues += it.wordCues.filter(VoiceWordCue::finalEnd)
            true
        }
        frames.finish()
        assertTrue(checkNotNull(updates.poll(3, TimeUnit.SECONDS)).wordCues.isEmpty())
        assertTrue(closed)
        assertEquals(PocketCaptionStatus.NATIVE_ERROR, engine.captionStatus)
        assertEquals(listOf(text), source.texts)
        assertEquals(1, cues.size)
        assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT })
        assertEquals(2_000L, frames.frames)
        engine.close()
    }

    @Test fun cancellationStopsPhrasePrefixesAndCannotPublishAnArtificialFinalEnd() {
        val source = Source { _, _, emit ->
            emit(VoicePcmChunk(FloatArray(3_000) { .2f }))
            error("Playback rejected the first packet")
        }
        val engine = PocketCaptionVoicePhraseEngine(source, { null }, sourceWordTiming = false)
        engine.setCaptionAlignmentEnabled(true)
        var callbacks = 0
        assertThrows(CancellationException::class.java) {
            engine.stream("one two", 0, 1f) {
                callbacks++
                assertFalse(it.wordCues.single().finalEnd)
                false
            }
        }
        assertEquals(1, callbacks)
        assertTrue(source.cancelled)
        engine.close()
    }

    @Test fun cancellationInterruptsTheDefensiveIncrementalTextWaitAndReleasesItsOwner() {
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val source = Source { _, _, _ -> error("Cancelled pending text must not synthesize") }
        val engine = PocketCaptionVoicePhraseEngine(source, { null }, sourceWordTiming = false)
        engine.setCaptionAlignmentEnabled(true)
        val worker = Thread {
            try {
                engine.streamInput({
                    waiting.countDown()
                    release.await()
                    null
                }, 0, 1f) { error("Cancelled input must not publish PCM") }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.also(Thread::start)
        try {
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            engine.cancel()
            worker.join(1_000)
            assertFalse(worker.isAlive)
            assertTrue(failure.get() is CancellationException)
            assertTrue(source.cancelled)
        } finally {
            release.countDown()
            worker.join(2_000)
            engine.close()
        }
    }
}
