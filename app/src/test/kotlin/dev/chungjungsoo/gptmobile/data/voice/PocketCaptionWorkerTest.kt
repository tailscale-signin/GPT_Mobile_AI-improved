package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background ownership and request policy with controlled, bounded native callbacks. */
class PocketCaptionWorkerTest {
    @Test
    fun terminalWindowRetriesOnceAfterSpeechReserveRecoversWithoutLosingItsAudio() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val calls = AtomicInteger()
        val discarded = AtomicInteger()
        val pcm = FloatArray(4_000) { .25f }
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    assertTrue(samples.all { it == .25f })
                    if (calls.incrementAndGet() == 1) {
                        entered.countDown()
                        check(cancelled.await(3, TimeUnit.SECONDS))
                        checkActive()
                    }
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }
                override fun cancel() {
                    cancelled.countDown()
                }
                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") })
        worker.use {
            it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
            it.submit(
                PocketCaptionWorker.Request("hello", "en-US", pcm, {}, { _, _ -> completed.countDown() }, { discarded.incrementAndGet() }, retryAfterSpeechYield = true)
            )
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            it.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
            assertFalse(completed.await(100, TimeUnit.MILLISECONDS))
            assertEquals(1, calls.get())
            assertTrue(pcm.all { value -> value == .25f })
            // Synthesis completion leaves no new packet to request the last words again.
            it.updatePlayback(VoiceCaptionPlaybackState(100, 400, false, replyPending = false))
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
            assertEquals(0, discarded.get())
        }
        assertTrue(pcm.all { it == 0f })
    }

    @Test
    fun terminalWindowCannotRetryIndefinitelyOrAheadOfFresherWork() {
        for (superseded in listOf(false, true)) {
            val entered = listOf(CountDownLatch(1), CountDownLatch(1))
            val cancelled = listOf(CountDownLatch(1), CountDownLatch(1))
            val discarded = CountDownLatch(1)
            val freshCompleted = CountDownLatch(1)
            val calls = AtomicInteger()
            val pcm = FloatArray(4_000) { .25f }
            val worker = PocketCaptionWorker({
                object : PocketCaptionAlignmentEngine {
                    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                        if (samples.first() == .5f) return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                        val index = calls.getAndIncrement()
                        check(index < 2) { "Terminal work exceeded its single retry" }
                        entered[index].countDown()
                        check(cancelled[index].await(3, TimeUnit.SECONDS))
                        checkActive()
                        error("Yielded native result escaped")
                    }
                    override fun cancel() {
                        cancelled.getOrNull(calls.get() - 1)?.countDown()
                    }
                    override fun close() = Unit
                }
            }, { error("Unexpected cleanup failure") })
            worker.use {
                it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
                it.submit(
                    PocketCaptionWorker.Request("hello", "en-US", pcm, {}, { _, _ -> error("Cancelled metadata escaped") }, { discarded.countDown() }, retryAfterSpeechYield = true)
                )
                assertTrue(entered[0].await(3, TimeUnit.SECONDS))
                if (superseded) it.submit(request(FloatArray(4_000) { .5f }) { freshCompleted.countDown() })
                it.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
                assertTrue(cancelled[0].await(3, TimeUnit.SECONDS))
                if (!superseded) {
                    it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
                    assertTrue(entered[1].await(3, TimeUnit.SECONDS))
                    it.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
                }
                assertTrue(discarded.await(3, TimeUnit.SECONDS))
                it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, false))
                if (superseded) assertTrue(freshCompleted.await(3, TimeUnit.SECONDS))
                assertEquals(if (superseded) 1 else 2, calls.get())
            }
            assertTrue(pcm.all { it == 0f })
        }
    }

    @Test
    fun samePlaybackBacklogRetainsACompletedColdLoadForTheNextWindow() {
        for (capacity in listOf(1, 3)) {
            val constructing = CountDownLatch(1)
            val returnFromNative = CountDownLatch(1)
            val yielded = CountDownLatch(1)
            val completed = CountDownLatch(capacity)
            val loads = AtomicInteger()
            val closes = AtomicInteger()
            val worker = PocketCaptionWorker({ checkActive ->
                PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.CONSTRUCTING) {
                    loads.incrementAndGet()
                    constructing.countDown()
                    check(returnFromNative.await(3, TimeUnit.SECONDS))
                    aligner(onClose = { closes.incrementAndGet() }) { PocketCaptionAlignment(PocketCaptionStatus.ALIGNED) }
                }
            }, { error("Unexpected cleanup failure") }, maxPendingWindows = capacity)
            try {
                worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
                worker.submit(request(discarded = { yielded.countDown() }) { error("Obsolete copied window unexpectedly aligned") })
                assertTrue(constructing.await(3, TimeUnit.SECONDS))
                worker.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
                repeat(capacity) { worker.submit(request { completed.countDown() }) }
                returnFromNative.countDown()
                assertTrue(yielded.await(3, TimeUnit.SECONDS))
                assertEquals("Yielding optional work must retain the successfully opened current owner", 0, closes.get())
                assertEquals(1, loads.get())
                assertFalse("Speech admission must still hold the next window", completed.await(100, TimeUnit.MILLISECONDS))
                worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
                assertTrue(completed.await(3, TimeUnit.SECONDS))
                assertEquals("Later copied windows must reuse the completed cold load", 1, loads.get())
            } finally {
                returnFromNative.countDown()
                worker.close()
            }
            assertEquals(1, closes.get())
        }
    }

    @Test
    fun knownSourceRequestPreservesItsMandatoryWordsAndNativeAdmissionGuard() {
        val completed = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val leaveNative = CountDownLatch(1)
        val neighborhood = PocketCaptionNeighborhood(6, 10)
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment =
                    error("Known source request must retain its neighborhood")

                override fun alignNeighborhood(
                    text: String,
                    samples: FloatArray,
                    languageTag: String?,
                    neighborhood: PocketCaptionNeighborhood,
                    checkActive: () -> Unit
                ): PocketCaptionAlignment {
                    assertEquals("avant mot après", text)
                    assertEquals("fr-FR", languageTag)
                    assertEquals(PocketCaptionNeighborhood(6, 10), neighborhood)
                    assertTrue("Actual native entry must still observe the worker guard", checkActive is PocketCaptionWorkGuard)
                    return PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.ALIGNING) {
                        entered.countDown()
                        check(leaveNative.await(3, TimeUnit.SECONDS))
                        PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                    }
                }

                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") })
        try {
            worker.submit(
                PocketCaptionWorker.Request(
                    "avant mot après",
                    "fr-FR",
                    FloatArray(24_000),
                    {},
                    { _, _ -> completed.countDown() },
                    { error("Unexpected discarded request") },
                    neighborhood = neighborhood
                )
            )
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertEquals(PocketCaptionWorkPhase.ALIGNING, worker.snapshot().phase)
            assertTrue(worker.snapshot().nativeInFlight)
            leaveNative.countDown()
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertFalse(worker.snapshot().nativeInFlight)
        } finally {
            leaveNative.countDown()
            worker.close()
        }
    }

    @Test
    fun idlePreparationCannotStartWhileAReplyIsWaitingForSpeech() {
        val opened = AtomicInteger()
        val worker = PocketCaptionWorker({
            opened.incrementAndGet()
            null
        }, { error("Unexpected cleanup failure") })
        worker.use {
            it.updatePlayback(VoiceCaptionPlaybackState(4_000, 900, false, replyPending = true))
            it.prewarm { true }
            assertEquals(PocketCaptionWorkPhase.IDLE, it.snapshot().phase)
            assertEquals(0, opened.get())
            assertEquals(0, it.snapshot().pendingWindows)
        }
    }

    @Test
    fun nativeEntryRechecksTheSpeechReserveAfterWaitingBehindAnotherCaptionOwner() {
        val queued = CountDownLatch(1)
        val discarded = CountDownLatch(1)
        val loads = AtomicInteger()
        val worker = PocketCaptionWorker({ checkActive ->
            queued.countDown()
            PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.CONSTRUCTING) {
                loads.incrementAndGet()
                aligner { PocketCaptionAlignment(PocketCaptionStatus.ALIGNED) }
            }
        }, { error("Unexpected cleanup failure") })
        worker.use {
            PocketCaptionNativeGate.exclusive {
                it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
                it.submit(request(discarded = { discarded.countDown() }) { error("Speech priority was lost at native entry") })
                assertTrue(queued.await(3, TimeUnit.SECONDS))
                assertEquals(PocketCaptionWorkPhase.QUEUED, it.snapshot().phase)
                it.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
            }
            assertTrue(discarded.await(3, TimeUnit.SECONDS))
            assertEquals(0, loads.get())
            assertFalse(it.snapshot().nativeInFlight)
        }
    }

    @Test
    fun cancellingAnUninterruptibleConstructorKeepsOwnershipUntilReturnAndRetiresBeforeTheNextReply() {
        val constructing = CountDownLatch(1)
        val returnFromNative = CountDownLatch(1)
        val retiring = CountDownLatch(1)
        val acknowledgeRetirement = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val loads = AtomicInteger()
        val closes = AtomicInteger()
        val released = AtomicInteger()
        val worker = PocketCaptionWorker({ checkActive ->
            val first = loads.get() == 0
            PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.CONSTRUCTING) {
                loads.incrementAndGet()
                if (first) {
                    constructing.countDown()
                    check(returnFromNative.await(5, TimeUnit.SECONDS))
                }
                // Deliberately model a legacy constructor which ignores cancellation and
                // returns a live owner. The worker must retire it before admitting its successor.
                aligner(onClose = {
                    closes.incrementAndGet()
                    if (first) {
                        retiring.countDown()
                        check(acknowledgeRetirement.await(5, TimeUnit.SECONDS))
                    }
                    released.incrementAndGet()
                }) { PocketCaptionAlignment(PocketCaptionStatus.ALIGNED) }
            }
        }, { error("Unexpected cleanup failure") })
        try {
            worker.prewarm { true }
            assertTrue(constructing.await(3, TimeUnit.SECONDS))
            assertEquals(PocketCaptionWorkPhase.CONSTRUCTING, worker.snapshot().phase)
            worker.beginPlayback()
            worker.submit(request { completed.countDown() })
            assertEquals(PocketCaptionWorkPhase.CANCELLATION_PENDING, worker.snapshot().phase)
            assertTrue(worker.snapshot().nativeInFlight)
            assertEquals(0, released.get())
            returnFromNative.countDown()
            assertTrue(retiring.await(3, TimeUnit.SECONDS))
            assertEquals(PocketCaptionWorkPhase.RETIRING, worker.snapshot().phase)
            assertFalse(worker.snapshot().nativeInFlight)
            assertEquals(1, loads.get())
            assertEquals(0, released.get())
            acknowledgeRetirement.countDown()
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertEquals(2, loads.get())
            assertEquals(1, released.get())
        } finally {
            returnFromNative.countDown()
            acknowledgeRetirement.countDown()
            worker.close()
        }
        assertEquals(2, closes.get())
        assertEquals(2, released.get())
        assertEquals(PocketCaptionWorkPhase.RETIRED, worker.snapshot().phase)
    }

    @Test
    fun contextualRequestRetainsItsExactFramePermissionsAcrossTheBackgroundBoundary() {
        val observed = java.util.concurrent.LinkedBlockingQueue<Pair<Int, Int>>()
        val completed = CountDownLatch(1)
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = error("Context must not be lost")
                override fun alignWindow(text: String, samples: FloatArray, languageTag: String?, leadingContextFrames: Int, trailingContextFrames: Int, checkActive: () -> Unit): PocketCaptionAlignment {
                    checkActive()
                    assertEquals("hello", text)
                    assertEquals("en-US", languageTag)
                    observed.add(leadingContextFrames to trailingContextFrames)
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }
                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") })
        worker.use {
            it.submit(
                PocketCaptionWorker.Request(
                    "hello",
                    "en-US",
                    FloatArray(24_000),
                    {},
                    { _, _ -> completed.countDown() },
                    { error("Request unexpectedly discarded") },
                    leadingContextFrames = 6_000,
                    trailingContextFrames = 4_800
                )
            )
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertEquals(6_000 to 4_800, observed.poll())
        }
    }

    @Test
    fun idlePrewarmOpensWithoutInferenceAndRetainsTheSessionForLiveSpeech() {
        val opened = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val opens = AtomicInteger()
        val calls = AtomicInteger()
        val worker = PocketCaptionWorker({
            opens.incrementAndGet()
            aligner {
                calls.incrementAndGet()
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }.also { opened.countDown() }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
        try {
            worker.updatePlayback(VoiceCaptionPlaybackState(0, 900, false, replyPending = false))
            worker.prewarm { true }
            assertTrue(opened.await(3, TimeUnit.SECONDS))
            assertEquals(0, calls.get())
            worker.prewarm { true }
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 900, true))
            worker.submit(request { completed.countDown() })
            assertTrue("Warm inference can run before synthesis finishes", completed.await(3, TimeUnit.SECONDS))
            assertEquals(1, opens.get())
            assertEquals(1, calls.get())
        } finally {
            worker.close()
        }
    }

    @Test
    fun expiredIdleAuthorizationCannotPublishOrPreventLaterRealAlignment() {
        val inspected = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val valid = AtomicBoolean(true)
        val attempts = AtomicInteger()
        val calls = AtomicInteger()
        val worker = PocketCaptionWorker({ checkActive ->
            if (attempts.incrementAndGet() == 1) {
                inspected.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                checkActive()
            }
            aligner {
                calls.incrementAndGet()
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
        try {
            worker.prewarm { false }
            assertEquals(0, attempts.get())
            worker.prewarm { valid.get() }
            assertTrue(inspected.await(3, TimeUnit.SECONDS))
            valid.set(false)
            worker.cancel()
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 900, false))
            worker.submit(request { completed.countDown() })
            release.countDown()
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
            worker.close()
        }
    }

    @Test
    fun optionalColdAllocationFailureDoesNotKillLaterAlignment() {
        val completed = CountDownLatch(2)
        val statuses = CopyOnWriteArrayList<PocketCaptionStatus>()
        val opens = AtomicInteger()
        val worker = PocketCaptionWorker({
            if (opens.incrementAndGet() == 1) throw OutOfMemoryError("Controlled allocation failure")
            aligner { PocketCaptionAlignment(PocketCaptionStatus.ALIGNED) }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
        try {
            worker.submit(
                request { result ->
                    statuses += result.status
                    completed.countDown()
                }
            )
            worker.submit(
                request { result ->
                    statuses += result.status
                    completed.countDown()
                }
            )
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(PocketCaptionStatus.MEMORY_NOT_ADMITTED, PocketCaptionStatus.ALIGNED), statuses)
        } finally {
            worker.close()
        }
    }

    @Test
    fun singleSlotEnglishWorkerKeepsEarlierWordsWhenSpeechReserveIsSufficient() {
        val constructing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(2)
        val inferred = CopyOnWriteArrayList<Float>()
        val discarded = AtomicInteger()
        val first = FloatArray(4_000) { 1f }
        val second = FloatArray(4_000) { 2f }
        val worker = PocketCaptionWorker({
            constructing.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    checkActive()
                    inferred += samples.first()
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }

                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 1)
        try {
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
            worker.submit(request(first, discarded = { discarded.incrementAndGet() }) { completed.countDown() })
            assertTrue(constructing.await(3, TimeUnit.SECONDS))
            worker.submit(request(second, discarded = { discarded.incrementAndGet() }) { completed.countDown() })
            release.countDown()
            assertTrue(completed.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            worker.close()
        }
        assertEquals(listOf(1f, 2f), inferred)
        assertEquals(0, discarded.get())
        assertTrue(first.all { it == 0f })
        assertTrue(second.all { it == 0f })
    }

    @Test
    fun multilingualWindowsKeepSpeechOrderWhenReserveRecovers() {
        val inspected = CountDownLatch(1)
        val completed = CountDownLatch(3)
        val inferred = CopyOnWriteArrayList<Float>()
        val discarded = AtomicInteger()
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    inferred += samples.first()
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }

                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
        val samples = (1..3).map { value -> FloatArray(4_000) { value.toFloat() } }
        try {
            worker.updatePlayback(VoiceCaptionPlaybackState(100, 900, true))
            worker.submit(request(samples[0], checkActive = { inspected.countDown() }, discarded = { discarded.incrementAndGet() }) { completed.countDown() })
            assertTrue(inspected.await(3, TimeUnit.SECONDS))
            for (index in 1..2) {
                worker.submit(request(samples[index], discarded = { discarded.incrementAndGet() }) { completed.countDown() })
            }
            assertEquals(0, discarded.get())
            assertTrue(inferred.isEmpty())
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 900, false))
            assertTrue(completed.await(3, TimeUnit.SECONDS))
        } finally {
            worker.close()
        }
        assertEquals(listOf(1f, 2f, 3f), inferred)
        assertEquals(0, discarded.get())
        assertTrue(samples.all { it.all { sample -> sample == 0f } })
    }

    @Test
    fun multilingualQueueRemainsBoundedAndCancellationWipesEveryPendingWindow() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val discarded = AtomicInteger()
        val completed = AtomicInteger()
        val samples = (1..5).map { value -> FloatArray(4_000) { value.toFloat() } }
        val worker = PocketCaptionWorker({
            aligner {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
        try {
            worker.submit(request(samples[0]) { completed.incrementAndGet() })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            for (index in 1..4) {
                worker.submit(request(samples[index], discarded = { discarded.incrementAndGet() }) { completed.incrementAndGet() })
            }
            assertEquals(1, discarded.get())
            assertTrue(samples[1].all { it == 0f })
            assertTrue(samples[0].all { it == 1f })
            worker.cancel()
            assertTrue(samples.drop(1).all { it.all { sample -> sample == 0f } })
        } finally {
            release.countDown()
            worker.close()
        }
        assertEquals(0, completed.get())
        assertTrue(samples.all { it.all { sample -> sample == 0f } })
    }

    @Test
    fun lowSpeechReserveDefersModelOpeningAndKeepsOnlyTheNewestWindow() {
        val inspected = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val discarded = CountDownLatch(2)
        val opened = AtomicInteger()
        val inferred = CopyOnWriteArrayList<Float>()
        val samples = (1..3).map { value -> FloatArray(4_000) { value.toFloat() } }
        val worker = PocketCaptionWorker({
            opened.incrementAndGet()
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    inferred += samples.first()
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }
                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") })
        try {
            worker.updatePlayback(VoiceCaptionPlaybackState(200, 900, true))
            worker.submit(request(samples[0], checkActive = { inspected.countDown() }, discarded = { discarded.countDown() }))
            assertTrue(inspected.await(3, TimeUnit.SECONDS))
            assertEquals("Caption loading must not compete with an empty speech queue", 0, opened.get())
            worker.submit(request(samples[1], discarded = { discarded.countDown() }))
            worker.submit(request(samples[2]) { completed.countDown() })
            assertTrue(discarded.await(3, TimeUnit.SECONDS))
            assertEquals(0, opened.get())
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 900, true))
            assertTrue("A cold pack must deliver word timing while the producer is still active", completed.await(3, TimeUnit.SECONDS))
        } finally {
            worker.close()
        }
        assertEquals(listOf(3f), inferred)
        assertEquals(1, opened.get())
        assertTrue(samples.all { it.all { sample -> sample == 0f } })
    }

    @Test
    fun textGapKeepsColdOpeningReservedButAllowsWarmInference() {
        val inspected = CountDownLatch(1)
        val coldCompleted = CountDownLatch(1)
        val warmCompleted = CountDownLatch(1)
        val opened = AtomicInteger()
        val worker = PocketCaptionWorker({
            opened.incrementAndGet()
            aligner { PocketCaptionAlignment(PocketCaptionStatus.ALIGNED) }
        }, { error("Unexpected cleanup failure") })
        worker.use {
            it.updatePlayback(VoiceCaptionPlaybackState(200, 900, false, replyPending = true))
            it.submit(request(checkActive = { inspected.countDown() }) { coldCompleted.countDown() })
            assertTrue(inspected.await(3, TimeUnit.SECONDS))
            assertFalse(coldCompleted.await(100, TimeUnit.MILLISECONDS))
            assertEquals(0, opened.get())
            it.updatePlayback(VoiceCaptionPlaybackState(4_000, 900, false, replyPending = true))
            assertTrue(coldCompleted.await(3, TimeUnit.SECONDS))
            it.updatePlayback(VoiceCaptionPlaybackState(200, 900, false, replyPending = true))
            it.submit(request { warmCompleted.countDown() })
            assertTrue(warmCompleted.await(3, TimeUnit.SECONDS))
            assertEquals(1, opened.get())
        }
    }

    @Test
    fun slowAlignmentYieldsBeforeSpeechDrainsAndItsMeasuredCostGatesTheNextWindow() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val yielded = CountDownLatch(1)
        val nextInspected = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val calls = AtomicInteger()
        val now = AtomicLong()
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    if (calls.incrementAndGet() == 1) {
                        entered.countDown()
                        check(cancelled.await(3, TimeUnit.SECONDS))
                        checkActive()
                    }
                    return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                }
                override fun cancel() {
                    cancelled.countDown()
                }
                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") }, now::get)
        try {
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, false))
            worker.submit(request(discarded = { yielded.countDown() }) { error("Yielded alignment cannot publish") })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            now.set(2_000_000_000)
            worker.updatePlayback(VoiceCaptionPlaybackState(450, 400, true))
            assertTrue(yielded.await(3, TimeUnit.SECONDS))
            worker.updatePlayback(VoiceCaptionPlaybackState(2_000, 400, true))
            worker.submit(request(checkActive = { nextInspected.countDown() }) { completed.countDown() })
            assertTrue(nextInspected.await(3, TimeUnit.SECONDS))
            assertFalse("The previous two-second analysis no longer fits this reserve", completed.await(100, TimeUnit.MILLISECONDS))
            assertEquals(1, calls.get())
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
            assertTrue(completed.await(3, TimeUnit.SECONDS))
        } finally {
            worker.close()
        }
        assertEquals(2, calls.get())
    }

    @Test
    fun aSlowPreviousReplyCannotStarveFourHealthyReplays() {
        val now = AtomicLong()
        val worker = PocketCaptionWorker({
            aligner {
                now.addAndGet(5_000_000_000L)
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") }, now::get)
        worker.use {
            repeat(5) { pass ->
                it.beginPlayback()
                it.updatePlayback(VoiceCaptionPlaybackState(2_000, 400, true))
                val seen = CountDownLatch(1)
                it.submit(request { seen.countDown() })
                assertTrue("Timing was starved on pass $pass", seen.await(2, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun coldModelLoadTimeDoesNotBecomeTheWarmInferenceBudget() {
        val now = AtomicLong()
        val calls = AtomicInteger()
        val worker = PocketCaptionWorker({
            now.addAndGet(8_000_000_000)
            aligner {
                calls.incrementAndGet()
                now.addAndGet(100_000_000)
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") }, now::get)
        try {
            for (synthesisPending in listOf(false, true)) {
                val completed = CountDownLatch(1)
                worker.updatePlayback(VoiceCaptionPlaybackState(2_000, 400, synthesisPending))
                worker.submit(request { completed.countDown() })
                assertTrue("Warm inference fits even after a slow cold load", completed.await(3, TimeUnit.SECONDS))
            }
        } finally {
            worker.close()
        }
        assertEquals(2, calls.get())
    }

    @Test
    fun playbackPollRepeatsCancellationAcrossTheNativeEntryRace() {
        for (captionOff in listOf(false, true)) assertCancellationAcrossNativeEntry(captionOff)
    }

    private fun assertCancellationAcrossNativeEntry(captionOff: Boolean) {
        val beforeNativeEntry = CountDownLatch(1)
        val enterNative = CountDownLatch(1)
        val nativeEntered = CountDownLatch(1)
        val nativeCancelled = CountDownLatch(1)
        val discarded = CountDownLatch(1)
        val activeNative = AtomicBoolean()
        val cancellations = AtomicInteger()
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    checkActive()
                    beforeNativeEntry.countDown()
                    check(enterNative.await(3, TimeUnit.SECONDS))
                    activeNative.set(true)
                    nativeEntered.countDown()
                    check(nativeCancelled.await(3, TimeUnit.SECONDS))
                    throw CancellationException("Native invocation cancelled")
                }
                override fun cancel() {
                    cancellations.incrementAndGet()
                    if (activeNative.get()) nativeCancelled.countDown()
                }
                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") })
        try {
            worker.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, false))
            worker.submit(request(discarded = { discarded.countDown() }) { error("Cancelled native metadata escaped") })
            assertTrue(beforeNativeEntry.await(3, TimeUnit.SECONDS))
            if (captionOff) worker.cancel() else worker.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
            assertEquals(1, cancellations.get())
            assertEquals(1L, nativeCancelled.count)
            enterNative.countDown()
            assertTrue(nativeEntered.await(3, TimeUnit.SECONDS))
            worker.updatePlayback(VoiceCaptionPlaybackState(if (captionOff) 4_000 else 100, 400, true))
            assertTrue(nativeCancelled.await(3, TimeUnit.SECONDS))
            if (!captionOff) assertTrue(discarded.await(3, TimeUnit.SECONDS))
            assertEquals(2, cancellations.get())
        } finally {
            enterNative.countDown()
            nativeCancelled.countDown()
            worker.close()
        }
    }

    @Test
    fun warmWorkerCapturesPrivacyForEveryReplyAndRestoresAnAbsentContext() {
        val inference = CopyOnWriteArrayList<Pair<Int?, Boolean>?>()
        val callbacks = CopyOnWriteArrayList<Pair<Int?, Boolean>?>()
        val opened = AtomicInteger()
        val worker = PocketCaptionWorker({
            opened.incrementAndGet()
            aligner {
                inference += privacy()
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") })
        val original = ConversationPrivacyContext.capture()
        try {
            for (context in listOf(ConversationPrivacyContext(71, false), ConversationPrivacyContext(72, true), null)) {
                val complete = CountDownLatch(1)
                ConversationPrivacyContext.withCaptured(context) {
                    worker.submit(
                        request(completed = {
                            callbacks += privacy()
                            complete.countDown()
                        })
                    )
                }
                assertTrue(complete.await(3, TimeUnit.SECONDS))
                assertTrue(ConversationPrivacyContext.capture() === original)
            }
        } finally {
            worker.close()
        }
        assertEquals(listOf(71 to false, 72 to true, null), inference)
        assertEquals(inference, callbacks)
        assertEquals(1, opened.get())
    }

    @Test
    fun rejectedMemoryOrNativeFailureRetiresTheSessionBeforeTheNextRequestReopensIt() {
        for (failure in listOf(PocketCaptionStatus.MEMORY_NOT_ADMITTED, PocketCaptionStatus.NATIVE_ERROR, null)) {
            val opens = AtomicInteger()
            val closes = AtomicInteger()
            val observed = CopyOnWriteArrayList<PocketCaptionStatus>()
            val worker = PocketCaptionWorker({
                val attempt = opens.incrementAndGet()
                aligner(onClose = { closes.incrementAndGet() }) {
                    if (attempt == 1) {
                        if (failure == null) error("Controlled native failure")
                        PocketCaptionAlignment(failure)
                    } else {
                        PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
                    }
                }
            }, { error("Unexpected cleanup failure") })
            try {
                repeat(2) {
                    val complete = CountDownLatch(1)
                    worker.submit(
                        request(completed = { result ->
                            observed += result.status
                            complete.countDown()
                        })
                    )
                    assertTrue(complete.await(3, TimeUnit.SECONDS))
                    if (it == 0) assertEquals(1, closes.get())
                }
            } finally {
                worker.close()
            }
            assertEquals(listOf(failure ?: PocketCaptionStatus.NATIVE_ERROR, PocketCaptionStatus.ALIGNED), observed)
            assertEquals(2, opens.get())
            assertEquals(2, closes.get())
        }
    }

    @Test
    fun runningInferenceKeepsItsSamplesWhileOnlyTheNewestPendingWindowIsRetained() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(2)
        val discarded = AtomicInteger()
        val calls = AtomicInteger()
        val first = FloatArray(4_000) { .1f }
        val second = FloatArray(4_000) { .2f }
        val third = FloatArray(4_000) { .3f }
        val worker = PocketCaptionWorker({
            aligner {
                if (calls.incrementAndGet() == 1) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") })
        try {
            worker.submit(request(first) { completed.countDown() })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            worker.submit(request(second, discarded = { discarded.incrementAndGet() }) { error("Old pending metadata escaped") })
            worker.submit(request(third) { completed.countDown() })
            assertEquals(1, discarded.get())
            assertTrue(second.all { it == 0f })
            assertTrue(first.all { it == .1f })
            assertTrue(third.all { it == .3f })
            release.countDown()
            assertTrue(completed.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            worker.close()
        }
        assertEquals(2, calls.get())
        assertTrue(first.all { it == 0f })
        assertTrue(third.all { it == 0f })
    }

    @Test
    fun cancellationDropsPendingAudioAndSuppressesARunningRetiredReply() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        val nativeCancels = AtomicInteger()
        val callbacks = AtomicInteger()
        val first = FloatArray(4_000) { .1f }
        val pending = FloatArray(4_000) { .2f }
        val worker = PocketCaptionWorker({
            aligner(onCancel = { nativeCancels.incrementAndGet() }) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                PocketCaptionAlignment(PocketCaptionStatus.ALIGNED)
            }
        }, { error("Unexpected cleanup failure") })
        val active = { if (cancelled.get()) throw CancellationException("Retired request") }
        try {
            worker.submit(request(first, checkActive = active) { callbacks.incrementAndGet() })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            worker.submit(request(pending, checkActive = active) { callbacks.incrementAndGet() })
            cancelled.set(true)
            worker.cancel()
            assertEquals(1, nativeCancels.get())
            assertTrue(pending.all { it == 0f })
            assertTrue(first.all { it == .1f })
        } finally {
            release.countDown()
            worker.close()
        }
        assertEquals(0, callbacks.get())
        assertTrue(first.all { it == 0f })
    }

    @Test
    fun cancellationCannotBlockBehindANativeDestructorAfterInferenceHasReturned() {
        val nativeOwner = Any()
        val enteredClose = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val nativeCancels = AtomicInteger()
        val worker = PocketCaptionWorker({
            aligner(
                onCancel = { synchronized(nativeOwner) { nativeCancels.incrementAndGet() } },
                onClose = {
                    synchronized(nativeOwner) {
                        enteredClose.countDown()
                        check(releaseClose.await(5, TimeUnit.SECONDS))
                    }
                }
            ) { PocketCaptionAlignment(PocketCaptionStatus.MEMORY_NOT_ADMITTED) }
        }, { error("Unexpected cleanup failure") })
        var canceller: Thread? = null
        try {
            worker.submit(request())
            assertTrue(enteredClose.await(3, TimeUnit.SECONDS))
            canceller = Thread {
                worker.cancel()
                cancelled.countDown()
            }.also(Thread::start)
            assertTrue("Cancel must only reach the active inference, never its destructor", cancelled.await(1, TimeUnit.SECONDS))
            assertEquals(0, nativeCancels.get())
        } finally {
            releaseClose.countDown()
            canceller?.join(3_000)
            worker.close()
        }
        assertFalse(canceller?.isAlive == true)
    }

    @Test
    fun failedRetirementQuarantinesTheSessionWithoutRetriedDestructionOrPendingCallbacks() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failedCleanup = CountDownLatch(1)
        val closes = AtomicInteger()
        val callbacks = AtomicInteger()
        val first = FloatArray(4_000) { .1f }
        val pending = FloatArray(4_000) { .2f }
        val worker = PocketCaptionWorker({
            aligner(onClose = {
                closes.incrementAndGet()
                error("Unconfirmed native destruction")
            }) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                PocketCaptionAlignment(PocketCaptionStatus.NATIVE_ERROR)
            }
        }, { failedCleanup.countDown() })
        try {
            worker.submit(request(first) { callbacks.incrementAndGet() })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            worker.submit(request(pending) { callbacks.incrementAndGet() })
            release.countDown()
            assertTrue(failedCleanup.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            assertThrows(PocketCaptionCleanupFailure::class.java) { worker.close() }
        }
        assertThrows(PocketCaptionCleanupFailure::class.java) { worker.close() }
        assertEquals(1, closes.get())
        assertEquals(0, callbacks.get())
        assertEquals(PocketCaptionWorkPhase.QUARANTINED, worker.snapshot().phase)
        assertTrue(first.all { it == 0f })
        assertTrue(pending.all { it == 0f })
    }

    @Test
    fun idleWorkerRetirementFailureReachesTheOwnerAndRetainsTheSessionWithoutRetry() {
        val completed = CountDownLatch(1)
        val cleanupFailures = AtomicInteger()
        val closes = AtomicInteger()
        val samples = FloatArray(4_000) { .1f }
        val worker = PocketCaptionWorker({
            aligner(onClose = {
                closes.incrementAndGet()
                error("Unconfirmed idle native destruction")
            }) { PocketCaptionAlignment(PocketCaptionStatus.ALIGNED) }
        }, { cleanupFailures.incrementAndGet() })
        worker.submit(request(samples) { completed.countDown() })
        assertTrue(completed.await(3, TimeUnit.SECONDS))
        assertThrows(PocketCaptionCleanupFailure::class.java) { worker.close() }
        assertThrows(PocketCaptionCleanupFailure::class.java) { worker.close() }
        assertEquals(1, cleanupFailures.get())
        assertEquals(1, closes.get())
        assertTrue(samples.all { it == 0f })
    }

    private fun privacy(): Pair<Int?, Boolean>? = ConversationPrivacyContext.currentOrNull()?.let { it.chatId to it.enabled }

    private fun request(
        samples: FloatArray = FloatArray(4_000) { .1f },
        checkActive: () -> Unit = {},
        discarded: () -> Unit = {},
        completed: (PocketCaptionAlignment) -> Unit = {}
    ) = PocketCaptionWorker.Request("hello", "en-US", samples, checkActive, { result, _ -> completed(result) }, discarded)

    private fun aligner(
        onCancel: () -> Unit = {},
        onClose: () -> Unit = {},
        infer: () -> PocketCaptionAlignment
    ) = object : PocketCaptionAlignmentEngine {
        override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = infer()
        override fun cancel() = onCancel()
        override fun close() = onClose()
    }
}
