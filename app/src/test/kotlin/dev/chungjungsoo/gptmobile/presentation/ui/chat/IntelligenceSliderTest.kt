package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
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

    @Test fun aSingleBurstHandsOffToContinuousDotsWithoutRestarting() {
        assertEquals(0f, ultraDotOpacity(0f), 0f)
        assertEquals(0f, ultraDotOpacity(700f), 0f)
        assertEquals(0.5f, ultraDotOpacity(940f), 0.001f)
        assertEquals(1180, ULTRA_BURST_MS)
        assertEquals(1f, ultraDotOpacity(1180f), 0f)
        assertEquals(1f, ultraDotOpacity(60000f), 0f)
    }
}
