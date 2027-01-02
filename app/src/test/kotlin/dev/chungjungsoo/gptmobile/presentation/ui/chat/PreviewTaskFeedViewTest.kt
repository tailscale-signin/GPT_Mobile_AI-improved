package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.dto.ThemePresets
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.finding
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.input
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.note
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.tool
import dev.chungjungsoo.gptmobile.data.preview.PreviewNotes
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.presentation.common.SettingsGlassBackdropHost
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
@OptIn(ExperimentalTestApi::class)
class PreviewTaskFeedViewTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(effectContext = durationScale)

    private val now = System.currentTimeMillis() / 1000
    private val search = event(1, "read_url", """{"url":"https://example.net/b"}""", started = now, completed = now)
    private val reading = event(2, "read_url", """{"url":"https://example.org/a"}""", ToolEventStatus.RUNNING, started = now)

    private fun show(initial: PreviewTaskInput): (PreviewTaskInput) -> Unit {
        var shown by mutableStateOf(initial)
        compose.setContent { MaterialTheme { Column(Modifier.width(360.dp)) { PreviewTaskFeedView(shown, animate = true) } } }
        return { next -> compose.runOnIdle { shown = next } }
    }

    @Test fun rowsHaveOneLineAndNoCountsTimesOrCompletionLabels() {
        val events = (1..6).map { event(it, "web_search") }
        val update = show(input(events + event(7, "web_search", status = ToolEventStatus.RUNNING), active = true))
        compose.mainClock.autoAdvance = false
        compose.onAllNodesWithTag("preview_task_row").assertCountEquals(1)
        for (forbidden in listOf("activities", "activity ·", "completed", "Completed", "In progress", "elapsed", "7", "6")) {
            compose.onNodeWithText(forbidden, substring = true).assertDoesNotExist()
        }
        update(input(events + event(7, "web_search")))
        compose.mainClock.advanceTimeBy(2000)
        for (forbidden in listOf("activities", "completed", "Completed", "finished", "elapsed", "7")) {
            compose.onNodeWithText(forbidden, substring = true).assertDoesNotExist()
        }
        assertEquals("One line, with a comfortable touch target around it", 36f, compose.onNodeWithTag("preview_task_row").fetchSemanticsNode().boundsInRoot.height, 9f)
    }

    @Test fun anActiveRowHasSquaresAndDotsAndASettledRowHasItsOwnIcon() {
        compose.mainClock.autoAdvance = false
        val update = show(input(listOf(search, reading), active = true))
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("preview_dots", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertTextEquals("Reading a web page · example.org")
        update(input(listOf(search, reading.copy(status = ToolEventStatus.COMPLETED, completedAt = now + 1))))
        compose.mainClock.advanceTimeBy(1000)
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("preview_dots", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("preview_icon_web_reading", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertTextEquals("Source reading")
    }

    @Test fun aLongStepSaysThatItsResultIsAwaited() {
        compose.mainClock.autoAdvance = false
        show(input(listOf(search, reading.copy(startedAt = now - PREVIEW_LONG_STEP_SECONDS - 5)), active = true))
        compose.mainClock.advanceTimeBy(2000)
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertTextEquals("Waiting for tool results · Reading a web page · example.org")
    }

    @Test fun newStepsChangeTheTextInTheSameRowWithoutMovingIt() {
        compose.mainClock.autoAdvance = false
        val update = show(input(listOf(search.copy(status = ToolEventStatus.RUNNING, completedAt = null)), active = true))
        compose.mainClock.advanceTimeBy(1000)
        fun bounds() = compose.onNodeWithTag("preview_task_row").fetchSemanticsNode().let { it.id to it.boundsInRoot }
        fun icon() = compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).fetchSemanticsNode().let { it.id to it.boundsInRoot }
        val row = bounds()
        val squares = icon()
        update(input(listOf(search, reading), active = true))
        for (frame in 1..40) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals(row, bounds())
            assertEquals("The icon is the same node in the same place", squares, icon())
        }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertTextEquals("Reading a web page · example.org")
    }

    @Test fun theOpeningIsShownWithTheFirstRowAndASummaryUnderItsTask() {
        compose.mainClock.autoAdvance = false
        val opening = "Starting on “Which phone is best for travel?” I’ll gather the options first, then compare them."
        val start = note(opening, PreviewNotes.OPENING_ID)
        val update = show(input(timeline = listOf(start), active = true))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("preview_task_summary").assertTextEquals(opening).assertIsDisplayed()
        compose.onAllNodesWithTag("preview_task_row").assertCountEquals(1)
        val found = "Two phones support both networks. The cheaper one has the longer battery life."
        update(input(listOf(event(1, "web_search"), reading), listOf(start, tool(1), note(found, PreviewNotes.summaryId(1)), tool(2)), active = true))
        compose.mainClock.advanceTimeBy(1500)
        compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(2)
        val rows = compose.onAllNodesWithTag("preview_task_row").fetchSemanticsNodes().map { it.boundsInRoot }
        val text = compose.onNodeWithText(found).fetchSemanticsNode().boundsInRoot
        assertTrue("Between the finished and the running task", rows[0].bottom <= text.top && text.bottom <= rows[1].top)
    }

    @Test fun horizonModesKeepPreviewLinesAndSummariesThroughAgentHandoffsAndReducedMotion() {
        compose.mainClock.autoAdvance = false
        val opening = "I’ll inspect the current changes, then check their results."
        val finding = "The saved results confirm that both recovery checks passed."
        val records = input(
            listOf(event(1, "web_search"), reading),
            listOf(note(opening, PreviewNotes.OPENING_ID), tool(1), note(finding, PreviewNotes.summaryId(1)), tool(2)),
            active = true
        )
        val ordinary = PreviewTaskProjector().project(records)
        fun worker(id: String, kind: String, start: Long) =
            ModelInvocation(id, records.runId, "turn", "private-provider", "private-model", kind, 10, 20, startedAt = start)
        var calls by mutableStateOf(
            listOf(
                worker("writer", "primary", 0),
                worker("review", "ultra-advisor-approach", 1),
                worker("challenge", "ultra-advisor-challenge", 2)
            )
        )
        var tint by mutableStateOf(ReplyTint.Pro)
        var animate by mutableStateOf(true)
        var history by mutableStateOf(false)
        val background = Color(0xFF16171B)
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(LocalReplyTint provides tint, LocalReadingMotionEnabled provides animate) {
                    Surface(Modifier.width(360.dp), color = background) {
                        val feed = ordinary.withAgentPreviews(records.runId, calls, tint == ReplyTint.Ultra, true, false)
                        PreviewTaskGroups(
                            feed.groups,
                            records.toolEvents,
                            animate = animate,
                            opening = feed.opening,
                            history = history,
                            background = background
                        )
                    }
                }
            }
        }
        fun assertGroundedSummaries() {
            compose.onNodeWithText(opening).assertIsDisplayed()
            compose.onNodeWithText(finding).assertIsDisplayed()
            compose.onNodeWithText("private-provider", substring = true).assertDoesNotExist()
            compose.onNodeWithText("private-model", substring = true).assertDoesNotExist()
        }

        compose.mainClock.advanceTimeBy(1500)
        assertGroundedSummaries()
        compose.onNodeWithText("Reading a web page · example.org").assertIsDisplayed()
        compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(2)

        compose.runOnIdle { tint = ReplyTint.Ultra }
        compose.mainClock.advanceTimeBy(1500)
        assertGroundedSummaries()
        compose.onNodeWithText("Agent 1: Reading a web page · example.org").assertIsDisplayed()
        compose.onNodeWithText("Agent 2: Reviewing evidence").assertIsDisplayed()
        compose.onNodeWithText("Agent 3: Checking for gaps").assertIsDisplayed()
        compose.onAllNodesWithTag("preview_active_icon", useUnmergedTree = true).assertCountEquals(3)

        compose.runOnIdle {
            calls = calls.map { if (it.id == "review") it.copy(status = "COMPLETED") else it }
            animate = false
        }
        compose.mainClock.advanceTimeBy(1500)
        assertGroundedSummaries()
        compose.onNodeWithText("Agent 2: Response received").assertIsDisplayed()
        compose.onNodeWithText("The evidence review is ready for the main answer.").assertIsDisplayed()
        compose.onNodeWithText("Agent 3: Checking for gaps").assertIsDisplayed()
        compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(3)
        compose.onAllNodesWithTag("preview_active_icon", useUnmergedTree = true).assertCountEquals(2)

        publishBeforeFrame { history = true }
        compose.mainClock.advanceTimeByFrame()
        assertGroundedSummaries()
        compose.onNodeWithText("The evidence review is ready for the main answer.").assertIsDisplayed()
        compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(3)
        compose.onAllNodesWithTag("preview_active_icon", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag("preview_dots", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun textChangesNeverRestartTheClock() {
        compose.mainClock.autoAdvance = false
        lateinit var clock: PreviewClock
        var text by mutableStateOf("Reading the first file")
        compose.setContent {
            MaterialTheme {
                clock = rememberPreviewClock(live = true, visible = true)
                PreviewTaskRow(text, PreviewOperation.CODE_READING, live = true, clock = clock)
            }
        }
        compose.mainClock.advanceTimeBy(1500)
        val before = compose.runOnIdle { clock.millis }
        assertTrue("About 1,500 ms of motion, not $before", before in 1350..1500)
        compose.runOnIdle { text = "Reading the second file" }
        compose.mainClock.advanceTimeBy(480)
        val after = compose.runOnIdle { clock.millis }
        assertTrue("$before to $after", after - before in 430..496)
    }

    @Test fun motionPausesOffScreenAndContinuesFromTheSamePhase() {
        compose.mainClock.autoAdvance = false
        lateinit var clock: PreviewClock
        var visible by mutableStateOf(true)
        var live by mutableStateOf(true)
        compose.setContent { clock = rememberPreviewClock(live, visible) }
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        val paused = compose.runOnIdle { clock.millis }
        compose.mainClock.advanceTimeBy(3000)
        assertEquals(paused, compose.runOnIdle { clock.millis })
        compose.runOnIdle { visible = true }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(320)
        val resumed = compose.runOnIdle { clock.millis }
        assertTrue("$paused to $resumed", resumed - paused in 200..336)
        compose.runOnIdle { live = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        val settled = compose.runOnIdle { clock.millis }
        compose.mainClock.advanceTimeBy(3000)
        assertEquals("A finished task keeps no animation loop", settled, compose.runOnIdle { clock.millis })
    }

    @Test fun theGradientKeepsPanningWhileTheAppIsShortOfFrames() {
        val guard = dev.chungjungsoo.gptmobile.data.diagnostics.FrameEffectPressure.guard
        compose.mainClock.autoAdvance = false
        lateinit var clock: PreviewClock
        try {
            guard.observeCriticalStall(250_000_000L, 0L)
            compose.setContent { clock = rememberPreviewClock(live = true, visible = true) }
            compose.mainClock.advanceTimeBy(1000)
            compose.runOnIdle {
                assertTrue(guard.reduced.value)
                assertTrue(clock.animated)
                assertTrue("Panned for ${clock.millis} ms", clock.millis in 800L..1000L)
            }
        } finally {
            guard.recoverAfterCooldown(Long.MAX_VALUE)
        }
    }

    @Test fun aRowScrolledOutOfViewStopsMoving() {
        compose.mainClock.autoAdvance = false
        val scroll = androidx.compose.foundation.ScrollState(0)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(360.dp).height(400.dp).verticalScroll(scroll)) {
                    PreviewTaskFeedView(input(listOf(search, reading), active = true), animate = true)
                    Spacer(Modifier.height(3000.dp))
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag("preview_task_feed").assertIsDisplayed()
        compose.runOnIdle { scroll.dispatchRawDelta(1500f) }
        compose.mainClock.advanceTimeBy(64)
        // With nothing visible to animate, the whole tree becomes idle.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test fun reducedMotionShowsTheSameInformationWithoutMovement() {
        durationScale.scaleFactor = 0f
        compose.mainClock.autoAdvance = false
        lateinit var clock: PreviewClock
        var text by mutableStateOf("Reading the first file")
        compose.setContent {
            MaterialTheme {
                clock = rememberPreviewClock(live = true, visible = true)
                PreviewTaskRow(text, PreviewOperation.CODE_READING, live = true, clock = clock, onOpen = {})
            }
        }
        compose.mainClock.advanceTimeBy(2000)
        compose.runOnIdle {
            assertEquals(0L, clock.millis)
            assertFalse(clock.animated)
            text = "Reading the second file"
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertTextEquals("Reading the second file")
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("preview_chevron", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("preview_task_row").assertHasClickAction()
    }

    @Test fun rapidUpdatesReachTheNewestTextWithoutShowingEveryOne() {
        compose.mainClock.autoAdvance = false
        var text by mutableStateOf("Step 0")
        val shown = linkedSetOf<String>()
        compose.setContent {
            val value by rememberCoalescedText(text, PREVIEW_MINIMUM_READ_MILLIS, enabled = true)
            shown += value
        }
        compose.mainClock.advanceTimeByFrame()
        for (step in 1..40) {
            compose.runOnIdle { text = "Step $step" }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(48)
        }
        compose.mainClock.advanceTimeBy(1500)
        compose.runOnIdle {
            assertEquals("Step 40", shown.last())
            assertTrue("Showed ${shown.size} of 41 texts", shown.size in 3..6)
        }
    }

    @Test fun screenReadersGetOneQuietStateAndADescribedAction() {
        compose.mainClock.autoAdvance = false
        show(input(listOf(search, reading), active = true))
        compose.mainClock.advanceTimeBy(200)
        val row = compose.onNodeWithTag("preview_task_row").fetchSemanticsNode().config
        assertEquals("In progress", row.getOrNull(SemanticsProperties.StateDescription))
        assertEquals("Show the activity timeline", row.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label)
        assertEquals("Moving text must not be a live region", null, row.getOrNull(SemanticsProperties.LiveRegion))
        val state = compose.onNodeWithTag("preview_task_state").fetchSemanticsNode().config
        assertEquals(LiveRegionMode.Polite, state.getOrNull(SemanticsProperties.LiveRegion))
        assertNotNull(state.getOrNull(SemanticsProperties.ContentDescription))
    }

    // With the clock paused, publish snapshot writes before advancing it. The very
    // first frame after a handoff must already show the new text and palette.
    private fun publishBeforeFrame(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
    }

    @Test fun aHandoffFadesOnlyTheOldRowAndNeverDimsTheNewOne() {
        compose.mainClock.autoAdvance = false
        var phase by mutableStateOf(0)

        val accent = Color(0xFF8EE8DD)
        val grey = previewSettledInk(Color.Black)
        lateinit var first: State<Color>
        lateinit var second: State<Color>
        compose.setContent {
            first = rememberPreviewInk(phase == 0, true, accent, grey)
            second = rememberPreviewInk(phase == 1, true, accent, grey)
        }
        compose.mainClock.advanceTimeBy(32)
        publishBeforeFrame {
            assertEquals(accent, first.value)
            assertEquals(grey, second.value)
            phase = 1
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(accent, first.value)
            assertEquals(accent, second.value)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertTrue(first.value.green > grey.green && first.value.green < accent.green)
            assertEquals(1f, first.value.alpha, 0f)
            assertEquals(accent, second.value)
        }
        compose.mainClock.advanceTimeBy(550)
        publishBeforeFrame {
            assertEquals(grey, first.value)
            assertEquals(accent, second.value)
            phase = 0
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("Reactivation cannot fade in", accent, first.value) }
    }

    @Test fun themeSwitchAndReducedMotionNeverReplayAnOldHandoff() {
        compose.mainClock.autoAdvance = false
        val accent = Color(0xFF8EE8DD)
        var background by mutableStateOf(Color.Black)
        var active by mutableStateOf(false)
        var animate by mutableStateOf(true)
        lateinit var ink: State<Color>
        compose.setContent {
            ink = rememberPreviewInk(active, animate, accent, previewSettledInk(background))
        }
        compose.mainClock.advanceTimeBy(32)
        publishBeforeFrame {
            assertEquals(previewSettledInk(Color.Black), ink.value)
            background = Color.White
        }
        compose.mainClock.advanceTimeBy(32)
        publishBeforeFrame {
            assertEquals("No light grey on a new light surface", previewSettledInk(Color.White), ink.value)
            active = true
        }
        compose.mainClock.advanceTimeBy(64)
        publishBeforeFrame {
            assertEquals(accent, ink.value)
            active = false
        }
        compose.mainClock.advanceTimeBy(250)
        publishBeforeFrame { animate = false }
        compose.mainClock.advanceTimeBy(32)
        publishBeforeFrame {
            assertEquals(previewSettledInk(Color.White), ink.value)
            animate = true
        }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle { assertEquals(previewSettledInk(Color.White), ink.value) }
    }

    @Test fun resumingAfterStaticTextStartsWithTheLatestActivity() {
        compose.mainClock.autoAdvance = false
        var enabled by mutableStateOf(false)
        var text by mutableStateOf("Reading files")
        lateinit var shown: State<String>
        compose.setContent { shown = rememberCoalescedText(text, PREVIEW_MINIMUM_READ_MILLIS, enabled) }
        compose.mainClock.advanceTimeBy(32)
        publishBeforeFrame {
            assertEquals("Reading files", shown.value)
            text = "Running checks"
            enabled = true
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("Running checks", shown.value) }
    }

    @Test fun historyNeverReplaysTheLastLiveGradient() {
        val projected = PreviewTaskProjector().project(input(listOf(search, reading), active = true))
        assertTrue(projected.live)
        compose.setContent { MaterialTheme { PreviewTaskGroups(projected.groups, emptyList(), animate = true, history = true) } }
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("preview_dots", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("preview_active_icon", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("preview_task_state").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun liveIconAndDotsAnimateWhileTextPansAndSettlesToNeutralGrey() {
        compose.mainClock.autoAdvance = false
        var live by mutableStateOf(true)
        var accent by mutableStateOf(Color(0xFF0061A4))
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = accent)) {
                Surface(Modifier.width(320.dp), color = Color.White) {
                    PreviewTaskRow("Checking the retained test results", PreviewOperation.CI_CHECKS, live, rememberPreviewClock(live, visible = true))
                }
            }
        }
        fun pixels(tag: String = "preview_task_text"): Bitmap = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap()
        fun dominant(bitmap: Bitmap): Triple<Int, Int, Int> {
            var red = 0L
            var green = 0L
            var blue = 0L
            var count = 0
            for (x in 0 until bitmap.width) {
                for (y in 0 until bitmap.height) {
                    val pixel = bitmap.getPixel(x, y)
                    if (android.graphics.Color.luminance(pixel) < 0.35f) {
                        red += android.graphics.Color.red(pixel)
                        green += android.graphics.Color.green(pixel)
                        blue += android.graphics.Color.blue(pixel)
                        count++
                    }
                }
            }
            assertTrue("No text was drawn", count > 0)
            return Triple((red / count).toInt(), (green / count).toInt(), (blue / count).toInt())
        }
        compose.mainClock.advanceTimeBy(400)
        val first = pixels()
        val icon = pixels("preview_active_icon")
        val dots = pixels("preview_dots")
        compose.mainClock.advanceTimeBy(700)
        assertFalse("The gradient moves across the text", first.sameAs(pixels()))
        assertFalse("The live icon rotates", icon.sameAs(pixels("preview_active_icon")))
        assertFalse("Dots pulse independently", dots.sameAs(pixels("preview_dots")))
        dominant(first).let { (red, _, blue) -> assertTrue("Blue accent: $red, $blue", blue > red + 30) }
        compose.runOnIdle { accent = Color(0xFFBA1A1A) }
        compose.mainClock.advanceTimeBy(100)
        dominant(pixels()).let { (red, _, blue) -> assertTrue("Red accent: $red, $blue", red > blue + 30) }
        compose.runOnIdle { live = false }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1100)
        val settled = pixels()
        val expectedGreen = (previewSettledInk(Color.White).green * 255).toInt()
        dominant(settled).let { (red, green, blue) ->
            assertEquals(red, green)
            assertEquals(green, blue)
        }
        val darkestGreen = (0 until settled.width).minOf { x ->
            (0 until settled.height).minOf { y -> android.graphics.Color.green(settled.getPixel(x, y)) }
        }
        assertTrue("Expected green near $expectedGreen, got $darkestGreen", darkestGreen in (expectedGreen - 3)..(expectedGreen + 12))
        compose.mainClock.advanceTimeBy(700)
        assertTrue("A settled row is still", settled.sameAs(pixels()))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun liveAndSavedSummariesTrackThePaintedCanvasAcrossAllPresets() {
        compose.mainClock.autoAdvance = false
        var profile by mutableStateOf(NexusPalettes.dark.first())
        var history by mutableStateOf(false)
        val finding = PreviewSummary("finding", "check", "Recovery works offline. Both checks passed.", emptyList(), "finding")
        val opening = finding.copy(id = "opening", text = "I’ll check recovery. Then I’ll verify the backup.")
        val checked = PreviewTaskGroup(
            "check",
            "run",
            "Checked results",
            null,
            PreviewOperation.THINKING,
            null,
            PreviewTaskState.COMPLETED,
            emptyList(),
            summary = finding
        )
        val active = checked.copy(id = "next", title = "Checking recovery", state = PreviewTaskState.ACTIVE, summary = null, live = true)
        val groups = listOf(checked, active)
        compose.setContent {
            GPTMobileTheme(themeMode = profile.mode, customPalette = profile.palette) {
                SettingsGlassBackdropHost(settings = false) {
                    PreviewTaskGroups(groups, emptyList(), animate = true, opening = opening, history = history)
                }
            }
        }
        compose.mainClock.advanceTimeBy(80)
        // Retain both summary IDs while switching the palette and reopening history.
        for (restored in listOf(false, true)) {
            for (preset in ThemePresets.profiles) {
                publishBeforeFrame {
                    profile = preset
                    history = restored
                }
                compose.mainClock.advanceTimeByFrame()
                val summaries = compose.onAllNodesWithTag("preview_task_summary", useUnmergedTree = true)
                summaries.assertCountEquals(2)
                val expected = if (preset.mode == ThemeMode.DARK) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                for (index in 0..1) {
                    val image = summaries[index].assertIsDisplayed().captureToImage()
                    val pixels = IntArray(image.width * image.height)
                    image.readPixels(pixels)
                    val label = "${preset.name} history=$restored paragraph=$index"
                    assertTrue("Wrong canvas on $label", pixels.count { it == preset.palette.background.toInt() } > pixels.size / 2)
                    assertTrue("Missing opaque glyphs on $label", pixels.count { it == expected } > 5)
                }
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun githubSummariesUseThePaintedBackdropAcrossThemeChanges() {
        var dark by mutableStateOf(true)
        val opening = PreviewSummary("opening", "repo", "I’ll check the available GitHub tools.", emptyList(), "opening")
        val result = PreviewSummary("result", "repo", "The repository has two open issues.", emptyList(), "result")
        val groups = listOf(
            PreviewTaskGroup(
                "repo", "run", "Repository investigation", null, PreviewOperation.GITHUB_OPERATION, null,
                PreviewTaskState.COMPLETED, emptyList(), summary = result
            ),
            PreviewTaskGroup(
                "map", "run", "Source map", "Mapping the source", PreviewOperation.CODE_GRAPH, PreviewOperation.CODE_GRAPH,
                PreviewTaskState.ACTIVE, emptyList(), live = true
            )
        )
        compose.setContent {
            val scheme = if (dark) darkColorScheme(background = Color(0xFF040A0E), primary = Color.Cyan) else lightColorScheme(background = Color.White)
            MaterialTheme(colorScheme = scheme) {
                // Navigation paints the base once and makes the nested Material background transparent.
                SettingsGlassBackdropHost(settings = false) {
                    PreviewTaskGroups(groups, emptyList(), animate = false, opening = opening)
                }
            }
        }
        fun assertTextColor(tag: String, index: Int, expected: Color) {
            val image = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[index].captureToImage()
            val pixels = IntArray(image.width * image.height)
            image.readPixels(pixels)
            val matches = pixels.count {
                val ink = Color(it)
                abs(ink.red - expected.red) < .04f && abs(ink.green - expected.green) < .04f && abs(ink.blue - expected.blue) < .04f
            }
            assertTrue("Expected $expected in $tag[$index], found $matches matching pixels", matches >= 10)
        }
        for (isDark in listOf(true, false, true)) {
            compose.runOnIdle { dark = isDark }
            val foreground = if (isDark) Color.White else Color.Black
            assertTextColor("preview_task_summary", 0, foreground)
            assertTextColor("preview_task_summary", 1, foreground)
            assertTextColor("preview_task_text", 0, if (isDark) Color(0xFFA6A6A6) else Color(0xFF646464))
            if (isDark) assertTextColor("preview_task_text", 1, Color.Cyan)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onlyTheNewestLiveTextPansAndBothSummaryKindsRemainWhiteInHistory() {
        compose.mainClock.autoAdvance = false
        var history by mutableStateOf(false)
        val task = PreviewTaskProjector().project(input(listOf(search, reading), active = true)).groups.single()
        val summary = PreviewSummary("finding", task.id, "The game keeps a backup. It loads automatically.", emptyList(), "finding")
        val opening = summary.copy(id = "opening", text = "I’ll check where progress is saved. Then I’ll check recovery.")
        val groups = listOf(task.copy(summary = summary), task.copy(id = "next", activeText = "Checking the latest recovery test results"))
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, primary = Color(0xFF8EE8DD))) {
                Surface(Modifier.width(320.dp), color = Color.Black) {
                    PreviewTaskGroups(groups, emptyList(), animate = true, opening = opening, history = history)
                }
            }
        }
        fun pixels(tag: String, index: Int) = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[index].captureToImage().asAndroidBitmap()
        fun assertWhite(bitmap: Bitmap) {
            val brightest = (0 until bitmap.width).maxOf { x ->
                (0 until bitmap.height).maxOf { y ->
                    val pixel = bitmap.getPixel(x, y)
                    minOf(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel), android.graphics.Color.blue(pixel))
                }
            }
            assertTrue("Expected full white text, got $brightest", brightest >= 245)
        }
        compose.mainClock.advanceTimeBy(400)
        val previous = pixels("preview_task_text", 0)
        val current = pixels("preview_task_text", 1)
        val paragraphs = List(2) { pixels("preview_task_summary", it).also(::assertWhite) }
        compose.mainClock.advanceTimeBy(700)
        assertTrue(previous.sameAs(pixels("preview_task_text", 0)))
        assertFalse(current.sameAs(pixels("preview_task_text", 1)))
        publishBeforeFrame { history = true }
        compose.mainClock.advanceTimeBy(1200)
        compose.onAllNodesWithTag("preview_active_icon", useUnmergedTree = true).assertCountEquals(0)
        paragraphs.forEachIndexed { index, original ->
            val restored = pixels("preview_task_summary", index)
            assertWhite(restored)
            assertTrue(original.sameAs(restored))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aWholeTaskHistoryRendersInBothThemes() {
        compose.mainClock.autoAdvance = false
        var theme by mutableStateOf(ThemeMode.DARK)
        val events = listOf(
            event(1, "github_context", """{"action":"status"}"""),
            event(2, "github_issue", """{"action":"list"}"""),
            event(3, "github_ci", """{"action":"logs","job_id":77}"""),
            event(4, "github_ci", """{"action":"jobs","run_id":9}"""),
            event(5, "web_search"),
            event(6, "github_read", """{"path":"app/src/Gateway.kt"}""", ToolEventStatus.RUNNING)
        )
        val timeline = listOf(tool(1), tool(2)) +
            finding("The diagnostic reports show recurring connection failures and stalled queues. Four of the six reports name the same Gateway timeout.") +
            tool(3) + tool(4) + tool(5) + tool(6)
        compose.setContent {
            GPTMobileTheme(themeMode = theme) {
                Surface {
                    Column(Modifier.width(380.dp).padding(16.dp).testTag("preview_render")) { PreviewTaskFeedView(input(events, timeline, active = true), animate = true) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1500)
        fun capture(name: String) {
            val bitmap = compose.onNodeWithTag("preview_render").captureToImage().asAndroidBitmap()
            assertTrue(bitmap.width > 300 && bitmap.height > 120)
            val file = File("build/reports/reliability-ui/$name.png").apply { parentFile.mkdirs() }
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        capture("preview-tasks-dark")
        compose.mainClock.advanceTimeBy(1200)
        capture("preview-tasks-dark-panned")
        compose.runOnIdle { theme = ThemeMode.LIGHT }
        compose.mainClock.advanceTimeBy(600)
        capture("preview-tasks-light")
    }
}
