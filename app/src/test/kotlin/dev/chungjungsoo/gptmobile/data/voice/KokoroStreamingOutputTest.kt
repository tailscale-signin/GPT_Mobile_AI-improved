package dev.chungjungsoo.gptmobile.data.voice

import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import com.google.mediapipe.tasks.audio.texttospeech.WordTimestamp
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowSystemClock

/** Actual output workers with deterministic AudioTrack presentation; no device speed claims. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [KokoroPlaybackObservationTest.ImmediatePcmTrack::class])
@LooperMode(LooperMode.Mode.PAUSED)
class KokoroStreamingOutputTest {
    @Test
    @Config(shadows = [BackpressurePcmTrack::class])
    fun captionAnalysisStartsAfterTimelineMappingBeforePlaybackQueueWaits() {
        for (incremental in listOf(false, true)) {
            val mapped = CountDownLatch(1)
            val returned = AtomicBoolean()
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val supportsIncrementalInput = incremental
                private fun produce(update: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    // Each packet stays within the six-second stream limit. Together
                    // they exceed queue capacity; cues retain cumulative stream frames.
                    if (!emit(VoicePcmChunk(FloatArray(24_000) { .1f }))) return
                    emit(
                        VoicePcmChunk(
                            FloatArray(144_000) { .1f },
                            wordCues = listOf(VoiceWordCue(0, 5, 0, 24_000), VoiceWordCue(6, 11, 24_000, 48_000)),
                            onTimelineAccepted = {
                                update(
                                    VoiceCaptionUpdate(
                                        0,
                                        11,
                                        0,
                                        168_000,
                                        listOf(
                                            VoiceWordCue(0, 5, 400, 22_000, VoiceWordCueProvenance.FORCED_ALIGNMENT),
                                            VoiceWordCue(6, 11, 25_000, 46_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)
                                        )
                                    )
                                )
                            }
                        )
                    )
                    returned.set(true)
                }
                override fun streamCaptioned(text: String, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) = produce(onCaptionUpdate, emit)
                override fun streamInputCaptioned(nextText: () -> String?, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    assertEquals("hello voice.", nextText())
                    assertEquals(null, nextText())
                    produce(onCaptionUpdate, emit)
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val observer = object : VoicePlaybackMeasurementObserver {
                override fun captionTimingObserved(segment: Int, range: IntRange, provenance: VoiceWordCueProvenance, revision: Int) {
                    if (provenance == VoiceWordCueProvenance.FORCED_ALIGNMENT) mapped.countDown()
                }
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
                BackpressurePcmTrack.allowWrites.set(false)
                BackpressurePcmTrack.blockedWrites.set(0)
                try {
                    output.bindTimedSpokenRange { _, _, _, _ -> }
                    output.speakWithFailure("hello voice.", KokoroVoice.HEART, {}, { failure, _ -> failures += failure })
                    assertTrue("Acoustic metadata needs an accepted source/frame map", mapped.await(3, TimeUnit.SECONDS))
                    assertTrue(awaitMainCondition { BackpressurePcmTrack.blockedWrites.get() >= 3 })
                    assertFalse("The PCM callback must still be waiting for queue space", returned.get())
                    assertTrue(failures.isEmpty())
                    output.stop()
                } finally {
                    BackpressurePcmTrack.allowWrites.set(true)
                }
            }
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun installedAcousticTimingRecoversPocketWordsAfterPhraseTiming() {
        for (backend in listOf(VoiceSpeechBackend.POCKET_CPU, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU)) {
            val callback = AtomicReference<((VoiceCaptionUpdate) -> Unit)?>()
            val timings = CopyOnWriteArrayList<Pair<IntRange, VoiceCaptionTiming>>()
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override fun streamCaptioned(text: String, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    callback.set(onCaptionUpdate)
                    check(
                        emit(
                            VoicePcmChunk(
                                FloatArray(96_000) { .1f },
                                wordCues = listOf(VoiceWordCue(0, 5, 0, 1_200), VoiceWordCue(6, 11, 1_200, 2_400), VoiceWordCue(12, 19, 2_400, 96_000))
                            )
                        )
                    )
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, backend = backend, hasAcousticWordTiming = true) { output ->
                // Words are highlighted only while the audio route reports a usable timestamp.
                PausePcmTrack.routeClockStart.set(System.nanoTime())
                output.bindTimedSpokenRange { _, _, range, timing -> timings += range to timing }
                output.speakWithFailure("hello voice answer.", KokoroVoice.HEART, {}, { failure, _ -> failures += failure })
                // Estimated word positions stay on the whole phrase until measured timing arrives.
                assertTrue(awaitMainCondition { timings.isNotEmpty() })
                assertTrue(timings.none { it.second.cueProvenance == VoiceWordCueProvenance.FORCED_ALIGNMENT })
                val observed = VoiceCaptionAlignmentEvidence(93, "shared-pocket-ctc", "b".repeat(64), "en", "ALIGNED", 3, 0, 15)
                requireNotNull(callback.get()).invoke(
                    VoiceCaptionUpdate(
                        0,
                        19,
                        0,
                        96_000,
                        listOf(
                            VoiceWordCue(0, 5, 1_200, 84_000, VoiceWordCueProvenance.FORCED_ALIGNMENT),
                            VoiceWordCue(6, 11, 84_000, 90_000, VoiceWordCueProvenance.FORCED_ALIGNMENT),
                            VoiceWordCue(12, 19, 90_000, 96_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)
                        ),
                        observed
                    )
                )
                val recovered = awaitMainCondition {
                    // Timestamp reads are paced by the system clock, which the host does not advance itself.
                    ShadowSystemClock.advanceBy(20, TimeUnit.MILLISECONDS)
                    timings.any { it.first == 0..4 && it.second.cueProvenance == VoiceWordCueProvenance.FORCED_ALIGNMENT }
                }
                assertTrue("$backend must recover the word audible now after phrase timing", recovered)
                val corrected = timings.last { it.second.cueProvenance == VoiceWordCueProvenance.FORCED_ALIGNMENT }
                assertEquals(1_200L, corrected.second.wordStartFrame)
                assertEquals(84_000L, corrected.second.wordEndFrame)
                assertTrue(corrected.second.presentedFrame in 1_200L until 84_000L)
                assertTrue(failures.isEmpty())
            }
        }
    }

    @Test fun stoppingPlaybackKeepsBackgroundWorkDeferredUntilSynthesisRetires() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            override fun resetCancellation() = Unit
            override fun cancel() {
                cancelled.set(true)
            }
            override fun close() = Unit
        }
        assertFalse(VoicePlaybackWork.hasActiveWork())
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine) { output ->
            try {
                output.speakWithFailure("hello voice.", KokoroVoice.HEART, {}, { _, _ -> })
                assertTrue("Accepted playback must defer background indexing", VoicePlaybackWork.hasActiveWork())
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                output.stop()
                assertTrue(cancelled.get())
                assertTrue("Requesting cancellation does not retire the synthesis worker", VoicePlaybackWork.hasActiveWork())
            } finally {
                release.countDown()
            }
            assertTrue(awaitMainCondition { !VoicePlaybackWork.hasActiveWork() })
        }
        assertFalse(VoicePlaybackWork.hasActiveWork())
    }

    @Test fun normalAudioRouteHasBoundedFocusRecoveryWithoutRetryingCommunicationRoute() {
        assertEquals(1_500L, voiceReplyFocusRetryDelay(3, android.media.AudioManager.MODE_NORMAL))
        assertEquals(2_500L, voiceReplyFocusRetryDelay(4, android.media.AudioManager.MODE_NORMAL))
        assertEquals(null, voiceReplyFocusRetryDelay(5, android.media.AudioManager.MODE_NORMAL))
        assertEquals(null, voiceReplyFocusRetryDelay(3, android.media.AudioManager.MODE_IN_COMMUNICATION))
        assertEquals(null, voiceReplyFocusRetryDelay(4, android.media.AudioManager.MODE_IN_COMMUNICATION))
        assertEquals(null, voiceReplyFocusRetryDelay(3, null))
        assertEquals(null, voiceReplyFocusRetryDelay(4, null))
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun speechVolumeChangesQueuedPcmWithoutChangingTheSynthesisOrCaptionTimeline() {
        val source = FloatArray(9_600) { .1f }
        val completed = CountDownLatch(1)
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val timings = CopyOnWriteArrayList<VoiceCaptionTiming>()
        val calls = AtomicInteger()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                calls.incrementAndGet()
                assertEquals(1f, speed, 0f)
                check(emit(VoicePcmChunk(source, wordCues = listOf(VoiceWordCue(0, 5, 0, 4_800), VoiceWordCue(6, 11, 4_800, 9_600)))))
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine) { output ->
            PausePcmTrack.writeLimit.set(2_400)
            PausePcmTrack.presentedLimit.set(2_400)
            output.bindTimedSpokenRange { _, _, _, timing -> timings += timing }
            output.speakWithFailure("hello voice.", KokoroVoice.HEART, { completed.countDown() }, { failure, _ -> failures += failure })
            assertTrue(awaitMainCondition { PausePcmTrack.writes.sumOf { it.size } == 2_400 })
            output.configureSpeechVolume(2f)
            assertEquals(1, calls.get())
            assertEquals(1L, completed.count)
            // Observe the second word before the simulated playback head reaches the end.
            // Caption callbacks may coalesce when the head jumps across an entire utterance.
            PausePcmTrack.presentedLimit.set(7_200)
            PausePcmTrack.writeLimit.set(Int.MAX_VALUE)
            assertTrue(awaitMainCondition { timings.any { it.wordStartFrame == 4_800L && it.wordEndFrame == 9_600L } })
            PausePcmTrack.presentedLimit.set(Int.MAX_VALUE)
            PausePcmTrack.routeClockStart.set(0)
            awaitMain(completed, advancePlaybackClock = true)
            assertEquals(0L, completed.count)
            assertTrue(failures.isEmpty())
            val written = PausePcmTrack.writes.flatMap { it.toList() }
            assertEquals(source.size, written.size)
            assertTrue(written.take(2_400).all { it == .1f })
            assertTrue(written.takeLast(2_400).all { it > .18f && it < .19f })
            assertTrue(source.all { it == .1f })
            assertTrue(timings.any { it.wordStartFrame == 4_800L && it.wordEndFrame == 9_600L })
            assertEquals(1, calls.get())
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun acousticCaptionCallbacksRefineLivePlaybackAndCannotReviveStoppedReplies() {
        for (incremental in listOf(false, true)) {
            val callback = AtomicReference<((VoiceCaptionUpdate) -> Unit)?>()
            val timings = CopyOnWriteArrayList<Pair<IntRange, VoiceCaptionTiming>>()
            val evidence = CopyOnWriteArrayList<VoiceCaptionAlignmentEvidence>()
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val supportsIncrementalInput = incremental
                private fun produce(onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    callback.set(onCaptionUpdate)
                    check(emit(VoicePcmChunk(FloatArray(4_800) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, 2_400), VoiceWordCue(6, 11, 2_400, 4_800)))))
                }
                override fun streamCaptioned(text: String, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    assertEquals("hello voice.", text)
                    produce(onCaptionUpdate, emit)
                }
                override fun streamInputCaptioned(nextText: () -> String?, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    assertEquals("hello voice.", nextText())
                    assertEquals(null, nextText())
                    produce(onCaptionUpdate, emit)
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val observer = object : VoicePlaybackMeasurementObserver {
                override fun captionAlignmentObserved(update: VoiceCaptionAlignmentEvidence) {
                    evidence += update
                }
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
                PausePcmTrack.presentedLimit.set(1_200)
                output.bindTimedSpokenRange { _, _, range, timing -> timings += range to timing }
                output.speakWithFailure("hello voice.", KokoroVoice.HEART, {}, { failure, _ -> failures += failure })
                assertTrue("PCM must reach the audio worker without acoustic results", awaitMainCondition { PausePcmTrack.writes.sumOf { it.size } == 4_800 && timings.any { it.first == 0..4 } })
                assertTrue(failures.isEmpty())
                val observed = VoiceCaptionAlignmentEvidence(91, "fixture-acoustic", "a".repeat(64), "en-US", "ALIGNED", 2, 0, 15)
                val update = VoiceCaptionUpdate(0, 11, 0, 4_800, listOf(VoiceWordCue(0, 5, 400, 2_800, VoiceWordCueProvenance.FORCED_ALIGNMENT), VoiceWordCue(6, 11, 3_200, 4_800, VoiceWordCueProvenance.FORCED_ALIGNMENT)), observed)
                requireNotNull(callback.get()).invoke(update)
                assertTrue(awaitMainCondition { timings.any { it.second.cueProvenance == VoiceWordCueProvenance.FORCED_ALIGNMENT } })
                val corrected = timings.last { it.second.cueProvenance == VoiceWordCueProvenance.FORCED_ALIGNMENT }
                assertEquals(0..4, corrected.first)
                assertEquals("A word already heard retains its onset", 0L, corrected.second.wordStartFrame)
                assertEquals(2_800L, corrected.second.wordEndFrame)
                assertEquals(1_200L, corrected.second.presentedFrame)
                assertTrue("A stationary playhead must not publish the next word", timings.none { it.first == 6..10 })
                assertEquals(listOf(observed), evidence)
                assertEquals(4_800, PausePcmTrack.writes.sumOf { it.size })
                output.stop("user_stop")
                shadowOf(Looper.getMainLooper()).idle()
                val stoppedCaptions = timings.size
                requireNotNull(callback.get()).invoke(update.copy(alignmentEvidence = observed.copy(attemptId = 92)))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(stoppedCaptions, timings.size)
                assertEquals("Retired replies cannot publish later alignment evidence", listOf(observed), evidence)
                assertEquals(4_800, PausePcmTrack.writes.sumOf { it.size })
                assertTrue(failures.isEmpty())
            }
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun slowAcousticObserversCannotHoldTheNextPcmPacket() {
        for (incremental in listOf(false, true)) {
            val callback = AtomicReference<((VoiceCaptionUpdate) -> Unit)?>()
            val releaseTail = CountDownLatch(1)
            val observerEntered = CountDownLatch(1)
            val releaseObserver = CountDownLatch(1)
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val supportsIncrementalInput = incremental
                private fun produce(update: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    callback.set(update)
                    check(emit(VoicePcmChunk(FloatArray(2_400) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, 2_400)))))
                    check(releaseTail.await(10, TimeUnit.SECONDS))
                    check(emit(VoicePcmChunk(FloatArray(2_400) { .2f }, wordCues = listOf(VoiceWordCue(6, 11, 2_400, 4_800)))))
                }
                override fun streamCaptioned(text: String, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) = produce(onCaptionUpdate, emit)
                override fun streamInputCaptioned(nextText: () -> String?, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) {
                    assertEquals("hello voice.", nextText())
                    assertEquals(null, nextText())
                    produce(onCaptionUpdate, emit)
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val observer = object : VoicePlaybackMeasurementObserver {
                override fun captionAlignmentObserved(evidence: VoiceCaptionAlignmentEvidence) {
                    observerEntered.countDown()
                    check(releaseObserver.await(10, TimeUnit.SECONDS))
                }
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
                output.bindSpokenRange { _, _, _ -> }
                output.speakWithFailure("hello voice.", KokoroVoice.HEART, {}, { failure, _ -> failures += failure })
                assertTrue(awaitMainCondition { PausePcmTrack.writes.sumOf { it.size } == 2_400 })
                val update = VoiceCaptionUpdate(
                    0,
                    5,
                    0,
                    2_400,
                    listOf(VoiceWordCue(0, 5, 0, 2_400, VoiceWordCueProvenance.FORCED_ALIGNMENT)),
                    VoiceCaptionAlignmentEvidence(1, "controlled-slow-observer", "a".repeat(64), "en-US", "ALIGNED", 1, 0, 10)
                )
                val acousticWorker = Thread { requireNotNull(callback.get()).invoke(update) }.also(Thread::start)
                try {
                    assertTrue(observerEntered.await(3, TimeUnit.SECONDS))
                    releaseTail.countDown()
                    assertTrue("Optional observer work must not own the PCM stream monitor", awaitMainCondition { PausePcmTrack.writes.sumOf { it.size } == 4_800 })
                    assertEquals(1L, releaseObserver.count)
                    assertTrue(failures.isEmpty())
                    assertTrue(PausePcmTrack.writes.flatMap { it.toList() }.takeLast(2_400).all { it == .2f })
                } finally {
                    releaseTail.countDown()
                    releaseObserver.countDown()
                    acousticWorker.join(3_000)
                }
            }
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun captionBudgetTreatsTextArrivalGapsAsPendingSpeechAndLiveOffLeavesAudioRunning() {
        for (incremental in listOf(false, true)) {
            val states = CopyOnWriteArrayList<VoiceCaptionPlaybackState>()
            val stoppedCaptions = AtomicInteger()
            val cancelledSpeech = AtomicInteger()
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val supportsIncrementalInput = incremental
                override fun updateCaptionPlaybackState(state: VoiceCaptionPlaybackState) {
                    states += state
                }
                override fun stopCaptionAlignment() {
                    stoppedCaptions.incrementAndGet()
                }
                override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    check(emit(VoicePcmChunk(FloatArray(2_400) { .1f }, wordCues = listOf(VoiceWordCue(0, text.trim().length, 0, 2_400)))))
                }
                override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    var bytes = 0
                    var frames = 0L
                    while (true) {
                        val text = nextText() ?: break
                        val first = text.indexOfFirst { !it.isWhitespace() }
                        check(emit(VoicePcmChunk(FloatArray(2_400) { .1f }, wordCues = listOf(VoiceWordCue(bytes + first, bytes + text.length, frames, frames + 2_400)))))
                        bytes += text.toByteArray(Charsets.UTF_8).size
                        frames += 2_400
                    }
                }
                override fun resetCancellation() = Unit
                override fun cancel() {
                    cancelledSpeech.incrementAndGet()
                }
                override fun close() = Unit
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine) { output ->
                output.bindSpokenRange { _, _, _ -> }
                val finished = CountDownLatch(1)
                val reply = requireNotNull(output.openReplyWithFailure(KokoroVoice.HEART, { finished.countDown() }, { failure, _ -> failures += failure }))
                reply.enqueue("hello.")
                assertTrue(awaitMainCondition { PausePcmTrack.writes.sumOf { it.size } == 2_400 })
                val observed = states.size
                assertTrue(awaitMainCondition { states.size >= observed + 5 })
                assertTrue("Waiting for another text segment must retain the cold alignment reserve", states.all { it.replyPending })
                val cancelledBefore = cancelledSpeech.get()
                val stopsBefore = stoppedCaptions.get()
                output.configureCaptionAlignment(false)
                assertEquals(stopsBefore + 1, stoppedCaptions.get())
                assertEquals(cancelledBefore, cancelledSpeech.get())
                reply.enqueue("word.")
                reply.finish()
                awaitMain(finished, advancePlaybackClock = true)
                assertEquals(0L, finished.count)
                assertTrue(failures.isEmpty())
                assertTrue("Only end of synthesis removes the cold alignment reserve requirement", states.any { !it.replyPending })
                assertEquals(4_800, PausePcmTrack.writes.sumOf { it.size })
            }
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun cpuCaptionEvidenceSurvivesFinalMetadataAndFailureWithoutHardwareEvidence() {
        for (failsBeforePcm in listOf(false, true)) {
            val observed = CopyOnWriteArrayList<VoiceCaptionAlignmentEvidence>()
            val terminal = CountDownLatch(1)
            val failed = AtomicBoolean()
            val current = AtomicReference<VoiceCaptionAlignmentEvidence?>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val executionEvidence: VoiceSpeechExecutionEvidence? = null
                override val captionAlignmentEvidence get() = current.get()
                override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    try {
                        current.set(VoiceCaptionAlignmentEvidence(1, "known-text-v1", "a".repeat(64), "fr-FR", "BUFFERING", 0, 0, 0))
                        if (failsBeforePcm) throw java.io.IOException("fixture failure before audio")
                        current.set(requireNotNull(current.get()).copy(status = "ALIGNED", alignedWords = 1, elapsedMs = 25))
                        check(emit(VoicePcmChunk(FloatArray(2_400) { .1f })))
                    } finally {
                        current.set(requireNotNull(current.get()).copy(status = if (failsBeforePcm) "NATIVE_ERROR" else "ALIGNED", elapsedMs = 30))
                    }
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val observer = object : VoicePlaybackMeasurementObserver {
                override fun captionAlignmentObserved(evidence: VoiceCaptionAlignmentEvidence) {
                    observed += evidence
                }
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
                output.speakWithFailure("hello.", KokoroVoice.HEART, { terminal.countDown() }, { _, _ ->
                    failed.set(true)
                    terminal.countDown()
                })
                awaitMain(terminal)
                assertEquals(0L, terminal.count)
                assertEquals(failsBeforePcm, failed.get())
                assertEquals(30L, observed.last().elapsedMs)
                assertEquals("fr-FR", observed.last().languageTag)
                assertEquals(if (failsBeforePcm) "NATIVE_ERROR" else "ALIGNED", observed.last().status)
                assertEquals(if (failsBeforePcm) 0 else 1, observed.last().alignedWords)
                if (!failsBeforePcm) assertTrue(observed.any { it.elapsedMs == 25L })
            }
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun captionAlignmentPreferenceIsCapturedPerPlaybackWithBoundObserversAndAWarmEngine() {
        val configurations = CopyOnWriteArrayList<Boolean>()
        val timings = CopyOnWriteArrayList<IntRange>()
        val caption = CountDownLatch(1)
        val releaseTail = CountDownLatch(1)
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val calls = AtomicInteger()
        val creations = AtomicInteger()
        val cancellations = AtomicInteger()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun setCaptionAlignmentEnabled(enabled: Boolean) {
                configurations += enabled
            }
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                val first = calls.incrementAndGet() == 1
                check(emit(VoicePcmChunk(FloatArray(2_400) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, 4_800)))))
                if (first) check(releaseTail.await(10, TimeUnit.SECONDS))
                check(emit(VoicePcmChunk(FloatArray(2_400) { .1f })))
            }
            override fun resetCancellation() = Unit
            override fun cancel() {
                cancellations.incrementAndGet()
            }
            override fun close() = Unit
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, beforeCreate = { creations.incrementAndGet() }) { output ->
            output.configureCaptionAlignment(false)
            output.bindSpokenRange { _, _, _ -> }
            output.bindTimedSpokenRange { _, _, range, _ ->
                timings += range
                if (!range.isEmpty()) caption.countDown()
            }
            val firstFinished = CountDownLatch(1)
            try {
                output.speakWithFailure("hello.", KokoroVoice.HEART, { firstFinished.countDown() }, { failure, _ ->
                    failures += failure
                    firstFinished.countDown()
                })
                awaitMain(caption)
                assertEquals(0L, caption.count)
                assertEquals(listOf(false), configurations)
                assertEquals(0..4, timings.last())
                val cancelledBeforeEdit = cancellations.get()
                output.configureCaptionAlignment(true)
                assertEquals(listOf(false), configurations)
                assertEquals(cancelledBeforeEdit, cancellations.get())
                assertEquals(0..4, timings.last())
            } finally {
                releaseTail.countDown()
            }
            awaitMain(firstFinished, advancePlaybackClock = true)
            assertEquals(0L, firstFinished.count)
            for (withObservers in listOf(true, false)) {
                if (!withObservers) {
                    output.bindSpokenRange(null)
                    output.bindTimedSpokenRange(null)
                }
                val finished = CountDownLatch(1)
                output.speakWithFailure("hello.", KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
                awaitMain(finished, advancePlaybackClock = true)
                assertEquals(0L, finished.count)
            }
            assertTrue(failures.isEmpty())
            assertEquals(listOf(false, true, false), configurations)
            assertEquals(1, creations.get())
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun multilingualCaptionTogglePreservesIncrementalInputAndEveryPlayedSample() {
        val played = listOf(false, true).map { captions ->
            val inputs = mutableListOf<String>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val supportsIncrementalInput = true
                override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    while (true) {
                        val delta = nextText() ?: break
                        inputs.add(delta)
                        check(emit(VoicePcmChunk(FloatArray(4_800) { if (it % 2 == 0) .125f else -.125f })))
                    }
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val finished = CountDownLatch(1)
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            var samples = emptyList<Float>()
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, backend = VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, reportsReady = false) { output ->
                output.configureCaptionAlignment(captions)
                output.bindSpokenRange { _, _, _ -> }
                val reply = requireNotNull(
                    output.openReplyWithFailure(KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                        failures += failure
                        finished.countDown()
                    })
                )
                reply.enqueue("one two three four five six seven eight nine ten.")
                reply.finish()
                awaitMain(finished, advancePlaybackClock = true)
                assertEquals(0L, finished.count)
                assertTrue("Playback failures: ${failures.map { it.code }}", failures.isEmpty())
                samples = PausePcmTrack.writes.flatMap { it.toList() }
            }
            assertTrue(inputs.isNotEmpty())
            assertTrue(samples.isNotEmpty())
            inputs to samples
        }
        assertEquals(played.first(), played.last())
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun aFullyVoicedOpenInputPlaysBeforeTheProviderSendsMoreText() {
        val presented = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val reserves = CopyOnWriteArrayList<Pair<Long, String>>()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val inputs = CopyOnWriteArrayList<String>()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override val supportsIncrementalInput = true
            override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                inputs += requireNotNull(nextText())
                ShadowSystemClock.advanceBy(1_800, TimeUnit.MILLISECONDS)
                check(emit(VoicePcmChunk(FloatArray(1_200) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, 1_200)))))
                inputs += requireNotNull(nextText())
                check(emit(VoicePcmChunk(FloatArray(2_400) { .2f }, wordCues = listOf(VoiceWordCue(7, 11, 1_200, 3_600)))))
                check(nextText() == null)
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun reserveCompleted(phase: String, elapsedMs: Long, targetMs: Long, acceptedMs: Long, exitReason: String) {
                if (phase == "startup") reserves += targetMs to exitReason
            }
            override fun firstPresented(clockBasis: String, route: String) {
                presented.countDown()
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
            output.configurePacing(VoicePauseDuration.NATURAL, VoicePerformanceMode.AUTO)
            val reply = requireNotNull(
                output.openReplyWithFailure(KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
            )
            try {
                reply.enqueue("hello. ")
                awaitMain(presented)
                assertEquals(0L, presented.count)
                assertEquals(listOf(100L to "producer_idle"), reserves)
                assertEquals(1L, finished.count)
                reply.enqueue("word")
            } finally {
                reply.finish()
            }
            awaitMain(finished, advancePlaybackClock = true)
            assertEquals(0L, finished.count)
            assertTrue(failures.isEmpty())
            assertEquals(listOf("hello. ", "word"), inputs)
            assertEquals(3_600, PausePcmTrack.writes.sumOf { it.size })
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun audioTrackIsPreparedDuringModelLoadAndWaitsForValidatedAudio() {
        val loading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val trackReady = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val played = AtomicBoolean()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                emit(VoicePcmChunk(FloatArray(2_400) { .1f }))
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun preparationPhase(stage: String, elapsedMs: Long) {
                if (stage == "AUDIO_TRACK_SETUP") trackReady.countDown()
            }
            override fun trackPlayRequested() {
                played.set(true)
            }
        }
        withStreamingOutput(false, VoicePauseDuration.SHORT, engine, observer, beforeCreate = {
            loading.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }) { output ->
            try {
                output.speakWithFailure("Hello.", KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
                awaitMain(loading)
                assertEquals(0L, loading.count)
                awaitMain(trackReady)
                assertEquals("AudioTrack setup should complete with native model loading still blocked", 0L, trackReady.count)
                assertTrue(PausePcmTrack.writes.isEmpty())
                assertFalse(played.get())
            } finally {
                release.countDown()
            }
            awaitMain(finished, advancePlaybackClock = true)
            assertEquals(0L, finished.count)
            assertTrue("Playback failures: ${failures.map { it.code }}", failures.isEmpty())
            assertEquals(2_400, PausePcmTrack.writes.sumOf { it.size })
            assertTrue(played.get())
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun answerHandoffReusesAnOpeningGraphAndUserStopStillCancelsIt() {
        for (userStops in listOf(false, true)) {
            val loading = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(1)
            val loads = AtomicInteger()
            val cancelledDuringLoad = AtomicBoolean()
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val words = CopyOnWriteArrayList<String>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    words += text
                    emit(VoicePcmChunk(FloatArray(2_400) { .1f }))
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            withStreamingOutput(false, VoicePauseDuration.SHORT, engine, beforeCreate = {
                loads.incrementAndGet()
                loading.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }, onCancelPending = {
                if (loading.count == 0L && release.count > 0L) cancelledDuringLoad.set(true)
            }) { output ->
                try {
                    output.speakWithFailure("Hello.", KokoroVoice.HEART, { error("The retired cue completed") }, { failure, _ -> failures += failure })
                    awaitMain(loading)
                    assertEquals(0L, loading.count)
                    output.stop("answer_ready")
                    output.speakWithFailure("Voice.", KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                        failures += failure
                        finished.countDown()
                    })
                    assertFalse(cancelledDuringLoad.get())
                    if (userStops) {
                        output.stop("user_stop")
                        assertTrue(cancelledDuringLoad.get())
                    }
                } finally {
                    release.countDown()
                }
                if (userStops) {
                    output.close()
                    assertTrue(output.awaitClosed(5_000))
                    assertTrue(words.isEmpty())
                } else {
                    awaitMain(finished, advancePlaybackClock = true)
                    assertEquals(0L, finished.count)
                    assertEquals(listOf("Voice."), words.toList())
                    assertEquals(1, loads.get())
                }
                assertTrue(failures.isEmpty())
            }
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun translationVoiceSelectionReusesTheOpeningMultilingualModel() {
        assertTranslationPreparationHandoff(changeModel = false, userStops = false)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun userStopCancelsTheOriginalFactoryAfterTranslationVoiceSelection() {
        assertTranslationPreparationHandoff(changeModel = false, userStops = true)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun aDifferentTranslationModelCancelsTheOldPreparationBeforeOpeningAnother() {
        assertTranslationPreparationHandoff(changeModel = true, userStops = false)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun compiledPocketPreparationFailureKeepsTheRequestedGraphAndNeverMasqueradesAsFallbackSpeech() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java))).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        for (backend in listOf(VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU)) {
            val models = mockk<LocalVoiceModelStore>()
            val nativeFailure = IllegalStateException("Unpublished native driver detail")
            val preparationFailure = PocketCompiledPreparationFailure(backend, PocketCompiledPreparationGraph.LANGUAGE_MODEL, nativeFailure)
            val result = AtomicReference<Pair<VoicePlaybackFailure, Boolean>>()
            val finished = CountDownLatch(1)
            val factory = object : VoicePhraseEngineFactory {
                override val identity = "preparation-failure:${backend.name}"
                override val selectedBackend = backend
                override val requiresKokoroAssets = false
                override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = throw preparationFailure
            }
            val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f })
            PausePcmTrack.writes.clear()
            try {
                output.configureEngine(factory)
                output.speakWithFailure("Hello.", KokoroVoice.HEART, { error("A failed accelerator preparation cannot complete speech") }, { failure, canFallback ->
                    result.set(failure to canFallback)
                    finished.countDown()
                })
                awaitMain(finished)
                assertEquals(0L, finished.count)
                val (failure, canFallback) = requireNotNull(result.get())
                assertEquals("ENGINE_FAILED", failure.code)
                assertEquals(VoicePlaybackFailureStage.PREPARATION, failure.stage)
                assertEquals(backend.name, failure.requestedBackend)
                assertEquals(null, failure.sourceProvider)
                assertTrue(failure.cause === preparationFailure)
                assertTrue(failure.cause?.cause === nativeFailure)
                assertTrue(failure.message.contains(if (backend == VoiceSpeechBackend.POCKET_GPU) "Pocket GPU" else "Pocket NPU"))
                assertTrue(failure.message.contains("language model"))
                assertFalse(failure.message.contains("Unpublished native driver detail"))
                assertFalse(canFallback)
                assertTrue(PausePcmTrack.writes.isEmpty())
                verify { models wasNot Called }
            } finally {
                output.close()
                output.awaitClosed(1_000)
                ShadowAudioTrack.resetTest()
                PausePcmTrack.writes.clear()
            }
        }
    }

    private fun assertTranslationPreparationHandoff(changeModel: Boolean, userStops: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java))).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val models = mockk<LocalVoiceModelStore>()
        val loading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val loads = AtomicInteger()
        val cancelledDuringLoad = AtomicBoolean()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val spokenVoices = CopyOnWriteArrayList<String>()
        fun factory(voiceId: String, resident: String) = object : VoicePhraseEngineFactory {
            override val identity = "$resident:$voiceId"
            override val residentIdentity = resident
            override val selectedBackend = VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU
            override val requiresKokoroAssets = false
            override fun cancelPending() {
                if (voiceId == "azelma" && loading.count == 0L && release.count > 0L) cancelledDuringLoad.set(true)
            }
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
                if (loads.incrementAndGet() == 1) {
                    loading.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    if (cancelledDuringLoad.get()) throw java.util.concurrent.CancellationException("Original preparation was cancelled")
                }
                return object : VoicePhraseEngine {
                    private var selectedVoice = voiceId
                    override val supportsStreaming = true
                    override fun selectVoice(voiceId: String) {
                        selectedVoice = voiceId
                    }
                    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                        spokenVoices += selectedVoice
                        emit(VoicePcmChunk(FloatArray(2_400) { .1f }))
                    }
                    override fun resetCancellation() = Unit
                    override fun cancel() = Unit
                    override fun close() = Unit
                }
            }
            override fun prepareForPlayback(engine: VoicePhraseEngine) = engine.selectVoice(voiceId)
        }
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f })
        PausePcmTrack.writes.clear()
        try {
            output.configureEngine(factory("azelma", "multilingual-original"))
            output.prewarm(KokoroVoice.HEART)
            awaitMain(loading)
            assertEquals(0L, loading.count)
            output.configureEngine(factory("estelle", if (changeModel) "multilingual-replacement" else "multilingual-original"))
            assertEquals("Only a different resident model cancels the original construction", changeModel, cancelledDuringLoad.get())
            output.speakWithFailure("Bonjour.", KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                failures += failure
                finished.countDown()
            })
            assertEquals(changeModel, cancelledDuringLoad.get())
            if (userStops) {
                output.stop("user_stop")
                assertTrue("Stop must still reach the factory that owns the opening model", cancelledDuringLoad.get())
            }
            release.countDown()
            if (userStops) {
                output.close()
                assertTrue(output.awaitClosed(1_000))
                assertTrue(spokenVoices.isEmpty())
                assertTrue(PausePcmTrack.writes.isEmpty())
            } else {
                awaitMain(finished, advancePlaybackClock = true)
                assertEquals(0L, finished.count)
                assertEquals(listOf("estelle"), spokenVoices)
                assertEquals(if (changeModel) 2 else 1, loads.get())
            }
            assertTrue("Playback failures: ${failures.map { it.code }}", failures.isEmpty())
            verify { models wasNot Called }
        } finally {
            release.countDown()
            output.close()
            output.awaitClosed(1_000)
            ShadowAudioTrack.resetTest()
            PausePcmTrack.writes.clear()
        }
    }

    @Test fun incrementalReplyPlaysBeforeFinalTextAndKeepsOriginalSegmentCaptions() {
        val firstPresented = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val inputs = CopyOnWriteArrayList<String>()
        val prepared = CopyOnWriteArrayList<Pair<Int, IntRange>>()
        val streams = AtomicInteger()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override val supportsIncrementalInput = true
            override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                streams.incrementAndGet()
                var bytes = 0
                var frames = 0L
                while (true) {
                    val text = nextText() ?: break
                    inputs += text
                    val word = Regex("[a-z]+").find(text)!!
                    assertTrue(emit(VoicePcmChunk(FloatArray(12_000) { .1f }, wordCues = listOf(VoiceWordCue(bytes + word.range.first, bytes + word.range.last + 1, frames, frames + 12_000)))))
                    bytes += text.toByteArray(Charsets.UTF_8).size
                    frames += 12_000
                }
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun firstPresented(clockBasis: String, route: String) {
                firstPresented.countDown()
            }
            override fun captionsPrepared(segment: Int, ranges: List<IntRange>) {
                prepared += ranges.map { segment to it }
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
            output.bindSpokenRange { _, _, _ -> }
            val reply = requireNotNull(
                output.openReplyWithFailure(KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
            )
            reply.enqueue("hello.")
            awaitMain(firstPresented)
            assertEquals(0L, firstPresented.count)
            assertEquals(1L, finished.count)
            reply.enqueue("word.")
            reply.finish()
            awaitMain(finished)
            assertTrue("Unexpected failure: ${failures.map { it.code }}", failures.isEmpty())
            assertEquals(1, streams.get())
            assertEquals(listOf("hello.", " word."), inputs)
            assertEquals(listOf(0 to (0..4), 1 to (0..3)), prepared)
        }
    }

    /** Dictionary prewarming borrows assets briefly before native model preparation takes its own lease. */
    private class MappedAssetLeases(models: LocalVoiceModelStore) {
        private val held = AtomicInteger()
        private val mapped = AtomicBoolean()
        private val releasedWhileMapped = AtomicBoolean()

        init {
            every { models.acquireUse() } answers {
                held.incrementAndGet()
                true
            }
            every { models.releaseUse() } answers {
                if (held.decrementAndGet() <= 0 && mapped.get()) releasedWhileMapped.set(true)
            }
        }

        fun markNativeOpen() {
            assertEquals("Native preparation must hold one independent model lease", 1, held.get())
            mapped.set(true)
        }

        fun assertNativeAssetsRetained() {
            assertFalse("Mapped assets were released before native retirement", releasedWhileMapped.get())
            assertEquals("Only the quarantined native owner should retain a lease", 1, held.get())
        }
    }

    @Test fun confirmedWarmReleaseWaitsForNativeDestructionAndDoesNotCloseTheOutputOwner() {
        val created = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val retired = AtomicBoolean()
        val acknowledged = CountDownLatch(1)
        val engine = object : VoicePhraseEngine {
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() {
                closing.countDown()
                check(allowClose.await(5, TimeUnit.SECONDS))
                retired.set(true)
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, beforeCreate = { created.countDown() }) { output ->
            try {
                output.prewarm(KokoroVoice.HEART)
                assertTrue(created.await(3, TimeUnit.SECONDS))
                output.releaseWarmModel {
                    assertTrue(retired.get())
                    acknowledged.countDown()
                }
                assertTrue(closing.await(3, TimeUnit.SECONDS))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1L, acknowledged.count)
            } finally {
                allowClose.countDown()
            }
            awaitMain(acknowledged)
            assertEquals(0L, acknowledged.count)
            // The release is a handoff, not permanent destruction of this runtime.
            val emptyRelease = CountDownLatch(1)
            output.releaseWarmModel { emptyRelease.countDown() }
            awaitMain(emptyRelease)
            assertEquals(0L, emptyRelease.count)
        }
    }

    @Test fun retirementObservationHonorsTheSuppliedBudgetWithoutEarlyRelease() {
        val created = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val retired = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() {
                closing.countDown()
                check(allowClose.await(10, TimeUnit.SECONDS))
                retired.set(true)
            }
        }
        val releaseWorker = Executors.newSingleThreadScheduledExecutor()
        try {
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, beforeCreate = { created.countDown() }) { output ->
                try {
                    output.prewarm(KokoroVoice.HEART)
                    assertTrue(created.await(3, TimeUnit.SECONDS))
                    output.close()
                    assertTrue(closing.await(3, TimeUnit.SECONDS))
                    assertFalse(output.awaitClosed(25))
                    assertFalse(retired.get())
                    releaseWorker.schedule(Runnable { allowClose.countDown() }, 1_250, TimeUnit.MILLISECONDS)
                    assertTrue(output.awaitClosed(5_000))
                    assertTrue(retired.get())
                } finally {
                    allowClose.countDown()
                }
            }
        } finally {
            allowClose.countDown()
            releaseWorker.shutdownNow()
        }
    }

    @Test fun confirmedWarmReleaseSurvivesRepeatedStopWhileNativeCloseIsPending() {
        assertConfirmedReleaseAcrossCancellation { output ->
            output.stop("speech_benchmark_running")
            output.stop("session_paused")
        }
    }

    @Test fun confirmedWarmReleaseSurvivesCancelPrewarmWhileNativeCloseIsPending() {
        assertConfirmedReleaseAcrossCancellation { output ->
            output.cancelPrewarm()
            output.cancelPrewarm()
        }
    }

    @Test fun heldSessionAccessRefreshCannotInvalidateConfirmedOutputRetirement() {
        var session: VoiceSession? = null
        try {
            assertConfirmedReleaseAcrossCancellation { output ->
                val system = object : VoiceAudio {
                    override fun listen(listener: VoiceAudio.Listener) = error("No microphone is admitted")
                    override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = Unit
                    override fun stop() = Unit
                    override fun close() = Unit
                }
                val local = object : VoiceRecognitionInput {
                    override var languageTag = "en-US"
                    override fun listen(listener: VoiceAudio.Listener) = error("No microphone is admitted")
                    override fun stop() = Unit
                    override fun close() = Unit
                }
                val audio = VoicePluginAudio(system, local, output, releaseSystemRecognition = {})
                val owner = VoiceSession(audio, { true }, {})
                session = owner
                owner.access(true, true, true)
                owner.holdAudio(true)
                // The real screen repeats this access update when benchmarkRunning changes.
                owner.access(true, true, true)
                assertEquals(VoicePhase.PAUSED, owner.state.phase)
            }
        } finally {
            session?.close()
        }
    }

    @Test fun factoryReplacementInvalidatesAPendingReleaseAcknowledgement() {
        val created = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val acknowledged = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() {
                closing.countDown()
                check(allowClose.await(5, TimeUnit.SECONDS))
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, beforeCreate = { created.countDown() }) { output ->
            try {
                output.prewarm(KokoroVoice.HEART)
                assertTrue(created.await(3, TimeUnit.SECONDS))
                output.releaseWarmModel { acknowledged.set(true) }
                assertTrue(closing.await(3, TimeUnit.SECONDS))
                output.configureEngine(object : VoicePhraseEngineFactory {
                    override val identity = "retirement-replacement-test"
                    override val requiresKokoroAssets = false
                    override val selectedBackend = VoiceSpeechBackend.PHONON_CPU
                    override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine =
                        error("Replacement configuration must not load the model")
                })
            } finally {
                allowClose.countDown()
            }
            val replacementRelease = CountDownLatch(1)
            output.releaseWarmModel { replacementRelease.countDown() }
            awaitMain(replacementRelease)
            assertEquals(0L, replacementRelease.count)
            assertFalse(acknowledged.get())
        }
    }

    private fun assertConfirmedReleaseAcrossCancellation(cancel: (KokoroVoiceOutput) -> Unit) {
        val created = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val retired = AtomicBoolean()
        val acknowledged = CountDownLatch(1)
        val completions = AtomicInteger()
        val engine = object : VoicePhraseEngine {
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() {
                closing.countDown()
                check(allowClose.await(5, TimeUnit.SECONDS))
                retired.set(true)
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, beforeCreate = { created.countDown() }) { output ->
            try {
                output.prewarm(KokoroVoice.HEART)
                assertTrue(created.await(3, TimeUnit.SECONDS))
                output.releaseWarmModel {
                    assertTrue(retired.get())
                    completions.incrementAndGet()
                    acknowledged.countDown()
                }
                assertTrue(closing.await(3, TimeUnit.SECONDS))
                cancel(output)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1L, acknowledged.count)
                assertEquals(0, completions.get())
            } finally {
                allowClose.countDown()
            }
            awaitMain(acknowledged)
            assertEquals(0L, acknowledged.count)
            assertEquals(1, completions.get())
            val secondRelease = CountDownLatch(1)
            output.releaseWarmModel { secondRelease.countDown() }
            awaitMain(secondRelease)
            assertEquals(0L, secondRelease.count)
            assertEquals(1, completions.get())
        }
    }

    @Test fun interveningWarmupInvalidatesAPendingReleaseAcknowledgement() {
        val firstCreated = CountDownLatch(1)
        val replacementCreated = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val constructions = AtomicInteger()
        val acknowledged = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() {
                closing.countDown()
                check(allowClose.await(5, TimeUnit.SECONDS))
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, beforeCreate = {
            if (constructions.incrementAndGet() == 1) firstCreated.countDown() else replacementCreated.countDown()
        }) { output ->
            try {
                output.prewarm(KokoroVoice.HEART)
                assertTrue(firstCreated.await(3, TimeUnit.SECONDS))
                output.releaseWarmModel { acknowledged.set(true) }
                assertTrue(closing.await(3, TimeUnit.SECONDS))
                output.prewarm(KokoroVoice.HEART)
            } finally {
                allowClose.countDown()
            }
            assertTrue(replacementCreated.await(3, TimeUnit.SECONDS))
            val finalRelease = CountDownLatch(1)
            output.releaseWarmModel { finalRelease.countDown() }
            awaitMain(finalRelease)
            assertEquals(0L, finalRelease.count)
            assertFalse(acknowledged.get())
        }
    }

    @Test fun failedNativeDestructionRetainsTheModelLeaseAndBlocksReplacement() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = Files.createTempDirectory("failed-speech-retirement").toFile()
        File(directory, KokoroVoice.HEART.lexicon).writeText(listOf("here", "the", "you", "hello", "word", "voice", "answer", "this", "that", "read").joinToString("\n") { "$it HH" })
        val models = mockk<LocalVoiceModelStore>()
        every { models.isInstalled() } returns true
        val leases = MappedAssetLeases(models)
        every { models.modelDirectory() } returns directory
        val created = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val creations = AtomicInteger()
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "failed-retirement-model"
            override val selectedBackend = VoiceSpeechBackend.GATEWAY_CUDA
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
                leases.markNativeOpen()
                creations.incrementAndGet()
                created.countDown()
                return object : VoicePhraseEngine {
                    override fun resetCancellation() = Unit
                    override fun cancel() = Unit
                    override fun close() {
                        closed.countDown()
                        error("Native handle did not retire")
                    }
                }
            }
        }
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().build() }, { 1f })
        val acknowledged = AtomicBoolean()
        try {
            output.configureEngine(factory)
            output.prewarm(KokoroVoice.HEART)
            assertTrue(created.await(3, TimeUnit.SECONDS))
            output.releaseWarmModel { acknowledged.set(true) }
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            output.prewarm(KokoroVoice.HEART)
            output.close()
            assertFalse(output.awaitClosed(1_000))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(acknowledged.get())
            assertEquals(1, creations.get())
            leases.assertNativeAssetsRetained()
        } finally {
            output.close()
            directory.deleteRecursively()
        }
    }

    @Test fun failedPreparationDestructionAlsoKeepsTheOuterModelLease() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = Files.createTempDirectory("failed-speech-preparation").toFile()
        File(directory, KokoroVoice.HEART.lexicon).writeText(listOf("here", "the", "you", "hello", "word", "voice", "answer", "this", "that", "read").joinToString("\n") { "$it HH" })
        val models = mockk<LocalVoiceModelStore>()
        every { models.isInstalled() } returns true
        val leases = MappedAssetLeases(models)
        every { models.modelDirectory() } returns directory
        val failed = CountDownLatch(1)
        val pending = AtomicBoolean()
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "failed-preparation-retirement"
            override val selectedBackend = VoiceSpeechBackend.GATEWAY_CUDA
            override val nativeCleanupPending: Boolean get() = pending.get()
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
                leases.markNativeOpen()
                pending.set(true)
                failed.countDown()
                error("Native task initialization and cleanup failed")
            }
        }
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().build() }, { 1f })
        val acknowledged = AtomicBoolean()
        try {
            output.configureEngine(factory)
            output.prewarm(KokoroVoice.HEART)
            assertTrue(failed.await(3, TimeUnit.SECONDS))
            output.releaseWarmModel { acknowledged.set(true) }
            output.close()
            assertFalse(output.awaitClosed(1_000))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(acknowledged.get())
            leases.assertNativeAssetsRetained()
        } finally {
            output.close()
            directory.deleteRecursively()
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun aNearbySentenceEndingStaysInTheFirstKokoroRequest() {
        val inputs = CopyOnWriteArrayList<String>()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val finished = CountDownLatch(1)
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                inputs += text
                emit(VoicePcmChunk(FloatArray(4_800) { .1f }))
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        withStreamingOutput(true, VoicePauseDuration.NATURAL, engine) { output ->
            val sentence = "here you read the voice answer."
            output.speakWithFailure(sentence, KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                failures += failure
                finished.countDown()
            })
            awaitMain(finished, advancePlaybackClock = true)
            assertEquals(0L, finished.count)
            assertTrue(failures.isEmpty())
            assertEquals(listOf(sentence), inputs)
            assertEquals(4_800, PausePcmTrack.writes.sumOf { it.size })
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun gatewayRefillsLearnDeliveryCadenceBeforeTheFirstStreamCompletes() {
        assertLiveDeliveryReserve(requiresKokoroAssets = true)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun mediaPipeRefillsLearnDeliveryCadenceBeforeTheFirstStreamCompletes() {
        assertLiveDeliveryReserve(requiresKokoroAssets = false)
    }

    @Test
    @Config(shadows = [BackpressurePcmTrack::class])
    fun fullPlaybackQueueWaitDoesNotBecomeProducerDeliveryCost() {
        assertBackpressuredStream(cancel = false)
    }

    @Test
    @Config(shadows = [BackpressurePcmTrack::class])
    fun cancellationRetiresAStreamBlockedByTheFullPlaybackQueue() {
        assertBackpressuredStream(cancel = true)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun gatewayPauseModesLimitActualQueuedPcmAcrossCallbacksAndSegments() {
        VoicePauseDuration.entries.forEach { assertStreamingPause(requiresKokoroAssets = true, it) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun mediaPipePauseModesLimitActualQueuedPcmAcrossCallbacksAndSegments() {
        VoicePauseDuration.entries.forEach { assertStreamingPause(requiresKokoroAssets = false, it) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun gatewayCaptionStartsWhileTheProducerStillOwnsTheRestOfTheWord() {
        VoicePauseDuration.entries.forEach { assertCaptionBeforeWordCompletes(requiresKokoroAssets = true, it) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun mediaPipeCaptionStartsWhileTheProducerStillOwnsTheRestOfTheWord() {
        VoicePauseDuration.entries.forEach { assertCaptionBeforeWordCompletes(requiresKokoroAssets = false, it) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun pocketCaptionsReachThePresentedClockWhenTimingArrivesAfterItsPcm() {
        assertDelayedPocketCaption(incremental = false)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun incrementalPocketCaptionsReachThePresentedClockWhenTimingArrivesAfterItsPcm() {
        assertDelayedPocketCaption(incremental = true)
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun gatewayFullyTrimmedTailClearsCaptionDuringRefillBeforeProducerCompletes() {
        listOf(VoicePauseDuration.SHORT, VoicePauseDuration.MINIMAL).forEach { assertTrimmedTailDuringRefill(true, it, pauseForFocus = false) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun mediaPipeFullyTrimmedTailClearsCaptionDuringRefillBeforeProducerCompletes() {
        listOf(VoicePauseDuration.SHORT, VoicePauseDuration.MINIMAL).forEach { assertTrimmedTailDuringRefill(false, it, pauseForFocus = false) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun gatewayFocusPauseDefersFullyTrimmedCaptionClearUntilGain() {
        listOf(VoicePauseDuration.SHORT, VoicePauseDuration.MINIMAL).forEach { assertTrimmedTailDuringRefill(true, it, pauseForFocus = true) }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun mediaPipeFocusPauseDefersFullyTrimmedCaptionClearUntilGain() {
        listOf(VoicePauseDuration.SHORT, VoicePauseDuration.MINIMAL).forEach { assertTrimmedTailDuringRefill(false, it, pauseForFocus = true) }
    }

    @Test fun normalizedGatewayExpansionPlaysWithCaptionObserversDisabled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java))).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val directory = Files.createTempDirectory("streaming-caption-disabled").toFile()
        File(directory, KokoroVoice.HEART.lexicon).writeText(
            listOf("here", "the", "you", "hello", "word", "voice", "answer", "this", "that", "read", "forty", "two").joinToString("\n") { "$it HH" }
        )
        val models = mockk<LocalVoiceModelStore>()
        every { models.acquireUse() } returns true
        every { models.releaseUse() } returns Unit
        every { models.modelDirectory() } returns directory
        val inputs = CopyOnWriteArrayList<String>()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val finished = CountDownLatch(1)
        val completed = AtomicBoolean()
        val presented = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                inputs += text
                emit(
                    VoicePcmChunk(
                        FloatArray(1_800) { .1f },
                        wordCues = listOf(
                            VoiceWordCue(0, 5, 0, 900, VoiceWordCueProvenance.NATIVE_DURATION),
                            VoiceWordCue(6, 9, 900, 1_800, VoiceWordCueProvenance.NATIVE_DURATION)
                        )
                    )
                )
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "gateway-caption-disabled-test"
            override val selectedBackend = VoiceSpeechBackend.GATEWAY_CUDA
            override fun create(directory: File, lexicon: String, threads: Int) = engine
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun firstPresented(clockBasis: String, route: String) {
                presented.set(true)
            }
        }
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f }, measurements = observer)
        try {
            output.configureEngine(factory)
            // Neither caption observer is bound. The source has three characters, while
            // the second word's normalized cue ends at byte nine in "forty two.".
            output.speakWithFailure("42.", KokoroVoice.HEART, {
                completed.set(true)
                finished.countDown()
            }, { failure, _ ->
                failures += failure
                finished.countDown()
            })
            awaitMain(finished)
            assertEquals(listOf("forty two."), inputs)
            assertTrue("Unexpected playback failure: ${failures.map { it.code }}", failures.isEmpty())
            assertTrue(completed.get())
            assertTrue(presented.get())
        } finally {
            output.close()
            output.awaitClosed(1_000)
            ShadowAudioTrack.resetTest()
            directory.deleteRecursively()
        }
    }

    @Test fun firstChunkReachesAudioTrackBeforeSynthesisFinishesAndCloseWaitsForRetirement() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java))).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val models = mockk<LocalVoiceModelStore>()
        val presented = CountDownLatch(1)
        val releaseProducer = CountDownLatch(1)
        val returned = AtomicBoolean()
        val closedEarly = AtomicBoolean()
        val closed = AtomicBoolean()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val privateContext = ConversationPrivacyContext(42, true)
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override val executionProvider = "mediapipe-phonon-cpu-requested"
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                try {
                    assertEquals(privateContext, ConversationPrivacyContext.capture())
                    emit(VoicePcmChunk(FloatArray(4_800) { .1f }))
                    check(releaseProducer.await(5, TimeUnit.SECONDS))
                    emit(VoicePcmChunk(FloatArray(2_400) { .1f }))
                } finally {
                    returned.set(true)
                }
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() {
                closedEarly.set(!returned.get())
                closed.set(true)
            }
        }
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "streaming-output-lifetime-test"
            override val requiresKokoroAssets = false
            override fun create(directory: File, lexicon: String, threads: Int) = engine
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun firstPresented(clockBasis: String, route: String) {
                presented.countDown()
            }
        }
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f }, privacy = { privateContext }, measurements = observer)
        try {
            output.configureEngine(factory)
            output.speakWithFailure("hello.", KokoroVoice.HEART, {}, { failure, _ -> failures += failure })
            awaitMain(presented)
            assertTrue("The first PCM must be presented while the producer still owns its stream", presented.count == 0L)
            assertFalse(returned.get())
            assertTrue(failures.isEmpty())
            verify { models wasNot Called }
            output.close()
            assertFalse(output.awaitClosed(25))
            assertFalse(closed.get())
            releaseProducer.countDown()
            assertTrue(output.awaitClosed(1_000))
            assertTrue(closed.get())
            assertFalse(closedEarly.get())
        } finally {
            releaseProducer.countDown()
            output.close()
            output.awaitClosed(1_000)
            ShadowAudioTrack.resetTest()
        }
    }

    @Test fun cancelledQueuedWarmupCannotBorrowTheNextRequestsIdenticalModelKeyOrPrivacy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateOwner = Executors.newSingleThreadExecutor()
        val locked = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val created = CountDownLatch(1)
        val creations = AtomicInteger()
        val captured = AtomicReference<ConversationPrivacyContext?>()
        val privacy = AtomicReference(ConversationPrivacyContext(1, false))
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "queued-warmup-generation-test"
            override val requiresKokoroAssets = false
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
                creations.incrementAndGet()
                captured.set(ConversationPrivacyContext.capture())
                created.countDown()
                return object : VoicePhraseEngine {
                    override fun resetCancellation() = Unit
                    override fun cancel() = Unit
                    override fun close() = Unit
                }
            }
        }
        val models = mockk<LocalVoiceModelStore>()
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f }, privacy = { privacy.get() })
        try {
            output.configureEngine(factory)
            gateOwner.submit {
                VoiceNativeEngineGate.exclusive {
                    locked.countDown()
                    releaseGate.await(5, TimeUnit.SECONDS)
                }
            }
            assertTrue(locked.await(5, TimeUnit.SECONDS))
            output.prewarm(KokoroVoice.HEART)
            output.cancelPrewarm()
            val nextPrivacy = ConversationPrivacyContext(2, true)
            privacy.set(nextPrivacy)
            output.prewarm(KokoroVoice.HEART)
            releaseGate.countDown()
            assertTrue(created.await(5, TimeUnit.SECONDS))
            assertEquals(nextPrivacy, captured.get())
            output.cancelPrewarm()
            output.prewarm(KokoroVoice.HEART)
            output.close()
            assertTrue(output.awaitClosed(1_000))
            assertEquals(1, creations.get())
            verify { models wasNot Called }
        } finally {
            releaseGate.countDown()
            output.close()
            output.awaitClosed(1_000)
            gateOwner.shutdownNow()
        }
    }

    private fun assertLiveDeliveryReserve(requiresKokoroAssets: Boolean) {
        val releaseSecond = CountDownLatch(1)
        val releaseThird = CountDownLatch(1)
        val releaseFinish = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val returned = AtomicBoolean()
        val completed = AtomicBoolean()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val reserves = CopyOnWriteArrayList<Pair<String, Long>>()
        val production = CopyOnWriteArrayList<Long>()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                try {
                    ShadowSystemClock.advanceBy(300, TimeUnit.MILLISECONDS)
                    emit(VoicePcmChunk(FloatArray(24_000) { .1f }))
                    check(releaseSecond.await(5, TimeUnit.SECONDS))
                    ShadowSystemClock.advanceBy(500, TimeUnit.MILLISECONDS)
                    emit(VoicePcmChunk(FloatArray(24_000) { .1f }))
                    check(releaseThird.await(5, TimeUnit.SECONDS))
                    ShadowSystemClock.advanceBy(700, TimeUnit.MILLISECONDS)
                    emit(VoicePcmChunk(FloatArray(48_000) { .1f }))
                    check(releaseFinish.await(5, TimeUnit.SECONDS))
                } finally {
                    returned.set(true)
                }
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun pcmReady(synthesisMs: Long, audioFrames: Int, sampleRate: Int, evidence: VoiceSpeechExecutionEvidence?) {
                production += synthesisMs
            }
            override fun reserveCompleted(phase: String, elapsedMs: Long, targetMs: Long, acceptedMs: Long, exitReason: String) {
                reserves += phase to targetMs
            }
        }
        withStreamingOutput(requiresKokoroAssets, VoicePauseDuration.NATURAL, engine, observer) { output ->
            try {
                output.speakWithFailure("hello.", KokoroVoice.HEART, {
                    completed.set(true)
                    finished.countDown()
                }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
                assertTrue(awaitMainCondition { output.synthesisFeedback.value.bufferState == "refilling" && PausePcmTrack.writes.sumOf { it.size } == 24_000 })
                releaseSecond.countDown()
                assertTrue(awaitMainCondition { output.synthesisFeedback.value.bufferState == "refilling" && PausePcmTrack.writes.sumOf { it.size } == 48_000 })
                releaseThird.countDown()
                assertTrue(awaitMainCondition { output.synthesisFeedback.value.bufferState == "refilling" && PausePcmTrack.writes.sumOf { it.size } == 96_000 })
                assertFalse("The stream must still be open for every observed reserve", returned.get())
                assertFalse(completed.get())
                assertTrue(failures.isEmpty())
                assertEquals(listOf(300L, 500L, 700L), production)
                assertEquals(listOf("startup" to 315L, "refill" to 725L, "refill" to 1_135L), reserves)
                assertEquals(4_000L, output.synthesisFeedback.value.generatedAudioMs)
                assertEquals(null, output.synthesisFeedback.value.productionRatio)
                assertEquals(null, output.synthesisFeedback.value.predictedNextSynthesisMs)
            } finally {
                releaseSecond.countDown()
                releaseThird.countDown()
                releaseFinish.countDown()
            }
            awaitMain(finished)
            assertTrue(completed.get())
            assertTrue(failures.isEmpty())
        }
    }

    private fun assertBackpressuredStream(cancel: Boolean) {
        val secondEntered = CountDownLatch(1)
        val secondReturned = CountDownLatch(1)
        val releaseThird = CountDownLatch(1)
        val releaseFinish = CountDownLatch(1)
        val retired = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        val completed = AtomicBoolean()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val production = CopyOnWriteArrayList<Long>()
        val reserves = CopyOnWriteArrayList<Pair<String, Long>>()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                try {
                    ShadowSystemClock.advanceBy(50, TimeUnit.MILLISECONDS)
                    emit(VoicePcmChunk(FloatArray(144_000) { .1f }))
                    ShadowSystemClock.advanceBy(25, TimeUnit.MILLISECONDS)
                    secondEntered.countDown()
                    emit(VoicePcmChunk(FloatArray(24_000) { .1f }))
                    secondReturned.countDown()
                    check(releaseThird.await(5, TimeUnit.SECONDS))
                    ShadowSystemClock.advanceBy(80, TimeUnit.MILLISECONDS)
                    emit(VoicePcmChunk(FloatArray(24_000) { .1f }))
                    check(releaseFinish.await(5, TimeUnit.SECONDS))
                } finally {
                    retired.countDown()
                }
            }
            override fun resetCancellation() = Unit
            override fun cancel() {
                cancelled.set(true)
            }
            override fun close() = Unit
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun pcmReady(synthesisMs: Long, audioFrames: Int, sampleRate: Int, evidence: VoiceSpeechExecutionEvidence?) {
                production += synthesisMs
            }
            override fun reserveCompleted(phase: String, elapsedMs: Long, targetMs: Long, acceptedMs: Long, exitReason: String) {
                reserves += phase to targetMs
            }
        }
        BackpressurePcmTrack.allowWrites.set(false)
        BackpressurePcmTrack.blockedWrites.set(0)
        try {
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
                try {
                    output.speakWithFailure("hello.", KokoroVoice.HEART, {
                        completed.set(true)
                        finished.countDown()
                    }, { failure, _ ->
                        failures += failure
                        finished.countDown()
                    })
                    assertTrue(awaitMainCondition { secondEntered.count == 0L && production.size == 2 && BackpressurePcmTrack.blockedWrites.get() >= 3 })
                    assertEquals("The second callback must be blocked by the actual bounded queue", 1L, secondReturned.count)
                    assertTrue(PausePcmTrack.writes.isEmpty())
                    if (cancel) {
                        output.stop("user")
                        awaitMain(retired)
                        assertEquals(0L, retired.count)
                        assertTrue(cancelled.get())
                        assertFalse(completed.get())
                        assertTrue(failures.isEmpty())
                    } else {
                        ShadowSystemClock.advanceBy(4_000, TimeUnit.MILLISECONDS)
                        BackpressurePcmTrack.allowWrites.set(true)
                        assertTrue(awaitMainCondition { secondReturned.count == 0L && output.synthesisFeedback.value.bufferState == "refilling" && PausePcmTrack.writes.sumOf { it.size } == 168_000 })
                        releaseThird.countDown()
                        assertTrue(awaitMainCondition { output.synthesisFeedback.value.bufferState == "refilling" && PausePcmTrack.writes.sumOf { it.size } == 192_000 })
                        assertEquals(1L, retired.count)
                        assertEquals(listOf(50L, 25L, 80L), production)
                        assertEquals("Four seconds blocked in the queue must not enlarge the refill reserve", "refill" to 284L, reserves.last())
                        assertEquals(155L, output.synthesisFeedback.value.synthesisMs)
                        assertFalse(completed.get())
                        assertTrue(failures.isEmpty())
                    }
                } finally {
                    releaseThird.countDown()
                    releaseFinish.countDown()
                    BackpressurePcmTrack.allowWrites.set(true)
                }
                if (!cancel) {
                    awaitMain(finished)
                    assertTrue(completed.get())
                    assertTrue(failures.isEmpty())
                }
            }
        } finally {
            BackpressurePcmTrack.allowWrites.set(true)
        }
    }

    private fun assertStreamingPause(requiresKokoroAssets: Boolean, pause: VoicePauseDuration) {
        val inputs = CopyOnWriteArrayList<String>()
        val observations = CopyOnWriteArrayList<Int>()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val finished = CountDownLatch(1)
        val completed = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                inputs += text
                val cueEnd = if (text == "hello.") 7_400L else 8_400L
                when (text) {
                    "hello." -> emit(VoicePcmChunk(FloatArray(2_400) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, cueEnd))))
                    "voice." -> {
                        emit(VoicePcmChunk(FloatArray(1_000), wordCues = listOf(VoiceWordCue(0, 5, 1_000, cueEnd))))
                        emit(VoicePcmChunk(FloatArray(2_400) { -.2f }))
                    }
                    "hush." -> {
                        emit(VoicePcmChunk(FloatArray(3_000) { .0002f }, wordCues = listOf(VoiceWordCue(0, 4, 0, 3_000))))
                        return
                    }
                    else -> error("Unexpected phrase")
                }
                emit(VoicePcmChunk(FloatArray(4_000)))
                emit(VoicePcmChunk(FloatArray(1_000)))
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun pcmReady(synthesisMs: Long, audioFrames: Int, sampleRate: Int, evidence: VoiceSpeechExecutionEvidence?) {
                assertEquals(VOICE_PCM_SAMPLE_RATE, sampleRate)
                observations += audioFrames
            }
        }
        withStreamingOutput(requiresKokoroAssets, pause, engine, observer) { output ->
            output.bindTimedSpokenRange { _, _, _, _ -> }
            val reply = requireNotNull(
                output.openReplyWithFailure(KokoroVoice.HEART, {
                    completed.set(true)
                    finished.countDown()
                }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
            )
            reply.enqueue("hello.")
            reply.enqueue("voice.")
            reply.enqueue("hush.")
            reply.finish()
            awaitMain(finished)
            assertTrue("Unexpected playback failure: ${failures.map { it.code }}", failures.isEmpty())
            assertTrue(completed.get())
            assertEquals(listOf("hello.", "voice.", "hush."), inputs)
            val quietFrames = pause.maxQuietMs?.let { VOICE_PCM_SAMPLE_RATE * it / 1_000 } ?: 5_000
            val leading = if (pause == VoicePauseDuration.NATURAL) FloatArray(1_000) else FloatArray(0)
            val final = if (pause == VoicePauseDuration.NATURAL) FloatArray(3_000) { .0002f } else FloatArray(0)
            val expected = FloatArray(2_400) { .1f } + FloatArray(quietFrames) + leading + FloatArray(2_400) { -.2f } + FloatArray(quietFrames) + final
            val presented = PausePcmTrack.writes.flatMap { it.asList() }.toFloatArray()
            assertArrayEquals(expected, presented, 0f)
            assertEquals(expected.size, observations.sum())
            assertEquals(
                if (pause == VoicePauseDuration.NATURAL) listOf(2_400, 4_000, 1_000, 1_000, 2_400, 4_000, 1_000, 3_000) else listOf(2_400, quietFrames, 2_400, quietFrames),
                observations
            )
            assertEquals(if (pause == VoicePauseDuration.NATURAL) 125L else 0L, output.synthesisFeedback.value.generatedAudioMs)
        }
    }

    private fun assertDelayedPocketCaption(incremental: Boolean) {
        val inputReady = CountDownLatch(if (incremental) 1 else 0)
        val timingRequested = CountDownLatch(1)
        val releaseTiming = CountDownLatch(1)
        val releaseFinish = CountDownLatch(1)
        val caption = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val queuedPackets = AtomicInteger()
        val reads = AtomicInteger()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val timings = CopyOnWriteArrayList<Pair<IntRange, VoiceCaptionTiming>>()
        val stream = object : MediaPipeSpeechStream {
            override fun readNext(): AudioChunk? = when (reads.incrementAndGet()) {
                1 -> {
                    check(inputReady.await(10, TimeUnit.SECONDS))
                    AudioChunk(FloatArray(4_800) { .1f })
                }
                2 -> {
                    timingRequested.countDown()
                    check(releaseTiming.await(10, TimeUnit.SECONDS))
                    AudioChunk(FloatArray(0), chunkIndex = 1, wordTimestamps = listOf(WordTimestamp("hello", 0, 5, 0f, .2f)))
                }
                else -> {
                    check(releaseFinish.await(10, TimeUnit.SECONDS))
                    null
                }
            }
            override fun pushText(text: String) {
                check(text == "hello.")
                inputReady.countDown()
            }
            override fun finishInput() = Unit
            override fun cancel() {
                releaseTiming.countDown()
                releaseFinish.countDown()
            }
            override fun close() = Unit
        }
        val task = object : MediaPipeSpeechTask {
            override fun voiceIds() = setOf("azelma")
            override fun openStream(text: String, voiceId: String) = stream
            override fun openIncrementalStream(voiceId: String) = stream
            override fun cancel() = stream.cancel()
            override fun close() = Unit
        }
        val engine = MediaPipeVoicePhraseEngine(task, AutoCloseable {}, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, 1f, "azelma", supportsIncrementalInput = incremental)
        val observer = object : VoicePlaybackMeasurementObserver {
            override fun pcmQueued() {
                queuedPackets.incrementAndGet()
            }
        }
        withStreamingOutput(false, VoicePauseDuration.NATURAL, engine, observer) { output ->
            PausePcmTrack.presentedLimit.set(1_200)
            output.bindTimedSpokenRange { _, _, range, timing ->
                timings += range to timing
                if (!range.isEmpty()) caption.countDown()
            }
            try {
                output.speakWithFailure("hello.", KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
                awaitMain(timingRequested)
                assertEquals(0L, timingRequested.count)
                assertEquals("Caption metadata must never hold ready PCM", 1, queuedPackets.get())
                assertTrue("The audio worker must write PCM while the timestamp read is blocked", awaitMainCondition { PausePcmTrack.writes.sumOf { it.size } == 4_800 })
                assertTrue(timings.none { !it.first.isEmpty() })
                releaseTiming.countDown()
                awaitMain(caption)
                assertEquals("Late metadata must produce a live caption while the native stream is still open", 0L, caption.count)
                val first = timings.first { !it.first.isEmpty() }
                assertEquals(0..4, first.first)
                assertEquals(0L, first.second.wordStartFrame)
                assertEquals(4_800L, first.second.wordEndFrame)
                assertEquals(VoiceWordCueProvenance.ESTIMATED, first.second.cueProvenance)
                assertTrue(first.second.presentedFrame in 1L until first.second.wordEndFrame)
                assertEquals(1L, finished.count)
            } finally {
                PausePcmTrack.presentedLimit.set(Int.MAX_VALUE)
                PausePcmTrack.routeClockStart.set(0)
                releaseTiming.countDown()
                releaseFinish.countDown()
            }
            awaitMain(finished, advancePlaybackClock = true)
            assertEquals(0L, finished.count)
            assertTrue("Playback failures: ${failures.map { it.code }}", failures.isEmpty())
            assertEquals(4_800, PausePcmTrack.writes.sumOf { it.size })
        }
    }

    private fun assertCaptionBeforeWordCompletes(requiresKokoroAssets: Boolean, pause: VoicePauseDuration) {
        val caption = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        val release = CountDownLatch(1)
        val releaseFinish = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val timings = CopyOnWriteArrayList<Pair<IntRange, VoiceCaptionTiming>>()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val returned = AtomicBoolean()
        val completed = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                try {
                    emit(VoicePcmChunk(FloatArray(4_800) { .1f }, wordCues = listOf(VoiceWordCue(0, 5, 0, 7_200))))
                    check(release.await(5, TimeUnit.SECONDS))
                    emit(VoicePcmChunk(FloatArray(2_400) { .1f }))
                    check(releaseFinish.await(5, TimeUnit.SECONDS))
                } finally {
                    returned.set(true)
                }
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        withStreamingOutput(requiresKokoroAssets, pause, engine) { output ->
            output.bindTimedSpokenRange { _, _, range, timing ->
                timings += range to timing
                if (!range.isEmpty()) {
                    caption.countDown()
                } else {
                    cleared.countDown()
                }
            }
            try {
                output.speakWithFailure("hello.", KokoroVoice.HEART, {
                    completed.set(true)
                    finished.countDown()
                }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
                awaitMain(caption)
                assertEquals("The first audible word must have a caption before its future end arrives", 0L, caption.count)
                assertFalse(returned.get())
                assertTrue(failures.isEmpty())
                val first = timings.first()
                assertEquals(0..4, first.first)
                assertEquals(0L, first.second.wordStartFrame)
                assertEquals(if (pause == VoicePauseDuration.NATURAL) 7_200L else 4_800L, first.second.wordEndFrame)
                assertTrue(first.second.presentedFrame > 0)
                // The first caption may be delivered after the first 2400-frame queue
                // slice, before the worker writes the rest of this known 4800-frame chunk.
                assertTrue(PausePcmTrack.writes.sumOf { it.size } in 1..4_800)
                assertTrue(
                    "The first chunk must drain while the producer holds the tail",
                    awaitMainCondition {
                        output.synthesisFeedback.value.bufferState == "refilling" && PausePcmTrack.writes.sumOf { it.size } == 4_800
                    }
                )
                release.countDown()
                awaitMain(cleared, advancePlaybackClock = true)
                assertEquals(0L, cleared.count)
                assertFalse(returned.get())
                val final = timings.first { it.first.isEmpty() }.second
                assertEquals(7_200L, final.wordStartFrame)
                assertEquals(7_200L, final.wordEndFrame)
                assertEquals(7_200, PausePcmTrack.writes.sumOf { it.size })
                assertEquals(300L, output.synthesisFeedback.value.generatedAudioMs)
                assertTrue(timings.filter { !it.first.isEmpty() }.all { it.first == 0..4 && it.second.wordStartFrame == 0L })
                assertTrue(timings.dropWhile { !it.first.isEmpty() }.all { it.first.isEmpty() })
            } finally {
                release.countDown()
                releaseFinish.countDown()
            }
            awaitMain(finished)
            assertTrue(completed.get())
            assertTrue(failures.isEmpty())
        }
    }

    private fun assertTrimmedTailDuringRefill(requiresKokoroAssets: Boolean, pause: VoicePauseDuration, pauseForFocus: Boolean) {
        val quietFrames = VOICE_PCM_SAMPLE_RATE * requireNotNull(pause.maxQuietMs) / 1_000
        val retainedFrames = 2_400 + quietFrames
        val provenance = if (requiresKokoroAssets) VoiceWordCueProvenance.NATIVE_DURATION else VoiceWordCueProvenance.ESTIMATED
        val releaseTail = CountDownLatch(1)
        val tailAccepted = CountDownLatch(1)
        val releaseFinish = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val timings = CopyOnWriteArrayList<Pair<IntRange, VoiceCaptionTiming>>()
        val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
        val returned = AtomicBoolean()
        val completed = AtomicBoolean()
        val engine = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                try {
                    emit(
                        VoicePcmChunk(
                            FloatArray(2_400) { .1f } + FloatArray(quietFrames),
                            wordCues = listOf(VoiceWordCue(0, 5, 0, retainedFrames + 1_000L, provenance))
                        )
                    )
                    check(releaseTail.await(10, TimeUnit.SECONDS))
                    emit(VoicePcmChunk(FloatArray(1_000)))
                    tailAccepted.countDown()
                    check(releaseFinish.await(10, TimeUnit.SECONDS))
                } finally {
                    returned.set(true)
                }
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        withStreamingOutput(requiresKokoroAssets, pause, engine) { output ->
            output.bindTimedSpokenRange { _, _, range, timing ->
                timings += range to timing
                if (range.isEmpty()) cleared.countDown()
            }
            try {
                output.speakWithFailure("hello.", KokoroVoice.HEART, {
                    completed.set(true)
                    finished.countDown()
                }, { failure, _ ->
                    failures += failure
                    finished.countDown()
                })
                assertTrue(
                    "The actual output worker must drain all retained PCM and enter refill pause",
                    awaitMainCondition {
                        output.synthesisFeedback.value.bufferState == "refilling" &&
                            PausePcmTrack.writes.sumOf { it.size } == retainedFrames &&
                            timings.isNotEmpty()
                    }
                )
                assertEquals(1L, cleared.count)
                assertEquals(0..4, timings.last().first)
                assertFalse(returned.get())
                val context = ApplicationProvider.getApplicationContext<Context>()
                val focus = if (pauseForFocus) {
                    requireNotNull(shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java))).lastAudioFocusRequest.listener)
                } else {
                    null
                }
                focus?.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                releaseTail.countDown()
                awaitMain(tailAccepted)
                assertEquals(0L, tailAccepted.count)
                if (focus != null) {
                    val polls = PausePcmTrack.headReads.get()
                    assertTrue(awaitMainCondition { PausePcmTrack.headReads.get() >= polls + 3 })
                    assertEquals("Explicit focus pause must retain the current word", 1L, cleared.count)
                    assertEquals(0..4, timings.last().first)
                    focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                }
                awaitMain(cleared)
                assertEquals("Zero retained PCM must finalize the word while the producer remains open", 0L, cleared.count)
                assertFalse(returned.get())
                assertFalse(completed.get())
                assertTrue(failures.isEmpty())
                val final = timings.first { it.first.isEmpty() }.second
                assertEquals(retainedFrames.toLong(), final.wordStartFrame)
                assertEquals(retainedFrames.toLong(), final.wordEndFrame)
                assertEquals(retainedFrames.toLong(), final.presentedFrame)
                assertEquals(provenance, final.cueProvenance)
                assertFalse(final.playing)
                assertEquals(retainedFrames, PausePcmTrack.writes.sumOf { it.size })
                assertEquals(retainedFrames * 1_000L / VOICE_PCM_SAMPLE_RATE, output.synthesisFeedback.value.generatedAudioMs)
                val polls = PausePcmTrack.headReads.get()
                assertTrue(awaitMainCondition { PausePcmTrack.headReads.get() >= polls + 3 })
                assertEquals(1, timings.count { it.first.isEmpty() })
            } finally {
                releaseTail.countDown()
                releaseFinish.countDown()
            }
            awaitMain(finished)
            assertTrue(completed.get())
            assertTrue(failures.isEmpty())
        }
    }

    @Test
    @Config(shadows = [PausePcmTrack::class])
    fun aLateProviderFinishAllowsTheLastPcmToFlushButStillTimesOutAStuckEngine() {
        for (stuck in listOf(false, true)) {
            val flushing = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(1)
            val failures = CopyOnWriteArrayList<VoicePlaybackFailure>()
            val engine = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val supportsIncrementalInput = true
                override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    check(nextText() == "hello. ")
                    check(emit(VoicePcmChunk(FloatArray(4_800) { .1f })))
                    check(nextText() == null)
                    flushing.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    if (!stuck) emit(VoicePcmChunk(FloatArray(2_400) { .2f }))
                }
                override fun resetCancellation() = Unit
                override fun cancel() = release.countDown()
                override fun close() = Unit
            }
            withStreamingOutput(false, VoicePauseDuration.NATURAL, engine) { output ->
                val reply = requireNotNull(
                    output.openReplyWithFailure(KokoroVoice.HEART, { finished.countDown() }, { failure, _ ->
                        failures += failure
                        finished.countDown()
                    })
                )
                try {
                    reply.enqueue("hello. ")
                    assertTrue(awaitMainCondition { output.synthesisFeedback.value.bufferState == "refilling" })
                    val main = shadowOf(Looper.getMainLooper())
                    main.idleFor(VoicePlaybackDeadlines.SYNTHESIS_MS + 1_000, TimeUnit.MILLISECONDS)
                    assertEquals(1L, finished.count)
                    reply.finish()
                    assertTrue(flushing.await(3, TimeUnit.SECONDS))
                    main.idleFor(1_000, TimeUnit.MILLISECONDS)
                    assertEquals("Provider wait must not expire the engine flush", 1L, finished.count)
                    if (stuck) main.idleFor(VoicePlaybackDeadlines.SYNTHESIS_MS, TimeUnit.MILLISECONDS)
                } finally {
                    release.countDown()
                }
                awaitMain(finished, advancePlaybackClock = true)
                assertEquals(0L, finished.count)
                assertEquals(if (stuck) listOf("TIMEOUT") else emptyList(), failures.map { it.code })
                assertEquals(if (stuck) 4_800 else 7_200, PausePcmTrack.writes.sumOf { it.size })
            }
        }
    }

    private fun withStreamingOutput(
        requiresKokoroAssets: Boolean,
        pause: VoicePauseDuration,
        engine: VoicePhraseEngine,
        observer: VoicePlaybackMeasurementObserver? = null,
        beforeCreate: () -> Unit = {},
        onCancelPending: () -> Unit = {},
        backend: VoiceSpeechBackend = if (requiresKokoroAssets) VoiceSpeechBackend.GATEWAY_CUDA else VoiceSpeechBackend.PHONON_CPU,
        reportsReady: Boolean = true,
        hasAcousticWordTiming: Boolean = false,
        run: (KokoroVoiceOutput) -> Unit
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java))).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val directory = Files.createTempDirectory("streaming-pause-test").toFile()
        File(directory, KokoroVoice.HEART.lexicon).writeText(
            listOf("here", "the", "you", "hello", "word", "voice", "answer", "this", "that", "read", "hush").joinToString("\n") { "$it HH" }
        )
        val models = mockk<LocalVoiceModelStore>()
        every { models.acquireUse() } returns true
        every { models.releaseUse() } returns Unit
        every { models.modelDirectory() } returns directory
        val needsAssets = requiresKokoroAssets
        val acousticWordTiming = hasAcousticWordTiming
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "streaming-pause-test-$requiresKokoroAssets"
            override val requiresKokoroAssets = needsAssets
            override fun isReady() = reportsReady
            override val selectedBackend = backend
            override val hasAcousticWordTiming = acousticWordTiming
            override fun cancelPending() = onCancelPending()
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
                beforeCreate()
                return engine
            }
        }
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f }, measurements = observer)
        PausePcmTrack.writes.clear()
        PausePcmTrack.headReads.set(0)
        PausePcmTrack.presentedLimit.set(Int.MAX_VALUE)
        PausePcmTrack.routeClockStart.set(0)
        PausePcmTrack.writeLimit.set(Int.MAX_VALUE)
        try {
            output.configureEngine(factory)
            output.configurePacing(pause, VoicePerformanceMode.FAST)
            run(output)
            if (!requiresKokoroAssets) verify { models wasNot Called }
        } finally {
            output.close()
            output.awaitClosed(1_000)
            ShadowAudioTrack.resetTest()
            PausePcmTrack.writes.clear()
            PausePcmTrack.headReads.set(0)
            PausePcmTrack.presentedLimit.set(Int.MAX_VALUE)
            PausePcmTrack.routeClockStart.set(0)
            PausePcmTrack.writeLimit.set(Int.MAX_VALUE)
            directory.deleteRecursively()
        }
    }

    /** Captures accepted writes from the actual output queue; it does not model physical audio. */
    @Implements(AudioTrack::class)
    class PausePcmTrack : ShadowAudioTrack() {
        private var frames = 0

        @Implementation fun write(samples: FloatArray, offset: Int, size: Int, mode: Int): Int {
            require(offset >= 0 && size > 0 && offset <= samples.size - size)
            val accepted = minOf(size, (writeLimit.get() - frames).coerceAtLeast(0))
            if (accepted == 0) return 0
            writes += samples.copyOfRange(offset, offset + accepted)
            frames += accepted
            return accepted
        }

        @Implementation override fun getPlaybackHeadPosition(): Int {
            headReads.incrementAndGet()
            return minOf(frames, presentedLimit.get(), routeFrames(System.nanoTime()) ?: Int.MAX_VALUE)
        }

        @Implementation fun getBufferCapacityInFrames(): Int = 2_400

        @Implementation fun setBufferSizeInFrames(size: Int): Int = size

        @Implementation fun setStartThresholdInFrames(size: Int): Int = size

        @Implementation fun getUnderrunCount(): Int = 0

        @Implementation fun getTimestamp(timestamp: AudioTimestamp): Boolean {
            val now = System.nanoTime()
            val presented = routeFrames(now)?.takeIf { it in 1..frames } ?: return false
            timestamp.framePosition = presented.toLong()
            timestamp.nanoTime = now
            return true
        }

        private fun routeFrames(now: Long): Int? = routeClockStart.get().takeIf { it > 0 }
            ?.let { ((now - it) * VOICE_PCM_SAMPLE_RATE / 1_000_000_000L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() }

        companion object {
            val writes = CopyOnWriteArrayList<FloatArray>()
            val headReads = AtomicInteger()
            val presentedLimit = AtomicInteger(Int.MAX_VALUE)

            /** Zero keeps the ordinary route without platform timestamps. */
            val routeClockStart = java.util.concurrent.atomic.AtomicLong()
            val writeLimit = AtomicInteger(Int.MAX_VALUE)
        }
    }

    /** A full software queue can block its producer while the actual writer gets zero capacity. */
    @Implements(AudioTrack::class)
    class BackpressurePcmTrack : ShadowAudioTrack() {
        private var frames = 0

        @Implementation fun write(samples: FloatArray, offset: Int, size: Int, mode: Int): Int {
            require(offset >= 0 && size > 0 && offset <= samples.size - size)
            if (!allowWrites.get()) {
                blockedWrites.incrementAndGet()
                return 0
            }
            PausePcmTrack.writes += samples.copyOfRange(offset, offset + size)
            frames += size
            return size
        }

        @Implementation override fun getPlaybackHeadPosition(): Int = frames

        @Implementation fun getBufferCapacityInFrames(): Int = 2_400

        @Implementation fun setBufferSizeInFrames(size: Int): Int = size

        @Implementation fun setStartThresholdInFrames(size: Int): Int = size

        @Implementation fun getUnderrunCount(): Int = 0

        @Implementation fun getTimestamp(timestamp: AudioTimestamp): Boolean = false

        companion object {
            val allowWrites = AtomicBoolean(true)
            val blockedWrites = AtomicInteger()
        }
    }

    private fun awaitMainCondition(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    private fun awaitMain(latch: CountDownLatch, advancePlaybackClock: Boolean = false) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            // The playback worker measures its refill deadline on Android's clock. A paused looper keeps that clock still.
            if (advancePlaybackClock) ShadowSystemClock.advanceBy(10, TimeUnit.MILLISECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            latch.await(10, TimeUnit.MILLISECONDS)
        }
    }
}
