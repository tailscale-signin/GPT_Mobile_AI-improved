package dev.chungjungsoo.gptmobile.data.model

/** Display and export projections never rewrite the stored answer or its evidence. */
internal object AnswerDatasetProjection {
    fun markdown(text: String): String = project(text, pendingLabel = null)

    /** No JSON decoding on the streaming preview path. Settled Markdown owns the actual cards. */
    fun streamingPreview(text: String, pendingLabel: String): String = project(text, pendingLabel)

    /** Complete, validated, non-overlapping source ranges, including the closing line break. */
    fun visualRanges(text: String): List<IntRange> = buildList {
        scan(text) { start, end, payloadStart, payloadEnd ->
            if (dataset(text, payloadStart, payloadEnd) != null) add(start until end)
        }
    }

    private fun dataset(text: String, start: Int, end: Int): AnswerDataset? =
        if (end - start in 2..32768) AnswerDataset.parse(text.substring(start, end)) else null

    private fun project(text: String, pendingLabel: String?): String {
        var copiedThrough = 0
        val output = StringBuilder()
        scan(text) { start, end, payloadStart, payloadEnd ->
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
    internal inline fun scan(text: String, visit: (Int, Int, Int, Int) -> Unit) {
        if (!text.contains("gpt-ui", ignoreCase = true) && !text.contains("gptmobile-visual", ignoreCase = true)) return
        var offset = 0
        var openingStart = 0
        var payloadStart = 0
        var marker = ""
        var visual = false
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
                            visual = AnswerDataset.isVisualFence(line.drop(length))
                        }
                    }
                } else if (line.trimEnd().let { it.length >= marker.length && it.all { char -> char == marker.first() } }) {
                    if (visual) visit(openingStart, next, payloadStart, offset)
                    marker = ""
                    visual = false
                }
            }
            offset = next
        }
        if (visual) visit(openingStart, text.length, payloadStart, -1)
    }
}
