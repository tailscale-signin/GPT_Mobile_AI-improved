package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures test the app adapter; they do not qualify the unimplemented Sopro host session. */
class SoproCandidatePhraseEngineTest {
    private val text = "Olá, São Miguel! Queres vir amanhã?"
    private val tone = FloatArray(9_600) { (.2 * sin(2 * PI * 220 * it / 24_000)).toFloat() }

    private fun engine(
        action: ((FloatArray) -> Unit) -> Unit = { it(tone.copyOf()) },
        releases: AtomicInteger = AtomicInteger(),
        calls: AtomicInteger = AtomicInteger(),
        onClose: () -> Unit = {},
        onCleanupFailure: (Any) -> Unit = {}
    ) = SoproCandidatePhraseEngine(
        object : SoproCandidateSession {
            override fun synthesize(text: String, language: String, checkActive: () -> Unit, emit: (FloatArray) -> Unit) {
                assertEquals(this@SoproCandidatePhraseEngineTest.text, text)
                assertEquals("pt", language)
                checkActive()
                calls.incrementAndGet()
                action(emit)
                checkActive()
            }

            override fun close() = onClose()
        },
        AutoCloseable { releases.incrementAndGet() },
        onCleanupFailure
    )

    @Test
    fun externalCancellationStopsNativeWorkBeforeFirstAudioAndReleasesLease() {
        val releases = AtomicInteger()
        var canceled = false
        var delivered = false
        val session = object : SoproCandidateSession {
            override fun synthesize(text: String, language: String, checkActive: () -> Unit, emit: (FloatArray) -> Unit) {
                canceled = true
                checkActive()
                emit(tone)
            }

            override fun close() = Unit
        }
        SoproCandidatePhraseEngine(session, AutoCloseable { releases.incrementAndGet() }, {}, {
            if (canceled) throw CancellationException("audition stopped")
        }).use { candidate ->
            val failure = runCatching {
                candidate.stream(text, 0, 1f) {
                    delivered = true
                    true
                }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
        }
        assertFalse(delivered)
        assertEquals(1, releases.get())
    }

    @Test
    fun originalTextAndActualPcmAreDeliveredWithOnlyPhraseTiming() {
        fun render(speed: Float): Pair<Long, List<VoiceWordCue>> {
            val validator = VoiceStreamFrames(text)
            val cues = mutableListOf<VoiceWordCue>()
            engine().use { candidate ->
                candidate.stream(text, 0, speed) {
                    validator.accept(it)
                    cues += it.wordCues
                    true
                }
                validator.finish()
                assertNull(candidate.executionEvidence)
            }
            assertTrue(cues.all { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT && it.startByte == 0 && it.endByte == text.toByteArray().size })
            assertTrue(cues.last().finalEnd)
            return validator.frames to cues
        }
        val normal = render(1f)
        val fast = render(1.5f)
        assertEquals(tone.size.toLong(), normal.first)
        assertTrue(fast.first < normal.first)
        assertTrue(fast.second.last().endFrame <= fast.first)
    }

    @Test
    fun nearRailFloatReservesOnePcm16CodeWithoutHidingNearClipping() {
        val raw = tone.copyOf().also {
            it[0] = -.999999f
            it[1] = .999998f
            it[2] = .25f
        }
        val output = mutableListOf<Float>()
        engine(action = { it(raw) }).use { candidate ->
            candidate.stream(text, 0, 1f) {
                output += it.samples.toList()
                true
            }
        }
        val gain = (32_767f / 32_768f) / .999999f
        assertEquals(raw.size, output.size)
        assertEquals(raw[2] * gain, output[2], 0f)
        val (_, metrics) = SoproAuditionWav.encodeMeasured(output.toFloatArray()) {}
        assertEquals(32_767f / 32_768f, metrics.peak, 0f)
        assertEquals(2, metrics.nearClippedFrames)
        assertEquals(-.999999f, raw[0], 0f)
    }

    @Test
    fun corruptOrIncompletePhraseNeverReachesPlayback() {
        val cases = listOf<(FloatArray) -> FloatArray>(
            { FloatArray(it.size) },
            { FloatArray(it.size) { .2f } },
            { it.copyOf().also { samples -> samples[0] = Float.NaN } },
            { it.copyOf().also { samples -> samples[0] = 1f } },
            { FloatArray(VoiceStreamFrames.MAX_STREAM_FRAMES.toInt() + 1) }
        )
        cases.forEach { corrupt ->
            engine(action = { it(corrupt(tone)) }).use { candidate ->
                var callbacks = 0
                val error = runCatching {
                    candidate.stream(text, 0, 1f) {
                        callbacks++
                        true
                    }
                }.exceptionOrNull()
                assertTrue(error is IllegalArgumentException)
                assertEquals(0, callbacks)
            }
        }
        engine(
            action = { emit ->
                emit(tone)
                error("native failure")
            }
        ).use { candidate ->
            var callbacks = 0
            val error = runCatching {
                candidate.stream(text, 0, 1f) {
                    callbacks++
                    true
                }
            }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals(0, callbacks)
        }
    }

    @Test
    fun callbackStopRemainsCancelledUntilReset() {
        val calls = AtomicInteger()
        engine(calls = calls).use { candidate ->
            var callbacks = 0
            assertTrue(
                runCatching {
                    candidate.stream(text, 0, 1f) {
                        callbacks++
                        false
                    }
                }.exceptionOrNull() is CancellationException
            )
            assertEquals(1, callbacks)
            assertTrue(runCatching { candidate.stream(text, 0, 1f) { true } }.exceptionOrNull() is CancellationException)
            assertEquals(1, calls.get())
            candidate.resetCancellation()
            candidate.stream(text, 0, 1f) { true }
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun closeWaitsForNativeOwnerAndRetainsLeaseOnCleanupFailure() {
        val entered = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val releases = AtomicInteger()
        val candidate = engine(action = { emit ->
            entered.countDown()
            check(leave.await(5, TimeUnit.SECONDS))
            emit(tone)
        }, releases = releases)
        val worker = thread { runCatching { candidate.stream(text, 0, 1f) { true } } }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        val closer = thread { candidate.close() }
        try {
            assertEquals(0, releases.get())
        } finally {
            leave.countDown()
            worker.join(3_000)
            closer.join(3_000)
        }
        assertFalse(worker.isAlive)
        assertFalse(closer.isAlive)
        assertEquals(1, releases.get())
        val failedReleases = AtomicInteger()
        val retained = AtomicInteger()
        val failed = engine(releases = failedReleases, onClose = { error("uncertain native cleanup") }, onCleanupFailure = { retained.incrementAndGet() })
        assertTrue(runCatching { failed.close() }.exceptionOrNull() is IllegalStateException)
        assertEquals(0, failedReleases.get())
        assertEquals(1, retained.get())
        assertTrue(runCatching { failed.resetCancellation() }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun speakerContractRejectsWrongShapeNonFiniteAndEmptyIdentity() {
        val valid = listOf(FloatArray(192) { .1f }, FloatArray(128), FloatArray(8), FloatArray(512))
        val result = SoproSpeakerFeatures.fromOutputs(valid)
        valid[0][0] = .9f
        assertEquals(.1f, result.identity[0], 0f)
        for (invalid in listOf(valid.dropLast(1), valid.reversed(), listOf(FloatArray(192), valid[1], valid[2], valid[3]), valid.map { FloatArray(it.size) { Float.NaN } })) {
            assertTrue(runCatching { SoproSpeakerFeatures.fromOutputs(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
