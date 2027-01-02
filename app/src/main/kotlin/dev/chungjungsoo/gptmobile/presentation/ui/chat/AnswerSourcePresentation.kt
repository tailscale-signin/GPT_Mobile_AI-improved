package dev.chungjungsoo.gptmobile.presentation.ui.chat

private val sourceHeading = Regex("^\\s*(?:#{1,6}\\s*)?(?:\\*\\*)?(?:sources?|references?|citations?|bibliography|source links)\\s*:?(?:\\*\\*)?\\s*:?\\s*$", RegexOption.IGNORE_CASE)
private val citationMarker = Regex("(?<![\\w`])\\[(?:S(?:[a-f0-9]{16}|\\d+)|\\d+(?:\\s*[–-]\\s*\\d+)?)\\](?!\\()", RegexOption.IGNORE_CASE)
private val explicitCitationMarker = Regex("(?<![\\w`])\\[S(?:[a-f0-9]{16}|\\d+)](?!\\()", RegexOption.IGNORE_CASE)
private val sourceLabel = Regex("^\\s*(?:[-*+]\\s*)?(?:\\*\\*)?(?:sources?|references?|citations?)(?:\\*\\*)?\\s*:", RegexOption.IGNORE_CASE)
private val markdownSourceLink = Regex("""(?<!!)\[([^]\n]{1,400})]\((https?://(?:[^\s()]++|\([^()\s]*+\))++)\)""", RegexOption.IGNORE_CASE)
private val numberLabel = Regex("""(?i)S?(?:[1-9]\d{0,3}|[a-f0-9]{16})""")
private val attribution = Regex("""(?i)\b(?:by|according to|from|see|read|visit|via|at|on|in|per|with|source is)\s*$""")

internal fun publisherAttribution(text: String, linkStart: Int): Boolean =
    attribution.containsMatchIn(text.substring(maxOf(0, linkStart - 40), linkStart))

private val publisherLabels = mapOf(
    "apnews.com" to setOf("ap", "associatedpress"),
    "nypost.com" to setOf("nypost", "newyorkpost"),
    "bbc.co.uk" to setOf("bbc", "bbcnews"),
    "bbc.com" to setOf("bbc", "bbcnews")
)
private val sourceUrl = Regex("<?https?://[^\\s<>]+>?")
private val punctuationSpace = Regex(" +([.,;:!?])")
private val inlineCode = Regex("(`+)(.*?)\\1")

// The source number belongs to a destination across the entire response, even when
// the renderer splits it into photo passages or several independent Markdown pages.
internal class AnswerCitations {
    private val numbers = linkedMapOf<String, Int>()
    private val bindings = mutableMapOf<String, String?>()

    fun bind(id: String, url: String) {
        if (id !in bindings || bindings[id] != url) bindings[id] = if (id in bindings) null else url
    }

    fun resolve(id: String): String? = bindings[id]

    fun link(url: String): String {
        val number = numbers.getOrPut(url) { numbers.size + 1 }
        return "[$number]($url)"
    }
}

internal fun sourceHost(url: String): String? {
    if (url.length > 4096) return null
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null || !uri.scheme.equals("https", true)) return null
    return uri.host?.lowercase(java.util.Locale.ROOT)?.removePrefix("www.")
}

internal fun publisherLabel(label: String, host: String): Boolean {
    val key = label.lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit)
    return key.isNotEmpty() &&
        (
            key in publisherLabels[host].orEmpty() ||
                key == host.substringBefore('.').filter(Char::isLetterOrDigit) ||
                key == host.filter(Char::isLetterOrDigit) ||
                key == chatSourceBrand(host)?.name?.lowercase(java.util.Locale.ROOT)?.filter(Char::isLetterOrDigit)
            )
}

private fun withoutReferences(line: String, hasReferences: Boolean, citations: AnswerCitations?): String = buildString {
    fun plain(value: String) {
        val stripped = value.replace(sourceUrl) { match -> match.value.removeSuffix(">").takeLastWhile { it in ".,;:!?" } }
        val pattern = if (hasReferences || citations != null) citationMarker else explicitCitationMarker
        var cursor = 0
        for (marker in pattern.findAll(stripped)) {
            append(stripped, cursor, marker.range.first)
            cursor = marker.range.last + 1
            val id = marker.value.drop(1).dropLast(1)
            val url = citations?.resolve(id)
            when {
                url != null -> append(citations.link(url))
                !hasReferences && !id.startsWith("S", ignoreCase = true) -> append(marker.value)
                lastOrNull() == ' ' && stripped.getOrNull(cursor) == ' ' -> cursor++
            }
        }
        append(stripped, cursor, stripped.length)
    }
    var start = 0
    for (match in markdownSourceLink.findAll(line)) {
        plain(line.substring(start, match.range.first))
        start = match.range.last + 1
        val (label, url) = match.destructured
        val host = sourceHost(url)
        val numeric = numberLabel.matches(label)
        val after = line.getOrNull(start)
        var previous = match.range.first - 1
        while (previous >= 0 && line[previous].isWhitespace()) previous--
        val publisher = host != null &&
            previous >= 0 &&
            (after == null || after in ".,;:!?)]|" || line[previous] in ".!?" || line.startsWith(" [", start)) &&
            !publisherAttribution(line, match.range.first) &&
            publisherLabel(label, host)
        when {
            numeric || publisher -> {
                if (host != null && citations != null) {
                    append(citations.link(url))
                } else if (lastOrNull() == ' ' && after == ' ') {
                    setLength(length - 1)
                }
            }
            citations != null && host != null -> append(match.value)
            else -> append(label)
        }
    }
    plain(line.substring(start))
}.replace(punctuationSpace, "$1").trimEnd()

