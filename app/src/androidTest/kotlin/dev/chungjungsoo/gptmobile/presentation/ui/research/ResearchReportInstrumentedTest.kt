package dev.chungjungsoo.gptmobile.presentation.ui.research

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.research.document
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.research.writePdf
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ResearchReportInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun sample(text: String): SavedResearchReport {
        val receipt = ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(text))
        return SavedResearchReport("Cost comparison", "root", 1, "run", 1, ResearchSnapshot("Cost comparison"), text, receipt, 100)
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
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Chart").fetchSemanticsNodes().isNotEmpty() }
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
