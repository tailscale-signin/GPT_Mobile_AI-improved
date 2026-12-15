package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropHost
import dev.chungjungsoo.gptmobile.presentation.common.glassBackdropSource
import dev.chungjungsoo.gptmobile.presentation.ui.setting.decodeMediaPreview
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ComposerControlsInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun configureComposerWindow() {
        composeRule.runOnUiThread {
            // Match MainActivity so the editor receives IME insets on API 34 as well.
            composeRule.activity.enableEdgeToEdge()
            composeRule.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    @Test
    fun editingIntelligenceRangeCommitsGestureAndPreservesTheDraft() {
        val draft = "  Keep this exact draft\nwith Unicode \uD83D\uDCAC  "
        val input = TextFieldState(draft)
        val effort = mutableStateOf<IntelligenceEffort?>(null)
        val selections = mutableListOf<IntelligenceEffort>()
        val window = AtomicReference<WindowInfo>()
        val editing = AtomicReference(ComposerEditingState())
        val editorFocused = AtomicBoolean(false)
        var sent = 0
        composeRule.setContent {
            window.set(LocalWindowInfo.current)
            MaterialTheme {
                ChatInputBox(
                    inputState = input,
                    onComposerFocusChanged = editorFocused::set,
                    composerActions = { leading, trailing ->
                        editing.set(LocalComposerEditing.current)
                        IntelligenceEffortControls(
                            effort = effort.value,
                            onSelect = {
                                selections += it
                                effort.value = it
                            },
                            leadingActions = leading,
                            trailingActions = trailing
                        )
                    },
                    onSendButtonClick = { sent++ }
                )
            }
        }
        val editor = composeRule.onNodeWithTag("chat_message_input").assertIsDisplayed().getUnclippedBoundsInRoot()
        val toolbar = composeRule.onNodeWithTag("chat_composer_actions").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("The message editor must be above the composer actions", editor.bottom <= toolbar.top + 1.dp)
        composeRule.onNodeWithText("Profile default").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        // A semantic click can request the IME before a newly launched window owns input.
        composeRule.waitUntil(5000) { window.get()?.isWindowFocused == true }
        composeRule.onNodeWithTag("chat_message_input").performTouchInput { click() }.assertIsFocused()
        awaitEditingPanel(window, editing, editorFocused)
        composeRule.onNodeWithTag("chat_intelligence_effort").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        assertInsideComposer("chat_intelligence_effort")
        assertInsideComposer("chat_intelligence_panel")
        assertInsideComposer("chat_intelligence_slider")
        // Material expands slider semantics beyond its touch track. Start on the thumb,
        // then drag to Pro so the gesture is owned by the slider from pointer-down.
        composeRule.onNodeWithTag("chat_intelligence_slider").assertIsEnabled().performTouchInput { swipe(center, centerRight) }
        composeRule.onNodeWithTag("chat_message_input").assertIsFocused()
        composeRule.onNodeWithTag("chat_intelligence_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_intelligence_apply").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_intelligence_cancel").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(IntelligenceEffort.PRO, effort.value)
            assertEquals(listOf(IntelligenceEffort.PRO), selections)
            assertEquals(0, sent)
            assertEquals(draft, input.text.toString())
        }
        composeRule.onNodeWithTag("chat_intelligence_effort").performClick()
        composeRule.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_message_input").assertIsFocused()
        composeRule.onNodeWithTag("chat_intelligence_effort").performClick()
        composeRule.onNodeWithTag("chat_intelligence_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        composeRule.onNodeWithText("Message settings").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(IntelligenceEffort.INSTANT, effort.value)
            assertEquals(listOf(IntelligenceEffort.PRO, IntelligenceEffort.INSTANT), selections)
            assertEquals(0, sent)
            assertEquals(draft, input.text.toString())
        }
    }

    @Test
    fun conversationResponseSettingsKeepLengthAcrossProfileResetAndRefreshPreview() {
        val effort = mutableStateOf<IntelligenceEffort?>(null)
        val length = mutableStateOf<ResponseDetail?>(null)
        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ConversationResponseSettings(
                        effort = effort.value,
                        onSelectEffort = { effort.value = it },
                        answerDetail = length.value,
                        onSelectAnswerDetail = { length.value = it },
                        profilePreview = { level -> Text("Preview ${level?.title ?: "default"}") }
                    )
                }
            }
        }
        composeRule.onNodeWithTag("chat_answer_detail_detailed").performScrollTo().performClick()
        composeRule.onNodeWithTag("chat_profile_preview").performScrollTo().performClick()
        composeRule.onNodeWithText("Preview default").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chat_effort_setting_pro").performScrollTo().performClick()
        composeRule.onNodeWithText("Preview Pro").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chat_effort_default").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(null, effort.value)
            assertEquals(ResponseDetail.DETAILED, length.value)
        }
        composeRule.onNodeWithTag("chat_answer_detail_auto").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(null, length.value) }
    }

    @Test
    fun narrowLargeFontComposerKeepsEffortStopAndSendReachable() {
        var stopped = 0
        var sent = 0
        val window = AtomicReference<WindowInfo>()
        val editing = AtomicReference(ComposerEditingState())
        val editorFocused = AtomicBoolean(false)
        composeRule.setContent {
            window.set(LocalWindowInfo.current)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    Box(Modifier.width(280.dp).height(360.dp)) {
                        ChatInputBox(
                            inputState = rememberTextFieldState("Draft"),
                            onComposerFocusChanged = editorFocused::set,
                            isRunning = true,
                            composerActions = { leading, trailing ->
                                editing.set(LocalComposerEditing.current)
                                IntelligenceEffortControls(
                                    effort = null,
                                    onSelect = {},
                                    leadingActions = leading,
                                    trailingActions = trailing
                                )
                            },
                            onCancelButtonClick = { stopped++ },
                            onSendButtonClick = { sent++ }
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag("chat_intelligence_effort").assertDoesNotExist()
        for (tag in listOf("chat_attach", "chat_stop", "chat_send")) {
            composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            assertInsideComposer(tag)
        }
        composeRule.waitUntil(5000) { window.get()?.isWindowFocused == true }
        composeRule.onNodeWithTag("chat_message_input").performTouchInput { click() }.assertIsFocused()
        awaitEditingPanel(window, editing, editorFocused)
        composeRule.onNodeWithTag("chat_intelligence_effort").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        assertInsideComposer("chat_intelligence_effort")
        assertInsideComposer("chat_intelligence_panel")
        assertInsideComposer("chat_intelligence_slider")
        for (tag in listOf("chat_stop", "chat_send")) {
            composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            assertInsideComposer(tag)
        }
        composeRule.onNodeWithTag("chat_send").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("chat_stop").assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(1, sent)
            assertEquals(1, stopped)
        }
    }

    private fun awaitEditingPanel(window: AtomicReference<WindowInfo>, editing: AtomicReference<ComposerEditingState>, editorFocused: AtomicBoolean) {
        try {
            composeRule.waitUntil(5000) { composeRule.onAllNodesWithTag("chat_intelligence_effort").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
            composeRule.onNodeWithTag("chat_intelligence_effort").performClick()
            composeRule.waitUntil(5000) { composeRule.onAllNodesWithTag("chat_intelligence_panel").fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            val observed = editing.get()
            throw AssertionError(
                "Editing panel did not appear within 5000 ms: windowFocused=${window.get()?.isWindowFocused}, " +
                    "editorFocused=${editorFocused.get()}, editingFocused=${observed.focused}, " +
                    "imeVisible=${observed.imeVisible}, foreground=${observed.foreground}",
                timeout
            )
        }
    }

    private fun assertInsideComposer(tag: String) {
        val surface = composeRule.onNodeWithTag("chat_input_glass").getUnclippedBoundsInRoot()
        val control = composeRule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$tag must stay within the input surface", control.left >= surface.left - 1.dp && control.top >= surface.top - 1.dp && control.right <= surface.right + 1.dp && control.bottom <= surface.bottom + 1.dp)
    }

    @Test fun largeFontConversationRetainsSenderLabelsAndAnnouncesTerminalFailureAfterRestoration() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(composeRule)
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        restoration.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 2f)
            ) {
                androidx.compose.foundation.layout.Column {
                    UserChatBubble(text = "Question")
                    OpponentChatBubble(canRetry = true, isLoading = false, isError = true, isLastMessage = true, text = "")
                }
            }
        }
        restoration.emulateSavedInstanceStateRestore()
        for (sender in listOf(R.string.user_message, R.string.assistant_message)) {
            composeRule.onNode(
                androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, context.getString(sender)),
                useUnmergedTree = true
            ).assertExists()
        }
        composeRule.onNode(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion, androidx.compose.ui.semantics.LiveRegionMode.Polite) and
                androidx.compose.ui.test.hasText("The response failed before displayable content was returned."),
            useUnmergedTree = true
        ).assertExists()
    }

    @Test fun selectedPdfPageRendersAsABoundedImageForTheVisionComposer() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val pdf = File.createTempFile("scanned-pages-", ".pdf", context.cacheDir)
        try {
            val doc = android.graphics.pdf.PdfDocument()
            try {
                for (number in 1..2) {
                    val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(200, 100, number).create())
                    page.canvas.drawColor(if (number == 1) android.graphics.Color.RED else android.graphics.Color.BLUE)
                    doc.finishPage(page)
                }
                pdf.outputStream().use(doc::writeTo)
            } finally {
                doc.close()
            }
            val image = renderScanPage(context, android.net.Uri.fromFile(pdf), 2)
            try {
                val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeFile(image.absolutePath))
                try {
                    assertEquals(1800, bitmap.width)
                    assertEquals(900, bitmap.height)
                    assertEquals(android.graphics.Color.BLUE, bitmap.getPixel(900, 450))
                } finally {
                    bitmap.recycle()
                }
            } finally {
                image.delete()
            }
            assertTrue(runCatching { renderScanPage(context, android.net.Uri.fromFile(pdf), 3) }.isFailure)
        } finally {
            pdf.delete()
        }
    }

    @Test
    fun previewedImageReturnsToItsOriginalComposer() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val media = File(context.cacheDir, "mcp-media").apply { mkdirs() }
        val original = File(media, "${UUID.randomUUID()}.png")
        val bitmap = android.graphics.Bitmap.createBitmap(4096, 32, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            original.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        val attached = AtomicReference<File?>()
        val room = MutableStateFlow(ChatRoomV2(id = 7, title = "Image conversation"))
        val uri = android.net.Uri.parse("gptmobile://media/${original.name}")
        fun awaitButton(label: String): SemanticsNodeInteraction {
            // Neither activity may have a registered Compose root during the handoff.
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText(label).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1
            }
            return composeRule.onNodeWithText(label).assertIsDisplayed()
        }
        try {
            val previewBitmap = requireNotNull(decodeMediaPreview(original))
            try {
                assertEquals(2048, previewBitmap.width)
                assertEquals(16, previewBitmap.height)
            } finally {
                previewBitmap.recycle()
            }
            composeRule.setContent {
                val preview = rememberChatMediaPreview(room, { attached.set(File(it)) }, { error("Could not attach the preview") })
                Button(onClick = { preview(uri) }) { Text("Open test image") }
            }
            composeRule.onNodeWithText("Open test image").performClick()
            awaitButton("Attach to reply").performClick()
            composeRule.waitUntil(10_000) { attached.get() != null }
            val draft = requireNotNull(attached.get())
            assertEquals(File(context.filesDir, "attachments").canonicalFile, draft.parentFile?.canonicalFile)
            assertTrue(original.readBytes().contentEquals(draft.readBytes()))
            assertTrue(draft.delete())
            attached.set(null)
            awaitButton("Open test image").performClick()
            val attachButton = awaitButton("Attach to reply")
            room.value = ChatRoomV2(id = 8, title = "Another conversation")
            attachButton.performClick()
            awaitButton("Open test image")
            composeRule.onNodeWithText("Attach to reply").assertDoesNotExist()
            composeRule.runOnIdle { assertEquals(null, attached.get()) }
            assertTrue(original.exists())
        } finally {
            attached.get()?.delete()
            original.delete()
        }
    }

    @Test
    fun glassComposerKeepsSendStopAndLatestActionsIndependent() {
        var stopped = 0
        var sent = 0
        var latest = 0
        composeRule.setContent {
            MaterialTheme {
                GlassBackdropHost {
                    Box(Modifier.fillMaxSize()) {
                        // Like ChatScreen, keep both consumers outside their blur source.
                        Canvas(Modifier.fillMaxSize().glassBackdropSource()) {
                            for (x in 0..size.width.toInt() step 8) {
                                drawRect(if ((x / 8) % 2 == 0) Color.Red else Color.Blue, Offset(x.toFloat(), 0f), Size(8f, size.height))
                            }
                        }
                        Column {
                            ChatInputBox(
                                inputState = rememberTextFieldState("Follow up"),
                                isRunning = true,
                                onCancelButtonClick = { stopped++ },
                                onSendButtonClick = { sent++ }
                            )
                            ScrollToBottomButton(isGenerating = true) { latest++ }
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithTag("chat_input_glass").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_jump_to_bottom").assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("chat_send").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("chat_stop").assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(1, stopped)
            assertEquals(1, sent)
            assertEquals(1, latest)
        }
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val pixels = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            java.io.File(instrumentation.targetContext.filesDir, "chat-glass-controls.png").outputStream().use {
                check(pixels.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            pixels.recycle()
        }
    }

    @Test
    fun backgroundRunStartingDoesNotTakeFocusFromADraft() {
        val running = mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                ChatInputBox(inputState = rememberTextFieldState("Draft"), isRunning = running.value)
            }
        }
        val editor = composeRule.onNodeWithContentDescription("Message input")
        editor.performClick().assertIsFocused()
        composeRule.runOnIdle { running.value = true }
        editor.assertIsFocused()
    }

    @Test
    fun typingFollowUpKeepsStopAndSendIndependent() {
        var stopped = 0
        var sent = 0
        val diagnosticEvents = mutableListOf<String>()
        val diagnostics = ComposerInputDiagnostics(
            generation = 1,
            originIsCurrent = { true },
            publish = { fields, _ -> diagnosticEvents += (1..8).mapNotNull { fields["composer_event_$it"] as? String } },
            elapsedMillis = android.os.SystemClock::elapsedRealtime
        )
        composeRule.setContent {
            MaterialTheme {
                ChatInputBox(
                    inputState = rememberTextFieldState("Follow up"),
                    isRunning = true,
                    diagnostics = diagnostics,
                    onCancelButtonClick = { stopped++ },
                    onSendButtonClick = {
                        assertTrue(diagnosticEvents.contains("RELEASE_SEND"))
                        sent++
                    }
                )
            }
        }
        composeRule.onNodeWithContentDescription("Message input").performClick().assertIsFocused()
        composeRule.onNodeWithTag("chat_stop").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("chat_send").assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.onNodeWithContentDescription("Message input").assertIsNotFocused()
        composeRule.runOnIdle {
            assertTrue(diagnosticEvents.contains("EDITOR_FOCUSED"))
            assertEquals(0, stopped)
            assertEquals(1, sent)
        }
        composeRule.onNodeWithTag("chat_stop").performClick()
        composeRule.runOnIdle {
            assertEquals(1, stopped)
            assertEquals(1, sent)
        }
    }
}
