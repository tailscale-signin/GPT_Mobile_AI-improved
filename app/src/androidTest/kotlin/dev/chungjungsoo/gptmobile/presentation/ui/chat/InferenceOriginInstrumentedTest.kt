package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import org.junit.Rule
import org.junit.Test

class InferenceOriginInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun turningDebugOffRemovesPreparationDetailsAndSpacingWithoutRestartingTheRun() {
        val debug = mutableStateOf(true)
        val run = AgentRun("waiting", 20, 105, 106, "selected", "LLAMA", "qwen")
        compose.setContent {
            MaterialTheme {
                Column(Modifier.testTag("origin_container")) {
                    InferenceOrigin(run, emptyList(), emptyList(), running = true, debugMode = debug.value)
                    Box(Modifier.size(12.dp))
                }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag("inference_origin").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Application · Preparing").performClick()
        compose.onNodeWithText("Waiting for model execution evidence.").assertExists()
        compose.runOnIdle { debug.value = false }
        compose.onNodeWithTag("inference_origin").assertDoesNotExist()
        compose.onNodeWithText("Waiting for model execution evidence.").assertDoesNotExist()
        compose.onNodeWithTag("origin_container").assertHeightIsEqualTo(12.dp)
        compose.runOnIdle { debug.value = true }
        compose.onNodeWithText("Application · Preparing").assertExists()
        compose.onNodeWithText("Waiting for model execution evidence.").assertDoesNotExist()
    }
}
