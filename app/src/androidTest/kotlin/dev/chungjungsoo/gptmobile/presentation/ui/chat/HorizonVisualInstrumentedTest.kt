package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.presentation.common.AppSceneBackground
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import java.io.File
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Native component fixtures for review, not complete ChatScreen, device FPS or battery qualification. */
class HorizonVisualInstrumentedTest {
    // The acceptance emulator disables system animations. Exercise production motion at normal speed.
    @get:Rule val compose = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        }
    )

    private var mounted: Fixture? = null

    @After fun releaseLifecycleOwner() {
        mounted?.let { fixture ->
            compose.runOnUiThread { fixture.owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
        }
    }

    @Test fun proIconStaysSteadyUntilGenerationAndAfterCompletion() {
        val fixture = show(IntelligenceEffort.PRO, Phase.IDLE)
        openHistory()
        assertPublicPreview()
        val idle = iconFrame()
        assertTrue("Idle PRO keeps blue light outside the original logo", hasBlueHalo(idle))
        val selectedSlider = frame("horizon_slider")
        saveReview("pro-idle")
        for (millis in listOf(367L, 911L)) {
            advance(millis)
            assertSame("Idle PRO must stay still while its selected slider animates", idle, iconFrame())
        }
        assertDifferent("The selected PRO slider is a moving negative control", selectedSlider, frame("horizon_slider"))

        change { fixture.phase = Phase.GENERATING }
        advance(1567)
        assertPublicPreview()
        val generating = iconFrame()
        saveReview("pro-generating")
        advance(719)
        assertDifferent("The real PRO icon pulses during generation", generating, iconFrame())
        saveReview("pro-generating-later")

        completeAndOpenHistory(fixture)
        assertPublicPreview()
        val completed = iconFrame()
        assertSame("Completion returns PRO to the same steady blue halo", idle, completed)
        saveReview("pro-completed")
        for (millis in listOf(383L, 1091L)) {
            advance(millis)
            assertSame("Delivered PRO has no residual pulse", completed, iconFrame())
        }
    }

    @Test fun ultraCosmosContinuesAtIdleAfterCompletion() {
        val fixture = show(IntelligenceEffort.ULTRA, Phase.GENERATING)
        assertPublicPreview()
        val activeFirst = iconFrame()
        saveReview("ultra-generating")
        advance(317)
        val activeMiddle = iconFrame()
        advance(719)
        val activeLast = iconFrame()
        val activeTravel = difference(activeFirst, activeMiddle) + difference(activeMiddle, activeLast)
        assertTrue("The real Ultra cosmos moves during generation", activeTravel > 0L)
        saveReview("ultra-generating-later")

        completeAndOpenHistory(fixture)
        // Finish lights last 1,450 ms; cosmos speed eases over 650 ms. Sample after both have settled.
        advance(3421)
        assertPublicPreview()
        val idleFirst = iconFrame()
        saveReview("ultra-completed")
        advance(317)
        val idleMiddle = iconFrame()
        advance(719)
        val idleLast = iconFrame()
        val idleTravel = difference(idleFirst, idleMiddle) + difference(idleMiddle, idleLast)
        assertTrue("Delivered Ultra retains visible drift", idleTravel > 0L)
        assertTrue("Idle motion must be slower over the same two intervals: active=$activeTravel idle=$idleTravel", idleTravel < activeTravel)
        assertPublicPreview()
        saveReview("ultra-completed-later")
    }

    @Test fun foregroundLifecyclePausesAndResumesVisibleHorizon() {
        val fixture = show(IntelligenceEffort.ULTRA, Phase.GENERATING)
        assertPublicPreview()
        val firstIcon = iconFrame()
        val firstPreview = frame("preview_task_text", 1)
        saveReview("ultra-lifecycle-running")
        advance(431)
        assertDifferent("Ultra moves before the lifecycle pause", firstIcon, iconFrame())
        assertDifferent("The visible preview pans before the lifecycle pause", firstPreview, frame("preview_task_text", 1))

        // Keep generation, visibility and motion inputs fixed. Only the real lifecycle owner changes.
        change { fixture.owner.lifecycle.currentState = Lifecycle.State.CREATED }
        advance(79)
        assertPublicPreview()
        val pausedIcon = iconFrame()
        val pausedPreview = frame("preview_task_text", 1)
        val pausedMillis = compose.runOnIdle {
            assertFalse("Lifecycle state must disable the production clock", fixture.probe.animated)
            fixture.probe.millis
        }
        saveReview("ultra-lifecycle-stopped")
        for (millis in listOf(1709L, 2399L)) {
            advance(millis)
            assertSame("A visible Ultra icon stops while its owner is CREATED", pausedIcon, iconFrame())
            assertSame("A visible preview stops while its owner is CREATED", pausedPreview, frame("preview_task_text", 1))
            assertEquals(pausedMillis, compose.runOnIdle { fixture.probe.millis })
        }

        val resumedAt = compose.mainClock.currentTime
        change { fixture.owner.lifecycle.currentState = Lifecycle.State.STARTED }
        // Let any entry reveal finish before checking continuing motion, rather than its first fade.
        advance(1567)
        val resumedIcon = iconFrame()
        val resumedPreview = frame("preview_task_text", 1)
        advance(619)
        assertDifferent("Ultra resumes after returning to STARTED", resumedIcon, iconFrame())
        assertDifferent("The preview keeps panning after its resumed entry", resumedPreview, frame("preview_task_text", 1))
        compose.runOnIdle {
            assertTrue(fixture.probe.animated)
            val resumedMillis = fixture.probe.millis - pausedMillis
            val elapsed = compose.mainClock.currentTime - resumedAt
            assertTrue("Resumed motion must advance without replaying hidden time: $resumedMillis / $elapsed", resumedMillis > 0L && resumedMillis <= elapsed + 32L)
        }
        assertPublicPreview()
        saveReview("ultra-lifecycle-resumed")
    }

    private fun show(effort: IntelligenceEffort, phase: Phase): Fixture {
        compose.mainClock.autoAdvance = false
        lateinit var fixture: Fixture
        compose.runOnUiThread {
            fixture = Fixture(effort, phase, FixtureOwner().apply { lifecycle.currentState = Lifecycle.State.STARTED })
        }
        mounted = fixture
        compose.setContent {
            GPTMobileTheme(themeMode = ThemeMode.DARK) {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides fixture.owner,
                    LocalUltraEnabled provides true,
                    LocalReplyTint provides replyTint(fixture.effort),
                    LocalChatControlsVisible provides true,
                    LocalReadingComfort provides ReadingComfortSettings(),
                    LocalReadingMotionEnabled provides true
                ) {
                    // This separate production clock observes the same lifecycle without a rendering hook.
                    fixture.probe = rememberPreviewClock(live = true, visible = true)
                    AppSceneBackground {
                        Column(
                            Modifier.fillMaxWidth().safeDrawingPadding().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("${fixture.effort.title} · ${fixture.phase.label}", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleSmall)
                            IntelligenceSlider(
                                effort = fixture.effort,
                                onSelect = { fixture.effort = it },
                                modifier = Modifier.testTag("horizon_slider"),
                                motionEnabled = true
                            )
                            val running = fixture.phase == Phase.GENERATING
                            val feed = remember(running) { publicFeed(running) }
                            ChatReplyPresentation(
                                identity = RUN_ID,
                                input = PreviewTaskInput(
                                    RUN_ID,
                                    emptyList(),
                                    emptyList(),
                                    runStatus = if (running) AgentRunStatus.RUNNING else AgentRunStatus.COMPLETED,
                                    active = running,
                                    answerVisible = !running,
                                    privateChat = false,
                                    stepNotices = true
                                ),
                                combined = feed,
                                events = emptyList(),
                                timing = null,
                                delivered = !running,
                                pending = running,
                                running = running,
                                animate = true,
                                hasError = false,
                                showOutcome = false,
                                diagnostics = false,
                                debugExpanded = false,
                                onDebugChange = { error("Unexpected diagnostics") },
                                // Preserve the production 40 dp bounds; ModeGlyph owns the surrounding halo.
                                icon = { GPTMobileIcon(loading = false) },
                                ultra = fixture.effort == IntelligenceEffort.ULTRA
                            ) {
                                if (!running) Text("The sources agree.", Modifier.padding(horizontal = 12.dp).testTag("horizon_answer"), color = MaterialTheme.colorScheme.onBackground)
                            }
                        }
                    }
                }
            }
        }
        advance(1567)
        compose.onNodeWithTag("assistant_response_icon", useUnmergedTree = true).assertIsDisplayed()
            .assertWidthIsEqualTo(40.dp).assertHeightIsEqualTo(40.dp)
        compose.onNodeWithTag("horizon_slider").assertIsDisplayed().assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(effort.sliderIndex.toFloat(), 0f..6f, 5)
            )
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, effort.title))
        return fixture
    }

    private fun completeAndOpenHistory(fixture: Fixture) {
        change { fixture.phase = Phase.COMPLETED }
        advance(1763)
        compose.onNodeWithTag("horizon_answer").assertIsDisplayed()
        openHistory()
    }

    private fun openHistory() {
        compose.onNodeWithTag("reply_preview_toggle").assertIsDisplayed().performClick()
        advance(487)
    }

    private fun assertPublicPreview() {
        compose.onAllNodesWithTag("preview_task_row").assertCountEquals(2)
        compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(2)
        val fixture = checkNotNull(mounted)
        val activeLabel = when {
            fixture.phase != Phase.GENERATING -> "Compared sources"
            fixture.effort == IntelligenceEffort.ULTRA -> "Agent 1: Thinking"
            else -> "Comparing sources"
        }
        val labels = compose.onAllNodesWithTag("preview_task_text", useUnmergedTree = true)
        labels[0].assertIsDisplayed().assertTextEquals("Checked sources")
        labels[1].assertIsDisplayed().assertTextEquals(activeLabel)
        if (fixture.phase == Phase.GENERATING) {
            // Semantics exposes the entire string even when the final word is clipped from the frame.
            val layouts = mutableListOf<TextLayoutResult>()
            labels[1].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
            val layout = layouts.single()
            assertFalse("The live preview must fit beside its activity dots: $activeLabel", layout.hasVisualOverflow)
            assertEquals(activeLabel.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        }
        val viewport = compose.onRoot().getUnclippedBoundsInRoot()
        for (text in listOf(OPENING, FINDING)) {
            val paragraph = compose.onNodeWithText(text).assertIsDisplayed().assertTextEquals(text).getUnclippedBoundsInRoot()
            assertTrue("The whole public paragraph must remain in the capture: $text", paragraph.top >= viewport.top && paragraph.bottom <= viewport.bottom)
        }
    }

    private fun change(action: () -> Unit) {
        compose.runOnIdle {
            action()
            Snapshot.sendApplyNotifications()
        }
        advance(1)
    }

    private fun advance(millis: Long) {
        // Native layout/draw runs outside the Compose clock. Flush each measured frame before sampling.
        val until = compose.mainClock.currentTime + millis
        while (compose.mainClock.currentTime < until) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun iconFrame() = frame("assistant_response_icon")

    private fun frame(tag: String, index: Int = 0): Frame {
        val image = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[index].assertIsDisplayed().captureToImage()
        return Frame(image.width, image.height, IntArray(image.width * image.height).also { image.readPixels(it) })
    }

    private fun assertSame(message: String, before: Frame, after: Frame) {
        assertEquals(message, before.width, after.width)
        assertEquals(message, before.height, after.height)
        assertArrayEquals(message, before.pixels, after.pixels)
    }

    private fun assertDifferent(message: String, before: Frame, after: Frame) {
        assertTrue(message, difference(before, after) > 0L)
    }

    private fun difference(before: Frame, after: Frame): Long {
        assertEquals("Compare the same native region", before.width, after.width)
        assertEquals("Compare the same native region", before.height, after.height)
        return before.pixels.indices.sumOf { index ->
            val a = before.pixels[index]
            val b = after.pixels[index]
            abs((a shr 16 and 255) - (b shr 16 and 255)).toLong() +
                abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
        }
    }

    private fun hasBlueHalo(frame: Frame): Boolean = frame.pixels.indices.any { index ->
        val x = (index % frame.width + .5f) / frame.width - .5f
        val y = (index / frame.width + .5f) / frame.height - .5f
        val radiusSquared = x * x + y * y
        val color = frame.pixels[index]
        radiusSquared in 0.18f..0.24f && (color and 255) > (color shr 16 and 255) + 20 && (color and 255) > (color shr 8 and 255)
    }

    private fun saveReview(name: String) {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "ui-review/horizon")
        check(directory.isDirectory || directory.mkdirs())
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private class FixtureOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private class Fixture(effort: IntelligenceEffort, phase: Phase, val owner: FixtureOwner) {
        var effort by mutableStateOf(effort)
        var phase by mutableStateOf(phase)
        lateinit var probe: PreviewClock
    }

    private enum class Phase(val label: String) { IDLE("Idle"), GENERATING("Generating"), COMPLETED("Completed") }

    private data class Frame(val width: Int, val height: Int, val pixels: IntArray)

    private companion object {
        const val RUN_ID = "horizon-native-fixture"
        const val OPENING = "I’ll compare sources."
        const val FINDING = "Two sources agree."

        fun publicFeed(running: Boolean) = PreviewTaskFeed(
            groups = listOf(
                PreviewTaskGroup(
                    "sources", RUN_ID, "Checked sources", null,
                    PreviewOperation.CODE_READING, null, PreviewTaskState.COMPLETED, emptyList(),
                    summary = PreviewSummary("finding", "sources", FINDING, emptyList(), "finding")
                ),
                PreviewTaskGroup(
                    "comparison", RUN_ID, "Compared sources", if (running) "Comparing sources" else null,
                    PreviewOperation.THINKING, if (running) PreviewOperation.THINKING else null,
                    if (running) PreviewTaskState.ACTIVE else PreviewTaskState.COMPLETED, emptyList(), live = running
                )
            ),
            opening = PreviewSummary("opening", "sources", OPENING, emptyList(), "opening")
        )
    }
}
