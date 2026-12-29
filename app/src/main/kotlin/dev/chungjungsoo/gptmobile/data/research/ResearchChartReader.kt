package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportReferences

/** The reading view and the existing, accessible Word/PDF projection share one verified revision. */
internal data class ResearchReading(val document: ResearchReportDocument, val items: List<ReportReadingItem>)

internal sealed interface ReportReadingItem {
    data class Content(val block: ReportBlock) : ReportReadingItem
    data class Chart(val data: AnswerDataset, val sources: Map<String, String>, val unresolved: Boolean) : ReportReadingItem
}

internal fun SavedResearchReport.reading(): ResearchReading {
    val document = document() // Check the receipt, root and chat before decoding anything for display.
    val body = ResearchReportReferences.normalize(text)
    val references = ResearchReferences(document)
    val registered = document.sources.filter { it.url != null && references[it.id] != null }.groupBy { it.url }
    val items = mutableListOf<ReportReadingItem>()
    fun prose(part: String) {
        reportBlocks(AnswerDatasetProjection.markdown(part)).forEach { items.add(ReportReadingItem.Content(it)) }
    }

    fun chart(data: AnswerDataset): ReportReadingItem.Chart? {
        if (data.type in setOf("table", "heatmap", "radar", "histogram", "waterfall") || !(data.supportsSeriesChart || data.supportsBarChart)) return null
        // Only unambiguous public references in this revision can open a source. Keep
        // source indices attached to the original observations when dropping a URL.
        val ids = data.sources.map { registered[it.url]?.singleOrNull()?.id }
        val retained = ids.indices.filter { ids[it] != null }
        val remap = retained.withIndex().associate { (newIndex, oldIndex) -> oldIndex to newIndex }
        val safe = data.copy(
            sources = retained.map { data.sources[it] },
            rowSources = data.rowSources.map { row -> row.mapNotNull(remap::get) }
        )
        val links = retained.associate { data.sources[it].url to requireNotNull(ids[it]) }
        return ReportReadingItem.Chart(safe, links, retained.size != data.sources.size)
    }

    VisualFenceAdapter.standalone(body.trim())?.let(::chart)?.let { return ResearchReading(document, listOf(it)) }
    var through = 0
    AnswerDatasetProjection.scan(body, includeJson = true) { start, end, first, last ->
        if (last - first !in 2..32768) return@scan
        val visual = VisualFenceAdapter.parse(null, body.substring(first, last))?.let(::chart) ?: return@scan
        prose(body.substring(through, start))
        items.add(visual)
        through = end
    }
    if (through == 0) return ResearchReading(document, document.blocks.map { ReportReadingItem.Content(it) })
    prose(body.substring(through))
    return ResearchReading(document, items)
}
