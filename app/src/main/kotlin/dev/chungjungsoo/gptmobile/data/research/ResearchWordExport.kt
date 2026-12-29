package dev.chungjungsoo.gptmobile.data.research

import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Export both formats from the same revision, including unsupported findings and missing coverage. */
internal fun ResearchReportDocument.exportBlocks(): Sequence<ReportBlock> = sequence {
    yield(ReportBlock.Paragraph(title, true))
    yield(ReportBlock.Paragraph(status))
    limitations.forEach { yield(ReportBlock.Paragraph(it)) }
    val references = ResearchReferences(this@exportBlocks)
    for (block in blocks) yield(references.export(block))
    yield(ReportBlock.Paragraph("Fact-checks", true))
    if (checks.isEmpty()) yield(ReportBlock.Paragraph("No claim checks were retained for this revision."))
    checkSummary()?.let { yield(it) }
    for (check in checks) {
        val review = if (check.independent) " · Independently reviewed" else ""
        yield(ReportBlock.Paragraph("${references.label(check.sourceId)} ${check.result}$review"))
        yield(ReportBlock.Paragraph(check.text))
        check.quote?.let { yield(ReportBlock.Paragraph("“$it”")) }
        if (check.rationale.isNotBlank()) yield(ReportBlock.Paragraph(check.rationale))
        if (check.counterEvidence.isNotBlank()) yield(ReportBlock.Paragraph("Counterevidence · ${check.counterEvidence}"))
    }
    yield(ReportBlock.Paragraph("Source record", true))
    for (reference in sources) {
        yield(ReportBlock.Paragraph("${references.label(reference.id)} ${reference.title} · ${reference.description} · [${reference.id}]"))
        if (reference.url != null) yield(ReportBlock.Paragraph(reference.url))
        if (reference.passage.isNotBlank()) yield(ReportBlock.Paragraph("Capture · ${reference.version}"))
    }
    yield(ReportBlock.Paragraph("Report revision · $revisionId"))
}

/** Store data only in text nodes, with no fields, external image relationships or active content. */
private fun xmlText(text: String): String = buildString {
    for (ch in text) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '\t', '\n', '\r' -> append(ch)
            else -> if (ch >= ' ' && ch != '\uFFFE' && ch != '\uFFFF') append(ch)
        }
    }
}

private const val RELATIONSHIPS = "http://schemas.openxmlformats.org/package/2006/relationships"
private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

internal fun ResearchReportDocument.writeWord(output: OutputStream) {
    val sink = object : FilterOutputStream(output) {
        override fun close() = flush()
        override fun write(bytes: ByteArray, off: Int, len: Int) = out.write(bytes, off, len)
    }
    ZipOutputStream(sink).use { zip ->
        fun begin(path: String) {
            zip.putNextEntry(ZipEntry(path))
            zip.write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""".toByteArray())
        }
        fun xml(value: String) = zip.write(value.toByteArray())
        begin("[Content_Types].xml")
        xml(
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Default Extension="xml" ContentType="application/xml"/>
                <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>"""
        )
        begin("_rels/.rels")
        xml("""<Relationships xmlns="$RELATIONSHIPS"><Relationship Id="rId1" Type="$OFFICE/officeDocument" Target="word/document.xml"/></Relationships>""")
        begin("word/_rels/document.xml.rels")
        xml("""<Relationships xmlns="$RELATIONSHIPS">""")
        val links = sources.mapNotNull { it.url }.distinct().mapIndexed { index, url -> url to "url$index" }.toMap()
        for ((url, id) in links) {
            val address = xmlText(url).replace("\"", "&quot;")
            xml("""<Relationship Id="$id" Type="$OFFICE/hyperlink" Target="$address" TargetMode="External"/>""")
        }
        xml("</Relationships>")
        begin("word/document.xml")
        xml("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$OFFICE"><w:body>""")
        fun paragraph(text: String, heading: Boolean = false) {
            val link = links[text]
            val style = when {
                heading -> """<w:b/><w:color w:val="11685B"/><w:sz w:val="30"/>"""
                link != null -> """<w:color w:val="11685B"/><w:u w:val="single"/>"""
                else -> """<w:sz w:val="22"/>"""
            }
            xml("""<w:p><w:pPr><w:spacing w:after="120"/></w:pPr>""")
            if (link != null) xml("""<w:hyperlink r:id="$link">""")
            xml("""<w:r><w:rPr>$style</w:rPr><w:t xml:space="preserve">${xmlText(text)}</w:t></w:r>""")
            if (link != null) xml("</w:hyperlink>")
            xml("</w:p>")
        }
        for (block in exportBlocks()) {
            when (block) {
                is ReportBlock.Paragraph -> paragraph(block.value, block.heading)
                is ReportBlock.Table -> {
                    val width = 9360 / block.columns.size
                    xml("""<w:tbl><w:tblPr><w:tblW w:w="5000" w:type="pct"/></w:tblPr><w:tblGrid>""")
                    repeat(block.columns.size) { xml("""<w:gridCol w:w="$width"/>""") }
                    xml("</w:tblGrid>")
                    for ((index, row) in (listOf(block.columns) + block.rows).withIndex()) {
                        xml("<w:tr>")
                        if (index == 0) xml("<w:trPr><w:tblHeader/></w:trPr>")
                        row.forEach { cell ->
                            xml("""<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>""")
                            if (index % 2 == 0) xml("""<w:shd w:fill="DAF3ED"/>""")
                            xml("</w:tcPr>")
                            paragraph(cell)
                            xml("</w:tc>")
                        }
                        xml("</w:tr>")
                    }
                    xml("</w:tbl><w:p/>")
                }
            }
        }
        xml("""<w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>""")
        zip.closeEntry()
    }
}
