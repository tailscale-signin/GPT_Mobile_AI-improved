package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import dev.chungjungsoo.gptmobile.data.dto.ThemePresets
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.presentation.common.APP_BOTTOM_GRADIENT_DARKNESS
import dev.chungjungsoo.gptmobile.presentation.theme.contrastRatio
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTaskMotionTest {
    @Test
    fun modeShimmerHasTwoReadableStopsOnLightAndDarkCanvases() {
        for (surface in listOf(Color.Black, Color(0xFF191828), Color(0xFFFFF8FD), Color.White)) {
            for (mode in ReplyTint.entries) {
                val ink = mode.inkOn(surface)
                assertTrue("$mode needs a visible shimmer", previewColourDistance(ink.base, ink.shine) > .20f)
                for (step in 0..20) {
                    val sample = androidx.compose.ui.graphics.lerp(ink.base, ink.shine, step / 20f)
                    assertTrue("$mode at $step on $surface", contrastRatio(sample, surface) >= 4.5)
                }
            }
        }
    }

    @Test
    fun proPromptKeepsWhiteInkReadableAtPeakCyan() {
        for (step in 0..20) {
            assertTrue(contrastRatio(Color.White, proPromptEdge(step / 20f)) >= 4.5)
        }
    }

    @Test
    fun onlySuccessfulLiveDeliveryCanPlayTheFinishOnce() {
        val arrival = ReplyArrival()
        assertFalse(arrival.update(pending = false, delivered = true))
        assertFalse(arrival.update(pending = true, delivered = false))
        assertFalse(arrival.update(pending = false, delivered = false))
        assertFalse(arrival.update(pending = false, delivered = true))
        assertFalse(arrival.update(pending = true, delivered = false))
        assertTrue(arrival.update(pending = false, delivered = true))
        assertFalse(arrival.update(pending = false, delivered = true))
    }

    @Test
    fun proGlowPulsesSmoothlyAndRepeats() {
        assertEquals(1f, proGlowStrength(0), 0.001f)
        assertEquals(0f, proGlowStrength(1200), 0.001f)
        assertEquals(proGlowStrength(0), proGlowStrength(2400), 0.001f)
        assertTrue(proGlowStrength(600) in 0.49f..0.51f)
    }

    @Test fun everyPartKeepsItsSpecifiedTiming() {
        assertEquals(1933L, PREVIEW_GRADIENT_MILLIS)
        assertEquals("Three times as fast as the original 5,800 ms", 3.0, 5800.0 / PREVIEW_GRADIENT_MILLIS, 0.01)
        assertEquals(2.5f, PREVIEW_GRADIENT_WIDTH, 0f)
        assertEquals(4800L, PREVIEW_ROTATION_MILLIS)
        assertEquals(2400L, PREVIEW_PULSE_MILLIS)
        assertEquals(300L, PREVIEW_PULSE_OFFSET_MILLIS)
        assertEquals(1000, PREVIEW_SETTLE_MILLIS)
        assertEquals(450, PREVIEW_SHEET_OPEN_MILLIS)
        assertEquals(300, PREVIEW_SHEET_CLOSE_MILLIS)
        assertTrue(PREVIEW_SHEET_DEFAULT in 0.45f..0.48f)
        assertTrue(PREVIEW_SHEET_EXPANDED in 0.85f..0.90f)
    }

    @Test fun oneContinuousSweepWrapsOutsideTheActiveText() {
        assertEquals(0f, previewGradientPhase(0), 0f)
        assertEquals(0.5f, previewGradientPhase(PREVIEW_GRADIENT_MILLIS / 2), 0.01f)
        assertEquals(0f, previewGradientPhase(PREVIEW_GRADIENT_MILLIS), 0f)
        val width = PREVIEW_GRADIENT_WIDTH
        for (rtl in listOf(false, true)) {
            val start = previewGradientOffset(0f, rtl)
            val end = previewGradientOffset(1f, rtl)
            // At wrap the leading/trailing edge of the highlight is outside the row.
            assertEquals(0f, minOf(start, end) + width - 1f, 0.0001f)
            assertEquals(1f, maxOf(start, end) + 1f, 0.0001f)
            for (millis in 0L until PREVIEW_GRADIENT_MILLIS - 16 step 16L) {
                val offset = previewGradientOffset(previewGradientPhase(millis), rtl)
                val next = previewGradientOffset(previewGradientPhase(millis + 16), rtl)
                assertTrue(if (rtl) next < offset else next > offset)
                assertTrue(abs(next - offset) < 0.02f)
            }
        }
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

    @Test fun summariesRetainFullContrastUnderBothActivityTintsAndTheBottomGradient() {
        for (preset in ThemePresets.profiles) {
            val base = Color(preset.palette.background)
            val expected = if (preset.mode == ThemeMode.DARK) Color.White else Color.Black
            for (alpha in listOf(0f, .069f, .138f)) {
                val tint = Color(preset.palette.primary).copy(alpha = alpha)
                val ink = previewSummaryInk(previewCanvas(base, tint))
                assertEquals("${preset.name} alpha=$alpha", expected, ink)
                for (stop in 0..16) {
                    val t = stop / 16f
                    val scrim = Color.Black.copy(alpha = APP_BOTTOM_GRADIENT_DARKNESS * t * t * (3 - 2 * t))
                    val painted = tint.compositeOver(scrim.compositeOver(base))
                    assertTrue("${preset.name} alpha=$alpha stop=$stop", contrastRatio(ink, painted) >= 4.5)
                }
            }
        }
    }

    @Test fun restoredCanvasAndActivityTintAreResolvedBeforeChoosingInk() {
        val dark = Color(0xFF040A0E)
        val light = Color(0xFFFFFBF3)
        for (base in listOf(dark, light)) {
            val restored = previewCanvas(base.copy(alpha = 0f), Color.Red.copy(alpha = 0f))
            assertEquals(base, restored)
            assertEquals(if (base == dark) Color.White else Color.Black, previewSummaryInk(restored))
        }
        val base = Color(0xFF808080)
        val tinted = previewCanvas(base, Color.Black.copy(alpha = .138f))
        assertEquals(Color.Black, previewSummaryInk(base))
        assertEquals(Color.White, previewSummaryInk(tinted))
        assertTrue(contrastRatio(previewAccent(Color.Black, Color.Black, tinted), tinted) >= 4.5)
    }

    @Test fun customBackgroundsKeepNeutralLabelsReadableAndSummariesOpaque() {
        for (level in 0..255) {
            val background = Color(level, level, level)
            val summary = previewSummaryInk(background)
            val settled = previewSettledInk(background)
            assertTrue(summary == Color.White || summary == Color.Black)
            assertTrue(contrastRatio(summary, background) >= 4.5)
            assertTrue(contrastRatio(settled, background) >= 4.5)
            assertEquals(1f, settled.alpha, 0f)
            assertEquals(settled.red, settled.green, 0.005f)
            assertEquals(settled.green, settled.blue, 0.005f)
        }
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

    @Test fun theGradientStopsAreClearlyDifferentColours() {
        // The first five are common theme accents; white and near-black are the hardest custom ones.
        val accents = listOf(0xFF82D3E5, 0xFFD0BCFF, 0xFFA8C7FA, 0xFF0061A4, 0xFF6750A4, 0xFFFFFFFF, 0xFF111111).map { Color(it) }
        for ((background, text) in listOf(Color.White to Color.Black, Color(0xFF0E1415) to Color(0xFFDEE3E5), Color.Black to Color.White)) {
            accents.forEach { accent ->
                val shown = previewAccent(accent, text, background)
                val distance = previewColourDistance(shown, previewHighlight(shown, text, background))
                assertTrue("$accent on $background moves by only $distance", distance >= 0.35f)
            }
        }
    }

    @Test fun everyBuiltInThemeHasAnOpaqueGradientNeutralLabelsAndFullContrastSummaries() {
        for (theme in dev.chungjungsoo.gptmobile.data.dto.NexusPalettes.dark + dev.chungjungsoo.gptmobile.data.dto.NexusPalettes.light) {
            val dark = theme in dev.chungjungsoo.gptmobile.data.dto.NexusPalettes.dark
            val scheme = resolveThemeColorScheme(dev.chungjungsoo.gptmobile.data.model.DynamicTheme.OFF, dark, null, theme.palette)
            val accent = previewAccent(scheme.primary, scheme.onBackground, scheme.background)
            val highlight = previewHighlight(accent, scheme.onBackground, scheme.background)
            assertTrue("${theme.name}: ${previewColourDistance(accent, highlight)}", previewColourDistance(accent, highlight) >= 0.35f)
            assertTrue(theme.name, contrastRatio(highlight, scheme.background) >= 4.5)
            assertNotEquals(theme.name, Color.White, highlight)
            assertEquals(theme.name, 1f, accent.alpha, 0f)
            assertEquals(theme.name, 1f, highlight.alpha, 0f)
            val settled = previewSettledInk(scheme.background)
            val summary = previewSummaryInk(scheme.background)
            assertEquals(theme.name, if (dark) Color.White else Color.Black, summary)
            assertNotEquals(theme.name, summary, settled)
            assertEquals(settled.red, settled.green, 0f)
            assertEquals(settled.green, settled.blue, 0f)
            assertTrue(theme.name, contrastRatio(settled, scheme.background) >= 4.5)
        }
    }

    @Test fun customTransparencyCannotDimTheActiveBrushOrCompoundTheSettledOpacity() {
        for ((background, text) in listOf(Color.White to Color.Black, Color(0xFF040A0E) to Color.White)) {
            val accent = previewAccent(Color(0x338EE8DD), text, background)
            assertEquals(1f, accent.alpha, 0f)
            assertEquals(1f, previewHighlight(accent, text, background).alpha, 0f)
            assertEquals(1f, previewSettledInk(background).alpha, 0f)
            assertTrue(contrastRatio(accent, background) >= 4.5)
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
