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

internal data class CombinedPreviewFinding(val profileUid: String, val text: String)

/** Select visible, distinct excerpts locally. This is a preview, not verified synthesis. */
internal fun combinedPreviewFindings(profiles: List<Pair<String, String>>): List<CombinedPreviewFinding> {
    val selected = mutableListOf<CombinedPreviewFinding>()
    val terms = mutableListOf<Set<String>>()
    for ((uid, content) in profiles) {
        val bounded = if (content.length > 3500) content.takeLast(3500).substringAfter('\n', "") else content
        val plain = bounded
            .replace(Regex("(?s)\\x60\\x60\\x60.*?(?:\\x60\\x60\\x60|$)"), " ")
            .replace(Regex("!?\\[([^]\\n]+)]\\([^\\n)]*\\)"), "$1")
            .replace(Regex("(?m)^\\s*(?:#{1,6}\\s*|[-*+]\\s+|\\d+[.)]\\s+|>\\s*)"), "")
            .replace(Regex("[*_\\x60]+"), "")
        val candidates = plain.split(Regex("(?<=[.!?])\\s+|\\n+"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 24 && !it.startsWith("http", ignoreCase = true) }
        val candidate = candidates.firstOrNull { sentence ->
            val current = previewTerms(sentence)
            if (current.size < 4) return@firstOrNull false
            terms.none { previous ->
                val union = (current + previous).size
                union > 0 && (current intersect previous).size.toDouble() / union >= 0.75
            }
        } ?: continue
        val excerpt = if (candidate.length <= 240) candidate else candidate.take(237).substringBeforeLast(' ').trimEnd() + "…"
        selected += CombinedPreviewFinding(uid, excerpt)
        terms += previewTerms(candidate)
        if (selected.size == 6) break
    }
    return selected
}

private fun previewTerms(text: String): Set<String> = Regex("[\\p{L}\\p{N}]{3,}")
    .findAll(text.lowercase(java.util.Locale.ROOT)).map { it.value }.toSet()
