package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test

class InlineAssistantDocumentInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longAnswerUsesConversationScroll() {
        val answer = (1..30).joinToString("\n\n") { "Section $it. A paragraph of answer text." }
        compose.setContent {
            MaterialTheme {
                Column(Modifier.testTag("conversation").verticalScroll(rememberScrollState())) {
                    BoundedInlineAssistantDocument("answer", answer, null, null)
                    Text("After the answer")
                }
            }
        }
        compose.onNodeWithTag("conversation").assert(hasScrollAction())
        compose.onNodeWithTag("inline_assistant_document").assert(!hasScrollAction())
        compose.onNodeWithText("After the answer").performScrollTo().assertExists()
    }
}
