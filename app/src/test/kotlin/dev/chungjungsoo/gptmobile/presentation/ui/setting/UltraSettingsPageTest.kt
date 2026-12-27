package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
class UltraSettingsPageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun teamAndLimitsAreInlineAndBackReturnsDirectlyToTheCaller() {
        var settings by mutableStateOf(AppFeatureSettings(ultraIntelligenceEnabled = false))
        var closes = 0
        compose.setContent {
            MaterialTheme {
                UltraIntelligenceScreen(settings, { settings = settings.copy(ultraIntelligenceEnabled = it) }, { closes++ }) {
                    ModelDelegationSettingsContent(
                        settings.delegation,
                        emptyList(),
                        false,
                        null,
                        { change -> settings = settings.copy(delegation = change(settings.delegation).normalized()) },
                        {},
                        settings = settings
                    )
                }
            }
        }
        compose.onNodeWithTag("ultra_settings_page").assertIsDisplayed()
        compose.onNodeWithTag("ultra_intelligence_enabled").assertIsOff().performClick()
        compose.onNodeWithTag("ultra_intelligence_enabled").assertIsOn()
        compose.onNodeWithText("Team and limits").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Specialist team").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Preparation time").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ultra_helpers").performScrollTo().performClick()
        compose.onNodeWithTag("delegate_model_dropdown").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ultra_intelligence_enabled").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Specialist team").performScrollTo().assertIsOn()
        compose.onNodeWithTag("ultra_back").performClick()
        compose.runOnIdle {
            assertEquals(1, closes)
            assertEquals(true, settings.delegation.enabled)
            assertEquals(false, settings.ultraIntelligenceEnabled)
        }
    }
}
