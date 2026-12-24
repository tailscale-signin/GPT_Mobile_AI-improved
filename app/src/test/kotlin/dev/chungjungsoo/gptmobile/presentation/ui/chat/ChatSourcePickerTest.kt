package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w480dp-h1000dp")
@OptIn(ExperimentalTestApi::class)
class ChatSourcePickerTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test fun theListTellsOpenedPagesFromSearchPreviews() {
        val sources = ChatSources(
            listOf("Exa"),
            listOf(
                ChatSource("https://example.org/a", "First report", "example.org", opened = true),
                ChatSource("https://example.net/b", "Second report", "example.net")
            )
        )
        compose.setContent { MaterialTheme { SourceListDialog(sources, Offset.Zero) {} } }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Second report", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("2 sources · 1 opened", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Page opened", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Search preview or link", useUnmergedTree = true).assertIsDisplayed()
    }
}
