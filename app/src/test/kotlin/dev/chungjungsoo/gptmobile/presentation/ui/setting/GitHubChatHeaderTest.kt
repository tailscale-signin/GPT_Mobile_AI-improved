package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGitHubChatCornerInset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GitHubChatHeaderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun savedExpandedWorkspaceNeverReopensAChatHeader() {
        val workspace = GitHubHeaderState(initialExpanded = true)
        var inChat by mutableStateOf(true)
        var chatId by mutableStateOf(8)
        lateinit var active: GitHubHeaderState
        compose.setContent {
            val state = rememberGitHubHeaderState(workspace, inChat, "account", chatId, chatId)
            SideEffect { active = state }
        }
        compose.runOnIdle {
            assertFalse(active.expanded)
            active.toggle()
            chatId = 9
        }
        compose.runOnIdle {
            assertFalse(active.expanded)
            active.toggle()
            inChat = false
        }
        compose.runOnIdle {
            assertSame(workspace, active)
            assertTrue(active.expanded)
            inChat = true
        }
        compose.runOnIdle {
            assertFalse(active.expanded)
            assertTrue(workspace.expanded)
        }
    }

    @Test fun collapsedChatHasNoToolbarHeightAndKeepsAnAccessibleReopenButton() {
        lateinit var identity: Any
        var inset = 0.dp
        var height = 0.dp
        compose.setContent {
            MaterialTheme {
                val state = remember { GitHubHeaderState() }
                val floating = !state.expanded
                Scaffold(
                    modifier = Modifier.size(320.dp, 480.dp),
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    topBar = {
                        GitHubWorkspaceHeader(floating) {
                            Box(Modifier.size(96.dp).testTag("repository")) {
                                GitHubHeaderToggle(state, onClick = state::toggle)
                            }
                        }
                    }
                ) { padding ->
                    GitHubChatFrame(Modifier.fillMaxSize().padding(padding), state, floating) {
                        val current = remember { Any() }
                        val corner = LocalGitHubChatCornerInset.current
                        val top = padding.calculateTopPadding()
                        SideEffect {
                            identity = current
                            inset = corner
                            height = top
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("repository").assertDoesNotExist()
        compose.onNodeWithTag("github_chat_header_toggle").assertIsDisplayed().assertHeightIsEqualTo(48.dp).assertWidthIsEqualTo(48.dp)
        val original = compose.runOnIdle {
            assertEquals(0.dp, height)
            assertEquals(48.dp, inset)
            identity
        }
        compose.onNodeWithContentDescription("Expand GitHub workspace header").performClick()
        compose.onNodeWithTag("repository").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(96.dp, height)
            assertEquals(0.dp, inset)
            assertSame(original, identity)
        }
        compose.onNodeWithContentDescription("Collapse GitHub workspace header").performClick()
        compose.onNodeWithTag("repository").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0.dp, height)
            assertEquals(48.dp, inset)
            assertSame(original, identity)
        }
    }
}
