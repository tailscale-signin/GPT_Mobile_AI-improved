package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy
import java.text.BreakIterator
import java.util.Locale
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Local context only. Never serialize the user question into a URL reader request. */
internal class PassageSelection(val question: String, val reportAliases: Set<String> = emptySet()) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PassageSelection> {
        private val tokens = Regex("""[\p{L}\p{N}]{2,}""")
        private val stop = setOf("is", "what", "who", "how", "did", "was", "and", "the", "are", "for", "from", "with", "search", "online", "web", "about", "please")
        private val noise = Regex("""(?i)\b(?:subscribe|sign in|share this|cookie settings|advertisement|all rights reserved|photo credit|skip to content|click here|image caption)\b""")
        private val navigation = Regex("""(?i)(?:subscribe(?: for updates)?|sign in|share(?: this)?|cookie settings|advertisement|skip to content|menu|home|print|photo credit: .{1,100}|image caption: .{1,140})""")
        private val inlineMenu = Regex("""(?i)^(?:(?:skip to content|sign in|subscribe|share this|cookie settings|advertisement|menu|home|print)[\s|•·]+){2,}""")
        private val revision = Regex("""(?i)(?:correction\b|erratum\b|(?:that|this|the) (?:earlier |initial |original )?(?:claim|report|figure|statement|estimate) (?:was|is|has been|proved) (?:later |subsequently )?(?:incorrect|false|wrong|retracted|withdrawn|disputed|revised|corrected|unconfirmed)|(?:however,? |but )?(?:it|this|that) (?:was|is) (?:later )?(?:incorrect|false|wrong|retracted|withdrawn|disputed|revised|corrected)|rectificatif\b|corrección:|correção:)""")

        /** Keep a correction and its antecedent together through both reader and writer fitting. */
        fun nextBoundary(text: String, iterator: BreakIterator): Int {
            var end = iterator.next()
            while (end != BreakIterator.DONE && end < text.length && revision.matchesAt(text, end)) {
                end = iterator.next()
            }
            return end
        }

        fun hasRevision(text: String): Boolean = revision.containsMatchIn(text)

        private val signal = Regex("""(?i)\b(?:\d{4}|confirmed|according to|reported|died|published|found|concluded|released|announced)\b""")

        private val statusEvent = Regex("""(?i)\b(?:died|dead|death|passed away|deceased)\b""")
        private val fullDate = Regex("""(?i)\b(?:\d{4}-\d{2}-\d{2}|(?:[a-z]{3,9}\.?\s+\d{1,2}|\d{1,2}\s+[a-z]{3,9}\.?),?\s+\d{4})\b""")
        private val statusAge = Regex("""(?i)\b(?:at (?:the )?age (?:of )?|aged |at )\d{1,3}(?:\s+years old|(?=[,.!?;]|$))""")
        private val statusCause = Regex("""(?i)\b(?:cause of death|died (?:of|from)|death was attributed to|medical examiner|autopsy|death certificate)\b""")

        /** Rank relevant complete passages, not inferred claims. A date or cause
         * on another subject never receives this bonus. Negation and conflicting
         * reports remain visible for the evidence owner to reconcile. */
        fun statusSubjectTerms(question: String): Set<String> =
            IntelligenceExecutionPolicy.statusSubject(question)?.let(::words).orEmpty()

        fun statusMaterialScore(text: String, subject: Set<String>): Int {
            if (subject.isEmpty() || !words(text).containsAll(subject) || !statusEvent.containsMatchIn(text)) return 0
            return (if (fullDate.containsMatchIn(text)) 8 else 0) +
                (if (statusAge.containsMatchIn(text)) 5 else 0) +
                (if (statusCause.containsMatchIn(text)) 8 else 0)
        }

        fun words(text: String) = tokens.findAll(text.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in stop }.toSet()

        fun sentences(text: String): Sequence<String> = sequence {
            // Strip standalone chrome before splitting, including initials in photo credits.
            val bounded = text.take(48_000).lineSequence().filterNot { navigation.matches(it.trim()) }.joinToString("\n")
            val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
            iterator.setText(bounded)
            var start = iterator.first()
            while (true) {
                val end = nextBoundary(bounded, iterator)
                if (end == BreakIterator.DONE) break
                val sentence = bounded.substring(start, end).trim().replaceFirst(inlineMenu, "")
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
        // A null selection invokes the legacy prefix fallback. Suppress that
        // fallback if it could drop a correction outside the byte allowance.
        fun fallback(): String? = if (hasRevision(text.take(48_000))) "" else null
        if (bytes < 32) return fallback()
        val terms = words(question.take(1200))
        if (terms.isEmpty()) return fallback()
        val subject = statusSubjectTerms(question)
        val ranked = sentences(text).withIndex().mapNotNull { item ->
            val overlap = words(item.value).count { it in terms }
            if (overlap == 0 || item.value.toByteArray().size > bytes) return@mapNotNull null
            val material = statusMaterialScore(item.value, subject)
            item to (overlap * 4 + material + if (signal.containsMatchIn(item.value)) 3 else 0)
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
        return selected.sortedBy { it.index }.joinToString(" … ") { it.value }.ifEmpty { fallback() }
    }
}
