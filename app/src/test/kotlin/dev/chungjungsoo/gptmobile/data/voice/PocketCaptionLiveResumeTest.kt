package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionLiveResumeTest {
    @Test fun captionsEnabledDuringAnIncrementalReplyUseTheOriginalUtf8AndPcmCoordinates() {
        exerciseResume(initiallyEnabled = false)
    }

    @Test fun lateWorkCannotPublishIntoTheResumedGeneration() {
        exerciseResume(initiallyEnabled = true)
    }

    private fun exerciseResume(initiallyEnabled: Boolean) {
        val firstStarted = CountDownLatch(1)
        val letFirstReturn = CountDownLatch(1)
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        val calls = AtomicInteger()
        val parts = listOf("Ação. ", "Skip. ", "Já.")
        val deltas = ArrayDeque(parts)
        val packetSize = 4_000
        val samples = parts.indices.map { i -> FloatArray(packetSize) { (i + 1) / 10f } }
        val emitted = mutableListOf<FloatArray>()
        lateinit var engine: PocketCaptionVoicePhraseEngine
        val producer = object : VoicePhraseEngine {
            override val supportsIncrementalInput = true
            override fun resetCancellation() = Unit
            override fun close() = Unit
            override fun cancel() = Unit
            override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                var startByte = 0
                for (i in parts.indices) {
                    assertEquals(parts[i], nextText())
                    val endByte = startByte + parts[i].trimEnd().toByteArray().size
                    val start = packetSize.toLong() * i
                    val cue = VoiceWordCue(startByte, endByte, start, start + packetSize)
                    check(emit(VoicePcmChunk(samples[i], wordCues = listOf(cue))))
                    startByte += parts[i].toByteArray().size
                    if (i == 0 && initiallyEnabled) {
                        assertTrue(firstStarted.await(3, TimeUnit.SECONDS))
                        engine.stopCaptionAlignment()
                    } else if (i == 1) {
                        engine.resumeCaptionAlignment()
                        engine.resumeCaptionAlignment()
                    }
                }
                assertEquals(null, nextText())
                letFirstReturn.countDown()
            }
        }
        val aligner = object : PocketCaptionAlignmentEngine {
            override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                calls.incrementAndGet()
                if (text == "Ação.") {
                    firstStarted.countDown()
                    check(letFirstReturn.await(3, TimeUnit.SECONDS))
                }
                val cue = VoiceWordCue(0, text.toByteArray().size, 0, samples.size.toLong(), VoiceWordCueProvenance.ASR_ALIGNMENT)
                return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(cue))
            }
            override fun close() = Unit
        }
        engine = PocketCaptionVoicePhraseEngine(producer, { aligner })
        engine.use {
            try {
                it.setCaptionAlignmentEnabled(initiallyEnabled)
                it.streamInputCaptioned({ deltas.removeFirstOrNull() }, 0, 1f, updates::add) { packet ->
                    packet.onTimelineAccepted?.invoke()
                    emitted.add(packet.samples)
                }
                val startByte = parts.take(2).joinToString("").toByteArray().size
                val expected = VoiceWordCue(startByte, startByte + 4, 8_000, 12_000, VoiceWordCueProvenance.ASR_ALIGNMENT)
                assertEquals(listOf(expected), updates.poll(3, TimeUnit.SECONDS)?.wordCues)
                assertEquals(samples, emitted)
                assertEquals(if (initiallyEnabled) 2 else 1, calls.get())
            } finally {
                letFirstReturn.countDown()
            }
        }
        assertTrue(updates.isEmpty())
    }

    @Test fun prefixRecoveryUsesOnlyRealPostResumeAudioAndKeepsItsAbsoluteFrameOrigin() {
        val searches = mutableListOf<PocketCaptionWindow>()
        val prefixes = mutableListOf<PocketCaptionWindow>()
        fun capture() = PocketCaptionCapture(
            true,
            { _, _, _, _, _, _ -> error("No unbounded source retry") },
            {},
            acousticContextFrames = 6_000,
            submitNeighborhood = { searches.add(it) },
            submitPrefix = { prefixes.add(it) }
        )
        capture().use { previous ->
            previous.appendText("Old. ")
            previous.accept(VoicePcmChunk(FloatArray(2_000) { -.25f }))
            capture().use { current ->
                current.resumeFrom(previous, 4_000)
                current.appendText("Now.")
                val stale = VoiceWordCue(0, 4, 1_000, 3_000)
                val fresh = VoiceWordCue(5, 9, 16_000, 20_000)
                current.accept(VoicePcmChunk(FloatArray(28_000) { .25f }, wordCues = listOf(stale, fresh)))
                current.finish(true)
                assertTrue(prefixes.isEmpty())
                val window = searches.single()
                assertEquals(5, window.targetStartByte)
                assertEquals(9, window.targetEndByte)
                assertEquals(4_000L, window.startFrame)
                assertTrue(window.samples.all { it == .25f })
                current.releasedPrefix()
            }
        }
    }

    @Test fun warmWorkCostIsReusedOnlyWhileRecentAndNeverBypassesTheLiveReserve() {
        val now = AtomicLong()
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    now.addAndGet(50_000_000)
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }
                override fun close() = Unit
            }
        }, { error("Unexpected retirement failure") }, now::get)
        worker.use {
            fun submit(buffered: Long): CountDownLatch {
                val inspected = CountDownLatch(1)
                val done = CountDownLatch(1)
                worker.beginPlayback()
                worker.updatePlayback(VoiceCaptionPlaybackState(buffered, 250, true))
                worker.submit(PocketCaptionWorker.Request("now", "en", FloatArray(4_000), { inspected.countDown() }, { _, _ -> done.countDown() }, {}))
                assertTrue(inspected.await(3, TimeUnit.SECONDS))
                return done
            }
            assertTrue(submit(2_000).await(3, TimeUnit.SECONDS))
            assertTrue(submit(1_100).await(3, TimeUnit.SECONDS))
            val underPressure = submit(300)
            assertFalse(underPressure.await(100, TimeUnit.MILLISECONDS))
            worker.updatePlayback(VoiceCaptionPlaybackState(2_000, 250, true))
            assertTrue(underPressure.await(3, TimeUnit.SECONDS))
            now.addAndGet(31_000_000_000L)
            val stale = submit(1_100)
            assertFalse(stale.await(100, TimeUnit.MILLISECONDS))
            worker.updatePlayback(VoiceCaptionPlaybackState(2_000, 250, true))
            assertTrue(stale.await(3, TimeUnit.SECONDS))
        }
    }
}
