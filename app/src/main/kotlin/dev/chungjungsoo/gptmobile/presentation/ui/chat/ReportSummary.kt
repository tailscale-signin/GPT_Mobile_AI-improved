package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Read only app-authored progress notices, never markup from the answer or source. */
internal data class ReportSummary(val label: String, val count: Int, val total: Int, val details: String) {
    enum class Page { CHECKED, OCR, MISSING, SKIPPED }

    fun pageMap(): List<Page> {
        if (total > 120) return emptyList()
        val selected = pages("selected")
        val missing = pages("unchecked")
        val scans = pages("unverified ocr")
        if (scans.any { it in missing || selected.isNotEmpty() && it !in selected }) return emptyList()
        val result = (1..total).map {
            when {
                it in missing -> Page.MISSING
                it in scans -> Page.OCR
                selected.isNotEmpty() && it !in selected -> Page.SKIPPED
                else -> Page.CHECKED
            }
        }
        return result.takeIf { map -> map.count { it == Page.CHECKED } == count }.orEmpty()
    }

    private fun pages(part: String): Set<Int> {
        val raw = details.lowercase().substringAfter("$part ", "").substringBefore(" · ").substringBefore('.')
        return raw.split(',').flatMap { item ->
            val first = item.trim().substringBefore('–').toIntOrNull() ?: return@flatMap emptyList()
            val last = item.trim().substringAfter('–').toIntOrNull() ?: return@flatMap emptyList()
            if (first in 1..total && last in first..total) (first..last).toList() else emptyList()
        }.toSet()
    }

    companion object {
        private val pattern = Regex("""^(All PDF pages screened|Selected PDF pages|Partial PDF review) · (\d{1,5})/(\d{1,5})(.*)$""")

        fun from(notice: String): ReportSummary? {
            val (label, count, total, tail) = pattern.matchEntire(notice.take(8000))?.destructured ?: return null
            val pages = total.toInt()
            val read = count.toInt()
            if (pages !in 1..10000 || read !in 0..pages || label.startsWith("All") && pages != read) return null
            return ReportSummary(label, read, pages, tail.removePrefix(" · ").removePrefix(". ").replaceFirstChar { it.uppercase() })
        }
    }
}
