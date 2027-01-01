package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@OptIn(ExperimentalTestApi::class)
class ChatMarkdownPresentationTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    // GFM preserves spaces just inside the pipes. Match one rendered cell, never the raw table.
    private fun cell(text: String) = SemanticsMatcher("Table cell containing exactly '$text'") { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.trim() == text
    }

    @Test fun ordinaryPhoneFactRowsStackAndRetainTheirExactSourceLink() {
        val detail = "The [published report](https://example.org/report) gives a supported finding and keeps the exact source available for the reader to inspect."
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInlineCitationsEnabled provides false) {
                    Box(Modifier.width(340.dp)) {
                        ChatMarkdown("| Fact | Detail |\n|---|---|\n| Official finding | $detail |", animateStreaming = false)
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("The published report", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val label = compose.onNode(cell("Official finding"), useUnmergedTree = true).fetchSemanticsNode()
        val value = compose.onNodeWithText("The published report", substring = true, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(value.boundsInRoot.top >= label.boundsInRoot.bottom)
        assertEquals(label.boundsInRoot.left, value.boundsInRoot.left, 1f)
        val links = value.config[SemanticsProperties.Text].flatMap { it.getLinkAnnotations(0, it.length) }
        assertTrue(links.any { (it.item as? LinkAnnotation.Url)?.url == "https://example.org/report" })
    }

    @Test fun numericalComparisonStaysTabularInResearchStyling() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalResearchAccent provides Color.Blue) {
                    Box(Modifier.width(340.dp)) {
                        ChatMarkdown("| Model | Latency |\n|---|---|\n| Small | 1.2 s |", animateStreaming = false)
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodes(cell("1.2 s"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val label = compose.onNode(cell("Small"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val value = compose.onNode(cell("1.2 s"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(value.left > label.left)
        assertEquals(label.top, value.top, 1f)
    }

    @Test fun headingOnlyLiveSegmentLeavesNoEmptySectionAndFinalizationRestoresItsText() {
        var content by mutableStateOf("## Background\n\nSupported detail.")
        var streaming by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                ChatMarkdown(content, contentIdentity = "same-live-part", streaming = streaming, animateStreaming = false)
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Supported detail.").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { content = "## Background\n\n" }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Supported detail.").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Background").assertDoesNotExist()
        compose.runOnIdle { streaming = false }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Background").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Background").assertExists()
    }
}
