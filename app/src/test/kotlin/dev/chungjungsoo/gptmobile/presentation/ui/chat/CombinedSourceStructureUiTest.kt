package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@OptIn(ExperimentalTestApi::class)
class CombinedSourceStructureUiTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test fun toggleOutsideFieldRevealsAndHidesAttributionCitationsAndTabs() {
        val statement = "Silver mines funded public works and naval power in ancient Athens."
        val wording = CombinedWordingPresentation(listOf(CombinedModelResponse("one", "One", content = statement)), mapOf("one" to Color.Red))
        compose.setContent {
            var enabled by remember { mutableStateOf(false) }
            val progress = animateFloatAsState(if (enabled) 1f else 0f, tween(STRUCTURE_DURATION_MS), label = "Test")
            MaterialTheme {
                Column {
                    CompositionLocalProvider(LocalStructureProgress provides progress) {
                        ChatMarkdown(content = "$statement\n\n[1](https://en.wikipedia.org/wiki/Athens)", wording = wording)
                    }
                    ComposerBubble(
                        Modifier.testTag("field"),
                        MaterialTheme.shapes.medium,
                        Color.Gray,
                        Color.White,
                        BorderStroke(1.dp, Color.Gray),
                        { SourceStructureButton(enabled) { enabled = it } }
                    ) { Text("Message") }
                    SourceStructureDock(enabled) { Text("Combined tabs") }
                }
            }
        }
        fun coloured() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.any { text -> text.spanStyles.any { it.item.color == Color.Red } }
        val toggle = compose.onNodeWithTag("combined_source_structure")
        val bubble = compose.onNodeWithTag("combined_featured_sources")
        val tabs = compose.onNodeWithText("Combined tabs")
        compose.waitUntil(8000) { compose.onAllNodesWithText("Silver mines", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(toggle.fetchSemanticsNode().boundsInRoot.left >= compose.onNodeWithTag("field").fetchSemanticsNode().boundsInRoot.right)
        bubble.assertDoesNotExist()
        tabs.assertDoesNotExist()
        assertTrue(!coloured())
        compose.mainClock.autoAdvance = false
        toggle.performClick()
        compose.mainClock.advanceTimeBy(750L)
        tabs.assertIsDisplayed()
        bubble.assertIsDisplayed()
        assertTrue(coloured())
        toggle.performClick()
        compose.mainClock.advanceTimeBy(750L)
        tabs.assertDoesNotExist()
        bubble.assertDoesNotExist()
        assertTrue(!coloured())
    }
}
