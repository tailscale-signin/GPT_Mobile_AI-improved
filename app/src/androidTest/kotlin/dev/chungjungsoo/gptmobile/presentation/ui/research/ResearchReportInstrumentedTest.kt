package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import dev.chungjungsoo.gptmobile.data.memory.v2.AesGcmMemoryCipher
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.research.document
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.research.writePdf
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ResearchReportInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun sample(text: String): SavedResearchReport {
        val receipt = ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(text))
        return SavedResearchReport("Cost comparison", "root", 1, "run", 1, ResearchSnapshot("Cost comparison"), text, receipt, 100)
    }

    private fun scrollToReportVisual() {
        // A phone may initially compose only the title and partial-coverage notice.
        val list = hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("research_report"))
        compose.waitUntil(10_000) { compose.onAllNodes(list).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(list).performScrollToNode(hasTestTag("research_report_visual"))
    }

    @Test
    fun nativeChartKeepsAllViewsAndRespectsDisabledDownloads() {
        val body = """
            ```gptmobile-visual
            {"version":2,"type":"grouped-bar","title":"Values","columns":["Option","Value"],"rows":[["A","10"],["B","9"]],"valueUnit":"points","dataStatus":"observed"}
            ```
        """.trimIndent()
        val report = sample(body)
        compose.setContent { MaterialTheme { ResearchReportDialog(report, onDismiss = {}, allowDownloads = false) } }
        scrollToReportVisual()
        compose.onNodeWithText("Overview").assertExists()
        compose.onNodeWithTag("chart_view_overview").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("chart_palette").assertExists()
        for (tag in listOf("chart_view_spotlight", "chart_view_head_to_head", "chart_view_overview")) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        }
        fun clickToolbarAction(label: String) {
            // Scroll the report vertically first, then the toolbar's horizontal row.
            compose.onNodeWithTag("chart_toolbar").performScrollTo()
            compose.onNode(hasText(label) or hasContentDescription(label)).performScrollTo().assertIsDisplayed().performClick()
        }
        clickToolbarAction("More")
        compose.onNodeWithText("Less").assertExists()
        compose.onNodeWithText("Save PNG").assertDoesNotExist()
        compose.onNodeWithContentDescription("Save CSV").assertDoesNotExist()
        clickToolbarAction("View table")
        compose.onNodeWithContentDescription("View chart").assertExists()
        compose.onNodeWithContentDescription("Save CSV").assertDoesNotExist()
        compose.onNodeWithTag("research_report_download").assertDoesNotExist()
    }

    @Test
    fun diagramTableSourcesAndContinueWorkWithoutPrivateDownloads() {
        val report = sample("| Size | Value |\n|---|---|\n| A | 4 |\n| B | 16 |")
        var continued = false
        compose.setContent {
            MaterialTheme {
                ResearchReportDialog(report, onDismiss = {}, onContinue = { continued = true }, allowDownloads = false)
            }
        }
        scrollToReportVisual()
        compose.onNodeWithText("Chart").assertExists()
        compose.onNodeWithText("Diagram").performScrollTo().performClick()
        compose.onNodeWithText("Circle area represents the value.").assertExists()
        compose.onNodeWithText("Table").performScrollTo().performClick()
        compose.onNodeWithText("Size").assertExists()
        compose.onNodeWithText("Sources").performClick()
        compose.onNodeWithText("No saved sources for this revision.").assertExists()
        compose.onNodeWithText("Fact-checks").performClick()
        compose.onNodeWithText("No claim checks were retained for this revision.").assertExists()
        compose.onNodeWithTag("research_report_download").assertDoesNotExist()
        compose.onNodeWithTag("research_report_continue").performClick()
        compose.runOnIdle { assertTrue(continued) }
    }

    @Test
    fun recheckAndSeparateQuestionDoNotDispatchWhileChoosing() {
        val report = sample("A partial answer.")
        val calls = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                ResearchReportDialog(
                    report,
                    onDismiss = {},
                    allowDownloads = false,
                    onRecheck = { calls.add("recheck-${it.id}") },
                    onNewQuestion = { calls.add("new-${it.id}") }
                )
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Continue research").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("research_report_continue").performClick()
        compose.runOnIdle { assertTrue(calls.isEmpty()) }
        compose.onNodeWithText("Recheck version 1").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(calls == listOf("recheck-${report.id}")) }
        compose.onNodeWithTag("research_report_continue").performClick()
        compose.onNodeWithText("Ask a new question").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(calls == listOf("recheck-${report.id}", "new-${report.id}")) }
    }

    @Test
    fun restoredVersionRequiresTheExactLinkedPublicationAndCurrentAccess() {
        val root = sample("Unchanged prose")
        // All three have the same answer digest. Only one is a linked revision.
        val revision = root.copy(rootWorkId = "linked", chatId = 2, runId = "follow-up")
        val unrelated = root.copy(rootWorkId = "separate", runId = "other")
        val restoration = StateRestorationTester(compose)
        lateinit var selection: MutableState<String?>
        lateinit var cache: File
        restoration.setContent {
            cache = LocalContext.current.cacheDir
            selection = rememberResearchVersionId(root)
        }
        compose.runOnIdle { selection.value = revision.id }
        restoration.emulateSavedInstanceStateRestore()
        val restoredId = compose.runOnIdle { requireNotNull(selection.value) }
        assertEquals(revision.id, restoredId)
        val directory = Files.createTempDirectory(cache.toPath(), "report-recreation").toFile()
        try {
            val library = ResearchReportLibrary(directory, AesGcmMemoryCipher(KeyGenerator.getInstance("AES").generateKey()))
            runBlocking {
                assertTrue(library.retain(root, null) { true })
                assertTrue(library.retain(revision, root.id) { true })
                assertTrue(library.retain(unrelated, null) { true })
                assertNull(library.openLinkedRevision(root, restoredId, allowFiles = false))
                assertNull(library.openLinkedRevision(root, unrelated.id, allowFiles = true))
                val opened = requireNotNull(library.openLinkedRevision(root, restoredId, allowFiles = true))
                assertEquals(revision.id, opened.id)
                assertEquals(2L, opened.revision)
                library.remove(revision.id)
                assertNull(library.openLinkedRevision(root, restoredId, allowFiles = true))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun longPdfContainsMultipleRenderablePages() {
        val report = sample("Açores — observations from the first sample. ".repeat(400))
        lateinit var cache: File
        compose.setContent { cache = LocalContext.current.cacheDir }
        compose.waitForIdle()
        val file = File.createTempFile("research", ".pdf", cache)
        try {
            file.outputStream().use { report.document().writePdf(it) }
            val renderer = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
            try {
                assertTrue(renderer.pageCount > 1)
                renderer.openPage(renderer.pageCount - 1).close()
            } finally {
                renderer.close()
            }
        } finally {
            file.delete()
        }
    }
}
