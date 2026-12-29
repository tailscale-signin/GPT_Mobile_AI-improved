package dev.chungjungsoo.gptmobile.data.research

/** An immutable display/export projection. Numeric comparisons must have a single common unit. */
internal data class ResearchReportDocument(
    val title: String,
    val status: String,
    val revisionId: String,
    val blocks: List<ReportBlock>,
    val limitations: List<String>,
    val sources: List<ReportReference>,
    val checks: List<ReportCheck>
)

internal data class ReportReference(
    val id: String,
    val title: String,
    val url: String?,
    val description: String,
    val passage: String,
    val version: String,
    val published: String = "",
    val registered: Boolean = true
)

internal data class ReportCheck(
    val sourceId: String,
    val text: String,
    val result: String,
    val quote: String?,
    val independent: Boolean,
    val rationale: String,
    val counterEvidence: String
)

internal sealed interface ReportBlock {
    /** [literal] lines sit inside a code fence and are shown exactly as written. */
    data class Paragraph(val value: String, val heading: Boolean = false, val level: Int = 0, val literal: Boolean = false) : ReportBlock
    data class Table(val columns: List<String>, val rows: List<List<String>>) : ReportBlock
}

/** Count claim outcomes even in prose-only reports. Keep counts separate from the source goal. */
internal fun ResearchReportDocument.checkSummary(): ReportBlock.Table? {
    if (checks.isEmpty()) return null
    val groups = checks.groupingBy { it.result }.eachCount()
    return ReportBlock.Table(
        listOf("Verdict", "Claims"),
        listOf("Supported", "Contradicted", "Insufficient", "Unchecked").map { listOf(it, (groups[it] ?: 0).toString()) }
    )
}

internal data class ReportSeries(val column: Int, val values: List<Double>, val unit: String = "") {
    val maximum = values.max()
}

private val measurement = Regex("""(\d{1,20}(?:\.\d{1,12})?)\s*(%|[\p{L}°µ²³/]{1,16})?""")
private val divider = Regex(""":?-{3,}:?""")
private val heading = Regex("""^#{1,6}\s+""")
private val tableBoundary = Regex("""(?<!\\)\|""")

internal fun ReportBlock.Table.comparison(): ReportSeries? {
    if (rows.size !in 2..100 || columns.size < 2 || rows.any { it.size != columns.size || it.first().isBlank() }) return null
    if (rows.map { it.first() }.distinct().size != rows.size) return null
    val units = columns.indexOfFirst { it.equals("unit", true) || it.equals("units", true) }
    if (units >= 0 && rows.map { it[units] }.distinct().size > 1) return null
    for (i in 1 until columns.size) {
        if (i == units || columns[i].lowercase() in setOf("year", "id", "rank", "date")) continue
        val matches = rows.mapNotNull { measurement.matchEntire(it[i]) }
        if (matches.size != rows.size || matches.map { it.groupValues[2] }.distinct().size != 1) continue
        val values = matches.map { it.groupValues[1].toDouble() }
        if (values.any { it > 0 }) {
            val unit = if (units >= 0 && matches.first().groupValues[2].isBlank()) rows.first()[units] else ""
            return ReportSeries(i, values, unit)
        }
    }
    return null
}

/** Preserve ordinary prose, code, limitations and unmatched tables even when the chart is unavailable. */
internal fun reportBlocks(text: String): List<ReportBlock> = buildList {
    val lines = text.lines()
    var fence = ""
    var i = 0
    fun cells(line: String) = line.trim().removeSurrounding("|").split(tableBoundary).map { it.trim().replace("\\|", "|") }
    while (i < lines.size) {
        val raw = lines[i++]
        val line = raw.trim()
        if (line.startsWith("```") || line.startsWith("~~~")) {
            if (fence.isEmpty()) {
                fence = line.takeWhile { it == line.first() }
            } else if (line.length >= fence.length && line.all { it == fence.first() }) {
                fence = ""
            }
            add(ReportBlock.Paragraph(raw, literal = true))
            continue
        }
        if (fence.isNotBlank()) {
            add(ReportBlock.Paragraph(raw, literal = true))
            continue
        }
        if (line.isEmpty()) continue
        if ('|' in line && i < lines.size && '|' in lines[i] && line.length <= 4096 && lines[i].length <= 4096) {
            val columns = cells(line)
            val separator = cells(lines[i])
            if (columns.size in 2..10 && columns.none(String::isBlank) && separator.size == columns.size && separator.all(divider::matches)) {
                val rows = mutableListOf<List<String>>()
                var next = i + 1
                while (next < lines.size && '|' in lines[next] && rows.size < 200 && lines[next].length <= 4096) {
                    val row = cells(lines[next])
                    if (row.size != columns.size) break
                    rows.add(row)
                    next++
                }
                if (rows.isNotEmpty() && (next == lines.size || '|' !in lines[next])) {
                    add(ReportBlock.Table(columns, rows))
                    i = next
                    continue
                }
            }
        }
        val title = heading.containsMatchIn(line)
        add(ReportBlock.Paragraph(if (title) line.replaceFirst(heading, "") else raw, title, if (title) line.takeWhile { it == '#' }.length else 0))
    }
}
