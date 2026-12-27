package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGitHubChatCornerInset
import dev.chungjungsoo.gptmobile.presentation.ui.chat.gitHubPromptPosition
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

    @Test fun resolvingTheSameSavedRoomKeepsAnExplicitTapButASwitchStartsCollapsed() {
        val workspace = GitHubHeaderState(initialExpanded = true)
        var resolved by mutableStateOf<Int?>(null)
        lateinit var active: GitHubHeaderState
        compose.setContent {
            val state = rememberGitHubHeaderState(workspace, true, "account", 7, resolved)
            SideEffect { active = state }
        }
        compose.runOnIdle {
            active.toggle()
            resolved = 7
        }
        compose.runOnIdle {
            assertTrue(active.expanded)
            resolved = 8
        }
        compose.runOnIdle { assertFalse(active.expanded) }
    }

    @Test fun startupHandsOffToACollapsedGitHubChatAndResetsOnBranchOrRoomChange() {
        var startup by mutableStateOf(true)
        var workspace by mutableStateOf<String?>("owner/repo/main")
        var room by mutableStateOf(7)
        lateinit var identity: Any
        var inset = 0.dp
        var height = 0.dp
        compose.setContent {
            val state = rememberStandaloneGitHubHeader(true, startup, workspace, room)
            GitHubAwareChatScaffold(
                standalone = state,
                modifier = Modifier.fillMaxSize(),
                snackbarHost = {},
                topBar = {
                    Box(Modifier.fillMaxWidth().height(80.dp).testTag("toolbar")) {
                        if (state != null) GitHubHeaderToggle(state, onClick = state::toggle)
                    }
                }
            ) { padding ->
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
        compose.onNodeWithTag("toolbar").assertIsDisplayed()
        compose.onNodeWithTag("github_chat_header_toggle").assertDoesNotExist()
        val original = compose.runOnIdle {
            startup = false
            identity
        }
        compose.onNodeWithTag("toolbar").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0.dp, height)
            assertEquals(48.dp, inset)
        }
        compose.onNodeWithContentDescription("Expand GitHub workspace header").performClick()
        compose.onNodeWithTag("toolbar").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(original, identity)
            assertEquals(80.dp, height)
            assertEquals(0.dp, inset)
            workspace = "owner/repo/feature"
        }
        compose.onNodeWithTag("toolbar").assertDoesNotExist()
        compose.onNodeWithContentDescription("Expand GitHub workspace header").performClick()
        compose.runOnIdle { room = 8 }
        compose.onNodeWithTag("toolbar").assertDoesNotExist()
        compose.runOnIdle { workspace = null }
        compose.onNodeWithTag("toolbar").assertIsDisplayed()
        compose.onNodeWithTag("github_chat_header_toggle").assertDoesNotExist()
    }

    @Test fun embeddedTranscriptKeepsTheWorkspaceToggleAndItsCornerClearance() {
        var inset = 0.dp
        compose.setContent {
            val outer = remember { GitHubHeaderState() }
            GitHubChatFrame(Modifier.fillMaxSize(), outer, !outer.expanded) {
                val state = rememberStandaloneGitHubHeader(false, false, "repo", 12)
                GitHubAwareChatScaffold(state, Modifier.fillMaxSize(), {}, {}) {
                    val corner = LocalGitHubChatCornerInset.current
                    SideEffect { inset = corner }
                }
            }
        }
        compose.onNodeWithTag("github_chat_header_toggle").assertIsDisplayed()
        compose.runOnIdle { assertEquals(48.dp, inset) }
        compose.onNodeWithTag("github_chat_header_toggle").performClick()
        compose.onNodeWithTag("github_chat_header_toggle").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0.dp, inset) }
    }

    @Test fun expandedOverlayOnlyConsumesTheTopInset() {
        val system = PaddingValues(start = 18.dp, top = 24.dp, end = 32.dp, bottom = 12.dp)
        lateinit var expanded: PaddingValues
        lateinit var collapsed: PaddingValues
        compose.setContent {
            expanded = gitHubWorkspaceInsets(system, true)
            collapsed = gitHubWorkspaceInsets(system, false)
        }
        compose.runOnIdle {
            assertSame(system, collapsed)
            assertEquals(24.dp, collapsed.calculateTopPadding())
            assertEquals(0.dp, expanded.calculateTopPadding())
            assertEquals(18.dp, expanded.calculateLeftPadding(LayoutDirection.Ltr))
            assertEquals(32.dp, expanded.calculateRightPadding(LayoutDirection.Ltr))
            assertEquals(12.dp, expanded.calculateBottomPadding())
        }
    }

    @Test fun onlyThePromptInTheCornerMovesAndTheWholeToggleReceivesTaps() {
        val state = GitHubHeaderState()
        var density = 1f
        compose.setContent {
            val list = rememberLazyListState()
            density = LocalDensity.current.density
            GitHubChatFrame(Modifier.size(280.dp, 240.dp), state, !state.expanded) {
                LazyColumn(Modifier.fillMaxSize().testTag("transcript"), state = list) {
                    items(6, key = { it }) { index ->
                        Box(Modifier.fillMaxWidth().height(120.dp).padding(horizontal = 8.dp)) {
                            Box(Modifier.align(Alignment.TopEnd).then(gitHubPromptPosition(list, index, LocalGitHubChatCornerInset.current))) {
                                Box(Modifier.size(160.dp, 48.dp).testTag("prompt$index"))
                            }
                        }
                    }
                }
            }
        }
        val edge = compose.onNodeWithTag("transcript").fetchSemanticsNode().boundsInRoot.right
        fun rightGap(index: Int) = (edge - compose.onNodeWithTag("prompt$index").fetchSemanticsNode().boundsInRoot.right) / density
        assertEquals(48f, rightGap(0), 1f)
        assertEquals(8f, rightGap(1), 1f)
        compose.onNodeWithTag("transcript").performScrollToIndex(1)
        assertEquals(48f, rightGap(1), 1f)
        compose.onNodeWithTag("prompt1").assertWidthIsEqualTo(160.dp)
        compose.onNodeWithTag("github_chat_header_toggle").performTouchInput { click(topLeft + androidx.compose.ui.geometry.Offset(2f, 2f)) }
        compose.runOnIdle { assertTrue(state.expanded) }
        assertEquals(8f, rightGap(1), 1f)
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
