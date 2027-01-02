package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HorizonCosmosMotionTest {
    @Test
    fun generatingCosmosCompletesOneCycleInEightSeconds() {
        val motion = HorizonCosmosMotion()
        assertEquals(0f, motion.phase(0L, generating = true, animated = true), 0f)
        assertEquals(.25f, motion.phase(2_000L, generating = true, animated = true), .000001f)
        assertEquals(.5f, motion.phase(4_000L, generating = true, animated = true), .000001f)
        assertTrue(motion.phase(7_999L, generating = true, animated = true) in .999f..<1f)
        assertEquals(0f, motion.phase(8_000L, generating = true, animated = true), .000001f)
        assertEquals(.25f, motion.phase(10_000L, generating = true, animated = true), .000001f)
    }

    @Test
    fun anIdleCosmosTakesSixtyFourSecondsAndRemainsAnimated() {
        val motion = HorizonCosmosMotion()
        assertEquals(0f, motion.phase(0L, generating = false, animated = true), 0f)
        assertEquals(.125f, motion.phase(8_000L, generating = false, animated = true), .000001f)
        assertEquals(.25f, motion.phase(16_000L, generating = false, animated = true), .000001f)
        assertEquals(.5f, motion.phase(32_000L, generating = false, animated = true), .000001f)
        assertTrue(motion.phase(63_999L, generating = false, animated = true) in .999f..<1f)
        assertEquals(0f, motion.phase(64_000L, generating = false, animated = true), .000001f)
    }

    @Test
    fun completionKeepsTheCurrentPhaseAndEasesTowardIdleSpeed() {
        val motion = HorizonCosmosMotion()
        motion.phase(0L, generating = true, animated = true)
        val delivered = motion.phase(2_300L, generating = true, animated = true)
        assertEquals(delivered, motion.phase(2_300L, generating = false, animated = true), 0f)

        var previous = delivered
        var previousStep = 100f / 8_000f
        for (millis in 2_400L..3_500L step 100L) {
            val phase = motion.phase(millis, generating = false, animated = true)
            val step = phase - previous
            assertTrue("The cosmos must keep moving forward after delivery", step > 100f / 64_000f)
            assertTrue("Each early idle step must slow down instead of jumping to a new period", step < previousStep)
            previous = phase
            previousStep = step
        }

        val settled = motion.phase(8_000L, generating = false, animated = true)
        val later = motion.phase(9_000L, generating = false, animated = true)
        assertEquals(1_000f / 64_000f, later - settled, .00002f)
    }

    @Test
    fun frameThrottlingDoesNotChangeTheCompletionTrajectory() {
        val frequent = HorizonCosmosMotion()
        val throttled = HorizonCosmosMotion()
        for (motion in listOf(frequent, throttled)) {
            motion.phase(0L, generating = true, animated = true)
            motion.phase(1_600L, generating = true, animated = true)
            motion.phase(1_600L, generating = false, animated = true)
        }
        for (millis in 1_616L..2_560L step 16L) {
            frequent.phase(millis, generating = false, animated = true)
        }
        assertEquals(
            throttled.phase(2_560L, generating = false, animated = true),
            frequent.phase(2_560L, generating = false, animated = true),
            .000001f
        )
    }

    @Test
    fun pausedSamplesKeepThePhaseAndDoNotReplayHiddenTime() {
        val motion = HorizonCosmosMotion()
        motion.phase(0L, generating = true, animated = true)
        val beforePause = motion.phase(1_600L, generating = true, animated = true)
        assertEquals(beforePause, motion.phase(10_000L, generating = true, animated = false), 0f)
        assertEquals(beforePause, motion.phase(20_000L, generating = true, animated = false), 0f)
        assertEquals(beforePause, motion.phase(20_000L, generating = true, animated = true), 0f)
        assertEquals(beforePause + .02f, motion.phase(20_160L, generating = true, animated = true), .000001f)
    }

    @Test
    fun negativeAndRepeatedClockSamplesCannotReverseOrReplayMotion() {
        val motion = HorizonCosmosMotion()
        motion.phase(0L, generating = true, animated = true)
        val phase = motion.phase(1_000L, generating = true, animated = true)
        assertEquals(phase, motion.phase(1_000L, generating = true, animated = true), 0f)
        assertEquals(phase, motion.phase(500L, generating = true, animated = true), 0f)
        assertEquals(phase, motion.phase(-1_000L, generating = true, animated = true), 0f)
        assertEquals(phase, motion.phase(1_000L, generating = true, animated = true), 0f)
        assertEquals(.25f, motion.phase(2_000L, generating = true, animated = true), .000001f)
    }
}
