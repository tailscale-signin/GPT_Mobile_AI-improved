package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.research.ResearchStorageProblem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ResearchStorageRecoveryCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unassignedFutureRecordShowsPreservedFormatWithoutAnInventedConversationOrResume() {
        val problem = ResearchStorageProblem("record", "execution", "RESEARCH_SCHEMA_UPGRADE_REQUIRED", observedSchemaVersion = 2, supportedSchemaVersion = 1)
        compose.setContent { MaterialTheme { ResearchStorageRecoveryCard(listOf(problem)) } }

        compose.onNodeWithText("Saved research needs a newer app").assertIsDisplayed()
        compose.onNodeWithText("Retained recovery records: 1").assertIsDisplayed()
        compose.onNodeWithText("The conversation for these records could not be identified.").assertIsDisplayed()
        compose.onNodeWithText("Open this conversation", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Show details").performClick()
        compose.onNodeWithText("Saved format 2; this app supports 1.").assertIsDisplayed()
        compose.onNodeWithText("Retry", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Resume", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Reset", substring = true).assertDoesNotExist()
    }

    @Test fun assignedFutureRecordKeepsItsConversationSpecificRecoveryInstructions() {
        val problem = ResearchStorageProblem("record", "execution", "RESEARCH_SCHEMA_UPGRADE_REQUIRED", chatId = 1, observedSchemaVersion = 2, supportedSchemaVersion = 1)
        compose.setContent { MaterialTheme { ResearchStorageRecoveryCard(listOf(problem)) } }

        compose.onNodeWithText("Open this conversation", substring = true).assertIsDisplayed()
        compose.onNodeWithText("The conversation for these records could not be identified.").assertDoesNotExist()
    }
}
