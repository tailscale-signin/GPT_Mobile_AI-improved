package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class UltraPromptTrailTest {
    @get:Rule val compose = createComposeRule()

    // With a manual clock, let recomposition and Android layout both finish before sampling pixels.
    private fun settle() {
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun frame(): IntArray {
        val image = compose.onNodeWithTag("trail").captureToImage()
        return IntArray(image.width * image.height).also { image.readPixels(it) }
    }

    @Test
    fun proGlowLeavesTheLogoUntouchedAndUltraAnimatesItsInk() {
        var mode by mutableStateOf(ReplyTint.Pro)
        var running by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalReplyTint provides mode) {
                val clock = rememberPreviewClock(running, visible = true, motion = true)
                Box(Modifier.testTag("trail").size(56.dp).background(Color.Black), contentAlignment = Alignment.Center) {
                    ModeGlyph(clock.takeIf { running }) {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(16.dp).background(Color.White))
                        }
                    }
                }
            }
        }
        fun center(pixels: IntArray): Int {
            val side = kotlin.math.sqrt(pixels.size.toDouble()).toInt()
            return pixels[side / 2 * side + side / 2]
        }
        settle()
        val glow = frame()
        compose.mainClock.advanceTimeBy(1100)
        val quiet = frame()
        assertFalse(glow.contentEquals(quiet))
        assertEquals(Color.White, Color(center(glow)))
        assertEquals(center(glow), center(quiet))
        compose.runOnIdle { mode = ReplyTint.Ultra }
        settle()
        val first = frame()
        compose.mainClock.advanceTimeBy(800)
        assertFalse(center(first) == center(frame()))
        compose.runOnIdle { running = false }
        settle()
        val idle = frame()
        assertEquals(Color.White, Color(center(idle)))
        compose.mainClock.advanceTimeBy(2500)
        assertArrayEquals(idle, frame())
    }

    @Test
    fun deliveredProKeepsItsBlueLightAndUltraDriftsUntilHidden() {
        var mode by mutableStateOf(ReplyTint.Pro)
        var visible by mutableStateOf(true)
        lateinit var clock: PreviewClock
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalReplyTint provides mode) {
                clock = rememberPreviewClock(mode == ReplyTint.Ultra, visible, motion = true, ambient = true)
                Box(Modifier.testTag("trail").size(56.dp).background(Color.Black), contentAlignment = Alignment.Center) {
                    ModeGlyph(clock) {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(16.dp).background(Color.White))
                        }
                    }
                }
            }
        }
        settle()
        val steady = frame()
        assertTrue(steady.any { Color(it).blue - Color(it).red > .15f })
        compose.mainClock.advanceTimeBy(1200)
        assertArrayEquals(steady, frame())
        compose.runOnIdle { mode = ReplyTint.Ultra }
        settle()
        val first = frame()
        val start = compose.runOnIdle { clock.millis }
        compose.mainClock.advanceTimeBy(1600)
        assertTrue(compose.runOnIdle { clock.millis - start } in 175L..225L)
        assertFalse(first.contentEquals(frame()))
        compose.runOnIdle { visible = false }
        settle()
        val paused = frame()
        compose.mainClock.advanceTimeBy(1200)
        assertArrayEquals(paused, frame())
    }

    @Test
    fun selectedTrackPulsesInProDriftsInUltraAndStopsInOrdinaryOrReducedMotion() {
        var effort by mutableStateOf(IntelligenceEffort.PRO)
        var reduced by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalReadingComfort provides ReadingComfortSettings(reduceDecorativeEffects = reduced)) {
                Box(Modifier.testTag("trail").size(256.dp, 64.dp).background(Color.Black), contentAlignment = Alignment.Center) {
                    IntelligenceSliderTrack(effort, 6, Modifier, motionEnabled = true)
                }
            }
        }
        fun moves(): Boolean {
            settle()
            // Let the entry and the single Ultra burst finish before comparing frames.
            compose.mainClock.advanceTimeBy(1440)
            val before = frame()
            compose.mainClock.advanceTimeBy(800)
            return !before.contentEquals(frame())
        }
        assertTrue(moves())
        compose.runOnIdle { effort = IntelligenceEffort.ULTRA }
        assertTrue(moves())
        compose.runOnIdle { reduced = true }
        assertFalse(moves())
        compose.runOnIdle {
            reduced = false
            effort = IntelligenceEffort.FAST
        }
        assertFalse(moves())
    }

    @Test
    fun proPromptMovesOnlyWhenLiveAndMotionIsEnabled() {
        var live by mutableStateOf(true)
        var motion by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalReadingMotionEnabled provides motion) {
                Box(Modifier.size(240.dp, 100.dp).testTag("trail").proPromptBackground(photos = false, animate = live))
            }
        }
        fun changed(): Boolean {
            settle()
            val first = frame()
            compose.mainClock.advanceTimeBy(1200)
            return !first.contentEquals(frame())
        }
        assertTrue(changed())
        compose.runOnIdle { motion = false }
        assertFalse(changed())
        compose.runOnIdle {
            motion = true
            live = false
        }
        assertFalse(changed())
    }

    @Test
    fun everyPaletteRetainsItsAccentAndWhiteTextContrastWhileTheTrailPulses() {
        val profiles = NexusPalettes.profiles
        assertEquals(19, profiles.size)
        var theme by mutableStateOf(profiles.first())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, theme.mode == ThemeMode.DARK, null, theme.palette)
            Box(Modifier.size(240.dp, 100.dp).testTag("trail")) {
                UltraPromptTrail(scheme.primary, photos = false, animate = true, tap = 0f)
            }
        }
        compose.mainClock.advanceTimeBy(128)
        val accentSamples = mutableSetOf<Int>()
        for (profile in profiles) {
            compose.runOnIdle { theme = profile }
            settle()
            compose.mainClock.advanceTimeBy(80)
            val image = compose.onNodeWithTag("trail").captureToImage()
            val before = IntArray(image.width * image.height).also { image.readPixels(it) }
            val unit = image.width / 240f
            fun at(x: Int, y: Int) = (y * unit).toInt() * image.width + (x * unit).toInt()
            accentSamples += before[at(2, 48)]
            val purple = Color(before[at(231, 48)])
            assertTrue(profile.name, purple.blue > .72f && purple.red > .42f && purple.green < .5f)
            compose.mainClock.advanceTimeBy(976)
            val after = frame()
            // The galaxy moves behind the text, so white ink must keep its 4.5:1 contrast at every point of the loop.
            val loop = listOf(before, after) + List(3) {
                compose.mainClock.advanceTimeBy(2000)
                frame()
            }
            val ink = (18..82 step 2).flatMap { y -> (20..187 step 2).map { x -> at(x, y) } }
            for (pixels in loop) assertTrue(profile.name, ink.maxOf { Color(pixels[it]).luminance() } < .183f)
            assertTrue(profile.name, ink.any { before[it] != after[it] })
            val stars = (62..86).flatMap { y -> (201..229).map { x -> at(x, y) } }
            assertTrue(profile.name, stars.count { before[it] != after[it] } > 12)
            assertTrue(profile.name, stars.any { maxOf(Color(before[it]).luminance(), Color(after[it]).luminance()) > .65f })
        }
        assertEquals(profiles.size, accentSamples.size)
    }

    @Test
    fun oldPromptsAndReducedMotionStayStillAndRtlMirrorsTheLight() {
        var latest by mutableStateOf(false)
        var motion by mutableStateOf(true)
        var reduced by mutableStateOf(false)
        var rtl by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalReadingMotionEnabled provides motion,
                LocalReadingComfort provides ReadingComfortSettings(reduceDecorativeEffects = reduced),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                Box(Modifier.size(120.dp, 52.dp).testTag("trail")) {
                    UltraPromptTrail(Color(0xFF8EE8DD), photos = false, animate = latest, tap = 0f)
                }
            }
        }
        fun staticFrame(): IntArray {
            settle()
            compose.mainClock.advanceTimeBy(96)
            val first = frame()
            compose.mainClock.advanceTimeBy(704)
            assertArrayEquals(first, frame())
            return first
        }
        val history = staticFrame()
        compose.runOnIdle {
            latest = true
            motion = false
        }
        assertArrayEquals(history, staticFrame())
        compose.runOnIdle {
            motion = true
            reduced = true
            rtl = true
        }
        val mirrored = staticFrame()
        assertFalse(history.contentEquals(mirrored))
        val middle = mirrored.size / 2
        val bright = Color(mirrored[middle + 5])
        assertTrue(bright.blue > bright.green)
        compose.runOnIdle { reduced = false }
        settle()
        compose.mainClock.advanceTimeBy(912)
        assertFalse(mirrored.contentEquals(frame()))
    }
}
