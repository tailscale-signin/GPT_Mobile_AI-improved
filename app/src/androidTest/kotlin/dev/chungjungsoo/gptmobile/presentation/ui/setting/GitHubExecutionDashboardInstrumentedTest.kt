package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class GitHubExecutionDashboardInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun failedOperationCanExpandWithMotionDisabled() {
        compose.setContent {
            var expanded by remember { mutableStateOf(false) }
            MaterialTheme {
                ExecutionTimelineRow(
                    ExecutionOperation("run:call", "run", "Read check", ExecutionState.FAILED, 1, "receipt", true),
                    motion = false,
                    expanded = expanded,
                    onClick = { expanded = !expanded }
                )
            }
        }
        compose.onNodeWithText("Failed · Show receipt").performClick()
        compose.onNodeWithText("Failed · Hide receipt").assertExists()
    }
}
