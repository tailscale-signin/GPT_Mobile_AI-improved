package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.data.preview.PreviewWait
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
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
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h800dp-mdpi")
class ChatReplyMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyRealDeliveryCanDismissWork() {
        assertTrue(replyDelivered(AgentRunStatus.COMPLETED, true, false, false))
        assertTrue(replyDelivered(null, true, false, false))
        assertFalse(replyDelivered(AgentRunStatus.COMPLETED, false, false, false))
        assertFalse(replyDelivered(AgentRunStatus.COMPLETED, true, true, false))
        assertFalse(replyDelivered(AgentRunStatus.COMPLETED, true, false, true))
        val pending = setOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_REMOTE_JOB)
        for (status in AgentRunStatus.terminal + pending - AgentRunStatus.COMPLETED) {
            assertFalse(status, replyDelivered(status, true, false, false))
        }
    }

    @Test fun previewFadesBeforeTheGapClosesAndTheAnswerIsOpaqueBeforeTheEnd() {
        assertEquals(1000, PREVIEW_MERGE_MS)
        assertEquals(1f, previewExitAlpha(0f), 0f)
        assertEquals(.5f, previewExitAlpha(.3f), .001f)
        assertEquals(0f, previewExitAlpha(.6f), 0f)
        assertEquals(1f, previewHeightFraction(.4f), 0f)
        assertEquals(.5f, previewHeightFraction(.7f), .001f)
        assertEquals(0f, previewHeightFraction(1f), 0f)
        assertEquals(0f, answerEntryAlpha(.2f), 0f)
        assertEquals(1f, answerEntryAlpha(.75f), .001f)
    }

    @Test fun backingStaysBetweenSurfaceAndFaceInBothThemes() {
        for ((surface, face) in listOf(Color(0xFF040A0E) to Color(0xFF1D3233), Color.White to Color(0xFFD7EFFA))) {
            val backing = promptBackingColor(surface, face).luminance()
            assertTrue(backing > minOf(surface.luminance(), face.luminance()))
            assertTrue(backing < maxOf(surface.luminance(), face.luminance()))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun previewMotionFollowsItsOwnViewportAfterTheModeLogoScrollsAway() {
        compose.mainClock.autoAdvance = false
        lateinit var scroll: ScrollState
        val background = Color(0xFF16171B)
        val group = PreviewTaskGroup(
            "source-reading", "visible-preview", "Reading source files", "Reading the current repository changes",
            PreviewOperation.CODE_READING, PreviewOperation.CODE_READING, PreviewTaskState.ACTIVE, emptyList(), live = true
        )
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                scroll = rememberScrollState()
                Surface(Modifier.size(320.dp, 240.dp).testTag("mode_preview_viewport"), color = background) {
                    CompositionLocalProvider(LocalReplyTint provides ReplyTint.Pro, LocalReadingMotionEnabled provides true) {
                        Column(Modifier.verticalScroll(scroll)) {
                            ChatReplyPresentation(
                                identity = "visible-preview",
                                input = PreviewTaskInput("visible-preview", emptyList(), emptyList(), runStatus = AgentRunStatus.RUNNING, active = true),
                                combined = PreviewTaskFeed(listOf(group)),
                                events = emptyList(),
                                timing = null,
                                delivered = false,
                                pending = true,
                                running = true,
                                animate = true,
                                hasError = false,
                                showOutcome = false,
                                diagnostics = false,
                                debugExpanded = false,
                                onDebugChange = {},
                                icon = { Box(Modifier.size(40.dp).testTag("mode_scope_logo")) },
                                previewBackground = background
                            ) {
                                Box(Modifier.height(900.dp))
                            }
                        }
                    }
                }
            }
        }
        advanceFrames(160)
        val logo = compose.onNodeWithTag("mode_scope_logo", useUnmergedTree = true)
        val text = compose.onNodeWithTag("preview_task_text", useUnmergedTree = true)
        val viewportTop = compose.onNodeWithTag("mode_preview_viewport").fetchSemanticsNode().boundsInRoot.top
        val justPastLogo = logo.fetchSemanticsNode().boundsInRoot.bottom - viewportTop + 2f
        compose.runOnIdle { scroll.dispatchRawDelta(justPastLogo) }
        advanceFrames(80)
        logo.assertIsNotDisplayed()
        text.assertIsDisplayed()

        fun textPixels(): IntArray {
            val image = text.captureToImage()
            return IntArray(image.width * image.height).also { image.readPixels(it) }
        }
        val first = textPixels()
        advanceFrames(480)
        assertFalse("A visible preview must keep shimmering after its logo leaves the viewport", first.contentEquals(textPixels()))

        compose.runOnIdle { scroll.dispatchRawDelta(240f) }
        advanceFrames(80)
        logo.assertIsNotDisplayed()
        text.assertIsNotDisplayed()
        // PreviewTaskFeedViewTest.motionPausesOffScreenAndContinuesFromTheSamePhase
        // directly verifies the clock stops. This integration test uses the real
        // viewport and avoids counting unrelated global snapshot mutations.
    }

    private var completed by mutableStateOf(false)
    private var delivered by mutableStateOf(false)
    private var controls by mutableStateOf(false)
    private var replyId by mutableStateOf("r")
    private var timing by mutableStateOf<GenerationTiming?>(GenerationTiming(100, 108))

    // Android measures the collapsing preview and the incoming history outside the
    // animation clock. Let the host lay out each frame before sampling its bounds.
    private fun advanceFrames(millis: Long) {
        val until = compose.mainClock.currentTime + millis
        while (compose.mainClock.currentTime < until) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun showReply(motion: Boolean = true, withToolbar: Boolean = false, live: Boolean = false) {
        val summary = PreviewSummary("summary", "step", "Checked the saved results.", emptyList(), "public")
        val group = PreviewTaskGroup(
            "step", "r", "Checking results", null, PreviewOperation.THINKING, null,
            if (live) PreviewTaskState.ACTIVE else PreviewTaskState.COMPLETED, emptyList(), summary, live = live
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalChatControlsVisible provides controls, LocalReadingMotionEnabled provides motion) {
                    val reply: @Composable () -> Unit = {
                        Column {
                            ChatReplyPresentation(
                                identity = replyId,
                                input = PreviewTaskInput(
                                    "r",
                                    emptyList(),
                                    emptyList(),
                                    runStatus = if (completed) AgentRunStatus.COMPLETED else AgentRunStatus.RUNNING,
                                    active = !completed,
                                    answerVisible = delivered
                                ),
                                combined = if (completed && !delivered) PreviewTaskFeed.EMPTY else PreviewTaskFeed(listOf(group)),
                                events = emptyList(),
                                timing = timing,
                                delivered = delivered,
                                pending = !completed,
                                running = !completed,
                                animate = true,
                                hasError = false,
                                showOutcome = false,
                                diagnostics = false,
                                debugExpanded = false,
                                onDebugChange = { error("Preview history must not open diagnostics") },
                                icon = { Box(Modifier.size(40.dp).testTag("glyph")) }
                            ) {
                                if (delivered) Text("Final answer", Modifier.testTag("answer"))
                            }
                        }
                    }
                    if (withToolbar) {
                        ResponseActionHost(replyId, emptyList(), null, allowHighlight = false, timestamp = "12:00", reserveToolbar = true, content = reply)
                    } else {
                        reply()
                    }
                }
            }
        }
    }

    @Test fun completionBeforeTextStillMergesThenHistoryOpensAboveTheAnswer() {
        compose.mainClock.autoAdvance = false
        showReply()
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("reply_preview_toggle").assertDoesNotExist()
        compose.runOnIdle { completed = true }
        advanceFrames(100)
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.runOnIdle { delivered = true }
        advanceFrames(200)
        val before = bounds("answer").top
        advanceFrames(900)
        assertTrue(bounds("answer").top < before)
        compose.onNodeWithTag("preview_task_feed").assertDoesNotExist()
        compose.onNodeWithText("Final answer").assertIsDisplayed()
        compose.runOnIdle { controls = true }
        advanceFrames(80)
        val entering = bounds("reply_preview_toggle")
        advanceFrames(1550)
        assertTrue(entering.top > bounds("reply_preview_toggle").top)
        assertEquals(bounds("glyph").center.y, bounds("reply_preview_toggle").center.y, 1f)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("reply_preview_toggle").performClick()
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onNodeWithText("Final answer").assertIsDisplayed()
        compose.runOnIdle { controls = false }
        compose.onNodeWithTag("preview_task_feed").assertDoesNotExist()
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
    }

    @Test fun summaryRaisesDurationAndSecondTapReversesWithoutMovingContent() {
        compose.mainClock.autoAdvance = false
        showReply()
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        fun tap() = compose.onNodeWithTag("preview_task_summary").performTouchInput { click() }
        val origin = bounds("glyph") to bounds("preview_task_summary")
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        assertEquals(1_000, REPLY_DURATION_MILLIS)
        assertEquals(.4f, REPLY_DURATION_ALPHA, 0f)
        tap()
        advanceFrames(400)
        val rising = bounds("response_elapsed")
        advanceFrames(700)
        compose.onNodeWithText("Worked for 8s").assertIsDisplayed()
        val shown = bounds("response_elapsed")
        assertTrue(rising.top > shown.top)
        assertTrue(shown.bottom <= bounds("glyph").top)
        assertEquals(origin, bounds("glyph") to bounds("preview_task_summary"))
        tap()
        advanceFrames(400)
        assertTrue(bounds("response_elapsed").top > shown.top)
        advanceFrames(700)
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        assertEquals(origin, bounds("glyph") to bounds("preview_task_summary"))
    }

    @Test fun answerAndHistoryShareOnlyTheirOwnDurationEvenWithControlsPinned() {
        completed = true
        delivered = true
        controls = true
        showReply(motion = false)
        fun tapAnswer() = compose.onNodeWithTag("answer").performTouchInput { click() }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        tapAnswer()
        compose.onNodeWithText("Worked for 8s").assertIsDisplayed()
        compose.onNodeWithTag("reply_preview_toggle").performClick()
        compose.onNodeWithTag("preview_task_summary").performTouchInput { click() }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        tapAnswer()
        compose.onNodeWithText("Worked for 8s").assertIsDisplayed()
        compose.runOnIdle { replyId = "next" }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.runOnIdle { timing = null }
        tapAnswer()
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithText("Time unavailable").assertDoesNotExist()
    }

    @Test fun summaryTapDoesNotCloseHistoryOrToggleTheResponseToolbar() {
        completed = true
        delivered = true
        showReply(motion = false, withToolbar = true)
        compose.onNodeWithTag("answer").performTouchInput { click() }
        compose.onNodeWithTag("response_time").assertIsDisplayed()
        compose.onNodeWithText("Worked for 8s").assertIsDisplayed()
        compose.onNodeWithTag("reply_preview_toggle").performClick()
        compose.onNodeWithTag("preview_task_summary").performTouchInput { click() }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onNodeWithTag("response_time").assertIsDisplayed()
        compose.onNodeWithTag("answer").performTouchInput { click() }
        compose.onNodeWithText("Worked for 8s").assertIsDisplayed()
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onNodeWithTag("answer").performTouchInput { click() }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onNodeWithTag("reply_preview_toggle").performClick()
        compose.onNodeWithTag("answer").performTouchInput { click() }
        compose.onNodeWithTag("response_time").assertDoesNotExist()
    }

    @Test fun savedCombinedWaitOnlyLooksLiveWhileItsOwnRunIsObservedAndNoWorkerIsActive() {
        var observed by mutableStateOf(false)
        var worker by mutableStateOf(false)
        val wait = PreviewWait("Waiting for provider", PreviewOperation.PROVIDER_WAIT)
        compose.setContent { MaterialTheme { CombinedWaitPreview(wait, observed, worker, animate = false) } }
        val dots = compose.onNodeWithTag("preview_dots", useUnmergedTree = true)
        compose.onNodeWithText(wait.text).assertIsDisplayed()
        dots.assertDoesNotExist()
        compose.runOnIdle { observed = true }
        dots.assertIsDisplayed()
        compose.runOnIdle { worker = true }
        dots.assertDoesNotExist()
        compose.runOnIdle { worker = false }
        dots.assertIsDisplayed()
        compose.runOnIdle { observed = false }
        dots.assertDoesNotExist()
        compose.onNodeWithText(wait.text).assertIsDisplayed()
    }

    @Test fun retainedStepsLoseTheirLiveIndicatorsWhileWaitingForDelivery() {
        compose.mainClock.autoAdvance = false
        showReply(live = true)
        compose.onNodeWithTag("preview_dots", useUnmergedTree = true).assertExists()
        compose.runOnIdle { completed = true }
        advanceFrames(80)
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onNodeWithTag("preview_dots", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { delivered = true }
        advanceFrames(160)
        compose.onNodeWithTag("preview_dots", useUnmergedTree = true).assertDoesNotExist()
        advanceFrames(1_000)
        compose.onNodeWithTag("preview_task_feed").assertDoesNotExist()
    }

    @Test fun draggingBackToTheStartOrUsingTwoFingersCannotToggleTimeOrActions() {
        completed = true
        delivered = true
        showReply(motion = false, withToolbar = true)
        val answer = compose.onNodeWithTag("answer")
        answer.performTouchInput {
            down(center)
            moveTo(center + Offset(32f, 0f))
            moveTo(center)
            up()
        }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("response_time").assertDoesNotExist()
        answer.performTouchInput {
            down(0, center)
            down(1, center + Offset(8f, 0f))
            up(1)
            up(0)
        }
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        compose.onNodeWithTag("response_time").assertDoesNotExist()
        answer.performTouchInput { click() }
        compose.onNodeWithTag("response_elapsed").assertIsDisplayed()
        compose.onNodeWithTag("response_time").assertIsDisplayed()
    }

    @Test fun longPressAndInterruptedAnimationDoNotLeaveTheDurationVisible() {
        compose.mainClock.autoAdvance = false
        completed = true
        delivered = true
        showReply()
        val answer = compose.onNodeWithTag("answer")
        answer.performTouchInput {
            down(center)
            advanceEventTime(1_200)
            up()
        }
        advanceFrames(100)
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
        answer.performTouchInput { click() }
        advanceFrames(240)
        compose.onNodeWithTag("response_elapsed").assertExists()
        answer.performTouchInput { click() }
        // A quarter of the way up takes a quarter of a second to reverse.
        advanceFrames(340)
        compose.onNodeWithTag("response_elapsed").assertDoesNotExist()
    }

    @Test fun reducedMotionSkipsMergeAndDoesNotRemoveHistoryAccess() {
        compose.mainClock.autoAdvance = false
        showReply(motion = false)
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.runOnIdle {
            controls = true
            completed = true
            delivered = true
        }
        advanceFrames(80)
        compose.onNodeWithTag("preview_task_feed").assertDoesNotExist()
        compose.onNodeWithTag("reply_preview_toggle").performClick()
        advanceFrames(80)
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
    }
}
