package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.data.github.GitHubDesign
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignFeature
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class InteractiveResponseInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewControlsGateToolsAcrossTabsAndReset() {
        val spec = requireNotNull(
            dev.chungjungsoo.gptmobile.data.model.UiDemoSpec.parse(
                """{"version":2,"type":"nexus-ui","title":"Settings","summary":"Sample","theme":"mint","dialogs":[],"elements":[
              {"id":"page","type":"tabs","label":"Page","options":["Tools","Reading"],"initial":"Tools"},
              {"id":"debug","type":"switch","label":"Debug mode","initial":false,"when":{"source":"page","equals":"Tools"}},
              {"id":"usage","type":"text","body":"Usage","when":[{"source":"page","equals":"Tools"},{"source":"debug","equals":true}]},
              {"id":"size","type":"slider","label":"Size","initial":20,"when":{"source":"page","equals":"Reading"}},
              {"id":"gap","type":"slider","label":"Spacing","initial":50,"when":{"source":"page","equals":"Reading"}},
              {"id":"sample","type":"reading","size":"size","spacing":"gap","body":"Live sample","when":{"source":"page","equals":"Reading"}}
            ]}"""
            )
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) {
                    UiDemoCard(spec, "preview-gates", privateMode = true)
                }
            }
        }
        compose.onNodeWithText("Usage").assertDoesNotExist()
        compose.onNodeWithText("Debug mode").performClick()
        compose.onNodeWithText("Usage").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Reading").performClick()
        compose.onNodeWithText("Usage").assertDoesNotExist()
        compose.onNodeWithText("Live sample").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Tools").performScrollTo().performClick()
        compose.onNodeWithText("Usage").assertExists()
        compose.onNodeWithText("Reset").performScrollTo().performClick()
        compose.onNodeWithText("Usage").assertDoesNotExist()
    }

    // performScrollTo handles only the closest scrolling parent. Bring the row into the
    // vertical viewport first, then reveal the actual button inside its horizontal row.
    private fun clickChartControl(label: String, index: Int = 0) {
        val control = hasText(label) or hasContentDescription(label)
        val row = hasScrollAction() and hasAnyAncestor(hasScrollAction()) and hasAnyDescendant(control)
        compose.onAllNodes(row)[index].performScrollTo()
        compose.onAllNodes(control)[index].performScrollTo().assertIsDisplayed().performClick()
    }

    private val chart = AnswerDataset(
        2,
        "line",
        "Device timings",
        listOf("Stage", "Latency", "Runtime"),
        listOf(listOf("First", "4", "12"), listOf("Second", "6", "14"), listOf("Third", "8", "16")),
        valueUnit = "ms",
        datasetId = java.util.UUID.randomUUID().toString()
    )

    @Test fun mixedProjectionFencesBecomeTwoPlotsAndATableWithSortableValues() {
        val history = """{"version":2,"type":"line","title":"Population","columns":["Year","Estimate"],"rows":[["1950","2.49"],["2024","8.16"],["2080","10.28"]],"valueUnit":"billion people","dataStatus":"estimated through 2024; UN medium projection from 2025 onward"}"""
        val projection = """{"version":2,"type":"line","title":"After the peak","columns":["Year","People"],"rows":[["2080","10.28"],["2100","10.19"]],"valueUnit":"billion people","dataStatus":"UN medium projection; approximate rounded values"}"""
        val reply = "Growth\n\n```gptmobile-visual\n$history\n```\n\nDecline\n\n```gptmobile-visual\n$projection\n```"
        compose.setContent {
            MaterialTheme {
                Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) { ChatMarkdown(reply, animateStreaming = false) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("answer_chart_plot").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithText("Data status: UN medium projection; approximate rounded values").assertExists()
        compose.onNodeWithText("gptmobile-visual", substring = true).assertDoesNotExist()
        clickChartControl("View table", index = 1)
        clickChartControl("People")
        compose.onNodeWithText("People ↑").assertExists()
        compose.onNodeWithText("10.19 billion people").assertExists()
        clickChartControl("View chart")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("answer_chart_plot").fetchSemanticsNodes().size == 2 }
    }

    @Test fun chartTapAndLegendUpdateValuesAndQuestionsRequireExplicitDraftConfirmation() {
        var draft: String? = null
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalChartQuestion provides { draft = it }) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) { InteractiveAnswerChart(chart) }
                }
            }
        }
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithTag("chart_view_spotlight").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("answer_chart_plot").performScrollTo().performTouchInput {
            click(Offset(center.x * 1.66f, center.y))
        }
        compose.onNodeWithText("Latency: 8 ms").assertExists()
        compose.onNodeWithText("Runtime: 16 ms").assertExists()
        // Legend chips wrap in a FlowRow and scroll only with the chart's vertical parent.
        compose.onNodeWithText("Runtime").performScrollTo().assertIsDisplayed().assertIsSelected().performClick()
        compose.onNodeWithText("Runtime").assertIsNotSelected()
        compose.onNodeWithText("Runtime: 16 ms").assertDoesNotExist()
        clickChartControl("More")
        compose.onNodeWithText("Export visible data").assertIsSelected()
        clickChartControl("Export all data")
        compose.onNodeWithText("Export all data").assertIsSelected()
        compose.onNodeWithText("Ask AI about selection").performScrollTo().performClick()
        compose.runOnIdle { assertNull(draft) }
        compose.onNodeWithText("Add to draft").performClick()
        compose.runOnIdle { assertTrue(draft.orEmpty().contains("Stage: Third")) }
    }

    @Test fun allPalettesFollowTheSelectedObservationAcrossTheThreeChartViews() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPrivateChat provides true) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) { InteractiveAnswerChart(chart) }
                }
            }
        }
        compose.onNodeWithTag("chart_view_overview").assertIsSelected()
        compose.onNodeWithTag("chart_palette").assertTextContains("Spectrum")
        compose.onNodeWithTag("chart_row_1").performScrollTo().performClick()
        compose.onNodeWithTag("chart_row_1").assertIsSelected()
        compose.onNodeWithTag("chart_view_spotlight").performScrollTo().performClick().assertIsSelected()
        for (name in listOf("Aurora", "Sunset", "Spectrum")) {
            compose.onNodeWithTag("chart_palette").performScrollTo().performClick()
            compose.onNodeWithTag("chart_palette_" + name.lowercase()).performScrollTo().performClick()
            for (view in listOf("head_to_head", "overview", "spotlight")) {
                compose.onNodeWithTag("chart_view_$view").performScrollTo().performClick().assertIsSelected()
                compose.onNodeWithTag("chart_palette").assertTextContains(name)
                compose.onNodeWithTag("answer_chart_plot").assertExists()
                when (view) {
                    "overview" -> compose.onNodeWithTag("chart_row_1").assertIsSelected()
                    "spotlight" -> compose.onNodeWithText("Latency: 6 ms").assertExists()
                    "head_to_head" -> compose.onNodeWithTag("chart_pair_0").assertExists()
                }
            }
        }
    }

    @Test fun chartExportRoundTripsPngSvgAndWorkbookForTheSelectedWindow() {
        val request = ChartExportRequest(chartExportWindow(chart, listOf(1, 2), listOf(1)), "line")
        fun bytes(format: String) = ByteArrayOutputStream().also { request.write(format, it) }.toByteArray()
        val png = bytes("PNG")
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            assertEquals(1200, bitmap.width)
            assertEquals(720, bitmap.height)
        } finally {
            bitmap.recycle()
        }
        val svg = bytes("SVG").decodeToString()
        assertTrue("Latency (ms)" in svg && "Runtime" !in svg && "First" !in svg)
        ZipInputStream(ByteArrayInputStream(bytes("XLSX"))).use { zip ->
            while (requireNotNull(zip.nextEntry).name != "xl/worksheets/sheet1.xml") zip.closeEntry()
            val sheet = zip.readBytes().decodeToString()
            assertTrue("Latency (ms)" in sheet && "Second" in sheet && "Third" in sheet)
            assertTrue("Runtime" !in sheet && "First" !in sheet)
        }
    }

    @Test fun designSearchUndoAndImplementationPreserveOnlyMatchesAndTheirDependencies() {
        val design = GitHubDesign(
            "dashboard",
            "Dashboard",
            features = listOf(
                GitHubDesignFeature("base", "Base", mandatory = true),
                GitHubDesignFeature("chart", "Chart"),
                GitHubDesignFeature("export", "Export", dependencies = listOf("chart"))
            ) + (1..4).map { GitHubDesignFeature("other$it", "Other $it") }
        )
        val key = "chat:workspace:dashboard"
        val states = MutableStateFlow(mapOf(key to GitHubDesignChecklist.initial(design)))
        var submitted: GitHubDesignSelection? = null
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GitHubDesignCard(
                        design, key, null, null, { _, _, _ -> emptySet() }, false, states,
                        load = { _, _ -> },
                        save = { id, state -> states.value = mapOf(id to state) },
                        implement = { _, selection -> submitted = selection },
                        enabled = true
                    )
                }
            }
        }
        compose.onNodeWithTag("github_design_feature_base").assertIsOn().assertIsNotEnabled()
        compose.onNodeWithTag("github_design_feature_chart").performScrollTo().performClick().assertIsOn()
        compose.onNodeWithText("Undo").performScrollTo().performClick()
        compose.onNodeWithTag("github_design_feature_chart").assertIsOff()
        compose.onNodeWithTag("github_design_search").performScrollTo().performTextInput("Export")
        compose.onNodeWithText("Select matches").performScrollTo().performClick()
        compose.onNodeWithTag("github_design_feature_export").assertIsOn()
        compose.runOnIdle { assertNull(submitted) }
        compose.onNodeWithTag("github_design_implement").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(setOf("base", "chart", "export"), submitted?.selected) }
    }
}
