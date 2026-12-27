package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightIsolation
import dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightIsolationHost
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalHighlightIsolation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class GitHubWorkspaceIsolationInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun isolationBelongsToTheDialogAndResetsWhenSwitchingTabsOrChats() {
        var chatId by mutableIntStateOf(7)
        var tab by mutableIntStateOf(3)
        lateinit var activity: HighlightIsolation
        lateinit var workspace: HighlightIsolation
        var clicks = 0
        val yellow = 0xFFFFEB3B.toInt()
        compose.setContent {
            HighlightIsolationHost {
                activity = checkNotNull(LocalHighlightIsolation.current)
                GitHubWorkspaceDialog(chatId, tab, onDismissRequest = { error("Isolation dismissed the workspace") }) {
                    workspace = checkNotNull(LocalHighlightIsolation.current)
                    Box(
                        Modifier.fillMaxSize().testTag("workspace").clickable {
                            clicks++
                            workspace.enter(yellow)
                        }
                    )
                }
            }
        }
        val panel = compose.onNodeWithTag("workspace").assert(hasAnyAncestor(isDialog()))
        panel.performTouchInput { click() }
        compose.runOnIdle {
            assertNotSame(activity, workspace)
            assertNull(activity.color)
            assertEquals(yellow, workspace.color)
            assertEquals(.75f, workspace.shade.value, .001f)
        }
        panel.performTouchInput { click() }
        compose.runOnIdle {
            assertNull(workspace.color)
            assertEquals(1, clicks)
            workspace.enter(yellow)
        }
        compose.runOnIdle { tab = 5 }
        compose.runOnIdle {
            assertNull(workspace.color)
            tab = 3
        }
        compose.runOnIdle { workspace.enter(yellow) }
        compose.runOnIdle { chatId++ }
        compose.runOnIdle {
            assertNull(workspace.color)
            assertEquals(0f, workspace.shade.value, .001f)
        }
    }
}
