package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceSliderTest {
    @Test fun referenceDotsAndThumbUseTheSameInsetAtEveryStop() {
        for (density in listOf(0.25f, 1f, 3f)) {
            val geometry = SliderGeometry(1366f * density, 220f * density)
            assertEquals(61.3f * density, geometry.thumbRadius, 0.001f)
            for (last in listOf(5, 6)) {
                for (stop in 0..last) {
                    val fraction = stop.toFloat() / last
                    assertEquals(fraction, geometry.fraction((111f + 1144f * fraction) * density), 0.0001f)
                }
            }
        }
    }

    @Test fun shortAndWideTracksKeepCircularCapsAndReachBothEndpoints() {
        for ((width, height) in listOf(260f to 48f, 350f to 48f, 760f to 76f)) {
            val track = SliderGeometry(width, height)
            assertTrue(track.thumbRadius * 2f < height)
            val inset = 111f * track.scale
            assertEquals(0f, track.fraction(inset), 0.0001f)
            assertEquals(0.5f, track.fraction(width / 2f), 0.0001f)
            assertEquals(1f, track.fraction(width - inset), 0.0001f)
        }
    }

    @Test fun horizonKeepsAllSevenSelectionsOnTheExistingTrack() {
        val levels = IntelligenceEffort.availableLevels(ultraEnabled = true)
        assertEquals(7, levels.size)
        for ((width, height) in listOf(260f to 48f, 350f to 48f, 760f to 76f)) {
            val geometry = SliderGeometry(width, height)
            val inset = 111f * geometry.scale
            levels.forEachIndexed { index, effort ->
                val fraction = index.toFloat() / levels.lastIndex
                assertEquals(fraction, geometry.fraction(inset + geometry.travel * fraction), .0001f)
                assertEquals(index, effort.rank)
            }
        }
    }

    @Test fun selectedProBreathesContinuouslyAndReducedMotionKeepsAVisibleSteadyGlow() {
        assertEquals(1f, horizonSliderPulse(0L, animated = true), .0001f)
        assertEquals(0f, horizonSliderPulse(HORIZON_SLIDER_PULSE_MS / 2, animated = true), .0001f)
        assertEquals(horizonSliderPulse(0L, true), horizonSliderPulse(HORIZON_SLIDER_PULSE_MS, true), .0001f)
        for (millis in listOf(0L, 800L, 1600L, 60000L)) {
            assertTrue(horizonSliderPulse(millis, true) in 0f..1f)
            assertEquals(.65f, horizonSliderPulse(millis, animated = false), 0f)
        }
    }

    @Test fun ultraAuroraMovesSlowlyAndStopsDriftingWhenMotionIsDisabled() {
        assertEquals(1f, horizonSliderDrift(HORIZON_SLIDER_AURORA_MS / 4, true), .0001f)
        assertEquals(-1f, horizonSliderDrift(HORIZON_SLIDER_AURORA_MS * 3 / 4, true), .0001f)
        assertEquals(horizonSliderDrift(0L, true), horizonSliderDrift(HORIZON_SLIDER_AURORA_MS, true), .0001f)
        for (millis in listOf(0L, 3000L, 9000L, 60000L)) {
            assertTrue(horizonSliderDrift(millis, true) in -1f..1f)
            assertEquals(0f, horizonSliderDrift(millis, animated = false), 0f)
        }
    }

    @Test fun outlineUsesModeIdentityAndReturnsToTheActualThemeForOrdinaryModes() {
        val normal = Color(0xFF49AA80)
        for (surface in listOf(Color(0xFF17191D), Color.White)) {
            val pro = horizonSliderOutlineColor(IntelligenceEffort.PRO, normal, surface)
            val ultra = horizonSliderOutlineColor(IntelligenceEffort.ULTRA, normal, surface)
            assertNotEquals(pro, ultra)
            assertTrue(pro.blue > pro.red && pro.blue > pro.green)
            assertTrue(ultra.red > ultra.green && ultra.blue > ultra.red)
            for (effort in IntelligenceEffort.orderedLevels.filterNot { it.isProOrUltra }) {
                assertEquals(normal, horizonSliderOutlineColor(effort, normal, surface))
            }
        }
        assertTrue(
            horizonSliderOutlineColor(IntelligenceEffort.PRO, normal, Color.Black).luminance() >
                horizonSliderOutlineColor(IntelligenceEffort.PRO, normal, Color.White).luminance()
        )
    }

    @Test fun aSingleBurstHandsOffToContinuousDotsWithoutRestarting() {
        assertEquals(0f, ultraDotOpacity(0f), 0f)
        assertEquals(0f, ultraDotOpacity(700f), 0f)
        assertEquals(0.5f, ultraDotOpacity(940f), 0.001f)
        assertEquals(1180, ULTRA_BURST_MS)
        assertEquals(1f, ultraDotOpacity(1180f), 0f)
        assertEquals(1f, ultraDotOpacity(60000f), 0f)
    }
}
