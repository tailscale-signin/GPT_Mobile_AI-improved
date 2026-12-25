package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionCoalescingTest {
    @Test fun newerPhraseEvictsTheOldestPartialWithoutDroppingThePrioritizedFinalSource() {
        val owner = SourceOwner(1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = CopyOnWriteArrayList<String>()
        val completed = CopyOnWriteArrayList<String>()
        val discarded = CopyOnWriteArrayList<String>()
        val copies = List(5) { index -> FloatArray(4_000) { (index + 1) / 10f } }
        val worker = PocketCaptionWorker({
            object : PocketCaptionAlignmentEngine {
                override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                    calls += text
                    if (text == "running") {
                        entered.countDown()
                        check(release.await(3, TimeUnit.SECONDS))
                    }
                    checkActive()
                    assertTrue(samples.any { it != 0f })
                    return aligned()
                }

                override fun close() = Unit
            }
        }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
        worker.use {
            try {
                fun request(text: String, copy: Int, sourceOwner: Any = owner, complete: Boolean = false) = PocketCaptionWorker.Request(
                    text,
                    "en-US",
                    copies[copy],
                    {},
                    { _, _ -> completed += text },
                    { discarded += text },
                    sourceOwner = sourceOwner,
                    completeSource = complete
                )
                it.submit(request("running", 0))
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                it.submit(request("oldest partial", 1))
                it.submit(request("partial", 2))
                it.submit(request("complete", 3, complete = true))
                it.submit(request("next phrase", 4, sourceOwner = SourceOwner(2)))
                assertEquals(3, it.snapshot().pendingWindows)
                assertEquals(listOf("oldest partial"), discarded.toList())
                assertTrue(copies[1].all { sample -> sample == 0f })
                assertTrue(copies[3].all { sample -> sample == .4f })
                release.countDown()
                await { it.snapshot().pendingWindows == 0 && completed.size == 3 && copies.all { pcm -> pcm.all { sample -> sample == 0f } } }
                assertEquals(listOf("running", "complete", "next phrase"), calls.toList())
                assertEquals(calls.toList(), completed.toList())
                assertEquals(listOf("oldest partial"), discarded.toList())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun completeSourcePriorityAndErasureStayWithinTheirExactPhraseOwner() {
        for (otherFirst in listOf(false, true)) {
            val owner = SourceOwner(1)
            val otherOwner = SourceOwner(1)
            assertEquals(owner, otherOwner)
            assertFalse(owner === otherOwner)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val calls = CopyOnWriteArrayList<String>()
            val completed = CopyOnWriteArrayList<String>()
            val copies = List(4) { index -> FloatArray(4_000) { (index + 1) / 10f } }
            val nativeCancels = AtomicInteger()
            val worker = PocketCaptionWorker({
                object : PocketCaptionAlignmentEngine {
                    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                        calls += text
                        if (text == "running") {
                            entered.countDown()
                            check(release.await(3, TimeUnit.SECONDS))
                        }
                        checkActive()
                        assertTrue(samples.any { it != 0f })
                        return aligned()
                    }

                    override fun cancel() {
                        nativeCancels.incrementAndGet()
                    }

                    override fun close() = Unit
                }
            }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
            worker.use {
                try {
                    fun request(text: String, copy: Int, sourceOwner: Any, complete: Boolean = false) = PocketCaptionWorker.Request(
                        text,
                        "en-US",
                        copies[copy],
                        {},
                        { _, _ -> completed += text },
                        { error("Covered work must not become a backlog failure") },
                        sourceOwner = sourceOwner,
                        completeSource = complete
                    )
                    it.submit(request("running", 0, otherOwner))
                    assertTrue(entered.await(3, TimeUnit.SECONDS))
                    val partial = request("partial", 1, owner)
                    val other = request("other", 2, otherOwner)
                    (if (otherFirst) listOf(other, partial) else listOf(partial, other)).forEach(it::submit)
                    it.submit(request("complete", 3, owner, complete = true))
                    assertEquals(3, it.snapshot().pendingWindows)
                    assertEquals(0, nativeCancels.get())
                    assertTrue(copies.all { pcm -> pcm.any { it != 0f } })
                    release.countDown()
                    await { it.snapshot().pendingWindows == 0 && completed.size == 3 && copies.all { pcm -> pcm.all { it == 0f } } }
                    val expected = if (otherFirst) listOf("running", "other", "complete") else listOf("running", "complete", "other")
                    assertEquals(expected, calls.toList())
                    assertEquals(expected, completed.toList())
                    assertTrue(copies.all { pcm -> pcm.all { it == 0f } })
                    assertEquals(0, nativeCancels.get())
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test fun yieldedFinalKeepsPartialFallbackWhileCancellationErasesItBeforeReplay() {
        for (cancel in listOf(false, true)) {
            val owner = SourceOwner(1)
            val firstEntered = CountDownLatch(1)
            val firstRelease = CountDownLatch(1)
            val finalEntered = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val discarded = AtomicInteger()
            val calls = CopyOnWriteArrayList<String>()
            val completed = CopyOnWriteArrayList<String>()
            val first = FloatArray(4_000) { .1f }
            val partial = FloatArray(4_000) { .2f }
            val final = FloatArray(4_000) { .3f }
            val worker = PocketCaptionWorker({
                object : PocketCaptionAlignmentEngine {
                    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment {
                        calls += text
                        if (text == "first") {
                            firstEntered.countDown()
                            check(firstRelease.await(3, TimeUnit.SECONDS))
                        } else if (text == "complete") {
                            finalEntered.countDown()
                            check(cancelled.await(3, TimeUnit.SECONDS))
                        }
                        checkActive()
                        assertTrue(samples.any { it != 0f })
                        return aligned()
                    }

                    override fun cancel() {
                        cancelled.countDown()
                    }

                    override fun close() = Unit
                }
            }, { error("Unexpected cleanup failure") }, maxPendingWindows = 3)
            worker.use {
                try {
                    it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, true))
                    it.submit(PocketCaptionWorker.Request("first", "en-US", first, {}, { _, _ -> completed += "first" }, {}, sourceOwner = owner))
                    assertTrue(firstEntered.await(3, TimeUnit.SECONDS))
                    it.submit(PocketCaptionWorker.Request("partial", "en-US", partial, {}, { _, _ -> completed += "partial" }, {}, sourceOwner = owner))
                    it.submit(
                        PocketCaptionWorker.Request(
                            "complete", "en-US", final, {}, { _, _ -> error("Cancelled final metadata escaped") }, { discarded.incrementAndGet() },
                            retryAfterSpeechYield = true, sourceOwner = owner, completeSource = true
                        )
                    )
                    firstRelease.countDown()
                    assertTrue(finalEntered.await(3, TimeUnit.SECONDS))
                    if (cancel) it.beginPlayback() else it.updatePlayback(VoiceCaptionPlaybackState(100, 400, true))
                    assertTrue(cancelled.await(3, TimeUnit.SECONDS))
                    await { final.all { it == 0f } }
                    assertEquals("A pending fallback keeps final retry bounded", 1, calls.count { text -> text == "complete" })
                    if (cancel) {
                        assertTrue(partial.all { it == 0f })
                        val replay = FloatArray(4_000) { .4f }
                        it.submit(PocketCaptionWorker.Request("replay", "en-US", replay, {}, { _, _ -> completed += "replay" }, {}, sourceOwner = SourceOwner(1)))
                        await { completed.contains("replay") }
                        assertEquals(listOf("first", "complete", "replay"), calls.toList())
                        assertEquals(listOf("first", "replay"), completed.toList())
                        assertEquals(0, discarded.get())
                    } else {
                        assertTrue(partial.all { it == .2f })
                        assertFalse(completed.contains("partial"))
                        it.updatePlayback(VoiceCaptionPlaybackState(4_000, 400, false))
                        await { completed.contains("partial") }
                        assertEquals(listOf("first", "complete", "partial"), calls.toList())
                        assertEquals(listOf("first", "partial"), completed.toList())
                        assertEquals(1, discarded.get())
                    }
                } finally {
                    firstRelease.countDown()
                    cancelled.countDown()
                }
            }
            assertTrue(first.all { it == 0f })
            assertTrue(partial.all { it == 0f })
            assertTrue(final.all { it == 0f })
        }
    }

    private data class SourceOwner(val id: Int)

    private fun aligned() = PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, listOf(VoiceWordCue(0, 1, 0, 1, VoiceWordCueProvenance.FORCED_ALIGNMENT)))

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(1)
        }
        throw AssertionError("Caption worker did not finish its bounded fixture")
    }
}
