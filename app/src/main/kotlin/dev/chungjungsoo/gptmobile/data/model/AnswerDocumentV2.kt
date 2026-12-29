package dev.chungjungsoo.gptmobile.data.model

/** Native blocks retain their original Markdown bytes for export and source attribution. */
internal object AnswerDocumentV2 {
    sealed interface Block {
        data class Prose(val markdown: String) : Block
        data class Interactive(val markdown: String, val design: UiDemoSpec) : Block
        data class Visual(val markdown: String, val dataset: AnswerDataset) : Block
    }

    fun interactive(markdown: String, fence: UiDemoProjection.Fence): Block.Interactive? {
        val design = fence.decode(markdown) ?: return null
        return Block.Interactive(markdown.substring(fence.start, fence.end), design)
    }

    /** Unknown or incomplete fences remain ordinary Markdown at the rendering boundary. */
    fun visual(language: String?, payload: String, markdown: String): Block.Visual? {
        if (!AnswerDataset.isVisualFence(language) && !language.isNullOrBlank() && !language.equals("json", true)) return null
        val dataset = VisualFenceAdapter.parse(language, payload) ?: return null
        return Block.Visual(markdown, dataset)
    }

    /**
     * Prefer complete paragraphs and fenced blocks for streaming checkpoints. Bound
     * long paragraphs and fences so a producer cannot prevent durable progress.
     * Offsets refer to the original text and never alter its bytes.
     */
    fun commitEnd(text: String, start: Int, ceiling: Int, final: Boolean): Int {
        require(start in 0..text.length && ceiling in start..text.length)
        var cursor = start
        var boundary = start
        var fence: Char? = null
        var fenceSize = 0
        while (cursor < ceiling) {
            val newline = text.indexOf('\n', cursor)
            if (newline < 0 || newline >= ceiling) break
            val line = text.substring(cursor, newline).removeSuffix("\r")
            val trimmed = line.trimStart(' ')
            val marker = trimmed.firstOrNull()
            val count = if (line.length - trimmed.length <= 3 && marker in setOf('`', '~')) {
                trimmed.takeWhile { it == marker }.length
            } else {
                0
            }
            if (fence != null) {
                if (marker == fence && count >= fenceSize && trimmed.drop(count).isBlank()) {
                    fence = null
                    boundary = newline + 1
                }
            } else if (count >= 3) {
                fence = marker
                fenceSize = count
            } else if (line.isBlank()) {
                boundary = newline + 1
            }
            cursor = newline + 1
        }
        if (boundary > start) return boundary
        return if (final || ceiling < text.length || ceiling - start >= 8192) ceiling else start
    }
}
