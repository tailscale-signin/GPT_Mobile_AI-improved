package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.common.BatchPrivacyControl
import dev.chungjungsoo.gptmobile.presentation.ui.home.NewChatTypeScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h768dp-xhdpi")
class BatchLauncherTest {
    @get:Rule val compose = createComposeRule()

    @Test fun batchShowsDisabledPrivacyAndReturnsToAnIndependentChatSwitch() {
        val batchOpen = mutableStateOf(false)
        val privateChat = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (batchOpen.value) {
                    BatchPrivacyControl()
                } else {
                    NewChatTypeScreen(
                        privacySelected = privateChat.value,
                        onPrivacyChanged = { privateChat.value = it },
                        features = AppFeatureSettings(openRouterBatchProcessing = true),
                        onBack = {},
                        onOpenBatch = { batchOpen.value = true },
                        onChoose = { error("Batch must not create a conversation") }
                    )
                }
            }
        }
        val chatSwitch = compose.onNodeWithTag("new_chat_privacy")
        val batchSwitch = compose.onNodeWithTag("batch_privacy_mode")
        chatSwitch.assertIsEnabled().assertIsOn()
        compose.onNodeWithTag("new_chat_type_screen").performScrollToNode(hasTestTag("new_chat_type_BATCH"))
        compose.onNodeWithTag("new_chat_type_BATCH").performClick()
        chatSwitch.assertDoesNotExist()
        batchSwitch.assertIsDisplayed().assertIsOff().assertIsNotEnabled().performTouchInput { click() }
        batchSwitch.assertIsOff()
        compose.onNodeWithTag("batch_privacy_mode_options").assertDoesNotExist()
        compose.runOnIdle { batchOpen.value = false }
        batchSwitch.assertDoesNotExist()
        chatSwitch.assertIsEnabled().assertIsOn().performClick().assertIsOff()
    }

    @Test fun startupOpensBatchSeparatelyAndKeepsChatSelection() {
        val allowed = mutableStateOf(false)
        val installed = mutableStateOf(false)
        var opened = 0
        compose.setContent {
            MaterialTheme {
                ChatStartupContent(
                    mode = NewChatType.SINGLE,
                    modes = NewChatType.entries,
                    profiles = emptyList(),
                    selectedProfileUids = emptyList(),
                    onModeSelected = { error("Batch must not select a chat mode") },
                    onProfileSelected = {},
                    onManageProfiles = {},
                    modifier = Modifier.fillMaxSize(),
                    animate = false,
                    onOpenBatch = if (installed.value) ({ opened++ }) else null,
                    batchAllowed = allowed.value,
                    researchAllowed = allowed.value
                )
            }
        }
        val batch = compose.onNodeWithTag("chat_startup_mode_BATCH")
        batch.assertDoesNotExist()
        compose.runOnIdle { installed.value = true }
        compose.onNodeWithTag("chat_startup_mode_RESEARCH").performScrollTo().assertIsNotEnabled()
        batch.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { allowed.value = true }
        batch.performClick()
        compose.onNodeWithTag("chat_startup_mode_SINGLE").assertIsSelected()
        compose.onNodeWithTag("chat_startup_mode_RESEARCH").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun creationListOpensBatchIndependentlyOfChatPrivacyAndOtherPlugins() {
        val settings = mutableStateOf(AppFeatureSettings().withToolPluginEnabled(ToolPluginId.GITHUB, false))
        val privacy = mutableStateOf(true)
        var opened = 0
        compose.setContent {
            MaterialTheme {
                NewChatTypeScreen(
                    privacySelected = privacy.value,
                    onPrivacyChanged = { privacy.value = it },
                    features = settings.value,
                    onBack = {},
                    onOpenBatch = { opened++ },
                    onChoose = { error("Batch must not create a conversation") }
                )
            }
        }
        val batch = compose.onNodeWithTag("new_chat_type_BATCH")
        batch.assertDoesNotExist()
        compose.runOnIdle { settings.value = settings.value.copy(openRouterBatchProcessing = true) }
        compose.onNodeWithTag("new_chat_type_screen").performScrollToNode(hasTestTag("new_chat_type_BATCH"))
        batch.assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(true, privacy.value)
            privacy.value = false
        }
        batch.performClick()
        compose.runOnIdle {
            assertEquals(2, opened)
            settings.value = settings.value.copy(openRouterBatchProcessing = false)
        }
        batch.assertDoesNotExist()
    }
}
