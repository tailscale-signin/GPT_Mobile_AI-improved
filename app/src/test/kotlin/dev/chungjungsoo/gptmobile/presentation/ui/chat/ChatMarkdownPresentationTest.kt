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
import androidx.compose.ui.test.performClick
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

    @Test fun completeChatRetainsNewRowsAndStacksFactsWithoutPagination() {
        var count by mutableStateOf(1)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalCompleteMarkdownContent provides true) {
                    Box(Modifier.width(340.dp)) {
                        val rows = (1..count).joinToString("\n") { "| Finding $it | Published conclusion $it |" }
                        ChatMarkdown("| Fact | Detail |\n|---|---|\n$rows", contentIdentity = "reply", animateStreaming = false)
                    }
                }
            }
        }
        fun hasCell(text: String) = compose.onAllNodes(cell(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(5000) { hasCell("Published conclusion 1") }
        val label = compose.onNode(cell("Finding 1"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val value = compose.onNode(cell("Published conclusion 1"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(value.top >= label.bottom)
        assertEquals(label.left, value.left, 1f)
        compose.runOnIdle { count = 14 }
        compose.waitUntil(5000) { hasCell("Published conclusion 14") }
        compose.onNodeWithText("Show fewer rows").assertDoesNotExist()
        compose.onNodeWithText("remaining", substring = true).assertDoesNotExist()
    }

    @Test fun timelineCanReverseWithoutSeparatingDatesFromTheirSources() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalCompleteMarkdownContent provides true, LocalInlineCitationsEnabled provides false) {
                    Box(Modifier.width(328.dp)) {
                        ChatMarkdown(
                            "| Date | Event | Source |\n|---|---|---|\n| 2025 | Opened | [First](https://example.org/1) |\n| 2026 | Closed | [Last](https://example.org/2) |",
                            animateStreaming = false
                        )
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("Reverse timeline order").fetchSemanticsNodes().isNotEmpty() }
        fun top(text: String) = compose.onNode(cell(text), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue(top("2025") < top("2026"))
        compose.onNodeWithText("Reverse timeline order").performClick()
        compose.waitForIdle()
        assertTrue(top("2026") < top("Closed"))
        assertTrue(top("Closed") < top("Last"))
        assertTrue(top("Last") < top("2025"))
        compose.onNodeWithText("Restore timeline order").performClick()
        compose.waitForIdle()
        assertTrue(top("First") < top("2026"))
    }

    @Test fun numericalComparisonStaysTabularInResearchStyling() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalResearchAccent provides Color.Blue) {
                    Box(Modifier.width(340.dp)) {
                        ChatMarkdown("| Model | Latency |\n|---|---|\n| Small | 1.2 s |\n| Large | 12.45 s |", animateStreaming = false)
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodes(cell("1.2 s"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val label = compose.onNode(cell("Small"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val value = compose.onNode(cell("1.2 s"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(value.left > label.left)
        assertEquals(label.top, value.top, 1f)
        val second = compose.onNode(cell("12.45 s"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(value.right, second.right, 1f)
        assertTrue(second.top >= value.bottom)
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
