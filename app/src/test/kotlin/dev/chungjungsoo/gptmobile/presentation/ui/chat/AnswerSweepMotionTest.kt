package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerSweepMotionTest {
    @Test fun bandCrossesTheEntireAnswerOnceInOneSecond() {
        assertEquals(1_000, ANSWER_SWEEP_MILLIS)
        assertEquals(0f, answerSweepLeft(0f) + ANSWER_SWEEP_WIDTH, 0.0001f)
        assertEquals(0.5f, answerSweepLeft(0.5f) + ANSWER_SWEEP_WIDTH / 2, 0.0001f)
        assertEquals(1f, answerSweepLeft(1f), 0.0001f)
        var left = answerSweepLeft(0f)
        for (millis in 1..ANSWER_SWEEP_MILLIS) {
            val next = answerSweepLeft(millis.toFloat() / ANSWER_SWEEP_MILLIS)
            assertTrue(next > left)
            left = next
        }
    }

    @Test fun glowAndTintFadeTogetherAndNeverRemainOnTheAnswer() {
        listOf(-1f, 0f, 1f, 2f, Float.NaN, Float.POSITIVE_INFINITY).forEach {
            assertEquals(0f, answerSweepOpacity(it), 0f)
        }
        assertEquals(1f, answerSweepOpacity(0.5f), 0f)
        assertEquals(0.5f, answerSweepOpacity(0.9f), 0.0001f)
        assertTrue(answerSweepOpacity(0.99f) < answerSweepOpacity(0.95f))
    }
}
