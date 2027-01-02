package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.tool.PrimaryReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportSummaryTest {
    @Test fun aSampleNeverPaintsTheUnselectedPagesAsChecked() {
        val review = PrimaryReport.Review(72, false, listOf(1, 2, 63, 64, 65), listOf(63), emptyList())
        val map = requireNotNull(ReportSummary.from(review.scope)).pageMap()
        assertEquals(72, map.size)
        assertEquals(4, map.count { it == ReportSummary.Page.CHECKED })
        assertEquals(ReportSummary.Page.MISSING, map[62])
        assertEquals(ReportSummary.Page.SKIPPED, map[36])
        assertEquals(ReportSummary.Page.CHECKED, map[63])
    }

    @Test fun aMissingRangeSurvivesRecreationAndInconsistentInputHasNoMap() {
        val scope = PrimaryReport.Review(72, true, (1..72).toList(), listOf(37, 38, 64), emptyList()).scope
        val map = requireNotNull(ReportSummary.from(scope)).pageMap()
        assertEquals(3, map.count { it == ReportSummary.Page.MISSING })
        assertEquals(ReportSummary.Page.MISSING, map[37])
        assertNull(ReportSummary.from("All PDF pages screened · 70/72"))
        assertTrue(requireNotNull(ReportSummary.from("Selected PDF pages · 3/72")).pageMap().isEmpty())
    }

    @Test fun scannedMissingAndUncheckedPagesStayDistinctAfterRecreation() {
        val scope = PrimaryReport.Review(8, false, listOf(1, 2, 3, 5, 8), listOf(2, 3, 5), emptyList(), listOf(2, 3)).scope
        val summary = requireNotNull(ReportSummary.from("$scope · agency.example · edition abc12345"))
        assertEquals(2, summary.count)
        assertEquals(
            listOf("CHECKED", "OCR", "OCR", "SKIPPED", "MISSING", "SKIPPED", "SKIPPED", "CHECKED"),
            summary.pageMap().map { it.name }
        )
        val inconsistent = "Partial PDF review · 1/2 · unverified OCR 2 · unchecked 2."
        assertTrue(requireNotNull(ReportSummary.from(inconsistent)).pageMap().isEmpty())
    }
}
