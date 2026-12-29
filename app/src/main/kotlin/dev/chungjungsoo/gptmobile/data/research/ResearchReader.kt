package dev.chungjungsoo.gptmobile.data.research

/** Display numbers belong to the selected immutable revision. A repeated identity never resolves by position. */
internal class ResearchReferences(document: ResearchReportDocument) {
    private val numbers = document.sources.groupBy { it.id }.values
        .mapNotNull { it.singleOrNull() }
        .filter { it.registered && it.id.isNotBlank() && it.version.isNotBlank() }
        .mapIndexed { index, source -> source.id to (index + 1) }.toMap()

    operator fun get(id: String): Int? = numbers[id]

    fun label(id: String): String = numbers[id]?.let { "[$it]" } ?: "[Unresolved]"

    fun render(value: String): String = citation.replace(value) { label(it.groupValues[1]) }

    fun export(block: ReportBlock): ReportBlock = when (block) {
        is ReportBlock.Paragraph -> block.copy(value = render(block.value))
        is ReportBlock.Table -> block.copy(columns = block.columns.map(::render), rows = block.rows.map { it.map(::render) })
    }

    companion object {
        val citation = Regex("""\[(S[0-9a-f]+)]""")
    }
}

/** Follow explicit parent links, including branches. An identical prompt alone never links two reports. */
internal class ResearchFamilies(rows: List<ResearchReportSummary>) {
    private val families = buildMap<String, List<ResearchReportSummary>> {
        val byId = rows.associateBy { it.id }
        val children = rows.groupBy { it.parentId }
        val seen = hashSetOf<String>()
        for (start in rows) {
            if (!seen.add(start.id)) continue
            val group = mutableListOf(start)
            var i = 0
            while (i < group.size) {
                val current = group[i++]
                fun include(row: ResearchReportSummary) {
                    if (row.question == start.question && seen.add(row.id)) group.add(row)
                }
                current.parentId?.let(byId::get)?.let(::include)
                children[current.id]?.forEach(::include)
            }
            val ordered = group.sortedByDescending { it.savedAtMillis }
            group.forEach { put(it.id, ordered) }
        }
    }

    operator fun get(id: String): List<ResearchReportSummary> = families[id].orEmpty()

    fun latest(matches: List<ResearchReportSummary>): List<ResearchReportSummary> =
        matches.sortedByDescending { it.savedAtMillis }.distinctBy { this[it.id].firstOrNull()?.id ?: it.id }
}
