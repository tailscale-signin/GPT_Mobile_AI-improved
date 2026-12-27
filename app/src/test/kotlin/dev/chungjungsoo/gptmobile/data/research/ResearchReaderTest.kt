package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReaderTest {
    private val source = ReportReference("Sfa", "Title", null, "Read", "Passage", "capture-a")
    private val document = ResearchReportDocument(
        "Question",
        "Partial",
        "revision-id",
        listOf(ReportBlock.Paragraph("See [Sfa]."), ReportBlock.Table(listOf("Test", "Length"), listOf(listOf("Run [Sfa]", "2 cm")))),
        emptyList(),
        listOf(source),
        emptyList()
    )

    @Test
    fun numberedCitationsResolveOnlyUniqueRegisteredCapturesAndExportWithTheirRevision() {
        val refs = ResearchReferences(document)
        assertEquals("Compare [1] with [Unresolved].", refs.render("Compare [Sfa] with [Saa]."))
        val export = document.exportBlocks().toList()
        assertTrue(ReportBlock.Paragraph("See [1].") in export)
        assertEquals("Run [1]", export.filterIsInstance<ReportBlock.Table>().single().rows.single().first())
        assertTrue(export.any { it is ReportBlock.Paragraph && it.value.startsWith("[1] Title") })
        assertTrue(ReportBlock.Paragraph("Capture · capture-a") in export)
        for (rows in listOf(listOf(source, source.copy(version = "capture-b")), listOf(source.copy(registered = false)), listOf(source.copy(version = "")))) {
            assertNull(ResearchReferences(document.copy(sources = rows))[source.id])
        }
    }

    @Test
    fun branchesRequireExplicitHistoryAndNeverJoinAnUnrelatedMatchingPrompt() {
        fun row(id: String, time: Long, parent: String? = null) =
            ResearchReportSummary(id, 1, id, id, "Question", "Test", time, time, 2, 2, true, parent, false)
        val rows = listOf(row("a", 1), row("b", 2, "a"), row("c", 3, "a"), row("d", 4), row("e", 5, "gone"))
        val groups = ResearchFamilies(rows)
        assertEquals(listOf("c", "b", "a"), groups["b"].map { it.id })
        assertEquals(listOf("e", "d", "c"), groups.latest(rows).map { it.id })
        assertEquals("b", groups.latest(rows.take(2)).single().id)
    }
}
