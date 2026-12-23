package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.graphics.Color
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.presentation.theme.contrastRatio
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTaskMotionTest {
    @Test fun everyPartKeepsItsSpecifiedTiming() {
        assertEquals(1933L, PREVIEW_GRADIENT_MILLIS)
        assertEquals("Three times as fast as the original 5,800 ms", 3.0, 5800.0 / PREVIEW_GRADIENT_MILLIS, 0.01)
        assertEquals(2.5f, PREVIEW_GRADIENT_WIDTH, 0f)
        assertEquals(4800L, PREVIEW_ROTATION_MILLIS)
        assertEquals(2400L, PREVIEW_PULSE_MILLIS)
        assertEquals(300L, PREVIEW_PULSE_OFFSET_MILLIS)
        assertEquals(1800L, PREVIEW_DOTS_MILLIS)
        assertEquals(350, PREVIEW_SETTLE_MILLIS)
        assertTrue(PREVIEW_TEXT_MILLIS in 200..250)
        assertEquals(450, PREVIEW_SHEET_OPEN_MILLIS)
        assertEquals(300, PREVIEW_SHEET_CLOSE_MILLIS)
        assertTrue(PREVIEW_SHEET_DEFAULT in 0.45f..0.48f)
        assertTrue(PREVIEW_SHEET_EXPANDED in 0.85f..0.90f)
    }

    @Test fun theGradientEasesForthAndBackWithoutAJump() {
        assertEquals(0f, previewGradientPhase(0), 0f)
        assertEquals(0.5f, previewGradientPhase(PREVIEW_GRADIENT_MILLIS / 2), 0.01f)
        assertEquals(1f, previewGradientPhase(PREVIEW_GRADIENT_MILLIS), 0f)
        assertEquals(0f, previewGradientPhase(2 * PREVIEW_GRADIENT_MILLIS), 0f)
        for (millis in 0L..12_000L step 16L) {
            assertTrue("A 16 ms frame moved too far at $millis", abs(previewGradientPhase(millis + 16) - previewGradientPhase(millis)) < 0.02f)
        }
        // Slow at the ends, faster in the middle.
        assertTrue(previewGradientPhase(100) < previewGradientPhase(1066) - previewGradientPhase(966))
    }

    @Test fun squaresTurnTogetherButPulseOneAfterAnother() {
        assertEquals(90f, previewSquareRotation(1200), 0.01f)
        assertEquals(previewSquarePulse(700, 0), previewSquarePulse(1000, 1), 0.001f)
        assertEquals(previewSquarePulse(700, 0), previewSquarePulse(1600, 3), 0.001f)
        val pulses = (0 until 4).map { previewSquarePulse(500, it) }
        assertEquals(4, pulses.distinct().size)
        assertEquals(0f, previewSquareShift(0), 0f)
        assertEquals(1f, previewSquareShift((PREVIEW_ARRANGEMENT_MILLIS * 0.75f).toLong()), 0.01f)
        for (millis in 0L..30_000L step 16L) assertTrue(abs(previewSquareShift(millis + 16) - previewSquareShift(millis)) < 0.05f)
    }

    @Test fun dotsFadeInSequenceAndNeverDisappear() {
        for (millis in 0L..PREVIEW_DOTS_MILLIS step 50L) for (index in 0 until 3) assertTrue(previewDotAlpha(millis, index) in 0.27f..1f)
        assertEquals(previewDotAlpha(400, 0), previewDotAlpha(700, 1), 0.001f)
        assertNotEquals(previewDotAlpha(400, 0), previewDotAlpha(400, 1), 0.05f)
    }

    @Test fun gradientColoursStayReadableOnEveryBackground() {
        val accents = listOf(Color(0xFF6750A4), Color(0xFFFFEB3B), Color(0xFF111111), Color(0xFFF5F5F5), Color(0xFF00BCD4), Color(0xFFFF1744))
        for ((background, text) in listOf(Color.White to Color.Black, Color(0xFF121212) to Color(0xFFE6E1E5), Color.Black to Color.White)) {
            accents.forEach { accent ->
                val shown = previewAccent(accent, text, background)
                assertTrue("$accent on $background", contrastRatio(shown, background) >= 4.5)
                assertTrue("highlight of $accent on $background", contrastRatio(previewHighlight(shown, text, background), background) >= 4.5)
                if (contrastRatio(accent, background) >= 4.5) assertEquals("A readable theme accent is used unchanged", accent, shown)
            }
        }
    }

    @Test fun moreThanOneHundredOperationsHaveTheirOwnIcon() {
        val icons = PreviewOperation.entries.associateWith { previewIcon(it).name }
        val shared = icons.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 }
        assertTrue("Shared icons: $shared", shared.isEmpty())
        assertEquals(PreviewOperation.entries.size, icons.values.toSet().size)
        assertTrue("${icons.size} mappings", icons.size >= 100)
        assertTrue(icons.values.all { "Outlined." in it })
    }
}
