package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.finding
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.input
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.project
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.tool
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import java.io.File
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewTimelineSheetTest {
    @get:Rule val compose = createComposeRule()

    private fun history(count: Int, live: Boolean = false) = input(
        (1..count).map { event(it, "read_url", """{"url":"https://site$it.example/"}""", if (live && it == count) ToolEventStatus.RUNNING else ToolEventStatus.COMPLETED) },
        active = live
    )

    private fun visible(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun step(text: String) = compose.onNode(hasTestTag("preview_timeline_entry") and hasText(text, substring = true))
    private fun top() = compose.onNodeWithTag("preview_timeline_sheet").fetchSemanticsNode().boundsInRoot.top
    private fun screen() = compose.onNodeWithTag("preview_sheet_scrim").fetchSemanticsNode().boundsInRoot.height

    private fun open(initial: PreviewTaskInput): (PreviewTaskInput) -> Unit {
        var shown by mutableStateOf(initial)
        compose.setContent { MaterialTheme { Column(Modifier.width(360.dp)) { PreviewTaskFeedView(shown, animate = false) } } }
        compose.onNodeWithTag("preview_task_row").performClick()
        compose.waitForIdle()
        return { next ->
            compose.runOnIdle { shown = next }
            compose.waitForIdle()
        }
    }

    @Test fun tappingARowOpensItsStepsInOrderJustBelowTheMiddle() {
        val events = listOf(
            event(1, "read_url", """{"url":"https://first.example/"}"""),
            event(2, "read_url", """{"url":"https://one.example/"}""", ToolEventStatus.FAILED, isError = true, error = "SOURCE_ACCESS_BLOCKED"),
            event(3, "read_url", """{"url":"https://two.example/"}""", completed = 128)
        )
        open(input(events))
        assertTrue("Opens at ${1 - top() / screen()} of the screen", 1 - top() / screen() in 0.45f..0.48f)
        val tops = listOf("Reading a web page · first.example", "Reading a web page · one.example", "Reading a web page · two.example").map { step(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        step("The website refused access.").assertExists()
        step("Did not finish").assertExists()
        step("25 s").assertExists()
    }

    @Test fun theSheetSlidesInAndCanBeExpandedCollapsedAndDismissed() {
        compose.mainClock.autoAdvance = false
        var closed = 0
        val group = project(history(30)).groups.single()
        compose.setContent { MaterialTheme { PreviewTimelineSheet(group, null) { closed++ } } }
        compose.mainClock.advanceTimeBy(48)
        val entering = top()
        compose.mainClock.advanceTimeBy(100)
        assertTrue("It rises from the bottom", top() < entering)
        compose.mainClock.advanceTimeBy(450)
        val resting = top()
        assertEquals(screen() * (1 - PREVIEW_SHEET_DEFAULT), resting, 2f)
        compose.onNodeWithTag("preview_sheet_header").performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f, durationMillis = 100) }
        compose.mainClock.advanceTimeBy(800)
        assertEquals(screen() * (1 - PREVIEW_SHEET_EXPANDED), top(), 2f)
        compose.onNodeWithTag("preview_sheet_header").performTouchInput { swipeDown(startY = centerY, endY = centerY + 200f, durationMillis = 100) }
        compose.mainClock.advanceTimeBy(800)
        assertEquals("One downward swipe returns to the default height", resting, top(), 2f)
        assertEquals(0, closed)
        compose.onNodeWithTag("preview_sheet_header").performTouchInput { swipeDown(startY = centerY, endY = centerY + 250f, durationMillis = 100) }
        compose.mainClock.advanceTimeBy(800)
        assertEquals(1, closed)
    }

    @Test fun theCloseButtonTheDimmedAreaAndBackAllCloseIt() {
        val update = open(history(3))
        compose.onNodeWithTag("preview_sheet_close").performClick()
        compose.waitForIdle()
        assertFalse(visible("preview_timeline_sheet"))
        compose.onNodeWithTag("preview_task_row").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("preview_sheet_scrim").performTouchInput { down(androidx.compose.ui.geometry.Offset(50f, 50f)).also { up() } }
        compose.waitForIdle()
        assertFalse(visible("preview_timeline_sheet"))
        compose.onNodeWithTag("preview_task_row").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { org.robolectric.shadows.ShadowDialog.getLatestDialog().let { dialog -> (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() } }
        compose.waitForIdle()
        assertFalse(visible("preview_timeline_sheet"))
        update(history(4))
        assertTrue(visible("preview_task_row"))
    }

    @Test fun anOpenTimelineGrowsWhileTheRunContinues() {
        val update = open(history(3, live = true))
        assertTrue(visible("preview_active_icon") || compose.onAllNodesWithTag("preview_timeline_entry").fetchSemanticsNodes().size == 3)
        update(history(5, live = true))
        step("Reading a web page · site5.example").assertExists()
        step("Reading a web page · site1.example").assertExists()
        update(history(5))
        assertTrue("The sheet stays open when the run ends", visible("preview_timeline_sheet"))
    }

    @Test fun readingEarlierStepsPausesFollowingUntilTheReaderReturns() {
        val update = open(history(40, live = true))
        step("Reading a web page · site40.example").assertExists()
        compose.onNodeWithTag("preview_timeline").performTouchInput { swipeDown(startY = top + 20f, endY = bottom - 20f, durationMillis = 400) }
        compose.waitForIdle()
        if (!visible("preview_timeline_sheet")) throw AssertionError("Scrolling history must not close the sheet")
        val anchor = compose.onAllNodesWithTag("preview_timeline_entry").fetchSemanticsNodes().first()
        val before = anchor.boundsInRoot.top
        update(history(44, live = true))
        assertEquals("New steps do not move what is being read", before, compose.onAllNodesWithTag("preview_timeline_entry").fetchSemanticsNodes().first().boundsInRoot.top, 0.5f)
        assertFalse(compose.onAllNodesWithTag("preview_timeline_entry").fetchSemanticsNodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { "site44" in it.text } })
        compose.onNodeWithTag("preview_return_to_latest").performClick()
        compose.waitForIdle()
        step("Reading a web page · site44.example").assertExists()
        assertFalse(visible("preview_return_to_latest"))
        update(history(46, live = true))
        step("Reading a web page · site46.example").assertExists()
    }

    @Test fun thousandsOfStepsComposeOnlyWhatIsVisible() {
        open(history(3000))
        val composed = compose.onAllNodesWithTag("preview_timeline_entry").fetchSemanticsNodes().size
        assertTrue("$composed entries for 3,000 steps", composed in 3..40)
    }

    @Test fun theSheetSurvivesItsRowLeavingTheScreen() {
        val controller = PreviewTimelineController()
        val group = project(history(3, live = true)).groups.single()
        controller.open(group)
        // Another row publishing its own tasks never replaces the open one.
        controller.publish(listOf(group.copy(id = "other", title = "Other")))
        assertEquals(group, controller.group)
        val next = project(history(4, live = true)).groups.single()
        controller.publish(listOf(next))
        assertEquals(4, controller.group?.activities?.size)
        controller.close()
        controller.publish(listOf(next))
        assertEquals(null, controller.group)
    }

    @Test fun anOpenTimelineReturnsAfterTheActivityIsRecreated() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MaterialTheme { Column(Modifier.width(360.dp)) { PreviewTaskFeedView(history(3), animate = false) } } }
        compose.onNodeWithTag("preview_task_row").performClick()
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertTrue(visible("preview_timeline_sheet"))
        step("Reading a web page · site3.example").assertExists()
    }

    @Test fun theHandleOffersExpandAndCollapseToAssistiveTechnology() {
        open(history(30))
        val resting = top()
        val handle = compose.onNodeWithText("Drag handle").runCatching { fetchSemanticsNode() }.getOrNull()
            ?: compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Drag handle")).fetchSemanticsNodes().single()
        assertNotNull(handle.config.getOrNull(SemanticsActions.Expand))
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Drag handle")).performSemanticsAction(SemanticsActions.Expand)
        compose.waitForIdle()
        assertTrue(top() < resting)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Drag handle")).performSemanticsAction(SemanticsActions.Collapse)
        compose.waitForIdle()
        assertEquals(resting, top(), 2f)
    }

    @Test fun factsDescribeRecordedStatesOnly() {
        val failed = project(input(listOf(event(1, "read_url", status = ToolEventStatus.FAILED, isError = true), event(2, "read_url", completed = 175)))).groups.single().activities
        assertEquals("Failed, then worked on a later attempt · 1 s", previewActivityFacts(failed.first()))
        assertEquals("Attempt 2 · 1 min 13 s", previewActivityFacts(failed.last()))
        assertEquals("Interrupted", previewActivityFacts(failed.first().copy(state = PreviewTaskState.INTERRUPTED, recovered = false, completedAt = null)))
        assertEquals("", previewActivityFacts(failed.last().copy(attempt = 1, completedAt = null)))
    }

    @Test fun theTimelineRendersInBothThemes() {
        val events = listOf(
            event(1, "github_context", """{"action":"status"}"""),
            event(2, "github_issue", """{"action":"list"}""", completed = 114),
            event(3, "github_ci", """{"action":"logs","job_id":77}""", ToolEventStatus.FAILED, isError = true, error = "GITHUB_TRANSIENT_NETWORK"),
            event(4, "github_ci", """{"action":"logs","job_id":77}""", completed = 131),
            event(5, "github_read", """{"path":"app/src/Gateway.kt"}""", ToolEventStatus.RUNNING)
        )
        val timeline = events.dropLast(1).map { tool(it.sequence) } + finding("Four of the six reports name the same Gateway timeout. The queue stops after the third retry.", modelAuthored = false) + tool(5)
        val group: PreviewTaskGroup = project(input(events, timeline, active = true)).groups.last { it.activities.size > 1 }
        var theme by mutableStateOf(ThemeMode.DARK)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            GPTMobileTheme(themeMode = theme) {
                Surface {
                    Box(Modifier.width(380.dp).height(420.dp).testTag("preview_timeline_render")) { PreviewTimeline(group, motion = false) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(900)
        fun capture(name: String): Bitmap {
            val bitmap = compose.onNodeWithTag("preview_timeline_render").captureToImage().asAndroidBitmap()
            val file = File("build/reports/reliability-ui/$name.png").apply { parentFile.mkdirs() }
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return bitmap
        }
        val dark = capture("preview-timeline-dark")
        compose.runOnIdle { theme = ThemeMode.LIGHT }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        val light = capture("preview-timeline-light")
        fun background(bitmap: Bitmap) = android.graphics.Color.luminance(bitmap.getPixel(bitmap.width - 2, bitmap.height - 2))
        assertTrue("Dark ${background(dark)}, light ${background(light)}", background(dark) < 0.1f && background(light) > 0.7f)
    }
}
