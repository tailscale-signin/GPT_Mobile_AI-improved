package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w420dp-h780dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class AnswerTextSweepTest {
    @get:Rule val compose = createComposeRule()

    @Test fun oneBandCrossesSeparateTextNodesWithoutMovingThemOrTintingTheirContainer() {
        val progress = mutableFloatStateOf(0f)
        val message = "MMMMMMMM"
        var compositions = 0
        var measures = 0
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFF4055), surface = Color.Black)) {
                assertNull(rememberAnswerSweepArea(enabled = true))
                CompositionLocalProvider(LocalAnswerSweep provides progress) {
                    assertNull(rememberAnswerSweepArea(enabled = false))
                    val sweep = checkNotNull(rememberAnswerSweepArea(enabled = true))
                    SideEffect { compositions++ }
                    Row(Modifier.width(224.dp).background(Color.Black).testTag("row").padding(8.dp).then(sweep.measure)) {
                        CompositionLocalProvider(LocalAnswerSweepArea provides sweep) {
                            repeat(2) { index ->
                                val ink = rememberGhostText(0, message.length)
                                Text(
                                    message,
                                    Modifier.weight(1f).testTag("cell$index").then(ink.modifier),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 20.sp,
                                    color = if (index == 0) Color.Cyan else Color.Green,
                                    onTextLayout = { measures++ }
                                )
                            }
                        }
                    }
                }
            }
        }
        fun capture(fraction: Float): IntArray {
            compose.runOnIdle { progress.floatValue = fraction }
            val frame = compose.onNodeWithTag("row").captureToImage().toPixelMap()
            // Empty padding stays untouched throughout, including at either outer edge.
            for (y in 0 until frame.height) {
                assertEquals(Color.Black.toArgb(), frame[0, y].toArgb())
                assertEquals(Color.Black.toArgb(), frame[frame.width - 1, y].toArgb())
            }
            return IntArray(frame.width * frame.height) { i -> frame[i / frame.height, i % frame.height].toArgb() }
        }
        fun red(pixels: IntArray, right: Boolean): Long {
            val half = pixels.size / 2
            val start = if (right) half else 0
            return (start until start + half).sumOf { ((pixels[it] ushr 16) and 255).toLong() }
        }

        val original = capture(0f)
        val initialMeasures = measures
        val initialCompositions = compositions
        val left = capture(0.31f)
        val right = capture(0.69f)
        assertTrue(red(left, false) > 0 && red(left, true) == 0L)
        assertTrue(red(right, true) > 0 && red(right, false) == 0L)
        assertTrue(original.indices.any { original[it] == Color.Black.toArgb() && left[it] != original[it] })
        assertArrayEquals(original, capture(1f))
        assertEquals(initialMeasures, measures)
        assertEquals(initialCompositions, compositions)
        compose.onNodeWithTag("cell0").assertTextEquals(message)
        compose.onNodeWithTag("cell1").assertTextEquals(message)
    }

    @Test fun whiteOnWhiteAccentStillSweepsTheGlyphInteriors() {
        val colors = darkColorScheme(primary = Color.White, onSurface = Color.White, surface = Color.Black)
        verifySpanSweep(colors, Color.White, Color.White)
    }

    @Test fun lightThemeRestoresBothOriginalInlineColorsAfterAPaleAccentSweep() {
        val colors = lightColorScheme(primary = Color.Yellow, onSurface = Color.Black, surface = Color.White)
        verifySpanSweep(colors, Color.Blue, Color(0xFF990033))
    }

    private fun verifySpanSweep(colors: ColorScheme, first: Color, second: Color) {
        val progress = mutableFloatStateOf(0f)
        val message = buildAnnotatedString {
            withStyle(SpanStyle(color = first)) { append("MMMM") }
            withStyle(SpanStyle(color = second)) { append("MMMM") }
        }
        compose.setContent {
            MaterialTheme(colorScheme = colors) {
                CompositionLocalProvider(LocalAnswerSweep provides progress) {
                    val sweep = checkNotNull(rememberAnswerSweepArea(enabled = true))
                    CompositionLocalProvider(LocalAnswerSweepArea provides sweep) {
                        val ink = rememberGhostText(0, message.length)
                        Text(
                            message,
                            Modifier.background(colors.surface).testTag("styled").then(sweep.measure).then(ink.modifier),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 20.sp
                        )
                    }
                }
            }
        }
        fun pixels(fraction: Float): IntArray {
            compose.runOnIdle { progress.floatValue = fraction }
            val image = compose.onNodeWithTag("styled").captureToImage().toPixelMap()
            return IntArray(image.width * image.height) { image[it % image.width, it / image.width].toArgb() }
        }

        val original = pixels(0f)
        val middle = pixels(0.5f)
        // Check fully opaque glyph interiors so a halo alone cannot pass.
        for (color in setOf(first, second)) {
            assertTrue(original.indices.any { original[it] == color.toArgb() && middle[it] != original[it] })
        }
        assertArrayEquals(original, pixels(1f))
    }
}
