package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class GitHubExecutionDashboardInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun failedOperationCanExpandWithMotionDisabled() {
        compose.setContent {
            MaterialTheme {
                ExecutionTimelineEntry(
                    ExecutionOperation("run:call", "run", "Read check", ExecutionState.FAILED, 1, "receipt", true),
                    motion = false
                )
            }
        }
        compose.onNodeWithText("Run run · receipt receipt").assertDoesNotExist()
        compose.onNodeWithText("Failed · Show receipt").performClick()
        compose.onNodeWithText("Run run · receipt receipt").assertExists()
        compose.onNodeWithText("Failed · Hide receipt").performClick()
        compose.onNodeWithText("Run run · receipt receipt").assertDoesNotExist()
    }
}
