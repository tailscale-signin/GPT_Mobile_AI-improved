package dev.chungjungsoo.gptmobile.data.agent.tool

import java.text.BreakIterator
import java.util.Locale
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Local context only. Never serialize the user question into a URL reader request. */
internal class PassageSelection(val question: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PassageSelection> {
        private val tokens = Regex("""[\p{L}\p{N}]{2,}""")
        private val stop = setOf("is", "what", "who", "how", "did", "was", "and", "the", "are", "for", "from", "with", "search", "online", "web", "about", "please")
        private val noise = Regex("""(?i)\b(?:subscribe|sign in|share this|cookie settings|advertisement|all rights reserved|photo credit|skip to content|click here|image caption)\b""")
        private val navigation = Regex("""(?i)(?:subscribe(?: for updates)?|sign in|share(?: this)?|cookie settings|advertisement|skip to content|menu|home|print|photo credit: .{1,100}|image caption: .{1,140})""")
        private val signal = Regex("""(?i)\b(?:\d{4}|confirmed|according to|reported|died|published|found|concluded|released|announced)\b""")

        fun words(text: String) = tokens.findAll(text.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in stop }.toSet()

        fun sentences(text: String): Sequence<String> = sequence {
            // Strip standalone chrome before splitting, including initials in photo credits.
            val bounded = text.take(48_000).lineSequence().filterNot { navigation.matches(it.trim()) }.joinToString("\n")
            val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
            iterator.setText(bounded)
            var start = iterator.first()
            while (true) {
                val end = iterator.next()
                if (end == BreakIterator.DONE) break
                val sentence = bounded.substring(start, end).trim()
                start = end
                if (sentence.length !in 20..1200 ||
                    sentence.last() !in ".!?。！？" ||
                    sentence.endsWith("...") ||
                    noise.containsMatchIn(sentence)
                ) {
                    continue
                }
                yield(sentence)
            }
        }
    }

    /** Fit complete spans before the reader adds its partial-source qualification. */
    fun excerpt(text: String, bytes: Int): String? {
        if (bytes < 32) return null
        val terms = words(question.take(1200))
        if (terms.isEmpty()) return null
        val ranked = sentences(text).withIndex().mapNotNull { item ->
            val overlap = words(item.value).count { it in terms }
            if (overlap == 0 || item.value.toByteArray().size > bytes) return@mapNotNull null
            item to (overlap * 4 + if (signal.containsMatchIn(item.value)) 3 else 0)
        }.distinctBy { it.first.value }.sortedByDescending { it.second }
        val selected = mutableListOf<IndexedValue<String>>()
        var remaining = bytes
        for ((item, _) in ranked) {
            val cost = item.value.toByteArray().size + if (selected.isEmpty()) 0 else 5
            if (cost > remaining) continue
            selected += item
            remaining -= cost
            if (remaining < 24) break
        }
        return selected.sortedBy { it.index }.joinToString(" … ") { it.value }.ifEmpty { null }
    }
}
