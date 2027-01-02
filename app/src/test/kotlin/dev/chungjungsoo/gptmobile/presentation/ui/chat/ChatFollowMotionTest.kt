package dev.chungjungsoo.gptmobile.presentation.ui.chat

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFollowMotionTest {
    private val frame = 16_666_667L

    @Test
    fun oneLineGlidesWithoutOvershootOrReversal() {
        val motion = ChatFollowMotion()
        var remaining = 78f
        var last = 0f
        var frames = 0
        while (remaining >= 1f && frames < 300) {
            val step = motion.advance(remaining, 1800f, frame)
            assertTrue("step $step", step in 0f..remaining)
            assertTrue("a sudden change from $last to $step", abs(step - last) < 1.5f)
            last = step
            remaining -= step
            frames++
        }
        assertTrue("one line took $frames frames", frames in 30..110)
    }

    @Test
    fun aSteadyStreamMovesAtAnEvenPaceAndStaysOnScreen() {
        for (linesPerSecond in listOf(4, 12, 40, 100)) {
            val motion = ChatFollowMotion()
            var distance = 0f
            var due = 0f
            val steps = mutableListOf<Float>()
            repeat(600) {
                due += linesPerSecond / 60f
                while (due >= 1f) {
                    distance += 78f
                    due -= 1f
                }
                val step = motion.advance(distance, 1800f, frame)
                distance -= step
                steps += step
                assertTrue("$linesPerSecond lines/s fell behind by $distance", distance < 1800f)
            }
            val settled = steps.drop(180)
            val pace = settled.average().toFloat()
            val uneven = settled.zipWithNext { a, b -> abs(a - b) }.max()
            assertTrue("$linesPerSecond lines/s changed pace by $uneven px at $pace px per frame", uneven <= maxOf(2f, pace * 0.35f))
        }
    }

    @Test
    fun aDroppedFrameDoesNotLeap() {
        val motion = ChatFollowMotion()
        repeat(20) { motion.advance(400f, 1800f, frame) }
        val normal = motion.advance(400f, 1800f, frame)
        val late = motion.advance(400f, 1800f, 400_000_000L)
        assertTrue("$late after $normal", late < normal * 3f)
    }

    @Test
    fun invalidDistancesNeverMoveTheList() {
        val motion = ChatFollowMotion()
        for (distance in listOf(0f, -8f, Float.NaN, Float.POSITIVE_INFINITY)) assertEquals(0f, motion.advance(distance, 1800f, frame), 0f)
        assertEquals(0f, motion.advance(50f, 1800f, 0L), 0f)
        assertEquals(0f, motion.velocity, 0f)
    }
}
