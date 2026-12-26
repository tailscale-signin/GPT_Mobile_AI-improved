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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-mdpi")
class PluginSettingsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun webSearchSwitchPageReaderAndSourcesReachTheIntendedControls() {
        val model = mockk<ToolConnectionsViewModel>(relaxUnitFun = true)
        var section by mutableStateOf(WebSection.OVERVIEW)
        var selected = ""
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    WebSearchPage(AppFeatureSettings(), model, null, section, { section = it }, { selected = it }, { selected = "shop" }, { selected = "catalog" })
                }
            }
        }
        compose.onNodeWithText("Use Web Search").performClick()
        verify(exactly = 1) { model.setPluginEnabled(ToolPluginId.WEB_ACCESS, false) }
        compose.onNodeWithText("Page reading and links").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ToolPluginId.READ_URL, selected) }
        compose.onNodeWithText("Sources").performScrollTo().performClick()
        compose.onNodeWithText("Amazon").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("shop", selected) }
        compose.onNodeWithText("Browse more sources").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("catalog", selected) }
    }

    @Test fun amazonRequiresAnExplicitChoiceBeforeAutomaticProviderAccess() {
        val model = mockk<ToolConnectionsViewModel>(relaxUnitFun = true)
        var settings by mutableStateOf(AppFeatureSettings())
        every { model.setAmazonEnabled(any()) } answers { settings = settings.withAmazonEnabled(firstArg()) }
        every { model.setAmazonMethod(any()) } answers { settings = settings.withAmazonMethod(firstArg()) }
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AmazonPluginPage(settings, ToolConnectionsViewModel.ToolConnectionsUiState(), model, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText("Use Amazon").performClick()
        compose.onNodeWithText("Free public search", substring = true).assertIsDisplayed()
        verify(exactly = 0) { model.setAmazonMethod(any()) }
        compose.onNodeWithText("Automatic").performClick()
        compose.runOnIdle { assertEquals(true, settings.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH)) }
        compose.onNodeWithText("Free only").performClick()
        compose.runOnIdle { assertEquals(false, settings.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH)) }
    }

    @Test fun advancedSearchOpensTheWorkingUltraSwitchUsingItsOldName() {
        val model = mockk<SettingViewModelV2>(relaxUnitFun = true)
        every { model.featureSettings } returns MutableStateFlow(AppFeatureSettings(ultraIntelligenceEnabled = false))
        compose.setContent { MaterialTheme { AdvancedSettingsScreen(model, {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("Ultra 1.0")
        compose.onNodeWithTag("result_ultra").performClick()
        compose.onNodeWithTag("ultra_intelligence_enabled").assertIsDisplayed().assertIsOff().performClick()
        verify(exactly = 1) { model.setUltraIntelligenceEnabled(true) }
    }
}
