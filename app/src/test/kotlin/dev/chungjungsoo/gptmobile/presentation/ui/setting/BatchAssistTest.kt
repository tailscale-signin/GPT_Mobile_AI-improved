package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
class BatchAssistTest {
    @get:Rule val compose = createComposeRule()

    @Test fun modelSearchDoesNotChangeTheReviewedOfferUntilExplicitSelection() {
        val original = BatchModeModel("host/first:batch", "First model", "2", "5")
        val other = BatchModeModel("host/second:batch", "Second model", "3", "4")
        var selected = original
        compose.setContent {
            MaterialTheme {
                BatchModelPicker(listOf(other, original), original.id, {}) { selected = it }
            }
        }
        compose.onNodeWithText("Selected").assertIsDisplayed()
        compose.onNodeWithTag("batch_model_search").performTextReplacement("HOST/SECOND")
        compose.onNodeWithText("First model").assertDoesNotExist()
        compose.runOnIdle { assertEquals(original, selected) }
        compose.onNodeWithText("Second model").performClick()
        compose.runOnIdle { assertEquals(other, selected) }
    }

    @Test fun allSevenStopsSelectWithoutChangingDraftOrModelAndUltraCanBeRevoked() {
        var level by mutableStateOf(2)
        var enabled by mutableStateOf(true)
        var edits = 0
        compose.setContent {
            MaterialTheme {
                BatchAssist("One\nTwo", level, { level = it }, emptyList(), null, { edits++ }, { edits++ }, enabled)
            }
        }
        listOf("template", "ai", "library", "intelligence").forEach {
            compose.onNodeWithTag("batch_$it").assertIsDisplayed()
        }
        IntelligenceEffort.orderedLevels.forEach { effort ->
            compose.onNodeWithTag("batch_level_" + effort.name.lowercase()).performClick()
            compose.runOnIdle { assertEquals(effort.ordinal, level) }
        }
        compose.runOnIdle { enabled = false }
        compose.onNodeWithTag("batch_level_ultra").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(IntelligenceEffort.PRO.ordinal, level)
            assertEquals(0, edits)
        }
    }
}
