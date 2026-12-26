package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h640dp")
class DelegationSettingsContentTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun detailedControlsStayHiddenUntilAdvancedIsExpanded() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(ModelDelegationSettings(), emptyList(), false, null, {}, {})
                }
            }
        }
        compose.onNodeWithText("Search Queries: 9").assertDoesNotExist()
        compose.onNodeWithText("Workers").performScrollTo().performClick()
        compose.onNodeWithTag("delegate_model_dropdown").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Overview").performScrollTo().performClick()
        compose.onNodeWithTag("delegation_advanced").performScrollTo().performClick()
        compose.onNodeWithText("Search Queries: 9").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Pages To Read: 11").performScrollTo().assertIsDisplayed()
    }

    @Test fun savedServiceDenialsCanBeRestoredSeparatelyWithoutChangingOtherProfiles() {
        val id = ToolPluginId.MODEL_DELEGATION
        val writer = PlatformV2(uid = "writer", name = "Writer", enabled = true, model = "writer-model")
        var features by mutableStateOf(
            AppFeatureSettings(delegation = ModelDelegationSettings(enabled = true))
                .withToolPluginEnabled(id, false)
                .withProfileToolPluginEnabled(writer.uid, id, false)
                .withProfileToolPluginEnabled("other", id, false)
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelDelegationSettingsContent(
                        features.delegation,
                        listOf(writer),
                        false,
                        null,
                        {},
                        {},
                        specialistAccess = features.isToolPluginEnabled(id),
                        onAccessChange = { features = features.withToolPluginEnabled(id, it) }
                    )
                    UltraProfilePanel(writer, listOf(writer), features, features.profileBehavior.getValue(writer.uid)) { transform ->
                        features = features.copy(profileBehavior = features.profileBehavior + (writer.uid to transform(features.profileBehavior.getValue(writer.uid)).normalized()))
                    }
                }
            }
        }
        val global = compose.onNodeWithContentDescription("Allow specialist requests")
        val profile = compose.onNodeWithContentDescription("Allow specialist requests for this profile")
        profile.assertIsNotEnabled().assertIsOff()
        global.performScrollTo().assertIsOff().performClick()
        compose.runOnIdle { assertFalse(features.isToolPluginEnabledForProfile(writer.uid, id)) }
        profile.performScrollTo().assertIsOff().performClick()
        compose.runOnIdle {
            assertTrue(features.isToolPluginEnabledForProfile(writer.uid, id))
            assertFalse(features.isToolPluginEnabledForProfile("other", id))
        }
        global.performScrollTo().performClick()
        compose.runOnIdle { assertFalse(features.isToolPluginEnabledForProfile(writer.uid, id)) }
    }
}
