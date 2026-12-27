package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@OptIn(ExperimentalTestApi::class)
class AnswerChartRenderRouteTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    private enum class Route { COMBINED, RESEARCH, GITHUB }

    @Test fun restoredCombinedDocumentRendersTheChartFromItsSavedPage() = verifyChart(Route.COMBINED)

    @Test fun researchPassagesRetainTheChartAfterParagraphSplitting() = verifyChart(Route.RESEARCH)

    @Test fun gitHubReferencesDoNotTurnTheChartIntoCode() = verifyChart(Route.GITHUB)

    private fun verifyChart(route: Route) {
        val body = """
            Results for PR #12 [S1].

            ```json
            {"type":"bar","title":"Run comparison","labels":["PR #12","Baseline"],

            "values":[42,23]}
            ```
        """.trimIndent()
        val digest = researchHash(body)
        val manifest = if (route == Route.COMBINED) CombinedManifestReference("manifest", "run", "revision", body.length, 1, digest) else null
        val text = if (manifest == null) body else "Archived answer"
        val references = if (route == Route.GITHUB) GitHubAssistantReferenceContext("owner", "project", "https://github.com") else null
        val settings = AppFeatureSettings(researchFeature = ResearchFeatureSettings(articleCards = route == Route.RESEARCH))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalGitHubAssistantReferences provides references) {
                    Box(Modifier.verticalScroll(rememberScrollState())) {
                        AssistantChronologicalContent(
                            timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, text)),
                            toolEvents = emptyList(),
                            fallbackText = text,
                            fallbackThoughts = "",
                            contentIdentity = route.name,
                            isLoading = false,
                            animateResponse = false,
                            debugMode = false,
                            debugSettings = settings,
                            showReasoning = false,
                            expanded = false,
                            onExpandedChange = {},
                            splitForPassageIndicators = route == Route.RESEARCH,
                            passageIndicators = { if ("```json" in it) Text("Chart passage") },
                            combinedManifest = manifest,
                            loadCombinedBlocks = { _, _, _ -> listOf(CombinedDocumentBlock(0, 0, body, digest, emptyList())) }
                        )
                    }
                }
            }
        }
        // Wait for the split research paragraphs, as the temporary full answer can also show a chart.
        compose.waitUntil(10_000) {
            val ready = route != Route.RESEARCH || compose.onAllNodesWithText("Chart passage").fetchSemanticsNodes().isNotEmpty()
            ready && compose.onAllNodesWithTag("chart_view_overview").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Run comparison", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("chart_row_0").assertTextContains("PR #12")
        compose.onNodeWithText("\"values\"", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithTag("chart_view_spotlight").performClick().assertIsSelected()
        compose.onNodeWithTag("chart_view_overview").assertIsNotSelected()
        compose.onNodeWithTag("chart_view_head_to_head").performClick().assertIsSelected()
        compose.onNodeWithTag("chart_view_overview").performClick().assertIsSelected()
    }
}
