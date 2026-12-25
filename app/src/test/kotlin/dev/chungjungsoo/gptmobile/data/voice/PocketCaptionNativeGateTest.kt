package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real caption lifecycle/gates with controlled native calls; no physical concurrency claim. */
class PocketCaptionNativeGateTest {
    @Test
    fun cancelledQueuedConstructionReleasesItsLeaseBeforeTheOtherNativeOwnerReturns() {
        for (multilingual in listOf(false, true)) {
            val attempted = CountDownLatch(1)
            val done = CountDownLatch(1)
            val cancelled = AtomicBoolean()
            val loads = AtomicInteger()
            val releases = AtomicInteger()
            val failure = AtomicReference<Throwable?>()
            lateinit var queued: Thread
            var leftWhileOccupied = false
            PocketCaptionNativeGate.exclusive {
                queued = Thread {
                    try {
                        open(multilingual, load = { loads.incrementAndGet() }, released = { releases.incrementAndGet() }, checkActive = {
                            attempted.countDown()
                            if (cancelled.get()) throw CancellationException("Superseded queued preparation")
                        }).close()
                        failure.set(AssertionError("Cancelled construction returned an engine"))
                    } catch (_: CancellationException) {
                        // The queued operation must observe cancellation without entering JNI.
                    } catch (error: Throwable) {
                        failure.set(error)
                    } finally {
                        done.countDown()
                    }
                }.also(Thread::start)
                assertTrue(attempted.await(3, TimeUnit.SECONDS))
                cancelled.set(true)
                leftWhileOccupied = done.await(1, TimeUnit.SECONDS)
            }
            queued.join(3_000)
            assertTrue("Cancellation of an unused lease cannot wait for unrelated native work", leftWhileOccupied)
            assertEquals(0, loads.get())
            assertEquals(1, releases.get())
            assertNull(failure.get())
        }
    }

    @Test
    fun captionLoadInferenceAndRetirementCompleteWhileSpeechOwnerHoldsItsGate() {
        for (multilingual in listOf(false, true)) {
            val done = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            lateinit var worker: Thread
            var completedUnderSpeechGate = false
            VoiceNativeEngineGate.exclusive {
                worker = Thread {
                    try {
                        open(multilingual).use { engine ->
                            assertEquals(PocketCaptionStatus.ALIGNED, engine.align("hello", samples(), "en-US") {}.status)
                        }
                    } catch (error: Throwable) {
                        failure.set(error)
                    } finally {
                        done.countDown()
                    }
                }.also(Thread::start)
                completedUnderSpeechGate = done.await(3, TimeUnit.SECONDS)
            }
            worker.join(3_000)
            assertTrue("Caption work must not acquire the speech owner's gate", completedUnderSpeechGate)
            assertFalse(worker.isAlive)
            assertNull(failure.get())
        }
    }

    @Test
    fun slowCaptionInferenceCannotHoldSpeechButRetirementStillWaitsForItsNativeReturn() {
        for (multilingual in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val speechPassed = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            val cancellation = AtomicInteger()
            val engine = open(multilingual, {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }, { closed.countDown() }, { cancellation.incrementAndGet() })
            val worker = Thread {
                try {
                    engine.align("hello", samples(), "en-US") {}
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }.also(Thread::start)
            var closer: Thread? = null
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                closer = Thread {
                    try {
                        VoiceNativeEngineGate.exclusive {
                            speechPassed.countDown()
                            engine.close()
                        }
                    } catch (error: Throwable) {
                        failure.set(error)
                    }
                }.also(Thread::start)
                assertTrue("Speech work must remain independent of slow acoustic inference", speechPassed.await(3, TimeUnit.SECONDS))
                engine.cancel()
                if (multilingual) assertEquals(1, cancellation.get())
                assertFalse("Native ownership must survive until the active inference returns", closed.await(50, TimeUnit.MILLISECONDS))
            } finally {
                release.countDown()
                worker.join(3_000)
                closer?.join(3_000)
                engine.close()
            }
            assertFalse(worker.isAlive)
            assertFalse(closer?.isAlive == true)
            assertEquals(0L, closed.count)
            assertNull(failure.get())
        }
    }

    @Test
    fun independentEnglishAndMultilingualSessionsStillShareOneAcousticInferenceLane() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondAttempted = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val english = open(false, {
            firstEntered.countDown()
            check(releaseFirst.await(5, TimeUnit.SECONDS))
        })
        val multilingual = open(true, { secondEntered.countDown() })
        val first = Thread {
            try {
                english.align("hello", samples()) {}
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.also(Thread::start)
        var second: Thread? = null
        try {
            assertTrue(firstEntered.await(3, TimeUnit.SECONDS))
            second = Thread {
                secondAttempted.countDown()
                try {
                    multilingual.align("hello", samples(), "en-US") {}
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }.also(Thread::start)
            assertTrue(secondAttempted.await(3, TimeUnit.SECONDS))
            assertFalse(secondEntered.await(50, TimeUnit.MILLISECONDS))
        } finally {
            releaseFirst.countDown()
            first.join(3_000)
            second?.join(3_000)
            english.close()
            multilingual.close()
        }
        assertEquals(0L, secondEntered.count)
        assertFalse(first.isAlive)
        assertFalse(second?.isAlive == true)
        assertNull(failure.get())
    }

    private fun samples() = FloatArray(12_000) { .1f }

    private fun open(multilingual: Boolean, inference: () -> Unit = {}, close: () -> Unit = {}, cancel: () -> Unit = {}, load: () -> Unit = {}, released: () -> Unit = {}, checkActive: () -> Unit = {}): PocketCaptionAlignmentEngine =
        if (multilingual) {
            PocketForcedCaptionAligner.open(
                PocketForcedAlignmentModelStore.ModelLease(File("unused"), released),
                forcedCaptionTestVocabulary(),
                checkActive,
                admission = { true }
            ) {
                load()
                object : PocketForcedCaptionNativeApi {
                    override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray): dev.melo.kokoro.PocketForcedAlignment.Result {
                        inference()
                        return forcedCaptionResult(tokens.size, samples.size)
                    }
                    override fun cancel() = cancel.invoke()
                    override fun close() = close.invoke()
                }
            }
        } else {
            PocketCaptionAligner.open(
                PocketCaptionModelStore.ModelLease(File("unused"), released),
                checkActive,
                {},
                object : PocketCaptionNativeApi {
                    override fun load(directory: File): Int {
                        load()
                        return 1
                    }
                    override fun transcribe(model: Int, samples: FloatArray, sampleRate: Int): PocketCaptionTranscript {
                        inference()
                        return PocketCaptionTranscript(listOf(PocketCaptionWord("hello", 0.0, .1)), true)
                    }
                    override fun free(model: Int) = close.invoke()
                },
                admission = { true }
            )
        }
}
