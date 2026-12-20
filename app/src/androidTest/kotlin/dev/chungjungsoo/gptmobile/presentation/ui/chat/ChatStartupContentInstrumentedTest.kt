package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Controlled UI tests; ViewModel admission, persistence and accepted-turn transitions have separate owners. */
class ChatStartupContentInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val profiles = listOf(
        PlatformV2(uid = "local", name = "Local assistant", compatibleType = ClientType.LLAMA, model = "local-model"),
        PlatformV2(uid = "last", name = "Last used profile", model = "saved-model")
    )
    private val modes = listOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED, NewChatType.GITHUB, NewChatType.RESEARCH)

    @Test
    fun privacySwitchIsDirectlyAccessibleAndCannotUnlockSavedChats() {
        var selected by mutableStateOf(false)
        var saved by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                    ChatStartupContent(
                        mode = NewChatType.SINGLE,
                        modes = modes,
                        profiles = profiles,
                        selectedProfileUids = listOf("last"),
                        onModeSelected = {},
                        onProfileSelected = {},
                        onManageProfiles = {},
                        modifier = Modifier.weight(1f),
                        animate = false
                    )
                    ChatInputBox(
                        privacyAction = {
                            dev.chungjungsoo.gptmobile.presentation.common.ComposerPrivacyControl(
                                selected = selected,
                                locked = saved,
                                enabled = true,
                                onChanged = { selected = it }
                            )
                        }
                    )
                }
            }
        }
        val toggle = compose.onNodeWithTag("chat_startup_privacy")
        fun assertAboveSend() {
            val bounds = toggle.fetchSemanticsNode().boundsInRoot
            val send = compose.onNodeWithTag("chat_send").fetchSemanticsNode().boundsInRoot
            val bubble = compose.onNodeWithTag("chat_input_glass").fetchSemanticsNode().boundsInRoot
            org.junit.Assert.assertTrue(bounds.bottom <= bubble.top && bounds.right >= send.center.x && bounds.left <= send.center.x)
        }
        toggle.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsOff().performClick()
        toggle.assertIsOn()
        assertAboveSend()
        compose.onNodeWithTag("chat_startup_privacy_options").assertIsDisplayed()
        compose.onNodeWithTag("chat_startup_privacy_status_last").assertDoesNotExist()
        compose.onNodeWithText("unverified", substring = true, ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Route checked", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("chat_message_input").performClick()
        compose.waitForIdle()
        assertAboveSend()
        compose.runOnIdle { saved = true }
        toggle.assertIsDisplayed().assertIsOn().assertIsNotEnabled()
        assertAboveSend()
    }

    @Test
    fun singleSelectionAndRestoredProfileHaveAccessibleIdentity() {
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = NewChatType.SINGLE,
                    modes = modes,
                    profiles = profiles,
                    selectedProfileUids = listOf("last"),
                    onModeSelected = {},
                    onProfileSelected = {},
                    onManageProfiles = {},
                    modifier = Modifier.fillMaxSize(),
                    animate = false
                )
            }
        }
        compose.onNodeWithTag("chat_startup_mode_SINGLE").performScrollTo().assertIsSelected()
        modes.filterNot { it == NewChatType.SINGLE }.forEach { mode ->
            compose.onNodeWithTag("chat_startup_mode_${mode.name}").assertIsNotSelected()
        }
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Last used profile").assertIsDisplayed()
    }

    @Test
    fun selectedProfilesAreNamesOnlyAndBetaLabelsAreOwnedByTheirModes() {
        val unnamed = PlatformV2(uid = "unnamed", name = "", model = "technical-model-must-not-appear")
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = NewChatType.COMBINED,
                    modes = modes,
                    profiles = profiles + unnamed,
                    selectedProfileUids = listOf("last", "unnamed"),
                    onModeSelected = {},
                    onProfileSelected = {},
                    onManageProfiles = {},
                    modifier = Modifier.fillMaxSize(),
                    animate = false
                )
            }
        }
        compose.onAllNodesWithText("BETA", substring = true).assertCountEquals(2)
        compose.onNodeWithText("Last used profile, Unnamed profile").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("saved-model", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_profile_unnamed").performScrollTo().assertIsSelected()
        compose.onNodeWithText("technical-model-must-not-appear", substring = true).assertDoesNotExist()
        compose.onNodeWithText("local-model", substring = true).assertDoesNotExist()
    }

    @Test
    fun modeSelectionRetainsProfilesAndMultiPickerStaysOpenUntilExplicitDismissal() {
        var mode by mutableStateOf(NewChatType.SINGLE)
        var selectedUids by mutableStateOf(listOf("last"))
        val modeRequests = mutableListOf<NewChatType>()
        val profileRequests = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = mode,
                    modes = modes,
                    profiles = profiles,
                    selectedProfileUids = selectedUids,
                    onModeSelected = {
                        mode = it
                        modeRequests += it
                    },
                    onProfileSelected = { uid ->
                        profileRequests += uid
                        selectedUids = if (uid in selectedUids) selectedUids - uid else selectedUids + uid
                    },
                    onManageProfiles = {},
                    modifier = Modifier.fillMaxSize(),
                    animate = false
                )
            }
        }
        compose.onNodeWithTag("chat_startup_mode_MULTI_CHAT").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(listOf("last"), selectedUids) }
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_profile_local").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("chat_startup_profile_menu").assertIsDisplayed()
        compose.onNodeWithTag("chat_startup_profile_last").assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(NewChatType.MULTI_CHAT), modeRequests)
            assertEquals(listOf("local"), profileRequests)
            assertEquals(listOf("last", "local"), selectedUids)
        }
    }

    @Test
    fun multiPickerSurvivesSavingAndCanRemoveAnUnavailableParticipant() {
        var saving by mutableStateOf(false)
        var selected by mutableStateOf(listOf("last", "removed"))
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = NewChatType.COMBINED,
                    modes = modes,
                    profiles = profiles,
                    selectedProfileUids = selected,
                    onModeSelected = {},
                    onProfileSelected = { error("Selection is locked during persistence") },
                    onManageProfiles = {},
                    modifier = Modifier.fillMaxSize(),
                    enabled = !saving,
                    savingSelection = saving,
                    onRemoveUnavailable = { saving = true },
                    animate = false
                )
            }
        }
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_remove_unavailable").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_profile_menu").assertIsDisplayed()
        compose.onNodeWithTag("chat_startup_profile_local").assertIsNotEnabled()
        compose.runOnIdle {
            selected = listOf("last")
            saving = false
        }
        compose.onNodeWithTag("chat_startup_remove_unavailable").assertDoesNotExist()
        compose.onNodeWithTag("chat_startup_profile_last").assertIsSelected()
        compose.onNodeWithTag("chat_startup_done").performScrollTo().performClick()
        compose.onNodeWithTag("chat_startup_profile_menu").assertDoesNotExist()
    }

    @Test
    fun unavailableLastProfileRequiresExplicitChoiceAndOffersProfileManagement() {
        var manages = 0
        val profileRequests = mutableListOf<String>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = NewChatType.SINGLE,
                    modes = modes,
                    profiles = profiles,
                    selectedProfileUids = listOf("removed"),
                    onModeSelected = {},
                    onProfileSelected = { profileRequests += it },
                    onManageProfiles = { manages++ },
                    modifier = Modifier.fillMaxSize(),
                    animate = false
                )
            }
        }
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo()
        compose.onNodeWithText(context.getString(R.string.chat_startup_profile_unavailable)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), profileRequests) }
        compose.onNodeWithTag("chat_startup_profile_picker").performClick()
        compose.onNodeWithTag("chat_startup_manage_profiles").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, manages)
            assertEquals(emptyList<String>(), profileRequests)
        }
    }

    @Test
    fun disabledControlsAndUnregisteredModesCannotChangeSelection() {
        var callbacks = 0
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = NewChatType.SINGLE,
                    modes = modes.filter { it.requiredPluginId == null },
                    profiles = profiles,
                    selectedProfileUids = listOf("last"),
                    onModeSelected = { callbacks++ },
                    onProfileSelected = { callbacks++ },
                    onManageProfiles = { callbacks++ },
                    modifier = Modifier.fillMaxSize(),
                    enabled = false,
                    animate = false
                )
            }
        }
        compose.onNodeWithTag("chat_startup_mode_GITHUB").assertDoesNotExist()
        compose.onNodeWithTag("chat_startup_mode_RESEARCH").assertDoesNotExist()
        compose.onNodeWithTag("chat_startup_mode_MULTI_CHAT").performScrollTo().assertIsNotEnabled().performTouchInput { click() }
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo().assertIsNotEnabled().performTouchInput { click() }
        compose.onNodeWithTag("chat_startup_profile_menu").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, callbacks) }
    }

    @Test
    fun largeTextInNarrowShortRtlWindowKeepsEveryModeReachable() {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black)) {
                    Box(Modifier.width(260.dp).height(260.dp)) {
                        ChatStartupContent(
                            mode = NewChatType.SINGLE,
                            modes = modes,
                            profiles = profiles,
                            selectedProfileUids = listOf("last"),
                            onModeSelected = {},
                            onProfileSelected = {},
                            onManageProfiles = {},
                            modifier = Modifier.fillMaxSize(),
                            animate = false
                        )
                    }
                }
            }
        }
        modes.forEach { mode ->
            compose.onNodeWithTag("chat_startup_mode_${mode.name}").performScrollTo().assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("chat_startup_profile_picker").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("chat_startup_manage_profiles").performScrollTo().assertIsDisplayed()
    }
}
