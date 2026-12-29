package dev.chungjungsoo.gptmobile.data.model

/** Display and export projections never rewrite the stored answer or its evidence. */
internal object AnswerDatasetProjection {
    fun markdown(text: String): String = VisualFenceAdapter.standalone(text.trim())?.markdown() ?: project(text, pendingLabel = null)

    /** No JSON decoding on the streaming preview path. Settled Markdown owns the actual cards. */
    fun streamingPreview(text: String, pendingLabel: String): String =
        if (VisualFenceAdapter.looksVisual(text)) pendingLabel else project(text, pendingLabel)

    /** Complete, validated, non-overlapping source ranges, including the closing line break. */
    fun visualRanges(text: String): List<IntRange> = buildList {
        scan(text, includeJson = true) { start, end, payloadStart, payloadEnd ->
            if (dataset(text, payloadStart, payloadEnd) != null) add(start until end)
        }
    }

    /** Only fold exact, adjacent copies. Rich tables and any extra evidence stay expanded. */
    fun repeatsChart(text: String, offset: Int, table: String): Boolean {
        if (offset !in 1..text.length || table.length !in 1..32768) return false
        val before = text.substring(maxOf(0, offset - 33000), offset).trimEnd()
        if (!before.endsWith("```") && !before.endsWith("~~~")) return false
        var match: AnswerDataset? = null
        scan(before, includeJson = true) { _, end, first, last ->
            if (end == before.length) match = dataset(before, first, last)
        }
        val chart = match ?: return false
        if (chart.type == "table" || !chart.interaction.tableView || !(chart.supportsSeriesChart || chart.supportsBarChart)) return false
        val lines = table.trim().lines()
        if (lines.size != chart.rows.size + 2) return false
        fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split('|').map(String::trim)
        if (cells(lines.first()) != chart.columns) return false
        val rule = cells(lines[1])
        if (rule.size != chart.columns.size || rule.any { !it.matches(Regex(":?-{3,}:?")) }) return false
        return chart.rows.indices.all { cells(lines[it + 2]) == chart.rows[it] }
    }

    private fun dataset(text: String, start: Int, end: Int): AnswerDataset? =
        if (end - start in 2..32768) VisualFenceAdapter.parse(null, text.substring(start, end)) else null

    private fun project(text: String, pendingLabel: String?): String {
        var copiedThrough = 0
        val output = StringBuilder()
        scan(text, includeJson = true) { start, end, payloadStart, payloadEnd ->
            val replacement = if (pendingLabel != null) {
                if (end < text.length) "$pendingLabel\n" else pendingLabel
            } else {
                dataset(text, payloadStart, payloadEnd)?.markdown()
            }
            if (replacement != null) {
                output.append(text, copiedThrough, start).append(replacement)
                copiedThrough = end
            }
        }
        if (copiedThrough == 0) return text
        return output.append(text, copiedThrough, text.length).toString()
    }

    /** Track ordinary outer code fences, too. A negative payload end means the fence is still open. */
    internal inline fun scan(text: String, includeJson: Boolean = false, visit: (Int, Int, Int, Int) -> Unit) {
        if ("```" !in text && "~~~" !in text) return
        var offset = 0
        var openingStart = 0
        var payloadStart = 0
        var marker = ""
        var visual = false
        var json = false
        while (offset < text.length) {
            val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
            val next = if (end < text.length) end + 1 else end
            val raw = text.substring(offset, end).removeSuffix("\r")
            val line = raw.trimStart(' ')
            if (raw.length - line.length <= 3) {
                if (marker.isEmpty()) {
                    val character = line.firstOrNull()
                    if (character == '`' || character == '~') {
                        val length = line.takeWhile { it == character }.length
                        if (length >= 3) {
                            marker = line.take(length)
                            openingStart = offset
                            payloadStart = next
                            val language = line.drop(length).trim()
                            visual = AnswerDataset.isVisualFence(language)
                            json = includeJson && (language.isBlank() || language.equals("json", true))
                        }
                    }
                } else if (line.trimEnd().let { it.length >= marker.length && it.all { char -> char == marker.first() } }) {
                    if (visual || json && VisualFenceAdapter.looksVisual(text.substring(payloadStart, minOf(offset, payloadStart + 768)))) {
                        visit(openingStart, next, payloadStart, offset)
                    }
                    marker = ""
                    visual = false
                    json = false
                }
            }
            offset = next
        }
        if (visual || json && VisualFenceAdapter.looksVisual(text.substring(payloadStart, minOf(text.length, payloadStart + 768)))) {
            visit(openingStart, text.length, payloadStart, -1)
        }
    }
}
