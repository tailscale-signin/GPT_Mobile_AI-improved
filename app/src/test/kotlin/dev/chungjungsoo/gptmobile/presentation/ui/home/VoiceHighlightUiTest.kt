package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightBrief
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceHighlightPlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceHighlightUiTest {
    @get:Rule val compose = createComposeRule()

    private val brief = VoiceHighlightBrief(
        item = AssistHighlight("1", "topic", "Willow", "Presets", "Quixel", "https://example.org", 10, 20, "Topic"),
        topic = "Unreal Engine",
        title = "One willow, three silhouettes",
        teaser = "A new willow.",
        summary = "Place three variations side by side.",
        whatChanged = "Quixel's new tree presets are editable.",
        suggestion = "Can your students spot the repeated asset?",
        why = "You follow Unreal Engine."
    )

    private fun node(tag: String) = compose.onNodeWithTag("voice.highlight.$tag")

    @Test
    fun everyThemeShowsTheAlertAndPlaysBothScriptsWithIndependentActions() {
        val profile = mutableStateOf(NexusPalettes.dark.first())
        val page = mutableStateOf(0)
        val cc = mutableStateOf(false)
        val actions = mutableListOf<String>()
        val state = VoiceHighlightPlaybackState(playing = true, progress = .5f, positionMs = 4500L, durationMs = 9000L, word = 0..2)
        assertEquals(19, NexusPalettes.profiles.size)
        compose.setContent {
            val preset = profile.value
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, preset.mode == ThemeMode.DARK, null, preset.palette)
            MaterialTheme(colorScheme = scheme) {
                when (page.value) {
                    0 -> VoiceHighlightAlert(brief.topic, 9, 10, 1f, {}, { page.value = 1 }, { actions += "dismiss" })
                    1 -> VoiceHighlightMini(
                        brief,
                        state,
                        cc.value,
                        { cc.value = !cc.value },
                        { actions += "toggle" },
                        { actions += "seek $it" },
                        { page.value = 2 },
                        { actions += "close" }
                    )
                    else -> VoiceHighlightDetail(
                        brief, state, cc.value, false, { cc.value = !cc.value },
                        { actions += "summary" }, { actions += "jump $it" }, { page.value = 0 },
                        { actions += "save" }, { actions += "settings" }, { actions += "source" }, { actions += "ask" }
                    )
                }
            }
        }
        for (theme in NexusPalettes.profiles) {
            compose.runOnIdle { profile.value = theme }
            node("alert").assertIsDisplayed().performClick()
            node("toggle").assertIsDisplayed().performClick()
            node("seek").performSemanticsAction(SemanticsActions.SetProgress) { it(.25f) }
            node("cc").performClick()
            node("captions").assertTextEquals(brief.teaser)
            node("more").performClick()
            node("captions").assertTextEquals(brief.summary)
            node("toggle").performClick()
            node("seek").performSemanticsAction(SemanticsActions.SetProgress) { it(.75f) }
            node("cc").performClick()
            val pixels = node("detail").captureToImage().toPixelMap()
            assertEquals(theme.name, Color(theme.palette.background), pixels[3, 8])
            node("why").performScrollTo().performClick()
            compose.onNodeWithText(brief.why).performScrollTo().assertIsDisplayed()
            node("save").performClick()
            node("settings").performClick()
            node("source").performClick()
            node("ask").performClick()
            node("back").performClick()
            compose.runOnIdle {
                assertEquals(theme.name, listOf("toggle", "seek 0.25", "summary", "jump 0.75", "save", "settings", "source", "ask"), actions)
                actions.clear()
            }
        }
    }

    @Test
    fun alertRetractsThenExpiresWithoutReportingADismissalOrPlayingAudio() {
        var expired = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                VoiceHighlightAlert(
                    "Unreal Engine",
                    9,
                    10,
                    1f,
                    {},
                    { error("Unexpected audio") },
                    { error("Unexpected dismissal") },
                    onTimeout = { expired++ }
                )
            }
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.onNodeWithText("Unreal Engine").assertExists()
        compose.mainClock.advanceTimeBy(6000)
        compose.onNodeWithText("Unreal Engine").assertDoesNotExist()
        node("alert").assertExists()
        assertEquals(0, expired)
        compose.mainClock.advanceTimeBy(4000)
        compose.runOnIdle { assertEquals(1, expired) }
    }

    @Test
    fun dragAndSwipeDoNotTriggerPlayback() {
        var location = 1f
        var closed = 0
        compose.setContent {
            MaterialTheme {
                VoiceHighlightAlert("A new topic", 9, 10, 1f, { location = it }, { error("Unexpected audio") }, { closed++ })
            }
        }
        node("alert").performTouchInput { swipeUp() }
        compose.runOnIdle { assertTrue(location < 1f) }
        node("alert").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(1, closed) }
    }

    @Test
    fun occupiedVoiceEngineHasAnAccessibleTranscriptAndNoPlayAction() {
        var closed = false
        val playback = mutableStateOf(VoiceHighlightPlaybackState(busy = true, durationMs = 9000))
        compose.setContent {
            MaterialTheme {
                VoiceHighlightMini(
                    brief,
                    playback.value,
                    false,
                    {},
                    { error("Unexpected audio") },
                    { error("Unexpected seek") },
                    {},
                    { closed = true }
                )
            }
        }
        node("toggle").assertIsNotEnabled()
        node("seek").assertIsNotEnabled()
        node("captions").assertTextEquals(brief.teaser)
        compose.runOnIdle { playback.value = VoiceHighlightPlaybackState(preparing = true, durationMs = 9000) }
        node("seek").assertIsNotEnabled()
        compose.runOnIdle { playback.value = VoiceHighlightPlaybackState() }
        node("seek").assertIsNotEnabled()
        node("toggle").assertIsEnabled()
        compose.runOnIdle { playback.value = VoiceHighlightPlaybackState(durationMs = 9000) }
        node("seek").assertIsEnabled()
        node("close").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun compactPlayerKeepsScrubbingSeparateFromDismissalAtLargeTextSize() {
        val details = mutableStateOf(false)
        val frames = mutableListOf<Float>()
        var asked = false
        compose.setContent {
            val state = VoiceHighlightPlaybackState(durationMs = 61000L, positionMs = 31000L)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MaterialTheme {
                    Box(Modifier.size(260.dp, 480.dp)) {
                        if (details.value) {
                            VoiceHighlightDetail(
                                brief, state, true, false, {}, {}, { frames += it }, {}, {}, {}, {}, { asked = true }
                            )
                        } else {
                            VoiceHighlightMini(
                                brief,
                                state,
                                true,
                                {},
                                {},
                                { frames += it },
                                { details.value = true },
                                { error("Scrubbing must not dismiss the highlight") }
                            )
                        }
                    }
                }
            }
        }
        node("seek").performScrollTo().assertWidthIsAtLeast(48.dp).performTouchInput { swipeRight() }
        node("more").performScrollTo().assertIsDisplayed().performClick()
        node("seek").performScrollTo().assertWidthIsAtLeast(48.dp).performTouchInput { swipeRight() }
        node("ask").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(asked)
            assertEquals(2, frames.size)
            assertTrue(frames.all { it > .75f })
        }
    }

    @Test
    fun consecutiveDragsKeepTheNewPositionAfterSettingsPersist() {
        val saved = mutableStateOf(1f)
        compose.setContent {
            MaterialTheme {
                VoiceHighlightAlert("A new topic", 9, 10, saved.value, { saved.value = it }, { error("Unexpected audio") }, { error("Unexpected dismissal") })
            }
        }
        node("alert").performTouchInput { swipeUp() }
        compose.waitForIdle()
        val first = saved.value
        node("alert").performTouchInput { swipeUp() }
        compose.waitForIdle()
        val second = saved.value
        assertTrue(second < first)
        compose.runOnIdle { saved.value = .2f }
        node("alert").performTouchInput { swipeUp() }
        compose.runOnIdle { assertTrue(saved.value < .2f) }
    }
}
