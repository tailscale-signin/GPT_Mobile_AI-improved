package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import java.util.Collections
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w480dp-h1200dp")
@OptIn(ExperimentalTestApi::class)
class DiagnosticContinuationReaderTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test fun userCanReadEverySourcePageAndChangingConversationClearsTheOldResult() {
        val calls = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
        var chat by mutableStateOf<Int?>(7)
        val reference = buildJsonObject {
            put("kind", "protected_continuation_reference")
            put("parent_table", "workspace_records")
            put("parent_row_id", 14)
            put("parent_record_id_sha256", "a".repeat(64))
            put("parent_source_sha256", "b".repeat(64))
            put("fields", buildJsonObject { put("source_pointer", "/task_recovery_checkpoint") })
        }
        compose.setContent {
            MaterialTheme {
                DiagnosticContinuationReader(chat) { selected, observed, offset ->
                    assertEquals(reference, kotlinx.serialization.json.JsonObject(observed - "expected_value_sha256"))
                    calls += selected to offset
                    buildJsonObject {
                        put("content", "source page $offset")
                        put("next_offset", 4096)
                        put("value_sha256", "c".repeat(64))
                        put("complete", offset == 4096)
                    }
                }
            }
        }
        compose.onNodeWithTag("diagnostic_continuation_open").performClick()
        compose.onNodeWithTag("diagnostic_continuation_reference").performTextInput(reference.toString())
        compose.onNodeWithTag("diagnostic_continuation_read").performClick()
        // The read starts before its text is drawn, so wait for the text.
        compose.waitUntilExactlyOneExists(hasTestTag("diagnostic_continuation_content") and hasText("source page 0", substring = true), 5000)
        compose.onNodeWithTag("diagnostic_continuation_content").assertTextContains("source page 0")
        compose.onNodeWithTag("diagnostic_continuation_next").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("diagnostic_continuation_content") and hasText("source page 4096", substring = true), 5000)
        compose.onNodeWithTag("diagnostic_continuation_content").assertTextContains("source page 4096")
        assertEquals(listOf(7 to 0, 7 to 4096), calls.toList())
        compose.runOnIdle { chat = 8 }
        compose.onNodeWithTag("diagnostic_continuation_content").assertDoesNotExist()
    }
}
