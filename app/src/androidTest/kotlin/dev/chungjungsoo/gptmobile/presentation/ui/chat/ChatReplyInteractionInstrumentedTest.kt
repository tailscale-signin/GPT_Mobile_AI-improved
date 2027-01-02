package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile
import dev.chungjungsoo.gptmobile.data.dto.ThemePresets
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.preview.MiniPreviewActivity
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.presentation.common.AppSceneBackground
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ChatReplyInteractionInstrumentedTest {
    // Keep the test clock at normal speed even when emulator animations are disabled.
    @get:Rule val compose = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        }
    )

    private var delivered by mutableStateOf(false)
    private var checking by mutableStateOf(false)
    private var replyCanvas by mutableStateOf(Color.Black)
    private var activityTint by mutableStateOf(Color.Transparent)

    private var replyPreset by mutableStateOf<SavedThemeProfile?>(null)

    @Composable
    private fun ReplyTheme(content: @Composable () -> Unit) {
        val preset = replyPreset
        if (preset == null) {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color.Cyan, background = replyCanvas), content = content)
        } else {
            GPTMobileTheme(themeMode = preset.mode, customPalette = preset.palette, content = content)
        }
    }

    private fun showReply(reducedMotion: Boolean = false, opening: PreviewSummary? = null) {
        val started = System.currentTimeMillis() / 1000L - 8L
        val checked = PreviewTaskGroup(
            "check", "run", "Checked results", null, PreviewOperation.THINKING, null, PreviewTaskState.COMPLETED, emptyList(),
            summary = PreviewSummary("summary", "check", "All checks passed.", emptyList(), "public")
        )
        val thinking = PreviewTaskGroup(
            "think", "run", "Thinking", "Thinking", PreviewOperation.THINKING, PreviewOperation.THINKING, PreviewTaskState.ACTIVE, emptyList(), live = true
        )
        // A delivered reply can retain the last live projection as its history.
        val feed = PreviewTaskFeed(listOf(checked, thinking), opening = opening)
        val initial = PreviewTaskFeed(listOf(thinking.copy(id = checked.id, title = "Checking results", activeText = "Checking results")))
        val reading = ReadingComfortSettings(reduceDecorativeEffects = reducedMotion)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ReplyTheme {
                CompositionLocalProvider(LocalReadingComfort provides reading) {
                    AppSceneBackground {
                        ResponseActionHost("run", emptyList(), null, allowHighlight = false, timestamp = "12:00", reserveToolbar = true) {
                            Column(Modifier.background(activityTint)) {
                                ChatReplyPresentation(
                                    identity = "run",
                                    previewBackground = previewCanvas(appBaseBackground(), activityTint),
                                    input = PreviewTaskInput(
                                        "run",
                                        emptyList(),
                                        emptyList(),
                                        runStatus = if (delivered) AgentRunStatus.COMPLETED else AgentRunStatus.RUNNING,
                                        active = !delivered,
                                        answerVisible = delivered
                                    ),
                                    combined = if (checking) initial else feed,
                                    events = emptyList(),
                                    timing = GenerationTiming(started, if (delivered) started + 8L else null),
                                    delivered = delivered,
                                    pending = !delivered,
                                    running = !delivered,
                                    animate = true,
                                    hasError = false,
                                    showOutcome = false,
                                    diagnostics = false,
                                    debugExpanded = false,
                                    onDebugChange = { error("Unexpected diagnostics") },
                                    icon = { Box(Modifier.size(40.dp).testTag("reply_icon")) }
                                ) {
                                    if (delivered) Text("Final answer", Modifier.testTag("answer"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun bounds(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot
    private fun tap(tag: String) = node(tag).performTouchInput { click() }

    private fun advance(millis: Long) {
        // Let the host lay out newly visible nodes before the next animation frame.
        val until = compose.mainClock.currentTime + millis
        while (compose.mainClock.currentTime < until) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun pixels(tag: String, index: Int = 0): IntArray {
        val image = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[index].captureToImage()
        return IntArray(image.width * image.height).also { image.readPixels(it) }
    }

    // The glyphs are drawn on black. Allow for font antialiasing at different densities.
    private fun assertInk(pixels: IntArray, expected: Color) {
        val brightest = Color(pixels.maxBy { Color(it).green })
        assertEquals("Red", expected.red, brightest.red, .06f)
        assertEquals("Green", expected.green, brightest.green, .06f)
        assertEquals("Blue", expected.blue, brightest.blue, .06f)
    }

    @Test fun plainAndRichFindingsStayWhiteOnTintedDarkSurfaces() {
        val finding = MiniPreviewActivity(
            "finding",
            "event",
            "Saved finding",
            PreviewOperation.THINKING,
            PreviewTaskState.COMPLETED,
            1,
            finding = true
        )
        val group = PreviewTaskGroup(
            "review",
            "run",
            "Reviewed",
            null,
            PreviewOperation.THINKING,
            null,
            PreviewTaskState.COMPLETED,
            listOf(finding)
        )
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, onSurface = Color.Gray, primary = Color.Cyan)) {
                AppSceneBackground {
                    Column {
                        PublicActivitySummary("Plain result", animateEntry = false, lineIdentity = "plain", sourceOwned = false)
                        PublicActivitySummary("**Rich result**", animateEntry = false, lineIdentity = "rich", sourceOwned = false)
                        PreviewTimeline(group, motion = false)
                    }
                }
            }
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("Rich result", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("**Rich result**", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        for (tag in listOf("github_activity_summary", "github_activity_rich_summary", "preview_timeline_summary")) {
            node(tag).assertIsDisplayed()
            val glyphs = pixels(tag)
            assertInk(glyphs, Color.White)
            assertTrue("Expected opaque white in $tag", glyphs.any { it == android.graphics.Color.WHITE })
        }
    }

    private fun nextFrame(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        advance(1)
    }

    @Test fun incomingSummaryIsWhiteBetweenRowsOnItsFirstFrame() {
        checking = true
        showReply()
        advance(200)
        node("preview_task_text").assertTextEquals("Checking results")
        node("preview_task_summary").assertDoesNotExist()

        nextFrame { checking = false }
        val rows = compose.onAllNodesWithTag("preview_task_row", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(2, rows.size)
        node("preview_task_summary").assertIsDisplayed().assertTextEquals("All checks passed.")
        val paragraph = bounds("preview_task_summary")
        assertTrue("The finding must follow the completed row", rows.first().boundsInRoot.bottom <= paragraph.top)
        assertTrue("The finding must precede the live row", paragraph.bottom <= rows.last().boundsInRoot.top)
        val first = pixels("preview_task_summary")
        assertInk(first, Color.White)
        assertTrue("The first frame must contain opaque white text", first.count { it == android.graphics.Color.WHITE } > 5)
        assertTrue("The paragraph must remain on the dark canvas", first.count { it == android.graphics.Color.BLACK } > first.size / 2)

        // Only the task labels may animate as the previous row settles.
        advance(700)
        assertArrayEquals(first, pixels("preview_task_summary"))
        advance(500)
        assertArrayEquals(first, pixels("preview_task_summary"))

        // Keep the dark scheme and the same reply. Only the painted canvas changes.
        nextFrame { replyCanvas = Color(0xFFFFFBF3) }
        val light = pixels("preview_task_summary")
        assertTrue("The light canvas must be visible", light.count { it == 0xFFFFFBF3.toInt() } > light.size / 2)
        assertTrue("Text must switch to black on the first light frame", light.count { it == android.graphics.Color.BLACK } > 5)
        nextFrame { replyCanvas = Color.Black }
        assertArrayEquals(first, pixels("preview_task_summary"))

        // The expanded activity tint can cross the contrast threshold without changing the theme.
        nextFrame { replyCanvas = Color(0xFF808080) }
        val plain = pixels("preview_task_summary")
        assertTrue("Expected black on the untinted canvas", plain.count { it == android.graphics.Color.BLACK } > 5)
        nextFrame { activityTint = Color.Black.copy(alpha = .138f) }
        val tinted = pixels("preview_task_summary")
        assertTrue("Expected opaque white as soon as the tint appears", tinted.count { it == android.graphics.Color.WHITE } > 5)
        nextFrame { activityTint = Color.Transparent }
        assertArrayEquals(plain, pixels("preview_task_summary"))
    }

    @Test fun liveAndReopenedSummariesUseOpaqueInkAcrossThemes() {
        val presets = ThemePresets.profiles
        assertEquals(19, NexusPalettes.profiles.distinctBy { it.id }.size)
        assertTrue(presets.containsAll(NexusPalettes.profiles))
        val opening = PreviewSummary("opening", "check", "I’ll check the repository first.", emptyList(), "opening")
        replyPreset = NexusPalettes.dark.first()
        showReply(opening = opening)
        advance(200)

        fun verifyParagraphs(phase: String) {
            for (preset in presets) {
                nextFrame { replyPreset = preset }
                val summaries = compose.onAllNodesWithTag("preview_task_summary", useUnmergedTree = true)
                summaries.assertCountEquals(2)
                val ink = if (preset.mode == ThemeMode.DARK) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                for (index in 0..1) {
                    summaries[index].assertIsDisplayed().assertTextEquals(if (index == 0) opening.text else "All checks passed.")
                    val sample = pixels("preview_task_summary", index)
                    val label = "${preset.id} $phase paragraph=$index"
                    assertTrue("Wrong canvas on $label", sample.count { it == preset.palette.background.toInt() } > sample.size / 2)
                    assertTrue("Missing opaque text on $label", sample.count { it == ink } > 5)
                }
            }
        }

        node("preview_active_icon").assertIsDisplayed()
        verifyParagraphs("live")
        nextFrame { delivered = true }
        advance(1_200)
        node("preview_task_feed").assertDoesNotExist()
        node("answer").assertIsDisplayed()
        tap("answer")
        advance(CHAT_CONTROLS_REVEAL_MS + 100L)
        node("reply_preview_toggle").assertIsDisplayed()
        tap("reply_preview_toggle")
        advance(400)
        node("preview_active_icon").assertDoesNotExist()
        verifyParagraphs("history")
    }

    @Test fun onlyActiveTextMovesAndSummaryTapDoesNotToggleActions() {
        showReply()
        advance(400)
        val lines = compose.onAllNodesWithTag("preview_task_text", useUnmergedTree = true)
        lines[0].assertTextEquals("Checked results")
        lines[1].assertTextEquals("Thinking")
        val settled = pixels("preview_task_text")
        val iconBounds = bounds("preview_active_icon")
        val dotsBounds = bounds("preview_dots")
        val icon = pixels("preview_active_icon")
        val dots = pixels("preview_dots")
        val active = pixels("preview_task_text", 1)
        val summary = pixels("preview_task_summary")
        assertInk(settled, Color(0xFFA6A6A6))
        assertTrue(active.any { Color(it).let { ink -> ink.green > .9f && ink.blue > .9f && ink.red < .2f } })
        assertInk(summary, Color.White)
        advance(700)
        assertArrayEquals(settled, pixels("preview_task_text"))
        assertEquals(iconBounds, bounds("preview_active_icon"))
        assertEquals(dotsBounds, bounds("preview_dots"))
        assertFalse(icon.contentEquals(pixels("preview_active_icon")))
        assertFalse(dots.contentEquals(pixels("preview_dots")))
        assertArrayEquals(summary, pixels("preview_task_summary"))
        assertFalse(active.contentEquals(pixels("preview_task_text", 1)))
        node("response_elapsed").assertDoesNotExist()
        tap("preview_task_summary")
        advance(1_100)
        node("response_elapsed").assertIsDisplayed()
        node("response_time").assertDoesNotExist()
        tap("preview_task_summary")
        advance(1_100)
        node("response_elapsed").assertDoesNotExist()
        compose.runOnIdle { delivered = true }
        advance(1_100)
        node("preview_task_feed").assertDoesNotExist()
        node("answer").assertIsDisplayed()
    }

    @Test fun citationsWaitForAnAnswerTapAndSlideInWithoutReflow() {
        compose.mainClock.autoAdvance = false
        var article by mutableStateOf("article")
        val linked = buildAnnotatedString {
            append("One confirmed finding. ")
            withLink(LinkAnnotation.Url("https://example.org/first")) { append("1") }
        }
        compose.setContent {
            ReplyTheme {
                ResponseActionHost(
                    article,
                    emptyList(),
                    null,
                    allowHighlight = false,
                    reserveToolbar = true,
                    toolbarIdentity = "same-turn",
                    inlineCitations = delivered,
                    timestamp = if (delivered) "12:00" else ""
                ) {
                    Column {
                        Text("Result", Modifier.testTag("answer"))
                        if (delivered) NumberedCitationText(linked, numberedCitations(linked), Modifier.testTag("article_body"), MaterialTheme.typography.bodyMedium) { }
                    }
                }
            }
        }
        advance(60)
        tap("answer")
        node("inline_citation_1").assertDoesNotExist()
        nextFrame { delivered = true }
        advance(100)
        node("inline_citation_1").assertDoesNotExist()
        val before = bounds("article_body")
        tap("answer")
        advance(180)
        val moving = bounds("inline_citation_1")
        advance(720)
        assertTrue(moving.left < bounds("inline_citation_1").left)
        node("response_time").assertIsDisplayed()
        assertEquals(before, bounds("article_body"))
        tap("answer")
        advance(900)
        node("inline_citation_1").assertDoesNotExist()
        assertEquals(before, bounds("article_body"))
        tap("answer")
        advance(200)
        node("inline_citation_1").assertExists()
        nextFrame { article = "replacement" }
        node("inline_citation_1").assertDoesNotExist()
        tap("answer")
        advance(900)
        node("inline_citation_1").assertIsDisplayed()
        assertEquals(before, bounds("article_body"))
    }

    @Test fun answerTapRaisesAndReversesTheDurationWithoutMovingTheReply() {
        delivered = true
        showReply()
        val answer = bounds("answer")
        node("response_elapsed").assertDoesNotExist()
        tap("answer")
        advance(500)
        val rising = bounds("response_elapsed")
        advance(560)
        val shown = bounds("response_elapsed")
        node("response_elapsed").assertTextEquals("Worked for 8s").assertIsDisplayed()
        assertTrue(rising.top > shown.top)
        assertTrue(shown.bottom <= bounds("reply_icon").top)
        assertInk(pixels("response_elapsed"), Color(0f, .4f, .4f))
        assertEquals(answer, bounds("answer"))
        tap("answer")
        advance(500)
        assertTrue(bounds("response_elapsed").top > shown.top)
        advance(560)
        node("response_elapsed").assertDoesNotExist()
        assertEquals(answer, bounds("answer"))
    }

    @Test fun reducedMotionKeepsHistoryOpenWhileSummaryAndAnswerToggleTheSameDuration() {
        showReply(reducedMotion = true)
        advance(80)
        val active = pixels("preview_task_text", 1)
        val icon = pixels("preview_active_icon")
        val dots = pixels("preview_dots")
        advance(700)
        assertArrayEquals(active, pixels("preview_task_text", 1))
        assertArrayEquals(icon, pixels("preview_active_icon"))
        assertArrayEquals(dots, pixels("preview_dots"))
        compose.runOnIdle { delivered = true }
        advance(80)
        node("preview_task_feed").assertDoesNotExist()
        node("response_elapsed").assertDoesNotExist()
        tap("answer")
        advance(80)
        node("response_elapsed").assertTextEquals("Worked for 8s").assertIsDisplayed()
        tap("reply_preview_toggle")
        advance(80)
        node("preview_dots").assertDoesNotExist()
        node("preview_active_icon").assertDoesNotExist()
        assertInk(pixels("preview_task_summary"), Color.White)
        tap("preview_task_summary")
        advance(80)
        node("response_elapsed").assertDoesNotExist()
        node("response_time").assertIsDisplayed()
        tap("answer")
        advance(80)
        node("response_elapsed").assertTextEquals("Worked for 8s").assertIsDisplayed()
        node("preview_task_summary").assertIsDisplayed()
    }

    @Test fun finishedRepliesReturnToPromptAndSweepAcrossAllModes() = ChatModeReplyScenarios(compose).finishedRepliesReturnToPromptAndSweepAcrossAllModes()

    @Test fun quietStarsFollowSavedRepliesAcrossAllModes() = ChatModeReplyScenarios(compose).quietStarsAcrossThemeAndModeMatrix()

    @Test fun singleReplyUsesItsRunAndTimeline() = ChatModeReplyScenarios(compose).singleReplyUsesItsRunAndTimeline()

    @Test fun standaloneGitHubUsesWorkspaceStepNotices() = ChatModeReplyScenarios(compose).standaloneGitHubUsesWorkspaceStepNotices()

    @Test fun embeddedGitHubRetainsWorkspaceStepNotices() = ChatModeReplyScenarios(compose).embeddedGitHubRetainsWorkspaceStepNotices()

    @Test fun privateReplyMasksCredentialsInLiveAndSavedSummaries() = ChatModeReplyScenarios(compose).privateReplyMasksCredentialsInLiveAndSavedSummaries()

    @Test fun researchKeepsToolOutputOutOfTheReplyAndPreview() = ChatModeReplyScenarios(compose).researchKeepsToolOutputOutOfTheReplyAndPreview()

    @Test fun savedGatewayWaitDoesNotPanAndResumesIntoTheSameReply() = ChatModeReplyScenarios(compose).savedGatewayWaitDoesNotPanAndResumesIntoTheSameReply()

    @Test fun voiceTranscriptSeparatesPlaybackFromTiming() = ChatModeReplyScenarios(compose).voiceTranscriptSeparatesPlaybackFromTiming()

    @Test fun multiChatUsesTheSelectedProfileRunAndTimeline() = ChatModeReplyScenarios(compose).multiChatUsesTheSelectedProfileRunAndTimeline()

    @Test fun combinedReplyUsesWorkersAndSynthesis() = ChatModeReplyScenarios(compose).combinedReplyUsesWorkersAndSynthesis()
}
