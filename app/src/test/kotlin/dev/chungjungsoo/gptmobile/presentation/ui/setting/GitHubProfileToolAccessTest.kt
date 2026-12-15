package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GitHubProfileToolAccessTest {
    @get:Rule val compose = createComposeRule()

    private val saved = GitHubChatProfileOverride(
        githubTools = false,
        webSearch = false,
        maximumContext = false,
        engineeringGatewayProfileUid = "saved-gateway",
        graphSharingConsent = "existing-sharing-choice",
        automaticToolUpdates = false
    )

    @Test fun restoringAccessRequiresAnExplicitActionAndPreservesEveryOtherProfileChoice() {
        var value by mutableStateOf(saved)
        val changes = mutableListOf<GitHubChatProfileOverride>()
        compose.setContent {
            MaterialTheme {
                Column {
                    GitHubProfileToolAccess(value, enabled = true) {
                        changes.add(it)
                        value = it
                    }
                }
            }
        }
        compose.onNodeWithText("GitHub access is off for this AI profile.").assertIsDisplayed()
        compose.onNodeWithTag("github_restore_profile_access").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle {
            assertTrue(changes.isEmpty())
            assertEquals(saved, value)
        }

        compose.onNodeWithTag("github_restore_profile_access").performClick()

        compose.runOnIdle {
            assertEquals(listOf(saved.copy(githubTools = true)), changes)
            assertEquals(saved.copy(githubTools = true), value)
        }
        compose.onNodeWithText("GitHub tools are available for this conversation’s task.").assertIsDisplayed()
        compose.onNodeWithText("GitHub access is off for this AI profile.").assertDoesNotExist()
        compose.onNodeWithTag("github_restore_profile_access").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test fun aDisabledRecoveryActionCannotChangeTheSavedProfile() {
        val changes = mutableListOf<GitHubChatProfileOverride>()
        compose.setContent { MaterialTheme { Column { GitHubProfileToolAccess(saved, enabled = false, changes::add) } } }
        compose.onNodeWithText("GitHub access is off for this AI profile.").assertIsDisplayed()
        compose.onNodeWithTag("github_restore_profile_access").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertTrue(changes.isEmpty()) }
    }

    @Test fun normalAutomaticAccessHasNoExtraControlOrCallbackWhenEditabilityChanges() {
        val value = saved.copy(githubTools = true)
        var enabled by mutableStateOf(true)
        val changes = mutableListOf<GitHubChatProfileOverride>()
        compose.setContent { MaterialTheme { Column { GitHubProfileToolAccess(value, enabled, changes::add) } } }
        compose.onNodeWithText("GitHub tools are available for this conversation’s task.").assertIsDisplayed()
        compose.onNodeWithTag("github_restore_profile_access").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)

        compose.runOnIdle { enabled = false }

        compose.onNodeWithText("GitHub tools are available for this conversation’s task.").assertIsDisplayed()
        compose.onNodeWithText("GitHub access is off for this AI profile.").assertDoesNotExist()
        compose.onNodeWithTag("github_restore_profile_access").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
        compose.runOnIdle { assertTrue(changes.isEmpty()) }
    }
}
