package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualSpecV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChartViewsTest {
    @get:Rule val compose = createComposeRule()
    private val data = AnswerDataset(
        2,
        "lollipop",
        "Timings",
        listOf("Stage", "Latency"),
        listOf(listOf("First", "536"), listOf("Second", "466"), listOf("Third", "26")),
        valueUnit = "ms"
    )

    private fun tab(name: String) {
        compose.onNodeWithTag("chart_view_$name").performScrollTo().performClick().assertIsSelected()
    }

    @Test fun selectingSortingSwappingAndRestoringKeepOriginalRowIdentity() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { AnswerDatasetCard(data) }
            }
        }
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithText("Original order").performClick()
        compose.onNodeWithText("Lowest first").performClick()
        compose.onNodeWithTag("chart_row_2").performClick().assertIsSelected()
        tab("spotlight")
        compose.onNodeWithText("26 ms").assertExists()
        tab("head_to_head")
        compose.onNodeWithTag("chart_pair_1").performScrollTo().performClick()
        compose.onNodeWithTag("chart_choice_2").assertIsNotEnabled()
        compose.onNodeWithTag("chart_choice_0").performClick()
        compose.onNodeWithContentDescription("Swap observations").performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("chart_view_head_to_head").assertIsSelected()
        compose.onNodeWithText("510", useUnmergedTree = true).assertExists()
        tab("overview")
        compose.onNodeWithTag("chart_row_0").assertIsSelected()
        compose.onNodeWithText("Lowest first").assertExists()
    }

    @Test fun pairDraftRequiresExplicitConfirmationAndExcludesTheThirdRow() {
        var draft: String? = null
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalChartQuestion provides { draft = it }) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { AnswerDatasetCard(data) }
                }
            }
        }
        tab("head_to_head")
        compose.onNodeWithText("Ask AI about both").performScrollTo().performClick()
        compose.runOnIdle { assertNull(draft) }
        compose.onNodeWithText("Add to draft").performClick()
        compose.runOnIdle {
            val body = requireNotNull(draft)
            assertTrue("First" in body && "536 ms" in body && "Second" in body && "466 ms" in body && "Third" !in body)
        }
    }

    @Test fun pairFollowUpAppendsBothValuesToALongUnsentDraftWithoutTruncatingIt() {
        val previous = "x".repeat(7997)
        val draft = TextFieldState(previous)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalChartQuestion provides draft::appendChartQuestion) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { AnswerDatasetCard(data) }
                }
            }
        }
        tab("head_to_head")
        compose.onNodeWithText("Ask AI about both").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(previous, draft.text.toString()) }
        compose.onNodeWithText("Add to draft").performClick()
        compose.runOnIdle {
            val result = draft.text.toString()
            assertTrue(result.startsWith("$previous\n\nHow do these two observations compare?"))
            assertTrue(result.endsWith("Stage: First\nLatency: 536 ms\n\nStage: Second\nLatency: 466 ms"))
            assertEquals(result.length, draft.selection.end)
        }
    }

    @Test fun spotlightTouchAndTableRoundTripKeepSelectionAndSeriesVisibility() {
        val chart = data.copy(
            columns = listOf("Stage", "Latency", "Runtime"),
            rows = data.rows.mapIndexed { index, row -> row + (index * 10).toString() }
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { AnswerDatasetCard(chart) }
            }
        }
        compose.onNodeWithText("Runtime").performScrollTo().performClick().assertIsSelected()
        tab("spotlight")
        compose.onNodeWithTag("answer_chart_plot").performScrollTo().performTouchInput { click(center.copy(x = width * .85f)) }
        compose.onNodeWithText("Latency: 26 ms").assertExists()
        compose.onNodeWithText("Runtime: 20 ms").assertExists()
        compose.onNodeWithText("Runtime: 10 ms above Second").assertExists()
        compose.onNodeWithText("Runtime").performScrollTo().performClick().assertIsNotSelected()
        compose.onNodeWithText("Runtime: 20 ms").assertDoesNotExist()
        compose.onNodeWithText("Runtime: 10 ms above Second").assertDoesNotExist()
        compose.onNodeWithText("Latency: 440 ms below Second").assertExists()
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithContentDescription("View table").performClick()
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithContentDescription("View chart").performClick()
        compose.onNodeWithTag("chart_view_spotlight").assertIsSelected()
        compose.onNodeWithText("Runtime").assertIsNotSelected()
        compose.onNodeWithText("Latency: 26 ms").assertExists()
    }

    @Test fun editingATableTitleKeepsItsChartAndComparisonOpen() {
        val table = AnswerDataset(
            1,
            "table",
            "Temperatures",
            listOf("City", "Temp"),
            listOf(listOf("Paris", "22"), listOf("Rome", "26"))
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(340.dp).verticalScroll(rememberScrollState())) { AnswerDatasetCard(table) }
            }
        }
        compose.onNodeWithContentDescription("View chart").performScrollTo().performClick()
        tab("head_to_head")
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Edit labels").performScrollTo().performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Afternoon temperatures")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Afternoon temperatures", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("chart_view_head_to_head").assertIsSelected()
    }

    @Test fun replacingAChartWithMatchingRowsResetsTheTabAndSelection() {
        val answer = mutableStateOf(data)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { AnswerDatasetCard(answer.value) }
            }
        }
        compose.onNodeWithTag("chart_row_2").performScrollTo().performClick()
        tab("head_to_head")
        compose.runOnIdle {
            answer.value = data.copy(title = "Weights", columns = listOf("Stage", "Load"), valueUnit = "kg")
        }
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithTag("chart_row_0").assertIsSelected()
        compose.onNodeWithText("536 kg", useUnmergedTree = true).assertExists()
    }

    @Test fun legendFiltersControlTheScaleAndKeepTheChosenMeasureAcrossViewsAndReopening() {
        val chart = data.copy(
            type = "line",
            datasetId = "legend-scale",
            columns = listOf("Stage", "Latency", "Runtime", "Outlier"),
            rows = listOf(listOf("A", "100", "10", "-9000"), listOf("B", "90", "20", "9000"))
        )
        val instance = mutableIntStateOf(0)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CompositionLocalProvider(LocalPrivateChat provides false) {
                        key(instance.intValue) { AnswerDatasetCard(chart) }
                    }
                }
            }
        }
        compose.onNodeWithText("Runtime").performScrollTo().performClick()
        tab("spotlight")
        compose.onNodeWithText("Outlier").performScrollTo().performClick().assertIsNotSelected()
        compose.onNodeWithText("Scale: 0 to 100 ms").assertExists()
        tab("head_to_head")
        compose.onNodeWithText("Runtime").assertIsSelected()
        compose.onNodeWithContentDescription("Absolute difference 10 ms").assertExists()
        tab("spotlight")
        compose.onNodeWithText("Latency").performScrollTo().performClick().assertIsNotSelected()
        compose.onNodeWithText("Scale: 0 to 20 ms").assertExists()
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Log scale").performScrollTo().performClick()
        compose.onNodeWithText("Log scale: 10 to 20 ms").assertExists()

        compose.runOnIdle { instance.intValue++ }
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithText("Runtime").assertIsSelected()
        tab("spotlight")
        compose.onNodeWithText("Latency").assertIsNotSelected()
        compose.onNodeWithText("Outlier").assertIsNotSelected()
        compose.onNodeWithText("Runtime: 10 ms").assertExists()
    }

    @Test fun renamedChartWithoutIdRetainsFiltersAndKeepsPrivateEditsSeparate() {
        val chart = data.copy(
            title = "Delivery times",
            datasetId = "",
            columns = listOf("Stage", "Latency", "Runtime"),
            rows = listOf(listOf("A", "100", "10"), listOf("B", "90", "20"))
        )
        val instance = mutableIntStateOf(0)
        val privateChat = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPrivateChat provides privateChat.value) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        key(instance.intValue) { AnswerDatasetCard(chart) }
                    }
                }
            }
        }
        fun rename(title: String) {
            compose.onNodeWithTag("chart_toolbar").performScrollTo()
            compose.onNodeWithText("More").performClick()
            compose.onNodeWithText("Edit labels").performScrollTo().performClick()
            compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(title)
            compose.onNodeWithText("Save").performClick()
            compose.onNodeWithText(title, useUnmergedTree = true).assertExists()
        }
        tab("spotlight")
        compose.onNodeWithText("Latency").performScrollTo().performClick().assertIsNotSelected()
        rename("Public title")
        compose.runOnIdle { instance.intValue++ }
        compose.onNodeWithText("Public title").assertExists()
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithText("Runtime").assertIsSelected()

        compose.runOnIdle { privateChat.value = true }
        compose.onNodeWithText("Delivery times").assertExists()
        compose.onNodeWithText("Latency").assertIsSelected()
        tab("spotlight")
        compose.onNodeWithText("Runtime").performScrollTo().performClick().assertIsNotSelected()
        rename("Private title")
        tab("head_to_head")
        compose.onNodeWithContentDescription("Absolute difference 10 ms").assertExists()
        compose.runOnIdle { instance.intValue++ }
        compose.onNodeWithText("Delivery times").assertExists()
        tab("spotlight")
        compose.onNodeWithText("Runtime").assertIsSelected()

        compose.runOnIdle { privateChat.value = false }
        compose.onNodeWithText("Public title").assertExists()
        compose.onNodeWithText("Runtime").assertIsSelected()
        tab("spotlight")
        compose.onNodeWithText("Latency").assertIsNotSelected()
    }

    @Test fun fullscreenExposesOneSetOfControlsAndReturnsWithTheChangedView() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { AnswerDatasetCard(data) }
            }
        }
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithContentDescription("Fullscreen").performClick()
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        tab("spotlight")
        compose.onNodeWithContentDescription("Next observation").performScrollTo().performClick()
        compose.onNodeWithTag("chart_toolbar").performScrollTo()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithTag("chart_view_spotlight").assertIsSelected()
        compose.onNodeWithText("466 ms").assertExists()
    }

    @Test fun narrowLargeTextAndMissingValuesRespectDisabledActions() {
        val chart = data.copy(
            rows = listOf(listOf("Loss", "-0.5"), listOf("Unknown", "")),
            interaction = VisualSpecV2.Interaction(tableView = false, fullscreen = false, tooltip = false)
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.8f)) {
                    Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) { AnswerDatasetCard(chart) }
                }
            }
        }
        tab("head_to_head")
        compose.onNodeWithText("Absolute difference Not available").assertExists()
        compose.onNodeWithContentDescription("View table").assertDoesNotExist()
        compose.onNodeWithContentDescription("Fullscreen").assertDoesNotExist()
        compose.onNodeWithText("Ask AI about both").assertDoesNotExist()
        tab("spotlight")
        compose.onNodeWithContentDescription("Next observation").performScrollTo().performClick()
        compose.onNodeWithText("Not available").assertExists()
        tab("overview")
        compose.onNodeWithTag("chart_row_1").assertIsSelected()
    }

    @Test fun paletteAndExpandedRankingSurviveViewChangesAndRestoration() {
        val ranking = data.copy(
            type = "grouped-bar",
            title = "Benchmark scores",
            columns = listOf("Device", "Score"),
            rows = List(10) { listOf("Model $it", (10000 - it * 500).toString()) },
            valueUnit = "points"
        )
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPrivateChat provides true) {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { AnswerDatasetCard(ranking) }
                }
            }
        }
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithTag("chart_palette").assertTextContains("Spectrum").performScrollTo().performClick()
        compose.onNodeWithTag("chart_palette_aurora").performClick()
        compose.onNodeWithTag("chart_row_0").assertTextContains("10,000 points")
        compose.onNodeWithTag("chart_row_4").assertExists()
        compose.onNodeWithTag("chart_row_5").assertDoesNotExist()
        compose.onNodeWithTag("chart_expand_rows").performScrollTo().performClick()
        compose.onNodeWithTag("chart_row_9").assertExists()
        compose.onNodeWithTag("chart_gap").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("chart_row_1").assertTextContains("5.00%").performScrollTo().performClick()
        compose.onNodeWithTag("chart_view_spotlight").assertIsSelected()
        compose.onNodeWithTag("chart_palette").assertTextContains("Aurora")
        compose.onNodeWithText("9,500 points").assertExists()
        compose.onNodeWithTag("chart_spotlight_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        compose.onNodeWithText("9,000 points").assertExists()
        compose.onNodeWithTag("chart_compare_neighbour").performScrollTo().performClick()
        compose.onNodeWithTag("chart_view_head_to_head").assertIsSelected()
        compose.onNodeWithTag("chart_pair_percent").assertTextContains("-5.26%")
        compose.onNodeWithContentDescription("Swap observations").performScrollTo().performClick()
        compose.onNodeWithTag("chart_pair_percent").assertTextContains("+5.56%")
        compose.onNodeWithTag("chart_palette").performScrollTo().performClick()
        compose.onNodeWithTag("chart_palette_sunset").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("chart_palette").assertTextContains("Sunset")
        tab("overview")
        compose.onNodeWithTag("chart_row_1").assertIsSelected().assertTextContains("5.00%")
        compose.onNodeWithTag("chart_row_9").assertExists()
        compose.onNodeWithTag("chart_score").performScrollTo().performClick()
        compose.onNodeWithTag("chart_row_1").assertTextContains("9,500 points")
    }

    @Test fun mixedDataKeepsItsStatusLabelsThroughSelectionAndComparison() {
        val chart = data.copy(
            type = "line",
            rowStatus = listOf("observed", "estimated", "projected")
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { AnswerDatasetCard(chart) }
            }
        }
        compose.onNodeWithTag("chart_row_0").assertTextContains("Observed")
        compose.onNodeWithTag("chart_row_2").assertTextContains("Projected").performScrollTo().performClick()
        tab("spotlight")
        compose.onNodeWithText("Projected").assertExists()
        tab("head_to_head")
        compose.onNodeWithTag("chart_pair_0").assertTextContains("Projected")
        compose.onNodeWithTag("chart_pair_1").assertTextContains("Estimated")
    }
}
