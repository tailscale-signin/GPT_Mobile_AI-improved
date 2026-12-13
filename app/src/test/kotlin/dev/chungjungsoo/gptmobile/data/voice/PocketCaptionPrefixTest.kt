package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** These tests exercise stream/ownership contracts; native acoustic accuracy is tested separately. */
class PocketCaptionPrefixTest {
    @Test fun cueLessPartialPcmUsesAnOpenEndpointBeforeSynthesisFinishes() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val source = "Café one two three four five six seven eight nine"
        val pcm = FloatArray(6_000) { it / 6_000f }
        val capture = capture(windows, sealed = true)
        capture.appendText(source)
        capture.accept(VoicePcmChunk(pcm))
        val first = windows.single()
        assertTrue(first.openPrefix)
        assertFalse(first.finalSource)
        assertEquals("Café one two three four five six seven", first.text)
        assertEquals(0, first.startByte)
        assertEquals(0L, first.startFrame)
        assertArrayEquals(pcm, first.samples, 0f)
        capture.close()
        windows.forEach { capture.releasedPrefix() }
        assertArrayEquals(pcm, first.samples, 0f)
    }

    @Test fun rejectedShortPrefixUsesOnlyNewRealAudioWithoutMovingTheRegularPoll() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val capture = capture(windows, sealed = true)
        capture.appendText("le café chaud est prêt ce matin")
        val pcm = FloatArray(30_780) { it / 31_000f }
        capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 12_780)))
        capture.rejected(PocketCaptionStatus.BUFFERING, windows.last())
        capture.releasedPrefix()
        capture.accept(VoicePcmChunk(pcm.copyOfRange(12_780, 15_780)))
        assertEquals(1, windows.size)
        capture.accept(VoicePcmChunk(pcm.copyOfRange(15_780, 18_780)))
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        capture.accept(VoicePcmChunk(pcm.copyOfRange(18_780, 19_259)))
        assertEquals(2, windows.size)
        capture.accept(VoicePcmChunk(pcm.copyOfRange(19_259, 19_480)))
        assertArrayEquals(pcm.copyOf(19_260), windows.last().samples, 0f)
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        capture.accept(VoicePcmChunk(pcm.copyOfRange(19_480, 24_780)))
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        capture.accept(VoicePcmChunk(pcm.copyOfRange(24_780, 25_260)))
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        capture.accept(VoicePcmChunk(pcm.copyOfRange(25_260, 30_780)))
        assertEquals(listOf(12_780L, 18_780L, 19_260L, 24_780L, 25_260L, 30_780L), windows.map { it.endFrame })
        assertTrue(windows.all { it.openPrefix && !it.finalSource && it.startFrame == 0L && it.startByte == 0 })
        capture.releasedPrefix()
        capture.close()
    }

    @Test fun retryWaitsForBusyRetirementSkipsStaleAndLateWindowsAndNeverReplaysAnIntermediateCrop() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val capture = capture(windows, sealed = true)
        capture.appendText("one two three four")
        fun emit(count: Int) = capture.accept(VoicePcmChunk(FloatArray(count)))
        emit(6_000)
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.single())
        emit(480)
        assertEquals(1, windows.size)
        capture.releasedPrefix()
        assertEquals(6_480L, windows.last().endFrame)
        emit(1)
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        assertEquals(2, windows.size)
        emit(5_519)
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.first())
        capture.releasedPrefix()
        emit(480)
        assertEquals(3, windows.size)
        emit(5_520)
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        emit(480)
        capture.releasedPrefix()
        emit(1)
        assertEquals(5, windows.size)
        emit(29_519)
        capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.last())
        capture.releasedPrefix()
        emit(480)
        assertEquals(48_000L, windows.last().endFrame)
        assertEquals(listOf(6_000L, 6_480L, 12_000L, 18_000L, 18_480L, 48_000L), windows.map { it.endFrame })
        capture.close()
    }

    @Test fun busyWorkerRetirementRetriesOneEncoderFrameWithoutAnotherPcmCallback() {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val observed = LinkedBlockingQueue<FloatArray>()
        val submitted = LinkedBlockingQueue<PocketCaptionWindow>()
        val retired = LinkedBlockingQueue<Long>()
        val failures = LinkedBlockingQueue<Throwable>()
        val calls = AtomicInteger()
        val pcm = FloatArray(12_000) { (it + 1) / 12_001f }
        val aligner = prefixEngine { _, samples, checkActive ->
            observed.add(samples.copyOf())
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                check(finish.await(3, TimeUnit.SECONDS))
            }
            checkActive()
            PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)
        }
        PocketCaptionWorker({ aligner }, failures::add).use { worker ->
            lateinit var capture: PocketCaptionCapture
            capture = PocketCaptionCapture(
                false,
                { _, _, _, _, _, _ -> error("Prefix capture must own the request") },
                { failures.add(IllegalStateException(it.name)) },
                submitPrefix = { window ->
                    submitted.add(window)
                    worker.submit(
                        PocketCaptionWorker.Request(
                            window.text, "en-US", window.samples, {},
                            { result, _ -> capture.rejected(result.status, window) },
                            { failures.add(IllegalStateException("Unexpected discard")) },
                            sourceOwner = capture,
                            openPrefix = true,
                            released = {
                                runCatching { capture.releasedPrefix() }.onFailure(failures::add)
                                retired.add(window.endFrame)
                            }
                        )
                    )
                },
                sourceSealed = true
            )
            try {
                capture.appendText("one two three four")
                capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 6_000)))
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                // More than one frame arrives while native work is busy. Only the
                // first 20 ms may enter the retry, without another producer callback.
                capture.accept(VoicePcmChunk(pcm.copyOfRange(6_000, 7_000)))
                assertEquals(1, submitted.size)
                finish.countDown()
                assertEquals(6_000L, retired.poll(3, TimeUnit.SECONDS))
                assertEquals(6_480L, retired.poll(3, TimeUnit.SECONDS))
                assertEquals(2, submitted.size)
                assertEquals(2, calls.get())
                assertArrayEquals(pcm.copyOf(6_000), observed.poll(3, TimeUnit.SECONDS), 0f)
                assertArrayEquals(pcm.copyOf(6_480), observed.poll(3, TimeUnit.SECONDS), 0f)
                assertEquals(0, worker.snapshot().pendingWindows)
                capture.accept(VoicePcmChunk(pcm.copyOfRange(7_000, 12_000)))
                assertEquals(12_000L, retired.poll(3, TimeUnit.SECONDS))
                assertArrayEquals(pcm, observed.poll(3, TimeUnit.SECONDS), 0f)
                assertEquals(listOf(6_000L, 6_480L, 12_000L), submitted.map { it.endFrame })
                assertTrue(submitted.all { it.startByte == 0 && it.startFrame == 0L && it.samples.all { sample -> sample == 0f } })
                assertTrue(failures.isEmpty())
            } finally {
                capture.close()
                finish.countDown()
            }
        }
    }

    @Test fun closedOrCancelledWorkerRetiresTheDelayedRetryWithoutNativeReplay() {
        for (closeWorker in listOf(true, false)) {
            val entered = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val firstRetired = CountDownLatch(1)
            val retryRetired = CountDownLatch(1)
            val live = AtomicBoolean(true)
            val calls = AtomicInteger()
            val discarded = AtomicInteger()
            val failures = LinkedBlockingQueue<Throwable>()
            val submitted = LinkedBlockingQueue<PocketCaptionWindow>()
            val aligner = prefixEngine { _, _, checkActive ->
                calls.incrementAndGet()
                entered.countDown()
                check(finish.await(3, TimeUnit.SECONDS))
                checkActive()
                PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)
            }
            PocketCaptionWorker({ aligner }, failures::add).use { worker ->
                lateinit var capture: PocketCaptionCapture
                capture = PocketCaptionCapture(
                    false,
                    { _, _, _, _, _, _ -> error("Prefix capture must own the request") },
                    { failures.add(IllegalStateException(it.name)) },
                    submitPrefix = { window ->
                        submitted.add(window)
                        worker.submit(
                            PocketCaptionWorker.Request(
                                window.text, "en-US", window.samples,
                                { if (!live.get()) throw java.util.concurrent.CancellationException("Reply retired") },
                                { result, _ -> capture.rejected(result.status, window) },
                                { discarded.incrementAndGet() },
                                sourceOwner = capture,
                                openPrefix = true,
                                released = {
                                    if (window.endFrame == 6_000L) {
                                        // Delay the capture notification until teardown has
                                        // won the race, without retaining worker-owned PCM.
                                        firstRetired.countDown()
                                    } else {
                                        runCatching { capture.releasedPrefix() }.onFailure(failures::add)
                                        retryRetired.countDown()
                                    }
                                }
                            )
                        )
                    },
                    sourceSealed = true
                )
                try {
                    capture.appendText("one two three four")
                    capture.accept(VoicePcmChunk(FloatArray(6_000) { .25f }))
                    assertTrue(entered.await(3, TimeUnit.SECONDS))
                    capture.accept(VoicePcmChunk(FloatArray(480) { .5f }))
                    finish.countDown()
                    assertTrue(firstRetired.await(3, TimeUnit.SECONDS))
                    if (closeWorker) {
                        worker.close()
                    } else {
                        live.set(false)
                        worker.cancel()
                    }
                    capture.releasedPrefix()
                    assertTrue(retryRetired.await(3, TimeUnit.SECONDS))
                    assertEquals(listOf(6_000L, 6_480L), submitted.map { it.endFrame })
                    assertEquals(1, calls.get())
                    assertEquals(if (closeWorker) 1 else 0, discarded.get())
                    assertTrue(submitted.all { it.samples.all { sample -> sample == 0f } })
                    assertTrue(failures.isEmpty())
                } finally {
                    capture.close()
                    finish.countDown()
                }
            }
        }
    }

    @Test fun retiredCaptureNeverSchedulesAnotherIntermediateRetry() {
        for (finishSource in listOf(false, true)) {
            val windows = mutableListOf<PocketCaptionWindow>()
            val capture = capture(windows, sealed = true)
            capture.appendText("one two three four")
            capture.accept(VoicePcmChunk(FloatArray(6_000)))
            capture.accept(VoicePcmChunk(FloatArray(480)))
            capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION, windows.first())
            if (finishSource) capture.finish(sourceComplete = true) else capture.close()
            val scheduled = windows.size
            repeat(scheduled) { capture.releasedPrefix() }
            assertEquals(scheduled, windows.size)
            capture.close()
            capture.accept(VoicePcmChunk(FloatArray(6_000)))
            assertEquals(scheduled, windows.size)
        }
    }

    @Test fun sourceDeltasCannotPublishHalfAUnicodeWordOrPretendTheSourceEnded() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val capture = capture(windows)
        capture.appendText("Ca")
        capture.accept(VoicePcmChunk(FloatArray(6_000)))
        assertTrue(windows.isEmpty())
        capture.appendText("fé pr")
        capture.accept(VoicePcmChunk(FloatArray(6_000)))
        assertEquals("Café", windows.single().text)
        assertFalse(windows.single().finalSource)
        capture.appendText("êt")
        capture.finish(sourceComplete = false)
        assertEquals("Café", windows.last().text)
        assertTrue(windows.none { it.finalSource })
        capture.close()
        windows.forEach { capture.releasedPrefix() }
    }

    @Test fun onlyARealAcceptedWordAdvancesSourceAndPcmWhileSdkEstimatesCannot() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val capture = capture(windows, sealed = true)
        capture.appendText("one two three four five six seven eight nine")
        val pcm = FloatArray(30_000) { it / 30_000f }
        capture.accept(
            VoicePcmChunk(
                pcm,
                wordCues = listOf(VoiceWordCue(34, 39, 2_000, 4_000, VoiceWordCueProvenance.ESTIMATED))
            )
        )
        val first = windows.single()
        assertEquals("one two three four five six seven eight", first.text)
        capture.aligned(first, listOf(VoiceWordCue(0, 3, 6_000, 9_000, VoiceWordCueProvenance.ESTIMATED)))
        assertEquals(1, windows.size)
        capture.aligned(first, listOf(VoiceWordCue(4, 7, 12_000, 15_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)))
        val next = windows.last()
        assertEquals("two three four five six seven eight nine", next.text)
        assertEquals(4, next.startByte)
        assertEquals(6_000L, next.startFrame)
        assertEquals(6_000, next.leadingContextFrames)
        assertArrayEquals(pcm.copyOfRange(6_000, 30_000), next.samples, 0f)
        capture.close()
        windows.forEach { capture.releasedPrefix() }
    }

    @Test fun finishedCaptureRetainsOnlyItsBoundedRingUntilContinuationRequestsRetire() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val capture = capture(windows, sealed = true)
        capture.appendText("one two three four five six seven eight nine ten")
        capture.accept(VoicePcmChunk(FloatArray(48_000) { .25f }))
        capture.finish(sourceComplete = true)
        capture.close()
        assertFalse(windows.last().finalSource)
        capture.aligned(windows.first(), listOf(VoiceWordCue(28, 33, 30_000, 32_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)))
        val continuation = windows.last()
        assertEquals("seven eight nine ten", continuation.text)
        assertEquals(28, continuation.startByte)
        assertTrue(continuation.finalSource)
        assertTrue(continuation.samples.all { it == .25f })
        windows.toList().forEach { capture.releasedPrefix() }
        val size = windows.size
        capture.accept(VoicePcmChunk(FloatArray(6_000)))
        assertEquals(size, windows.size)
    }

    @Test fun losingTheSixSecondAcousticAnchorCannotInventAReplacementSourceOffset() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val failures = mutableListOf<PocketCaptionStatus>()
        val capture = capture(windows, sealed = true, unavailable = failures::add)
        capture.appendText("one two three four five six seven eight nine ten")
        capture.accept(VoicePcmChunk(FloatArray(144_001)))
        assertTrue(windows.isEmpty())
        assertEquals(listOf(PocketCaptionStatus.AUDIO_LIMIT), failures)
        capture.close()
        val next = capture(windows, sealed = true)
        next.appendText("a new exact phrase")
        next.accept(VoicePcmChunk(FloatArray(6_000)))
        assertEquals(0L, windows.single().startFrame)
        assertEquals(0, windows.single().startByte)
        assertEquals("a new exact phrase", windows.single().text)
        next.close()
        next.releasedPrefix()
    }

    @Test fun lostAnchorMayUseSdkHintsOnlyToRequestNewAcousticEvidence() {
        val prefixes = mutableListOf<PocketCaptionWindow>()
        val searches = mutableListOf<PocketCaptionWindow>()
        val source = "one two three four five six seven eight nine ten"
        val capture = PocketCaptionCapture(
            true,
            { _, _, _, _, _, _ -> error("Known neighborhood is required") },
            { error(it.name) },
            acousticContextFrames = 6_000,
            submitNeighborhood = searches::add,
            submitPrefix = prefixes::add,
            sourceSealed = true
        )
        capture.appendText(source)
        val hints = listOf("five", "six", "seven", "eight").mapIndexed { index, word ->
            val byte = source.substringBefore(word).toByteArray().size
            VoiceWordCue(byte, byte + word.length, 60_000L + index * 8_000, 68_000L + index * 8_000, VoiceWordCueProvenance.ESTIMATED)
        }
        capture.accept(VoicePcmChunk(FloatArray(150_000) { .25f }, wordCues = hints))
        assertTrue(prefixes.isEmpty())
        val search = searches.single()
        assertFalse(search.openPrefix)
        assertNotNull(search.neighborhood)
        capture.aligned(search, listOf(hints.first()))
        assertTrue(prefixes.isEmpty())
        val measured = hints.first().copy(startFrame = 62_000, endFrame = 66_000, provenance = VoiceWordCueProvenance.FORCED_ALIGNMENT)
        capture.aligned(search, listOf(measured))
        assertEquals(56_000L, prefixes.single().startFrame)
        assertEquals(measured.startByte, prefixes.single().startByte)
        assertTrue(prefixes.single().openPrefix)
        capture.close()
        (searches + prefixes).forEach { capture.releasedPrefix() }
    }

    @Test fun prefixWorkerOwnsOneActiveAndOneCoalescedPendingRequestAndReleasesEveryCopy() {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val completed = LinkedBlockingQueue<String>()
        val calls = AtomicInteger()
        val released = AtomicInteger()
        val dropped = AtomicInteger()
        val owner = Any()
        val copies = List(3) { FloatArray(6_000) { .25f } }
        val aligner = prefixEngine { text, _, checkActive ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                assertTrue(finish.await(3, TimeUnit.SECONDS))
            }
            checkActive()
            completed.add(text)
            PocketCaptionAlignment(PocketCaptionStatus.BUFFERING)
        }
        PocketCaptionWorker({ aligner }, { throw it }, maxPendingWindows = 3).use { worker ->
            fun submit(index: Int) = worker.submit(
                PocketCaptionWorker.Request(
                    "source$index", "en-US", copies[index], {}, { _, _ -> }, { dropped.incrementAndGet() },
                    sourceOwner = owner, openPrefix = true, released = { released.incrementAndGet() }
                )
            )
            submit(0)
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            submit(1)
            submit(2)
            assertEquals(1, worker.snapshot().pendingWindows)
            assertTrue(worker.snapshot().modelResident)
            assertTrue(copies[1].all { it == 0f })
            finish.countDown()
            assertEquals("source0", completed.poll(3, TimeUnit.SECONDS))
            assertEquals("source2", completed.poll(3, TimeUnit.SECONDS))
        }
        assertEquals(3, released.get())
        assertEquals(0, dropped.get())
        assertTrue(copies.all { pcm -> pcm.all { it == 0f } })
    }

    @Test fun softQueueLeadDeadlineSuppressesLateWorkWithoutDerivingCueCoordinates() {
        val now = AtomicLong()
        val discarded = CountDownLatch(1)
        val publications = AtomicInteger()
        val aligner = prefixEngine { _, _, checkActive ->
            now.set(2_000_000_000)
            checkActive()
            PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
        }
        PocketCaptionWorker({ aligner }, { throw it }, now::get).use { worker ->
            worker.updatePlayback(VoiceCaptionPlaybackState(500, 250, false, presentedFrame = 999_000, observedAtNanos = 0, acceptedFrame = 1_011_000))
            worker.submit(
                PocketCaptionWorker.Request(
                    "hello",
                    "en-US",
                    FloatArray(6_000),
                    {},
                    { _, _ -> publications.incrementAndGet() },
                    { discarded.countDown() },
                    openPrefix = true
                )
            )
            assertTrue(discarded.await(3, TimeUnit.SECONDS))
            assertEquals(0, publications.get())
        }
    }

    @Test fun callbackFailureCannotDuplicateDeliveryLeakPcmOrRetireAHealthyNativeOwner() {
        val completions = AtomicInteger()
        val releases = AtomicInteger()
        val next = CountDownLatch(1)
        val opens = AtomicInteger()
        val firstReleased = CountDownLatch(1)
        val copies = List(2) { FloatArray(6_000) { .25f } }
        val aligner = prefixEngine { _, _, checkActive ->
            checkActive()
            PocketCaptionAlignment(PocketCaptionStatus.BUFFERING)
        }
        PocketCaptionWorker({
            opens.incrementAndGet()
            aligner
        }, { throw it }).use { worker ->
            worker.submit(
                PocketCaptionWorker.Request(
                    "first",
                    "en-US",
                    copies[0],
                    {},
                    { _, _ ->
                        completions.incrementAndGet()
                        error("controlled observer failure")
                    },
                    { error("a completed result cannot be discarded") },
                    openPrefix = true,
                    released = {
                        releases.incrementAndGet()
                        firstReleased.countDown()
                    }
                )
            )
            assertTrue(firstReleased.await(3, TimeUnit.SECONDS))
            worker.submit(
                PocketCaptionWorker.Request(
                    "second",
                    "en-US",
                    copies[1],
                    {},
                    { _, _ -> next.countDown() },
                    {},
                    openPrefix = true,
                    released = { releases.incrementAndGet() }
                )
            )
            assertTrue(next.await(3, TimeUnit.SECONDS))
        }
        assertEquals(1, completions.get())
        assertEquals(1, opens.get())
        assertEquals(2, releases.get())
        assertTrue(copies.all { pcm -> pcm.all { it == 0f } })
    }

    @Test fun actualWrapperUsesPrefixForCueLessAndSdkStreamsBeforeEndOfInput() {
        for (sdk in listOf(false, true)) {
            val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
            val source = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override val synthesisLanguageTag = "en-US"
                override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    val hints = if (sdk) listOf(VoiceWordCue(6, 11, 1, 2, VoiceWordCueProvenance.ESTIMATED)) else emptyList()
                    assertTrue(emit(VoicePcmChunk(FloatArray(12_000) { .25f }, wordCues = hints)))
                    assertNotNull(updates.poll(3, TimeUnit.SECONDS))
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            val native = prefixEngine { text, _, checkActive ->
                checkActive()
                assertEquals("hello later", text)
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(VoiceWordCue(0, 5, 1_000, 5_000, VoiceWordCueProvenance.FORCED_ALIGNMENT)))
            }
            PocketCaptionVoicePhraseEngine(source, { native }, sourceWordTiming = sdk, openPrefixAlignment = true).use { engine ->
                engine.setCaptionAlignmentEnabled(true)
                engine.streamCaptioned("hello later", 0, 1f, updates::add) { true }
            }
        }
    }

    private fun capture(
        windows: MutableList<PocketCaptionWindow>,
        sealed: Boolean = false,
        unavailable: (PocketCaptionStatus) -> Unit = { error(it.name) }
    ) = PocketCaptionCapture(
        false,
        { _, _, _, _, _, _ -> error("Complete-window fallback must not receive partial PCM") },
        unavailable,
        acousticContextFrames = 6_000,
        submitPrefix = windows::add,
        sourceSealed = sealed
    )

    private fun prefixEngine(block: (String, FloatArray, () -> Unit) -> PocketCaptionAlignment) = object : PocketCaptionAlignmentEngine {
        override val capabilities = setOf(PocketCaptionAlignmentCapability.COMPLETE_WINDOW, PocketCaptionAlignmentCapability.OPEN_PREFIX)
        override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Batch alignment is not prefix support")
        override fun alignPrefix(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, finalSource: Boolean, checkActive: () -> Unit) = block(text, samples, checkActive)
        override fun close() = Unit
    }
}
