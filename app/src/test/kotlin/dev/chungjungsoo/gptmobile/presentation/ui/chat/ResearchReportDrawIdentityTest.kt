package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReportDrawIdentityTest {
    private val text = "The saved report with exact source citations."
    private val digest = researchHash(text)
    private val owner = OutputTraceOwner("report-run", 7, "report-part", 42, "writer", OutputOrigin.UNKNOWN)

    @Test fun exactDrawIdentityDoesNotRequireInventedModelProvenance() {
        val drawn = ResearchReportDrawObservation(owner, digest)
        assertTrue(drawn.matchesReport(42, "report-run", 7, digest, false))
        assertEquals(OutputOrigin.UNKNOWN, drawn.owner.origin)
        assertEquals(null, drawn.owner.invocationId)
    }

    @Test fun differentMarkdownPartOrFallbackPageCannotAcknowledgeTheWholeReport() {
        for (input in listOf("A notice in the same message.", text.take(20), text + " changed")) {
            assertFalse(ResearchReportDrawObservation(owner, researchHash(input)).matchesReport(42, "report-run", 7, digest, false))
        }
    }

    @Test fun matchingContentCannotBorrowAnotherMessageRunFenceOrHistoricalRevision() {
        val drawn = ResearchReportDrawObservation(owner, digest)
        assertFalse(drawn.matchesReport(43, "report-run", 7, digest, false))
        assertFalse(drawn.matchesReport(42, "another-run", 7, digest, false))
        assertFalse(drawn.matchesReport(42, "report-run", 8, digest, false))
        assertFalse(drawn.matchesReport(42, "report-run", 7, digest, true))
        assertFalse(drawn.matchesReport(42, "report-run", 7, null, false))
        for (origin in listOf(OutputOrigin.PROGRESS_NOTICE, OutputOrigin.SYSTEM_ERROR)) {
            assertFalse(drawn.copy(owner = owner.copy(origin = origin)).matchesReport(42, "report-run", 7, digest, false))
        }
    }
}
