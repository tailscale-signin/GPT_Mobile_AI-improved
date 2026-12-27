package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BatchResearchPickerInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun eachPresetRequiresExplicitSelectionAndConfirmation() {
        val body = "An excerpt that must stay in Research."
        val prompt = "Compare texture resolutions"
        val receipt = ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(body))
        val source = SavedResearchReport(prompt, "root", 1, "run", 1, ResearchSnapshot(prompt), body, receipt, 100)
        val selected = mutableStateOf(IntelligenceEffort.INSTANT)
        val drafts = mutableListOf<Pair<String, IntelligenceEffort?>>()
        compose.setContent {
            MaterialTheme {
                key(selected.value) {
                    BatchReportPicker(source.copy(effortPreset = selected.value), {}) { text, effort -> drafts.add(text to effort) }
                }
            }
        }
        IntelligenceEffort.entries.forEachIndexed { index, level ->
            compose.runOnIdle { selected.value = level }
            compose.waitForIdle()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("batch_research_choices").fetchSemanticsNodes().isNotEmpty() }
            val confirm = compose.onNodeWithTag("batch_research_replace")
            confirm.assertIsNotEnabled()
            compose.onNodeWithTag("batch_research_choices").performScrollToNode(hasTestTag("batch_research_row_0"))
            compose.onNodeWithTag("batch_research_row_0").performClick()
            compose.runOnIdle { assertEquals(index, drafts.size) }
            confirm.assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(IntelligenceEffort.entries.take(index + 1).map { prompt to it }, drafts) }
        }
    }
}
