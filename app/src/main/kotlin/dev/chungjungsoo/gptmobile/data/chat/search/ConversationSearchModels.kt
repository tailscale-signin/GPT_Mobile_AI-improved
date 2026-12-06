package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch

enum class ConversationSearchScope(val label: String) {
    ALL("All"),
    ARCHIVED("Archived"),
    FAVORITES("Starred replies"),
    ATTACHMENTS("Attachments")
}

data class ConversationSearchRequest(val text: String, val scope: ConversationSearchScope = ConversationSearchScope.ALL)

data class ConversationSearchCursor(val updatedAt: Long, val chatId: Int)

data class ConversationSearchProgress(val pending: Int = 0, val failed: Int = 0)

data class ConversationSearchPage(
    val matches: List<ChatSearchMatch> = emptyList(),
    val next: ConversationSearchCursor? = null,
    val progress: ConversationSearchProgress = ConversationSearchProgress()
)

internal data class ConversationSearchRow(val chatId: Int, val messageId: Int?, val snippet: String?, val kind: String?, val revisionIndex: Int?, val block: Int?, val updatedAt: Long, val revisionKey: String?, val documentId: String?, val sourceUid: String?)

internal data class ConversationSearchChunk(val text: String, val kind: String, val revisionIndex: Int = -1, val block: Int = 0, val revisionKey: String = "", val documentId: String = "", val sourceUid: String = "")

internal object ConversationSearchText {
    const val CHUNK_CHARACTERS = 4096
    const val PAGE_SIZE = 40

    fun terms(query: String): List<String> = Regex("[\\p{L}\\p{N}_]+").findAll(query).take(12).map { it.value }.toList()

    fun fts(term: String): String = "\"$term*\""

    fun literal(query: String): String = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    fun snippet(text: String, terms: List<String>, length: Int = 200): String {
        val at = terms.mapNotNull { text.indexOf(it, ignoreCase = true).takeIf { position -> position >= 0 } }.minOrNull() ?: 0
        var start = (at - 48).coerceAtLeast(0)
        var end = (start + length).coerceAtMost(text.length)
        if (start > 0 && Character.isLowSurrogate(text[start])) start--
        if (end < text.length && end > 0 && Character.isHighSurrogate(text[end - 1])) end--
        return (if (start > 0) "…" else "") + text.substring(start, end).replace(Regex("\\s+"), " ").trim() + if (end < text.length) "…" else ""
    }

    /** Bounded Unicode-safe chunks; overlap preserves ordinary matches across a page boundary. */
    fun chunks(text: String): Sequence<String> = sequence {
        var offset = 0
        while (offset < text.length) {
            var end = (offset + CHUNK_CHARACTERS).coerceAtMost(text.length)
            if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
            yield(text.substring(offset, end))
            if (end == text.length) break
            offset = end - 96
            if (Character.isLowSurrogate(text[offset])) offset--
        }
    }
}
