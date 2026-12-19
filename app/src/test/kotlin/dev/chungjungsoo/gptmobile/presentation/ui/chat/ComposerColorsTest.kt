package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerColorsTest {
    private val themedSchemes = listOf(
        darkColorScheme(),
        lightColorScheme(),
        darkColorScheme(background = Color(0xFF101C32), primary = Color(0xFF8CBAFF)),
        darkColorScheme(background = Color(0xFF102B21), primary = Color(0xFF8EE8B6)),
        darkColorScheme(background = Color(0xFF30141E), primary = Color(0xFFFFA5BE)),
        darkColorScheme(background = Color(0xFF24143A), primary = Color(0xFFD5B5FF))
    )

    @Test fun surfacesAreOpaqueAndDarkerThanTheSurroundingTheme() {
        themedSchemes.forEach { scheme ->
            val colors = composerColors(scheme)
            assertEquals(1f, colors.surface.alpha, 0f)
            assertTrue(colors.surface.luminance() < scheme.background.luminance())
            val dark = scheme.background.luminance() < 0.5f
            assertEquals(dark, colors.outline.luminance() > scheme.background.luminance())
            assertNotEquals(Color.Black, colors.surface)
        }
    }

    @Test fun darkNeutralThemeMatchesRequestedColors() {
        val colors = composerColors(darkColorScheme(background = Color(0xFF191919)))
        assertEquals(Color(0xFF141414), colors.surface)
        assertEquals(0x2A, kotlin.math.round(colors.outline.red * 255).toInt())
    }

    @Test fun actualThemeTokensPreserveTextAndControlContrastAcrossLightAndDarkBackgrounds() {
        val schemes = themedSchemes + (0..20).map { step ->
            val value = step / 20f
            darkColorScheme(
                background = Color(value, value, value),
                primary = Color(0xFF5D6FFF),
                onSurface = Color(0xFF858585)
            )
        }
        schemes.forEach { scheme ->
            val colors = composerColors(scheme)
            val bestTextContrast = maxOf(
                composerContrastRatio(Color.White, colors.surface),
                composerContrastRatio(Color.Black, colors.surface)
            )
            assertContrast("typed text", colors.text, colors.surface, minOf(7f, bestTextContrast))
            assertContrast("placeholder", colors.placeholder, colors.surface, 4.5f)
            assertContrast("accent", colors.accent, colors.surface, 4.5f)
            assertContrast("button icon", colors.onButton, colors.button, 4.5f)
            assertTrue(composerContrastRatio(colors.text, colors.surface) + 0.001f >= composerContrastRatio(colors.placeholder, colors.surface))
        }
    }

    @Test fun customThemeHuesRemainVisibleInTheRecessedSurface() {
        val blue = composerColors(themedSchemes[2]).surface
        assertTrue(blue.blue > blue.green && blue.green > blue.red)
        val green = composerColors(themedSchemes[3]).surface
        assertTrue(green.green > green.blue && green.blue > green.red)
        val red = composerColors(themedSchemes[4]).surface
        assertTrue(red.red > red.blue && red.blue > red.green)
        val violet = composerColors(themedSchemes[5]).surface
        assertTrue(violet.blue > violet.red && violet.red > violet.green)
        assertEquals(4, setOf(blue, green, red, violet).size)
    }

    @Test fun pureBlackBackgroundRetainsBlackWithADistinctFocusOutline() {
        val colors = composerColors(darkColorScheme(background = Color.Black, primary = Color(0xFF91B8FF)))
        assertEquals(Color.Black, colors.surface)
        assertTrue(composerContrastRatio(colors.outline, colors.surface) > 1f)
        assertTrue(composerContrastRatio(colors.focusedOutline, colors.surface) > composerContrastRatio(colors.outline, colors.surface))
        assertContrast("black theme placeholder", colors.placeholder, colors.surface, 4.5f)
    }

    @Test fun translucentCustomSchemeCannotLetTranscriptContentShineThrough() {
        val scheme = darkColorScheme(
            background = Color(0xFF1C2E24).copy(alpha = 0.25f),
            primary = Color(0xFF9AEAC4).copy(alpha = 0.40f),
            onSurface = Color(0xFFF0FFF9).copy(alpha = 0.30f)
        )
        val colors = composerColors(scheme)
        val opaque = composerColors(
            scheme.copy(
                background = scheme.background.copy(alpha = 1f),
                primary = scheme.primary.copy(alpha = 1f),
                onSurface = scheme.onSurface.copy(alpha = 1f)
            )
        )
        assertEquals(opaque, colors)
        listOf(colors.surface, colors.text, colors.placeholder, colors.accent, colors.outline, colors.focusedOutline, colors.button, colors.onButton).forEach {
            assertEquals(1f, it.alpha, 0f)
        }
    }

    @Test fun switchingTheThemeRecomputesBothSurfaceAndAccentWithoutChangingTheOriginalPalette() {
        val initial = composerColors(themedSchemes[2])
        val changed = composerColors(themedSchemes[3])
        assertNotEquals(initial.surface, changed.surface)
        assertNotEquals(initial.accent, changed.accent)
        assertEquals(initial, composerColors(themedSchemes[2]))
    }

    private fun assertContrast(label: String, foreground: Color, background: Color, minimum: Float) {
        val actual = composerContrastRatio(foreground, background)
        assertTrue("$label contrast $actual should be at least $minimum on $background", actual + 0.001f >= minimum)
    }
}
