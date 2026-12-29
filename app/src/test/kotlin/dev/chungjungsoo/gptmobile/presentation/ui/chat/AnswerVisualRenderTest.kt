package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AnswerVisualRenderTest {
    @get:Rule val compose = createComposeRule()
    private val metrics = AnswerDataset(1, "metrics", "Results", listOf("Metric", "Value"), listOf(listOf("Failed", "0"), listOf("Latency", "")), units = listOf("%", "ms"), notes = listOf("Observed", "No measurement"))

    @Test fun chatRendersChartInsteadOfExposingProviderJson() {
        val chart = """{"type":"bar","title":"Render comparison","labels":["Studio","Forest","City"],"values":[24,48,36]}"""
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatMarkdown("By scene\n\n```json\n$chart\n```", animateStreaming = false)
                }
            }
        }
        compose.waitUntil(timeoutMillis = 10000) {
            compose.onAllNodesWithText("Render comparison", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Show source").assertExists()
        compose.onNodeWithText("Forest", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("48", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Lollipop").assertExists()
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithText("Less").performClick()
        compose.onNodeWithText(chart, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun roomyMetricsUseTwoCardsAndExposeZeroUnknownUnitsAndNotes() {
        compose.setContent { MaterialTheme { Column(Modifier.width(340.dp)) { AnswerMetricCards(metrics, listOf(0, 1)) } } }
        compose.onNodeWithText("0%", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Not available", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("No measurement", useUnmergedTree = true).assertExists()
        val first = compose.onNodeWithText("Failed", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("Latency", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, second.top, 1f)
        assertTrue(second.left > first.left)
    }

    @Test fun largeFontsStackCardsSoLabelsAndNumbersRemainReadable() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Column(Modifier.width(240.dp)) { AnswerMetricCards(metrics, listOf(0, 1)) }
                }
            }
        }
        val first = compose.onNodeWithText("Failed", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("Latency", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(first.left, second.left, 1f)
        assertTrue(second.top > first.bottom)
        compose.onNodeWithText("No measurement", useUnmergedTree = true).assertExists()
    }

    @Test fun signedBarsAndEmptyDistributionsKeepTextualValues() {
        val bars = metrics.copy(type = "bars", rows = listOf(listOf("Loss", "-2"), listOf("Unknown", "")), units = emptyList(), notes = emptyList())
        val distribution = metrics.copy(type = "distribution", rows = listOf(listOf("A", "0"), listOf("B", "0")), units = emptyList(), notes = emptyList())
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(280.dp)) {
                    AnswerBars(bars, listOf(0, 1))
                    AnswerDistribution(distribution, listOf(0, 1))
                }
            }
        }
        compose.onNodeWithText("Loss · -2").assertExists()
        compose.onNodeWithText("Unknown · Not available").assertExists()
        compose.onNodeWithText("All listed values are zero.").assertExists()
    }
}
