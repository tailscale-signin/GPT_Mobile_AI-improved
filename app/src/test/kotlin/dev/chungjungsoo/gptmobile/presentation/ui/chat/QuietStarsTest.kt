package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w480dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class QuietStarsTest {
    @get:Rule val compose = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        }
    )

    private fun settle() {
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun pixels(tag: String): IntArray {
        val image = compose.onNodeWithTag(tag).captureToImage()
        return IntArray(image.width * image.height).also { image.readPixels(it) }
    }

    @Test
    fun everyThemePulsesOutsideTheEntireReadingColumnIncludingBlankSpace() {
        val profiles = NexusPalettes.profiles
        assertEquals(19, profiles.size)
        var theme by mutableStateOf(profiles.first())
        var background = 0
        val variants = listOf(
            "A short answer.",
            "First paragraph.\n\nThen another.",
            "Earth          to          Europa",
            "نهاية السطر",
            "A long answer wraps as the available width changes.",
            "Spoken answer\nHello.",
            "First\nSecond\nThird",
            "Result saved.\n\n",
            "A summary with more than one source."
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, theme.mode == ThemeMode.DARK, null, theme.palette)
            background = scheme.background.toArgb()
            MaterialTheme(colorScheme = scheme) {
                Column(Modifier.width(360.dp).background(scheme.background).testTag("replies")) {
                    variants.forEachIndexed { index, text ->
                        val stars = rememberQuietStars(index, favorite = true, eligible = true)
                        if (index == 0) QuietStarsLayer(stars, Modifier.fillMaxWidth().height(48.dp), header = true)
                        Box(Modifier.fillMaxWidth().height(116.dp)) {
                            QuietStarsLayer(stars, Modifier.matchParentSize())
                            CompositionLocalProvider(LocalQuietStars provides stars) {
                                val prose = requireNotNull(rememberQuietStarsProse(if (index == 5) "voice:spoken" else "prose:$index"))
                                BasicText(
                                    text,
                                    Modifier.padding(12.dp).fillMaxWidth().then(prose.modifier),
                                    style = TextStyle(color = scheme.onBackground, fontSize = 16.sp, lineHeight = 26.sp),
                                    onTextLayout = prose::measure
                                )
                            }
                        }
                    }
                }
            }
        }
        val accents = mutableSetOf<Int>()
        for (profile in profiles) {
            compose.runOnIdle { theme = profile }
            settle()
            compose.mainClock.advanceTimeBy(128)
            val before = pixels("replies")
            compose.mainClock.advanceTimeBy(976)
            val after = pixels("replies")
            assertEquals(360 * (48 + 116 * variants.size), before.size)
            val changes = IntArray(variants.size + 1)
            for (i in before.indices) {
                if (before[i] == after[i]) continue
                val row = i / 360 - 48
                if (row < 0) {
                    changes[0]++
                    continue
                }
                val y = row % 116
                val x = i % 360
                if (x in 9 until 351 && y in 7 until 109) error("Moving pixel in ${profile.name} at ($x, $row)")
                changes[1 + row / 116]++
            }
            assertTrue("${profile.name} ${changes.toList()}", changes.all { it > 10 })
            val ink = before.take(360 * 48).filter { it != background }
            assertTrue(profile.name, ink.isNotEmpty() && ink.size < 360 * 5)
            accents += ink.first()
        }
        assertEquals(19, accents.size)
    }

    @Test
    fun savedStateFadesBothWaysAndDoesNotCarryOverToAnotherReply() {
        var saved by mutableStateOf(false)
        var eligible by mutableStateOf(true)
        var identity by mutableStateOf(1)
        var reduced by mutableStateOf(false)
        var stars: QuietStars? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalReadingComfort provides ReadingComfortSettings(reduceDecorativeEffects = reduced)) {
                stars = rememberQuietStars(identity, saved, eligible)
                QuietStarsLayer(stars, Modifier.width(300.dp).height(148.dp))
            }
        }
        fun opacity() = compose.runOnIdle { requireNotNull(stars).opacity.value }
        fun count(value: Int) = compose.onAllNodesWithTag("quiet_stars").assertCountEquals(value)
        settle()
        count(0)
        for (adding in listOf(true, false)) {
            compose.runOnIdle { saved = adding }
            settle()
            compose.mainClock.advanceTimeBy(752)
            assertEquals(.5f, opacity(), .035f)
            count(1)
            compose.mainClock.advanceTimeBy(704)
            assertTrue(opacity() in 0f..1f && opacity() != if (adding) 1f else 0f)
            compose.mainClock.advanceTimeBy(80)
            assertEquals(if (adding) 1f else 0f, opacity())
            count(if (adding) 1 else 0)
        }
        compose.runOnIdle { saved = true }
        settle()
        compose.mainClock.advanceTimeBy(400)
        val partial = opacity()
        compose.runOnIdle { saved = false }
        settle()
        assertEquals(partial, opacity(), .04f)
        compose.runOnIdle { identity++ }
        settle()
        count(0)
        compose.runOnIdle {
            saved = true
            identity++
        }
        settle()
        assertEquals(1f, opacity())
        compose.runOnIdle { eligible = false }
        settle()
        count(0)
        compose.runOnIdle {
            eligible = true
            reduced = true
        }
        settle()
        val first = pixels("quiet_stars")
        compose.mainClock.advanceTimeBy(1100)
        assertTrue(first.contentEquals(pixels("quiet_stars")))
        compose.runOnIdle { saved = false }
        settle()
        count(0)
    }

    @Test
    fun aReplyKeepsItsOwnScatterWhenRestoredAndWhileChangingThemes() {
        var identity by mutableStateOf("reply-a")
        var theme by mutableStateOf(NexusPalettes.profiles.first())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, theme.mode == ThemeMode.DARK, null, theme.palette)
            MaterialTheme(colorScheme = scheme) {
                CompositionLocalProvider(LocalReadingComfort provides ReadingComfortSettings(reduceDecorativeEffects = true)) {
                    val stars = rememberQuietStars(identity, favorite = true, eligible = true)
                    QuietStarsLayer(stars, Modifier.width(300.dp).height(150.dp))
                }
            }
        }
        fun sample(): IntArray {
            settle()
            return pixels("quiet_stars")
        }
        val original = sample()
        compose.runOnIdle { identity = "reply-b" }
        assertTrue(!original.contentEquals(sample()))
        compose.runOnIdle { identity = "reply-a" }
        assertTrue(original.contentEquals(sample()))
        compose.runOnIdle { theme = NexusPalettes.profiles.last() }
        assertTrue(!original.contentEquals(sample()))
        compose.runOnIdle { theme = NexusPalettes.profiles.first() }
        assertTrue(original.contentEquals(sample()))
    }

    @Test
    fun oneClockRunsWhileEitherLayerIsVisibleAndSleepsOffscreen() {
        var scroll by mutableStateOf(0)
        var theme by mutableStateOf(NexusPalettes.profiles.first())
        lateinit var clock: QuietStarClock
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, theme.mode == ThemeMode.DARK, null, theme.palette)
            MaterialTheme(colorScheme = scheme) {
                val stars = requireNotNull(rememberQuietStars("reply", favorite = true, eligible = true))
                clock = stars.clock
                Box(Modifier.width(300.dp).height(180.dp).clipToBounds()) {
                    Column(Modifier.offset(y = (-scroll).dp)) {
                        QuietStarsLayer(stars, Modifier.fillMaxWidth().height(48.dp), header = true)
                        QuietStarsLayer(stars, Modifier.fillMaxWidth().height(132.dp))
                    }
                }
            }
        }
        fun sample(): Long {
            settle()
            compose.mainClock.advanceTimeBy(160)
            return compose.runOnIdle { clock.elapsed }
        }
        val initial = sample()
        assertTrue(initial > 0)
        compose.runOnIdle { scroll = 60 }
        val bodyOnly = sample()
        assertTrue(bodyOnly > initial)
        compose.runOnIdle { theme = NexusPalettes.profiles.last() }
        assertTrue(sample() > bodyOnly)
        compose.runOnIdle { scroll = 200 }
        val paused = sample()
        assertEquals(paused, sample())
        compose.runOnIdle { scroll = 0 }
        assertTrue(sample() > paused)
    }

    @Config(qualifiers = "w420dp-h800dp-xxhdpi")
    @Test
    fun compactTextKeepsItsLayoutAndOnlyFaintStillDotsAppearInTheEmptyTail() {
        var saved by mutableStateOf(false)
        var layout: TextLayoutResult? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val stars = rememberQuietStars(1, saved, eligible = true)
            CompositionLocalProvider(LocalQuietStars provides stars) {
                val prose = requireNotNull(rememberQuietStarsProse("prose:0"))
                BasicText(
                    "A short line.",
                    Modifier.width(300.dp).testTag("line").then(prose.modifier),
                    style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
                    onTextLayout = {
                        layout = it
                        prose.measure(it)
                    }
                )
            }
        }
        settle()
        val clean = pixels("line")
        val result = requireNotNull(layout)
        compose.runOnIdle { saved = true }
        settle()
        compose.mainClock.advanceTimeBy(1600)
        val dotted = pixels("line")
        assertEquals(clean.size, dotted.size)
        val changed = clean.indices.filter { clean[it] != dotted[it] }
        assertTrue(changed.isNotEmpty())
        assertTrue(changed.all { it % result.size.width > result.getLineRight(0) + 30 })
        compose.mainClock.advanceTimeBy(1200)
        assertTrue(dotted.contentEquals(pixels("line")))
        compose.runOnIdle { saved = false }
        settle()
        compose.mainClock.advanceTimeBy(1600)
        assertTrue(clean.contentEquals(pixels("line")))
    }

    @Test
    fun wrappedVoiceAndMarkdownTailsStayInsideTheirPaddedColumnInBothDirections() {
        var saved by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalQuietStars provides rememberQuietStars(41, saved, true)
            ) {
                Column(Modifier.width(320.dp)) {
                    listOf("voice:spoken", "prose:0", "fallback:1").forEach { page ->
                        for (direction in LayoutDirection.entries) {
                            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                                val prose = requireNotNull(rememberQuietStarsProse(page))
                                val tag = "$page-$direction"
                                Column(Modifier.fillMaxWidth().testTag(tag).padding(horizontal = 24.dp)) {
                                    BasicText(
                                        if (direction == LayoutDirection.Ltr) "Short." else "رد.",
                                        Modifier.testTag("word-$tag").then(prose.modifier),
                                        onTextLayout = prose::measure
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        settle()
        val tags = listOf("voice:spoken", "prose:0", "fallback:1").flatMap { page -> LayoutDirection.entries.map { "$page-$it" } }
        val before = tags.associateWith { pixels(it) }
        val bounds = tags.associateWith { compose.onNodeWithTag("word-$it").fetchSemanticsNode().boundsInRoot }
        compose.runOnIdle { saved = true }
        settle()
        compose.mainClock.advanceTimeBy(1600)
        for (tag in tags) {
            val after = pixels(tag)
            val original = before.getValue(tag)
            val word = bounds.getValue(tag)
            assertEquals(word, compose.onNodeWithTag("word-$tag").fetchSemanticsNode().boundsInRoot)
            val changed = after.indices.filter { after[it] != original[it] }
            assertTrue(tag, changed.isNotEmpty())
            assertTrue(tag, changed.all { it % 320 in 24 until 296 && (it % 320).toFloat() !in (word.left - 10)..(word.right + 10) })
        }
    }

    @Test
    fun dotsRefitMeasuredLinesAndNeverFillJustifiedWordSpacing() {
        var width by mutableStateOf(350)
        var layout: TextLayoutResult? = null
        compose.setContent {
            BasicText(
                "Earth           to           Europa\n\nHello.",
                Modifier.width(width.dp),
                style = TextStyle(fontSize = 16.sp, lineHeight = 26.sp),
                onTextLayout = { layout = it }
            )
        }
        for (available in listOf(350, 208)) {
            compose.runOnIdle { width = available }
            val result = compose.runOnIdle { requireNotNull(layout) }
            assertEquals(available, result.size.width)
            val dots = quietGaps(result, result.size.width.toFloat(), 1f)
            assertTrue(dots.any { it.center.y > result.getLineBottom(result.lineCount - 3) && it.center.y < result.getLineTop(result.lineCount - 1) })
            assertTrue(dots.any { it.center.y > result.getLineTop(result.lineCount - 1) })
            for (dot in dots) {
                assertTrue(dot.depth <= .205f && dot.radius < .85f)
                for (line in 0 until result.lineCount) {
                    if (result.getLineRight(line) <= result.getLineLeft(line)) continue
                    if (dot.center.y !in result.getLineTop(line) - 10..result.getLineBottom(line) + 10) continue
                    assertTrue(dot.center.x !in result.getLineLeft(line) - 10..result.getLineRight(line) + 10)
                }
            }
        }
    }
}
