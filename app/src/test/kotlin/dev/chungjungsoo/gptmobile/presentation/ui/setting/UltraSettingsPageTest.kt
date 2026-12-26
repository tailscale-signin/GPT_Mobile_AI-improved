package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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

    @Test fun togglingAndReturningFromTeamKeepsThePageAndSelection() {
        var settings by mutableStateOf(AppFeatureSettings(ultraIntelligenceEnabled = false))
        var closes = 0
        compose.setContent {
            MaterialTheme {
                UltraIntelligenceScreen(settings, { settings = settings.copy(ultraIntelligenceEnabled = it) }, { closes++ }) {
                    Text("Team controls")
                }
            }
        }
        compose.onNodeWithTag("ultra_settings_page").assertIsDisplayed()
        compose.onNodeWithTag("ultra_intelligence_enabled").assertIsOff().performClick()
        compose.onNodeWithTag("ultra_intelligence_enabled").assertIsOn()
        compose.onNodeWithText("Team and limits").performScrollTo().performClick()
        compose.onNodeWithText("Team controls").assertIsDisplayed()
        compose.onNodeWithTag("ultra_back").performClick()
        compose.onNodeWithTag("ultra_intelligence_enabled").performScrollTo().assertIsOn()
        compose.runOnIdle { assertEquals(0, closes) }
        compose.onNodeWithTag("ultra_back").performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }
}
