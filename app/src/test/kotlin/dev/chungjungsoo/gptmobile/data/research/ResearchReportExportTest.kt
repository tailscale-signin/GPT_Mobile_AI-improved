package dev.chungjungsoo.gptmobile.data.research

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReportExportTest {
    private val text = """
        ## Comparison
        Evidence from [S1].

        | Size | Dimensions | Cost |
        |---|:---|---:|
        | Small | 100 × 100 | 4 MiB |
        | Large | 200 × 200 | 16 MiB |
        More context.
    """.trimIndent()

    @Test
    fun tableAndIllustrationUseTheSameLabeledColumn() {
        val blocks = reportBlocks(text)
        assertEquals(4, blocks.size)
        val table = blocks.filterIsInstance<ReportBlock.Table>().single()
        val series = requireNotNull(table.comparison())
        assertEquals("Cost", table.columns[series.column])
        assertEquals(listOf(4.0, 16.0), series.values)
        assertEquals(16.0, series.maximum, 0.0)
        assertEquals("More context.", (blocks.last() as ReportBlock.Paragraph).value)
    }

    @Test
    fun suppressesMisleadingChartsAndPreservesFencedExamples() {
        for (value in listOf("16 GiB", "-9 MiB", "16 MiB [S1]", "not available", "1e309")) {
            assertNull(reportBlocks(text.replace("16 MiB", value)).filterIsInstance<ReportBlock.Table>().single().comparison())
        }
        assertTrue(reportBlocks("~~~\n$text\n~~~").none { it is ReportBlock.Table })
        assertNull(ReportBlock.Table(listOf("Item", "Value", "Unit"), listOf(listOf("A", "1", "kg"), listOf("B", "2", "g"))).comparison())
        assertNull(reportBlocks(text.replace("Large", "Small")).filterIsInstance<ReportBlock.Table>().single().comparison())
    }

    @Test
    fun editableWordFileKeepsFindingsTableCitationsLimitationsAndUnicode() {
        val doc = ResearchReportDocument(
            title = "A < B & C · Açores 研究",
            status = "Partial · 2 of 10",
            revisionId = "revision-id",
            blocks = reportBlocks(text),
            limitations = listOf("Eight sources missing"),
            sources = listOf(ReportReference("S1", "Primary", "https://example.org/paper?a=1&b=2", "Read", "Passage", "capture-1")),
            checks = listOf(ReportCheck("S1", "Statement", "Contradicted", "Quoted <text>\u0000", true, "Reason", "Other finding"))
        )
        val output = ByteArrayOutputStream()
        doc.writeWord(output)
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(output.toByteArray().inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                entries[entry.name] = input.readBytes()
            }
        }
        assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/_rels/document.xml.rels"), entries.keys)
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val xml = entries.mapValues { parser.parse(it.value.inputStream()) }
        val body = xml.getValue("word/document.xml")
        val content = body.documentElement.textContent
        listOf(doc.title, doc.status, doc.revisionId, "[S1]", "16 MiB", "Eight sources missing", "Contradicted", "Quoted <text>", "Other finding", "capture-1").forEach {
            assertTrue(it, it in content)
        }
        assertEquals(2, body.getElementsByTagName("w:tbl").length)
        assertEquals(8, body.getElementsByTagName("w:tr").length)
        assertEquals(listOf("Contradicted", "1"), doc.checkSummary()?.rows?.get(1))
        assertEquals(1, body.getElementsByTagName("w:hyperlink").length)
        assertFalse("w:instrText" in content)
        val rel = xml.getValue("word/_rels/document.xml.rels").getElementsByTagName("Relationship").item(0)
        assertEquals(doc.sources.single().url, rel.attributes.getNamedItem("Target").nodeValue)
    }
}
