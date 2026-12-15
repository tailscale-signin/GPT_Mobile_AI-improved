package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PluginRecommendationsDialogTest {
    @get:Rule val compose = createComposeRule()
    private val config = PluginExecutionSettings(timeoutSeconds = 85, maxOutputCharacters = 7000, githubCacheSeconds = 62, githubCopilotEnabled = false, amazonMarketplace = "amazon.fr")
    private val features = AppFeatureSettings(githubConditionalReads = false, githubBlobCache = false, pluginExecution = mapOf(ToolPluginId.GITHUB to config))

    @Test fun recommendationsRemainLocalUntilSaveAndUndoRetainsOriginalChoices() {
        val saved = mutableListOf<PluginExecutionSettings>()
        val flags = mutableMapOf<AppFeature, Boolean>()
        compose.setContent { MaterialTheme { PluginConfigurationDialog(ToolPluginId.GITHUB, "GitHub (BETA)", features, { key, value -> flags[key] = value }, saved::add, {}, {}) } }
        compose.onNodeWithText("Recommended defaults").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(emptyList<PluginExecutionSettings>(), saved)
            assertEquals(emptyMap<AppFeature, Boolean>(), flags)
        }
        compose.onNodeWithText("Undo recommended defaults").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(listOf(config), saved)
            assertEquals(false, flags[AppFeature.GITHUB_CONDITIONAL_READS])
            assertEquals(false, flags[AppFeature.GITHUB_BLOB_CACHE])
        }
    }

    @Test fun executionRecommendationsOnlyResetTheChosenGroupAndRetainConnectionRepair() {
        val saved = mutableListOf<PluginExecutionSettings>()
        compose.setContent { MaterialTheme { PluginConfigurationDialog(ToolPluginId.GITHUB, "GitHub (BETA)", features, { _, _ -> }, saved::add, {}, {}) } }
        compose.onNodeWithText("Account, token & permissions").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Allow Copilot tools").assertDoesNotExist()
        compose.onNodeWithText("Apply to · Behavior").performScrollTo().performClick()
        compose.onNodeWithText("Execution limits").performClick()
        compose.onNodeWithText("Recommended defaults").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(listOf(config.copy(timeoutSeconds = 45, maxOutputCharacters = 32000, githubCacheSeconds = 15)), saved)
            assertFalse(saved.single().githubCopilotEnabled)
        }
    }
}
