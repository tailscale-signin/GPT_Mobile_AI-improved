package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background ownership and request policy with controlled, bounded native callbacks. */
class PocketCaptionWorkerTest {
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