private fun preserveInlineCode(line: String, hasReferences: Boolean, citations: AnswerCitations?): String = buildString {
    var start = 0
    inlineCode.findAll(line).forEach { code ->
        val preceding = line.substring(start, code.range.first)
        append(withoutReferences(preceding, hasReferences, citations))
        append(preceding.takeLastWhile(Char::isWhitespace))
        append(code.value)
        start = code.range.last + 1
    }
    append(withoutReferences(line.substring(start), hasReferences, citations))
}

// Bind only explicit destinations, never the order of tools or search results.
// A later fragment can supply the destination or invalidate a conflicting ID.
private fun AnswerCitations.indexLinks(lines: List<String>) {
    var code: String? = null
    for (line in lines) {
        val prefix = line.trimStart().take(3)
        if (prefix == "```" || prefix == "~~~") {
            code = if (prefix == code) null else code ?: prefix
            continue
        }
        if (code != null || line.startsWith("    ") || line.startsWith('\t') || "](" !in line) continue
        for (entry in markdownSourceLink.findAll(line.replace(inlineCode, " "))) {
            val (label, url) = entry.destructured
            if (numberLabel.matches(label) && sourceHost(url) != null) bind(label, url)
        }
    }
}

internal fun numberAnswerFragments(answers: List<String>): List<String> {
    val citations = AnswerCitations()
    val parts = answers.map { it.lines() }
    parts.forEach { citations.indexLinks(it) }
    return parts.map { displayLines(it, citations) }
}

/** Presentation only: keep the original answer and provenance available for the Sources picker. */
internal fun answerWithoutSourceLists(answer: String, citations: AnswerCitations? = null): String {
    val lines = answer.lines()
    citations?.indexLinks(lines)
    return displayLines(lines, citations)
}

private fun displayLines(lines: List<String>, citations: AnswerCitations?): String {
    val hasReferences = lines.any { sourceUrl.containsMatchIn(it) || sourceHeading.matches(it) }
    val output = mutableListOf<String>()
    var fence: String? = null
    var inReferenceList = false
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        val trimmed = line.trimStart()
        val marker = when {
            trimmed.startsWith("```") -> "```"
            trimmed.startsWith("~~~") -> "~~~"
            else -> null
        }
        if (marker != null) {
            fence = if (fence == marker) null else fence ?: marker
            output += line
            index++
            continue
        }
        if (fence != null || line.startsWith("    ") || line.startsWith('\t')) {
            output += line
            index++
            continue
        }
        if (sourceHeading.matches(line)) {
            val firstContent = (index + 1 until lines.size).firstOrNull { lines[it].isNotBlank() }
            val nextIsHeading = firstContent?.let { lines[it].trimStart().startsWith('#') } == true
            val nextLooksLikeReference = firstContent?.let {
                lines[it].contains("https://") || lines[it].contains("http://") || citationMarker.containsMatchIn(lines[it])
            } == true
            if (firstContent == null || nextIsHeading || nextLooksLikeReference) {
                inReferenceList = true
                index++
                continue
            }
        }
        if (inReferenceList) {
            val referenceLine = line.contains("https://") || line.contains("http://") || citationMarker.containsMatchIn(line)
            if (line.isBlank() || referenceLine) {
                index++
                continue
            }
            inReferenceList = false
        }
        if (sourceLabel.containsMatchIn(line) && (line.contains("https://") || line.contains("http://"))) {
            index++
            continue
        }
        output += preserveInlineCode(line, hasReferences, citations)
        index++
    }
    return output.joinToString("\n").trimEnd()
}

internal fun sourceGroupId(source: ChatSource): String = chatSourceBrand(source.host)?.id ?: "other"

internal fun filterChatSources(sources: List<ChatSource>, group: String?): List<ChatSource> = sources
    .filter { group == null || sourceGroupId(it) == group }
    .sortedWith(compareBy<ChatSource> { sourceGroupId(it) == "other" }.thenBy { it.host }.thenBy { it.title })
