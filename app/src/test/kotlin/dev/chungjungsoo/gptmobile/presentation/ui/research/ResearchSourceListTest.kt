package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationJob
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationOrigin
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage
import dev.chungjungsoo.gptmobile.data.research.feature.MessageEvidenceBinding
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchWork
import dev.chungjungsoo.gptmobile.presentation.ui.chat.AssistantChronologicalContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ResearchSourceListTest {
    @get:Rule val compose = createComposeRule()

    private fun binding(work: String, coverage: String, cited: Boolean = false, version: String = "$work-v1") = MessageEvidenceBinding(
        "4", "revision", if (cited) "S$work|p1" else "collection:$work", 2, work, version, "collection",
        """{"title":"Study $work","coverage":"$coverage"}""", "public"
    )

    private fun rows(bindings: List<MessageEvidenceBinding>, works: List<ResearchWork> = emptyList(), jobs: Map<String, ExaminationStage> = emptyMap()) = researchSourceRows(
        bindings,
        works,
        reviewFor = { null },
        jobFor = { item ->
            jobs[item.workId]?.let { ExaminationJob("job-${item.workId}", "key-${item.workId}", item.workId, item.versionId, ExaminationOrigin.USER_EXAMINE, 2, "profile", "public", "policy", it, "{}", updatedAt = 1) }
        },
        saveProblem = { null }
    )

    @Test fun citedStudiesComeFirstAndCapturesOfOneStudyShareARow() {
        val rows = rows(
            listOf(
                binding("a", "METADATA_ONLY"),
                binding("b", "PARTIAL_TEXT"),
                binding("c", "METADATA_ONLY"),
                binding("c", "FULL_TEXT_CAPTURED", version = "c-v2"),
                binding("d", "ABSTRACT_ONLY", cited = true)
            )
        )
        assertEquals(listOf("d", "c", "b", "a"), rows.map { it.binding.workId })
        assertEquals("c-v2", rows[1].binding.versionId)
        assertEquals(listOf("Abstract only", "Read in full", "Partly read", "Not read"), rows.map { it.status })
        assertEquals(ResearchCoverage(1, 2, 1), rows.coverage())
    }

    @Test fun aCitationKeepsItsExactCapture() {
        val rows = rows(listOf(binding("a", "FULL_TEXT_CAPTURED", version = "newer"), binding("a", "PARTIAL_TEXT", cited = true, version = "quoted")))
        assertEquals("quoted", rows.single().binding.versionId)
        assertTrue(rows.single().cited)
    }

    @Test fun publicationDetailsReadAsWords() {
        val row = rows(
            listOf(binding("a", "PARTIAL_TEXT")),
            listOf(ResearchWork("a", "Hydrogen (H&lt;sub&gt;2&lt;/sub&gt;) therapy", "https://example.org", 2025, "review-article; Review; Journal Article")),
            mapOf("a" to ExaminationStage.PAUSED)
        ).single()
        assertEquals("Hydrogen (H2) therapy", row.title)
        assertEquals("2025 · Review article", row.details)
        assertEquals("Examination paused", row.status)
        assertTrue(row.attention)
    }

    @Test fun aLongAnswerShowsOneSourceListAtItsEnd() {
        val answer = (1..12).joinToString("\n\n") { "## Section $it\n\n" + "Finding $it stays readable. ".repeat(40) }
        val rows = rows((1..9).map { binding("w$it", "PARTIAL_TEXT") })
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AssistantChronologicalContent(
                        timeline = emptyList(), toolEvents = emptyList(), fallbackText = answer, fallbackThoughts = "", contentIdentity = "answer",
                        isLoading = false, debugMode = false, showReasoning = false, expanded = false, onExpandedChange = {},
                        debugSettings = AppFeatureSettings(),
                        articleCards = { ResearchSourcesPanel(rows, 0, false) {} }
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("research_source_panel").assertCountEquals(1)
        compose.onNodeWithText("Show all 9 sources").performScrollTo().assertIsDisplayed()
    }

    @Test fun theFullListFiltersSearchesAndOpensAStudy() {
        val rows = rows((1..9).map { binding("w$it", if (it == 3) "FULL_TEXT_CAPTURED" else "METADATA_ONLY") })
        var opened = ""
        compose.setContent { MaterialTheme { ResearchSourcesPanel(rows, 1, false) { opened = it.binding.workId } } }
        compose.onNodeWithText("1 source is not saved yet. The app will try again.").assertIsDisplayed()
        compose.onNodeWithText("Show all 9 sources").performClick()
        compose.onNodeWithTag("research_sources_all").assertIsDisplayed()
        compose.onNodeWithText("Read 1").performClick()
        compose.onNodeWithText("Not read 8").assertIsDisplayed()
        compose.onNodeWithText("Search titles").performTextInput("nothing like this")
        compose.onNodeWithText("No sources match. Clear the search or choose another filter.").assertIsDisplayed()
        compose.onNodeWithText("Search titles").performTextInput("")
        compose.runOnIdle { assertEquals("", opened) }
    }
}
