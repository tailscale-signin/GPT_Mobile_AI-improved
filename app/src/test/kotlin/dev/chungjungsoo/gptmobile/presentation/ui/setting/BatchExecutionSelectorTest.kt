package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = Application::class, qualifiers = "w360dp-h768dp-xhdpi")
class BatchExecutionSelectorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun routeChoiceIsExclusiveAndNeitherRouteEnablesChatPrivacy() {
        val execution = mutableStateOf(BatchExecution.PRIVATE)
        val enabled = mutableStateOf(true)
        val choices = mutableListOf<BatchExecution>()
        compose.setContent {
            MaterialTheme {
                BatchPanel {
                    BatchExecutionSelector(execution.value, enabled.value) {
                        choices += it
                        execution.value = it
                    }
                }
            }
        }
        val standard = compose.onNodeWithTag("batch_private")
        val discounted = compose.onNodeWithTag("batch_discounted")
        val privacy = compose.onNodeWithTag("batch_privacy_mode")
        standard.assertIsDisplayed().assertIsSelected()
        privacy.assertIsDisplayed().assertIsOff().assertIsNotEnabled()
        discounted.assertIsNotSelected().performClick().assertIsSelected()
        standard.assertIsNotSelected()
        privacy.assertIsOff().assertIsNotEnabled().performTouchInput { click() }
        discounted.assertIsSelected()
        compose.runOnIdle { enabled.value = false }
        standard.assertIsNotEnabled().performTouchInput { click() }
        discounted.assertIsNotEnabled().assertIsSelected()
        compose.runOnIdle { enabled.value = true }
        standard.assertIsEnabled().performClick().assertIsSelected()
        discounted.assertIsNotSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(BatchExecution.DISCOUNTED, BatchExecution.PRIVATE), choices) }
    }
}
