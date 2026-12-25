package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortugueseVoicePhraseEngineTest {
    @Test
    fun actualFrontendAndModelDurationsKeepOriginalUnicodeWordsOnThePcmTimeline() {
        val text = "Olá, São Miguel. Quero comer às 12 horas."
        val native = Session()
        val releases = AtomicInteger()
        val engine = engine(native, releases)
        val frames = VoiceStreamFrames(text)
        val cues = mutableListOf<VoiceWordCue>()
        var total = 0
        engine.stream(text, 0, 1f) {
            frames.accept(it)
            total += it.samples.size
            cues += it.wordCues
            true
        }
        frames.finish()
        assertTrue(native.calls.isNotEmpty())
        assertTrue(cues.isNotEmpty())
        assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.NATIVE_DURATION && it.endFrame <= total })
        assertTrue(cues.any { text.toByteArray().copyOfRange(it.startByte, it.endByte).toString(Charsets.UTF_8) == "12" })
        assertEquals(0, releases.get())
        assertEquals(VoiceSpeechBackend.PORTUGUESE_CPU, engine.executionEvidence?.selectedBackend)
        assertTrue(engine.executionEvidence?.verifiedAudio == true)
        engine.close()
        engine.close()
        assertEquals(1, releases.get())
    }

    @Test
    fun pitchPreservingTempoRemapsTheSameWordCuesAndChangesOutputLength() {
        val text = "Esta voz fala português."
        fun render(speed: Float): Pair<Int, List<VoiceWordCue>> {
            val engine = engine(Session())
            val validator = VoiceStreamFrames(text)
            var frames = 0
            val cues = mutableListOf<VoiceWordCue>()
            engine.stream(text, 0, speed) {
                validator.accept(it)
                frames += it.samples.size
                cues += it.wordCues
                true
            }
            validator.finish()
            engine.close()
            return frames to cues
        }
        val normal = render(1f)
        val fast = render(1.5f)
        assertTrue(fast.first < normal.first)
        assertTrue(fast.first > normal.first / 2)
        assertEquals(normal.second.map { it.startByte to it.endByte }, fast.second.filter { it.finalEnd }.map { it.startByte to it.endByte })
        assertTrue(fast.second.all { it.endFrame <= fast.first })
    }

    @Test
    fun regionalAdaptationChangesPhonesWhileBothVoicesUseTheirActualModelSpeaker() {
        val text = "Quero comer e passear."
        val mainland = Session()
        engine(mainland).use { it.stream(text, 0, 1f) { true } }
        val regional = Session()
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
        val engine = PortugueseVoicePhraseEngine(regional, AutoCloseable {}, "portuguese-f3", profile)
        engine.stream(text, 0, 1f) { true }
        assertEquals(0, regional.calls.first().third)
        assertTrue(regional.calls.first().first.size < mainland.calls.first().first.size)
        engine.selectVoice("portuguese-m1")
        engine.stream(text, 0, 1f) { true }
        assertEquals(1, regional.calls.last().third)
        rejects { engine.selectVoice("rafael") }
        engine.close()
    }

    @Test
    fun enhancedVoicesUseTheirRealSpeakerIndicesAndModelEvidenceThroughWarmupAndSwitching() {
        val native = Session()
        PortugueseVoicePhraseEngine(native, AutoCloseable {}, PortugueseSpeechCatalog.ENHANCED_FEMALE).use { engine ->
            engine.stream("A voz fala português.", 0, 1f) { true }
            assertEquals(0, native.calls.last().third)
            val evidence = engine.executionEvidence
            assertEquals(PortugueseSpeechModelStore.ENHANCED_MODEL_SHA256, evidence?.modelSha256)
            assertTrue(engine.warmFirstInference(0, 1f))
            assertEquals(0, native.calls.last().third)
            assertEquals(evidence, engine.executionEvidence)
            engine.selectVoice(PortugueseSpeechCatalog.ENHANCED_MALE)
            engine.stream("Bom dia.", 0, 1f) { true }
            assertEquals(1, native.calls.last().third)
            rejects { engine.selectVoice("portuguese-m1") }
            engine.stream("Ainda a mesma voz.", 0, 1f) { true }
            assertEquals(1, native.calls.last().third)
        }
        engine(Session()).use { legacy -> rejects { legacy.selectVoice(PortugueseSpeechCatalog.ENHANCED_FEMALE) } }
    }

    @Test
    fun callbackStopIsStickyAndCannotPublishLaterPcmUntilExplicitReset() {
        val native = Session()
        val engine = engine(native)
        var callbacks = 0
        expect<CancellationException> {
            engine.stream("Amanhã vamos passear.", 0, 1f) {
                callbacks++
                false
            }
        }
        assertEquals(1, callbacks)
        assertTrue(native.cancels > 0)
        val calls = native.calls.size
        expect<CancellationException> { engine.stream("Olá.", 0, 1f) { true } }
        assertEquals(calls, native.calls.size)
        assertNull(engine.executionEvidence)
        engine.resetCancellation()
        engine.stream("Olá.", 0, 1f) { true }
        assertNotNull(engine.executionEvidence)
        engine.close()
    }

    @Test
    fun closeCancelsTheNativeOwnerBeforeReleasingItsInstallationLease() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val returnAllowed = CountDownLatch(1)
        val releases = AtomicInteger()
        val native = object : Session() {
            override fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio {
                entered.countDown()
                check(returnAllowed.await(3, TimeUnit.SECONDS))
                throw CancellationException("test native cancellation")
            }
            override fun cancel() {
                super.cancel()
                cancelled.countDown()
            }
        }
        val engine = engine(native, releases)
        val failure = AtomicReference<Throwable?>()
        val worker = thread { runCatching { engine.stream("Olá.", 0, 1f) { error("Stale audio") } }.exceptionOrNull()?.let(failure::set) }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val closer = thread { engine.close() }
        assertTrue(cancelled.await(2, TimeUnit.SECONDS))
        assertEquals(0, releases.get())
        returnAllowed.countDown()
        worker.join(2_000)
        closer.join(2_000)
        assertFalse(worker.isAlive)
        assertFalse(closer.isAlive)
        assertTrue(failure.get() is CancellationException)
        assertEquals(1, releases.get())
    }

    @Test
    fun invalidPcmOrDurationsFailBeforeAnyAudioOrSuccessEvidence() {
        for (damage in listOf<(PortugueseSpeechAudio) -> PortugueseSpeechAudio>(
            { it.copy(samples = it.samples.copyOf().also { samples -> samples[0] = Float.NaN }) },
            { it.copy(durations = it.durations.copyOf().also { values -> values[0] = Long.MAX_VALUE }) },
            { it.copy(samples = FloatArray(it.samples.size)) },
            { it.copy(samples = FloatArray(it.samples.size) { .25f }) },
            { it.copy(durations = it.durations.dropLast(1).toLongArray()) }
        )) {
            val native = object : Session() {
                override fun generate(tokens: LongArray, stress: LongArray, voice: Int) = damage(super.generate(tokens, stress, voice))
            }
            val engine = engine(native)
            var emitted = false
            rejects {
                engine.stream("Olá.", 0, 1f) {
                    emitted = true
                    true
                }
            }
            assertFalse(emitted)
            assertNull(engine.executionEvidence)
            engine.close()
        }
    }

    @Test
    fun malformedCaptionProjectionIsRejectedBeforeInference() {
        val native = Session()
        val good = PortugueseSpeechFrontend.plan("Olá.").single()
        val bad = good.copy(words = listOf(PortugueseSpeechFrontend.Word(1, 3)))
        val engine = PortugueseVoicePhraseEngine(native, AutoCloseable {}, planner = { _, _, _ -> listOf(bad) })
        rejects { engine.stream("Olá.", 0, 1f) { true } }
        assertTrue(native.calls.isEmpty())
        engine.close()
    }

    @Test
    fun failedRetirementRetainsTheModelLeaseAndDisallowsReuse() {
        val releases = AtomicInteger()
        val retained = AtomicReference<Any?>()
        val native = object : Session() {
            override fun close() = error("native retirement uncertain")
        }
        val engine = PortugueseVoicePhraseEngine(native, AutoCloseable { releases.incrementAndGet() }, onCleanupFailure = retained::set)
        expect<IllegalStateException> { engine.close() }
        assertEquals(0, releases.get())
        assertNotNull(retained.get())
        expect<IllegalStateException> { engine.resetCancellation() }
        expect<IllegalStateException> { engine.stream("Olá.", 0, 1f) { true } }
    }

    @Test
    fun silentWarmupDoesNotReplaceTheAcceptedReplyEvidence() {
        val engine = engine(Session())
        engine.stream("Bom dia.", 0, 1f) { true }
        val original = engine.executionEvidence
        assertTrue(engine.warmFirstInference(0, 1f))
        assertEquals(original, engine.executionEvidence)
        engine.close()
    }

    @Test
    fun conditioningSuppressesWhistlesAndSharpEdgesWithoutChangingFrameCount() {
        fun tone(frequency: Int, amplitude: Double) = FloatArray(24_000) { index ->
            (amplitude * sin(2 * PI * frequency * index / 24_000)).toFloat()
        }
        fun rms(samples: FloatArray) = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size)
        val low = tone(220, .3)
        val high = tone(10_000, .3)
        val smooth = PortugueseSpeechPcm.condition(low)
        val suppressed = PortugueseSpeechPcm.condition(high)
        assertEquals(low.size, smooth.size)
        assertEquals(high.size, suppressed.size)
        assertTrue(rms(smooth) > rms(low) * .95)
        assertTrue(rms(suppressed) < rms(high) * .35)
        assertEquals(0f, smooth.first(), 0f)
        assertEquals(0f, smooth.last(), 0f)
        val sharp = FloatArray(4_800) { if (it < 2_400) -1f else 1f }
        val repaired = PortugueseSpeechPcm.condition(sharp)
        assertTrue(repaired.all { it.isFinite() && abs(it) <= PortugueseSpeechPcm.PEAK_LIMIT + .00001f })
        assertTrue(abs(repaired[2_400] - repaired[2_399]) < 1f)
        assertEquals(0f, repaired.first(), 0f)
        assertEquals(0f, repaired.last(), 0f)
    }

    @Test
    fun conditionedSpeechPreservesNativeDurationsAndPublishesTheActualPeak() {
        val text = "Bom dia."
        val native = object : Session() {
            override fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio =
                super.generate(tokens, stress, voice).let { audio ->
                    audio.copy(samples = FloatArray(audio.samples.size) { index -> if (index % 2 == 0) -.95f else .95f })
                }
        }
        engine(native).use { engine ->
            val pcm = mutableListOf<Float>()
            val validator = VoiceStreamFrames(text)
            engine.stream(text, 0, 1f) { chunk ->
                validator.accept(chunk)
                pcm.addAll(chunk.samples.toList())
                true
            }
            validator.finish()
            val measured = requireNotNull(engine.executionEvidence)
            assertEquals(pcm.size.toLong(), measured.outputFrames)
            assertTrue(pcm.all { abs(it) <= PortugueseSpeechPcm.PEAK_LIMIT + .00001f })
            assertEquals(pcm.maxOf { abs(it).toDouble() }, requireNotNull(measured.audioPeak), .00001)
        }
    }

    @Test
    fun enhancedWaveHeadKeepsItsSpectrumWhileEdgesAndPeakStayBounded() {
        val samples = FloatArray(24_000) { index -> (.6 * sin(2 * PI * 10_000 * index / 24_000)).toFloat() }
        val legacy = PortugueseSpeechPcm.condition(samples)
        val enhanced = PortugueseSpeechPcm.condition(samples, suppressVocoderWhistle = false)
        assertEquals(samples.size, enhanced.size)
        for (index in 144 until samples.size - 144) assertEquals(samples[index], enhanced[index], 0f)
        assertTrue(sqrt(legacy.sumOf { (it * it).toDouble() }) < sqrt(enhanced.sumOf { (it * it).toDouble() }) * .35)
        assertEquals(0f, enhanced.first(), 0f)
        assertEquals(0f, enhanced.last(), 0f)
        val loud = PortugueseSpeechPcm.condition(FloatArray(4_800) { if (it % 2 == 0) 1f else -1f }, suppressVocoderWhistle = false)
        assertTrue(loud.all { it.isFinite() && abs(it) <= PortugueseSpeechPcm.PEAK_LIMIT })
    }

    private fun engine(session: Session, releases: AtomicInteger = AtomicInteger()) =
        PortugueseVoicePhraseEngine(session, AutoCloseable { releases.incrementAndGet() })

    private open class Session : PortugueseSpeechSession {
        val calls = mutableListOf<Triple<LongArray, LongArray, Int>>()
        var cancels = 0
        override fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio {
            calls += Triple(tokens.copyOf(), stress.copyOf(), voice)
            val durations = LongArray(tokens.size) { 4 }
            val samples = FloatArray(tokens.size * 4 * PortugueseSpeechDurations.HOP) { index -> (.1 * sin(2 * PI * 220 * index / 24_000)).toFloat() }
            return PortugueseSpeechAudio(samples, durations, inferenceMicros = 100)
        }
        override fun cancel() {
            cancels++
        }
        override fun resetCancellation() = Unit
        override fun close() = Unit
    }

    private inline fun <reified T : Throwable> expect(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("Expected ${T::class.java.name}, got $error", error is T)
    }

    private fun rejects(block: () -> Unit) = expect<IllegalArgumentException>(block)
}
