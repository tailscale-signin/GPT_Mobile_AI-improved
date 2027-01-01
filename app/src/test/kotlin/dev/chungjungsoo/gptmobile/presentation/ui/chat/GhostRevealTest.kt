package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GhostRevealTest {
    @Test fun previewChunksKeepExistingFadesAndReplacementsStartFresh() {
        val start = GhostReveal.Ultra.updatePreview("", "Read", 0L)
        val next = start.updatePreview("Read", "Reading", 400L)
        assertEquals(start.alpha(2, 400L), next.alpha(2, 400L))
        assertEquals(0f, next.alpha(4, 400L))
        val replaced = next.updatePreview("Reading", "Writing", 600L)
        assertEquals(0f, replaced.alpha(0, 600L))
        assertEquals(1f, replaced.alpha(0, replaced.finishesAt))
    }

    @Test fun ultraKeepsThePinkTrailVisibleOnTheFourTimesClock() {
        val plan = GhostReveal.Ultra.append("ab", 0, 0L)
        assertEquals(0f, plan.alpha(0, 0L))
        assertEquals(0f, plan.alpha(1, 20L))
        assertTrue(plan.alpha(1, 24L) > 0f)
        assertEquals(.5f, plan.alpha(0, 220L * 4L))
        val extended = plan.append("abc", 2, 220L * 4L)
        assertEquals(.5f, extended.alpha(0, 220L * 4L))
        assertEquals(1f, extended.alpha(0, 440L * 4L))
        assertEquals(176L, GhostReveal.Empty.append("a", 0, 0L).finishesAt)
    }

    @Test fun distinctStartsEaseToFullOpacityWithoutDimmingThePrefix() {
        val first = GhostReveal.Empty.append("Hello", 0, 0)
        assertEquals(0f, first.alpha(0, 0))
        assertTrue(first.alpha(0, 16) > 0f)
        assertEquals(0f, first.alpha(1, 16))
        val next = first.append("Hello there", 5, 80)
        for (i in 0 until 5) assertEquals(first.alpha(i, 80), next.alpha(i, 80))
        for (i in 0 until 11) {
            var previous = 0f
            for (frame in 80L..500L step 7L) {
                val alpha = next.alpha(i, frame)
                assertTrue(alpha in previous..1f)
                previous = alpha
            }
            assertEquals(1f, previous)
        }
    }

    @Test fun aBurstCompressesOnlyPendingLettersAndCannotCreateAnUnboundedQueue() {
        var text = ""
        var plan = GhostReveal.Empty
        repeat(200) { step ->
            val now = step * 16L
            val next = plan.append(text + "rapid stream ", text.length, now)
            for (i in plan.first until plan.end) assertTrue(next.alpha(i, now) >= plan.alpha(i, now))
            assertTrue(next.finishesAt <= now + 400)
            assertTrue(next.end - next.first <= GHOST_WINDOW)
            plan = next
            text += "rapid stream "
        }
        val large = plan.append(text + "a".repeat(100_000), text.length, 10_000)
        assertEquals(1f, large.alpha(large.first - 1, 10_000))
        assertEquals(0f, large.alpha(large.end - 1, 10_000))
        assertEquals(1f, large.alpha(large.end - 1, 10_400))
    }

    @Test fun indentationAndBlankLinesDoNotSpendAnimationTimeOnInvisibleInk() {
        val indent = "\n".repeat(18) + "    "
        val plan = GhostReveal.Empty.append(indent + "A  B", 0, 0)
        assertTrue(plan.alpha(indent.length, 16) > 0f)
        assertEquals(0f, plan.alpha(indent.length + 3, 16))
        assertTrue(plan.alpha(indent.length + 3, 32) > 0f)
        val next = plan.append(indent + "A  B\n    C", indent.length + 4, 32)
        assertEquals(plan.alpha(indent.length + 3, 32), next.alpha(indent.length + 3, 32))
        assertTrue(next.alpha(next.end - 1, 50) > 0f)
    }

    @Test fun accentsEmojiAndJoinedSequencesFadeAsOne() {
        for (cluster in listOf("e\u0301", "🎨", "👩🏽‍💻", "🇨🇦")) {
            val plan = GhostReveal.Empty.append(cluster + "a", 0, 0)
            for (i in cluster.indices) assertEquals(plan.alpha(0, 78), plan.alpha(i, 78))
            assertTrue(plan.alpha(0, 78) > plan.alpha(cluster.length, 78))
        }
    }

    @Test fun pausingOrExtendingAnExistingGraphemeDoesNotReplayIt() {
        val plan = GhostReveal.Empty.append("e", 0, 0)
        val resumed = plan.append("e\u0301!", 1, 1_000)
        assertEquals(1f, resumed.alpha(0, 1_000))
        assertEquals(1f, resumed.alpha(1, 1_000))
        assertEquals(0f, resumed.alpha(2, 1_000))
        assertEquals(GhostReveal.Empty, resumed.append("", 3, 1_001))
    }
}
