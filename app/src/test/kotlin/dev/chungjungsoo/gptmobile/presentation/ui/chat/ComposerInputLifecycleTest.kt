package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import android.view.Surface
import android.view.SurfaceControl
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshotCache
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ComposerInputLifecycleTest {
    val compose = createComposeRule()

    @get:Rule val surfacesAndCompose = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assertEquals(0, ComposerSurfaceQueueShadow.liveSurfaceCount())
        }

        override fun after() {
            ComposerSurfaceQueueShadow.releaseAllSurfaces()
        }
    }).around(compose)

    @Test fun studioOwnerWaitsForCreationAndRejectsAStaleSnapshotAfterPop() {
        val owner = object : LifecycleOwner, ViewModelStoreOwner {
            override val lifecycle = LifecycleRegistry(this)
            override val viewModelStore = ViewModelStore()
        }
        var mounted = false
        compose.setContent {
            mounted = chatViewModelOwner(owner) === owner
        }
        compose.runOnIdle {
            assertFalse(mounted)
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            assertFalse(owner.lifecycle.allowsChatStoreAccess(Lifecycle.State.INITIALIZED))
        }
        compose.runOnIdle {
            assertTrue(mounted)
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            assertFalse(owner.lifecycle.allowsChatStoreAccess(Lifecycle.State.CREATED))
        }
        compose.runOnIdle { assertFalse(mounted) }
    }

    @Test fun sendingReleasesFocusBeforeDispatchAndPreservesTheExactDraft() {
        var focused = false
        var sent: String? = null
        val draft = "  A complete draft\nwith Unicode \uD83D\uDCAC and trailing spaces  \n"
        val input = TextFieldState(draft)
        val diagnosticEvents = mutableListOf<String>()
        val diagnostics = diagnosticCollector(diagnosticEvents)
        compose.setContent {
            val semanticsOwner = (LocalView.current as RootForTest).semanticsOwner
            MaterialTheme {
                ChatInputBox(inputState = input, attachmentsEnabled = false, diagnostics = diagnostics, onComposerFocusChanged = { focused = it }) {
                    assertEditorReleasedFocus(semanticsOwner)
                    assertFalse(focused)
                    assertTrue(diagnosticEvents.contains("RELEASE_SEND"))
                    assertFalse(diagnosticEvents.contains("RELEASE_SHORTCUT"))
                    sent = input.text.toString()
                }
            }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.runOnIdle { assertTrue(focused) }
        compose.onNodeWithTag("chat_send").performClick()
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.runOnIdle {
            assertFalse(focused)
            assertEquals(draft, sent)
            assertEquals(draft, input.text.toString())
        }
    }

    @Test fun backgroundRunStartKeepsTheCurrentDraftFocusedAndEditable() {
        var running by mutableStateOf(false)
        val input = TextFieldState("Saved draft")
        val diagnosticEvents = mutableListOf<String>()
        val diagnostics = diagnosticCollector(diagnosticEvents)
        compose.setContent {
            MaterialTheme { ChatInputBox(inputState = input, attachmentsEnabled = false, isRunning = running, diagnostics = diagnostics) }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.runOnIdle { running = true }
        compose.onNodeWithContentDescription("Message input").assertIsFocused()
        compose.runOnIdle { assertEquals("Saved draft", input.text.toString()) }
        compose.onNodeWithContentDescription("Message input").performTextInput(" after start")
        compose.onNodeWithContentDescription("Message input").assertIsFocused()
        compose.runOnIdle {
            assertEquals("Saved draft after start", input.text.toString())
            assertTrue(diagnosticEvents.contains("EDITOR_FOCUSED"))
            assertFalse(diagnosticEvents.any { it.startsWith("RELEASE_") || it == "DETACHED" })
        }
    }

    @Test fun debugOffOnKeepsTheDraftFocusedAndDisposalRecordsTheNewCaptureOwner() {
        val wasEnabled = LocalDiagnosticsPolicy.enabled
        val captures = ReportDiagnosticSnapshotCache()
        var captureEpoch by mutableStateOf(0)
        var visible by mutableStateOf(true)
        var focused = false
        var keyboardHides = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() {
                keyboardHides++
            }
        }
        val input = TextFieldState("Retained through diagnostic changes")
        try {
            LocalDiagnosticsPolicy.setEnabled(true)
            compose.setContent {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    MaterialTheme {
                        val diagnostics = remember(captureEpoch) {
                            val origin = requireNotNull(captures.captureOrigin())
                            ComposerInputDiagnostics(
                                generation = requireNotNull(ComposerInputDiagnostics.nextGeneration()),
                                originIsCurrent = { captures.isCurrent(origin) },
                                publish = { fields, time ->
                                    IssueReportDiagnostics.fromFields("MANUAL_REPORT", fields, time)?.let { captures.retain(it, origin) }
                                },
                                elapsedMillis = android.os.SystemClock::elapsedRealtime
                            )
                        }
                        if (visible) ChatInputBox(inputState = input, attachmentsEnabled = false, diagnostics = diagnostics, onComposerFocusChanged = { focused = it })
                    }
                }
            }
            compose.onNodeWithContentDescription("Message input").performClick().assertIsFocused()
            var priorGeneration: JsonPrimitive? = null
            compose.runOnIdle {
                priorGeneration = requireNotNull(captures.latest("APP")).values["composer_generation"] as JsonPrimitive
                LocalDiagnosticsPolicy.setEnabled(false)
                captures.clear()
                LocalDiagnosticsPolicy.setEnabled(true)
                captureEpoch++
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Message input").assertIsFocused()
            compose.runOnIdle {
                val current = requireNotNull(captures.latest("APP"))
                assertTrue(priorGeneration != current.values["composer_generation"])
                assertTrue(focused)
                assertEquals(0, keyboardHides)
                assertEquals("Retained through diagnostic changes", input.text.toString())
                visible = false
            }
            // Detachment can clear focus before disposal, so verify the removed editor's state.
            compose.onNodeWithContentDescription("Message input").assertDoesNotExist()
            compose.runOnIdle {
                val current = requireNotNull(captures.latest("APP"))
                val events = (1..8).mapNotNull { (current.values["composer_event_$it"] as? JsonPrimitive)?.content }
                assertTrue(events.contains("RELEASE_DISPOSE"))
                assertTrue(events.indexOf("RELEASE_DISPOSE") < events.indexOf("DETACHED"))
                assertTrue(priorGeneration != current.values["composer_generation"])
                assertFalse(focused)
                assertEquals(JsonPrimitive(false), current.values["composer_focused"])
                assertEquals("Retained through diagnostic changes", input.text.toString())
            }
        } finally {
            LocalDiagnosticsPolicy.setEnabled(wasEnabled)
            captures.clear()
        }
    }

    @Test fun runStartAndSendDoNotDismissAnotherEditorsInputSession() {
        val draft = TextFieldState("Retained")
        var running by mutableStateOf(false)
        var sent = false
        var keyboardHides = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() {
                keyboardHides++
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                MaterialTheme {
                    Column {
                        ChatInputBox(inputState = draft, attachmentsEnabled = false, isRunning = running) { sent = true }
                        androidx.compose.foundation.text.BasicTextField(state = rememberTextFieldState("Other draft"), modifier = Modifier.testTag("other_editor"))
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.onNodeWithTag("other_editor").performClick()
        compose.onNodeWithTag("chat_send").performClick()
        compose.onNodeWithTag("other_editor").assertIsFocused()
        // A retained draft keeps delivery options available without taking focus.
        compose.runOnIdle { running = true }
        compose.onNodeWithTag("chat_send").assertIsEnabled()
        compose.onNodeWithTag("chat_stop").assertIsEnabled()
        compose.onNodeWithTag("other_editor").assertIsFocused()
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.runOnIdle {
            assertEquals("Retained", draft.text.toString())
            draft.edit { replace(0, length, "") }
        }
        compose.onNodeWithTag("chat_send").assertDoesNotExist()
        compose.onNodeWithTag("chat_stop").assertIsEnabled()
        compose.onNodeWithTag("other_editor").assertIsFocused()
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.runOnIdle {
            assertTrue(sent)
            assertEquals(0, keyboardHides)
        }
    }

    @Test fun releasedComposerDoesNotAddAKeyboardTraversalStop() {
        lateinit var focusManager: FocusManager
        compose.setContent {
            focusManager = LocalFocusManager.current
            MaterialTheme {
                Column {
                    androidx.compose.foundation.text.BasicTextField(state = rememberTextFieldState("Other draft"), modifier = Modifier.testTag("other_editor"))
                    ChatInputBox(inputState = rememberTextFieldState("Retained"), attachmentsEnabled = false)
                }
            }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Previous)) }
        compose.onNodeWithTag("other_editor").assertIsFocused()
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.onNodeWithTag("chat_send").performClick()
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Previous)) }
        compose.onNodeWithTag("other_editor").assertIsFocused()
    }

    @Test fun keyboardShortcutReleasesActualEditorFocusBeforeDispatchAndAllowsAFreshDraft() {
        lateinit var inputModeManager: InputModeManager
        var focused = false
        var sent: String? = null
        var sends = 0
        val input = TextFieldState("Exact keyboard draft")
        val diagnosticEvents = mutableListOf<String>()
        val diagnostics = diagnosticCollector(diagnosticEvents)
        compose.setContent {
            inputModeManager = LocalInputModeManager.current
            val semanticsOwner = (LocalView.current as RootForTest).semanticsOwner
            MaterialTheme {
                ChatInputBox(inputState = input, attachmentsEnabled = false, diagnostics = diagnostics, onComposerFocusChanged = { focused = it }) {
                    assertEditorReleasedFocus(semanticsOwner)
                    assertFalse(focused)
                    assertTrue(diagnosticEvents.contains("RELEASE_SHORTCUT"))
                    assertFalse(diagnosticEvents.contains("RELEASE_SEND"))
                    sent = input.text.toString()
                    sends++
                }
            }
        }
        compose.runOnIdle { assertTrue(inputModeManager.requestInputMode(InputMode.Keyboard)) }
        compose.onNodeWithContentDescription("Message input").performClick().assertIsFocused()
        compose.runOnIdle {
            assertEquals(InputMode.Keyboard, inputModeManager.inputMode)
            assertTrue(focused)
        }
        compose.onNodeWithContentDescription("Message input").performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.Enter)
            keyUp(Key.Enter)
            keyUp(Key.CtrlLeft)
        }
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.runOnIdle {
            assertEquals(1, sends)
            assertEquals("Exact keyboard draft", sent)
            assertEquals("Exact keyboard draft", input.text.toString())
            assertFalse(focused)
        }
        compose.onNodeWithContentDescription("Message input").performClick().performTextInput(" another draft")
        compose.onNodeWithContentDescription("Message input").assertIsFocused()
        compose.runOnIdle {
            assertTrue(focused)
            assertTrue(input.text.toString().contains("another draft"))
            assertEquals(1, sends)
        }
    }

    @Test fun runStartDoesNotStealAnotherEditorsInputSession() {
        var running by mutableStateOf(false)
        val input = TextFieldState("Retained composer draft")
        compose.setContent {
            MaterialTheme {
                Column {
                    ChatInputBox(inputState = input, attachmentsEnabled = false, isRunning = running)
                    androidx.compose.foundation.text.BasicTextField(state = rememberTextFieldState("Other draft"), modifier = Modifier.testTag("other_editor"))
                }
            }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.onNodeWithTag("other_editor").performClick().assertIsFocused()
        compose.runOnIdle { running = true }
        compose.onNodeWithTag("other_editor").assertIsFocused()
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.runOnIdle { assertEquals("Retained composer draft", input.text.toString()) }
    }

    @Test fun disposingAnUnfocusedComposerDoesNotDismissAnotherEditorsSession() {
        var visible by mutableStateOf(true)
        var keyboardHides = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() {
                keyboardHides++
            }
        }
        val otherInput = TextFieldState("Other draft")
        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                MaterialTheme {
                    Column {
                        if (visible) ChatInputBox(inputState = rememberTextFieldState("Retained"), attachmentsEnabled = false)
                        androidx.compose.foundation.text.BasicTextField(state = otherInput, modifier = Modifier.testTag("other_editor"))
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.onNodeWithTag("other_editor").performClick()
        compose.runOnIdle { visible = false }
        compose.onNodeWithContentDescription("Message input").assertDoesNotExist()
        compose.onNodeWithTag("other_editor").assertIsFocused()
        compose.runOnIdle {
            assertEquals(0, keyboardHides)
            assertEquals("Other draft", otherInput.text.toString())
        }
    }

    @Test fun removingFocusedComposerReleasesFocusWithoutDiscardingDraft() {
        var visible by mutableStateOf(true)
        var focused = false
        val input = TextFieldState("Retained draft")
        compose.setContent {
            MaterialTheme {
                Column {
                    Text("Persistent chat screen")
                    if (visible) ChatInputBox(inputState = input, attachmentsEnabled = false, onComposerFocusChanged = { focused = it })
                }
            }
        }
        compose.onNodeWithContentDescription("Message input").performClick()
        compose.runOnIdle {
            assertTrue(focused)
            visible = false
        }
        compose.runOnIdle {
            assertFalse(focused)
            assertEquals("Retained draft", input.text.toString())
            visible = true
        }
        compose.onNodeWithContentDescription("Message input").assertIsNotFocused()
        compose.runOnIdle { assertEquals("Retained draft", input.text.toString()) }
    }

    @Test fun platformBufferQueueSurfacesRetainTheirReleaseLifecycle() {
        // Call the Android object, not the shadow, to verify the hidden API mapping.
        val queueClass = Class.forName("android.graphics.BLASTBufferQueue")
        val queue = queueClass.getConstructor(String::class.java, Boolean::class.javaPrimitiveType)
            .newInstance("composer-lifecycle-test", false)
        try {
            queueClass.getMethod(
                "update",
                SurfaceControl::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ).invoke(queue, null, 64, 32, 1)
            for (factory in listOf("createSurface", "createSurfaceWithHandle")) {
                val surface = queueClass.getMethod(factory).invoke(queue) as Surface
                try {
                    assertTrue("$factory must allocate a valid surface", surface.isValid)
                } finally {
                    surface.release()
                }
                assertFalse("$factory must retain real release semantics", surface.isValid)
            }
        } finally {
            queueClass.getMethod("destroy").invoke(queue)
        }
    }

    private fun diagnosticCollector(events: MutableList<String>) = ComposerInputDiagnostics(
        generation = 1,
        originIsCurrent = { true },
        publish = { fields, _ -> events += (1..8).mapNotNull { fields["composer_event_$it"] as? String } },
        elapsedMillis = android.os.SystemClock::elapsedRealtime
    )

    private fun assertEditorReleasedFocus(owner: SemanticsOwner) {
        // Read fresh semantics on the dispatch thread; the reporting callback alone
        // must not be able to conceal an editor that still owns the input session.
        val editor = owner.getAllSemanticsNodes(mergingEnabled = true).single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Message input") == true
        }
        assertFalse("Editor still owns focus at dispatch", editor.config[SemanticsProperties.Focused])
    }
}
