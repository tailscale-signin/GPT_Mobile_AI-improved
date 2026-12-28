package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = android.app.Application::class)
class ResearchBatchChoiceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun batchCanAlwaysBeTurnedOffAfterAccessChanges() {
        val enabled = mutableStateOf(false)
        val block = mutableStateOf<String?>(null)
        val selected = mutableStateOf(2)
        compose.setContent {
            MaterialTheme {
                ResearchBatchChoice(enabled.value, selected.value, block.value) { enabled.value = it }
            }
        }
        val choice = compose.onNodeWithTag("research_batch_mode")
        choice.assertIsEnabled().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("2 prompts · Auto", substring = true).assertExists()
        compose.runOnIdle { selected.value = 1 }
        compose.onNodeWithText("1 prompt · Auto", substring = true).assertExists()
        compose.runOnIdle { block.value = "Access changed" }
        choice.assertIsEnabled().assertIsOn().performClick().assertIsOff().assertIsNotEnabled()
        compose.runOnIdle { block.value = null }
        choice.assertIsOff().assertIsEnabled()
    }
}
