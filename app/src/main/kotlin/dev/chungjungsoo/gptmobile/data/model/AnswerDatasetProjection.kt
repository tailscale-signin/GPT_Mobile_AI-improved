package dev.chungjungsoo.gptmobile.data.model

/** Readable copy/export of validated visuals. The stored answer and its evidence are never rewritten. */
internal object AnswerDatasetProjection {
    fun markdown(text: String): String {
        if (!text.contains("gpt-ui", ignoreCase = true) && !text.contains("gptmobile-visual", ignoreCase = true)) return text
        var offset = 0
        var copiedThrough = 0
        var openingStart = 0
        var payloadStart = 0
        var marker = ""
        var visual = false
        val output = StringBuilder()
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
                    if (visual && offset - payloadStart <= 32768) {
                        AnswerDataset.parse(text.substring(payloadStart, offset))?.let { dataset ->
                            output.append(text, copiedThrough, openingStart).append(dataset.markdown())
                            copiedThrough = next
                        }
                    }
                    marker = ""
                    visual = false
                }
            }
            offset = next
        }
        if (copiedThrough == 0) return text
        return output.append(text, copiedThrough, text.length).toString()
    }
}
