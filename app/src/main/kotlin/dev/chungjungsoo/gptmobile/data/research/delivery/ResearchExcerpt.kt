package dev.chungjungsoo.gptmobile.data.research.delivery

import org.jsoup.parser.Parser

/**
 * Makes a saved capture readable in a report. It leaves out page furniture, broken
 * formula markup and cut-off sentences, and adds no words. The saved capture and its quotes are never changed.
 */
internal object ResearchExcerpt {
    private val tag = Regex("</?[A-Za-z][A-Za-z0-9]{0,15}(?:\\s[^<>]{0,120})?/?>")
    private val markup = Regex("(?:(?<=\\p{L})\\d[\\d.,]*)?(?:\\\\[A-Za-z]+\\s*\\{(?:[^{}]|\\{[^{}]*\\})*\\}\\s*)+")
    private val command = Regex("\\\\(?:[A-Za-z]+|[,;:!])")
    private val spaces = Regex("\\s+")
    private val joined = Regex("(?<=[a-z)][.!?])(?=[A-Z][a-z])")
    private val sentenceEnd = Regex("(?<=[.!?])\\s+(?=[\"“(\\[]?[\\p{Lu}\\d])")
    private val furniture = Regex(
        "(?i)get (?:full )?access|access options|view all access|cite this|copy citation|citation manager|reference manager|sign up|sign in|log ?in|" +
            "share (?:this|with|on|access|options)|sharing links|social media|re-?use permissions|request permissions|rights and permissions|all rights reserved|" +
            "e-?mail (?:alerts|link)|publication usage|journals? metrics|views and downloads|increase image size|decrease image size|" +
            "competing (?:financial )?interests?|conflicts? of interest|interests disclosure|relevant affiliations|writing assistance|honoraria|stock ownership|" +
            "affiliation:|\\S+@\\S+\\.\\w+|cookies?\\b|enable javascript|skip to (?:main )?content|table of contents|download pdf|subscribe"
    )

    /** Titles arrive with escaped markup such as `H&lt;sub&gt;2&lt;/sub&gt;`. */
    fun title(value: String): String = plain(value).trimEnd(':', '.', ' ').ifBlank { value.trim() }

    /** Null means that the capture holds nothing a reader could use. */
    fun of(passage: String, limit: Int = 420): String? {
        val text = plain(passage.take(6000))
        val sentences = text.split(sentenceEnd).map(String::trim).filter(String::isNotEmpty)
        // A capture often begins inside a word or sentence. Skip to the first whole one.
        val whole = if (sentences.size > 1 && !opens(sentences.first())) sentences.drop(1) else sentences
        val prose = whole.filter { it.count(Char::isLetter) >= 12 && !furniture.containsMatchIn(it) }
        if (prose.isEmpty()) return null
        val kept = StringBuilder()
        for (sentence in prose) {
            if (kept.isNotEmpty() && kept.length + sentence.length + 1 > limit) break
            if (kept.isNotEmpty()) kept.append(' ')
            kept.append(sentence)
            if (kept.length >= limit) break
        }
        return if (kept.length <= limit && kept.last() in ".!?”\")") kept.toString() else shorten(kept.toString(), limit)
    }

    private fun opens(sentence: String): Boolean = sentence.first().let { it.isUpperCase() || it.isDigit() || it in "\"“([" || it.isLetter() && !it.isLowerCase() }

    private fun shorten(text: String, limit: Int): String {
        if (text.length <= limit) return "$text…"
        val cut = text.take(limit).dropLastWhile { it.isHighSurrogate() }
        return cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':', ' ') + "…"
    }

    private fun plain(value: String): String {
        // Some providers escape twice.
        val decoded = Parser.unescapeEntities(Parser.unescapeEntities(value, false), false)
        return command.replace(markup.replace(tag.replace(decoded, ""), " "), " ").replace(joined, " ").replace(spaces, " ").trim()
    }
}
