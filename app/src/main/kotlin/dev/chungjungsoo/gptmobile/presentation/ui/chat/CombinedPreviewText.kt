package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Extract up to two findings from visible response text without starting another request. */
internal fun combinedPreviewExcerpt(content: String, streaming: Boolean = false): String {
    val bounded = if (streaming) content.takeLast(3000) else content.take(3000)
    val plain = bounded
        .replace(Regex("(?s)\\x60\\x60\\x60.*?(?:\\x60\\x60\\x60|$)"), " ")
        .replace(Regex("!?\\[([^]\\n]+)]\\([^\\n)]*\\)"), "$1")
        .replace(Regex("(?m)^\\s*(?:#{1,6}\\s*|[-*+]\\s+|\\d+[.)]\\s+|>\\s*)"), "")
        .replace(Regex("[*_\\x60]+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (plain.isEmpty()) return ""
    val sentences = plain.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
    val excerpt = (if (streaming) sentences.takeLast(2) else sentences.take(2)).joinToString(" ")
    return if (excerpt.length <= 240) excerpt else excerpt.take(237).substringBeforeLast(' ').trimEnd() + "…"
}
