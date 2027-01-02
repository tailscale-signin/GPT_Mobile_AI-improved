package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ComposerSurfaceQueueShadow::class, ComposerBitmapShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ComposerEffortControlsTest {
    val compose = createComposeRule()

    @get:Rule val surfacesAndCompose = RuleChain.outerRule(object : ExternalResource() {
        override fun after() {
            ComposerSurfaceQueueShadow.releaseAllSurfaces()
        }
    }).around(compose)

    @Test fun privacySitsAboveSendAndRespectsSavedLocksWithOrWithoutACombinedAction() {
        val selected = mutableStateOf(false)
        val locked = mutableStateOf(false)
        val combined = mutableStateOf(false)
        val draft = TextFieldState("Unsent")
        compose.setContent {
            MaterialTheme {
                ChatInputBox(
                    inputState = draft,
                    attachmentsEnabled = false,
                    outsideAction = if (combined.value) ({ SourceStructureButton(false) {} }) else null,
                    privacyAction = { ComposerPrivacyControl(selected.value, true, locked.value) { selected.value = it } }
                )
            }
        }
        val toggle = compose.onNodeWithTag("new_chat_privacy_mode")
        toggle.assertIsOff().performClick().assertIsOn()
        for (showSources in listOf(false, true)) {
            compose.runOnIdle { combined.value = showSources }
            val send = compose.onNodeWithTag("chat_send").fetchSemanticsNode().boundsInRoot
            val switch = compose.onNodeWithTag("new_chat_privacy_mode_switch", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(switch.bottom <= send.top)
            assertEquals(send.center.x, switch.center.x, 2f)
        }
        compose.runOnIdle { locked.value = true }
        toggle.assertIsNotEnabled().assertIsOn()
        compose.runOnIdle { assertEquals("Unsent", draft.text.toString()) }
    }

    @Test fun workflowStaysInPlaceWithStopImmediatelyToItsLeft() {
        val running = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                ChatInputBox(
                    attachmentsEnabled = false,
                    isRunning = running.value,
                    showWorkflow = true
                )
            }
        }
        val workflow = compose.onNodeWithTag("github_workflows")
        val idleBounds = workflow.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("chat_stop").assertDoesNotExist()
        compose.runOnIdle { running.value = true }
        val executingBounds = workflow.fetchSemanticsNode().boundsInRoot
        val stopBounds = compose.onNodeWithTag("chat_stop").fetchSemanticsNode().boundsInRoot
        assertEquals(idleBounds.right, executingBounds.right, 1f)
        assertTrue(stopBounds.right <= executingBounds.left)
    }

    @Test fun realTextFieldPullRevealsTheQueueWithoutDispatchingOrLosingTheDraft() {
        val open = mutableStateOf(false)
        val draft = TextFieldState("Draft")
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    MessageQueueDrawer(
                        7, 1, open.value, true, 240.dp, true, draft, { open.value = it },
                        composer = {
                            ChatInputBox(inputState = draft, showWorkflow = true, onSendButtonClick = { error("Unexpected submit") })
                        }
                    ) { Text("Queued later") }
                }
            }
        }
        compose.onNodeWithText("Queued later").assertDoesNotExist()
        compose.onNodeWithTag("chat_message_input").performTouchInput {
            swipe(center, center.copy(y = center.y - 160.dp.toPx()), 350)
        }
        compose.onNodeWithText("Queued later").assertIsDisplayed()
        compose.runOnIdle { assertEquals("Draft", draft.text.toString()) }
    }

    @Test fun githubUsesOneRightHandSlotAcrossDraftUpdatesRestorationAndGeneration() {
        val state = StateRestorationTester(compose)
        val running = mutableStateOf(false)
        val draft = TextFieldState()
        var sends = 0
        var stops = 0
        state.setContent {
            MaterialTheme {
                ChatInputBox(
                    inputState = draft,
                    attachmentsEnabled = false,
                    showWorkflow = true,
                    isRunning = running.value,
                    onCancelButtonClick = { stops++ },
                    onSendButtonClick = { sends++ }
                )
            }
        }
        val workflow = compose.onNodeWithTag("github_workflows")
        val send = compose.onNodeWithTag("chat_send")
        val right = workflow.fetchSemanticsNode().boundsInRoot.right
        send.assertDoesNotExist()
        listOf("a", "pasted text", "speech transcript").forEach { text ->
            compose.runOnIdle { draft.setTextAndPlaceCursorAtEnd(text) }
            workflow.assertDoesNotExist()
            assertEquals(right, send.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.right, 1f)
        }
        state.emulateSavedInstanceStateRestore()
        workflow.assertDoesNotExist()
        compose.runOnIdle { running.value = true }
        send.performClick()
        compose.onNodeWithTag("chat_stop").performClick()
        compose.runOnIdle {
            assertEquals(1, sends)
            assertEquals(1, stops)
            draft.setTextAndPlaceCursorAtEnd("   ")
        }
        send.assertDoesNotExist()
        assertEquals(right, workflow.fetchSemanticsNode().boundsInRoot.right, 1f)
        compose.runOnIdle { draft.setTextAndPlaceCursorAtEnd("") }
        state.emulateSavedInstanceStateRestore()
        workflow.assertIsDisplayed()
        send.assertDoesNotExist()
    }

    private class Fixture(text: String) {
        val input = TextFieldState(text)
        val effort = mutableStateOf<IntelligenceEffort?>(IntelligenceEffort.BALANCED)
        val selections = mutableListOf<IntelligenceEffort>()
        var outsideClicks = 0
        lateinit var focus: FocusManager
        lateinit var inputMode: InputModeManager
    }

    private fun mount(text: String = "Saved draft", ultraEnabled: Boolean = false, inputMode: InputModeManager? = null): Fixture {
        val fixture = Fixture(text)
        compose.setContent {
            fixture.focus = LocalFocusManager.current
            fixture.inputMode = LocalInputModeManager.current
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    TextButton(
                        onClick = { fixture.outsideClicks++ },
                        modifier = Modifier.align(Alignment.TopCenter).testTag("outside_action")
                    ) { Text("Outside action") }
                    ChatInputBox(
                        modifier = Modifier.align(Alignment.BottomCenter),
                        inputState = fixture.input,
                        composerActions = { leading, trailing ->
                            CompositionLocalProvider(
                                LocalUltraEnabled provides ultraEnabled,
                                LocalInputModeManager provides (inputMode ?: fixture.inputMode)
                            ) {
                                IntelligenceEffortControls(
                                    fixture.effort.value,
                                    onSelect = {
                                        fixture.effort.value = it
                                        fixture.selections += it
                                    },
                                    leadingActions = leading,
                                    trailingActions = trailing
                                )
                            }
                        }
                    )
                }
            }
        }
        return fixture
    }

    private fun screenBounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionOnScreen, Size(node.size.width.toFloat(), node.size.height.toFloat()))
    }

    private fun tapOutsideOverAnAction() {
        val action = screenBounds("outside_action").center
        val scrim = screenBounds("chat_intelligence_scrim")
        val local = action - scrim.topLeft
        compose.onNodeWithTag("chat_intelligence_scrim").performTouchInput { click(local) }
    }

    private fun assertNoMessageSettings() {
        compose.onNodeWithText("Message settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_answer_detail_concise").assertDoesNotExist()
        compose.onNodeWithTag("chat_answer_detail_normal").assertDoesNotExist()
        compose.onNodeWithTag("chat_answer_detail_detailed").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_apply").assertDoesNotExist()
    }

    @Test fun focusedHardwareEditorShowsOnlyTheModeChipUntilItIsClicked() {
        val fixture = mount("")
        compose.onNodeWithTag("chat_intelligence_effort").assertDoesNotExist()
        compose.runOnIdle { assertTrue(fixture.inputMode.requestInputMode(InputMode.Keyboard)) }
        compose.onNodeWithTag("chat_message_input").performClick().assertIsFocused()
        compose.onNodeWithTag("chat_intelligence_effort").assertIsDisplayed()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_slider").assertDoesNotExist()
        assertNoMessageSettings()
        compose.runOnIdle { fixture.focus.clearFocus(force = true) }
        compose.onNodeWithTag("chat_intelligence_effort").assertDoesNotExist()
        compose.runOnIdle { assertTrue(fixture.selections.isEmpty()) }
    }

    @Test fun keyboardPopupFocusesAfterMeasurementAndKeepsTheFirstPointerSelection() {
        val fixture = mount(ultraEnabled = true)
        compose.onNodeWithTag("chat_message_input").performClick().assertIsFocused()
        compose.runOnIdle { assertTrue(fixture.inputMode.requestInputMode(InputMode.Keyboard)) }
        compose.onNodeWithTag("chat_intelligence_effort").performSemanticsAction(SemanticsActions.OnClick) { it() }
        val slider = compose.onNodeWithTag("chat_intelligence_slider")
        slider.assertIsDisplayed().assertIsFocused()
        slider.performTouchInput { click(Offset(width * 0.75f, center.y)) }
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "PRO"))
        compose.runOnIdle { assertTrue(fixture.selections.isEmpty()) }
    }

    @Test fun touchPopupAcceptsHardwareKeysWithoutMovingTheEditorCursorOrCommittingEarly() {
        val mode = object : InputModeManager {
            private val current = mutableStateOf(InputMode.Touch)
            override val inputMode get() = current.value
            override fun requestInputMode(inputMode: InputMode): Boolean {
                current.value = inputMode
                return true
            }
        }
        val fixture = mount(ultraEnabled = true, inputMode = mode)
        val editor = compose.onNodeWithTag("chat_message_input")
        editor.performClick().assertIsFocused()
        val cursor = fixture.input.selection
        compose.onNodeWithTag("chat_intelligence_effort").performTouchInput { click(center) }
        val slider = compose.onNodeWithTag("chat_intelligence_slider").assertIsDisplayed()
        compose.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        fun press(key: Key) {
            editor.assertIsFocused().performKeyInput {
                keyDown(key)
                keyUp(key)
            }
        }
        press(Key.DirectionRight)
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, IntelligenceEffort.DEEP.title))
        press(Key.MoveHome)
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, IntelligenceEffort.INSTANT.title))
        press(Key.MoveEnd)
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, IntelligenceEffort.ULTRA.title))
        compose.runOnIdle { assertTrue(fixture.selections.isEmpty()) }
        press(Key.Enter)
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(IntelligenceEffort.ULTRA), fixture.selections)
            assertEquals("Saved draft", fixture.input.text.toString())
            assertEquals(cursor, fixture.input.selection)
        }
    }

    @Test fun clickingTheChipCoversTheActualMultilineComposerWithoutMovingIt() {
        val fixture = mount("First draft line\nSecond draft line\nThird draft line")
        compose.onNodeWithTag("chat_message_input").performClick().assertIsFocused()
        compose.onNodeWithTag("chat_intelligence_effort").assertIsDisplayed()
        val before = screenBounds("chat_input_glass")
        val selection = fixture.input.selection
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_panel").assertIsDisplayed()
        compose.onNodeWithTag("chat_intelligence_slider").assertIsDisplayed()
        val overlay = screenBounds("chat_intelligence_panel")
        assertEquals(before.left, overlay.left, 1f)
        assertEquals(before.top, overlay.top, 1f)
        assertEquals(before.width, overlay.width, 1f)
        assertEquals(before.height, overlay.height, 1f)
        assertEquals(before, screenBounds("chat_input_glass"))
        assertNoMessageSettings()
        tapOutsideOverAnAction()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.onNodeWithTag("chat_message_input").assertIsFocused()
        compose.runOnIdle {
            assertEquals("First draft line\nSecond draft line\nThird draft line", fixture.input.text.toString())
            assertEquals(selection, fixture.input.selection)
            assertTrue(fixture.selections.isEmpty())
        }
    }

    @Test fun sliderChangesStayPendingUntilTheConsumedOutsideTapCommitsOnce() {
        val fixture = mount()
        compose.onNodeWithTag("chat_message_input").performClick()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(IntelligenceEffort.PRO.sliderIndex.toFloat()) }
        compose.onNodeWithTag("chat_intelligence_slider").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "PRO"))
        compose.runOnIdle {
            assertEquals(IntelligenceEffort.BALANCED, fixture.effort.value)
            assertTrue(fixture.selections.isEmpty())
        }
        tapOutsideOverAnAction()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(IntelligenceEffort.PRO), fixture.selections)
            assertEquals(IntelligenceEffort.PRO, fixture.effort.value)
            assertEquals(0, fixture.outsideClicks)
        }
        compose.onNodeWithTag("outside_action").performClick()
        compose.runOnIdle {
            assertEquals(1, fixture.outsideClicks)
            assertEquals(listOf(IntelligenceEffort.PRO), fixture.selections)
        }
    }

    @Test fun allSevenStopsShareOnePendingSelectionAndOutsideTapPreservesTheDraft() {
        val fixture = mount("First line\nSecond line\nThird line", ultraEnabled = true)
        val original = fixture.input.text.toString()
        compose.onNodeWithTag("chat_message_input").performClick()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        val slider = compose.onNodeWithTag("chat_intelligence_slider")
        IntelligenceEffort.orderedLevels.forEachIndexed { index, level ->
            slider.performTouchInput {
                click(Offset(width * (111f + (1144f / 6f) * index) / 1366f, center.y))
            }
            slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, level.title))
        }
        compose.runOnIdle { assertTrue(fixture.selections.isEmpty()) }
        tapOutsideOverAnAction()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(IntelligenceEffort.ULTRA), fixture.selections)
            assertEquals(original, fixture.input.text.toString())
        }
    }

    @Test fun optOutClampsUltraAndDisabledInputRejectsTouches() {
        val enabled = mutableStateOf(true)
        val effort = mutableStateOf(IntelligenceEffort.FAST)
        compose.setContent {
            CompositionLocalProvider(LocalUltraEnabled provides false) {
                IntelligenceSlider(effort.value, { effort.value = it }, Modifier.testTag("effort"), enabled.value, motionEnabled = false)
            }
        }
        val slider = compose.onNodeWithTag("effort")
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "PRO"))
        compose.runOnIdle { enabled.value = false }
        slider.assertIsNotEnabled().performTouchInput { click(Offset(8f, center.y)) }
        compose.runOnIdle { assertEquals(IntelligenceEffort.PRO, effort.value) }
    }

    @Test fun tapsInsideThePanelAndModeLabelsDoNotDismissOrCommit() {
        val fixture = mount("First line\nSecond line\nThird line")
        compose.onNodeWithTag("chat_message_input").performClick()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_panel").performTouchInput { click(Offset(width / 2f, 8f)) }
        compose.onNodeWithTag("chat_intelligence_panel").assertIsDisplayed()
        compose.onNodeWithTag("chat_effort_setting_fast").performClick()
        compose.onNodeWithTag("chat_intelligence_slider").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Fast"))
        compose.runOnIdle { assertTrue(fixture.selections.isEmpty()) }
        tapOutsideOverAnAction()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(IntelligenceEffort.FAST), fixture.selections) }
    }

    @Test fun advancedSettingsExposeExplicitLengthAndAutomaticResetWithoutOpeningAMessageDialog() {
        val effort = mutableStateOf<IntelligenceEffort?>(IntelligenceEffort.INSTANT)
        val detail = mutableStateOf<ResponseDetail?>(null)
        val effortSelections = mutableListOf<IntelligenceEffort?>()
        val detailSelections = mutableListOf<ResponseDetail?>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ConversationResponseSettings(
                        effort = effort.value,
                        onSelectEffort = {
                            effortSelections += it
                            effort.value = it
                            // The view model's mode-selection contract restores automatic length.
                            detail.value = null
                        },
                        answerDetail = detail.value,
                        onSelectAnswerDetail = {
                            detailSelections += it
                            detail.value = it
                        },
                        profilePreview = { level -> Text("Effective profile: ${level?.composerTitle() ?: "default"}") }
                    )
                }
            }
        }
        compose.onNodeWithTag("chat_answer_detail_auto").assertIsSelected()
        compose.onNodeWithTag("chat_answer_detail_detailed").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(ResponseDetail.DETAILED), detailSelections)
            assertTrue(effortSelections.isEmpty())
        }
        compose.onNodeWithTag("chat_profile_preview").performScrollTo().performClick()
        compose.onNodeWithText("Effective profile: Instant").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("chat_effort_setting_pro").performScrollTo().performClick()
        compose.onNodeWithTag("chat_answer_detail_auto").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Effective profile: PRO").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("chat_answer_detail_concise").performScrollTo().performClick()
        compose.onNodeWithTag("chat_answer_detail_auto").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(IntelligenceEffort.PRO), effortSelections)
            assertEquals(listOf(ResponseDetail.DETAILED, ResponseDetail.CONCISE, null), detailSelections)
            assertEquals(IntelligenceEffort.PRO, effort.value)
        }
        compose.onNodeWithTag("chat_effort_default").performScrollTo().performClick()
        compose.onNodeWithText("Effective profile: default").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Message settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_slider").assertDoesNotExist()
    }

    @Test fun unavailableAdvancedSettingsCannotChangeEffortOrAnswerLength() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ConversationResponseSettings(
                        effort = IntelligenceEffort.BALANCED,
                        onSelectEffort = { error("Unavailable effort must not change") },
                        answerDetail = null,
                        onSelectAnswerDetail = { error("Unavailable detail must not change") },
                        enabled = false
                    )
                }
            }
        }
        val tags = listOf("chat_effort_default", "chat_answer_detail_auto") +
            IntelligenceEffort.standardLevels.map { "chat_effort_setting_${it.name.lowercase()}" } +
            ResponseDetail.entries.map { "chat_answer_detail_${it.name.lowercase()}" }
        tags.forEach { compose.onNodeWithTag(it).performScrollTo().assertIsNotEnabled() }
    }
}
